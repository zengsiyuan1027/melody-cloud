"""Runtime configuration for Melody Cloud."""
import os


def _int(name, default):
    try:
        return int(os.environ.get(name, default))
    except ValueError:
        return default


BASE_DIR = os.environ.get("MC_BASE", "/opt/melody-cloud")
DATA_DIR = os.path.join(BASE_DIR, "data")
FILES_DIR = os.path.join(DATA_DIR, "files")
SUBS_DIR = os.path.join(DATA_DIR, "subs")
COVERS_DIR = os.path.join(DATA_DIR, "covers")
APK_DIR = os.path.join(DATA_DIR, "apk")
DESKTOP_DIR = os.path.join(DATA_DIR, "desktop")
TMP_DIR = os.path.join(DATA_DIR, "tmp")
DB_PATH = os.path.join(DATA_DIR, "melody.db")

# Registration: open | invite | closed
REGISTER_MODE = os.environ.get("MC_REGISTER_MODE", "open").strip().lower()
REGISTER_CODE = os.environ.get("MC_REGISTER_CODE", "").strip()

MAX_USERS = _int("MC_MAX_USERS", 0)          # 0 = unlimited
USER_QUOTA = _int("MC_USER_QUOTA", 16 * 1024 * 1024)        # 16 MiB
MAX_UPLOAD = _int("MC_MAX_UPLOAD", 512 * 1024 * 1024)        # 512 MiB
MIN_FREE_DISK = _int("MC_MIN_FREE_DISK", 2 * 1024 * 1024 * 1024)

TOKEN_TTL = _int("MC_TOKEN_TTL", 30 * 24 * 3600)             # 30 days
MAX_SESSIONS = _int("MC_MAX_SESSIONS", 8)

# Automatic app updates. The APK itself is not counted against a user's quota,
# but a single address may not hammer the endpoint: these are per-IP caps for
# the download route, and a looser one for the metadata route a client polls.
UPDATE_HOURLY = _int("MC_UPDATE_HOURLY", 8)
UPDATE_DAILY = _int("MC_UPDATE_DAILY", 24)
UPDATE_META_HOURLY = _int("MC_UPDATE_META_HOURLY", 120)
MAX_APK = _int("MC_MAX_APK", 200 * 1024 * 1024)
MAX_DESKTOP = _int("MC_MAX_DESKTOP", 400 * 1024 * 1024)
KEEP_RELEASES = _int("MC_KEEP_RELEASES", 4)

# Scrypt cost parameters (memory ~ 16 MiB per hash at 16384/8/1)
SCRYPT_N = _int("MC_SCRYPT_N", 16384)
SCRYPT_R = _int("MC_SCRYPT_R", 8)
SCRYPT_P = _int("MC_SCRYPT_P", 1)

ALLOWED_EXT = {
    "mp3": ("audio/mpeg", b"ID3"),
    "flac": ("audio/flac", b"fLaC"),
    "m4a": ("audio/mp4", None),
    "aac": ("audio/aac", None),
    "ogg": ("audio/ogg", b"OggS"),
    "opus": ("audio/ogg", b"OggS"),
    "wav": ("audio/wav", b"RIFF"),
    "ape": ("audio/x-ape", b"MAC "),
    "wv": ("audio/x-wavpack", b"wvpk"),
    "m4b": ("audio/mp4", None),
    "aiff": ("audio/aiff", b"FORM"),
    # video: MVs and concert rips get backed up too
    "mp4": ("video/mp4", None),
    "m4v": ("video/mp4", None),
    "mov": ("video/quicktime", None),
    "mkv": ("video/x-matroska", b"\x1a\x45\xdf\xa3"),
    "webm": ("video/webm", b"\x1a\x45\xdf\xa3"),
    "avi": ("video/x-msvideo", b"RIFF"),
}

# Extensions that are actual video containers. Uploads of these must carry a
# source tag so a background scan can never push the camera roll.
VIDEO_EXT = {"mp4", "m4v", "mov", "mkv", "webm", "avi"}

# Sidecar subtitles travel with the video: one track may keep exactly one
# subtitle, stored as data/subs/<track id>.<ext>. They do not count against
# the media quota — a season of SRT files is a few hundred kilobytes.
SUBTITLE_EXT = {"srt", "ass", "ssa", "vtt"}
MAX_SUBTITLE = _int("MC_MAX_SUBTITLE", 4 * 1024 * 1024)

# Poster frame for a video, pushed by the phone (the server has no ffmpeg).
COVER_EXT = {"jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png",
             "webp": "image/webp"}
MAX_COVER = _int("MC_MAX_COVER", 1024 * 1024)

CORS_ORIGINS = [o for o in os.environ.get("MC_CORS", "").split(",") if o.strip()]

# Addresses exempt from the update download caps: the maintainer's own devices,
# which reinstall test builds a dozen times an hour. Comma separated, plain
# addresses or CIDR blocks, IPv4 or IPv6.
UNLIMITED_IPS = tuple(
    item.strip() for item in os.environ.get("MC_UNLIMITED_IPS", "").split(",")
    if item.strip())


def _as_networks(items):
    import ipaddress as _ip
    nets = []
    for item in items:
        try:
            nets.append(_ip.ip_network(item, strict=False))
        except ValueError:
            continue
    return tuple(nets)


UNLIMITED_NETWORKS = _as_networks(UNLIMITED_IPS)


def is_unlimited(ip):
    """Cheap check for the environment-variable half of the allow list."""
    import ipaddress as _ip
    try:
        addr = _ip.ip_address((ip or "").strip())
    except ValueError:
        return False
    return any(addr in net for net in UNLIMITED_NETWORKS)
