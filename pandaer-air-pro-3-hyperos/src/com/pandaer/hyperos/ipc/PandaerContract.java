package com.pandaer.hyperos.ipc;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import java.util.Locale;

/**
 * Shared IPC contract between BluetoothHook (com.android.bluetooth),
 * MiLinkHook (com.milink.service), IslandToastHook (com.xiaomi.bluetooth),
 * SettingsHook (com.android.settings), and PandaerControlActivity (com.pandaer.hyperos).
 */
public final class PandaerContract {
    private PandaerContract() {}

    public static final String PACKAGE_MODULE = "com.pandaer.hyperos";
    public static final String PACKAGE_BLUETOOTH = "com.android.bluetooth";
    public static final String PACKAGE_MILINK = "com.milink.service";
    public static final String PACKAGE_XIAOMI_BT = "com.xiaomi.bluetooth";
    public static final String PACKAGE_SETTINGS = "com.android.settings";

    public static final String[] STATE_RECEIVER_PACKAGES = new String[] {
        PACKAGE_MILINK,
        PACKAGE_XIAOMI_BT,
        PACKAGE_SETTINGS,
        PACKAGE_MODULE
    };

    public static final String ACTION_OPEN_CONTROL = "com.pandaer.hyperos.ACTION_OPEN_CONTROL";
    public static final String ACTIVITY_CONTROL_CLASS = "com.pandaer.hyperos.ui.PandaerControlActivity";

    public static final String TARGET_UUID_STR = "0000079a-d102-11e1-9b23-00025b00a5a5";
    public static final String TARGET_PRODUCT_ID = "062012";
    public static final String DEFAULT_DEVICE_NAME = "PANDAER Air Pro 3";

    // Cross-process Broadcast Actions
    public static final String ACTION_STATE_CHANGED = "com.pandaer.hyperos.ACTION_STATE_CHANGED";
    public static final String ACTION_REQUEST_STATE = "com.pandaer.hyperos.ACTION_REQUEST_STATE";
    public static final String ACTION_COMMAND = "com.pandaer.hyperos.ACTION_COMMAND";
    public static final String ACTION_ERROR = "com.pandaer.hyperos.ACTION_ERROR";

    // Intent Extras
    public static final String EXTRA_STATE_BUNDLE = "state_bundle";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_ADDRESS = "device_address";
    public static final String EXTRA_DEVICE_NAME = "device_name";
    public static final String EXTRA_DEVICE = "device";
    public static final String EXTRA_BYPASS_SETTINGS = "pandaer_bypass";
    public static final String EXTRA_INT_VALUE = "int_value";
    public static final String EXTRA_BOOL_VALUE = "bool_value";
    public static final String EXTRA_SIDE = "side";
    public static final String EXTRA_ACT = "act";
    public static final String EXTRA_FN = "fn";
    public static final String EXTRA_ERROR_CODE = "error_code";
    public static final String EXTRA_ERROR_CMD = "error_cmd";

    // Commands (sent to com.android.bluetooth via ACTION_COMMAND)
    public static final String CMD_SET_ANC = "set_anc";
    public static final String CMD_SET_HOLD_CYCLE = "set_hold_cycle";
    public static final String CMD_SET_EQ = "set_eq";
    public static final String CMD_SET_WEAR_DETECTION = "set_wear_detection";
    public static final String CMD_SET_GAME_MODE = "set_game_mode";
    public static final String CMD_SET_WIND_NOISE = "set_wind_noise";
    public static final String CMD_SET_DUAL_CONNECT = "set_dual_connect";
    public static final String CMD_SET_SPATIAL_AUDIO = "set_spatial_audio";
    public static final String CMD_SET_BASS_WAVE = "set_bass_wave";
    public static final String CMD_SET_BASS_LEVEL = "set_bass_level";
    public static final String CMD_SET_GESTURE = "set_gesture";
    public static final String CMD_FIND_BUDS = "find_buds";
    public static final String CMD_REFRESH = "refresh";

    // ANC Bitmasks (live-verified on PANDAER Air Pro 3 / 062012: 0x010C / 0x0404)
    public static final int ANC_UNKNOWN = 0x00;
    public static final int ANC_OFF = 0x01;
    public static final int ANC_TRANSPARENCY = 0x02;
    public static final int ANC_LIGHT = 0x04;
    public static final int ANC_DEEP = 0x08;
    public static final int ANC_MEDIUM = 0x10;
    public static final int ANC_SMART = 0x20;
    public static final int ANC_ACTIVE_MASK = ANC_LIGHT | ANC_DEEP | ANC_MEDIUM | ANC_SMART;
    public static final int ANC_ALL_MASK = ANC_OFF | ANC_TRANSPARENCY | ANC_ACTIVE_MASK;
    public static final int ANC_HOLD_VALID_MASK = ANC_OFF | ANC_TRANSPARENCY | ANC_DEEP;

    // Built-in EQ Presets (live-verified on 062012: 0x010F / 0x0406)
    public static final int EQ_UNKNOWN = -1;
    public static final int EQ_BALANCED = 0;       // 均衡
    public static final int EQ_BASS_BOOST = 1;     // 重低音
    public static final int EQ_CLEAR_VOCALS = 2;   // 人声
    public static final int EQ_PURE_BASS = 3;      // 纯低音

    // BassWave level range (live-verified: 0x0124 / 0x041B FB 05 <s8>)
    public static final int BASS_LEVEL_MIN = -5;
    public static final int BASS_LEVEL_MAX = 5;

    // Wear State Bitmask (0x0109 / push 02)
    public static final int WEAR_UNKNOWN = -1;
    public static final int WEAR_BIT_OUT_OF_CASE = 0x01;
    public static final int WEAR_BIT_IN_EAR = 0x02;
    public static final int WEAR_BIT_LID_OPEN = 0x04;

    // Gesture Sides, Actions, and Functions (live-verified on 062012: 0x0108 / 0x0401)
    public static final int SIDE_LEFT = 0x01;
    public static final int SIDE_RIGHT = 0x02;
    public static final int SIDE_BOTH = 0x04;

    public static final int ACT_SINGLE = 0x01;
    public static final int ACT_DOUBLE = 0x02;
    public static final int ACT_TRIPLE = 0x03;
    public static final int ACT_HOLD = 0x04;
    public static final int ACT_LONG_HOLD = 0x05;

    public static final int FN_NONE = 0x00;
    public static final int FN_PLAY_PAUSE = 0x01;
    public static final int FN_VOICE_ASSISTANT = 0x03;
    public static final int FN_PREV_TRACK = 0x05;
    public static final int FN_NEXT_TRACK = 0x06;
    public static final int FN_ANC_CYCLE = 0x08;
    public static final int FN_VOLUME_UP = 0x0B;
    public static final int FN_VOLUME_DOWN = 0x0C;
    public static final int FN_SWITCH_DEVICE = 0x0D;
    public static final int FN_GAME_MODE = 0x11;
    public static final int FN_FACTORY_ALT = 0x13;

    // Error Codes
    public static final int ERR_NONE = 0;
    public static final int ERR_UNSUPPORTED = 0x01;
    public static final int ERR_REFUSED = 0x02;
    public static final int ERR_NOT_IN_EAR = 0x0E;
    public static final int ERR_DISCONNECTED = -1;

    public static boolean isPandaerAirPro3Name(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("pandaer") && lower.contains("air pro 3");
    }

    public static boolean isAncActiveMode(int ancMask) {
        return ancMask == ANC_LIGHT || ancMask == ANC_MEDIUM
                || ancMask == ANC_DEEP || ancMask == ANC_SMART;
    }

    public static void registerExportedReceiver(Context ctx, BroadcastReceiver receiver, IntentFilter filter) {
        if (ctx == null || receiver == null || filter == null) return;
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ctx.registerReceiver(receiver, filter);
        }
    }

    public static void requestState(Context ctx) {
        if (ctx == null) return;
        Intent intent = new Intent(ACTION_REQUEST_STATE);
        intent.setPackage(PACKAGE_BLUETOOTH);
        ctx.sendBroadcast(intent);
    }

    public static void sendCommand(Context ctx, String address, String cmd, Bundle extras) {
        if (ctx == null || cmd == null) return;
        Intent intent = new Intent(ACTION_COMMAND);
        intent.setPackage(PACKAGE_BLUETOOTH);
        intent.putExtra(EXTRA_CMD, cmd);
        if (address != null) intent.putExtra(EXTRA_ADDRESS, address);
        if (extras != null) intent.putExtras(extras);
        ctx.sendBroadcast(intent);
    }

    public static void sendSetAnc(Context ctx, String address, int ancMask) {
        Bundle b = new Bundle();
        b.putInt(EXTRA_INT_VALUE, ancMask);
        sendCommand(ctx, address, CMD_SET_ANC, b);
    }

    public static void sendSetHoldCycle(Context ctx, String address, int mask) {
        Bundle b = new Bundle();
        b.putInt(EXTRA_INT_VALUE, mask);
        sendCommand(ctx, address, CMD_SET_HOLD_CYCLE, b);
    }

    public static void sendSetEq(Context ctx, String address, int eqPreset) {
        Bundle b = new Bundle();
        b.putInt(EXTRA_INT_VALUE, eqPreset);
        sendCommand(ctx, address, CMD_SET_EQ, b);
    }

    public static void sendSetWearDetection(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_WEAR_DETECTION, b);
    }

    public static void sendSetGameMode(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_GAME_MODE, b);
    }

    public static void sendSetWindNoise(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_WIND_NOISE, b);
    }

    public static void sendSetDualConnect(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_DUAL_CONNECT, b);
    }

    public static void sendSetSpatialAudio(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_SPATIAL_AUDIO, b);
    }

    public static void sendSetBassWave(Context ctx, String address, boolean enabled) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, enabled);
        sendCommand(ctx, address, CMD_SET_BASS_WAVE, b);
    }

    public static void sendSetBassLevel(Context ctx, String address, int level) {
        Bundle b = new Bundle();
        b.putInt(EXTRA_INT_VALUE, level);
        sendCommand(ctx, address, CMD_SET_BASS_LEVEL, b);
    }

    public static void sendSetGesture(Context ctx, String address, int side, int act, int fn) {
        Bundle b = new Bundle();
        b.putInt(EXTRA_SIDE, side);
        b.putInt(EXTRA_ACT, act);
        b.putInt(EXTRA_FN, fn);
        sendCommand(ctx, address, CMD_SET_GESTURE, b);
    }

    public static void sendFindBuds(Context ctx, String address, boolean ring) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_BOOL_VALUE, ring);
        sendCommand(ctx, address, CMD_FIND_BUDS, b);
    }

    public static void sendRefresh(Context ctx, String address) {
        sendCommand(ctx, address, CMD_REFRESH, null);
    }

    public static Intent buildOpenControlIntent(String address, String name, BluetoothDevice device) {
        Intent intent = new Intent(ACTION_OPEN_CONTROL);
        intent.setPackage(PACKAGE_MODULE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (address != null) intent.putExtra(EXTRA_ADDRESS, address);
        if (name != null) intent.putExtra(EXTRA_DEVICE_NAME, name);
        if (device != null) intent.putExtra(EXTRA_DEVICE, device);
        return intent;
    }
}
