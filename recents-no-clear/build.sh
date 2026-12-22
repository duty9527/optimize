#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
INPUT="${1:-}"
OUT_ZIP="$DIR/build/recents-no-clear-v1.0.0.zip"
STAGING="$DIR/build/staging"

if [ -z "$INPUT" ]; then
  echo "Usage: $0 <path-to-stock-MiuiHome.apk-or-libapp.so>" >&2
  exit 1
fi

rm -rf "$STAGING" "$OUT_ZIP"
mkdir -p "$STAGING/system/product/priv-app/MiuiHome/lib/arm64"

python3 "$DIR/patch_libapp.py" "$INPUT" "$STAGING/system/product/priv-app/MiuiHome/lib/arm64/libapp.so"

cp -R "$DIR/module/"* "$STAGING/"
chmod 0755 "$STAGING/customize.sh" "$STAGING/post-fs-data.sh" "$STAGING/META-INF/com/google/android/update-binary"
chmod 0644 "$STAGING/module.prop" "$STAGING/system/product/priv-app/MiuiHome/lib/arm64/libapp.so"

(cd "$STAGING" && zip -r9 -q "$OUT_ZIP" .)
echo "[ok] Built $OUT_ZIP ($(stat -f '%z' "$OUT_ZIP") bytes)"
shasum -a 256 "$OUT_ZIP"
unzip -l "$OUT_ZIP"
