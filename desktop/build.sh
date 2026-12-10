#!/usr/bin/env bash
# Build the Windows desktop client and, when NSIS is available, an installer.
#
#   bash build.sh                    # -> build/app + out/Melody-Setup-<ver>.exe
#   SKIP_INSTALLER=1 bash build.sh   # unpacked directory only
#   MC_VER=22.3.27 bash build.sh
#
# Electron 22.3.27 is deliberate: it is the last release that still runs on
# Windows 7 and still ships a 32-bit (ia32) build, so one binary covers both
# x86 and x64 on Windows 10/11.
#
# makensis comes from the "nsis" package (Debian/Ubuntu) or nsis.sourceforge.io.
set -euo pipefail

MC_VER="${MC_VER:-22.3.27}"
ARCH="${ARCH:-ia32}"
HERE="$(cd "$(dirname "$0")" && pwd)"
VERSION="${VERSION:-$(sed -n 's/.*"version": *"\([^"]*\)".*/\1/p' "$HERE/package.json" | head -1)}"
APP="${APP:-$HERE/build/app}"
OUTDIR="${OUTDIR:-$HERE/out}"
MIRROR="${MIRROR:-https://npmmirror.com/mirrors/electron}"
ZIP="electron-v${MC_VER}-win32-${ARCH}.zip"

if [ ! -f "$APP/Melody.exe" ]; then
  echo "==> electron $MC_VER win32-$ARCH"
  rm -rf "$APP" && mkdir -p "$APP"
  if [ ! -f "/tmp/$ZIP" ]; then
    curl -fL --progress-bar -o "/tmp/$ZIP" "$MIRROR/$MC_VER/$ZIP"
  fi
  unzip -q -o "/tmp/$ZIP" -d "$APP"
  rm -f "$APP/resources/default_app.asar"
  mv "$APP/electron.exe" "$APP/Melody.exe"
fi

# The runtime is reused between builds; only the app payload is refreshed, so
# an exe whose icon/version resources were patched stays patched.
rm -rf "$APP/resources/app"
mkdir -p "$APP/resources/app"
cp "$HERE/package.json" "$HERE/main.js" "$HERE/preload.js" "$APP/resources/app/"
cp -r "$HERE/ui" "$APP/resources/app/ui"

# The repo ships example.com placeholders so a clone is not mistaken for the
# official service. A real build bakes its own address into the payload only:
#   MC_ORIGIN=https://music.example.org MC_SHOP=https://shop.example.org/p/x \
#     bash build.sh
if [ -n "${MC_ORIGIN:-}" ]; then
  python3 - "$APP/resources/app/ui" "${MC_ORIGIN%/}" "${MC_SHOP:-}" <<'PY'
import base64
import os
import re
import sys

ui, origin, shop = sys.argv[1], sys.argv[2], sys.argv[3].rstrip('/')

appjs = os.path.join(ui, 'app.js')
src = open(appjs, encoding='utf-8').read()
b64 = base64.b64encode(origin.encode()).decode()
src = re.sub(r"atob\('[^']*'\)", "atob('" + b64 + "')", src, count=1)
src = src.replace('https://music.example.com', origin)
if shop:
    src = src.replace('https://example.com/shop/melody', shop)
open(appjs, 'w', encoding='utf-8').write(src)

html = os.path.join(ui, 'index.html')
page = open(html, encoding='utf-8').read()
page = page.replace('https://music.example.com', origin)
open(html, 'w', encoding='utf-8').write(page)
print('==> default server', origin)
PY
fi

echo "==> app $VERSION -> $APP"

if [ "${SKIP_INSTALLER:-0}" = "1" ]; then
  exit 0
fi

if ! command -v makensis >/dev/null 2>&1; then
  echo "!! makensis not found, skipping installer (apt install nsis)" >&2
  exit 0
fi

mkdir -p "$OUTDIR"
echo "==> installer"
makensis -V2 \
  -DVERSION="$VERSION" \
  -DPRODUCT_VERSION="$VERSION.0" \
  -DAPP_DIR="$APP" \
  -DOUT_FILE="$OUTDIR/Melody-Setup-$VERSION.exe" \
  "$HERE/installer.nsi"

ls -lh "$OUTDIR/Melody-Setup-$VERSION.exe"
