#!/usr/bin/env bash
# Reproducible CLI build script for MoseyNetFix.apk (zero Gradle overhead).
# Supports both Android SDK build-tools (aapt2 + d8) and Ubuntu/Debian native arm64
# packages (aapt2/aapt + dalvik-exchange + libandroid-23-java + zipalign + apksigner).
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD="${BUILD_DIR:-$DIR/build}"
OUT_APK="${1:-$BUILD/MoseyNetFix-v1.2.apk}"
if [ ! -f "$DIR/debug.keystore" ] && [ -f "$BUILD/debug.keystore" ]; then
    mv "$BUILD/debug.keystore" "$DIR/debug.keystore"
fi
rm -rf "$BUILD"
mkdir -p "$BUILD"/{stub-classes,classes,dex,res-flat}

# Auto-detect toolchain mode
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
SDK_ANDROID_JAR="${ANDROID_JAR:-$(ls -d "$SDK_ROOT"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)}"

APT_ANDROID_JAR=""
for p in /usr/lib/android-sdk/platforms/android-23/android.jar /usr/share/java/com.android.android-23.jar /usr/share/java/android-23.jar; do
    if [ -f "$p" ]; then
        APT_ANDROID_JAR="$p"
        break
    fi
done
DEX_TOOL="$(command -v dalvik-exchange || command -v dx || true)"

if [ -n "$BUILD_TOOLS" ] && [ -x "$BUILD_TOOLS/aapt2" ] && [ -x "$BUILD_TOOLS/d8" ] && [ -f "$SDK_ANDROID_JAR" ]; then
    MODE="sdk"
    ANDROID_JAR="$SDK_ANDROID_JAR"
    AAPT2="$BUILD_TOOLS/aapt2"
    ZIPALIGN="$BUILD_TOOLS/zipalign"
    APKSIGNER="$BUILD_TOOLS/apksigner"
elif [ -n "$APT_ANDROID_JAR" ] && [ -n "$DEX_TOOL" ] && command -v aapt2 >/dev/null 2>&1; then
    MODE="apt"
    ANDROID_JAR="${ANDROID_JAR:-$APT_ANDROID_JAR}"
    AAPT2="$(command -v aapt2)"
    ZIPALIGN="$(command -v zipalign)"
    APKSIGNER="$(command -v apksigner)"
else
    echo "ERROR: Need either Android SDK (aapt2 + d8 + android.jar) or Ubuntu packages (aapt + dalvik-exchange + libandroid-23-java + zipalign + apksigner)." >&2
    exit 1
fi

echo "Building MoseyNetFix using mode=$MODE (android.jar=$ANDROID_JAR)"

# 1. Compile Xposed API stubs (compile-only) and hook sources (Java 8 bytecode works on both dx and d8)
javac -Xlint:-options --release 8 -cp "$ANDROID_JAR" -d "$BUILD/stub-classes" \
    $(find "$DIR/stubs" -name '*.java')

javac -Xlint:-options --release 8 -cp "$ANDROID_JAR:$BUILD/stub-classes" -d "$BUILD/classes" \
    $(find "$DIR/src" -name '*.java')

# 2. Convert .class -> classes.dex
if [ "$MODE" = "sdk" ]; then
    "$BUILD_TOOLS/d8" --min-api 34 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
        $(find "$BUILD/classes" -name '*.class')
else
    "$DEX_TOOL" --dex --output="$BUILD/dex/classes.dex" "$BUILD/classes"
fi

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

# 4. Sign APK (uses user KEYSTORE or generates a local keystore)
KEYSTORE="${KEYSTORE:-$DIR/debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v -keystore "$KEYSTORE" \
        -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=MoseyNetFix,O=OpenSource,C=US" >/dev/null 2>&1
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
