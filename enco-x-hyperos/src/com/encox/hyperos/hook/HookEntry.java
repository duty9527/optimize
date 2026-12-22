package com.encox.hyperos.hook;

import com.encox.hyperos.ipc.EncoXContract;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;

/**
 * LSPosed module entry point. Dispatches to target process hooks.
 */
public final class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "[EncoX-Entry] ";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || lpparam.packageName == null) return;
        String pkg = lpparam.packageName;
        if (EncoXContract.PACKAGE_BLUETOOTH.equals(pkg)) {
            BluetoothHook.init(lpparam);
        } else if (EncoXContract.PACKAGE_MILINK.equals(pkg)) {
            invokeInit("com.encox.hyperos.hook.MiLinkHook", lpparam);
        } else if (EncoXContract.PACKAGE_XIAOMI_BT.equals(pkg)) {
            invokeInit("com.encox.hyperos.hook.IslandToastHook", lpparam);
        } else if (EncoXContract.PACKAGE_SETTINGS.equals(pkg)) {
            invokeInit("com.encox.hyperos.hook.SettingsHook", lpparam);
        }
    }

    private static void invokeInit(String className, XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> cls = Class.forName(className);
            Method m = cls.getMethod("init", XC_LoadPackage.LoadPackageParam.class);
            m.invoke(null, lpparam);
        } catch (ClassNotFoundException e) {
            XposedBridge.log(TAG + "Hook class not present: " + className);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed invoking " + className + ": " + t);
            XposedBridge.log(t);
        }
    }
}
