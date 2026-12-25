#!/system/bin/sh
PATH="/system/bin:/vendor/bin:/data/adb/ksu/bin:$PATH"
MODDIR="${0%/*}"
MOD_ID="${MODDIR##*/}"

# 1. OTA Boot-Safety Guard for patched /system/lib64/libhwui.so
# (Skia fake-bold /34 -> /68 + Typeface::createFromFamilies XML base-weight fix).
# KernelSU runs post-fs-data.sh before meta-overlayfs mounts /system. If a future HyperOS OTA
# updates /system/lib64/libhwui.so, automatically strip only system/lib64/libhwui.so from both
# module directories so the system boots cleanly with PingFang fonts still active.
HWUI="/system/lib64/libhwui.so"
EXPECTED_HWUI_SIZE="17459448"
EXPECTED_STOCK_SHA256="ca60010fa0a081b7385998e50cfd761d468620d8811da05661a1f592b49a5734"

MOD_HWUI="$MODDIR/system/lib64/libhwui.so"
META_DIR="/data/adb/modules/meta-overlayfs"
MNT_DIR="$META_DIR/mnt"
IMG_FILE="$META_DIR/modules.img"
MNT_HWUI="$MNT_DIR/$MOD_ID/system/lib64/libhwui.so"

if [ -f "$MOD_HWUI" ]; then
    HWUI_OK=0
    ACTUAL_SIZE=""
    ACTUAL_SHA256=""
    if [ -f "$HWUI" ]; then
        ACTUAL_SIZE="$(wc -c < "$HWUI" 2>/dev/null | tr -d ' \n')"
        set -- $(sha256sum "$HWUI" 2>/dev/null)
        ACTUAL_SHA256="$1"
        if [ "$ACTUAL_SIZE" = "$EXPECTED_HWUI_SIZE" ] && [ "$ACTUAL_SHA256" = "$EXPECTED_STOCK_SHA256" ]; then
            HWUI_OK=1
        elif grep -q "^KSU /system overlay " /proc/mounts 2>/dev/null; then
            set -- $(sha256sum "$MOD_HWUI" 2>/dev/null)
            MOD_SHA256="$1"
            if [ "$ACTUAL_SIZE" = "$EXPECTED_HWUI_SIZE" ] && [ -n "$MOD_SHA256" ]; then
                if [ "$ACTUAL_SHA256" = "$MOD_SHA256" ] || [ "${LIVE_APPLY:-0}" = "1" ]; then
                    HWUI_OK=1
                fi
            fi
        fi
    fi

    if [ "$HWUI_OK" = "1" ]; then
        echo "$(date '+%F %T') OK: libhwui.so verified ($ACTUAL_SHA256)" > "$MODDIR/hwui_status.log"
    else
        rm -f "$MOD_HWUI"
        rmdir "$MODDIR/system/lib64" 2>/dev/null || true
        if [ -f "$IMG_FILE" ]; then
            mkdir -p "$MNT_DIR"
            if ! mountpoint -q "$MNT_DIR" 2>/dev/null; then
                chcon u:object_r:ksu_file:s0 "$IMG_FILE" 2>/dev/null
                mount -t ext4 -o loop,rw,noatime "$IMG_FILE" "$MNT_DIR" 2>/dev/null
            fi
            rm -f "$MNT_HWUI"
            rmdir "$MNT_DIR/$MOD_ID/system/lib64" 2>/dev/null || true
            sync
        fi
        if [ -e "$MNT_HWUI" ]; then
            touch "$MODDIR/disable"
            echo "$(date '+%F %T') AUTO-DISABLED module: OTA libhwui.so mismatch (size=$ACTUAL_SIZE sha256=$ACTUAL_SHA256)" > "$MODDIR/hwui_status.log"
        else
            echo "$(date '+%F %T') AUTO-DROPPED libhwui.so overlay due to OTA mismatch (size=$ACTUAL_SIZE sha256=$ACTUAL_SHA256); PingFang fonts kept active" > "$MODDIR/hwui_status.log"
        fi
    fi
fi

# 2. Keep HyperOS EEA on the unified patched XML font-weight path (miui_font_fallback.xml /
# miui_fonts.xml) for PingFang UI SC VF unless a custom Theme Store font is explicitly installed.
# Removing Misans_Specified.ttf prevents MiProFontManager from overriding weights with hardcoded
# MIUI_WGHT (330) / MIUI_WGHT_DARKMODE (310) and eliminates visual jumps when Theme Manager runs
# force_restore.
THEME_FONTS="/data/system/theme/fonts"
WEBVIEW_DIR="/data/system/fonts/theme_webview"

if [ ! -f "$THEME_FONTS/MI_Theme_VF.ttf" ] && [ ! -f "$THEME_FONTS/Roboto-Regular.ttf" ]; then
    mkdir -p "$THEME_FONTS" "$WEBVIEW_DIR"
    rm -f "$THEME_FONTS/Misans_Specified.ttf"
    ln -sf /system/fonts/Roboto-Regular.ttf "$WEBVIEW_DIR/Roboto-Regular.ttf"
    ln -sf /system_ext/etc/miui_font_fallback.xml "$WEBVIEW_DIR/font_fallback.xml"
    ln -sf /system_ext/etc/miui_fonts.xml "$WEBVIEW_DIR/fonts.xml"
    chown -h system:system "$WEBVIEW_DIR/Roboto-Regular.ttf" "$WEBVIEW_DIR/font_fallback.xml" "$WEBVIEW_DIR/fonts.xml" 2>/dev/null
    chcon -h u:object_r:theme_data_file:s0 "$WEBVIEW_DIR/Roboto-Regular.ttf" "$WEBVIEW_DIR/font_fallback.xml" "$WEBVIEW_DIR/fonts.xml" 2>/dev/null
fi
