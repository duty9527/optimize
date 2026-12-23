#!/system/bin/sh
# Keep HyperOS EEA on the unified patched XML font-weight path (miui_font_fallback.xml /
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
