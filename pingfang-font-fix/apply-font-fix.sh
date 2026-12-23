#!/usr/bin/env bash
# 小米 15 (dada / Android 17 / HyperOS 4 EEA) 苹方 UI 简字重校准（方案 A · 纯 XML 统一映射）
# 针对 KernelSU 模块 Fonts-iOS26PingFangUISC（wght 轴 150-700，MiSans 坐标系）
set -euo pipefail

export ADB_LIBUSB=1
DIR="$(cd "$(dirname "$0")" && pwd)"
MODULE_ID="${MODULE_ID:-Fonts-iOS26PingFangUISC}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "=== 1. 从设备拉取 /system_ext/etc/{miui,hyper}_font*.xml 并生成方案 A 苹方映射 ==="
adb pull /system_ext/etc/miui_font_fallback.xml "$TMP_DIR/miui_font_fallback.xml" >/dev/null
adb pull /system_ext/etc/miui_fonts.xml "$TMP_DIR/miui_fonts.xml" >/dev/null
adb pull /system_ext/etc/hyper_font_fallback.xml "$TMP_DIR/hyper_font_fallback.xml" >/dev/null
adb pull /system_ext/etc/hyper_fonts.xml "$TMP_DIR/hyper_fonts.xml" >/dev/null

python3 "$DIR/patch_font_xml.py" \
    --fallback-in "$TMP_DIR/miui_font_fallback.xml" \
    --fallback-out "$TMP_DIR/miui_font_fallback_patched.xml" \
    --fonts-in "$TMP_DIR/miui_fonts.xml" \
    --fonts-out "$TMP_DIR/miui_fonts_patched.xml" \
    --hyper-fallback-in "$TMP_DIR/hyper_font_fallback.xml" \
    --hyper-fallback-out "$TMP_DIR/hyper_font_fallback_patched.xml" \
    --hyper-fonts-in "$TMP_DIR/hyper_fonts.xml" \
    --hyper-fonts-out "$TMP_DIR/hyper_fonts_patched.xml"

echo ""
echo "=== 2. 推送 4 份修补版 XML 与开机统一脚本至 $MODULE_ID ==="
adb push "$TMP_DIR/miui_font_fallback_patched.xml" /data/local/tmp/miui_font_fallback.xml >/dev/null
adb push "$TMP_DIR/miui_fonts_patched.xml" /data/local/tmp/miui_fonts.xml >/dev/null
adb push "$TMP_DIR/hyper_font_fallback_patched.xml" /data/local/tmp/hyper_font_fallback.xml >/dev/null
adb push "$TMP_DIR/hyper_fonts_patched.xml" /data/local/tmp/hyper_fonts.xml >/dev/null
adb push "$DIR/post-fs-data.sh" /data/local/tmp/pf_post_fs_data.sh >/dev/null

adb shell "su -c '
set -e
for BASE in /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID /data/adb/modules/$MODULE_ID; do
    [ -d \"\$BASE\" ] || continue
    mkdir -p \"\$BASE/system_ext/etc\"
    cp /data/local/tmp/miui_font_fallback.xml \"\$BASE/system_ext/etc/miui_font_fallback.xml\"
    cp /data/local/tmp/miui_fonts.xml \"\$BASE/system_ext/etc/miui_fonts.xml\"
    cp /data/local/tmp/hyper_font_fallback.xml \"\$BASE/system_ext/etc/hyper_font_fallback.xml\"
    cp /data/local/tmp/hyper_fonts.xml \"\$BASE/system_ext/etc/hyper_fonts.xml\"
    chown -R root:root \"\$BASE/system_ext\"
    chmod 0755 \"\$BASE/system_ext\" \"\$BASE/system_ext/etc\"
    chmod 0644 \"\$BASE/system_ext/etc/miui_font_fallback.xml\" \
               \"\$BASE/system_ext/etc/miui_fonts.xml\" \
               \"\$BASE/system_ext/etc/hyper_font_fallback.xml\" \
               \"\$BASE/system_ext/etc/hyper_fonts.xml\"
    chcon -R u:object_r:system_file:s0 \"\$BASE/system_ext\"
done

cp /data/local/tmp/pf_post_fs_data.sh /data/adb/modules/$MODULE_ID/post-fs-data.sh
chown root:root /data/adb/modules/$MODULE_ID/post-fs-data.sh
chmod 0755 /data/adb/modules/$MODULE_ID/post-fs-data.sh
chcon --reference=/data/adb/modules/$MODULE_ID/module.prop /data/adb/modules/$MODULE_ID/post-fs-data.sh 2>/dev/null || true

rm -f /data/local/tmp/miui_font_fallback.xml /data/local/tmp/miui_fonts.xml \
      /data/local/tmp/hyper_font_fallback.xml /data/local/tmp/hyper_fonts.xml \
      /data/local/tmp/pf_post_fs_data.sh
sh -n /data/adb/modules/$MODULE_ID/post-fs-data.sh
'"

echo ""
echo "=== 3. 切换至纯 XML 映射路径并校验权限/标签 ==="
adb shell "su -c '
set -e
sh /data/adb/modules/$MODULE_ID/post-fs-data.sh
settings put global is_default_font 2

echo \"is_default_font=\$(settings get global is_default_font)\"
ls -laZ /data/system/theme/fonts/ /data/system/fonts/theme_webview/
ls -laZ /data/adb/modules/$MODULE_ID/post-fs-data.sh /data/adb/modules/$MODULE_ID/system_ext/etc/
ls -laZ /data/adb/modules/meta-overlayfs/mnt/$MODULE_ID/system_ext/etc/
'"

echo ""
echo "完成：4 份 XML 与 post-fs-data.sh 已部署。重启设备后 Zygote / SystemFonts 与全机应用将统一加载方案 A 映射。"
