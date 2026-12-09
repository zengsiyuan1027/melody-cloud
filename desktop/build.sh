#!/usr/bin/env bash
# Build a portable Windows build of the Melody desktop client.
#
#   bash build.sh            # -> dist/Melody.exe
#   MC_VER=22.3.27 bash build.sh
#
# Electron 22.3.27 is deliberate: it is the last release that still runs on
# Windows 7 and still ships a 32-bit (ia32) build. Win10/Win11 x86 and x64
# are both covered by that binary.
set -euo pipefail

MC_VER="${MC_VER:-22.3.27}"
ARCH="${ARCH:-ia32}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="${1:-$HERE/dist}"
MIRROR="${MIRROR:-https://npmmirror.com/mirrors/electron}"
ZIP="electron-v${MC_VER}-win32-${ARCH}.zip"

echo "==> electron $MC_VER win32-$ARCH"
rm -rf "$OUT" && mkdir -p "$OUT"

if [ ! -f "/tmp/$ZIP" ]; then
  curl -fL --progress-bar -o "/tmp/$ZIP" "$MIRROR/$MC_VER/$ZIP"
fi

unzip -q -o "/tmp/$ZIP" -d "$OUT"
rm -f "$OUT/resources/default_app.asar"
mkdir -p "$OUT/resources/app"

cp "$HERE/package.json" "$HERE/main.js" "$HERE/preload.js" "$OUT/resources/app/"
cp -r "$HERE/ui" "$OUT/resources/app/ui"

mv "$OUT/electron.exe" "$OUT/Melody.exe"

cat > "$OUT/使用说明.txt" <<'TXT'
Melody 桌面客户端
=================

免安装：解压后双击 Melody.exe。

首次使用填服务器地址（若构建时已内置则无需填写）、账号、密码。
上传支持多选与拖拽；空格键播放/暂停，Alt+←/→ 切换曲目。

卸载：删除整个文件夹，并删除 %APPDATA%\Melody。
TXT

echo "==> done: $OUT/Melody.exe"
du -sh "$OUT"
