package com.encox.hyperos.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Pure Android SDK custom widgets matching HyperOS 4 native controls.
 */
public final class HyperWidgets {
    private HyperWidgets() {}

    /**
     * Crisp vector chevron icon (left back arrow or right row disclosure arrow).
     */
    public static final class ChevronView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final boolean pointLeft;

        public ChevronView(Context ctx, boolean pointLeft, int color, float strokeDp) {
            super(ctx);
            this.pointLeft = pointLeft;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(HyperTheme.dpF(ctx, strokeDp));
            paint.setColor(color);
        }

        public void setColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float arm = Math.min(w, h) * 0.24f;
            path.reset();
            if (pointLeft) {
                path.moveTo(cx + arm * 0.55f, cy - arm);
                path.lineTo(cx - arm * 0.55f, cy);
                path.lineTo(cx + arm * 0.55f, cy + arm);
            } else {
                path.moveTo(cx - arm * 0.45f, cy - arm * 0.85f);
                path.lineTo(cx + arm * 0.45f, cy);
                path.lineTo(cx - arm * 0.45f, cy + arm * 0.85f);
            }
            canvas.drawPath(path, paint);
        }
    }

    /**
     * HyperOS 4 capsule toggle switch (smooth sliding thumb, no programmatic callback loop).
     */
    public static final class HyperSwitchView extends View {
        public interface OnToggleListener {
            void onToggle(boolean checked);
        }

        private final HyperTheme theme;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();

        private boolean checked;
        private float progress;
        private ValueAnimator animator;
        private OnToggleListener listener;

        public HyperSwitchView(Context ctx, HyperTheme theme) {
            super(ctx);
            this.theme = theme;
            thumbPaint.setColor(0xFFFFFFFF);
            setClickable(true);
            setFocusable(true);
            super.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    boolean next = !checked;
                    setChecked(next, true);
                    if (listener != null) {
                        listener.onToggle(next);
                    }
                }
            });
        }

        public void setOnToggleListener(OnToggleListener l) {
            this.listener = l;
        }

        public boolean isChecked() {
            return checked;
        }

        public void setChecked(boolean value, boolean animate) {
            if (this.checked == value && animator == null) {
                float target = value ? 1f : 0f;
                if (Math.abs(progress - target) < 0.001f) {
                    return;
                }
            }
            this.checked = value;
            float target = value ? 1f : 0f;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            if (!animate) {
                progress = target;
                invalidate();
                return;
            }
            animator = ValueAnimator.ofFloat(progress, target);
            animator.setDuration(160L);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    progress = ((Float) animation.getAnimatedValue()).floatValue();
                    invalidate();
                }
            });
            animator.start();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = HyperTheme.dp(getContext(), 48f);
            int h = HyperTheme.dp(getContext(), 27f);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float r = h * 0.5f;
            trackRect.set(0f, 0f, w, h);
            trackPaint.setColor(blendColor(theme.switchOffBg, HyperTheme.ACCENT, progress));
            canvas.drawRoundRect(trackRect, r, r, trackPaint);

            float pad = HyperTheme.dpF(getContext(), 3.2f);
            float thumbR = r - pad;
            float minCx = pad + thumbR;
            float maxCx = w - pad - thumbR;
            float cx = minCx + (maxCx - minCx) * progress;
            thumbPaint.setAlpha(isEnabled() ? 255 : 150);
            canvas.drawCircle(cx, r, thumbR, thumbPaint);
        }

        private static int blendColor(int c1, int c2, float t) {
            float inv = 1f - t;
            int a = Math.round(((c1 >>> 24) & 0xFF) * inv + ((c2 >>> 24) & 0xFF) * t);
            int r = Math.round(((c1 >>> 16) & 0xFF) * inv + ((c2 >>> 16) & 0xFF) * t);
            int g = Math.round(((c1 >>> 8) & 0xFF) * inv + ((c2 >>> 8) & 0xFF) * t);
            int b = Math.round((c1 & 0xFF) * inv + (c2 & 0xFF) * t);
            return (a << 24) | (r << 16) | (g << 8) | b;
        }
    }

    /**
     * HyperOS 4 segmented capsule selector (used for 4-mode ANC, 3-mode EQ, and L/R gesture tab).
     */
    public static final class SegmentedCapsuleView extends LinearLayout {
        public interface OnSegmentSelectListener {
            void onSelect(int value);
        }

        private final HyperTheme theme;
        private final int[] values;
        private final TextView[] tabs;
        private int selectedValue;
        private OnSegmentSelectListener listener;

        public SegmentedCapsuleView(Context ctx, HyperTheme theme, String[] labels, final int[] values, int initialValue) {
            super(ctx);
            this.theme = theme;
            this.values = values;
            this.selectedValue = initialValue;
            this.tabs = new TextView[labels.length];

            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = HyperTheme.dp(ctx, 4f);
            setPadding(pad, pad, pad, pad);
            setBackground(theme.roundedRect(ctx, theme.trackBg, 15f));

            for (int i = 0; i < labels.length; i++) {
                final int val = values[i];
                TextView tv = new TextView(ctx);
                tv.setText(labels[i]);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                int vPad = HyperTheme.dp(ctx, 9f);
                tv.setPadding(HyperTheme.dp(ctx, 4f), vPad, HyperTheme.dp(ctx, 4f), vPad);

                LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) {
                    lp.leftMargin = HyperTheme.dp(ctx, 3f);
                }
                tv.setOnClickListener(new OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (listener != null) {
                            listener.onSelect(val);
                        }
                    }
                });
                tabs[i] = tv;
                addView(tv, lp);
            }
            applyVisualState();
        }

        public void setOnSegmentSelectListener(OnSegmentSelectListener l) {
            this.listener = l;
        }

        public int getSelectedValue() {
            return selectedValue;
        }

        public void setSelectedValue(int value) {
            if (this.selectedValue == value) {
                return;
            }
            this.selectedValue = value;
            applyVisualState();
        }

        private void applyVisualState() {
            Context ctx = getContext();
            for (int i = 0; i < tabs.length; i++) {
                boolean active = values[i] == selectedValue;
                TextView tv = tabs[i];
                if (active) {
                    tv.setBackground(theme.roundedRect(ctx, HyperTheme.ACCENT, 11.5f));
                    tv.setTextColor(0xFFFFFFFF);
                    tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                } else {
                    tv.setBackground(theme.rippleRounded(ctx, 0, 11.5f));
                    tv.setTextColor(theme.textSecondary);
                    tv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                }
            }
        }
    }

    /**
     * Circular ring gauge + percentage + vector lightning charging indicator + short label
     * for Left / Right / Case battery display. Displays "--" when level <= 0.
     */
    public static final class BatteryColumnView extends LinearLayout {
        private final RingGaugeView ringView;
        private final TextView labelView;

        public BatteryColumnView(Context ctx, HyperTheme theme, String label) {
            super(ctx);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);

            ringView = new RingGaugeView(ctx, theme);
            int ringSize = HyperTheme.dp(ctx, 68f);
            addView(ringView, new LayoutParams(ringSize, ringSize));

            labelView = new TextView(ctx);
            labelView.setText(label);
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            labelView.setTextColor(theme.textSecondary);
            labelView.setGravity(Gravity.CENTER);
            labelView.setSingleLine(true);
            LayoutParams lp = new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = HyperTheme.dp(ctx, 8f);
            addView(labelView, lp);
        }

        public void updateBattery(int level, boolean charging) {
            ringView.setBattery(level, charging);
        }
    }

    private static final class RingGaugeView extends View {
        private final HyperTheme theme;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boltPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private final Path boltPath = new Path();

        private int level = -1;
        private boolean charging = false;

        RingGaugeView(Context ctx, HyperTheme theme) {
            super(ctx);
            this.theme = theme;
            float stroke = HyperTheme.dpF(ctx, 5.5f);

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(stroke);
            trackPaint.setColor(theme.trackBg);

            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(stroke);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);

            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            textPaint.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 14.5f, ctx.getResources().getDisplayMetrics()));

            boltPaint.setStyle(Paint.Style.FILL);
            boltPaint.setColor(HyperTheme.SUCCESS);
        }

        void setBattery(int level, boolean charging) {
            int normalized = (level > 0 && level <= 100) ? level : -1;
            boolean chg = normalized > 0 && charging;
            if (this.level == normalized && this.charging == chg) {
                return;
            }
            this.level = normalized;
            this.charging = chg;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float pad = trackPaint.getStrokeWidth() * 0.75f;
            arcRect.set(pad, pad, w - pad, h - pad);

            canvas.drawOval(arcRect, trackPaint);

            boolean valid = level > 0 && level <= 100;
            if (valid) {
                if (charging) {
                    arcPaint.setColor(HyperTheme.SUCCESS);
                } else if (level <= 20) {
                    arcPaint.setColor(HyperTheme.DANGER);
                } else {
                    arcPaint.setColor(HyperTheme.ACCENT);
                }
                float sweep = 360f * (level / 100f);
                canvas.drawArc(arcRect, -90f, sweep, false, arcPaint);
            }

            String text = valid ? (level + "%") : "--";
            textPaint.setColor(valid ? theme.textPrimary : theme.textTertiary);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textCenterY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            if (charging) {
                textCenterY -= HyperTheme.dpF(getContext(), 4.5f);
            }
            canvas.drawText(text, w * 0.5f, textCenterY, textPaint);

            if (charging) {
                float cx = w * 0.5f;
                float cy = h * 0.5f + HyperTheme.dpF(getContext(), 11.5f);
                float s = HyperTheme.dpF(getContext(), 4.8f);
                boltPath.reset();
                boltPath.moveTo(cx + s * 0.22f, cy - s);
                boltPath.lineTo(cx - s * 0.65f, cy + s * 0.12f);
                boltPath.lineTo(cx - s * 0.05f, cy + s * 0.12f);
                boltPath.lineTo(cx - s * 0.25f, cy + s);
                boltPath.lineTo(cx + s * 0.65f, cy - s * 0.12f);
                boltPath.lineTo(cx + s * 0.05f, cy - s * 0.12f);
                boltPath.close();
                canvas.drawPath(boltPath, boltPaint);
            }
        }
    }
}
