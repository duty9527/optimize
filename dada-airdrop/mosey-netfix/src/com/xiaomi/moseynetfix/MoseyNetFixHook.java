package com.xiaomi.moseynetfix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Parcelable;
import android.os.SystemClock;
import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public class MoseyNetFixHook implements IXposedHookLoadPackage {
    private static final String TAG = "MoseyNetFix";
    private static final String MOSEY_PKG = "com.google.android.mosey";
    private static final String PERM_NETWORK_FACTORY = "android.permission.NETWORK_FACTORY";
    private static final String PERM_CREATE_APP_NET = "android.permission.CREATE_APP_SPECIFIC_NETWORK";

    private static volatile int cachedAppId = -1;
    private static volatile long lastLookupMs = 0L;
    private static volatile BroadcastReceiver lastWifiStateReceiver;
    private static volatile Context lastWifiStateContext;

    private static final ThreadLocal<Boolean> IN_HOOK = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static boolean isTargetPerm(String perm) {
        return PERM_NETWORK_FACTORY.equals(perm) || PERM_CREATE_APP_NET.equals(perm);
    }

    private static boolean isMoseyUid(Context ctx, int uid) {
        if (uid < 10000) {
            return false;
        }
        int appId = uid % 100000;
        int cached = cachedAppId;
        if (cached > 0 && cached == appId) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        if (cached > 0 && (now - lastLookupMs) < 15000L) {
            return false;
        }
        lastLookupMs = now;
        long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm != null) {
                int resolved = pm.getApplicationInfo(MOSEY_PKG, 0).uid;
                int resolvedAppId = resolved % 100000;
                cachedAppId = resolvedAppId;
                if (resolvedAppId == appId) {
                    Log.i(TAG, "Resolved " + MOSEY_PKG + " appId=" + resolvedAppId);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return false;
    }

    private static boolean isLinkLocalUri(URI uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        if (host == null) return false;
        String h = host.toLowerCase();
        if (h.startsWith("[")) h = h.substring(1);
        return h.startsWith("fe80:") || h.startsWith("fe8") || h.startsWith("fe9")
            || h.startsWith("fea") || h.startsWith("feb") || h.contains("%mosey");
    }

    /**
     * Returns true when STA Wi-Fi (wlan0) is associated on a channel where WCN7851
     * runs AWDL concurrently without single-MAC channel conflict:
     * - 5 GHz upper UNII-3 80 MHz block (Ch 149..165, 5735..5835 MHz) -> same 80 MHz radio block as AWDL Ch 149
     * - 2.4 GHz social channel 6 (2437 MHz)
     *
     * Note: Because getCountryCode() is forced to "CN", AWDL only uses Ch 149 (5745 MHz) on 5 GHz
     * and never Ch 44 (5220 MHz). Keeping wlan0 on UNII-1 (5170..5250 MHz) forces 5 GHz MCC
     * time-slicing between Ch 44 and Ch 149, causing severe throughput drops and stalls.
     */
    private static boolean isSameChannelCoexistSafe(int freqMhz) {
        if (freqMhz == 2437) {
            return true;
        }
        if (freqMhz >= 5735 && freqMhz <= 5835) {
            return true;
        }
        return false;
    }

    private static void unblockPendingDisconnectWaiter() {
        BroadcastReceiver rcv = lastWifiStateReceiver;
        Context ctx = lastWifiStateContext;
        lastWifiStateReceiver = null;
        if (rcv == null || ctx == null) {
            return;
        }
        try {
            java.lang.reflect.Constructor<NetworkInfo> ctor =
                NetworkInfo.class.getDeclaredConstructor(
                    int.class, int.class, String.class, String.class
                );
            ctor.setAccessible(true);
            NetworkInfo ni = ctor.newInstance(ConnectivityManager.TYPE_WIFI, 0, "WIFI", "");
            java.lang.reflect.Method setState =
                NetworkInfo.class.getDeclaredMethod(
                    "setDetailedState",
                    NetworkInfo.DetailedState.class,
                    String.class,
                    String.class
                );
            setState.setAccessible(true);
            setState.invoke(ni, NetworkInfo.DetailedState.DISCONNECTED, null, null);
            Intent fake = new Intent(WifiManager.NETWORK_STATE_CHANGED_ACTION);
            fake.putExtra(WifiManager.EXTRA_NETWORK_INFO, (Parcelable) ni);
            rcv.onReceive(ctx, fake);
            Log.i(TAG, "Unblocked MoseyController STATE_CHANGE waiter without disconnecting wlan0");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static final class LinkLocalBypassProxySelector extends ProxySelector {
        private final ProxySelector delegate;

        LinkLocalBypassProxySelector(ProxySelector delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (isLinkLocalUri(uri)) {
                return Collections.singletonList(Proxy.NO_PROXY);
            }
            if (delegate != null) {
                return delegate.select(uri);
            }
            return Collections.singletonList(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            if (delegate != null && !isLinkLocalUri(uri)) {
                delegate.connectFailed(uri, sa, ioe);
            }
        }
    }

    private void hookSystemServer(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log(TAG + ": hooking android.app.ContextImpl.checkPermission in system_server");
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(IN_HOOK.get())) {
                    return;
                }
                String perm = (String) param.args[0];
                if (!isTargetPerm(perm)) {
                    return;
                }
                int uid = (Integer) param.args[2];
                IN_HOOK.set(Boolean.TRUE);
                try {
                    Context ctx = (Context) param.thisObject;
                    if (isMoseyUid(ctx, uid)) {
                        param.setResult(PackageManager.PERMISSION_GRANTED);
                        Log.i(TAG, "Granted " + perm + " to " + MOSEY_PKG + " (uid=" + uid + ")");
                    }
                } finally {
                    IN_HOOK.set(Boolean.FALSE);
                }
            }
        };

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.ContextImpl",
                lpparam.classLoader,
                "checkPermission",
                String.class,
                int.class,
                int.class,
                hook
            );
            Log.i(TAG, "Hooked ContextImpl.checkPermission(3) successfully");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.ContextImpl",
                lpparam.classLoader,
                "checkPermission",
                String.class,
                int.class,
                int.class,
                android.os.IBinder.class,
                hook
            );
        } catch (Throwable ignored) {}
    }

    private void hookMoseyWifiCoexistence() {
        try {
            XposedBridge.hookAllMethods(
                ContextWrapper.class,
                "registerReceiver",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args.length >= 2
                            && (param.args[0] instanceof BroadcastReceiver)
                            && (param.args[1] instanceof IntentFilter)) {
                            IntentFilter f = (IntentFilter) param.args[1];
                            if (f.hasAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)) {
                                lastWifiStateReceiver = (BroadcastReceiver) param.args[0];
                                lastWifiStateContext = (Context) param.thisObject;
                            }
                        }
                    }
                }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                WifiManager.class,
                "disconnect",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            WifiManager wm = (WifiManager) param.thisObject;
                            WifiInfo info = wm.getConnectionInfo();
                            int freq = (info != null) ? info.getFrequency() : 0;
                            SupplicantState st = (info != null) ? info.getSupplicantState() : null;
                            if (st == SupplicantState.COMPLETED && isSameChannelCoexistSafe(freq)) {
                                XposedBridge.log(TAG + ": Preserving same-channel wlan0 connection (freq="
                                    + freq + " MHz) during AWDL session");
                                Log.i(TAG, "Preserving same-channel wlan0 connection (freq="
                                    + freq + " MHz) during AWDL session");
                                param.setResult(Boolean.TRUE);
                                unblockPendingDisconnectWaiter();
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(t);
                        }
                    }
                }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                WifiManager.class,
                "enableNetwork",
                int.class,
                boolean.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            int targetNetId = (Integer) param.args[0];
                            boolean attemptConnect = (Boolean) param.args[1];
                            if (!attemptConnect) {
                                return;
                            }
                            WifiManager wm = (WifiManager) param.thisObject;
                            WifiInfo info = wm.getConnectionInfo();
                            if (info != null && info.getSupplicantState() == SupplicantState.COMPLETED
                                && info.getFrequency() > 0) {
                                Log.i(TAG, "Skipping redundant enableNetwork(" + targetNetId
                                    + ", true); wlan0 already connected at " + info.getFrequency() + " MHz");
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(t);
                        }
                    }
                }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void hookMoseyConfig(XC_LoadPackage.LoadPackageParam lpparam) {
        // Force MoseyApp to send a full StartMoseyConfig with daemon_amsdu=false.
        // The live phenotype overrides cyy.n() to true despite its false default.
        // cyy.o()=false (driver_ampdu),
        // cyy.m()=false (channel_hopping), cyy.p()=false (rate_adaptation).
        // We keep rate_adaptation=true and force cyp.p()=true (flag 45767349) so the
        // serialized config is sent instead of null (null makes mosey_server default
        // daemon_amsdu=true, which produces 7KB A-MSDU frames that 119O FW/Mac drop).
        try {
            XposedHelpers.findAndHookMethod("cyp", lpparam.classLoader, "p",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            Log.i(TAG, "Hooked cyp.p() -> true (send StartMoseyConfig)");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        try {
            XposedHelpers.findAndHookMethod("cyy", lpparam.classLoader, "n",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.FALSE);
                    }
                });
            XposedHelpers.findAndHookMethod("cyy", lpparam.classLoader, "p",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            Log.i(TAG, "Hooked cyy.p() -> true (rate_adaptation)");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        try {
            XposedHelpers.findAndHookMethod("bmc", lpparam.classLoader, "d",
                int[].class, android.os.IBinder.class, byte[].class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        byte[] cfg = (byte[]) param.args[2];
                        StringBuilder sb = new StringBuilder();
                        if (cfg != null) {
                            int n = Math.min(cfg.length, 64);
                            for (int i = 0; i < n; i++) {
                                sb.append(String.format("%02x", cfg[i] & 0xff));
                            }
                            if (cfg.length > n) sb.append("...");
                        }
                        Log.i(TAG, "IMoseyService.start cfg(" + (cfg == null ? -1 : cfg.length) + ")=" + sb);
                    }
                });
            Log.i(TAG, "Hooked bmc.d config logger");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    // Each receive flow has its own bqj collector. StopAdvertising can clear
    // brl.l as soon as the transfer leaves the active map, before final delivery.
    private void hookReceiveCompletion(ClassLoader loader) {
        try {
            Class<?> collector = loader.loadClass("bqj");
            Class<?> update = loader.loadClass("bki");
            Field owner = collector.getDeclaredField("a");
            owner.setAccessible(true);
            Field callback = loader.loadClass("brl").getField("l");
            Field target = update.getField("a");
            Field metadata = update.getField("b");
            Field terminal = metadata.getType().getField("e");
            Field status = metadata.getType().getField("a");
            Method send = callback.getType().getMethod("b", Object.class, Object.class);
            Map<Object, Object> callbacks = Collections.synchronizedMap(new WeakHashMap<>());
            XposedHelpers.findAndHookMethod(collector, "by", Object.class, loader.loadClass("dcz"),
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        Object event = param.args[0];
                        if (!update.isInstance(event) || param.getThrowable() != null) return;
                        Object flow = param.thisObject;
                        Object manager = owner.get(flow);
                        if (!callback.getDeclaringClass().isInstance(manager)) return;
                        Object current = callback.get(manager);
                        Object info = metadata.get(event);
                        if (!terminal.getBoolean(info)) {
                            if (current != null) callbacks.put(flow, current);
                            return;
                        }
                        Object saved = callbacks.remove(flow);
                        Log.i(TAG, "Receive final status=" + status.getInt(info)
                            + " callback=" + (current != null) + " saved=" + (saved != null));
                        if (current == null && saved != null) send.invoke(saved, target.get(event), info);
                    }
                });
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "Receive hook unavailable", e);
        }
    }

    private void hookMoseyApp(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log(TAG + ": hooking ProxySelector & Wi-Fi coexistence in " + MOSEY_PKG);
        hookMoseyWifiCoexistence();
        hookMoseyConfig(lpparam);
        hookReceiveCompletion(lpparam.classLoader);
        try {
            XposedHelpers.findAndHookMethod(
                WifiManager.class,
                "getCountryCode",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(XC_MethodHook.MethodHookParam param) {
                        param.setResult("CN");
                    }
                }
            );
            Log.i(TAG, "Hooked WifiManager.getCountryCode in " + MOSEY_PKG + " -> CN");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        try {
            ProxySelector cur = ProxySelector.getDefault();
            if (!(cur instanceof LinkLocalBypassProxySelector)) {
                ProxySelector.setDefault(new LinkLocalBypassProxySelector(cur));
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                ProxySelector.class,
                "setDefault",
                ProxySelector.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        ProxySelector ps = (ProxySelector) param.args[0];
                        if (!(ps instanceof LinkLocalBypassProxySelector)) {
                            param.args[0] = new LinkLocalBypassProxySelector(ps);
                        }
                    }
                }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                ProxySelector.class,
                "getDefault",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        ProxySelector ps = (ProxySelector) param.getResult();
                        if (!(ps instanceof LinkLocalBypassProxySelector)) {
                            param.setResult(new LinkLocalBypassProxySelector(ps));
                        }
                    }
                }
            );
            Log.i(TAG, "Hooked ProxySelector & Wi-Fi coexistence in " + MOSEY_PKG + " successfully");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if ("android".equals(lpparam.packageName)) {
            hookSystemServer(lpparam);
        } else if (MOSEY_PKG.equals(lpparam.packageName)) {
            hookMoseyApp(lpparam);
        }
    }
}
