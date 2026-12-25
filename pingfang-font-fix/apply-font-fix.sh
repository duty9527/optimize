#!/usr/bin/env bash
# 小米 15 (dada / Android 17 / HyperOS 4 EEA) 苹方 UI 简字重与伪粗体一体化校准
# 直接集成至现有的 KernelSU 模块 Fonts-iOS26PingFangUISC：
#   1. 修补 /system_ext/etc (4 份) + /product/etc (2 份) 共 6 份系统字体 XML 映射
#   2. 修补 /system/lib64/libhwui.so：伪粗体膨胀收敛 (FT_Outline_Embolden /34 -> /68, 1/2)
#      + 修复 Typeface::createFromFamilies 读取 XML 字重 (防止 wght<400 触发 Minikin /100 分桶回落至 300/315)
#   3. 部署 post-fs-data.sh（含 libhwui.so OTA 自动剥离防卡机守卫 + 纯 XML 路径统一）
set -euo pipefail

export ADB_LIBUSB=1
DIR="$(cd "$(dirname "$0")" && pwd)"
MODULE_ID="${MODULE_ID:-Fonts-iOS26PingFangUISC}"
FAKEBOLD_SHIFT="${FAKEBOLD_SHIFT:-5}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "=== 1. 从设备拉取 6 份系统字体 XML 与 /system/lib64/libhwui.so 并生成补丁 ==="
adb pull /system_ext/etc/miui_font_fallback.xml "$TMP_DIR/miui_font_fallback.xml" >/dev/null
adb pull /system_ext/etc/miui_fonts.xml "$TMP_DIR/miui_fonts.xml" >/dev/null
adb pull /system_ext/etc/hyper_font_fallback.xml "$TMP_DIR/hyper_font_fallback.xml" >/dev/null
adb pull /system_ext/etc/hyper_fonts.xml "$TMP_DIR/hyper_fonts.xml" >/dev/null
adb pull /product/etc/mi_fonts_customization.xml "$TMP_DIR/mi_fonts_customization.xml" >/dev/null
adb pull /product/etc/misans_variable_fonts.xml "$TMP_DIR/misans_variable_fonts.xml" >/dev/null
adb pull /system/lib64/libhwui.so "$TMP_DIR/libhwui_in.so" >/dev/null

python3 "$DIR/patch_font_xml.py" \
    --fallback-in "$TMP_DIR/miui_font_fallback.xml" \
    --fallback-out "$TMP_DIR/miui_font_fallback_patched.xml" \
    --fonts-in "$TMP_DIR/miui_fonts.xml" \
    --fonts-out "$TMP_DIR/miui_fonts_patched.xml" \
    --hyper-fallback-in "$TMP_DIR/hyper_font_fallback.xml" \
    --hyper-fallback-out "$TMP_DIR/hyper_font_fallback_patched.xml" \
    --hyper-fonts-in "$TMP_DIR/hyper_fonts.xml" \
    --hyper-fonts-out "$TMP_DIR/hyper_fonts_patched.xml" \
    --product-customization-in "$TMP_DIR/mi_fonts_customization.xml" \
    --product-customization-out "$TMP_DIR/mi_fonts_customization_patched.xml" \
    --product-misans-vf-in "$TMP_DIR/misans_variable_fonts.xml" \
    --product-misans-vf-out "$TMP_DIR/misans_variable_fonts_patched.xml"

python3 "$DIR/patch_libhwui.py" \
    --shift "$FAKEBOLD_SHIFT" \
    "$TMP_DIR/libhwui_in.so" \
    "$TMP_DIR/libhwui_patched.so"

echo ""
echo "=== 2. 推送 6 份 XML、修补版 libhwui.so 与开机安全脚本至 $MODULE_ID ==="
adb push "$TMP_DIR/miui_font_fallback_patched.xml" /data/local/tmp/miui_font_fallback.xml >/dev/null
adb push "$TMP_DIR/miui_fonts_patched.xml" /data/local/tmp/miui_fonts.xml >/dev/null
adb push "$TMP_DIR/hyper_font_fallback_patched.xml" /data/local/tmp/hyper_font_fallback.xml >/dev/null
adb push "$TMP_DIR/hyper_fonts_patched.xml" /data/local/tmp/hyper_fonts.xml >/dev/null
adb push "$TMP_DIR/mi_fonts_customization_patched.xml" /data/local/tmp/mi_fonts_customization.xml >/dev/null
adb push "$TMP_DIR/misans_variable_fonts_patched.xml" /data/local/tmp/misans_variable_fonts.xml >/dev/null
adb push "$TMP_DIR/libhwui_patched.so" /data/local/tmp/libhwui_patched.so >/dev/null
adb push "$DIR/post-fs-data.sh" /data/local/tmp/pf_post_fs_data.sh >/dev/null

adb shell "su -c '
set -e
for BASE in /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID /data/adb/modules/$MODULE_ID; do
    [ -d \"\$BASE\" ] || continue
    mkdir -p \"\$BASE/system_ext/etc\" \"\$BASE/product/etc\" \"\$BASE/system/lib64\"
    cp /data/local/tmp/miui_font_fallback.xml \"\$BASE/system_ext/etc/miui_font_fallback.xml\"
    cp /data/local/tmp/miui_fonts.xml \"\$BASE/system_ext/etc/miui_fonts.xml\"
    cp /data/local/tmp/hyper_font_fallback.xml \"\$BASE/system_ext/etc/hyper_font_fallback.xml\"
    cp /data/local/tmp/hyper_fonts.xml \"\$BASE/system_ext/etc/hyper_fonts.xml\"
    cp /data/local/tmp/mi_fonts_customization.xml \"\$BASE/product/etc/mi_fonts_customization.xml\"
    cp /data/local/tmp/misans_variable_fonts.xml \"\$BASE/product/etc/misans_variable_fonts.xml\"
    cp /data/local/tmp/libhwui_patched.so \"\$BASE/system/lib64/libhwui.so\"

    chown -R root:root \"\$BASE/system_ext\" \"\$BASE/product/etc\" \"\$BASE/system/lib64\"
    chmod 0755 \"\$BASE/system_ext\" \"\$BASE/system_ext/etc\" \"\$BASE/product\" \"\$BASE/product/etc\" \"\$BASE/system\" \"\$BASE/system/lib64\"
    chmod 0644 \"\$BASE/system_ext/etc/miui_font_fallback.xml\" \
               \"\$BASE/system_ext/etc/miui_fonts.xml\" \
               \"\$BASE/system_ext/etc/hyper_font_fallback.xml\" \
               \"\$BASE/system_ext/etc/hyper_fonts.xml\" \
               \"\$BASE/product/etc/mi_fonts_customization.xml\" \
               \"\$BASE/product/etc/misans_variable_fonts.xml\" \
               \"\$BASE/system/lib64/libhwui.so\"

    chcon -R u:object_r:system_file:s0 \"\$BASE/system_ext\" \"\$BASE/product/etc\"
    chcon u:object_r:system_file:s0 \"\$BASE/product\" \"\$BASE/system\"
    chcon -R u:object_r:system_lib_file:s0 \"\$BASE/system/lib64\"
done

cp /data/local/tmp/pf_post_fs_data.sh /data/adb/modules/$MODULE_ID/post-fs-data.sh
chown root:root /data/adb/modules/$MODULE_ID/post-fs-data.sh
chmod 0755 /data/adb/modules/$MODULE_ID/post-fs-data.sh
chcon --reference=/data/adb/modules/$MODULE_ID/module.prop /data/adb/modules/$MODULE_ID/post-fs-data.sh 2>/dev/null || true

rm -f /data/local/tmp/miui_font_fallback.xml /data/local/tmp/miui_fonts.xml \
      /data/local/tmp/hyper_font_fallback.xml /data/local/tmp/hyper_fonts.xml \
      /data/local/tmp/mi_fonts_customization.xml /data/local/tmp/misans_variable_fonts.xml \
      /data/local/tmp/libhwui_patched.so /data/local/tmp/pf_post_fs_data.sh
sh -n /data/adb/modules/$MODULE_ID/post-fs-data.sh
'"

echo ""
echo "=== 3. 执行开机校验脚本并核验 SELinux 上下文与双目录哈希 ==="
adb shell "su -c '
set -e
LIVE_APPLY=1 sh /data/adb/modules/$MODULE_ID/post-fs-data.sh
settings put global is_default_font 2

echo \"is_default_font=\$(settings get global is_default_font)\"
cat /data/adb/modules/$MODULE_ID/hwui_status.log
sha256sum /data/adb/modules/$MODULE_ID/system/lib64/libhwui.so /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID/system/lib64/libhwui.so
ls -ldZ /data/adb/modules/$MODULE_ID/system /data/adb/modules/$MODULE_ID/system/lib64 /data/adb/modules/$MODULE_ID/system/lib64/libhwui.so
ls -ldZ /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID/system /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID/system/lib64 /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID/system/lib64/libhwui.so
[ ! -e /data/adb/modules/$MODULE_ID/disable ]
'"

echo ""
echo "完成：6 份字体 XML 与 libhwui.so 伪粗体收敛补丁已直接集成至 ${MODULE_ID}。重启设备后生效。"
