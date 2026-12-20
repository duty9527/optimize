#!/system/bin/sh
ui_print "- Installing Quick Share <-> AirDrop for Xiaomi 15 (dada)"
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/customize.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm_recursive "$MODPATH/bin" 0 0 0755 0755
set_perm "$MODPATH/modules/qca_cld3_peach_v2-awdl.ko" 0 0 0644
set_perm "$MODPATH/modules/wonder.ko" 0 0 0644
set_perm_recursive "$MODPATH/product" 0 0 0755 0644 u:object_r:system_file:s0
set_perm "$MODPATH/product/priv-app/MoseyApp/MoseyApp.apk" 0 0 0644 u:object_r:system_file:s0
set_perm "$MODPATH/product/etc/permissions/privapp-permissions-com.google.android.mosey.xml" 0 0 0644 u:object_r:system_file:s0
set_perm "$MODPATH/product/etc/default-permissions/default-permissions-com.google.android.mosey.xml" 0 0 0644 u:object_r:system_file:s0
set_perm "$MODPATH/product/etc/sysconfig/mosey-hiddenapi.xml" 0 0 0644 u:object_r:system_file:s0
set_perm "$MODPATH/system" 0 0 0755 0644 u:object_r:system_file:s0
ui_print "- Permissions and SELinux contexts configured"
