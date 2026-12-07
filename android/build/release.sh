#!/bin/bash
# Build, publish and verify one release in a single step.
#
#   build/release.sh "更新说明（可多行）" [mandatory] [min_supported]
#   SKIP_BUILD=1 build/release.sh "..."     # reuse the APK already in dist/
#   HIDDEN=1 build/release.sh "..."         # diagnostic build: downloadable,
#                                           # never offered in the update feed
#
# Version code and name come from base14/apktool.yml, so bump them there first.
# The server side lives in /opt/melody-cloud/scripts/publish_release.py and
# follows the same rules as POST /api/admin/app/release (zip check, sha256,
# KEEP_RELEASES trimming). Exits non-zero if the feed does not point at the
# build that was just uploaded.
set -euo pipefail
cd "$(dirname "$0")/.."

# Where to publish. Set these in the environment; there is no default host.
#   MC_HOST   root@your-server
#   MC_SSH_KEY  private key used for scp/ssh (default: ~/.ssh/id_ed25519)
#   MC_DOMAIN https://music.example.com
HOST=${MC_HOST:?"set MC_HOST, e.g. root@your-server"}
KEY=${MC_SSH_KEY:-$HOME/.ssh/id_ed25519}
DOMAIN=${MC_DOMAIN:?"set MC_DOMAIN, e.g. https://music.example.com"}

VC=$(awk '/^ *versionCode:/{print $2; exit}' base14/apktool.yml)
NAME=$(awk '/^ *versionName:/{print $2; exit}' base14/apktool.yml)
VERSION=${NAME%-MV}

NOTES=${1:-}
MANDATORY=${2:-0}
MIN_SUPPORTED=${3:-0}
HIDDEN=${HIDDEN:-0}

if [ -z "$VC" ] || [ -z "$NAME" ]; then
    echo "cannot read version from base14/apktool.yml" >&2
    exit 1
fi

if [ "${SKIP_BUILD:-0}" != "1" ]; then
    echo "== build $VERSION ($VC) =="
    bash build/make.sh
fi

DIST=${MC_DIST:-dist}
APK="${DIST}/Melody_${VERSION}_MV.apk"
if [ ! -f "$APK" ]; then
    echo "missing $APK" >&2
    exit 1
fi
LOCAL_SHA=$(sha256sum "$APK" | cut -d' ' -f1)
LOCAL_SIZE=$(stat -c %s "$APK")

echo "== upload =="
scp -q -i "$KEY" -o StrictHostKeyChecking=no "$APK" "$HOST:/tmp/${VC}.apk"

printf '%s' "$NOTES" > "/tmp/melody_notes_${VC}.txt"
scp -q -i "$KEY" -o StrictHostKeyChecking=no "/tmp/melody_notes_${VC}.txt" "$HOST:/tmp/"

echo "== publish =="
ssh -i "$KEY" -o StrictHostKeyChecking=no "$HOST" \
    "python3 /opt/melody-cloud/scripts/publish_release.py /tmp/${VC}.apk ${VC} '${NAME}' /tmp/melody_notes_${VC}.txt ${MANDATORY} ${MIN_SUPPORTED} ${HIDDEN}"

if [ "$HIDDEN" = "1" ]; then
    echo "== verify hidden build =="
    CODE=$(curl -s -o /dev/null -w "%{http_code}" -r 0-1023 "$DOMAIN/api/app/download/${VC}")
    FEED=$(curl -s "$DOMAIN/api/app/update?version_code=$((VC - 1))"         | python3 -c "import sys,json;d=json.load(sys.stdin);print((d.get('latest') or {}).get('version_code'))")
    if [ "$CODE" != "206" ]; then
        echo "download/${VC} returned $CODE, expected 206" >&2
        exit 1
    fi
    if [ "$FEED" = "$VC" ]; then
        echo "hidden build leaked into the update feed" >&2
        exit 1
    fi
    echo "hidden ok: download/${VC} 206, feed stays at ${FEED}"
    echo "published (hidden): $VERSION ($VC)"
    exit 0
fi

echo "== verify feed =="
RESP=$(curl -s "$DOMAIN/api/app/update?version_code=$((VC - 1))")
python3 - "$RESP" "$VC" "$LOCAL_SHA" "$LOCAL_SIZE" <<'PY'
import json
import sys

raw, want_code, want_sha, want_size = sys.argv[1], int(sys.argv[2]), sys.argv[3], int(sys.argv[4])
try:
    data = json.loads(raw)
except json.JSONDecodeError:
    sys.exit("update endpoint did not return JSON:\n" + raw[:400])
latest = data.get("latest") or {}
problems = []
if not data.get("update"):
    problems.append("feed still reports no update for the previous version")
if latest.get("version_code") != want_code:
    problems.append("latest.version_code=%r, expected %d" % (latest.get("version_code"), want_code))
if latest.get("sha256") != want_sha:
    problems.append("sha256 mismatch: %s vs %s" % (latest.get("sha256"), want_sha))
if latest.get("size") != want_size:
    problems.append("size mismatch: %r vs %d" % (latest.get("size"), want_size))
if problems:
    sys.exit("feed check failed:\n- " + "\n- ".join(problems))
print("feed ok: %s (%d bytes, %s)" % (latest["version_name"], latest["size"], latest["sha256"][:12]))
PY

echo "published: $VERSION ($VC)"
