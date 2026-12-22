package com.encox.hyperos.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * HyperOS 4 floating bottom-card dialogs for single-choice gesture selection
 * and multi-choice ANC hold-cycle selection (minimum 2 modes enforced).
 */
public final class HyperDialogs {
    private HyperDialogs() {}

    public interface SingleChoiceCallback {
        void onSelected(int value);
    }

    public interface MultiChoiceMaskCallback {
        /** Return true to accept and dismiss; false to keep dialog open. */
        boolean onConfirm(int mask);
    }

    public static Dialog showSingleChoice(
            Context ctx,
            final HyperTheme theme,
            String title,
            String[] labels,
            final int[] values,
            int currentValue,
            final SingleChoiceCallback callback) {

        final Dialog dialog = createFloatingBottomDialog(ctx);
        LinearLayout outer = buildSheetWrapper(ctx, theme, title);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < labels.length; i++) {
            final int val = values[i];
            boolean selected = val == currentValue;
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int hPad = HyperTheme.dp(ctx, 16f);
            int vPad = HyperTheme.dp(ctx, 14f);
            row.setPadding(hPad, vPad, hPad, vPad);
            row.setBackground(theme.rippleRounded(ctx, selected ? theme.accentSoftBg : 0, 14f));

            TextView tv = new TextView(ctx);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            tv.setTextColor(selected ? HyperTheme.ACCENT : theme.textPrimary);
            tv.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            CheckDotView dot = new CheckDotView(ctx, theme, selected, false);
            int dotSize = HyperTheme.dp(ctx, 22f);
            row.addView(dot, new LinearLayout.LayoutParams(dotSize, dotSize));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                rlp.topMargin = HyperTheme.dp(ctx, 4f);
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    dialog.dismiss();
                    if (callback != null) {
                        callback.onSelected(val);
                    }
                }
            });
            list.addView(row, rlp);
        }

        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = HyperTheme.dp(ctx, 8f);
        slp.bottomMargin = HyperTheme.dp(ctx, 14f);
        outer.addView(scroll, slp);

        TextView cancelBtn = createSheetButton(ctx, theme, "取消", false);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        outer.addView(cancelBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, HyperTheme.dp(ctx, 46f)));

        attachAndShow(ctx, dialog, outer);
        return dialog;
    }

    public static Dialog showMultiChoiceMask(
            Context ctx,
            final HyperTheme theme,
            String title,
            String[] labels,
            final int[] bitFlags,
            int initialMask,
            final MultiChoiceMaskCallback callback) {

        final Dialog dialog = createFloatingBottomDialog(ctx);
        LinearLayout outer = buildSheetWrapper(ctx, theme, title);

        final int[] workingMask = new int[]{initialMask};
        final CheckDotView[] dots = new CheckDotView[labels.length];
        final TextView[] texts = new TextView[labels.length];
        final LinearLayout[] rows = new LinearLayout[labels.length];

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final int bit = bitFlags[i];
            boolean checked = (workingMask[0] & bit) != 0;

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int hPad = HyperTheme.dp(ctx, 16f);
            int vPad = HyperTheme.dp(ctx, 14f);
            row.setPadding(hPad, vPad, hPad, vPad);
            row.setBackground(theme.rippleRounded(ctx, checked ? theme.accentSoftBg : 0, 14f));

            TextView tv = new TextView(ctx);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            tv.setTextColor(checked ? HyperTheme.ACCENT : theme.textPrimary);
            tv.setTypeface(Typeface.create(checked ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            CheckDotView dot = new CheckDotView(ctx, theme, checked, true);
            int dotSize = HyperTheme.dp(ctx, 22f);
            row.addView(dot, new LinearLayout.LayoutParams(dotSize, dotSize));

            rows[i] = row;
            texts[i] = tv;
            dots[i] = dot;

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    workingMask[0] ^= bit;
                    boolean nowChecked = (workingMask[0] & bit) != 0;
                    dots[idx].setChecked(nowChecked);
                    texts[idx].setTextColor(nowChecked ? HyperTheme.ACCENT : theme.textPrimary);
                    texts[idx].setTypeface(Typeface.create(
                            nowChecked ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
                    rows[idx].setBackground(theme.rippleRounded(
                            v.getContext(), nowChecked ? theme.accentSoftBg : 0, 14f));
                }
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                rlp.topMargin = HyperTheme.dp(ctx, 4f);
            }
            list.addView(row, rlp);
        }

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = HyperTheme.dp(ctx, 8f);
        llp.bottomMargin = HyperTheme.dp(ctx, 16f);
        outer.addView(list, llp);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView cancelBtn = createSheetButton(ctx, theme, "取消", false);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, HyperTheme.dp(ctx, 46f), 1f);
        clp.rightMargin = HyperTheme.dp(ctx, 6f);
        btnRow.addView(cancelBtn, clp);

        TextView okBtn = createSheetButton(ctx, theme, "确定", true);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (callback == null || callback.onConfirm(workingMask[0])) {
                    dialog.dismiss();
                }
            }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, HyperTheme.dp(ctx, 46f), 1f);
        olp.leftMargin = HyperTheme.dp(ctx, 6f);
        btnRow.addView(okBtn, olp);

        outer.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        attachAndShow(ctx, dialog, outer);
        return dialog;
    }

    private static Dialog createFloatingBottomDialog(Context ctx) {
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        return dialog;
    }

    private static LinearLayout buildSheetWrapper(Context ctx, HyperTheme theme, String title) {
        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        int pad = HyperTheme.dp(ctx, 14f);
        wrapper.setPadding(pad, 0, pad, HyperTheme.dp(ctx, 18f));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int cPad = HyperTheme.dp(ctx, 20f);
        card.setPadding(cPad, HyperTheme.dp(ctx, 20f), cPad, cPad);
        card.setBackground(theme.roundedRect(ctx, theme.cardBg, 24f));

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        titleTv.setTextColor(theme.textPrimary);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = HyperTheme.dp(ctx, 6f);
        card.addView(titleTv, tlp);

        wrapper.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrapper.setTag(card);
        return wrapper;
    }

    private static void attachAndShow(Context ctx, Dialog dialog, LinearLayout wrapper) {
        LinearLayout card = (LinearLayout) wrapper.getTag();
        while (wrapper.getChildCount() > 1) {
            View child = wrapper.getChildAt(1);
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            wrapper.removeViewAt(1);
            card.addView(child, lp);
        }
        dialog.setContentView(wrapper);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setGravity(Gravity.BOTTOM);
            win.setDimAmount(0.45f);
            WindowManager.LayoutParams wlp = win.getAttributes();
            wlp.width = WindowManager.LayoutParams.MATCH_PARENT;
            wlp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            win.setAttributes(wlp);
        }
        dialog.show();
    }

    private static TextView createSheetButton(Context ctx, HyperTheme theme, String text, boolean primary) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (primary) {
            btn.setTextColor(0xFFFFFFFF);
            btn.setBackground(theme.rippleRounded(ctx, HyperTheme.ACCENT, 14f));
        } else {
            btn.setTextColor(theme.textPrimary);
            btn.setBackground(theme.rippleRounded(ctx, theme.trackBg, 14f));
        }
        return btn;
    }

    private static final class CheckDotView extends View {
        private final HyperTheme theme;
        private final boolean alwaysShowOutline;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path checkPath = new Path();
        private boolean checked;

        CheckDotView(Context ctx, HyperTheme theme, boolean checked, boolean alwaysShowOutline) {
            super(ctx);
            this.theme = theme;
            this.checked = checked;
            this.alwaysShowOutline = alwaysShowOutline;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(HyperTheme.ACCENT);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(HyperTheme.dpF(ctx, 1.8f));
            strokePaint.setColor(theme.textTertiary);

            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setStrokeWidth(HyperTheme.dpF(ctx, 2.0f));
            checkPaint.setColor(0xFFFFFFFF);
        }

        void setChecked(boolean checked) {
            this.checked = checked;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - HyperTheme.dpF(getContext(), 1.5f);
            if (checked) {
                canvas.drawCircle(cx, cy, r, fillPaint);
                checkPath.reset();
                checkPath.moveTo(cx - r * 0.42f, cy + r * 0.02f);
                checkPath.lineTo(cx - r * 0.10f, cy + r * 0.34f);
                checkPath.lineTo(cx + r * 0.46f, cy - r * 0.28f);
                canvas.drawPath(checkPath, checkPaint);
            } else if (alwaysShowOutline) {
                canvas.drawCircle(cx, cy, r, strokePaint);
            }
        }
    }
}
