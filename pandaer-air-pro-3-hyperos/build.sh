#!/usr/bin/env bash
# Reproducible zero-Gradle CLI build script for PandaerAirPro3HyperOS.apk.
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD="${BUILD_DIR:-$DIR/build}"
OUT_APK="${1:-$BUILD/PandaerAirPro3HyperOS.apk}"
rm -rf "$BUILD"
mkdir -p "$BUILD"/{stub-classes,classes,dex,res-flat}

if [ -n "${ANDROID_SDK_ROOT:-}" ]; then
    SDK_ROOT="$ANDROID_SDK_ROOT"
elif [ -n "${ANDROID_HOME:-}" ]; then
    SDK_ROOT="$ANDROID_HOME"
elif [ -d "$HOME/Library/Android/sdk" ]; then
    SDK_ROOT="$HOME/Library/Android/sdk"
else
    SDK_ROOT="/opt/homebrew/share/android-commandlinetools"
fi

BUILD_TOOLS="${BUILD_TOOLS:-$(ls -d "$SDK_ROOT"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)}"
ANDROID_JAR="${ANDROID_JAR:-$SDK_ROOT/platforms/android-36/android.jar}"
if [ ! -f "$ANDROID_JAR" ]; then
    ANDROID_JAR="$(ls -d "$SDK_ROOT"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)"
fi

if [ -z "$BUILD_TOOLS" ] || [ ! -x "$BUILD_TOOLS/aapt2" ] || [ ! -x "$BUILD_TOOLS/d8" ] || [ ! -f "$ANDROID_JAR" ]; then
    echo "ERROR: Android SDK (aapt2 + d8 + android.jar) not found under $SDK_ROOT" >&2
    exit 1
fi

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

echo "Building PandaerAirPro3HyperOS (android.jar=$ANDROID_JAR, build-tools=$BUILD_TOOLS)"

# 1. Compile Xposed API stubs (compile-only) and module sources (Java 8 bytecode)
javac -Xlint:-options --release 8 -cp "$ANDROID_JAR" -d "$BUILD/stub-classes" \
    $(find "$DIR/stubs" -name '*.java')

javac -Xlint:-options --release 8 -cp "$ANDROID_JAR:$BUILD/stub-classes" -d "$BUILD/classes" \
    $(find "$DIR/src" -name '*.java')

# 2. Convert .class -> classes.dex
"$D8" --min-api 34 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class')

# 3. Compile resources & package APK with aapt2
"$AAPT2" compile --dir "$DIR/res" -o "$BUILD/res-flat/"
"$AAPT2" link \
    -I "$ANDROID_JAR" \
    --manifest "$DIR/AndroidManifest.xml" \
    -A "$DIR/assets" \
    -o "$BUILD/unsigned.apk" \
    "$BUILD/res-flat/"*.flat

cp "$BUILD/unsigned.apk" "$BUILD/with-dex.apk"
(cd "$BUILD/dex" && zip -q -j "$BUILD/with-dex.apk" classes.dex)

"$ZIPALIGN" -f 4 "$BUILD/with-dex.apk" "$BUILD/aligned.apk"

# 4. Sign APK using persistent keystore outside build/
KEYSTORE="${KEYSTORE:-$DIR/debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v -keystore "$KEYSTORE" \
        -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=PandaerAirPro3HyperOS,O=OpenSource,C=US" >/dev/null 2>&1
fi

mkdir -p "$(dirname "$OUT_APK")"
"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-pass "pass:${KS_PASS:-android}" \
    --key-pass "pass:${KEY_PASS:-android}" \
    --out "$OUT_APK" \
    "$BUILD/aligned.apk"

"$APKSIGNER" verify --verbose "$OUT_APK" >/dev/null
echo "Built & verified signed APK: $OUT_APK"
echo "Install with: ADB_LIBUSB=1 adb install --no-incremental -r \"$OUT_APK\""
