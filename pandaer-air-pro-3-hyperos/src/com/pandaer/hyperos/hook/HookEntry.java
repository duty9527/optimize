package com.pandaer.hyperos.hook;

import com.pandaer.hyperos.ipc.PandaerContract;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed module entry point. Dispatches to target process hooks.
 */
public final class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "[Pandaer-Entry] ";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || lpparam.packageName == null) return;
        String pkg = lpparam.packageName;
        try {
            if (PandaerContract.PACKAGE_BLUETOOTH.equals(pkg)) {
                BluetoothHook.init(lpparam);
            } else if (PandaerContract.PACKAGE_MILINK.equals(pkg)) {
                MiLinkHook.init(lpparam);
            } else if (PandaerContract.PACKAGE_XIAOMI_BT.equals(pkg)) {
                IslandToastHook.init(lpparam);
            } else if (PandaerContract.PACKAGE_SETTINGS.equals(pkg)) {
                SettingsHook.init(lpparam);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Hook dispatch failed for " + pkg + ": " + t);
            XposedBridge.log(t);
        }
    }
}
