package com.pandaer.hyperos.hook;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pandaer.hyperos.ipc.PandaerContract;
import com.pandaer.hyperos.ipc.PandaerState;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hooks HyperOS 4 (Android 17) Device Center / MiLink runtime ({@code com.milink.service:core}
 * and {@code com.milink.service:ui}) so PANDAER Air Pro 3 (062012) renders native 3-battery
 * (L/R/Case) + 3-state ANC card (Close / ANC / Transparency) + Find Earbuds + "Additional settings"
 * jump to {@code PandaerControlActivity}, while 100% passing through all other headsets.
 */
public final class MiLinkHook {
    private static final String TAG = "[Pandaer-MiLink] ";

    /**
     * Generic white dual-ear TWS ID in {@code he.b.i()}:
     * - Clean white TWS icon
     * - 3-state ANC card (Off / ANC / Transparency)
     * - Hides incompatible Xiaomi spatial audio card
     */
    private static final String SPOOF_DEVICE_ID = "01011603";

    private static final int UPDATE_NONE = -1;
    private static final int UPDATE_ACTIVE_CHANGE = 2;
    private static final int UPDATE_PROPERTY_CHANGED = 4;
    private static final int UPDATE_BATTERY_CHANGED = 7;
    private static final int UPDATE_MODE_CHANGED = 8;
    private static final int UPDATE_FIND_RING_CHANGED = 10;

    private static final float COMPACT_ANC_CARD_HEIGHT_DP = 48f;
    private static final float COMPACT_ANC_CARD_PADDING_DP = 3f;
    private static final float COMPACT_ANC_ICON_SIZE_DP = 18f;
    private static final float COMPACT_ANC_ICON_BOTTOM_MARGIN_DP = 1f;
    private static final float COMPACT_ANC_TEXT_SIZE_SP = 10.5f;
    private static final float COMPACT_ANC_ITEM_HPAD_DP = 4f;
    private static final float COMPACT_ANC_ITEM_VPAD_DP = 2f;
    private static final Map<Object, Boolean> sCompactAncDetails =
            Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());

    private static final int RESULT_SUCCESS = 100;
    private static final int RESULT_FAILED = 201;
    private static final int RESULT_HEADSET_NOT_WORN = 209;
    private static final int RESULT_FIND_RING_IN_EAR_CONFIRM = 231;

    private static final int MI_ANC_CLOSE = 0;
    private static final int MI_ANC_ON = 1;
    private static final int MI_ANC_TRANSPARENT = 2;

    private static final int MI_RING_STOPPED = 3;
    private static final int MI_RING_ACTIVE = 103;

    private static final AtomicBoolean sReceiverRegistered = new AtomicBoolean(false);
    private static volatile Context sAppContext;
    private static volatile ClassLoader sClassLoader;

    private static volatile PandaerState sLatestState;
    private static volatile String sLastKnownPandaerAddress = "";
    private static volatile int sLastActiveAncSubMode = PandaerContract.ANC_DEEP;
    private static volatile long sLastRequestStateMs = 0L;

    private static volatile WeakReference<Object> sAncControllerRef = new WeakReference<Object>(null);
    private static volatile WeakReference<Object> sDiscoveryRef = new WeakReference<Object>(null);
    private static volatile PendingAncWait sPendingAncWait;

    private MiLinkHook() {}

    private static final class PendingAncWait {
        final int targetMask;
        final long createdAtMs;
        final long prevErrorTimeMs;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile int errorCode = PandaerContract.ERR_NONE;
        volatile boolean stateUpdated = false;

        PendingAncWait(int targetMask, long prevErrorTimeMs) {
            this.targetMask = targetMask;
            this.createdAtMs = System.currentTimeMillis();
            this.prevErrorTimeMs = prevErrorTimeMs;
        }
    }

    public static void init(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            if (lpparam == null || !PandaerContract.PACKAGE_MILINK.equals(lpparam.packageName)) {
                return;
            }
            String proc = lpparam.processName != null ? lpparam.processName : "";
            if (proc.endsWith(":provider")
                    || proc.endsWith(":pushservice")
                    || proc.endsWith(":appfunctions")) {
                return;
            }

            final ClassLoader cl = lpparam.classLoader;
            sClassLoader = cl;

            if (proc.endsWith(":ui")) {
                hookHeadSetsDetailUi(cl, proc);
                hookBluetoothServiceClientUi(cl, proc);
                return;
            }

            Class<?> ancCtrlClass = findClassSafe("com.miui.headset.runtime.AncBatteryController", cl);
            if (ancCtrlClass == null) {
                return;
            }

            XposedBridge.log(TAG + "Installing hooks in process " + proc);

            hookContextLifecycle(cl);
            hookDiscoveryImpl(cl);
            hookAncBatteryController(ancCtrlClass);

            Context currentApp = getCurrentApplicationSafe();
            if (currentApp != null) {
                ensureReceiverRegistered(currentApp);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
            XposedBridge.log(t);
        }
    }

    private static void hookContextLifecycle(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) {
                            ensureReceiverRegistered((Context) param.thisObject);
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
            Class<?> profileCtxClass = findClassSafe("com.miui.headset.runtime.ProfileContext", cl);
            if (profileCtxClass != null) {
                XposedHelpers.findAndHookMethod(profileCtxClass, "install", Context.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args != null && param.args.length > 0 && param.args[0] instanceof Context) {
                                ensureReceiverRegistered((Context) param.args[0]);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "ProfileContext.install hook error: " + t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook ProfileContext.install failed: " + t);
        }
    }

    private static void hookDiscoveryImpl(ClassLoader cl) {
        try {
            Class<?> discoveryClass = findClassSafe("com.miui.headset.runtime.DiscoveryImpl", cl);
            if (discoveryClass == null) return;
            XposedBridge.hookAllMethods(discoveryClass, "onInitialize", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject != null) {
                            sDiscoveryRef = new WeakReference<Object>(param.thisObject);
                            requestStateThrottled();
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "DiscoveryImpl.onInitialize hook error: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(discoveryClass, "startDiscovery", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject != null) {
                            sDiscoveryRef = new WeakReference<Object>(param.thisObject);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "DiscoveryImpl.startDiscovery hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDiscoveryImpl failed: " + t);
        }
    }

    private static void hookAncBatteryController(Class<?> ancCtrlClass) {
        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "getDeviceId",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaer(dev)) {
                                    param.setResult(SPOOF_DEVICE_ID);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getDeviceId hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook getDeviceId failed: " + t);
        }

        try {
            XposedBridge.hookAllMethods(ancCtrlClass, "onActiveDeviceChange", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        captureController(param.thisObject);
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                            return;
                        }
                        BluetoothDevice dev = extractBluetoothDevice(param.args[0]);
                        if (isTargetPandaer(dev)) {
                            XposedBridge.log(TAG + "onActiveDeviceChange matched PANDAER Air Pro 3 ("
                                    + safeAddress(dev) + "), bypassing connectMma");
                            param.args[0] = null;
                            requestStateThrottled();
                            invokeNotifyDeviceIdUpdate(param.thisObject, dev, SPOOF_DEVICE_ID);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "onActiveDeviceChange hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook onActiveDeviceChange failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "getBatteryLevelCache",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaer(dev)) {
                                    param.setResult(buildMiLinkBatteryList(sLatestState));
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getBatteryLevelCache hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook getBatteryLevelCache failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "getAncState",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaer(dev)) {
                                    param.setResult(Integer.valueOf(mapPandaerAncToMiLink(sLatestState)));
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getAncState hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook getAncState failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "getHeadsetPropertyBlock",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaer(dev)) {
                                    requestStateThrottled();
                                    schedulePropertyChanged(dev, UPDATE_PROPERTY_CHANGED, 30L);
                                    param.setResult(Integer.valueOf(RESULT_SUCCESS));
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getHeadsetPropertyBlock hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook getHeadsetPropertyBlock failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "setAncStateBlock",
                    BluetoothDevice.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (!isTargetPandaer(dev)) {
                                    return;
                                }
                                int opAncMode = ((Integer) param.args[1]).intValue();
                                int res = handleSetAncBlock(dev, opAncMode);
                                param.setResult(Integer.valueOf(res));
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "setAncStateBlock hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook setAncStateBlock failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "getFindRingState",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaer(dev)) {
                                    PandaerState s = sLatestState;
                                    int ringState = (s != null && s.findingBuds) ? MI_RING_ACTIVE : MI_RING_STOPPED;
                                    param.setResult(Integer.valueOf(ringState));
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getFindRingState hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook getFindRingState failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "setFindRing",
                    BluetoothDevice.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (!isTargetPandaer(dev)) {
                                    return;
                                }
                                int status = ((Integer) param.args[1]).intValue();
                                int res = handleSetFindRing(dev, status);
                                param.setResult(Integer.valueOf(res));
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "setFindRing hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook setFindRing failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    ancCtrlClass,
                    "switchToHeadsetActivity",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureController(param.thisObject);
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (!isTargetPandaer(dev)) {
                                    return;
                                }
                                openControlActivity(dev);
                                param.setResult(null);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "switchToHeadsetActivity hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook switchToHeadsetActivity failed: " + t);
        }
    }

    private static void captureController(Object controller) {
        if (controller == null) return;
        if (sAncControllerRef.get() != controller) {
            sAncControllerRef = new WeakReference<Object>(controller);
        }
        if (sAppContext == null) {
            try {
                Field f = findFieldRecursive(controller.getClass(), "context");
                if (f != null) {
                    Object ctx = f.get(controller);
                    if (ctx instanceof Context) {
                        ensureReceiverRegistered((Context) ctx);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void ensureReceiverRegistered(Context rawContext) {
        if (rawContext == null) return;
        Context appCtx = rawContext.getApplicationContext();
        if (appCtx == null) appCtx = rawContext;
        sAppContext = appCtx;

        if (!sReceiverRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(PandaerContract.ACTION_STATE_CHANGED);
            filter.addAction(PandaerContract.ACTION_ERROR);
            PandaerContract.registerExportedReceiver(appCtx, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        handleIncomingBroadcast(intent);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "BroadcastReceiver error: " + t);
                    }
                }
            }, filter);
            XposedBridge.log(TAG + "Registered exported state/error receiver; requesting initial state");
            PandaerContract.requestState(appCtx);
            sLastRequestStateMs = System.currentTimeMillis();
        } catch (Throwable t) {
            sReceiverRegistered.set(false);
            XposedBridge.log(TAG + "Failed registering BroadcastReceiver: " + t);
        }
    }

    private static void handleIncomingBroadcast(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (PandaerContract.ACTION_ERROR.equals(action)) {
            int errCode = intent.getIntExtra(PandaerContract.EXTRA_ERROR_CODE, PandaerContract.ERR_NONE);
            String errCmd = intent.getStringExtra(PandaerContract.EXTRA_ERROR_CMD);
            PendingAncWait wait = sPendingAncWait;
            if (wait != null && (errCmd == null || errCmd.isEmpty() || PandaerContract.CMD_SET_ANC.equals(errCmd))) {
                wait.errorCode = errCode != 0 ? errCode : PandaerContract.ERR_REFUSED;
                wait.latch.countDown();
            }
            return;
        }

        if (!PandaerContract.ACTION_STATE_CHANGED.equals(action)) {
            return;
        }
        PandaerState newState = PandaerState.fromIntent(intent);
        if (newState == null) return;

        PandaerState prevState = sLatestState;
        sLatestState = newState;
        if (newState.address != null && !newState.address.isEmpty()) {
            sLastKnownPandaerAddress = newState.address;
        }

        if (PandaerContract.isAncActiveMode(newState.ancMode)) {
            sLastActiveAncSubMode = newState.ancMode;
        }

        PendingAncWait wait = sPendingAncWait;
        if (wait != null) {
            if (newState.lastErrorCode == PandaerContract.ERR_NOT_IN_EAR
                    && PandaerContract.CMD_SET_ANC.equals(newState.lastErrorCommand)
                    && newState.lastErrorTimeMs >= wait.createdAtMs
                    && newState.lastErrorTimeMs > wait.prevErrorTimeMs) {
                wait.errorCode = PandaerContract.ERR_NOT_IN_EAR;
                wait.latch.countDown();
            } else if (newState.ancMode == wait.targetMask) {
                wait.stateUpdated = true;
                wait.latch.countDown();
            }
        }

        if (!newState.connected || newState.address == null || newState.address.isEmpty()) {
            if (prevState != null && prevState.connected) {
                XposedBridge.log(TAG + "PANDAER Air Pro 3 disconnected; refreshing DiscoveryImpl active device");
                triggerDiscoveryRefreshOrUpdate(null, UPDATE_ACTIVE_CHANGE, true);
            }
            return;
        }

        BluetoothDevice btDev = resolveBluetoothDevice(newState.address);
        boolean newlyConnected = (prevState == null || !prevState.connected
                || !newState.address.equalsIgnoreCase(prevState.address));
        int updateType = determineUpdateType(prevState, newState);
        if (!newlyConnected && updateType == UPDATE_NONE) {
            return;
        }
        if (updateType == UPDATE_NONE) {
            updateType = UPDATE_PROPERTY_CHANGED;
        }

        if (newlyConnected && btDev != null) {
            Object ctrl = sAncControllerRef.get();
            if (ctrl != null) {
                invokeNotifyDeviceIdUpdate(ctrl, btDev, SPOOF_DEVICE_ID);
            }
        }
        triggerDiscoveryRefreshOrUpdate(btDev, updateType, newlyConnected);
    }

    private static int determineUpdateType(PandaerState prev, PandaerState curr) {
        if (prev == null || !prev.connected || !curr.address.equalsIgnoreCase(prev.address)) {
            return UPDATE_PROPERTY_CHANGED;
        }
        boolean batChanged = prev.leftBattery != curr.leftBattery
                || prev.rightBattery != curr.rightBattery
                || prev.caseBattery != curr.caseBattery
                || prev.leftCharging != curr.leftCharging
                || prev.rightCharging != curr.rightCharging
                || prev.caseCharging != curr.caseCharging;
        boolean ancChanged = mapPandaerAncToMiLink(prev) != mapPandaerAncToMiLink(curr);
        boolean ringChanged = prev.findingBuds != curr.findingBuds;

        int changedKinds = (batChanged ? 1 : 0) + (ancChanged ? 1 : 0) + (ringChanged ? 1 : 0);
        if (changedKinds == 0) {
            return UPDATE_NONE;
        }
        if (changedKinds != 1) {
            return UPDATE_PROPERTY_CHANGED;
        }
        if (batChanged) return UPDATE_BATTERY_CHANGED;
        if (ancChanged) return UPDATE_MODE_CHANGED;
        return UPDATE_FIND_RING_CHANGED;
    }

    private static boolean isTargetPandaer(BluetoothDevice dev) {
        if (dev == null) return false;
        String addr = safeAddress(dev);
        if (addr.isEmpty()) return false;

        PandaerState s = sLatestState;
        if (s != null && s.connected && s.address != null && !s.address.isEmpty()) {
            return addr.equalsIgnoreCase(s.address);
        }

        String devName = safeDeviceName(dev);
        if (isExcludedOtherBrand(devName)) {
            return false;
        }
        boolean knownMac = !sLastKnownPandaerAddress.isEmpty() && addr.equalsIgnoreCase(sLastKnownPandaerAddress);
        boolean nameMatch = PandaerContract.isPandaerAirPro3Name(devName);
        boolean uuidMatch = hasTargetUuid(dev) && devName.toLowerCase(Locale.ROOT).contains("pandaer");
        if ((knownMac || nameMatch || uuidMatch) && isBluetoothDeviceConnected(dev)) {
            requestStateThrottled();
            return true;
        }
        return false;
    }

    private static boolean isExcludedOtherBrand(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("oppo") || lower.contains("enco") || lower.contains("oneplus");
    }

    private static boolean hasTargetUuid(BluetoothDevice dev) {
        if (dev == null) return false;
        try {
            ParcelUuid[] uuids = dev.getUuids();
            if (uuids == null) return false;
            for (ParcelUuid u : uuids) {
                if (u != null && PandaerContract.TARGET_UUID_STR.equalsIgnoreCase(u.toString())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isBluetoothDeviceConnected(BluetoothDevice dev) {
        if (dev == null) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("isConnected");
            Object res = m.invoke(dev);
            if (res instanceof Boolean) {
                return ((Boolean) res).booleanValue();
            }
        } catch (Throwable ignored) {}
        try {
            ClassLoader cl = sClassLoader;
            if (cl != null) {
                Class<?> profileCtxClass = findClassSafe("com.miui.headset.runtime.ProfileContext", cl);
                if (profileCtxClass != null) {
                    Field instField = profileCtxClass.getDeclaredField("INSTANCE");
                    instField.setAccessible(true);
                    Object instance = instField.get(null);
                    if (instance != null) {
                        Method m = profileCtxClass.getDeclaredMethod("isConnected", BluetoothDevice.class);
                        m.setAccessible(true);
                        Object res = m.invoke(instance, dev);
                        if (res instanceof Boolean) {
                            return ((Boolean) res).booleanValue();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void requestStateThrottled() {
        Context ctx = sAppContext;
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - sLastRequestStateMs >= 1500L) {
            sLastRequestStateMs = now;
            try {
                PandaerContract.requestState(ctx);
            } catch (Throwable ignored) {}
        }
    }

    private static List<Integer> buildMiLinkBatteryList(PandaerState s) {
        if (s == null || !s.connected) {
            return Arrays.asList(-1, -1, -1, 0, 0, 0);
        }
        int box = clampBattery(s.caseBattery);
        int left = clampBattery(s.leftBattery);
        int right = clampBattery(s.rightBattery);
        int boxChg = (box >= 0 && s.caseCharging) ? 1 : 0;
        int leftChg = (left >= 0 && s.leftCharging) ? 1 : 0;
        int rightChg = (right >= 0 && s.rightCharging) ? 1 : 0;
        // Exact HyperOS 4 MiLink order: [0=box, 1=left, 2=right, 3=boxChg, 4=leftChg, 5=rightChg]
        return Arrays.asList(box, left, right, boxChg, leftChg, rightChg);
    }

    private static int clampBattery(int level) {
        if (level < 0 || level > 100) return -1;
        return level;
    }

    private static int mapPandaerAncToMiLink(PandaerState s) {
        if (s == null) return MI_ANC_CLOSE;
        if (PandaerContract.isAncActiveMode(s.ancMode)) {
            return MI_ANC_ON;
        }
        if (s.ancMode == PandaerContract.ANC_TRANSPARENCY) {
            return MI_ANC_TRANSPARENT;
        }
        return MI_ANC_CLOSE;
    }

    private static int handleSetAncBlock(BluetoothDevice dev, int opAncMode) {
        Context ctx = sAppContext;
        if (ctx == null) {
            return RESULT_FAILED;
        }
        final int targetMask;
        if (opAncMode == MI_ANC_ON) {
            int sub = sLastActiveAncSubMode;
            targetMask = PandaerContract.isAncActiveMode(sub) ? sub : PandaerContract.ANC_DEEP;
        } else if (opAncMode == MI_ANC_TRANSPARENT) {
            targetMask = PandaerContract.ANC_TRANSPARENCY;
        } else if (opAncMode == MI_ANC_CLOSE) {
            targetMask = PandaerContract.ANC_OFF;
        } else {
            return RESULT_FAILED;
        }

        String addr = safeAddress(dev);
        PandaerState curState = sLatestState;
        long baselineErrTs = (curState != null) ? curState.lastErrorTimeMs : 0L;
        PendingAncWait wait = new PendingAncWait(targetMask, baselineErrTs);
        sPendingAncWait = wait;
        try {
            PandaerContract.sendSetAnc(ctx, addr, targetMask);
            if (Looper.myLooper() != Looper.getMainLooper()) {
                wait.latch.await(1300L, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sendSetAnc failed: " + t);
            return RESULT_FAILED;
        } finally {
            if (sPendingAncWait == wait) {
                sPendingAncWait = null;
            }
        }

        if (wait.errorCode == PandaerContract.ERR_NOT_IN_EAR) {
            XposedBridge.log(TAG + "setAncStateBlock rejected by buds (0x0E not in ear) -> 209");
            schedulePropertyChanged(dev, UPDATE_MODE_CHANGED, 20L);
            return RESULT_HEADSET_NOT_WORN;
        }
        if (wait.errorCode != PandaerContract.ERR_NONE) {
            XposedBridge.log(TAG + "setAncStateBlock error 0x" + Integer.toHexString(wait.errorCode) + " -> 201");
            schedulePropertyChanged(dev, UPDATE_MODE_CHANGED, 20L);
            return RESULT_FAILED;
        }

        PandaerState s = sLatestState;
        if (!wait.stateUpdated && s != null && s.connected) {
            PandaerState optimistic = s.copy();
            optimistic.ancMode = targetMask;
            sLatestState = optimistic;
        }
        schedulePropertyChanged(dev, UPDATE_MODE_CHANGED, 20L);
        return RESULT_SUCCESS;
    }

    private static int handleSetFindRing(BluetoothDevice dev, int status) {
        Context ctx = sAppContext;
        if (ctx == null) return RESULT_FAILED;
        PandaerState s = sLatestState;
        if (status == 1 && s != null && s.isAnyInEar()) {
            return RESULT_FIND_RING_IN_EAR_CONFIRM;
        }
        boolean startRing = (status == 1 || status == 11);
        if (!startRing && status != 0) {
            return RESULT_SUCCESS;
        }
        PandaerContract.sendFindBuds(ctx, safeAddress(dev), startRing);
        if (s != null) {
            PandaerState updated = s.copy();
            updated.findingBuds = startRing;
            sLatestState = updated;
        }
        schedulePropertyChanged(dev, UPDATE_FIND_RING_CHANGED, 20L);
        return RESULT_SUCCESS;
    }

    private static void openControlActivity(BluetoothDevice dev) {
        Context ctx = sAppContext;
        if (ctx == null) {
            ctx = getCurrentApplicationSafe();
        }
        if (ctx == null) return;
        PandaerState s = sLatestState;
        String addr = safeAddress(dev);
        if (addr.isEmpty() && s != null) {
            addr = s.address;
        }
        String name = (s != null && s.name != null && !s.name.isEmpty()) ? s.name : safeDeviceName(dev);
        if (name == null || name.isEmpty()) {
            name = PandaerContract.DEFAULT_DEVICE_NAME;
        }
        Intent intent = PandaerContract.buildOpenControlIntent(addr, name, dev);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        ctx.startActivity(intent);
        XposedBridge.log(TAG + "Launched ACTION_OPEN_CONTROL for " + addr);
    }

    private static void triggerDiscoveryRefreshOrUpdate(
            final BluetoothDevice btDev,
            final int updateType,
            final boolean forceActiveCheck) {
        Handler sysHandler = getSystemBroadcastHandler();
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    Object discovery = sDiscoveryRef.get();
                    if (discovery != null) {
                        Object activeHeadset = getFieldValueSafe(discovery, "activeHeadset");
                        String activeAddr = extractHeadsetAddress(activeHeadset);
                        String activeDevId = extractHeadsetDeviceId(activeHeadset);
                        String targetAddr = safeAddress(btDev);

                        if (btDev == null) {
                            if (activeHeadset != null) {
                                invokeNoArgMethodSafe(discovery, "onActiveDeviceChanged");
                            }
                            return;
                        }
                        if (activeHeadset == null
                                || (!targetAddr.isEmpty() && !targetAddr.equalsIgnoreCase(activeAddr))
                                || !SPOOF_DEVICE_ID.equals(activeDevId)
                                || forceActiveCheck) {
                            invokeNoArgMethodSafe(discovery, "onActiveDeviceChanged");
                        }
                    }
                    if (btDev != null) {
                        invokePropertyChangeListener(btDev, updateType);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "triggerDiscoveryRefreshOrUpdate error: " + t);
                }
            }
        };
        if (sysHandler != null) {
            sysHandler.post(task);
        } else {
            task.run();
        }
    }

    private static void schedulePropertyChanged(final BluetoothDevice btDev, final int updateType, long delayMs) {
        if (btDev == null) return;
        Handler sysHandler = getSystemBroadcastHandler();
        if (sysHandler != null) {
            sysHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    invokePropertyChangeListener(btDev, updateType);
                }
            }, delayMs);
        } else {
            invokePropertyChangeListener(btDev, updateType);
        }
    }

    private static void invokePropertyChangeListener(BluetoothDevice btDev, int updateType) {
        if (btDev == null) return;
        try {
            ClassLoader cl = sClassLoader;
            if (cl == null) return;
            Class<?> profileCtxClass = findClassSafe("com.miui.headset.runtime.ProfileContext", cl);
            if (profileCtxClass == null) return;
            Field instField = profileCtxClass.getDeclaredField("INSTANCE");
            instField.setAccessible(true);
            Object instance = instField.get(null);
            if (instance == null) return;

            Method getter = profileCtxClass.getDeclaredMethod("getHeadsetPropertyChangeListener");
            getter.setAccessible(true);
            Object listener = getter.invoke(instance);
            if (listener == null) return;

            for (Method m : listener.getClass().getMethods()) {
                if ("invoke".equals(m.getName()) && m.getParameterTypes().length == 2) {
                    m.setAccessible(true);
                    m.invoke(listener, btDev, Integer.valueOf(updateType));
                    return;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "invokePropertyChangeListener error: " + t);
        }
    }

    private static void invokeNotifyDeviceIdUpdate(Object ancController, BluetoothDevice btDev, String deviceId) {
        if (ancController == null || btDev == null) return;
        try {
            Method m = ancController.getClass().getDeclaredMethod(
                    "notifyDeviceIdUpdate", BluetoothDevice.class, String.class);
            m.setAccessible(true);
            m.invoke(ancController, btDev, deviceId);
        } catch (Throwable ignored) {}
    }

    private static Handler getSystemBroadcastHandler() {
        try {
            ClassLoader cl = sClassLoader;
            if (cl == null) return null;
            Class<?> ktClass = findClassSafe("com.miui.headset.runtime.DiscoveryKt", cl);
            if (ktClass == null) return null;
            Method m = ktClass.getDeclaredMethod("getSYSTEM_BROADCAST_HANDLER");
            m.setAccessible(true);
            Object h = m.invoke(null);
            return (h instanceof Handler) ? (Handler) h : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice resolveBluetoothDevice(String address) {
        if (address == null || address.isEmpty()) return null;
        try {
            ClassLoader cl = sClassLoader;
            if (cl != null) {
                Class<?> profileCtxClass = findClassSafe("com.miui.headset.runtime.ProfileContext", cl);
                if (profileCtxClass != null) {
                    Field instField = profileCtxClass.getDeclaredField("INSTANCE");
                    instField.setAccessible(true);
                    Object instance = instField.get(null);
                    if (instance != null) {
                        Method m = profileCtxClass.getDeclaredMethod("obtainBluetoothDevice", String.class);
                        m.setAccessible(true);
                        Object dev = m.invoke(instance, address);
                        if (dev instanceof BluetoothDevice) {
                            return (BluetoothDevice) dev;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                return adapter.getRemoteDevice(address.toUpperCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static BluetoothDevice extractBluetoothDevice(Object headsetDevice) {
        if (headsetDevice == null) return null;
        if (headsetDevice instanceof BluetoothDevice) return (BluetoothDevice) headsetDevice;
        try {
            Method m = headsetDevice.getClass().getMethod("getBluetoothDevice");
            m.setAccessible(true);
            Object res = m.invoke(headsetDevice);
            if (res instanceof BluetoothDevice) return (BluetoothDevice) res;
        } catch (Throwable ignored) {}
        Object fieldVal = getFieldValueSafe(headsetDevice, "bluetoothDevice");
        return (fieldVal instanceof BluetoothDevice) ? (BluetoothDevice) fieldVal : null;
    }

    private static String extractHeadsetAddress(Object headsetDevice) {
        if (headsetDevice == null) return "";
        try {
            Method m = headsetDevice.getClass().getMethod("getAddress");
            m.setAccessible(true);
            Object res = m.invoke(headsetDevice);
            if (res instanceof String) return (String) res;
        } catch (Throwable ignored) {}
        BluetoothDevice dev = extractBluetoothDevice(headsetDevice);
        return safeAddress(dev);
    }

    private static String extractHeadsetDeviceId(Object headsetDevice) {
        if (headsetDevice == null) return "";
        try {
            Method m = headsetDevice.getClass().getMethod("getDeviceId");
            m.setAccessible(true);
            Object res = m.invoke(headsetDevice);
            if (res instanceof String) return (String) res;
        } catch (Throwable ignored) {}
        Object fieldVal = getFieldValueSafe(headsetDevice, "deviceId");
        return (fieldVal instanceof String) ? (String) fieldVal : "";
    }

    private static String safeAddress(BluetoothDevice dev) {
        if (dev == null) return "";
        try {
            String addr = dev.getAddress();
            return addr != null ? addr : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safeDeviceName(BluetoothDevice dev) {
        if (dev == null) return "";
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                String alias = dev.getAlias();
                if (alias != null && !alias.isEmpty()) return alias;
            }
        } catch (Throwable ignored) {}
        try {
            String name = dev.getName();
            return name != null ? name : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Class<?> findClassSafe(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findFieldRecursive(Class<?> cls, String fieldName) {
        Class<?> curr = cls;
        while (curr != null && curr != Object.class) {
            try {
                Field f = curr.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                curr = curr.getSuperclass();
            }
        }
        return null;
    }

    private static Object getFieldValueSafe(Object target, String fieldName) {
        if (target == null) return null;
        try {
            Field f = findFieldRecursive(target.getClass(), fieldName);
            return f != null ? f.get(target) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invokeNoArgMethodSafe(Object target, String methodName) {
        if (target == null) return;
        Class<?> curr = target.getClass();
        while (curr != null && curr != Object.class) {
            try {
                Method m = curr.getDeclaredMethod(methodName);
                m.setAccessible(true);
                m.invoke(target);
                return;
            } catch (NoSuchMethodException ignored) {
                curr = curr.getSuperclass();
            } catch (Throwable t) {
                XposedBridge.log(TAG + "invoke " + methodName + " error: " + t);
                return;
            }
        }
    }

    // --- Control Center Device Center UI (com.milink.service:ui) ---

    private static void hookHeadSetsDetailUi(ClassLoader cl, String proc) {
        try {
            Class<?> detailClass = findClassSafe("com.miui.circulateplus.world.headset.HeadSetsDetail", cl);
            if (detailClass == null) return;

            Method bindMethod = null;
            Method modeHeightMethod = null;
            for (Method m : detailClass.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 4
                        && "com.miui.circulate.api.service.CirculateServiceInfo".equals(params[0].getName())
                        && "com.miui.circulate.api.protocol.headset.HeadsetDeviceInfo".equals(params[2].getName())) {
                    bindMethod = m;
                } else if (params.length == 1
                        && params[0] == boolean.class
                        && m.getReturnType() == float.class) {
                    modeHeightMethod = m;
                }
            }
            if (bindMethod == null) return;

            XposedBridge.hookMethod(bindMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) return;
                        View detailView = (View) param.thisObject;
                        Object headsetDeviceInfo = (param.args != null && param.args.length > 2) ? param.args[2] : null;
                        if (isPandaerHeadsetDeviceInfo(headsetDeviceInfo)) {
                            sCompactAncDetails.put(detailView, Boolean.TRUE);
                            applyCompactAncPill(detailView);
                        } else {
                            sCompactAncDetails.remove(detailView);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "HeadSetsDetail bind UI hook error: " + t);
                    }
                }
            });

            if (modeHeightMethod != null) {
                XposedBridge.hookMethod(modeHeightMethod, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.thisObject != null
                                && Boolean.TRUE.equals(sCompactAncDetails.get(param.thisObject))
                                && param.args != null && param.args.length == 1) {
                            param.args[0] = Boolean.FALSE;
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!(param.thisObject instanceof View)) return;
                            if (!Boolean.TRUE.equals(sCompactAncDetails.get(param.thisObject))) return;
                            Object res = param.getResult();
                            if (!(res instanceof Float)) return;

                            View detailView = (View) param.thisObject;
                            Context ctx = detailView.getContext();
                            if (ctx == null) return;
                            float origCardH = getDimenPx(detailView,
                                    "circulate_headset_detail_mode_card_height",
                                    dpF(ctx, 56.7f));
                            float compactCardH = dpF(ctx, COMPACT_ANC_CARD_HEIGHT_DP);
                            float delta = origCardH - compactCardH;
                            if (delta > 0f) {
                                float adjusted = ((Float) res).floatValue() - delta;
                                if (adjusted > 0f) {
                                    param.setResult(Float.valueOf(adjusted));
                                }
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "HeadSetsDetail height hook error: " + t);
                        }
                    }
                });
            }
            XposedBridge.log(TAG + "Installed compact ANC pill UI hook in " + proc);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookHeadSetsDetailUi failed: " + t);
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isPandaerHeadsetDeviceInfo(Object info) {
        if (info == null) return false;
        Object nameObj = getFieldValueSafe(info, "name");
        String name = (nameObj instanceof String) ? (String) nameObj : "";
        if (PandaerContract.isPandaerAirPro3Name(name)) {
            return true;
        }
        if (isExcludedOtherBrand(name)) {
            return false;
        }
        Object macObj = getFieldValueSafe(info, "mac");
        String mac = (macObj instanceof String) ? (String) macObj : "";
        if (!mac.isEmpty() && BluetoothAdapter.checkBluetoothAddress(mac.toUpperCase(Locale.ROOT))) {
            try {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null) {
                    BluetoothDevice dev = adapter.getRemoteDevice(mac.toUpperCase(Locale.ROOT));
                    if (dev != null) {
                        String btName = safeDeviceName(dev);
                        if (PandaerContract.isPandaerAirPro3Name(btName)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static void applyCompactAncPill(View detailView) {
        Context ctx = detailView.getContext();
        if (ctx == null) return;
        String pkg = ctx.getPackageName();

        int ancCardId = detailView.getResources().getIdentifier("anc_select_card", "id", pkg);
        if (ancCardId == 0) return;
        View rawCard = detailView.findViewById(ancCardId);
        if (!(rawCard instanceof ViewGroup)) return;
        ViewGroup ancCard = (ViewGroup) rawCard;

        int targetCardH = dpPx(ctx, COMPACT_ANC_CARD_HEIGHT_DP);
        ViewGroup.LayoutParams cardLp = ancCard.getLayoutParams();
        if (cardLp != null) {
            cardLp.height = targetCardH;
            ancCard.setLayoutParams(cardLp);
        }
        int cardPad = dpPx(ctx, COMPACT_ANC_CARD_PADDING_DP);
        ancCard.setPadding(cardPad, cardPad, cardPad, cardPad);
        ancCard.setMinimumHeight(0);

        int iconId = detailView.getResources().getIdentifier("tools_icon", "id", pkg);
        int textId = detailView.getResources().getIdentifier("tools_text", "id", pkg);
        int iconSize = dpPx(ctx, COMPACT_ANC_ICON_SIZE_DP);
        int iconBottomMargin = dpPx(ctx, COMPACT_ANC_ICON_BOTTOM_MARGIN_DP);
        int itemHPad = dpPx(ctx, COMPACT_ANC_ITEM_HPAD_DP);
        int itemVPad = dpPx(ctx, COMPACT_ANC_ITEM_VPAD_DP);

        for (int i = 0; i < ancCard.getChildCount(); i++) {
            View item = ancCard.getChildAt(i);
            if (item == null) continue;
            item.setMinimumWidth(0);
            item.setMinimumHeight(0);
            if (item instanceof LinearLayout) {
                ((LinearLayout) item).setGravity(Gravity.CENTER);
            }
            if (item instanceof ViewGroup && ((ViewGroup) item).getChildCount() > 0) {
                View inner = ((ViewGroup) item).getChildAt(0);
                if (inner != null) {
                    inner.setMinimumWidth(0);
                    inner.setMinimumHeight(0);
                    inner.setPadding(itemHPad, itemVPad, itemHPad, itemVPad);
                    if (inner instanceof LinearLayout) {
                        ((LinearLayout) inner).setGravity(Gravity.CENTER);
                    }
                    ViewGroup.LayoutParams innerLp = inner.getLayoutParams();
                    if (innerLp != null) {
                        innerLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                        innerLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        inner.setLayoutParams(innerLp);
                    }
                }
            }
            if (iconId != 0) {
                View iconView = item.findViewById(iconId);
                if (iconView instanceof ImageView) {
                    ViewGroup.LayoutParams iconLp = iconView.getLayoutParams();
                    if (iconLp != null) {
                        iconLp.width = iconSize;
                        iconLp.height = iconSize;
                        if (iconLp instanceof ViewGroup.MarginLayoutParams) {
                            ((ViewGroup.MarginLayoutParams) iconLp).topMargin = 0;
                            ((ViewGroup.MarginLayoutParams) iconLp).bottomMargin = iconBottomMargin;
                        }
                        iconView.setLayoutParams(iconLp);
                    }
                }
            }
            if (textId != 0) {
                View textView = item.findViewById(textId);
                if (textView instanceof TextView) {
                    TextView tv = (TextView) textView;
                    tv.setSingleLine(true);
                    tv.setMaxLines(1);
                    tv.setGravity(Gravity.CENTER_HORIZONTAL);
                    tv.setEllipsize(TextUtils.TruncateAt.END);
                    tv.setIncludeFontPadding(false);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, COMPACT_ANC_TEXT_SIZE_SP);
                    CharSequence label = tv.getText();
                    if (label != null && "Noise cancellation".equalsIgnoreCase(label.toString().trim())) {
                        tv.setText("Noise cancel");
                    }
                }
            }
        }
        ancCard.requestLayout();
        XposedBridge.log(TAG + "Applied compact " + (int) COMPACT_ANC_CARD_HEIGHT_DP
                + "dp ANC pill styling to HeadSetsDetail (items=" + ancCard.getChildCount() + ")");
    }

    private static void hookBluetoothServiceClientUi(final ClassLoader cl, String proc) {
        try {
            Class<?> btClientClass = findClassSafe(
                    "com.miui.circulate.api.protocol.bluetooth.BluetoothServiceClient", cl);
            if (btClientClass == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    btClientClass,
                    "checkDuplicateWithHeadset",
                    BluetoothDevice.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                BluetoothDevice dev = (BluetoothDevice) param.args[0];
                                if (isTargetPandaerUi(dev) && isBtClientActive(param.thisObject, dev)) {
                                    XposedBridge.log(TAG
                                            + "Suppressed duplicate btHeadset entry in BluetoothServiceClient for "
                                            + safeAddress(dev));
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "checkDuplicateWithHeadset hook error: " + t);
                            }
                        }
                    });
            XposedBridge.log(TAG + "Installed BluetoothServiceClient dedup hook in " + proc);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookBluetoothServiceClientUi failed: " + t);
        }
    }

    private static boolean isTargetPandaerUi(BluetoothDevice dev) {
        if (dev == null) return false;
        String name = safeDeviceName(dev);
        if (isExcludedOtherBrand(name)) return false;
        if (PandaerContract.isPandaerAirPro3Name(name)) return true;
        return hasTargetUuid(dev) && name.toLowerCase(Locale.ROOT).contains("pandaer");
    }

    private static boolean isBtClientActive(Object btClient, BluetoothDevice dev) {
        if (btClient == null || dev == null) return false;
        String addr = safeAddress(dev);
        if (addr.isEmpty()) return false;
        try {
            Method m = btClient.getClass().getDeclaredMethod("isActive", String.class);
            m.setAccessible(true);
            Object res = m.invoke(btClient, addr);
            if (res instanceof Boolean) {
                return ((Boolean) res).booleanValue();
            }
        } catch (Throwable ignored) {}
        Object cur = getFieldValueSafe(btClient, "mCurrentBtAddress");
        return (cur instanceof String) && addr.equalsIgnoreCase((String) cur);
    }

    private static float getDimenPx(View view, String dimenName, float fallbackPx) {
        try {
            Context ctx = view.getContext();
            if (ctx == null) return fallbackPx;
            int id = view.getResources().getIdentifier(dimenName, "dimen", ctx.getPackageName());
            if (id != 0) {
                return view.getResources().getDimension(id);
            }
        } catch (Throwable ignored) {}
        return fallbackPx;
    }

    private static float dpF(Context ctx, float dp) {
        return dp * ctx.getResources().getDisplayMetrics().density;
    }

    private static int dpPx(Context ctx, float dp) {
        return Math.round(dpF(ctx, dp));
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
