package com.xiaomi.hyperostopresumedfix;

import android.util.Log;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Fixes the HyperOS 4 ActivityTaskSupervisor.scheduleTopResumedStateGainIfNeeded()
 * permanent TopResumedActivity deadlock caused by an inverted
 * (mWaitingTopResumedLostActivity == null) check passed to
 * ActivityTaskSupervisorImpl.scheduleTopResumedActivity(...), combined with
 * ActivityRecordImpl.scheduleTopResumedActivityChanged(false) flipping onTop to true
 * for the Home process during Zero-Launch transitions.
 */
public class TopResumedFixHook implements IXposedHookLoadPackage {
    private static final String TAG = "HyperOSTopResumedFix";
    private static final int MAX_SAMPLE_LOGS = 3;

    private static final String CLS_SUPERVISOR_IMPL =
            "com.android.server.wm.ActivityTaskSupervisorImpl";
    private static final String CLS_RECORD_IMPL =
            "com.android.server.wm.ActivityRecordImpl";

    private static final AtomicInteger sSupervisorHits = new AtomicInteger(0);
    private static final AtomicInteger sRecordFlipRestores = new AtomicInteger(0);

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName) || lpparam.appInfo != null) {
            return;
        }

        int supervisorCount = 0;
        int recordCount = 0;

        try {
            Class<?> supervisorCls = XposedHelpers.findClass(
                    CLS_SUPERVISOR_IMPL, lpparam.classLoader);
            Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(
                    supervisorCls,
                    "scheduleTopResumedActivity",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (sSupervisorHits.getAndIncrement() < MAX_SAMPLE_LOGS) {
                                    XposedBridge.log(TAG + ": bypassed "
                                            + "ActivityTaskSupervisorImpl.scheduleTopResumedActivity");
                                }
                                param.setResult(Boolean.FALSE);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": supervisor hook callback error: " + t);
                            }
                        }
                    });
            supervisorCount = unhooks != null ? unhooks.size() : 0;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": failed to hook " + CLS_SUPERVISOR_IMPL + ": " + t);
        }

        try {
            Class<?> recordCls = XposedHelpers.findClass(
                    CLS_RECORD_IMPL, lpparam.classLoader);
            Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(
                    recordCls,
                    "scheduleTopResumedActivityChanged",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args != null
                                        && param.args.length >= 1
                                        && Boolean.FALSE.equals(param.args[0])
                                        && Boolean.TRUE.equals(param.getResult())) {
                                    param.setResult(Boolean.FALSE);
                                    if (sRecordFlipRestores.getAndIncrement() < MAX_SAMPLE_LOGS) {
                                        XposedBridge.log(TAG + ": restored "
                                                + "ActivityRecordImpl.scheduleTopResumedActivityChanged(false) -> false");
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": record hook callback error: " + t);
                            }
                        }
                    });
            recordCount = unhooks != null ? unhooks.size() : 0;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": failed to hook " + CLS_RECORD_IMPL + ": " + t);
        }

        String summary = "hooks installed: scheduleTopResumedActivity=" + supervisorCount
                + ", scheduleTopResumedActivityChanged=" + recordCount;
        XposedBridge.log(TAG + ": " + summary);
        try {
            Log.i(TAG, summary);
        } catch (Throwable ignored) {
        }
    }
}
