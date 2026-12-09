"""SQLite access layer. Every statement is parameterised."""
import os
import sqlite3
import time
import threading
from contextlib import contextmanager

from . import config

_init_lock = threading.Lock()
_initialised = False

SCHEMA = """
PRAGMA journal_mode=WAL;
PRAGMA foreign_keys=ON;

CREATE TABLE IF NOT EXISTS users (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    username      TEXT NOT NULL UNIQUE,
    username_lc   TEXT NOT NULL UNIQUE,
    pass_hash     TEXT NOT NULL,
    created_at    INTEGER NOT NULL,
    quota_bytes   INTEGER NOT NULL,
    used_bytes    INTEGER NOT NULL DEFAULT 0,
    is_admin      INTEGER NOT NULL DEFAULT 0,
    disabled      INTEGER NOT NULL DEFAULT 0,
    pwd_changed   INTEGER NOT NULL DEFAULT 0,
    -- When the paid quota stops working (0 = never). Cards start this clock
    -- at redemption, not at generation.
    quota_expires_at INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS sessions (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    token_hash TEXT NOT NULL UNIQUE,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_seen  INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    ip         TEXT,
    ua         TEXT
);
CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);

CREATE TABLE IF NOT EXISTS tracks (
    id         TEXT PRIMARY KEY,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title      TEXT NOT NULL,
    artist     TEXT NOT NULL DEFAULT '',
    album      TEXT NOT NULL DEFAULT '',
    ext        TEXT NOT NULL,
    mime       TEXT NOT NULL,
    size       INTEGER NOT NULL,
    sha256     TEXT NOT NULL,
    favorite   INTEGER NOT NULL DEFAULT 0,
    subtitle_ext TEXT NOT NULL DEFAULT '',
    cover_ext  TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tracks_user ON tracks(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tracks_sha ON tracks(user_id, sha256);

CREATE TABLE IF NOT EXISTS playlists (
    id         TEXT PRIMARY KEY,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_playlists_user ON playlists(user_id);

CREATE TABLE IF NOT EXISTS playlist_items (
    playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    track_id    TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    position    INTEGER NOT NULL,
    PRIMARY KEY (playlist_id, track_id)
);
CREATE INDEX IF NOT EXISTS idx_items_track ON playlist_items(track_id);

CREATE TABLE IF NOT EXISTS releases (
    version_code  INTEGER PRIMARY KEY,
    version_name  TEXT NOT NULL,
    size          INTEGER NOT NULL,
    sha256        TEXT NOT NULL,
    notes         TEXT NOT NULL DEFAULT '',
    mandatory     INTEGER NOT NULL DEFAULT 0,
    min_supported INTEGER NOT NULL DEFAULT 0,
    created_at    INTEGER NOT NULL
);

-- One row per successful APK download. Doubles as the per-IP counter: the
-- hourly/daily caps are plain COUNT(*) over this table, so they survive a
-- service restart instead of resetting like an in-memory window would.
CREATE TABLE IF NOT EXISTS update_downloads (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    ip           TEXT NOT NULL,
    version_code INTEGER NOT NULL,
    ts           INTEGER NOT NULL,
    -- 'android' or 'desktop'. The caps are counted per platform so grabbing
    -- the phone build does not eat into the allowance for the PC one.
    platform     TEXT NOT NULL DEFAULT 'android'
);
CREATE INDEX IF NOT EXISTS idx_ud_ip_ts ON update_downloads(ip, ts);
-- idx_ud_ip_plat_ts is created in init() after the platform column is added:
-- an existing database has the old table shape when the schema script runs.

-- Desktop builds are versioned independently from the Android APK: the two
-- clients ship on their own schedule and their version numbers mean nothing
-- to each other. Keeping them in a separate table avoids a second fake
-- "platform" column on every query against the APK feed.
CREATE TABLE IF NOT EXISTS desktop_releases (
    version_code INTEGER PRIMARY KEY,
    version_name TEXT NOT NULL,
    size         INTEGER NOT NULL,
    sha256       TEXT NOT NULL,
    notes        TEXT NOT NULL DEFAULT '',
    mandatory    INTEGER NOT NULL DEFAULT 0,
    created_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS unlimited_ips (
    ip TEXT PRIMARY KEY,
    note TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS audit (
    id      INTEGER PRIMARY KEY AUTOINCREMENT,
    ts      INTEGER NOT NULL,
    ip      TEXT,
    action  TEXT NOT NULL,
    detail  TEXT
);
CREATE INDEX IF NOT EXISTS idx_audit_ts ON audit(ts);


CREATE TABLE IF NOT EXISTS cards (
    code        TEXT PRIMARY KEY,
    quota_bytes INTEGER NOT NULL,
    note        TEXT,
    created_at  INTEGER NOT NULL,
    created_by  INTEGER,
    used_by     INTEGER,
    used_at     INTEGER,
    revoked     INTEGER NOT NULL DEFAULT 0,
    prefix      TEXT NOT NULL DEFAULT '',
    code_len    INTEGER NOT NULL DEFAULT 16,
    batch_id    TEXT NOT NULL DEFAULT '',
    expires_at  INTEGER NOT NULL DEFAULT 0,
    revoked_at  INTEGER NOT NULL DEFAULT 0,
    -- Days of cloud access granted at redemption. 0 means "no time limit".
    -- The old expires_at column is kept for history only: a card itself never
    -- expires any more, the clock starts when it is redeemed.
    valid_days  INTEGER NOT NULL DEFAULT 0,
    -- 'add' stacks on top of the current quota, 'set' replaces it outright.
    -- Old rows keep the historical replace behaviour.
    mode        TEXT NOT NULL DEFAULT 'add'
);

CREATE INDEX IF NOT EXISTS idx_cards_used ON cards(used_by);

-- One row per state change on a card: generated, redeemed, revoked, extended.
-- The list screen shows this as the card's usage history.
CREATE TABLE IF NOT EXISTS card_events (
    id     INTEGER PRIMARY KEY AUTOINCREMENT,
    code   TEXT NOT NULL,
    ts     INTEGER NOT NULL,
    action TEXT NOT NULL,
    actor  TEXT NOT NULL DEFAULT '',
    detail TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS idx_card_events_code ON card_events(code, ts DESC);

-- Broadcast notices written from the admin app. One row is visible to every
-- client until it is taken down or expires; read state lives on the device,
-- so this table never grows with the user count.
CREATE TABLE IF NOT EXISTS announcements (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    title      TEXT NOT NULL,
    body       TEXT NOT NULL DEFAULT '',
    level      TEXT NOT NULL DEFAULT 'info',
    pinned     INTEGER NOT NULL DEFAULT 0,
    active     INTEGER NOT NULL DEFAULT 1,
    expires_at INTEGER NOT NULL DEFAULT 0,
    created_by INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ann_created ON announcements(created_at DESC);

-- Cross-device favourites. The key is the file hash, not the Android track id:
-- those are a hash of the absolute path and differ between a phone and a tablet.
-- A row survives the file being deleted and is simply ignored by clients that
-- no longer have that song.
CREATE TABLE IF NOT EXISTS user_favorites (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    sha256     TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    deleted    INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, sha256)
);

-- Playlists kept for sync only. The web console has its own playlists table
-- keyed by cloud track ids; this one is keyed by the client's local uuid so a
-- phone and a tablet can both own the same list without sharing row ids.
CREATE TABLE IF NOT EXISTS sync_playlists (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_id  TEXT NOT NULL,
    name       TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL,
    deleted    INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, client_id)
);
CREATE INDEX IF NOT EXISTS idx_sync_pl_user ON sync_playlists(user_id, deleted, updated_at);

CREATE TABLE IF NOT EXISTS sync_playlist_items (
    user_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_id TEXT NOT NULL,
    position  INTEGER NOT NULL,
    sha256    TEXT NOT NULL DEFAULT '',
    title     TEXT NOT NULL DEFAULT '',
    artist    TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (user_id, client_id, position)
);
"""


def connect():
    conn = sqlite3.connect(config.DB_PATH, timeout=15, isolation_level=None)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys=ON")
    conn.execute("PRAGMA busy_timeout=15000")
    return conn


@contextmanager
def cursor(write=False):
    conn = connect()
    try:
        if write:
            conn.execute("BEGIN IMMEDIATE")
        cur = conn.cursor()
        yield cur
        if write:
            conn.execute("COMMIT")
    except Exception:
        if write:
            try:
                conn.execute("ROLLBACK")
            except Exception:
                pass
        raise
    finally:
        conn.close()


def init():
    global _initialised
    with _init_lock:
        if _initialised:
            return
        os.makedirs(config.DATA_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.FILES_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.SUBS_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.COVERS_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.APK_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.DESKTOP_DIR, mode=0o750, exist_ok=True)
        os.makedirs(config.TMP_DIR, mode=0o750, exist_ok=True)
        conn = connect()
        try:
            conn.executescript(SCHEMA)
            # Upgrade in place: databases created before sidecar subtitles
            # existed get the column without losing anything.
            cols = {row["name"] for row in conn.execute("PRAGMA table_info(tracks)")}
            if "subtitle_ext" not in cols:
                conn.execute("ALTER TABLE tracks ADD COLUMN subtitle_ext TEXT NOT NULL DEFAULT ''")
            if "cover_ext" not in cols:
                conn.execute("ALTER TABLE tracks ADD COLUMN cover_ext TEXT NOT NULL DEFAULT ''")
            # Releases grew a "hidden" flag: an APK that stays downloadable by
            # version code but is never offered as the latest build. Databases
            # created before that flag existed need the column added here,
            # otherwise every update check fails on "no such column: hidden".
            release_cols = {row["name"] for row in conn.execute("PRAGMA table_info(releases)")}
            if "hidden" not in release_cols:
                conn.execute("ALTER TABLE releases ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
            # Download counters split by platform when the desktop client
            # started shipping. Old rows are all APK transfers.
            ud_cols = {row["name"] for row in conn.execute("PRAGMA table_info(update_downloads)")}
            if "platform" not in ud_cols:
                conn.execute("ALTER TABLE update_downloads "
                             "ADD COLUMN platform TEXT NOT NULL DEFAULT 'android'")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_ud_ip_plat_ts "
                         "ON update_downloads(ip, platform, ts)")
            # Cards grew a prefix/length/validity model; older databases only
            # had code + quota, so add the missing columns in place.
            card_cols = {row["name"] for row in conn.execute("PRAGMA table_info(cards)")}
            for name, ddl in (
                    ("prefix", "TEXT NOT NULL DEFAULT ''"),
                    ("code_len", "INTEGER NOT NULL DEFAULT 16"),
                    ("batch_id", "TEXT NOT NULL DEFAULT ''"),
                    ("expires_at", "INTEGER NOT NULL DEFAULT 0"),
                    ("revoked_at", "INTEGER NOT NULL DEFAULT 0"),
                    ("valid_days", "INTEGER NOT NULL DEFAULT 0"),
                    ("mode", "TEXT NOT NULL DEFAULT 'set'")):
                if name not in card_cols:
                    conn.execute("ALTER TABLE cards ADD COLUMN {} {}".format(name, ddl))
            # Validity moved from the card to the account: older rows carried
            # an absolute expiry computed at generation time. Convert it to a
            # day count, then clear it so the code stops "expiring on the
            # shelf" — the clock now starts at redemption.
            user_cols = {row["name"] for row in conn.execute("PRAGMA table_info(users)")}
            if "quota_expires_at" not in user_cols:
                conn.execute("ALTER TABLE users ADD COLUMN "
                             "quota_expires_at INTEGER NOT NULL DEFAULT 0")
            conn.execute("UPDATE cards SET valid_days = "
                         "CAST((expires_at - created_at) / 86400 AS INTEGER) "
                         "WHERE valid_days = 0 AND expires_at > created_at")
            conn.execute("UPDATE cards SET expires_at = 0 WHERE expires_at > 0")
            # Indexes that depend on the columns above, so they are created
            # after the ALTERs rather than inside SCHEMA.
            conn.execute("CREATE INDEX IF NOT EXISTS idx_cards_batch ON cards(batch_id)")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_cards_created ON cards(created_at DESC)")
            # Sync tables shipped without tombstones for one build; the column
            # lets a delete travel to the other device.
            fav_cols = {row["name"] for row in conn.execute("PRAGMA table_info(user_favorites)")}
            if fav_cols and "deleted" not in fav_cols:
                conn.execute("ALTER TABLE user_favorites ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_fav_live "
                         "ON user_favorites(user_id, deleted, created_at DESC)")
        finally:
            conn.close()
        _initialised = True


def audit(ip, action, detail=""):
    try:
        with cursor(write=True) as c:
            c.execute("INSERT INTO audit(ts, ip, action, detail) VALUES(?,?,?,?)",
                      (int(time.time()), ip, action, detail[:500]))
            # keep the table small
            c.execute("DELETE FROM audit WHERE id < (SELECT MAX(id) - 5000 FROM audit)")
    except Exception:
        pass
