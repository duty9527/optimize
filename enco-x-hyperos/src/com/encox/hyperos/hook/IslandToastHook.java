package com.encox.hyperos.hook;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import com.encox.hyperos.ipc.EncoXContract;
import com.encox.hyperos.ipc.EncoXState;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * Hooks {@code com.xiaomi.bluetooth} (uid=1002, whitelisted for HyperOS 4 Super Island /
 * Focus Notifications {@code miui.focus.param} {@code param_v2}) to display a native
 * Super Island connection capsule & 3-battery (L/R/Case) focus card when OPPO Enco X (061410)
 * connects, and cleanly dismisses it upon disconnection without duplicate popups.
 */
public final class IslandToastHook {
    private static final String TAG = "[EncoX-Island] ";

    private static final String CHANNEL_ID = "ENCOX_HEADSET_ISLAND";
    // Static UI text <= 5 Chinese chars per global UI rule
    private static final String CHANNEL_NAME = "耳机连接";
    private static final String NOTIFY_TAG = "ENCOX_ISLAND_FOCUS";
    private static final int NOTIFY_ID = 60417;

    private static final String FOCUS_PIC_EARPHONE = "miui.focus.pic_earphone";
    private static final int ISLAND_TIMEOUT_SEC = 6;

    private static final AtomicBoolean sReceiverRegistered = new AtomicBoolean(false);
    private static final Object sSessionLock = new Object();

    private static volatile Context sAppContext;
    private static String sActiveSessionAddress = null;
    private static boolean sIslandPoppedForSession = false;
    private static String sLastBatteryLine = "";

    private IslandToastHook() {}

    public static void init(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            if (lpparam == null || !EncoXContract.PACKAGE_XIAOMI_BT.equals(lpparam.packageName)) {
                return;
            }
            // Only hook the main service process (com.xiaomi.bluetooth), skip :ui
            String proc = lpparam.processName != null ? lpparam.processName : "";
            if (!EncoXContract.PACKAGE_XIAOMI_BT.equals(proc)) {
                return;
            }

            XposedBridge.log(TAG + "Installing Super Island hook in " + proc);

            hookApplicationLifecycle(lpparam.classLoader);

            Context currentApp = getCurrentApplicationSafe();
            if (currentApp != null) {
                ensureInitialized(currentApp);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
            XposedBridge.log(t);
        }
    }

    private static void hookApplicationLifecycle(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) {
                            ensureInitialized((Context) param.thisObject);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "Application.onCreate hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook Application.onCreate failed: " + t);
        }

        try {
            Class<?> svcClass = findClassSafe(
                    "com.android.bluetooth.ble.app.headset.BluetoothHeadsetService", cl);
            if (svcClass != null) {
                XposedHelpers.findAndHookMethod(svcClass, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof Context) {
                                ensureInitialized((Context) param.thisObject);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "BluetoothHeadsetService.onCreate hook error: " + t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook BluetoothHeadsetService.onCreate failed: " + t);
        }
    }

    private static void ensureInitialized(Context rawContext) {
        if (rawContext == null) return;
        Context appCtx = rawContext.getApplicationContext();
        if (appCtx == null) appCtx = rawContext;
        sAppContext = appCtx;

        if (!sReceiverRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            IntentFilter ipcFilter = new IntentFilter();
            ipcFilter.addAction(EncoXContract.ACTION_STATE_CHANGED);
            EncoXContract.registerExportedReceiver(appCtx, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        onEncoXStateIntent(context != null ? context : sAppContext, intent);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "State receiver error: " + t);
                    }
                }
            }, ipcFilter);

            IntentFilter btFilter = new IntentFilter();
            btFilter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            btFilter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            EncoXContract.registerExportedReceiver(appCtx, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        onSystemBluetoothIntent(context != null ? context : sAppContext, intent);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "BT receiver error: " + t);
                    }
                }
            }, btFilter);

            XposedBridge.log(TAG + "Registered Super Island receivers; requesting initial state");
            EncoXContract.requestState(appCtx);
        } catch (Throwable t) {
            sReceiverRegistered.set(false);
            XposedBridge.log(TAG + "Failed registering receivers: " + t);
        }
    }

    private static void onSystemBluetoothIntent(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        String action = intent.getAction();
        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
            int btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                dismissIslandAndReset(ctx, "Bluetooth adapter off");
            }
            return;
        }
        if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            BluetoothDevice dev = getBluetoothDeviceExtra(intent);
            if (dev == null) return;
            String addr = safeNormalizedAddress(dev.getAddress());
            boolean shouldDismiss = false;
            synchronized (sSessionLock) {
                if (sActiveSessionAddress != null && sActiveSessionAddress.equals(addr)) {
                    shouldDismiss = true;
                }
            }
            if (shouldDismiss) {
                dismissIslandAndReset(ctx, "ACL disconnected for " + addr);
            }
        }
    }

    private static void onEncoXStateIntent(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        if (!EncoXContract.ACTION_STATE_CHANGED.equals(intent.getAction())) {
            return;
        }
        EncoXState state = EncoXState.fromIntent(intent);
        if (state == null) return;

        if (!state.connected) {
            dismissIslandAndReset(ctx, "EncoXState disconnected");
            return;
        }

        String normAddr = safeNormalizedAddress(state.address);
        if (normAddr.isEmpty()) {
            return;
        }

        boolean hasAnyValidBattery = isValidBattery(state.leftBattery)
                || isValidBattery(state.rightBattery)
                || isValidBattery(state.caseBattery);

        synchronized (sSessionLock) {
            if (!normAddr.equals(sActiveSessionAddress)) {
                sActiveSessionAddress = normAddr;
                sIslandPoppedForSession = false;
                sLastBatteryLine = "";
            }

            // Wait until at least one valid battery reading arrives before popping the Island
            if (!hasAnyValidBattery) {
                return;
            }

            String title = (state.name != null && !state.name.trim().isEmpty())
                    ? state.name.trim() : "OPPO Enco X";
            String batteryLine = formatThreeBatteryLine(state);
            String capsuleRightText = formatCapsuleRightText(state);

            if (!sIslandPoppedForSession) {
                sIslandPoppedForSession = true;
                sLastBatteryLine = batteryLine;
                postIslandNotification(ctx, state, title, batteryLine, capsuleRightText, true);
            } else if (!batteryLine.equals(sLastBatteryLine) && isOurNotificationActive(ctx)) {
                // Silent refresh in place (e.g. case battery arrives right after connecting) — never re-floats
                sLastBatteryLine = batteryLine;
                postIslandNotification(ctx, state, title, batteryLine, capsuleRightText, false);
            }
        }
    }

    private static void postIslandNotification(
            Context ctx,
            EncoXState state,
            String title,
            String batteryLine,
            String capsuleRightText,
            boolean firstPop) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            ensureSilentChannel(nm);

            int iconResId = resolveEarphoneDrawable(ctx);
            Icon earphoneIcon = Icon.createWithResource(ctx, iconResId);

            BluetoothDevice btDevice = resolveRemoteDevice(state.address);
            Intent openIntent = EncoXContract.buildOpenControlIntent(state.address, title, btDevice);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent contentPi = PendingIntent.getActivity(ctx, NOTIFY_ID, openIntent, piFlags);

            Bundle focusPics = new Bundle();
            focusPics.putParcelable(FOCUS_PIC_EARPHONE, earphoneIcon);

            Bundle extras = new Bundle();
            extras.putBundle("miui.focus.pics", focusPics);
            extras.putParcelable("miui.appIcon", earphoneIcon);

            Notification.Builder builder = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(iconResId)
                    .setContentTitle(title)
                    .setContentText(batteryLine)
                    .setContentIntent(contentPi)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(false)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .addExtras(extras);

            Notification notification = builder.build();
            String focusParamJson = buildFocusParamV2Json(title, batteryLine, capsuleRightText, firstPop);
            if (focusParamJson != null && notification.extras != null) {
                notification.extras.putString("miui.focus.param", focusParamJson);
            }

            nm.notify(NOTIFY_TAG, NOTIFY_ID, notification);
            XposedBridge.log(TAG + (firstPop ? "Popped" : "Updated")
                    + " Super Island for " + state.address + " [" + batteryLine + "]");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "postIslandNotification failed: " + t);
        }
    }

    private static String buildFocusParamV2Json(
            String title,
            String batteryLine,
            String capsuleRightText,
            boolean firstPop) {
        try {
            JSONObject picObj = new JSONObject();
            picObj.put("type", 1);
            picObj.put("pic", FOCUS_PIC_EARPHONE);

            JSONObject leftImgText = new JSONObject();
            leftImgText.put("type", 1);
            leftImgText.put("picInfo", picObj);

            JSONObject smallIsland = new JSONObject();
            smallIsland.put("imageTextInfoLeft", leftImgText);
            smallIsland.put("picInfo", picObj);

            JSONObject rightTextInfo = new JSONObject();
            rightTextInfo.put("title", capsuleRightText);
            rightTextInfo.put("showHighlightColor", false);

            JSONObject rightImgText = new JSONObject();
            rightImgText.put("type", 2);
            rightImgText.put("textInfo", rightTextInfo);

            JSONObject bigIsland = new JSONObject();
            bigIsland.put("imageTextInfoLeft", leftImgText);
            bigIsland.put("imageTextInfoRight", rightImgText);

            JSONObject paramIsland = new JSONObject();
            paramIsland.put("islandProperty", 1);
            paramIsland.put("islandTimeout", ISLAND_TIMEOUT_SEC);
            paramIsland.put("smallIslandArea", smallIsland);
            paramIsland.put("bigIslandArea", bigIsland);

            JSONObject animIcon = new JSONObject();
            animIcon.put("type", 0);
            animIcon.put("src", FOCUS_PIC_EARPHONE);
            animIcon.put("srcDark", FOCUS_PIC_EARPHONE);

            JSONObject iconTextInfo = new JSONObject();
            iconTextInfo.put("type", 1);
            iconTextInfo.put("title", title);
            iconTextInfo.put("content", batteryLine);
            iconTextInfo.put("animIconInfo", animIcon);

            JSONObject paramV2 = new JSONObject();
            paramV2.put("protocol", 1);
            paramV2.put("business", "btheadsetnotification");
            paramV2.put("updatable", true);
            paramV2.put("enableFloat", firstPop);
            paramV2.put("islandFirstFloat", firstPop);
            paramV2.put("isShowNotification", true);
            paramV2.put("reopen", firstPop);
            paramV2.put("hideDeco", false);
            paramV2.put("ticker", title);
            paramV2.put("param_island", paramIsland);
            paramV2.put("iconTextInfo", iconTextInfo);

            JSONObject root = new JSONObject();
            root.put("param_v2", paramV2);
            return root.toString();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "buildFocusParamV2Json error: " + t);
            return null;
        }
    }

    private static void ensureSilentChannel(NotificationManager nm) {
        try {
            NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
            if (existing != null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT);
            channel.setSound(null, null);
            channel.enableVibration(false);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureSilentChannel error: " + t);
        }
    }

    private static void dismissIslandAndReset(Context ctx, String reason) {
        boolean hadSession = false;
        synchronized (sSessionLock) {
            if (sActiveSessionAddress != null || sIslandPoppedForSession) {
                hadSession = true;
            }
            sActiveSessionAddress = null;
            sIslandPoppedForSession = false;
            sLastBatteryLine = "";
        }
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIFY_TAG, NOTIFY_ID);
            }
            if (hadSession) {
                XposedBridge.log(TAG + "Dismissed Super Island (" + reason + ")");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "dismissIslandAndReset error: " + t);
        }
    }

    private static boolean isOurNotificationActive(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            StatusBarNotification[] active = nm.getActiveNotifications();
            if (active == null) return false;
            for (StatusBarNotification sbn : active) {
                if (sbn != null && sbn.getId() == NOTIFY_ID && NOTIFY_TAG.equals(sbn.getTag())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String formatThreeBatteryLine(EncoXState s) {
        StringBuilder sb = new StringBuilder();
        if (isValidBattery(s.leftBattery)) {
            sb.append("L ").append(s.leftBattery).append('%');
            if (s.leftCharging) sb.append('⚡');
        }
        if (isValidBattery(s.rightBattery)) {
            if (sb.length() > 0) sb.append("  ");
            sb.append("R ").append(s.rightBattery).append('%');
            if (s.rightCharging) sb.append('⚡');
        }
        if (isValidBattery(s.caseBattery)) {
            if (sb.length() > 0) sb.append("  ");
            sb.append("盒 ").append(s.caseBattery).append('%');
            if (s.caseCharging) sb.append('⚡');
        }
        return sb.toString();
    }

    private static String formatCapsuleRightText(EncoXState s) {
        boolean hasL = isValidBattery(s.leftBattery);
        boolean hasR = isValidBattery(s.rightBattery);
        if (hasL && hasR) {
            return s.leftBattery + "%·" + s.rightBattery + "%";
        }
        if (hasL) {
            return "L " + s.leftBattery + "%";
        }
        if (hasR) {
            return "R " + s.rightBattery + "%";
        }
        if (isValidBattery(s.caseBattery)) {
            return "盒 " + s.caseBattery + "%";
        }
        return "";
    }

    private static boolean isValidBattery(int val) {
        return val >= 0 && val <= 100;
    }

    private static int resolveEarphoneDrawable(Context ctx) {
        try {
            int resId = ctx.getResources().getIdentifier(
                    "earphone", "drawable", EncoXContract.PACKAGE_XIAOMI_BT);
            if (resId != 0) {
                return resId;
            }
        } catch (Throwable ignored) {
        }
        return android.R.drawable.stat_sys_data_bluetooth;
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice resolveRemoteDevice(String address) {
        String norm = safeNormalizedAddress(address);
        if (norm.isEmpty()) return null;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                return adapter.getRemoteDevice(norm);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice getBluetoothDeviceExtra(Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            }
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String safeNormalizedAddress(String address) {
        if (address == null) return "";
        return address.trim().toUpperCase(Locale.ROOT);
    }

    private static Class<?> findClassSafe(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Context getCurrentApplicationSafe() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method m = atClass.getDeclaredMethod("currentApplication");
            m.setAccessible(true);
            Object app = m.invoke(null);
            return (app instanceof Context) ? (Context) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
