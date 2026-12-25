package com.duty.iosstatusbar;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.lang.reflect.Field;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * iOS-style Status Bar typography & cellular network type display for HyperOS 4 (Xiaomi 15 / Android 17).
 *
 * 1. Clock weight: restores and strengthens MiuiClock weight on PingFang UI SC VF (wght=540) to match
 *    iPhone SF Pro Semibold status bar time, unaffected by MiuiConfigs.applyStatusBarTypeface's "mipro"
 *    family-name check.
 * 2. Cellular network type (5G / 4G / 5GA / 4G+ / 5G+): enables HyperOS's native standalone TextView
 *    pipeline (OperatorConfig.showMobileDataTypeSingle = true, showSpecial5GIcon = false), hides the old
 *    top-left corner badge (mobile_type / mobile_special_5G), moves mobile_type_single to the right of
 *    the 4 signal bars, applies crisp iPhone-proportioned weight/cap-height/margins, and aligns its
 *    visual baseline flush with the bottom of the signal bars.
 *
 * Designed to coexist cleanly with com.duty.voltehider regardless of LSPosed hook invocation order.
 */
public final class IosStatusBarModule implements IXposedHookLoadPackage {
    private static final String TAG = "IosStatusBar";
    private static final String SYSUI_PKG = "com.android.systemui";

    // PingFang UI SC variable font (hardlinked at MiSansVF.ttf / Roboto-Regular.ttf, wght 150..700).
    private static final String PRIMARY_VF_PATH = "/system/fonts/MiSansVF.ttf";
    private static final String FALLBACK_VF_PATH = "/system/fonts/Roboto-Regular.ttf";

    // Tuned pixel-by-pixel against native macOS iPhone Mirroring capture (11:37 & 5G).
    private static final int CLOCK_WGHT = 465;
    private static final int NET_TYPE_WGHT = 515;

    // Geometry matching IphoneSignalDrawable (20x20 viewport: bars bottom=16.026, maxH=12.052).
    private static final float SIGNAL_BAR_MAX_H_RATIO = 12.052f / 20.0f;   // 0.6026
    // iPhone 5G bottom sits ~1px above signal bar bottom (optically centered between bars & battery).
    private static final float NET_TYPE_BOTTOM_RATIO = 15.65f / 20.0f;     // ~50.9px in 65px box
    // Larger, punchier iPhone-proportioned cap height (~34.5px on 39px bar / 41px battery).
    private static final float NET_TYPE_CAP_TO_BAR_RATIO = 0.88f;
    // Symmetric 1:1 horizontal gaps around 5G/4G/5GA (~19px left after bar 4, ~19px right before battery).
    private static final float NET_MARGIN_START_RATIO = 0.19f;
    private static final float NET_MARGIN_END_RATIO = 0.14f;
    private static final float NET_LETTER_SPACING_NORMAL = -0.01f;
    private static final float NET_LETTER_SPACING_LONG = -0.025f;

    // Fallback resource IDs for HyperOS 4.0.8.0.XOCEUXM (resolved dynamically first).
    private static final int FALLBACK_ID_MOBILE_TYPE_SINGLE = 0x7f0b07a2;
    private static final int FALLBACK_ID_MOBILE_TYPE = 0x7f0b07a0;
    private static final int FALLBACK_ID_MOBILE_SPECIAL_5G = 0x7f0b0799;
    private static final int FALLBACK_ID_MOBILE_SIGNAL_CONTAINER = 0x7f0b0797;
    private static final int FALLBACK_ID_CLOCK = 0x7f0b027d;
    private static final int FALLBACK_ID_KEYGUARD_CLOCK = 0x7f0b05e6;
    private static final int FALLBACK_ID_HORIZONTAL_TIME = 0x7f0b0556;
    private static final int FALLBACK_ID_BIG_TIME = 0x7f0b0196;
    private static final int FALLBACK_ID_DATE_TIME = 0x7f0b0354;
    private static final int FALLBACK_ID_HORIZONTAL_DATE_TIME = 0x7f0b0554;

    private static final String MIUI_CLOCK_CLASS = "com.android.systemui.statusbar.views.MiuiClock";
    private static final String HEADER_CLOCK_CLASS = "com.android.systemui.statusbar.views.MiuiNotificationHeaderClock";
    private static final String MIUI_CONFIGS_CLASS = "com.miui.utils.configs.MiuiConfigs";
    private static final String OPERATOR_POLICY_CLASS = "com.android.systemui.MiuiOperatorCustomizedPolicy";
    private static final String MOBILE_BINDER_CLASS = "com.android.systemui.statusbar.pipeline.mobile.ui.binder.MiuiMobileIconBinder";
    private static final String ANIMATOR_TEXT_CLASS = "com.android.systemui.statusbar.views.MobileSignalAnimatorTextView";

    private static final Object ID_LOCK = new Object();
    private static volatile boolean sIdsResolved;
    private static volatile int sIdMobileTypeSingle = FALLBACK_ID_MOBILE_TYPE_SINGLE;
    private static volatile int sIdMobileType = FALLBACK_ID_MOBILE_TYPE;
    private static volatile int sIdMobileSpecial5G = FALLBACK_ID_MOBILE_SPECIAL_5G;
    private static volatile int sIdMobileSignalContainer = FALLBACK_ID_MOBILE_SIGNAL_CONTAINER;
    private static volatile int sIdClock = FALLBACK_ID_CLOCK;
    private static volatile int sIdKeyguardClock = FALLBACK_ID_KEYGUARD_CLOCK;
    private static volatile int sIdHorizontalTime = FALLBACK_ID_HORIZONTAL_TIME;
    private static volatile int sIdPadClock = 0;
    private static volatile int sIdBigTime = FALLBACK_ID_BIG_TIME;
    private static volatile int sIdDateTime = FALLBACK_ID_DATE_TIME;
    private static volatile int sIdHorizontalDateTime = FALLBACK_ID_HORIZONTAL_DATE_TIME;
    private static volatile int sDimenIconHeight = 0;

    private static volatile Typeface sClockTypeface;
    private static volatile Typeface sNetTypeTypeface;
    private static volatile float sNetCapPerTextSizePx = 0f;
    private static volatile Class<?> sMiuiClockClass;
    private static volatile Class<?> sHeaderClockClass;
    private static volatile Field sClockModeField;
    private static volatile Field sFieldShowSingle;
    private static volatile Field sFieldShowSpecial5G;

    private static final ThreadLocal<Boolean> sApplyingClockTf = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };
    private static final ThreadLocal<Boolean> sApplyingNetTf = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };
    private static final ThreadLocal<Boolean> sApplyingNetSize = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static int sOpConfigLogs;
    private static int sClockLogs;
    private static int sNetLogs;
    private static int sErrorLogs;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSUI_PKG.equals(lpparam.packageName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        initTypefaces();
        initClockClasses(cl);
        log("Loaded in " + lpparam.processName
                + " clockWght=" + CLOCK_WGHT + " netWght=" + NET_TYPE_WGHT
                + " capRatio=" + String.format("%.4f", sNetCapPerTextSizePx));

        hookOperatorConfig(cl);
        hookMobileBinder(cl);
        hookAnimatorTextCopy(cl);
        hookStatusBarTypeface(cl);
        hookMiuiClockAttach();
        hookViewVisibility();
        hookTextViewHooks();
    }

    private static void initTypefaces() {
        sClockTypeface = buildVfTypeface(CLOCK_WGHT, 600);
        sNetTypeTypeface = buildVfTypeface(NET_TYPE_WGHT, 600);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(sNetTypeTypeface);
        p.setTextSize(100f);
        Rect r = new Rect();
        p.getTextBounds("5G", 0, 2, r);
        sNetCapPerTextSizePx = r.height() > 0 ? (r.height() / 100f) : 0.72f;
    }

    private static Typeface buildVfTypeface(int wght, int fallbackWeight) {
        String[] paths = {PRIMARY_VF_PATH, FALLBACK_VF_PATH};
        for (String path : paths) {
            try {
                File f = new File(path);
                if (f.isFile() && f.canRead()) {
                    Typeface tf = new Typeface.Builder(f)
                            .setFontVariationSettings("'wght' " + wght)
                            .build();
                    if (tf != null) {
                        return tf;
                    }
                }
            } catch (Throwable t) {
                logError("buildVfTypeface(" + path + ", " + wght + ")", t);
            }
        }
        try {
            return Typeface.create(Typeface.SANS_SERIF, fallbackWeight, false);
        } catch (Throwable t) {
            return Typeface.DEFAULT_BOLD;
        }
    }

    private static void initClockClasses(ClassLoader cl) {
        try {
            sMiuiClockClass = XposedHelpers.findClass(MIUI_CLOCK_CLASS, cl);
            try {
                Field f = sMiuiClockClass.getDeclaredField("mClockMode");
                f.setAccessible(true);
                sClockModeField = f;
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            logError("find MiuiClock", t);
        }
        try {
            sHeaderClockClass = XposedHelpers.findClass(HEADER_CLOCK_CLASS, cl);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureIdsResolved(Context ctx) {
        if (sIdsResolved || ctx == null) {
            return;
        }
        synchronized (ID_LOCK) {
            if (sIdsResolved) {
                return;
            }
            try {
                Resources res = ctx.getResources();
                if (res == null) {
                    return;
                }
                int id;
                if ((id = res.getIdentifier("mobile_type_single", "id", SYSUI_PKG)) != 0) sIdMobileTypeSingle = id;
                if ((id = res.getIdentifier("mobile_type", "id", SYSUI_PKG)) != 0) sIdMobileType = id;
                if ((id = res.getIdentifier("mobile_special_5G", "id", SYSUI_PKG)) != 0) sIdMobileSpecial5G = id;
                if ((id = res.getIdentifier("mobile_signal_container", "id", SYSUI_PKG)) != 0) sIdMobileSignalContainer = id;
                if ((id = res.getIdentifier("clock", "id", SYSUI_PKG)) != 0) sIdClock = id;
                if ((id = res.getIdentifier("keyguard_clock", "id", SYSUI_PKG)) != 0) sIdKeyguardClock = id;
                if ((id = res.getIdentifier("horizontal_time", "id", SYSUI_PKG)) != 0) sIdHorizontalTime = id;
                if ((id = res.getIdentifier("pad_clock", "id", SYSUI_PKG)) != 0) sIdPadClock = id;
                if ((id = res.getIdentifier("big_time", "id", SYSUI_PKG)) != 0) sIdBigTime = id;
                if ((id = res.getIdentifier("date_time", "id", SYSUI_PKG)) != 0) sIdDateTime = id;
                if ((id = res.getIdentifier("horizontal_date_time", "id", SYSUI_PKG)) != 0) sIdHorizontalDateTime = id;
                sDimenIconHeight = res.getIdentifier("status_bar_icon_height", "dimen", SYSUI_PKG);
                sIdsResolved = true;
                log("Resolved IDs: single=0x" + Integer.toHexString(sIdMobileTypeSingle)
                        + " type=0x" + Integer.toHexString(sIdMobileType)
                        + " clock=0x" + Integer.toHexString(sIdClock)
                        + " kgClock=0x" + Integer.toHexString(sIdKeyguardClock));
            } catch (Throwable t) {
                logError("ensureIdsResolved", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. Force HyperOS OperatorConfig standalone cellular type mode
    // -------------------------------------------------------------------------
    private static void hookOperatorConfig(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(OPERATOR_POLICY_CLASS, cl);
            XposedBridge.hookAllMethods(cls, "getMiuiOperatorConfig", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object cfg = param.getResult();
                        if (cfg == null) {
                            return;
                        }
                        if (sFieldShowSingle == null) {
                            Field f1 = cfg.getClass().getDeclaredField("showMobileDataTypeSingle");
                            f1.setAccessible(true);
                            sFieldShowSingle = f1;
                        }
                        if (sFieldShowSpecial5G == null) {
                            Field f2 = cfg.getClass().getDeclaredField("showSpecial5GIcon");
                            f2.setAccessible(true);
                            sFieldShowSpecial5G = f2;
                        }
                        sFieldShowSingle.setBoolean(cfg, true);
                        sFieldShowSpecial5G.setBoolean(cfg, false);
                        if (sOpConfigLogs < 6) {
                            sOpConfigLogs++;
                            Object slot = (param.args != null && param.args.length > 0) ? param.args[0] : "?";
                            log("OperatorConfig slot=" + slot + " -> showMobileDataTypeSingle=true, showSpecial5GIcon=false");
                        }
                    } catch (Throwable t) {
                        logError("getMiuiOperatorConfig", t);
                    }
                }
            });
            log("Hooked MiuiOperatorCustomizedPolicy#getMiuiOperatorConfig");
        } catch (Throwable t) {
            logError("hookOperatorConfig", t);
        }
    }

    // -------------------------------------------------------------------------
    // 2. Bind & layout hooks for mobile_type_single right-of-signal placement
    // -------------------------------------------------------------------------
    private static void hookMobileBinder(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(MOBILE_BINDER_CLASS, cl);
            XposedBridge.hookAllMethods(cls, "bind", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof ViewGroup)) {
                            return;
                        }
                        ViewGroup root = (ViewGroup) param.args[0];
                        ensureIdsResolved(root.getContext());
                        View oldType = root.findViewById(sIdMobileType);
                        if (oldType != null && oldType.getVisibility() != View.GONE) {
                            oldType.setVisibility(View.GONE);
                        }
                        View old5G = root.findViewById(sIdMobileSpecial5G);
                        if (old5G != null && old5G.getVisibility() != View.GONE) {
                            old5G.setVisibility(View.GONE);
                        }
                        View v = root.findViewById(sIdMobileTypeSingle);
                        if (v instanceof TextView) {
                            TextView tv = (TextView) v;
                            ensureNetworkTypeOnRight(tv);
                            styleNetworkTypeView(tv);
                        }
                    } catch (Throwable t) {
                        logError("MiuiMobileIconBinder#bind", t);
                    }
                }
            });
            XposedBridge.hookAllMethods(cls, "access$bind$updateMobileLayoutParams", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length > 0 && (param.args[0] instanceof TextView)) {
                            TextView tv = (TextView) param.args[0];
                            ensureIdsResolved(tv.getContext());
                            if (isMobileTypeSingle(tv)) {
                                ensureNetworkTypeOnRight(tv);
                                styleNetworkTypeView(tv);
                            }
                        }
                    } catch (Throwable t) {
                        logError("updateMobileLayoutParams", t);
                    }
                }
            });
            log("Hooked MiuiMobileIconBinder");
        } catch (Throwable t) {
            logError("hookMobileBinder", t);
        }
    }

    private static void hookAnimatorTextCopy(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(ANIMATOR_TEXT_CLASS, cl);
            XposedBridge.hookAllMethods(cls, "copyView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof TextView) || !(param.getResult() instanceof TextView)) {
                            return;
                        }
                        TextView src = (TextView) param.thisObject;
                        if (!isMobileTypeSingle(src)) {
                            return;
                        }
                        TextView dst = (TextView) param.getResult();
                        dst.setIncludeFontPadding(src.getIncludeFontPadding());
                        dst.setLetterSpacing(src.getLetterSpacing());
                        dst.setPadding(src.getPaddingLeft(), src.getPaddingTop(),
                                src.getPaddingRight(), src.getPaddingBottom());
                        dst.setText(src.getText());
                    } catch (Throwable t) {
                        logError("copyView", t);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // 3. Status bar clock boldening (MiuiClock)
    // -------------------------------------------------------------------------
    private static void hookStatusBarTypeface(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(MIUI_CONFIGS_CLASS, cl);
            XposedBridge.hookAllMethods(cls, "applyStatusBarTypeface", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 2 || !(param.args[1] instanceof TextView[])) {
                            return;
                        }
                        TextView[] views = (TextView[]) param.args[1];
                        for (TextView tv : views) {
                            if (tv != null && isStatusBarTimeClock(tv)) {
                                applyClockTypeface(tv);
                            }
                        }
                    } catch (Throwable t) {
                        logError("applyStatusBarTypeface", t);
                    }
                }
            });
            log("Hooked MiuiConfigs#applyStatusBarTypeface");
        } catch (Throwable t) {
            logError("hookStatusBarTypeface", t);
        }
    }

    private static void hookMiuiClockAttach() {
        if (sMiuiClockClass == null) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(sMiuiClockClass, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof TextView) {
                            TextView tv = (TextView) param.thisObject;
                            if (isStatusBarTimeClock(tv)) {
                                applyClockTypeface(tv);
                            }
                        }
                    } catch (Throwable t) {
                        logError("MiuiClock#onAttachedToWindow", t);
                    }
                }
            });
            log("Hooked MiuiClock#onAttachedToWindow");
        } catch (Throwable t) {
            logError("hookMiuiClockAttach", t);
        }
    }

    // -------------------------------------------------------------------------
    // 4. Belt-and-suspenders View.setVisibility & order-independent TextView guards
    // -------------------------------------------------------------------------
    private static void hookViewVisibility() {
        try {
            XposedHelpers.findAndHookMethod(View.class, "setVisibility", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) {
                            return;
                        }
                        View v = (View) param.thisObject;
                        int id = v.getId();
                        if (id == View.NO_ID || id == 0) {
                            return;
                        }
                        if (!sIdsResolved) {
                            ensureIdsResolved(v.getContext());
                        }
                        if (id == sIdMobileType || id == sIdMobileSpecial5G) {
                            if (((Integer) param.args[0]).intValue() != View.GONE) {
                                param.args[0] = View.GONE;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("Hooked View#setVisibility (hide legacy corner mobile_type)");
        } catch (Throwable t) {
            logError("hookViewVisibility", t);
        }
    }

    private static void hookTextViewHooks() {
        // Intercept setTypeface(Typeface) and setTypeface(Typeface, int) so neither HyperOS nor VolteHider
        // can downgrade our PingFang VF weight on status bar clock or mobile_type_single.
        XC_MethodHook tfHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof TextView)) {
                        return;
                    }
                    TextView tv = (TextView) param.thisObject;
                    if (isMobileTypeSingle(tv)) {
                        if (!Boolean.TRUE.equals(sApplyingNetTf.get()) && sNetTypeTypeface != null) {
                            param.args[0] = sNetTypeTypeface;
                            if (param.args.length >= 2) {
                                param.args[1] = 0;
                            }
                        }
                        return;
                    }
                    if (isStatusBarTimeClock(tv)) {
                        if (!Boolean.TRUE.equals(sApplyingClockTf.get()) && sClockTypeface != null) {
                            param.args[0] = sClockTypeface;
                            if (param.args.length >= 2) {
                                param.args[1] = 0;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(TextView.class, "setTypeface", Typeface.class, tfHook);
            XposedHelpers.findAndHookMethod(TextView.class, "setTypeface", Typeface.class, int.class, tfHook);
            log("Hooked TextView#setTypeface");
        } catch (Throwable t) {
            logError("hookTextView#setTypeface", t);
        }

        // Intercept setTextSize(int, float) on mobile_type_single so VolteHider's 0.78 ratio or
        // HyperOS's setTextAppearance cannot override our exact 0.80 cap-height sizing.
        try {
            XposedHelpers.findAndHookMethod(TextView.class, "setTextSize", int.class, float.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof TextView)) {
                            return;
                        }
                        TextView tv = (TextView) param.thisObject;
                        if (isMobileTypeSingle(tv) && !Boolean.TRUE.equals(sApplyingNetSize.get())) {
                            int box = getSignalBoxPx(tv);
                            float wantPx = computeTargetNetTextSizePx(box);
                            param.args[0] = TypedValue.COMPLEX_UNIT_PX;
                            param.args[1] = wantPx;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("Hooked TextView#setTextSize");
        } catch (Throwable t) {
            logError("hookTextView#setTextSize", t);
        }

        // Re-apply layout, margins, vertical baseline alignment, and right-side order whenever network text updates.
        try {
            XposedHelpers.findAndHookMethod(TextView.class, "setText",
                    CharSequence.class, TextView.BufferType.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof TextView)) {
                                    return;
                                }
                                TextView tv = (TextView) param.thisObject;
                                if (!isMobileTypeSingle(tv)) {
                                    return;
                                }
                                ensureNetworkTypeOnRight(tv);
                                styleNetworkTypeView(tv);
                            } catch (Throwable t) {
                                logError("TextView#setText", t);
                            }
                        }
                    });
            log("Hooked TextView#setText");
        } catch (Throwable t) {
            logError("hookTextView#setText", t);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private static boolean isMobileTypeSingle(TextView tv) {
        int id = tv.getId();
        if (id == View.NO_ID || id == 0) {
            return false;
        }
        if (!sIdsResolved) {
            ensureIdsResolved(tv.getContext());
        }
        return id == sIdMobileTypeSingle;
    }

    private static boolean isStatusBarTimeClock(TextView tv) {
        if (sMiuiClockClass == null || !sMiuiClockClass.isInstance(tv)) {
            return false;
        }
        if (sHeaderClockClass != null && sHeaderClockClass.isInstance(tv)) {
            return false;
        }
        if (!sIdsResolved) {
            ensureIdsResolved(tv.getContext());
        }
        int id = tv.getId();
        if (id == sIdBigTime || id == sIdDateTime || id == sIdHorizontalDateTime) {
            return false;
        }
        if (id == sIdClock || id == sIdKeyguardClock || id == sIdHorizontalTime
                || (sIdPadClock != 0 && id == sIdPadClock)) {
            return true;
        }
        // Fallback for any other time-only status bar MiuiClock not explicitly excluded.
        if (sClockModeField != null) {
            try {
                return sClockModeField.getInt(tv) <= 0;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void applyClockTypeface(TextView tv) {
        if (sClockTypeface == null) {
            return;
        }
        if (sClockTypeface.equals(tv.getTypeface())) {
            return;
        }
        sApplyingClockTf.set(Boolean.TRUE);
        try {
            tv.setTypeface(sClockTypeface);
            if (sClockLogs < 8) {
                sClockLogs++;
                log("Applied bold clock typeface (wght=" + CLOCK_WGHT + ") to "
                        + tv.getClass().getSimpleName() + " id=" + idName(tv));
            }
        } finally {
            sApplyingClockTf.set(Boolean.FALSE);
        }
    }

    private static void ensureNetworkTypeOnRight(final TextView tv) {
        ViewParent p = tv.getParent();
        if (!(p instanceof ViewGroup)) {
            return;
        }
        final ViewGroup group = (ViewGroup) p;
        int count = group.getChildCount();
        if (count < 2 || group.getChildAt(count - 1) == tv) {
            return;
        }
        Runnable move = new Runnable() {
            @Override
            public void run() {
                try {
                    ViewParent curParent = tv.getParent();
                    if (!(curParent instanceof ViewGroup)) {
                        return;
                    }
                    ViewGroup g = (ViewGroup) curParent;
                    if (g.getChildCount() >= 2 && g.getChildAt(g.getChildCount() - 1) != tv) {
                        g.removeView(tv);
                        g.addView(tv);
                    }
                } catch (Throwable t) {
                    logError("moveNetworkTypeOnRight", t);
                }
            }
        };
        if (group.isInLayout()) {
            tv.post(move);
        } else {
            move.run();
        }
    }

    private static int getSignalBoxPx(TextView tv) {
        try {
            Resources res = tv.getResources();
            if (res != null && sDimenIconHeight != 0) {
                int px = res.getDimensionPixelSize(sDimenIconHeight);
                if (px > 0) {
                    return px;
                }
            }
        } catch (Throwable ignored) {
        }
        int h = tv.getHeight();
        return h > 0 ? h : 65;
    }

    private static float computeTargetNetTextSizePx(int box) {
        float wantCap = box * SIGNAL_BAR_MAX_H_RATIO * NET_TYPE_CAP_TO_BAR_RATIO;
        float ratio = sNetCapPerTextSizePx > 0.1f ? sNetCapPerTextSizePx : 0.72f;
        return wantCap / ratio;
    }

    private static void styleNetworkTypeView(TextView tv) {
        int box = getSignalBoxPx(tv);

        if (sNetTypeTypeface != null && !sNetTypeTypeface.equals(tv.getTypeface())) {
            sApplyingNetTf.set(Boolean.TRUE);
            try {
                tv.setTypeface(sNetTypeTypeface);
            } finally {
                sApplyingNetTf.set(Boolean.FALSE);
            }
        }

        if (tv.getIncludeFontPadding()) {
            tv.setIncludeFontPadding(false);
        }

        float wantSizePx = computeTargetNetTextSizePx(box);
        if (Math.abs(tv.getTextSize() - wantSizePx) > 0.25f) {
            sApplyingNetSize.set(Boolean.TRUE);
            try {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, wantSizePx);
            } finally {
                sApplyingNetSize.set(Boolean.FALSE);
            }
        }

        CharSequence text = tv.getText();
        float wantSpacing = (text != null && text.length() >= 3)
                ? NET_LETTER_SPACING_LONG
                : NET_LETTER_SPACING_NORMAL;
        if (Math.abs(tv.getLetterSpacing() - wantSpacing) > 0.001f) {
            tv.setLetterSpacing(wantSpacing);
        }

        // Align glyph bottom flush with the bottom of the 4 signal bars inside the `box`-tall container.
        int wantGravity = Gravity.TOP | Gravity.START;
        if (tv.getGravity() != wantGravity) {
            tv.setGravity(wantGravity);
        }

        Paint.FontMetricsInt fmi = tv.getPaint().getFontMetricsInt();
        Rect refBounds = new Rect();
        tv.getPaint().getTextBounds("5G", 0, 2, refBounds);
        float targetBottom = box * NET_TYPE_BOTTOM_RATIO;
        int padTop = Math.round(targetBottom + fmi.ascent - refBounds.bottom);
        if (padTop < 0) {
            padTop = 0;
        }
        int maxPad = Math.max(0, box - 12);
        if (padTop > maxPad) {
            padTop = maxPad;
        }
        if (tv.getPaddingLeft() != 0 || tv.getPaddingTop() != padTop
                || tv.getPaddingRight() != 0 || tv.getPaddingBottom() != 0) {
            tv.setPaddingRelative(0, padTop, 0, 0);
        }

        int marginStart = Math.round(box * NET_MARGIN_START_RATIO);
        int marginEnd = Math.round(box * NET_MARGIN_END_RATIO);
        ViewGroup.LayoutParams lp = tv.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            boolean changed = false;
            if (mlp.getMarginStart() != marginStart) {
                mlp.setMarginStart(marginStart);
                changed = true;
            }
            if (mlp.getMarginEnd() != marginEnd) {
                mlp.setMarginEnd(marginEnd);
                changed = true;
            }
            if (mlp.height != box && mlp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                mlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                changed = true;
            }
            if (mlp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) mlp;
                if (llp.gravity != Gravity.CENTER_VERTICAL) {
                    llp.gravity = Gravity.CENTER_VERTICAL;
                    changed = true;
                }
            }
            if (changed) {
                tv.setLayoutParams(mlp);
            }
        }

        if (sNetLogs < 8 && text != null && text.length() > 0) {
            sNetLogs++;
            log("Styled mobile_type_single text=\"" + text + "\" box=" + box
                    + "px size=" + String.format("%.1f", wantSizePx)
                    + "px padTop=" + padTop + "px margins=[" + marginStart + "," + marginEnd + "]");
        }
    }

    private static String idName(View v) {
        try {
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
            return "0x" + Integer.toHexString(v.getId());
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }

    private static void logError(String where, Throwable t) {
        if (sErrorLogs < 12) {
            sErrorLogs++;
            XposedBridge.log(TAG + ": ERROR in " + where + ": " + t);
            XposedBridge.log(t);
        }
    }
}
