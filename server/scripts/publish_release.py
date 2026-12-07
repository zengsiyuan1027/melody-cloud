#!/usr/bin/env python3
"""Publish a built APK into the update feed.

Usage:
    publish_release.py <apk> <version_code> <version_name> [notes_file] [mandatory] [min_supported] [hidden]

Runs on the server, keeps the same rules as POST /api/admin/app/release:
zip-header check, size cap, streaming sha256, upsert, and trimming old builds
down to config.KEEP_RELEASES. Prints one JSON line on success.
"""
import hashlib
import json
import os
import pwd
import re
import shutil
import sqlite3
import sys
import time

BASE = os.environ.get("MC_BASE", "/opt/melody-cloud")
sys.path.insert(0, BASE)
from app import config  # noqa: E402


def clean_notes(raw):
    body = (raw or "").replace("\r\n", "\n").replace("\r", "\n").replace("\t", " ")
    body = re.sub(r"\n{3,}", "\n\n", body).strip()
    return body[:4000]


def main():
    if len(sys.argv) < 4:
        print(__doc__.strip().splitlines()[2], file=sys.stderr)
        return 2

    src = sys.argv[1]
    version_code = int(sys.argv[2])
    version_name = sys.argv[3][:40]
    notes_file = sys.argv[4] if len(sys.argv) > 4 and sys.argv[4] else ""
    mandatory = int(sys.argv[5]) if len(sys.argv) > 5 else 0
    min_supported = int(sys.argv[6]) if len(sys.argv) > 6 else 0
    # hidden=1: keep the APK downloadable, keep it out of the update feed.
    hidden = int(sys.argv[7]) if len(sys.argv) > 7 else 0
    hidden = 1 if hidden else 0

    if version_code <= 0:
        print("bad version_code", file=sys.stderr)
        return 2
    if not version_name.strip():
        print("empty version_name", file=sys.stderr)
        return 2
    if min_supported < 0 or min_supported > version_code:
        min_supported = 0

    notes = ""
    if notes_file and os.path.exists(notes_file):
        with open(notes_file, "r", encoding="utf-8") as fh:
            notes = clean_notes(fh.read())

    size = os.path.getsize(src)
    if size == 0:
        print("empty apk", file=sys.stderr)
        return 2
    if size > config.MAX_APK:
        print("apk over MAX_APK", file=sys.stderr)
        return 2

    digest = hashlib.sha256()
    head = b""
    with open(src, "rb") as fh:
        while True:
            chunk = fh.read(1024 * 1024)
            if not chunk:
                break
            if not head:
                head = chunk[:8]
            digest.update(chunk)
    if not head.startswith(b"PK\x03\x04"):
        print("not a zip/apk", file=sys.stderr)
        return 2

    os.makedirs(config.APK_DIR, exist_ok=True)
    final = os.path.join(config.APK_DIR, "%d.apk" % version_code)
    part = final + ".part"
    shutil.copyfile(src, part)
    os.chmod(part, 0o640)
    os.replace(part, final)
    try:
        owner = pwd.getpwnam("melody")
        os.chown(final, owner.pw_uid, owner.pw_gid)
    except KeyError:
        pass

    con = sqlite3.connect(config.DB_PATH, timeout=15)
    try:
        con.execute(
            """INSERT INTO releases(version_code, version_name, size, sha256, notes,
                                    mandatory, min_supported, created_at, hidden)
               VALUES(?,?,?,?,?,?,?,?,?)
               ON CONFLICT(version_code) DO UPDATE SET
                 version_name=excluded.version_name, size=excluded.size,
                 sha256=excluded.sha256, notes=excluded.notes,
                 mandatory=excluded.mandatory, min_supported=excluded.min_supported,
                 created_at=excluded.created_at, hidden=excluded.hidden""",
            (version_code, version_name, size, digest.hexdigest(), notes,
             mandatory, min_supported, int(time.time()), hidden))
        con.commit()
        rows = con.execute(
            "SELECT version_code, COALESCE(hidden,0) FROM releases "
            "ORDER BY version_code DESC").fetchall()
        visible = [vc for vc, h in rows if not h]
        hidden_codes = [vc for vc, h in rows if h]
        keep = max(1, config.KEEP_RELEASES)
        doomed = set(visible[keep:])
        if visible:
            # A hidden build survives while it is newer than the oldest visible
            # one that is kept, so a diagnostic APK stays downloadable but never
            # accumulates forever.
            floor = min(visible[:keep])
            doomed |= {vc for vc in hidden_codes if vc < floor}
        else:
            doomed |= set(hidden_codes[keep:])
        dropped = []
        for vc in sorted(doomed):
            con.execute("DELETE FROM releases WHERE version_code=?", (vc,))
            path = os.path.join(config.APK_DIR, "%d.apk" % vc)
            if os.path.exists(path):
                os.unlink(path)
            dropped.append(vc)
        con.commit()
    finally:
        con.close()

    print(json.dumps({"version_code": version_code, "version_name": version_name,
                      "size": size, "sha256": digest.hexdigest(),
                      "hidden": hidden, "dropped": dropped}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
