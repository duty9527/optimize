package com.encox.hyperos.hook;

import android.app.Activity;
import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.ParcelUuid;
import android.text.TextUtils;
import com.encox.hyperos.ipc.EncoXContract;
import com.encox.hyperos.ipc.EncoXState;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hooks HyperOS 4 (Android 17) Settings (com.android.settings) to redirect the
 * Bluetooth paired-device detail entry ('>') for OPPO Enco X (061410) to
 * EncoXControlActivity, while allowing seamless bypass back to native
 * DeviceProfilesSettings via EXTRA_BYPASS_SETTINGS ("encox_bypass").
 */
public final class SettingsHook {
    private static final String TAG = "[EncoX-Settings] ";

    private static final String CLS_MIUI_BT_SETTINGS =
            "com.android.settings.bluetooth.MiuiBluetoothSettings";
    private static final String CLS_CACHED_BT_DEVICE =
            "com.android.settingslib.bluetooth.CachedBluetoothDevice";
    private static final String CLS_SUB_SETTING_LAUNCHER =
            "com.android.settings.core.SubSettingLauncher";
    private static final String CLS_DEVICE_PROFILES_SETTINGS =
            "com.android.settings.bluetooth.DeviceProfilesSettings";
    private static final String CLS_BT_DEVICE_DETAILS_FRAGMENT =
            "com.android.settings.bluetooth.BluetoothDeviceDetailsFragment";
    private static final String CLS_SETTINGS_ACTIVITY =
            "com.android.settings.SettingsActivity";

    private static final String EXTRA_SHOW_FRAGMENT = ":settings:show_fragment";
    private static final String EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args";
    private static final String EXTRA_MI_HEADSET_DEVICE = "device";

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final AtomicBoolean RECEIVER_REGISTERED = new AtomicBoolean(false);

    private static volatile EncoXState latestState;
    private static volatile String lastKnownEncoXMac = "";

    private SettingsHook() {}

    public static void init(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !EncoXContract.PACKAGE_SETTINGS.equals(lpparam.packageName)) {
            return;
        }
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        try {
            hookApplicationContext();
            hookMiuiBluetoothSettings(lpparam.classLoader);
            hookSubSettingLauncher(lpparam.classLoader);
            hookDeviceProfilesSettingsFallback(lpparam.classLoader);
            hookExternalDetailAction(lpparam.classLoader);
            XposedBridge.log(TAG + "Initialized hooks for com.android.settings");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
        }
    }

    private static void hookApplicationContext() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.thisObject instanceof Context) {
                                    ensureReceiverRegistered((Context) param.thisObject);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "Application.onCreate error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookApplicationContext error: " + t);
        }
    }

    /**
     * Primary interception point:
     * In HyperOS 4 Settings.apk, tapping the right detail arrow (R.id.preference_detail)
     * on a paired device row invokes BluetoothDevicePreference.onClick(View) ->
     * BluetoothSettings.mDeviceProfilesListener.onClick(View) ->
     * MiuiBluetoothSettings.checkStartMiuiHeadset(CachedBluetoothDevice).
     * Returning true cleanly halts default DeviceProfilesSettings navigation while
     * preserving native haptic feedback and leaving row-body connect/disconnect untouched.
     */
    private static void hookMiuiBluetoothSettings(final ClassLoader cl) {
        try {
            Class<?> miuiBtCls = findClassSafe(CLS_MIUI_BT_SETTINGS, cl);
            Class<?> cachedDevCls = findClassSafe(CLS_CACHED_BT_DEVICE, cl);
            if (miuiBtCls == null || cachedDevCls == null) {
                XposedBridge.log(TAG + "MiuiBluetoothSettings or CachedBluetoothDevice not found");
                return;
            }
            XposedHelpers.findAndHookMethod(
                    miuiBtCls,
                    "checkStartMiuiHeadset",
                    cachedDevCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object fragment = param.thisObject;
                                Object cachedDev = param.args != null && param.args.length > 0 ? param.args[0] : null;
                                if (fragment == null || cachedDev == null) {
                                    return;
                                }

                                Activity activity = getFragmentActivity(fragment);
                                Context ctx = activity != null ? activity : getFragmentContext(fragment);
                                if (ctx == null) {
                                    return;
                                }
                                ensureReceiverRegistered(ctx);

                                if (activity != null && isBypassIntent(activity.getIntent())) {
                                    return;
                                }

                                BluetoothDevice device = extractDeviceFromCached(cachedDev);
                                String cachedName = extractNameFromCached(cachedDev);
                                String addr = device != null ? safeAddress(device) : extractAddressFromCached(cachedDev);

                                if (!isTargetEncoX(device, cachedName, addr)) {
                                    return;
                                }

                                String displayName = resolveDisplayName(device, cachedName);
                                if (launchEncoXControl(ctx, addr, displayName, device)) {
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "checkStartMiuiHeadset hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookMiuiBluetoothSettings failed: " + t);
        }
    }

    /**
     * Secondary universal interception & bypass gate:
     * Catches any other Settings internal jump via SubSettingLauncher to
     * DeviceProfilesSettings or BluetoothDeviceDetailsFragment (e.g. AudioShare / AOSP dashboard),
     * unless EXTRA_BYPASS_SETTINGS ("encox_bypass") is true.
     */
    private static void hookSubSettingLauncher(final ClassLoader cl) {
        try {
            Class<?> launcherCls = findClassSafe(CLS_SUB_SETTING_LAUNCHER, cl);
            if (launcherCls == null) {
                XposedBridge.log(TAG + "SubSettingLauncher not found");
                return;
            }
            XposedHelpers.findAndHookMethod(
                    launcherCls,
                    "launchWithIntent",
                    Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Intent intent = (param.args != null && param.args.length > 0)
                                        ? (Intent) param.args[0] : null;
                                if (intent == null || isBypassIntent(intent)) {
                                    return;
                                }
                                String dest = intent.getStringExtra(EXTRA_SHOW_FRAGMENT);
                                if (!CLS_DEVICE_PROFILES_SETTINGS.equals(dest)
                                        && !CLS_BT_DEVICE_DETAILS_FRAGMENT.equals(dest)) {
                                    return;
                                }

                                Bundle args = intent.getBundleExtra(EXTRA_SHOW_FRAGMENT_ARGS);
                                BluetoothDevice device = extractDeviceFromBundle(args);
                                String addr = extractAddressFromBundle(args, device);
                                if (!isTargetEncoX(device, null, addr)) {
                                    return;
                                }

                                Context ctx = extractLauncherContext(param.thisObject);
                                if (ctx == null) {
                                    return;
                                }
                                ensureReceiverRegistered(ctx);

                                String displayName = resolveDisplayName(device, null);
                                if (launchEncoXControl(ctx, addr, displayName, device)) {
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "SubSettingLauncher hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookSubSettingLauncher failed: " + t);
        }
    }

    /**
     * Safety net when returning from EncoXControlActivity ("蓝牙详情") to native
     * DeviceProfilesSettings: ensures arguments always contain a valid Parcelable
     * BluetoothDevice under key "device" (MiHeadsetService.EXTRA_DEVICE).
     */
    private static void hookDeviceProfilesSettingsFallback(final ClassLoader cl) {
        try {
            Class<?> profilesCls = findClassSafe(CLS_DEVICE_PROFILES_SETTINGS, cl);
            if (profilesCls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    profilesCls,
                    "onCreate",
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object frag = param.thisObject;
                                if (frag == null) return;
                                Context ctx = getFragmentContext(frag);
                                if (ctx != null) {
                                    ensureReceiverRegistered(ctx);
                                }
                                Bundle args = getFragmentArguments(frag);
                                if (args == null) return;
                                BluetoothDevice existing = args.getParcelable(EXTRA_MI_HEADSET_DEVICE, BluetoothDevice.class);
                                if (existing != null) {
                                    return;
                                }
                                BluetoothDevice fallback = args.getParcelable(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                                if (fallback == null) {
                                    String addr = args.getString(EncoXContract.EXTRA_ADDRESS);
                                    if (!TextUtils.isEmpty(addr) && BluetoothAdapter.checkBluetoothAddress(addr)) {
                                        BluetoothAdapter adapter = getBluetoothAdapter(ctx);
                                        if (adapter != null) {
                                            fallback = adapter.getRemoteDevice(addr);
                                        }
                                    }
                                }
                                if (fallback != null) {
                                    args.putParcelable(EXTRA_MI_HEADSET_DEVICE, fallback);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "DeviceProfilesSettings fallback error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookDeviceProfilesSettingsFallback failed: " + t);
        }
    }

    /**
     * Also intercepts external BLUETOOTH_DEVICE_DETAIL_SETTINGS deep-links (e.g. SystemUI
     * Control Center Bluetooth detail jump) when targeting OPPO Enco X without bypass.
     */
    private static void hookExternalDetailAction(final ClassLoader cl) {
        try {
            Class<?> settingsActCls = findClassSafe(CLS_SETTINGS_ACTIVITY, cl);
            if (settingsActCls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    settingsActCls,
                    "onCreate",
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof Activity)) return;
                                Activity act = (Activity) param.thisObject;
                                ensureReceiverRegistered(act);

                                Intent intent = act.getIntent();
                                if (intent == null || isBypassIntent(intent)) {
                                    return;
                                }
                                if (!"com.android.settings.BLUETOOTH_DEVICE_DETAIL_SETTINGS".equals(intent.getAction())) {
                                    return;
                                }
                                Bundle args = intent.getBundleExtra(EXTRA_SHOW_FRAGMENT_ARGS);
                                BluetoothDevice device = extractDeviceFromBundle(args);
                                if (device == null) {
                                    device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                                }
                                String addr = extractAddressFromBundle(args, device);
                                if (TextUtils.isEmpty(addr)) {
                                    addr = intent.getStringExtra("device_address");
                                }
                                if (!isTargetEncoX(device, null, addr)) {
                                    return;
                                }
                                if (device == null && !TextUtils.isEmpty(addr)
                                        && BluetoothAdapter.checkBluetoothAddress(addr)) {
                                    BluetoothAdapter adapter = getBluetoothAdapter(act);
                                    if (adapter != null) {
                                        device = adapter.getRemoteDevice(addr);
                                    }
                                }
                                String displayName = resolveDisplayName(device, null);
                                if (launchEncoXControl(act, addr, displayName, device)) {
                                    act.finish();
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "SettingsActivity external detail hook error: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookExternalDetailAction failed: " + t);
        }
    }

    private static void ensureReceiverRegistered(Context context) {
        if (context == null || RECEIVER_REGISTERED.get()) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        if (appCtx == null) {
            appCtx = context;
        }
        if (!RECEIVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    try {
                        if (intent == null || !EncoXContract.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                            return;
                        }
                        EncoXState st = EncoXState.fromIntent(intent);
                        if (st != null) {
                            latestState = st;
                            if (!TextUtils.isEmpty(st.address)) {
                                lastKnownEncoXMac = st.address;
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "State receiver error: " + t);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(EncoXContract.ACTION_STATE_CHANGED);
            EncoXContract.registerExportedReceiver(appCtx, receiver, filter);
            EncoXContract.requestState(appCtx);
        } catch (Throwable t) {
            RECEIVER_REGISTERED.set(false);
            XposedBridge.log(TAG + "ensureReceiverRegistered failed: " + t);
        }
    }

    private static boolean isBypassIntent(Intent intent) {
        if (intent == null) return false;
        try {
            if (intent.getBooleanExtra(EncoXContract.EXTRA_BYPASS_SETTINGS, false)) {
                return true;
            }
            Bundle args = intent.getBundleExtra(EXTRA_SHOW_FRAGMENT_ARGS);
            if (args != null && args.getBoolean(EncoXContract.EXTRA_BYPASS_SETTINGS, false)) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isTargetEncoX(BluetoothDevice device, String candidateName, String candidateAddr) {
        String addr = candidateAddr;
        if (TextUtils.isEmpty(addr) && device != null) {
            addr = safeAddress(device);
        }

        // 1. Exact MAC match against verified EncoXSession broadcast state
        EncoXState st = latestState;
        if (!TextUtils.isEmpty(addr)) {
            if (st != null && !TextUtils.isEmpty(st.address) && addr.equalsIgnoreCase(st.address)) {
                if (TextUtils.isEmpty(st.productId) || EncoXContract.TARGET_PRODUCT_ID.equals(st.productId)) {
                    return true;
                }
            }
            if (!TextUtils.isEmpty(lastKnownEncoXMac) && addr.equalsIgnoreCase(lastKnownEncoXMac)) {
                return true;
            }
        }

        // 2. Check cached/alias name and remote Bluetooth hardware name
        if (EncoXContract.isEncoXName(candidateName)) {
            return true;
        }
        if (device != null) {
            String hwName = safeHardwareName(device);
            if (EncoXContract.isEncoXName(hwName)) {
                return true;
            }
            String alias = safeAliasName(device);
            if (EncoXContract.isEncoXName(alias)) {
                return true;
            }
            // 3. If user renamed the device and no state broadcast arrived yet, check OPO 079A UUID
            //    while ensuring hardware name is not an X2/X3/X4 model.
            if (hasEncoXUuid(device) && !isExcludedNewerEncoModel(hwName) && !isExcludedNewerEncoModel(alias)) {
                if (TextUtils.isEmpty(hwName) || EncoXContract.isEncoXName(hwName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isExcludedNewerEncoModel(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase();
        return lower.contains("enco x2") || lower.contains("enco x3") || lower.contains("enco x4");
    }

    private static boolean hasEncoXUuid(BluetoothDevice device) {
        try {
            ParcelUuid[] uuids = device.getUuids();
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

    private static boolean launchEncoXControl(Context ctx, String address, String name, BluetoothDevice device) {
        try {
            BluetoothDevice resolvedDev = device;
            if (resolvedDev == null && !TextUtils.isEmpty(address)
                    && BluetoothAdapter.checkBluetoothAddress(address)) {
                BluetoothAdapter adapter = getBluetoothAdapter(ctx);
                if (adapter != null) {
                    resolvedDev = adapter.getRemoteDevice(address);
                }
            }

            Intent intent = new Intent(EncoXContract.ACTION_OPEN_CONTROL);
            intent.setPackage(EncoXContract.PACKAGE_MODULE);
            intent.setClassName(EncoXContract.PACKAGE_MODULE, EncoXContract.ACTIVITY_CONTROL_CLASS);
            if (!(ctx instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            if (!TextUtils.isEmpty(address)) {
                intent.putExtra(EncoXContract.EXTRA_ADDRESS, address);
            }
            if (!TextUtils.isEmpty(name)) {
                intent.putExtra(EncoXContract.EXTRA_DEVICE_NAME, name);
            }
            if (resolvedDev != null) {
                intent.putExtra(EncoXContract.EXTRA_DEVICE, resolvedDev);
                intent.putExtra(BluetoothDevice.EXTRA_DEVICE, resolvedDev);
            }
            ctx.startActivity(intent);
            XposedBridge.log(TAG + "Redirected Enco X detail click to EncoXControlActivity (" + address + ")");
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed launching EncoXControlActivity, falling back to native: " + t);
            return false;
        }
    }

    private static String resolveDisplayName(BluetoothDevice device, String cachedName) {
        if (!TextUtils.isEmpty(cachedName)) {
            return cachedName;
        }
        if (device != null) {
            String alias = safeAliasName(device);
            if (!TextUtils.isEmpty(alias)) return alias;
            String hw = safeHardwareName(device);
            if (!TextUtils.isEmpty(hw)) return hw;
        }
        EncoXState st = latestState;
        if (st != null && !TextUtils.isEmpty(st.name)) {
            return st.name;
        }
        return "OPPO Enco X";
    }

    private static Class<?> findClassSafe(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static BluetoothDevice extractDeviceFromCached(Object cachedDev) {
        try {
            Method m = cachedDev.getClass().getMethod("getDevice");
            Object res = m.invoke(cachedDev);
            if (res instanceof BluetoothDevice) {
                return (BluetoothDevice) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractNameFromCached(Object cachedDev) {
        try {
            Method m = cachedDev.getClass().getMethod("getName");
            Object res = m.invoke(cachedDev);
            if (res instanceof String) {
                return (String) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractAddressFromCached(Object cachedDev) {
        try {
            Method m = cachedDev.getClass().getMethod("getAddress");
            Object res = m.invoke(cachedDev);
            if (res instanceof String) {
                return (String) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static BluetoothDevice extractDeviceFromBundle(Bundle args) {
        if (args == null) return null;
        try {
            BluetoothDevice d = args.getParcelable(EXTRA_MI_HEADSET_DEVICE, BluetoothDevice.class);
            if (d != null) return d;
            return args.getParcelable(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        } catch (Throwable ignored) {}
        return null;
    }

    private static BluetoothAdapter getBluetoothAdapter(Context ctx) {
        if (ctx != null) {
            try {
                BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
                if (bm != null) {
                    return bm.getAdapter();
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String extractAddressFromBundle(Bundle args, BluetoothDevice dev) {
        if (dev != null) {
            String a = safeAddress(dev);
            if (!TextUtils.isEmpty(a)) return a;
        }
        if (args == null) return null;
        try {
            String addr = args.getString(EncoXContract.EXTRA_ADDRESS);
            if (!TextUtils.isEmpty(addr)) return addr;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Context extractLauncherContext(Object launcher) {
        if (launcher == null) return null;
        try {
            Field f = launcher.getClass().getDeclaredField("mContext");
            f.setAccessible(true);
            Object res = f.get(launcher);
            if (res instanceof Context) {
                return (Context) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Activity getFragmentActivity(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("getActivity");
            Object res = m.invoke(fragment);
            if (res instanceof Activity) {
                return (Activity) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Context getFragmentContext(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("getContext");
            Object res = m.invoke(fragment);
            if (res instanceof Context) {
                return (Context) res;
            }
        } catch (Throwable ignored) {}
        return getFragmentActivity(fragment);
    }

    private static Bundle getFragmentArguments(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("getArguments");
            Object res = m.invoke(fragment);
            if (res instanceof Bundle) {
                return (Bundle) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String safeAddress(BluetoothDevice dev) {
        try {
            return dev.getAddress();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String safeAliasName(BluetoothDevice dev) {
        try {
            Method m = BluetoothDevice.class.getMethod("getAlias");
            Object res = m.invoke(dev);
            if (res instanceof String) {
                return (String) res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String safeHardwareName(BluetoothDevice dev) {
        try {
            return dev.getName();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
