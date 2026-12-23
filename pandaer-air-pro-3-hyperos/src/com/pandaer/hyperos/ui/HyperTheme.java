package com.pandaer.hyperos.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;

/**
 * HyperOS 4 light/dark color tokens, unit conversions, and rounded Drawable factories.
 */
public final class HyperTheme {
    public static final int ACCENT = 0xFF3482FF;
    public static final int ACCENT_PRESSED = 0xFF256EE6;
    public static final int DANGER = 0xFFFF453A;
    public static final int SUCCESS = 0xFF28C76F;

    public final boolean dark;
    public final int pageBg;
    public final int cardBg;
    public final int trackBg;
    public final int switchOffBg;
    public final int textPrimary;
    public final int textSecondary;
    public final int textTertiary;
    public final int divider;
    public final int ripple;
    public final int accentSoftBg;
    public final int dangerSoftBg;

    private HyperTheme(boolean dark) {
        this.dark = dark;
        if (dark) {
            this.pageBg = 0xFF000000;
            this.cardBg = 0xFF1C1C1E;
            this.trackBg = 0xFF2C2C2E;
            this.switchOffBg = 0xFF39393D;
            this.textPrimary = 0xFFF2F2F7;
            this.textSecondary = 0xFF98989F;
            this.textTertiary = 0xFF636366;
            this.divider = 0x1AFFFFFF;
            this.ripple = 0x22FFFFFF;
            this.accentSoftBg = 0x293482FF;
            this.dangerSoftBg = 0x29FF453A;
        } else {
            this.pageBg = 0xFFF7F7F7;
            this.cardBg = 0xFFFFFFFF;
            this.trackBg = 0xFFF0F2F6;
            this.switchOffBg = 0xFFE0E2E8;
            this.textPrimary = 0xFF191919;
            this.textSecondary = 0xFF757880;
            this.textTertiary = 0xFFA8ABB3;
            this.divider = 0x12000000;
            this.ripple = 0x14000000;
            this.accentSoftBg = 0x1A3482FF;
            this.dangerSoftBg = 0x1AFF453A;
        }
    }

    public static HyperTheme from(Context ctx) {
        int mask = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return new HyperTheme(mask == Configuration.UI_MODE_NIGHT_YES);
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static float dpF(Context ctx, float dp) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics());
    }

    public GradientDrawable roundedRect(Context ctx, int color, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(color);
        gd.setCornerRadius(dpF(ctx, radiusDp));
        return gd;
    }

    public GradientDrawable cardBackground(Context ctx) {
        return roundedRect(ctx, cardBg, 20f);
    }

    public Drawable rippleRounded(Context ctx, int fillColor, float radiusDp) {
        GradientDrawable content = fillColor == 0 ? null : roundedRect(ctx, fillColor, radiusDp);
        GradientDrawable mask = roundedRect(ctx, 0xFFFFFFFF, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }
}
