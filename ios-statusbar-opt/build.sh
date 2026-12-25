#!/usr/bin/env bash
# Zero-Gradle CLI build script for IosStatusBarStyle.apk
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD="${BUILD_DIR:-$DIR/build}"
OUT_APK="${1:-$BUILD/IosStatusBarStyle-v1.0.apk}"
rm -rf "$BUILD"
mkdir -p "$BUILD"/{stub-classes,classes,dex,res-flat}

if [ -d "$HOME/.local/jdk17/bin" ]; then
    export JAVA_HOME="$HOME/.local/jdk17"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

if [ -n "${ANDROID_SDK_ROOT:-}" ]; then
    SDK_ROOT="$ANDROID_SDK_ROOT"
elif [ -n "${ANDROID_HOME:-}" ]; then
    SDK_ROOT="$ANDROID_HOME"
elif [ -d "$HOME/Android/Sdk" ]; then
    SDK_ROOT="$HOME/Android/Sdk"
elif [ -d "$HOME/Library/Android/sdk" ]; then
    SDK_ROOT="$HOME/Library/Android/sdk"
else
    SDK_ROOT="/opt/homebrew/share/android-commandlinetools"
fi

BUILD_TOOLS="${BUILD_TOOLS:-$(ls -d "$SDK_ROOT"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)}"
ANDROID_JAR="${ANDROID_JAR:-$(ls -d "$SDK_ROOT"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)}"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

echo "Building IosStatusBarStyle (android.jar=$ANDROID_JAR)"

javac -Xlint:-options --release 8 -cp "$ANDROID_JAR" -d "$BUILD/stub-classes" \
    $(find "$DIR/stubs" -name '*.java')

javac -Xlint:-options --release 8 -cp "$ANDROID_JAR:$BUILD/stub-classes" -d "$BUILD/classes" \
    $(find "$DIR/src" -name '*.java')

"$D8" --min-api 34 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class')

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

KEYSTORE="${KEYSTORE:-$DIR/debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v -keystore "$KEYSTORE" \
        -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=IosStatusBarStyle,O=OpenSource,C=US" >/dev/null 2>&1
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
