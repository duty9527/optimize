#!/system/bin/sh
PATH="/system/bin:/vendor/bin:/data/adb/ksu/bin:$PATH"
MODDIR="${0%/*}"
APK="/product/priv-app/MiuiHome/MiuiHome.apk"
EXPECTED_SIZE="58883171"
EXPECTED_SHA256="02bdf590f40c8a403aec907f616d9dfc3202297932ce1d27fee292819b4a3aaa"

disable_mod() {
  touch "$MODDIR/disable"
  echo "$(date '+%F %T') AUTO-DISABLED: $1" > "$MODDIR/status.log"
  exit 0
}

[ -f "$APK" ] || disable_mod "missing $APK"

ACTUAL_SIZE="$(wc -c < "$APK" 2>/dev/null | tr -d ' \n')"
[ "$ACTUAL_SIZE" = "$EXPECTED_SIZE" ] || disable_mod "size mismatch (got=$ACTUAL_SIZE expected=$EXPECTED_SIZE)"

set -- $(sha256sum "$APK" 2>/dev/null)
ACTUAL_SHA256="$1"
[ "$ACTUAL_SHA256" = "$EXPECTED_SHA256" ] || disable_mod "sha256 mismatch (got=$ACTUAL_SHA256)"

echo "$(date '+%F %T') OK: MiuiHome.apk verified (801029248)" > "$MODDIR/status.log"
