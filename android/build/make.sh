#!/bin/bash
# Rebuild the patched Melody APK.
#
# This repository ships the Java patch layer only. To build a working APK you
# also need, placed next to this script's parent directory:
#
#   base14/                apktool-decoded copy of the APK you are patching
#   build/stub/            compile-time stubs for the base APK's classes
#   tools/bt/android-14/   Android build-tools (d8, zipalign, apksigner)
#   tools/android-13/android.jar
#   tools/apktool.jar
#   jks/release.jks        your own signing key (never commit it)
#
# Every path can be overridden with the environment variable shown below.
set -e
cd "$(dirname "$0")/.."

BT=${MC_BUILD_TOOLS:-tools/bt/android-14}
ANDROID_JAR=${MC_ANDROID_JAR:-tools/android-13/android.jar}
APKTOOL_JAR=${MC_APKTOOL_JAR:-tools/apktool.jar}
OUT=build/out.apk

KS=${MC_KEYSTORE:-jks/release.jks}
KS_PASS=${MC_KS_PASS:?set MC_KS_PASS, the keystore password}
KEY_ALIAS=${MC_KEY_ALIAS:-release}
KEY_PASS=${MC_KEY_PASS:-$KS_PASS}
DIST=${MC_DIST:-dist}

echo "== compile =="
rm -rf build/classes && mkdir -p build/classes
find src/app -name "*.java" > /tmp/srcs.txt
if ! javac -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
    -classpath build/stub -d build/classes @/tmp/srcs.txt 2>/tmp/javac.log; then
    cat /tmp/javac.log
    echo "!! javac failed"
    exit 1
fi
grep -v "^Note:" /tmp/javac.log || true

echo "== dex =="
rm -rf build/dex5 && mkdir -p build/dex5
"$BT/d8" --release --min-api 26 --lib "$ANDROID_JAR" --classpath build/stub \
    --output build/dex5 $(find build/classes -name "*.class")

echo "== apktool =="
java -jar "$APKTOOL_JAR" b base14 -o build/base_unsigned.apk >/tmp/apktool.log 2>&1 || {
    tail -20 /tmp/apktool.log; exit 1; }

echo "== add classes5.dex =="
cp build/dex5/classes.dex build/classes5.dex
(cd build && zip -q base_unsigned.apk -j classes5.dex)

echo "== align =="
"$BT/zipalign" -f -p 4 build/base_unsigned.apk build/aligned.apk

echo "== sign =="
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" \
    --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" \
    --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true \
    --v3-signing-enabled true --out "$OUT" build/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --print-certs "$OUT" | head -5
ls -la "$OUT"

echo "== deliver =="
VER=$(grep -m1 "versionName:" base14/apktool.yml | sed 's/.*versionName: *//; s/-MV$//' | tr -d '[:space:]')
if [ -z "$VER" ]; then
    echo "cannot read versionName"; exit 1
fi
mkdir -p "$DIST"
DEST="${DIST}/Melody_${VER}_MV.apk"
# keep exactly one delivered build; old versions are reproducible from base14
rm -f "$DIST"/Melody_*_MV.apk
cp "$OUT" "$DEST"
echo "delivered: $DEST"

# drop one-off intermediates so the work tree does not grow every build
rm -rf build/classes build/dex5 build/classes5.dex build/base_unsigned.apk build/aligned.apk
du -sh .
