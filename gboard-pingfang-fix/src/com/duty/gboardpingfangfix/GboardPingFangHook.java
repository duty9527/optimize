package com.duty.gboardpingfangfix;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.widget.TextView;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Unifies GboardWu (dev.jason.com.google.android.inputmethod.latin) Chinese candidates and
 * Latin QWERTY key labels to PingFang UI SC Regular (wght=330) while preserving EmojiCompat
 * (Noto_COLR_Emoji_Compat), NotoColorEmoji, symbols, and monospace fonts.
 */
public class GboardPingFangHook implements IXposedHookLoadPackage {
    private static final String TAG = "GboardPingFangFix";
    private static final String TARGET_PKG = "dev.jason.com.google.android.inputmethod.latin";
    private static final String FONT_PATH = "/system/fonts/Roboto-Regular.ttf";

    private static final int WGHT_REGULAR = 330;
    private static final int WGHT_BOLD = 420;

    private static volatile boolean sInitialized = false;
    private static Typeface sRegular;
    private static Typeface sRegularItalic;
    private static Typeface sBold;
    private static Typeface sBoldItalic;

    // Preserve EmojiCompat / color-emoji / symbol custom Typefaces built via CustomFallbackBuilder
    private static final Set<Typeface> sPreserved =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final WeakHashMap<Object, Boolean> sBuilderIsEmojiOrNonText = new WeakHashMap<>();

    private static final ThreadLocal<Boolean> sInHook = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        if (!initTypefaces()) {
            XposedBridge.log(TAG + ": failed to initialize PingFang typefaces, skipping hooks");
            return;
        }
        hookCustomFallbackBuilder();
        hookTypefaceCreate();
        hookPaintAndTextView();
        XposedBridge.log(TAG + ": active in " + lpparam.processName
                + " (regular wght=" + WGHT_REGULAR + ", bold wght=" + WGHT_BOLD + ")");
    }

    private static boolean initTypefaces() {
        if (sInitialized) {
            return sRegular != null;
        }
        sInHook.set(Boolean.TRUE);
        try {
            File fontFile = new File(FONT_PATH);
            if (!fontFile.exists()) {
                XposedBridge.log(TAG + ": font file missing: " + FONT_PATH);
                return false;
            }
            Font regularFont = new Font.Builder(fontFile)
                    .setFontVariationSettings("'wght' " + WGHT_REGULAR)
                    .setWeight(400)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build();
            Font boldFont = new Font.Builder(fontFile)
                    .setFontVariationSettings("'wght' " + WGHT_BOLD)
                    .setWeight(700)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .build();
            FontFamily regularFamily = new FontFamily.Builder(regularFont).build();
            FontFamily boldFamily = new FontFamily.Builder(boldFont).build();

            sRegular = new Typeface.CustomFallbackBuilder(regularFamily)
                    .setSystemFallback("sans-serif")
                    .setStyle(new FontStyle(400, FontStyle.FONT_SLANT_UPRIGHT))
                    .build();
            sRegularItalic = new Typeface.CustomFallbackBuilder(regularFamily)
                    .setSystemFallback("sans-serif")
                    .setStyle(new FontStyle(400, FontStyle.FONT_SLANT_ITALIC))
                    .build();
            sBold = new Typeface.CustomFallbackBuilder(boldFamily)
                    .setSystemFallback("sans-serif")
                    .setStyle(new FontStyle(700, FontStyle.FONT_SLANT_UPRIGHT))
                    .build();
            sBoldItalic = new Typeface.CustomFallbackBuilder(boldFamily)
                    .setSystemFallback("sans-serif")
                    .setStyle(new FontStyle(700, FontStyle.FONT_SLANT_ITALIC))
                    .build();
            sInitialized = true;
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": initTypefaces error: " + t);
            return false;
        } finally {
            sInHook.set(Boolean.FALSE);
        }
    }

    private static boolean isOurTypeface(Typeface tf) {
        return tf == sRegular || tf == sRegularItalic || tf == sBold || tf == sBoldItalic;
    }

    private static Typeface pickForStyle(int style) {
        boolean bold = (style & Typeface.BOLD) != 0;
        boolean italic = (style & Typeface.ITALIC) != 0;
        if (bold && italic) return sBoldItalic;
        if (bold) return sBold;
        if (italic) return sRegularItalic;
        return sRegular;
    }

    private static Typeface pickForWeight(int weight, boolean italic) {
        if (weight >= 600) {
            return italic ? sBoldItalic : sBold;
        }
        return italic ? sRegularItalic : sRegular;
    }

    private static boolean isSpecialFontFamily(FontFamily family) {
        if (family == null || family.getSize() <= 0) {
            return true;
        }
        try {
            Font f = family.getFont(0);
            File file = f.getFile();
            if (file != null) {
                String name = file.getName().toLowerCase();
                if (name.contains("emoji") || name.contains("symbol") || name.contains("mono")
                        || name.contains("icon") || name.contains("serif")) {
                    return true;
                }
            }
            ByteBuffer buf = f.getBuffer();
            if (buf != null && buf.capacity() >= 28) {
                // Inspect SFNT table directory for color-emoji tables (COLR/CBDT/CBLC/sbix/SVG )
                int numTables = ((buf.get(4) & 0xFF) << 8) | (buf.get(5) & 0xFF);
                int maxCheck = Math.min(numTables, 64);
                if (12 + maxCheck * 16 <= buf.capacity()) {
                    for (int i = 0; i < maxCheck; i++) {
                        int off = 12 + i * 16;
                        int tag = ((buf.get(off) & 0xFF) << 24)
                                | ((buf.get(off + 1) & 0xFF) << 16)
                                | ((buf.get(off + 2) & 0xFF) << 8)
                                | (buf.get(off + 3) & 0xFF);
                        // COLR, CBDT, CBLC, sbix, 'SVG '
                        if (tag == 0x434F4C52 || tag == 0x43424454 || tag == 0x43424C43
                                || tag == 0x73626978 || tag == 0x53564720) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            return true;
        }
        return false;
    }

    private static void hookCustomFallbackBuilder() {
        try {
            XposedHelpers.findAndHookConstructor(
                    Typeface.CustomFallbackBuilder.class,
                    FontFamily.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            FontFamily family = (FontFamily) param.args[0];
                            boolean special = isSpecialFontFamily(family);
                            synchronized (sBuilderIsEmojiOrNonText) {
                                sBuilderIsEmojiOrNonText.put(param.thisObject, special);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    Typeface.CustomFallbackBuilder.class,
                    "build",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Typeface res = (Typeface) param.getResult();
                            if (res == null || isOurTypeface(res)) return;
                            Boolean special;
                            synchronized (sBuilderIsEmojiOrNonText) {
                                special = sBuilderIsEmojiOrNonText.get(param.thisObject);
                            }
                            if (Boolean.TRUE.equals(special)) {
                                sPreserved.add(res);
                                return;
                            }
                            // Replace GMS Google Sans / Google Sans Text / generic downloaded text fonts
                            param.setResult(pickForWeight(res.getWeight(), res.isItalic()));
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookCustomFallbackBuilder error: " + t);
        }
    }

    private static boolean shouldReplaceFamilyName(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase();
        if (lower.contains("mono") || lower.contains("cursive") || lower.contains("casual")
                || lower.contains("emoji") || lower.contains("symbol")
                || (lower.contains("serif") && !lower.contains("sans"))) {
            return false;
        }
        return true;
    }

    private static boolean shouldReplaceTypeface(Typeface tf) {
        if (tf == null) return true;
        if (isOurTypeface(tf)) return false;
        if (sPreserved.contains(tf)) return false;
        if (tf == Typeface.MONOSPACE || tf == Typeface.SERIF) return false;
        return true;
    }

    private static void hookTypefaceCreate() {
        try {
            XposedHelpers.findAndHookMethod(
                    Typeface.class,
                    "create",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            String family = (String) param.args[0];
                            int style = (Integer) param.args[1];
                            if (shouldReplaceFamilyName(family)) {
                                param.setResult(pickForStyle(style));
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    Typeface.class,
                    "create",
                    Typeface.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Typeface base = (Typeface) param.args[0];
                            int style = (Integer) param.args[1];
                            if (isOurTypeface(base) || shouldReplaceTypeface(base)) {
                                param.setResult(pickForStyle(style));
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    Typeface.class,
                    "create",
                    Typeface.class,
                    int.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Typeface base = (Typeface) param.args[0];
                            int weight = (Integer) param.args[1];
                            boolean italic = (Boolean) param.args[2];
                            if (isOurTypeface(base) || shouldReplaceTypeface(base)) {
                                param.setResult(pickForWeight(weight, italic));
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookTypefaceCreate error: " + t);
        }
    }

    private static void hookPaintAndTextView() {
        try {
            // Ensure freshly allocated Paint / TextPaint uses PingFang Regular instead of null (global wght=380)
            XposedHelpers.findAndHookConstructor(
                    Paint.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Paint p = (Paint) param.thisObject;
                            if (p.getTypeface() == null) {
                                sInHook.set(Boolean.TRUE);
                                try {
                                    p.setTypeface(sRegular);
                                } finally {
                                    sInHook.set(Boolean.FALSE);
                                }
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    Paint.class,
                    "setTypeface",
                    Typeface.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Typeface tf = (Typeface) param.args[0];
                            if (tf == null) {
                                param.args[0] = sRegular;
                            } else if (shouldReplaceTypeface(tf)) {
                                param.args[0] = pickForWeight(tf.getWeight(), tf.isItalic());
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    TextView.class,
                    "setTypeface",
                    Typeface.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInHook.get())) return;
                            Typeface tf = (Typeface) param.args[0];
                            int style = (Integer) param.args[1];
                            if (tf == null || isOurTypeface(tf) || shouldReplaceTypeface(tf)) {
                                param.args[0] = pickForStyle(style);
                                param.args[1] = Typeface.NORMAL;
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookPaintAndTextView error: " + t);
        }
    }
}
