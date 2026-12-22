package com.encox.hyperos.hook;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelUuid;
import com.encox.hyperos.ipc.EncoXContract;
import com.encox.hyperos.ipc.EncoXState;
import com.encox.hyperos.protocol.EncoXSession;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs inside com.android.bluetooth (AdapterService).
 * Detects OPPO Enco X connections, maintains EncoXSession over RFCOMM,
 * broadcasts EncoXState snapshots to target HyperOS processes, and executes
 * incoming control commands from ACTION_COMMAND.
 */
public final class BluetoothHook {
    private static final String TAG = "[EncoX-BT] ";
    private static final long[] RECONNECT_BACKOFF_MS = new long[]{1500L, 3000L, 5000L, 8000L, 12000L};

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final Object SESSION_LOCK = new Object();
    private static final Set<String> NON_TARGET_MACS = new HashSet<String>();

    private static volatile Context appContext;
    private static volatile Handler bgHandler;
    private static volatile EncoXSession activeSession;
    private static volatile EncoXState lastState;
    private static volatile int reconnectAttempt = 0;
    private static volatile long expectedRestartUntilMs = 0L;
    private static volatile Runnable pendingReconnect;
    private static volatile BroadcastReceiver btReceiver;

    private BluetoothHook() {}

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!HOOKED.compareAndSet(false, true)) return;
        try {
            Class<?> adapterSvc = XposedHelpers.findClassIfExists(
                    "com.android.bluetooth.btservice.AdapterService", lpparam.classLoader);
            if (adapterSvc == null) {
                XposedBridge.log(TAG + "AdapterService not found in com.android.bluetooth");
                return;
            }
            XposedBridge.hookAllMethods(adapterSvc, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) {
                            onAdapterServiceCreated((Context) param.thisObject);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "onCreate hook error: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(adapterSvc, "onDestroy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        onAdapterServiceDestroyed();
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "onDestroy hook error: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked AdapterService in com.android.bluetooth");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
        }
    }

    private static void onAdapterServiceCreated(Context ctx) {
        if (appContext != null && appContext != ctx && btReceiver != null) {
            try { appContext.unregisterReceiver(btReceiver); } catch (Throwable ignored) {}
            btReceiver = null;
        }
        appContext = ctx;
        if (bgHandler == null) {
            HandlerThread ht = new HandlerThread("EncoX-BT-Mgr");
            ht.start();
            bgHandler = new Handler(ht.getLooper());
        }
        registerReceivers(ctx);
        bgHandler.postDelayed(() -> scanConnectedDevices(ctx), 1500L);
        bgHandler.postDelayed(() -> scanConnectedDevices(ctx), 5000L);
    }

    private static void onAdapterServiceDestroyed() {
        Context ctx = appContext;
        if (ctx != null && btReceiver != null) {
            try { ctx.unregisterReceiver(btReceiver); } catch (Throwable ignored) {}
            btReceiver = null;
        }
        stopSession(true);
    }

    private static void registerReceivers(Context ctx) {
        if (btReceiver != null) return;
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                final String action = intent.getAction();
                if (bgHandler != null) {
                    bgHandler.post(() -> handleBroadcast(context, action, intent));
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(EncoXContract.ACTION_COMMAND);
        filter.addAction(EncoXContract.ACTION_REQUEST_STATE);
        EncoXContract.registerExportedReceiver(ctx, r, filter);
        btReceiver = r;
    }

    private static void handleBroadcast(Context ctx, String action, Intent intent) {
        try {
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                    stopSession(true);
                    broadcastDisconnectedSnapshot(ctx);
                } else if (btState == BluetoothAdapter.STATE_ON) {
                    scanConnectedDevices(ctx);
                }
                return;
            }

            if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                    || BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                int newState = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED);
                if (dev != null) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        maybeConnectDevice(ctx, dev, BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action));
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        handleDeviceProfileDisconnected(ctx, dev);
                    }
                }
                return;
            }

            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (dev != null) maybeConnectDevice(ctx, dev, false);
                return;
            }

            if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (dev != null) {
                    synchronized (NON_TARGET_MACS) {
                        NON_TARGET_MACS.remove(dev.getAddress());
                    }
                    handleDeviceAclDisconnected(ctx, dev);
                }
                return;
            }

            if (EncoXContract.ACTION_REQUEST_STATE.equals(action)) {
                EncoXSession s = activeSession;
                if (s != null) {
                    broadcastState(ctx, s.getStateSnapshot());
                } else if (lastState != null) {
                    broadcastState(ctx, lastState);
                } else {
                    broadcastDisconnectedSnapshot(ctx);
                }
                scanConnectedDevices(ctx);
                return;
            }

            if (EncoXContract.ACTION_COMMAND.equals(action)) {
                handleControlCommand(ctx, intent);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "handleBroadcast error: " + t);
        }
    }

    private static void scanConnectedDevices(Context ctx) {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;

            // Check bonded devices first (isConnected() catches already-active links)
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice dev : bonded) {
                    if (isDeviceConnectedReflect(dev) && isCandidateDevice(dev)) {
                        maybeConnectDevice(ctx, dev, true);
                    }
                }
            }

            adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    try {
                        List<BluetoothDevice> devs = proxy.getConnectedDevices();
                        if (devs != null) {
                            for (BluetoothDevice d : devs) {
                                maybeConnectDevice(ctx, d, true);
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { adapter.closeProfileProxy(profile, proxy); } catch (Throwable ignored) {}
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {}
            }, BluetoothProfile.A2DP);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "scanConnectedDevices error: " + t);
        }
    }

    private static boolean isDeviceConnectedReflect(BluetoothDevice dev) {
        try {
            Method m = BluetoothDevice.class.getMethod("isConnected");
            Object res = m.invoke(dev);
            return Boolean.TRUE.equals(res);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isCandidateDevice(BluetoothDevice dev) {
        if (dev == null) return false;
        synchronized (NON_TARGET_MACS) {
            if (NON_TARGET_MACS.contains(dev.getAddress())) return false;
        }
        String name = safeDeviceName(dev);
        if (EncoXContract.isEncoXName(name)) return true;
        try {
            ParcelUuid[] uuids = dev.getUuids();
            if (uuids != null) {
                for (ParcelUuid u : uuids) {
                    if (u != null && EncoXContract.TARGET_UUID_STR.equalsIgnoreCase(u.toString())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void maybeConnectDevice(Context ctx, BluetoothDevice dev, boolean fromA2dp) {
        if (!isCandidateDevice(dev)) return;
        final String addr = dev.getAddress();
        synchronized (SESSION_LOCK) {
            if (activeSession != null && addr.equals(activeSession.getAddress())) {
                if (fromA2dp) activeSession.setA2dpConnected(true);
                return;
            }
            if (activeSession != null) {
                activeSession.close();
                activeSession = null;
            }
            cancelPendingReconnect();
            expectedRestartUntilMs = 0L;
            reconnectAttempt = 0;
            startSessionLocked(ctx, dev, fromA2dp);
        }
    }

    private static void startSessionLocked(final Context ctx, final BluetoothDevice dev, boolean a2dpConnected) {
        final String name = safeDeviceName(dev);
        XposedBridge.log(TAG + "Starting RFCOMM session for " + dev.getAddress() + " (" + name + ")");
        EncoXSession session = new EncoXSession(dev, name, a2dpConnected, new EncoXSession.Listener() {
            @Override
            public void onStateChanged(EncoXState st) {
                reconnectAttempt = 0;
                expectedRestartUntilMs = 0L;
                lastState = st;
                broadcastState(ctx, st);
            }

            @Override
            public void onError(String address, String cmd, int errorCode) {
                broadcastError(ctx, address, cmd, errorCode);
            }

            @Override
            public void onDisconnected(String address, boolean caseClosed, boolean expectedRestart) {
                onSessionDisconnected(ctx, dev, address, caseClosed, expectedRestart);
            }

            @Override
            public void onNotTargetModel(String address, String productId) {
                synchronized (NON_TARGET_MACS) {
                    NON_TARGET_MACS.add(address);
                }
                synchronized (SESSION_LOCK) {
                    if (activeSession != null && address.equals(activeSession.getAddress())) {
                        activeSession = null;
                    }
                }
            }
        });
        activeSession = session;
        session.start();
    }

    private static void onSessionDisconnected(Context ctx, BluetoothDevice dev, String address,
                                              boolean caseClosed, boolean expectedRestart) {
        synchronized (SESSION_LOCK) {
            if (activeSession != null && address.equals(activeSession.getAddress())) {
                EncoXState st = activeSession.getStateSnapshot();
                st.connected = false;
                st.findingBuds = false;
                lastState = st;
                activeSession = null;
                broadcastState(ctx, st);
            }
            if (caseClosed) {
                expectedRestartUntilMs = 0L;
                XposedBridge.log(TAG + "Case closed for " + address + "; skipping reconnect.");
                return;
            }
            if (expectedRestart) {
                expectedRestartUntilMs = System.currentTimeMillis() + 12000L;
            }
            boolean restarting = expectedRestart || (System.currentTimeMillis() < expectedRestartUntilMs);
            boolean stillAclConnected = isDeviceConnectedReflect(dev);
            if (!stillAclConnected && !restarting) {
                return;
            }
            scheduleReconnectLocked(ctx, dev, address, restarting);
        }
    }

    private static void scheduleReconnectLocked(Context ctx, BluetoothDevice dev, String address, boolean restarting) {
        if (reconnectAttempt < RECONNECT_BACKOFF_MS.length && bgHandler != null) {
            long delay = restarting ? 4500L : RECONNECT_BACKOFF_MS[reconnectAttempt];
            reconnectAttempt++;
            XposedBridge.log(TAG + "Scheduling reconnect #" + reconnectAttempt + " for " + address + " in " + delay + "ms");
            cancelPendingReconnect();
            pendingReconnect = () -> {
                synchronized (SESSION_LOCK) {
                    boolean withinRestart = System.currentTimeMillis() < expectedRestartUntilMs;
                    if (activeSession == null && (isDeviceConnectedReflect(dev) || withinRestart)) {
                        startSessionLocked(ctx, dev, true);
                    }
                }
            };
            bgHandler.postDelayed(pendingReconnect, delay);
        }
    }

    private static void handleDeviceProfileDisconnected(Context ctx, BluetoothDevice dev) {
        synchronized (SESSION_LOCK) {
            if (activeSession != null && dev.getAddress().equals(activeSession.getAddress())) {
                boolean restarting = activeSession.isExpectedRestart() || (System.currentTimeMillis() < expectedRestartUntilMs);
                if (restarting) {
                    expectedRestartUntilMs = System.currentTimeMillis() + 12000L;
                    stopSession(false);
                    if (pendingReconnect == null) {
                        scheduleReconnectLocked(ctx, dev, dev.getAddress(), true);
                    }
                    return;
                }
                if (!isDeviceConnectedReflect(dev)) {
                    stopSession(true);
                    broadcastDisconnectedSnapshot(ctx);
                } else {
                    activeSession.setA2dpConnected(false);
                }
            }
        }
    }

    private static void handleDeviceAclDisconnected(Context ctx, BluetoothDevice dev) {
        synchronized (SESSION_LOCK) {
            boolean restarting = (System.currentTimeMillis() < expectedRestartUntilMs)
                    || (activeSession != null && activeSession.isExpectedRestart());
            if (activeSession != null && dev.getAddress().equals(activeSession.getAddress())) {
                if (restarting) {
                    expectedRestartUntilMs = System.currentTimeMillis() + 12000L;
                    stopSession(false);
                    if (pendingReconnect == null) {
                        scheduleReconnectLocked(ctx, dev, dev.getAddress(), true);
                    }
                    return;
                }
                stopSession(true);
                broadcastDisconnectedSnapshot(ctx);
            } else if (lastState != null && dev.getAddress().equals(lastState.address)) {
                if (restarting) {
                    XposedBridge.log(TAG + "Preserving reconnect timer during expected restart for " + dev.getAddress());
                    if (pendingReconnect == null) {
                        scheduleReconnectLocked(ctx, dev, dev.getAddress(), true);
                    }
                    return;
                }
                cancelPendingReconnect();
                broadcastDisconnectedSnapshot(ctx);
            }
        }
    }

    private static void handleControlCommand(Context ctx, Intent intent) {
        String cmd = intent.getStringExtra(EncoXContract.EXTRA_CMD);
        String addr = intent.getStringExtra(EncoXContract.EXTRA_ADDRESS);
        if (cmd == null) return;

        EncoXSession s = activeSession;
        if (s == null) {
            broadcastError(ctx, addr != null ? addr : "", cmd, EncoXContract.ERR_DISCONNECTED);
            return;
        }
        if (addr != null && !addr.isEmpty() && !addr.equalsIgnoreCase(s.getAddress())) {
            return;
        }

        if (EncoXContract.CMD_SET_ANC.equals(cmd)) {
            s.setAnc(intent.getIntExtra(EncoXContract.EXTRA_INT_VALUE, EncoXContract.ANC_UNKNOWN));
        } else if (EncoXContract.CMD_SET_HOLD_CYCLE.equals(cmd)) {
            s.setHoldCycle(intent.getIntExtra(EncoXContract.EXTRA_INT_VALUE, 0));
        } else if (EncoXContract.CMD_SET_EQ.equals(cmd)) {
            s.setEq(intent.getIntExtra(EncoXContract.EXTRA_INT_VALUE, -1));
        } else if (EncoXContract.CMD_SET_WEAR_DETECTION.equals(cmd)) {
            s.setWearDetection(intent.getBooleanExtra(EncoXContract.EXTRA_BOOL_VALUE, true));
        } else if (EncoXContract.CMD_SET_HIRES.equals(cmd)) {
            s.setHiRes(intent.getBooleanExtra(EncoXContract.EXTRA_BOOL_VALUE, false));
        } else if (EncoXContract.CMD_SET_GOLDEN_SOUND.equals(cmd)) {
            s.setGoldenSound(intent.getBooleanExtra(EncoXContract.EXTRA_BOOL_VALUE, false));
        } else if (EncoXContract.CMD_SET_GESTURE.equals(cmd)) {
            int side = intent.getIntExtra(EncoXContract.EXTRA_SIDE, 0);
            int act = intent.getIntExtra(EncoXContract.EXTRA_ACT, 0);
            int fn = intent.getIntExtra(EncoXContract.EXTRA_FN, 0);
            s.setGesture(side, act, fn);
        } else if (EncoXContract.CMD_FIND_BUDS.equals(cmd)) {
            s.findBuds(intent.getBooleanExtra(EncoXContract.EXTRA_BOOL_VALUE, false));
        } else if (EncoXContract.CMD_REFRESH.equals(cmd)) {
            s.refresh();
        }
    }

    private static void stopSession(boolean clearReconnect) {
        synchronized (SESSION_LOCK) {
            if (clearReconnect) {
                cancelPendingReconnect();
                expectedRestartUntilMs = 0L;
                reconnectAttempt = 0;
            }
            if (activeSession != null) {
                activeSession.close();
                activeSession = null;
            }
        }
    }

    private static void cancelPendingReconnect() {
        if (bgHandler != null && pendingReconnect != null) {
            bgHandler.removeCallbacks(pendingReconnect);
            pendingReconnect = null;
        }
    }

    private static void broadcastDisconnectedSnapshot(Context ctx) {
        EncoXState st = lastState != null ? lastState.copy() : new EncoXState();
        st.connected = false;
        st.a2dpConnected = false;
        st.findingBuds = false;
        st.timestampMs = System.currentTimeMillis();
        lastState = st;
        broadcastState(ctx, st);
    }

    private static void broadcastState(Context ctx, EncoXState st) {
        if (ctx == null || st == null) return;
        for (String targetPkg : EncoXContract.STATE_RECEIVER_PACKAGES) {
            try {
                Intent i = new Intent(EncoXContract.ACTION_STATE_CHANGED);
                i.setPackage(targetPkg);
                st.writeToIntent(i);
                ctx.sendBroadcast(i);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Broadcast state to " + targetPkg + " failed: " + t.getMessage());
            }
        }
    }

    private static void broadcastError(Context ctx, String address, String cmd, int errorCode) {
        if (ctx == null) return;
        for (String targetPkg : EncoXContract.STATE_RECEIVER_PACKAGES) {
            try {
                Intent i = new Intent(EncoXContract.ACTION_ERROR);
                i.setPackage(targetPkg);
                i.putExtra(EncoXContract.EXTRA_ADDRESS, address != null ? address : "");
                i.putExtra(EncoXContract.EXTRA_ERROR_CMD, cmd != null ? cmd : "");
                i.putExtra(EncoXContract.EXTRA_ERROR_CODE, errorCode);
                ctx.sendBroadcast(i);
            } catch (Throwable ignored) {}
        }
    }

    private static String safeDeviceName(BluetoothDevice dev) {
        try {
            String alias = dev.getAlias();
            if (alias != null && !alias.isEmpty()) return alias;
        } catch (Throwable ignored) {}
        try {
            String n = dev.getName();
            if (n != null) return n;
        } catch (Throwable ignored) {}
        return "";
    }
}
