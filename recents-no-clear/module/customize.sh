#!/system/bin/sh
APK="/product/priv-app/MiuiHome/MiuiHome.apk"
EXPECTED_SIZE="58883171"
EXPECTED_SHA256="02bdf590f40c8a403aec907f616d9dfc3202297932ce1d27fee292819b4a3aaa"

ui_print "- Installing HyperOS 4 Recents No Clear Button (dada)"

[ -f "$APK" ] || abort "! Missing $APK"

ACTUAL_SIZE="$(wc -c < "$APK" 2>/dev/null | tr -d ' \n')"
if [ "$ACTUAL_SIZE" != "$EXPECTED_SIZE" ]; then
  abort "! MiuiHome.apk size mismatch ($ACTUAL_SIZE != $EXPECTED_SIZE); refusing to install"
fi

set -- $(sha256sum "$APK" 2>/dev/null)
ACTUAL_SHA256="$1"
if [ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]; then
  abort "! MiuiHome.apk SHA-256 mismatch; refusing to install"
fi

ui_print "- Verified MiuiHome.apk (versionCode 801029248)"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm_recursive "$MODPATH/system/product/priv-app/MiuiHome" 0 0 0755 0644 u:object_r:system_file:s0

ui_print "- Permissions and SELinux contexts configured"
ui_print "- Reboot to apply; disable/uninstall module to revert cleanly"
