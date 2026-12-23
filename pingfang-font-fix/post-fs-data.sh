#!/system/bin/sh
# Ensure HyperOS EEA keeps MiProFontManager active for PingFang UI SC VF (wght 150-700)
# unless a custom Theme Store font is explicitly installed.
THEME_FONTS="/data/system/theme/fonts"
WEBVIEW_DIR="/data/system/fonts/theme_webview"

if [ ! -f "$THEME_FONTS/MI_Theme_VF.ttf" ] && [ ! -f "$THEME_FONTS/Roboto-Regular.ttf" ]; then
    mkdir -p "$THEME_FONTS" "$WEBVIEW_DIR"
    if [ ! -f "$THEME_FONTS/Misans_Specified.ttf" ]; then
        touch "$THEME_FONTS/Misans_Specified.ttf"
        chown system_theme:system_theme "$THEME_FONTS/Misans_Specified.ttf" 2>/dev/null
        chmod 0644 "$THEME_FONTS/Misans_Specified.ttf"
        chcon u:object_r:theme_data_file:s0 "$THEME_FONTS/Misans_Specified.ttf" 2>/dev/null
    fi
    ln -sf /product/fonts/MiSansLatinVF.ttf "$WEBVIEW_DIR/Roboto-Regular.ttf"
    ln -sf /system_ext/etc/hyper_font_fallback.xml "$WEBVIEW_DIR/font_fallback.xml"
    ln -sf /system_ext/etc/hyper_fonts.xml "$WEBVIEW_DIR/fonts.xml"
    chown -h system:system "$WEBVIEW_DIR/Roboto-Regular.ttf" "$WEBVIEW_DIR/font_fallback.xml" "$WEBVIEW_DIR/fonts.xml" 2>/dev/null
    chcon -h u:object_r:theme_data_file:s0 "$WEBVIEW_DIR/Roboto-Regular.ttf" "$WEBVIEW_DIR/font_fallback.xml" "$WEBVIEW_DIR/fonts.xml" 2>/dev/null
fi
