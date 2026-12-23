package com.pandaer.hyperos.ui;

import android.app.Activity;
import android.app.Dialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.pandaer.hyperos.ipc.PandaerContract;
import com.pandaer.hyperos.ipc.PandaerState;
import java.util.Set;

/**
 * Native HyperOS 4 minimalist control surface for PANDAER Air Pro 3 (062012).
 * Pure Android SDK programmatic layout (zero AndroidX/Material/XML layout dependencies).
 * Strictly enforces <= 5 characters for all non-data static UI labels.
 */
public final class PandaerControlActivity extends Activity {
    private static final String SUB_SETTINGS_CLASS = "com.android.settings.SubSettings";
    private static final String DEVICE_PROFILES_FRAGMENT =
            "com.android.settings.bluetooth.DeviceProfilesSettings";

    // Primary 3-mode noise control capsule
    private static final int MAIN_ANC_ON = 1;
    private static final int MAIN_ANC_TRANS = 2;
    private static final int MAIN_ANC_OFF = 3;
    private static final int[] ANC_MAIN_VALUES = new int[]{MAIN_ANC_ON, MAIN_ANC_TRANS, MAIN_ANC_OFF};
    private static final String[] ANC_MAIN_LABELS = new String[]{"降噪", "通透", "关闭"};

    // 4-level ANC intensity sub-selector (live-verified on 062012)
    private static final int[] ANC_LEVEL_VALUES = new int[]{
            PandaerContract.ANC_DEEP,
            PandaerContract.ANC_MEDIUM,
            PandaerContract.ANC_LIGHT,
            PandaerContract.ANC_SMART
    };
    private static final String[] ANC_LEVEL_LABELS = new String[]{"深度", "中度", "轻度", "智能"};

    // Hold-cycle picker options (live-verified shared mask 0x01/0x02/0x08)
    private static final int[] HOLD_CYCLE_BITS = new int[]{
            PandaerContract.ANC_DEEP,
            PandaerContract.ANC_TRANSPARENCY,
            PandaerContract.ANC_OFF
    };
    private static final String[] HOLD_CYCLE_LABELS = new String[]{"降噪", "通透", "关闭"};

    // 4 built-in EQ presets (live-verified on 062012)
    private static final int[] EQ_VALUES = new int[]{
            PandaerContract.EQ_BALANCED,
            PandaerContract.EQ_BASS_BOOST,
            PandaerContract.EQ_CLEAR_VOCALS,
            PandaerContract.EQ_PURE_BASS
    };
    private static final String[] EQ_LABELS = new String[]{"均衡", "重低音", "人声", "纯低音"};

    private static final int[] SIDE_VALUES = new int[]{
            PandaerContract.SIDE_LEFT,
            PandaerContract.SIDE_RIGHT
    };
    private static final String[] SIDE_LABELS = new String[]{"左耳", "右耳"};

    private static final int[] GESTURE_ACTS = new int[]{
            PandaerContract.ACT_SINGLE,
            PandaerContract.ACT_DOUBLE,
            PandaerContract.ACT_TRIPLE,
            PandaerContract.ACT_HOLD,
            PandaerContract.ACT_LONG_HOLD
    };
    private static final String[] GESTURE_ACT_LABELS = new String[]{
            "单击", "双击", "三击", "长按", "超长按"
    };

    private HyperTheme theme;
    private PandaerState currentState = new PandaerState();
    private String targetAddress = "";
    private String targetName = PandaerContract.DEFAULT_DEVICE_NAME;
    private BluetoothDevice targetDevice;
    private int activeGestureSide = PandaerContract.SIDE_LEFT;
    private int lastActiveAncLevel = PandaerContract.ANC_DEEP;

    private TextView titleText;
    private TextView statusText;
    private HyperWidgets.BatteryColumnView leftBatView;
    private HyperWidgets.BatteryColumnView rightBatView;
    private HyperWidgets.BatteryColumnView caseBatView;
    private HyperWidgets.SegmentedCapsuleView ancMainSegment;
    private HyperWidgets.SegmentedCapsuleView ancLevelSegment;
    private HyperWidgets.SegmentedCapsuleView eqSegment;
    private HyperWidgets.HyperSwitchView bassWaveSwitch;
    private View bassLevelDivider;
    private LinearLayout bassLevelRow;
    private TextView bassLevelValueText;
    private HyperWidgets.HyperSwitchView wearSwitch;
    private HyperWidgets.HyperSwitchView gameSwitch;
    private HyperWidgets.HyperSwitchView windSwitch;
    private HyperWidgets.HyperSwitchView spatialSwitch;
    private HyperWidgets.HyperSwitchView dualSwitch;
    private TextView findBudsBtn;
    private HyperWidgets.SegmentedCapsuleView gestureSideSegment;
    private final TextView[] gestureValueViews = new TextView[GESTURE_ACTS.length];
    private TextView holdCycleValueView;

    private BroadcastReceiver stateReceiver;
    private Dialog activeDialog;
    private Toast activeToast;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        if (getActionBar() != null) {
            getActionBar().hide();
        }

        theme = HyperTheme.from(this);
        configureSystemBars();
        parseIncomingIntent(getIntent());
        restoreInstanceState(savedInstanceState);

        setContentView(buildRootLayout());
        renderState(currentState, false);

        registerIpcReceiver();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (outState == null) return;
        if (currentState != null) {
            outState.putBundle(PandaerContract.EXTRA_STATE_BUNDLE, currentState.toBundle());
        }
        outState.putString(PandaerContract.EXTRA_ADDRESS, targetAddress);
        outState.putString(PandaerContract.EXTRA_DEVICE_NAME, targetName);
        outState.putInt("active_gesture_side", activeGestureSide);
        outState.putInt("last_anc_level", lastActiveAncLevel);
    }

    private void restoreInstanceState(Bundle savedInstanceState) {
        if (savedInstanceState == null) return;
        activeGestureSide = savedInstanceState.getInt("active_gesture_side", PandaerContract.SIDE_LEFT);
        lastActiveAncLevel = savedInstanceState.getInt("last_anc_level", PandaerContract.ANC_DEEP);
        String savedAddr = savedInstanceState.getString(PandaerContract.EXTRA_ADDRESS);
        if (TextUtils.isEmpty(targetAddress) && !TextUtils.isEmpty(savedAddr)) {
            targetAddress = savedAddr;
        }
        String savedName = savedInstanceState.getString(PandaerContract.EXTRA_DEVICE_NAME);
        if (!TextUtils.isEmpty(savedName)) {
            targetName = savedName;
        }
        Bundle stateBundle = savedInstanceState.getBundle(PandaerContract.EXTRA_STATE_BUNDLE);
        if (stateBundle != null) {
            currentState = PandaerState.fromBundle(stateBundle);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        parseIncomingIntent(intent);
        renderState(currentState, false);
        PandaerContract.requestState(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        PandaerContract.requestState(this);
    }

    @Override
    protected void onDestroy() {
        dismissActiveDialog();
        if (stateReceiver != null) {
            try { unregisterReceiver(stateReceiver); } catch (Throwable ignored) {}
            stateReceiver = null;
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        Window win = getWindow();
        if (win == null) return;
        win.setDecorFitsSystemWindows(false);
        win.setStatusBarColor(Color.TRANSPARENT);
        win.setNavigationBarColor(Color.TRANSPARENT);
        win.getDecorView().setBackgroundColor(theme.pageBg);
        WindowInsetsController ctrl = win.getInsetsController();
        if (ctrl != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(theme.dark ? 0 : mask, mask);
        }
    }

    private void parseIncomingIntent(Intent intent) {
        if (intent == null) return;
        try {
            BluetoothDevice dev = intent.getParcelableExtra(PandaerContract.EXTRA_DEVICE, BluetoothDevice.class);
            if (dev == null) {
                dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            }
            if (dev != null) targetDevice = dev;

            String addr = intent.getStringExtra(PandaerContract.EXTRA_ADDRESS);
            if (!TextUtils.isEmpty(addr)) {
                targetAddress = addr;
            } else if (targetDevice != null && !TextUtils.isEmpty(targetDevice.getAddress())) {
                targetAddress = targetDevice.getAddress();
            }

            String name = intent.getStringExtra(PandaerContract.EXTRA_DEVICE_NAME);
            if (!TextUtils.isEmpty(name)) {
                targetName = name;
            } else if (targetDevice != null) {
                String resolved = safeDeviceTitle(targetDevice);
                if (!TextUtils.isEmpty(resolved)) targetName = resolved;
            }

            if (targetDevice == null && !TextUtils.isEmpty(targetAddress)
                    && BluetoothAdapter.checkBluetoothAddress(targetAddress)) {
                BluetoothAdapter adapter = getBluetoothAdapter();
                if (adapter != null) targetDevice = adapter.getRemoteDevice(targetAddress);
            }

            PandaerState inline = PandaerState.fromIntent(intent);
            if (inline != null) adoptState(inline, false);
        } catch (Throwable ignored) {}
    }

    private void registerIpcReceiver() {
        if (stateReceiver != null) return;
        stateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                String action = intent.getAction();
                if (PandaerContract.ACTION_STATE_CHANGED.equals(action)) {
                    PandaerState st = PandaerState.fromIntent(intent);
                    if (st != null) adoptState(st, true);
                } else if (PandaerContract.ACTION_ERROR.equals(action)) {
                    int code = intent.getIntExtra(PandaerContract.EXTRA_ERROR_CODE, PandaerContract.ERR_NONE);
                    handleProtocolError(code);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(PandaerContract.ACTION_STATE_CHANGED);
        filter.addAction(PandaerContract.ACTION_ERROR);
        PandaerContract.registerExportedReceiver(this, stateReceiver, filter);
    }

    private void adoptState(PandaerState st, boolean animate) {
        if (!TextUtils.isEmpty(targetAddress) && !TextUtils.isEmpty(st.address)
                && !targetAddress.equalsIgnoreCase(st.address)) {
            return;
        }
        if (TextUtils.isEmpty(targetAddress) && !TextUtils.isEmpty(st.address)) {
            targetAddress = st.address;
            if (targetDevice == null && BluetoothAdapter.checkBluetoothAddress(targetAddress)) {
                BluetoothAdapter adapter = getBluetoothAdapter();
                if (adapter != null) targetDevice = adapter.getRemoteDevice(targetAddress);
            }
        }
        if (!TextUtils.isEmpty(st.name)) {
            targetName = st.name;
        }
        if (PandaerContract.isAncActiveMode(st.ancMode)) {
            lastActiveAncLevel = st.ancMode;
        }
        currentState = st;
        renderState(st, animate);
    }

    private void handleProtocolError(int errorCode) {
        if (errorCode == PandaerContract.ERR_NONE) return;
        if (errorCode == PandaerContract.ERR_NOT_IN_EAR) {
            showShortToast("请佩戴耳机");
        } else if (errorCode == PandaerContract.ERR_DISCONNECTED) {
            showShortToast("耳机未连接");
        } else {
            showShortToast("操作失败");
        }
        renderState(currentState, true);
    }

    private View buildRootLayout() {
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.pageBg);

        final LinearLayout topBar = buildTopBar();
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        scrollView.setClipToPadding(false);

        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int hPad = HyperTheme.dp(this, 16f);
        content.setPadding(hPad, HyperTheme.dp(this, 8f), hPad, HyperTheme.dp(this, 28f));

        content.addView(buildBatteryCard(), cardLayoutParams(0f));
        content.addView(buildAncCard(), cardLayoutParams(12f));
        content.addView(buildAudioCard(), cardLayoutParams(12f));
        content.addView(buildFeaturesCard(), cardLayoutParams(12f));
        content.addView(buildGesturesCard(), cardLayoutParams(12f));

        scrollView.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final int baseSidePad = hPad;
        final int baseTopPad = HyperTheme.dp(this, 8f);
        final int baseBottomPad = HyperTheme.dp(this, 28f);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                topBar.setPadding(
                        HyperTheme.dp(PandaerControlActivity.this, 12f) + bars.left,
                        bars.top + HyperTheme.dp(PandaerControlActivity.this, 6f),
                        HyperTheme.dp(PandaerControlActivity.this, 16f) + bars.right,
                        HyperTheme.dp(PandaerControlActivity.this, 8f));
                content.setPadding(
                        baseSidePad + bars.left,
                        baseTopPad,
                        baseSidePad + bars.right,
                        baseBottomPad + bars.bottom);
                return insets;
            }
        });
        return root;
    }

    private LinearLayout buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(
                HyperTheme.dp(this, 12f),
                HyperTheme.dp(this, 12f),
                HyperTheme.dp(this, 16f),
                HyperTheme.dp(this, 8f));

        LinearLayout backWrap = new LinearLayout(this);
        backWrap.setGravity(Gravity.CENTER);
        backWrap.setContentDescription("返回");
        backWrap.setBackground(theme.rippleRounded(this, 0, 20f));
        HyperWidgets.ChevronView backIcon = new HyperWidgets.ChevronView(
                this, true, theme.textPrimary, 2.2f);
        int iconSize = HyperTheme.dp(this, 22f);
        backWrap.addView(backIcon, new LinearLayout.LayoutParams(iconSize, iconSize));
        backWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        int btnBox = HyperTheme.dp(this, 40f);
        bar.addView(backWrap, new LinearLayout.LayoutParams(btnBox, btnBox));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = HyperTheme.dp(this, 6f);
        tclp.rightMargin = HyperTheme.dp(this, 10f);

        titleText = new TextView(this);
        titleText.setText(targetName);
        titleText.setSingleLine(true);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        titleText.setTextColor(theme.textPrimary);
        titleText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleCol.addView(titleText);

        statusText = new TextView(this);
        statusText.setText("未连接");
        statusText.setSingleLine(true);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusText.setTextColor(theme.textSecondary);
        titleCol.addView(statusText);
        bar.addView(titleCol, tclp);

        TextView detailBtn = new TextView(this);
        detailBtn.setText("蓝牙详情");
        detailBtn.setSingleLine(true);
        detailBtn.setGravity(Gravity.CENTER);
        detailBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        detailBtn.setTextColor(HyperTheme.ACCENT);
        detailBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        detailBtn.setPadding(
                HyperTheme.dp(this, 13f),
                HyperTheme.dp(this, 7.5f),
                HyperTheme.dp(this, 13f),
                HyperTheme.dp(this, 7.5f));
        detailBtn.setBackground(theme.rippleRounded(this, theme.accentSoftBg, 16f));
        detailBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                openNativeBluetoothDetails();
            }
        });
        bar.addView(detailBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return bar;
    }

    private LinearLayout buildBatteryCard() {
        LinearLayout card = createCardContainer();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, HyperTheme.dp(this, 4f), 0, HyperTheme.dp(this, 2f));

        leftBatView = new HyperWidgets.BatteryColumnView(this, theme, "左耳");
        rightBatView = new HyperWidgets.BatteryColumnView(this, theme, "右耳");
        caseBatView = new HyperWidgets.BatteryColumnView(this, theme, "充电盒");

        row.addView(leftBatView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(rightBatView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(caseBatView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private LinearLayout buildAncCard() {
        LinearLayout card = createCardContainer();
        card.addView(createSectionHeader("降噪"));

        ancMainSegment = new HyperWidgets.SegmentedCapsuleView(
                this, theme, ANC_MAIN_LABELS, ANC_MAIN_VALUES, 0);
        ancMainSegment.setOnSegmentSelectListener(new HyperWidgets.SegmentedCapsuleView.OnSegmentSelectListener() {
            @Override
            public void onSelect(int value) {
                if (!ensureConnected()) return;
                int targetMask;
                if (value == MAIN_ANC_ON) {
                    targetMask = PandaerContract.isAncActiveMode(lastActiveAncLevel)
                            ? lastActiveAncLevel : PandaerContract.ANC_DEEP;
                } else if (value == MAIN_ANC_TRANS) {
                    targetMask = PandaerContract.ANC_TRANSPARENCY;
                } else {
                    targetMask = PandaerContract.ANC_OFF;
                }
                ancMainSegment.setSelectedValue(value);
                ancLevelSegment.setVisibility(value == MAIN_ANC_ON ? View.VISIBLE : View.GONE);
                if (value == MAIN_ANC_ON) {
                    ancLevelSegment.setSelectedValue(targetMask);
                }
                PandaerContract.sendSetAnc(PandaerControlActivity.this, targetAddress, targetMask);
            }
        });
        LinearLayout.LayoutParams mainLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mainLp.topMargin = HyperTheme.dp(this, 12f);
        card.addView(ancMainSegment, mainLp);

        ancLevelSegment = new HyperWidgets.SegmentedCapsuleView(
                this, theme, ANC_LEVEL_LABELS, ANC_LEVEL_VALUES, PandaerContract.ANC_UNKNOWN);
        ancLevelSegment.setOnSegmentSelectListener(new HyperWidgets.SegmentedCapsuleView.OnSegmentSelectListener() {
            @Override
            public void onSelect(int mask) {
                if (!ensureConnected()) return;
                lastActiveAncLevel = mask;
                ancLevelSegment.setSelectedValue(mask);
                PandaerContract.sendSetAnc(PandaerControlActivity.this, targetAddress, mask);
            }
        });
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        levelLp.topMargin = HyperTheme.dp(this, 10f);
        ancLevelSegment.setVisibility(View.GONE);
        card.addView(ancLevelSegment, levelLp);
        return card;
    }

    private LinearLayout buildAudioCard() {
        LinearLayout card = createRowsCardContainer();
        card.addView(createRowsCardHeader("音效"));

        eqSegment = new HyperWidgets.SegmentedCapsuleView(
                this, theme, EQ_LABELS, EQ_VALUES, PandaerContract.EQ_UNKNOWN);
        eqSegment.setOnSegmentSelectListener(new HyperWidgets.SegmentedCapsuleView.OnSegmentSelectListener() {
            @Override
            public void onSelect(int value) {
                if (!ensureConnected()) return;
                eqSegment.setSelectedValue(value);
                PandaerContract.sendSetEq(PandaerControlActivity.this, targetAddress, value);
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int side = HyperTheme.dp(this, 18f);
        elp.leftMargin = side;
        elp.rightMargin = side;
        elp.topMargin = HyperTheme.dp(this, 10f);
        elp.bottomMargin = HyperTheme.dp(this, 10f);
        card.addView(eqSegment, elp);

        card.addView(createDivider());

        bassWaveSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        bassWaveSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    bassWaveSwitch.setChecked(currentState.bassWave, true);
                    return;
                }
                updateBassLevelVisibility(checked);
                PandaerContract.sendSetBassWave(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("动态低音", bassWaveSwitch));

        bassLevelDivider = createDivider();
        card.addView(bassLevelDivider);
        bassLevelRow = buildBassLevelRow();
        card.addView(bassLevelRow);
        updateBassLevelVisibility(false);
        return card;
    }

    private LinearLayout buildBassLevelRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = HyperTheme.dp(this, 18f);
        int vPad = HyperTheme.dp(this, 12f);
        row.setPadding(hPad, vPad, hPad, vPad);

        TextView label = new TextView(this);
        label.setText("低音强度");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        label.setTextColor(theme.textPrimary);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView minusBtn = createStepButton("-");
        minusBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (!ensureConnected()) return;
                int next = Math.max(PandaerContract.BASS_LEVEL_MIN, currentState.bassLevel - 1);
                if (next != currentState.bassLevel) {
                    bassLevelValueText.setText(formatSignedLevel(next));
                    PandaerContract.sendSetBassLevel(PandaerControlActivity.this, targetAddress, next);
                }
            }
        });
        row.addView(minusBtn, new LinearLayout.LayoutParams(
                HyperTheme.dp(this, 34f), HyperTheme.dp(this, 30f)));

        bassLevelValueText = new TextView(this);
        bassLevelValueText.setText("0");
        bassLevelValueText.setGravity(Gravity.CENTER);
        bassLevelValueText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        bassLevelValueText.setTextColor(theme.textPrimary);
        bassLevelValueText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(bassLevelValueText, new LinearLayout.LayoutParams(
                HyperTheme.dp(this, 40f), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView plusBtn = createStepButton("+");
        plusBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (!ensureConnected()) return;
                int next = Math.min(PandaerContract.BASS_LEVEL_MAX, currentState.bassLevel + 1);
                if (next != currentState.bassLevel) {
                    bassLevelValueText.setText(formatSignedLevel(next));
                    PandaerContract.sendSetBassLevel(PandaerControlActivity.this, targetAddress, next);
                }
            }
        });
        row.addView(plusBtn, new LinearLayout.LayoutParams(
                HyperTheme.dp(this, 34f), HyperTheme.dp(this, 30f)));

        return row;
    }

    private TextView createStepButton(String symbol) {
        TextView btn = new TextView(this);
        btn.setText(symbol);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        btn.setTextColor(theme.textPrimary);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setBackground(theme.rippleRounded(this, theme.trackBg, 10f));
        return btn;
    }

    private void updateBassLevelVisibility(boolean visible) {
        int vis = visible ? View.VISIBLE : View.GONE;
        if (bassLevelDivider != null) bassLevelDivider.setVisibility(vis);
        if (bassLevelRow != null) bassLevelRow.setVisibility(vis);
    }

    private LinearLayout buildFeaturesCard() {
        LinearLayout card = createRowsCardContainer();
        card.addView(createRowsCardHeader("功能"));

        wearSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        wearSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    wearSwitch.setChecked(currentState.wearDetection, true);
                    return;
                }
                PandaerContract.sendSetWearDetection(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("佩戴检测", wearSwitch));
        card.addView(createDivider());

        gameSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        gameSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    gameSwitch.setChecked(currentState.gameMode, true);
                    return;
                }
                PandaerContract.sendSetGameMode(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("游戏模式", gameSwitch));
        card.addView(createDivider());

        windSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        windSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    windSwitch.setChecked(currentState.windNoise, true);
                    return;
                }
                PandaerContract.sendSetWindNoise(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("抗风噪", windSwitch));
        card.addView(createDivider());

        spatialSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        spatialSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    spatialSwitch.setChecked(currentState.spatialAudio, true);
                    return;
                }
                PandaerContract.sendSetSpatialAudio(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("空间音效", spatialSwitch));
        card.addView(createDivider());

        dualSwitch = new HyperWidgets.HyperSwitchView(this, theme);
        dualSwitch.setOnToggleListener(new HyperWidgets.HyperSwitchView.OnToggleListener() {
            @Override
            public void onToggle(boolean checked) {
                if (!ensureConnected()) {
                    dualSwitch.setChecked(currentState.dualConnect, true);
                    return;
                }
                PandaerContract.sendSetDualConnect(PandaerControlActivity.this, targetAddress, checked);
            }
        });
        card.addView(createSwitchRow("双设备", dualSwitch));
        card.addView(createDivider());

        card.addView(buildFindBudsRow());
        return card;
    }

    private LinearLayout buildFindBudsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = HyperTheme.dp(this, 18f);
        int vPad = HyperTheme.dp(this, 13f);
        row.setPadding(hPad, vPad, hPad, vPad);

        TextView label = new TextView(this);
        label.setText("查找耳机");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        label.setTextColor(theme.textPrimary);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findBudsBtn = new TextView(this);
        findBudsBtn.setGravity(Gravity.CENTER);
        findBudsBtn.setSingleLine(true);
        findBudsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        findBudsBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        findBudsBtn.setPadding(
                HyperTheme.dp(this, 16f),
                HyperTheme.dp(this, 6.5f),
                HyperTheme.dp(this, 16f),
                HyperTheme.dp(this, 6.5f));
        updateFindBudsButtonVisual(false);
        findBudsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (!ensureConnected()) return;
                boolean nextRing = !currentState.findingBuds;
                updateFindBudsButtonVisual(nextRing);
                PandaerContract.sendFindBuds(PandaerControlActivity.this, targetAddress, nextRing);
            }
        });
        row.addView(findBudsBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private LinearLayout buildGesturesCard() {
        LinearLayout card = createRowsCardContainer();
        card.addView(createRowsCardHeader("手势"));

        gestureSideSegment = new HyperWidgets.SegmentedCapsuleView(
                this, theme, SIDE_LABELS, SIDE_VALUES, activeGestureSide);
        gestureSideSegment.setOnSegmentSelectListener(
                new HyperWidgets.SegmentedCapsuleView.OnSegmentSelectListener() {
                    @Override
                    public void onSelect(int value) {
                        activeGestureSide = value;
                        gestureSideSegment.setSelectedValue(value);
                        refreshGestureLabels(currentState);
                    }
                });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int sideMargin = HyperTheme.dp(this, 18f);
        slp.leftMargin = sideMargin;
        slp.rightMargin = sideMargin;
        slp.topMargin = HyperTheme.dp(this, 10f);
        slp.bottomMargin = HyperTheme.dp(this, 6f);
        card.addView(gestureSideSegment, slp);

        for (int i = 0; i < GESTURE_ACTS.length; i++) {
            final int act = GESTURE_ACTS[i];
            final String actLabel = GESTURE_ACT_LABELS[i];
            if (i > 0) card.addView(createDivider());
            TextView valTv = new TextView(this);
            gestureValueViews[i] = valTv;
            LinearLayout row = createDisclosureRow(actLabel, valTv, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    if (!ensureConnected()) return;
                    showGesturePicker(act, actLabel);
                }
            });
            card.addView(row);
        }

        card.addView(createDivider());
        holdCycleValueView = new TextView(this);
        card.addView(createDisclosureRow("降噪范围", holdCycleValueView, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (!ensureConnected()) return;
                showHoldCyclePicker();
            }
        }));
        return card;
    }

    private void renderState(PandaerState st, boolean animateSwitches) {
        titleText.setText(!TextUtils.isEmpty(targetName) ? targetName : PandaerContract.DEFAULT_DEVICE_NAME);
        if (st.connected) {
            statusText.setText("已连接");
            statusText.setTextColor(HyperTheme.ACCENT);
        } else {
            statusText.setText("未连接");
            statusText.setTextColor(theme.textSecondary);
        }

        leftBatView.updateBattery(st.leftBattery, st.leftCharging);
        rightBatView.updateBattery(st.rightBattery, st.rightCharging);
        caseBatView.updateBattery(st.caseBattery, st.caseCharging);

        // Primary & level ANC state
        if (PandaerContract.isAncActiveMode(st.ancMode)) {
            ancMainSegment.setSelectedValue(MAIN_ANC_ON);
            ancLevelSegment.setVisibility(View.VISIBLE);
            ancLevelSegment.setSelectedValue(st.ancMode);
            if (st.ancMode == PandaerContract.ANC_SMART) {
                ancLevelSegment.setLabelAt(3, formatSmartAncLabel(st.smartAncLevel));
            } else {
                ancLevelSegment.setLabelAt(3, "智能");
            }
        } else if (st.ancMode == PandaerContract.ANC_TRANSPARENCY) {
            ancMainSegment.setSelectedValue(MAIN_ANC_TRANS);
            ancLevelSegment.setVisibility(View.GONE);
            ancLevelSegment.setLabelAt(3, "智能");
        } else if (st.ancMode == PandaerContract.ANC_OFF) {
            ancMainSegment.setSelectedValue(MAIN_ANC_OFF);
            ancLevelSegment.setVisibility(View.GONE);
            ancLevelSegment.setLabelAt(3, "智能");
        } else {
            ancMainSegment.setSelectedValue(0);
            ancLevelSegment.setVisibility(View.GONE);
            ancLevelSegment.setLabelAt(3, "智能");
        }

        eqSegment.setSelectedValue(st.eqPreset);
        bassWaveSwitch.setChecked(st.bassWave, animateSwitches);
        updateBassLevelVisibility(st.bassWave);
        bassLevelValueText.setText(formatSignedLevel(st.bassLevel));

        wearSwitch.setChecked(st.wearDetection, animateSwitches);
        gameSwitch.setChecked(st.gameMode, animateSwitches);
        windSwitch.setChecked(st.windNoise, animateSwitches);
        spatialSwitch.setChecked(st.spatialAudio, animateSwitches);
        dualSwitch.setChecked(st.dualConnect, animateSwitches);
        updateFindBudsButtonVisual(st.findingBuds);

        refreshGestureLabels(st);
        int count = Integer.bitCount(st.ancHoldCycleMask & PandaerContract.ANC_HOLD_VALID_MASK);
        holdCycleValueView.setText(count >= 2 ? (count + "项") : "--");
    }

    private static String formatSmartAncLabel(int levelMask) {
        if (levelMask == PandaerContract.ANC_DEEP) return "智能·深";
        if (levelMask == PandaerContract.ANC_MEDIUM) return "智能·中";
        if (levelMask == PandaerContract.ANC_LIGHT) return "智能·轻";
        return "智能";
    }

    private static String formatSignedLevel(int level) {
        if (level > 0) return "+" + level;
        return String.valueOf(level);
    }

    private void refreshGestureLabels(PandaerState st) {
        for (int i = 0; i < GESTURE_ACTS.length; i++) {
            int fn = st.getGestureFn(activeGestureSide, GESTURE_ACTS[i]);
            gestureValueViews[i].setText(formatGestureFn(fn));
        }
    }

    private void updateFindBudsButtonVisual(boolean ringing) {
        if (findBudsBtn == null) return;
        if (ringing) {
            findBudsBtn.setText("停止");
            findBudsBtn.setTextColor(0xFFFFFFFF);
            findBudsBtn.setBackground(theme.rippleRounded(this, HyperTheme.DANGER, 14f));
        } else {
            findBudsBtn.setText("响铃");
            findBudsBtn.setTextColor(HyperTheme.ACCENT);
            findBudsBtn.setBackground(theme.rippleRounded(this, theme.accentSoftBg, 14f));
        }
    }

    private void showGesturePicker(final int act, String actTitle) {
        dismissActiveDialog();
        final int currentFn = currentState.getGestureFn(activeGestureSide, act);
        int[] baseOptions = optionsForGestureAct(act, currentFn);
        String[] labels = new String[baseOptions.length];
        for (int i = 0; i < baseOptions.length; i++) {
            labels[i] = formatGestureFn(baseOptions[i]);
        }
        final int sideSnapshot = activeGestureSide;
        activeDialog = HyperDialogs.showSingleChoice(
                this, theme, actTitle, labels, baseOptions, currentFn,
                new HyperDialogs.SingleChoiceCallback() {
                    @Override
                    public void onSelected(int value) {
                        if (!ensureConnected()) return;
                        PandaerContract.sendSetGesture(
                                PandaerControlActivity.this, targetAddress, sideSnapshot, act, value);
                    }
                });
    }

    private void showHoldCyclePicker() {
        dismissActiveDialog();
        int mask = currentState.ancHoldCycleMask & PandaerContract.ANC_HOLD_VALID_MASK;
        if (Integer.bitCount(mask) < 2) {
            mask = PandaerContract.ANC_OFF | PandaerContract.ANC_DEEP;
        }
        activeDialog = HyperDialogs.showMultiChoiceMask(
                this, theme, "降噪范围", HOLD_CYCLE_LABELS, HOLD_CYCLE_BITS, mask,
                new HyperDialogs.MultiChoiceMaskCallback() {
                    @Override
                    public boolean onConfirm(int newMask) {
                        int clean = newMask & PandaerContract.ANC_HOLD_VALID_MASK;
                        if (Integer.bitCount(clean) < 2) {
                            showShortToast("至少选两项");
                            return false;
                        }
                        if (!ensureConnected()) return true;
                        PandaerContract.sendSetHoldCycle(
                                PandaerControlActivity.this, targetAddress, clean);
                        return true;
                    }
                });
    }

    private void openNativeBluetoothDetails() {
        BluetoothDevice dev = resolveBluetoothDevice();
        if (dev != null) {
            try {
                Intent intent = new Intent(Intent.ACTION_MAIN);
                intent.setClassName(PandaerContract.PACKAGE_SETTINGS, SUB_SETTINGS_CLASS);
                intent.putExtra(":settings:show_fragment", DEVICE_PROFILES_FRAGMENT);
                intent.putExtra(":settings:source_metrics", 100);
                intent.putExtra(":settings:show_fragment_title", "蓝牙详情");
                intent.putExtra(PandaerContract.EXTRA_BYPASS_SETTINGS, true);

                Bundle args = new Bundle();
                args.putParcelable("device", dev);
                args.putParcelable(BluetoothDevice.EXTRA_DEVICE, dev);
                if (!TextUtils.isEmpty(targetAddress)) {
                    args.putString(PandaerContract.EXTRA_ADDRESS, targetAddress);
                } else if (!TextUtils.isEmpty(dev.getAddress())) {
                    args.putString(PandaerContract.EXTRA_ADDRESS, dev.getAddress());
                }
                args.putBoolean(PandaerContract.EXTRA_BYPASS_SETTINGS, true);
                intent.putExtra(":settings:show_fragment_args", args);

                startActivity(intent);
                return;
            } catch (Throwable ignored) {}
        }

        try {
            Intent fallback = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            fallback.putExtra(PandaerContract.EXTRA_BYPASS_SETTINGS, true);
            startActivity(fallback);
        } catch (Throwable ignored) {}
    }

    private BluetoothAdapter getBluetoothAdapter() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            if (bm != null) return bm.getAdapter();
        } catch (Throwable ignored) {}
        return null;
    }

    private BluetoothDevice resolveBluetoothDevice() {
        if (targetDevice != null) return targetDevice;
        BluetoothAdapter adapter = getBluetoothAdapter();
        if (adapter == null) return null;
        if (!TextUtils.isEmpty(targetAddress) && BluetoothAdapter.checkBluetoothAddress(targetAddress)) {
            try {
                targetDevice = adapter.getRemoteDevice(targetAddress);
                return targetDevice;
            } catch (Throwable ignored) {}
        }
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && PandaerContract.isPandaerAirPro3Name(safeDeviceTitle(d))) {
                        targetDevice = d;
                        targetAddress = d.getAddress();
                        return d;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean ensureConnected() {
        if (currentState != null && currentState.connected) return true;
        PandaerContract.requestState(this);
        showShortToast("耳机未连接");
        return false;
    }

    private void showShortToast(String msg) {
        if (activeToast != null) {
            try { activeToast.cancel(); } catch (Throwable ignored) {}
        }
        activeToast = Toast.makeText(this, msg, Toast.LENGTH_SHORT);
        activeToast.show();
    }

    private void dismissActiveDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) activeDialog.dismiss();
            } catch (Throwable ignored) {}
            activeDialog = null;
        }
    }

    private LinearLayout createCardContainer() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = HyperTheme.dp(this, 18f);
        card.setPadding(pad, HyperTheme.dp(this, 16f), pad, HyperTheme.dp(this, 18f));
        card.setBackground(theme.cardBackground(this));
        return card;
    }

    private LinearLayout createRowsCardContainer() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(0, HyperTheme.dp(this, 16f), 0, HyperTheme.dp(this, 6f));
        card.setBackground(theme.cardBackground(this));
        return card;
    }

    private TextView createSectionHeader(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTextColor(theme.textPrimary);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private TextView createRowsCardHeader(String title) {
        TextView tv = createSectionHeader(title);
        int hPad = HyperTheme.dp(this, 18f);
        tv.setPadding(hPad, 0, hPad, HyperTheme.dp(this, 4f));
        return tv;
    }

    private LinearLayout createSwitchRow(String title, HyperWidgets.HyperSwitchView toggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = HyperTheme.dp(this, 18f);
        int vPad = HyperTheme.dp(this, 14f);
        row.setPadding(hPad, vPad, hPad, vPad);
        row.setBackground(theme.rippleRounded(this, 0, 12f));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTextColor(theme.textPrimary);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(toggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle.performClick();
            }
        });
        return row;
    }

    private LinearLayout createDisclosureRow(String title, TextView valueTv, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = HyperTheme.dp(this, 18f);
        int vPad = HyperTheme.dp(this, 15f);
        row.setPadding(hPad, vPad, HyperTheme.dp(this, 14f), vPad);
        row.setBackground(theme.rippleRounded(this, 0, 12f));
        row.setOnClickListener(onClick);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTextColor(theme.textPrimary);
        row.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        valueTv.setText("--");
        valueTv.setSingleLine(true);
        valueTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        valueTv.setTextColor(theme.textSecondary);
        row.addView(valueTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HyperWidgets.ChevronView chevron = new HyperWidgets.ChevronView(
                this, false, theme.textTertiary, 1.8f);
        int cSize = HyperTheme.dp(this, 18f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cSize, cSize);
        clp.leftMargin = HyperTheme.dp(this, 4f);
        row.addView(chevron, clp);
        return row;
    }

    private View createDivider() {
        View v = new View(this);
        v.setBackgroundColor(theme.divider);
        int h = Math.max(1, Math.round(HyperTheme.dpF(this, 0.6f)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h);
        lp.leftMargin = HyperTheme.dp(this, 18f);
        lp.rightMargin = HyperTheme.dp(this, 18f);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout.LayoutParams cardLayoutParams(float topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (topMarginDp > 0f) lp.topMargin = HyperTheme.dp(this, topMarginDp);
        return lp;
    }

    private static int[] optionsForGestureAct(int act, int currentFn) {
        int[] base;
        if (act == PandaerContract.ACT_SINGLE) {
            base = new int[]{
                    PandaerContract.FN_NONE,
                    PandaerContract.FN_PLAY_PAUSE,
                    PandaerContract.FN_VOLUME_UP,
                    PandaerContract.FN_VOLUME_DOWN
            };
        } else if (act == PandaerContract.ACT_DOUBLE || act == PandaerContract.ACT_TRIPLE) {
            base = new int[]{
                    PandaerContract.FN_NONE,
                    PandaerContract.FN_PLAY_PAUSE,
                    PandaerContract.FN_PREV_TRACK,
                    PandaerContract.FN_NEXT_TRACK,
                    PandaerContract.FN_VOICE_ASSISTANT,
                    PandaerContract.FN_VOLUME_UP,
                    PandaerContract.FN_VOLUME_DOWN,
                    PandaerContract.FN_GAME_MODE
            };
        } else if (act == PandaerContract.ACT_HOLD) {
            base = new int[]{
                    PandaerContract.FN_NONE,
                    PandaerContract.FN_ANC_CYCLE,
                    PandaerContract.FN_VOICE_ASSISTANT,
                    PandaerContract.FN_GAME_MODE,
                    PandaerContract.FN_VOLUME_UP,
                    PandaerContract.FN_VOLUME_DOWN
            };
        } else if (act == PandaerContract.ACT_LONG_HOLD) {
            base = new int[]{
                    PandaerContract.FN_NONE,
                    PandaerContract.FN_ANC_CYCLE,
                    PandaerContract.FN_SWITCH_DEVICE,
                    PandaerContract.FN_VOICE_ASSISTANT,
                    PandaerContract.FN_GAME_MODE
            };
        } else {
            base = new int[]{PandaerContract.FN_NONE};
        }

        if (currentFn >= 0) {
            boolean found = false;
            for (int v : base) {
                if (v == currentFn) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                int[] ext = new int[base.length + 1];
                System.arraycopy(base, 0, ext, 0, base.length);
                ext[base.length] = currentFn;
                return ext;
            }
        }
        return base;
    }

    private static String formatGestureFn(int fn) {
        switch (fn) {
            case PandaerContract.FN_NONE: return "无";
            case PandaerContract.FN_PLAY_PAUSE: return "播放暂停";
            case PandaerContract.FN_VOICE_ASSISTANT: return "语音助手";
            case PandaerContract.FN_PREV_TRACK: return "上一首";
            case PandaerContract.FN_NEXT_TRACK: return "下一首";
            case PandaerContract.FN_ANC_CYCLE: return "切换降噪";
            case PandaerContract.FN_VOLUME_UP: return "音量加";
            case PandaerContract.FN_VOLUME_DOWN: return "音量减";
            case PandaerContract.FN_SWITCH_DEVICE: return "切换设备";
            case PandaerContract.FN_GAME_MODE: return "游戏模式";
            case PandaerContract.FN_FACTORY_ALT: return "默认";
            default: return "--";
        }
    }

    private static String safeDeviceTitle(BluetoothDevice dev) {
        if (dev == null) return null;
        try {
            String alias = dev.getAlias();
            if (alias != null && !alias.isEmpty()) return alias;
        } catch (Throwable ignored) {}
        try { return dev.getName(); } catch (Throwable ignored) { return null; }
    }
}
