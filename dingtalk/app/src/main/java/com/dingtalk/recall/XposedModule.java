package com.dingtalk.recall;

import android.app.Activity;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedModule implements IXposedHookLoadPackage {

    private static final String TARGET_PACKAGE = "com.alibaba.android.rimet";
    private static final String TARGET_CHANNEL_PROCESS = TARGET_PACKAGE + ":channel";
    private static final String UMMS_PROCESS_KILLER =
            "com.android.server.am.ProcessKillerForUMMS";
    private static final String UMMS_SKIP_REASON = "anti-recall-protect";
    private static final int UMMS_PROTECT_MIN_ADJ = 200;
    private static final long UMMS_LOG_THROTTLE_MS = 60_000L;
    private static final String MESSAGE_IMPL = "com.alibaba.wukong.im.message.MessageImpl";
    private static final String MESSAGE_CACHE = "com.alibaba.wukong.im.message.MessageCache";
    private static final String MESSAGE_CONVERTER = "com.alibaba.wukong.im.message.d";
    private static final String MESSAGE_INTERFACE = "com.alibaba.wukong.im.Message";
    private static final String MESSAGE_CONTENT_INTERFACE = "com.alibaba.wukong.im.MessageContent";
    private static final String MESSAGE_MODEL = "com.alibaba.wukong.idl.im.models.MessageModel";
    private static final String CONVERSATION_IMPL = "com.alibaba.wukong.im.conversation.ConversationImpl";
    private static final String BASE_COMBINED_MODEL =
            "com.alibaba.android.dingtalkim.chat.combine.base.model.BaseCombinedModel";
    private static final String SYNC_PACKAGE_HANDLER =
            "com.alibaba.wukong.sync.SyncPackageDataHandler";
    private static final String SYNC_HANDLER_HOLDER =
            "com.alibaba.wukong.sync.base.SyncHandlerHolder";
    private static final String SYNC_ACK = "com.alibaba.wukong.sync.SyncAck";
    private static final String IM_DB_COLUMNS =
            "com.alibaba.wukong.im.IMConstants$MsgDBColumnNameConstant";
    private static final String KEEPALIVE_SERVICE =
            "com.alibaba.android.dingtalk.live.player.notification.LivePlayForegroundServiceV2";

    private static final String TAG = "AntiDingTalkRecall";
    private static final String RECALL_PLACEHOLDER = "Msg has been recalled.";
    private static final String SYNC_LOCK_EXTRA = "anti_recall_sync_lock";
    private static final String EXTRA_KEEPALIVE = "anti_recall_keepalive";
    private static final String ACTION_LIVE_STOP = "action.stop.service";
    private static final String KEEPALIVE_CHANNEL_ID = "anti_recall_keepalive";
    private static final String PREFS_NAME = "anti_recall_state";
    private static final String PREF_RECALLED_KEYS = "recalled_keys";
    private static final int KEEPALIVE_NOTIFICATION_ID = 0x52454341;
    private static final int MAX_PRESERVED_MESSAGES = 2048;
    private static final int MAX_RECALLED_KEYS = 2048;

    private static final String[] CONTENT_FIELDS = {
            "mMessageContent",
            "mMessageType",
            "mCreatorType",
            "mExtension",
            "mPrivateExtension",
            "mLocalExtras",
            "mAtOpenIds",
            "mAtOpenIdExObjectList",
            "mAtMeStatusObjects",
            "mAtCustomRoleIds",
            "mEncryptContent",
            "mEncryptStatus",
            "mEncryptStatusV2"
    };

    private static boolean hooksInstalled;
    private static boolean systemHooksInstalled;
    private static volatile long lastUmmsSkipLogMs;
    private static volatile String dbRecallColumn = "recall";
    private static volatile String dbShieldColumn = "shieldStatus";
    private static volatile Object messageCacheInstance;
    private static final List<Method> cacheLookupMethods = new CopyOnWriteArrayList<>();
    private static final Set<Class<?>> hookedSyncClasses =
            Collections.synchronizedSet(new HashSet<>());
    private static final Set<Class<?>> hookedCombinedClasses =
            Collections.synchronizedSet(new HashSet<>());

    private static final ThreadLocal<Boolean> inInternalLookup = new ThreadLocal<>();

    private static final Map<String, ContentSnapshot> receivedMessages =
            new LinkedHashMap<String, ContentSnapshot>(MAX_PRESERVED_MESSAGES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ContentSnapshot> eldest) {
                    return size() > MAX_PRESERVED_MESSAGES;
                }
            };

    private static final Map<String, Boolean> recalledMessageKeys =
            new LinkedHashMap<String, Boolean>(MAX_RECALLED_KEYS, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_RECALLED_KEYS;
                }
            };

    private static final Map<Object, ContentSnapshot> pendingRecallModels = new WeakHashMap<>();
    private static final ReentrantLock recallSyncLock = new ReentrantLock();

    private static volatile Context appContext;
    private static volatile boolean keepAliveServiceRunning;
    private static volatile long lastKeepAliveStartAttemptMs;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if ("android".equals(lpparam.packageName) && lpparam.appInfo == null) {
            installSystemServerHooks(lpparam.classLoader);
            return;
        }

        if (!TARGET_PACKAGE.equals(lpparam.packageName)
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }

        synchronized (XposedModule.class) {
            if (hooksInstalled) {
                return;
            }

            Class<?> messageClass = findClass(MESSAGE_IMPL, lpparam.classLoader);
            if (messageClass == null) {
                log("MessageImpl is not available in this class loader");
                return;
            }

            hooksInstalled = true;
            resolveDbColumnNames(lpparam.classLoader);
            hookStatusGetters(messageClass);
            hookStealthReadSuppression(messageClass);
            hookLocalStatusUpdates(messageClass);
            hookMessageCacheAndDb(lpparam.classLoader, messageClass);
            hookMessageSnapshots(messageClass);
            hookCombinedMessages(lpparam.classLoader, messageClass);
            hookIncomingMessageConversion(lpparam.classLoader, messageClass);
            hookRecallSync(lpparam.classLoader);
            hookKeepAliveService(lpparam.classLoader);
            log("hooks installed for DingTalk " + lpparam.processName);
        }
    }

    private static void installSystemServerHooks(ClassLoader classLoader) {
        synchronized (XposedModule.class) {
            if (systemHooksInstalled) {
                return;
            }
            Class<?> killerClass = findClass(UMMS_PROCESS_KILLER, classLoader);
            if (killerClass == null) {
                log("ProcessKillerForUMMS not found in system_server");
                return;
            }
            systemHooksInstalled = true;

            int commonHooked = 0;
            int skipHooked = 0;
            for (Method method : killerClass.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        || method.isSynthetic()
                        || method.isBridge()) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 3 || params[2] != int.class) {
                    continue;
                }
                String name = method.getName();
                if ("getCommonKillSkipReason".equals(name)
                        && method.getReturnType() == String.class) {
                    if (hookExactMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldProtectFromUmms(
                                    param.args[0], param.args[1], param.args[2])) {
                                param.setResult(UMMS_SKIP_REASON);
                            }
                        }
                    })) {
                        commonHooked++;
                    }
                } else if ("shouldSkipKill".equals(name)
                        && method.getReturnType() == boolean.class) {
                    if (hookExactMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldProtectFromUmms(
                                    param.args[0], param.args[1], param.args[2])) {
                                logUmmsSkip(param.args[0], param.args[1], param.args[2]);
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    })) {
                        skipHooked++;
                    }
                }
            }
            log("installed system_server UMMS protection: getCommonKillSkipReason="
                    + commonHooked + " shouldSkipKill=" + skipHooked);
        }
    }

    private static boolean shouldProtectFromUmms(
            Object entry, Object app, Object minAdjObj) {
        if (!(minAdjObj instanceof Number)
                || ((Number) minAdjObj).intValue() < UMMS_PROTECT_MIN_ADJ) {
            return false;
        }
        String procName = getStringFieldQuiet(entry, "processName");
        if (procName == null) {
            procName = getStringFieldQuiet(app, "processName");
        }
        if (TARGET_PACKAGE.equals(procName) || TARGET_CHANNEL_PROCESS.equals(procName)) {
            return true;
        }
        if (procName == null) {
            String pkgName = getStringFieldQuiet(entry, "packageName");
            if (pkgName == null && app != null) {
                Object appInfo = getObjectFieldQuiet(app, "info");
                pkgName = getStringFieldQuiet(appInfo, "packageName");
            }
            return TARGET_PACKAGE.equals(pkgName);
        }
        return false;
    }

    private static void logUmmsSkip(Object entry, Object app, Object minAdjObj) {
        long now = System.currentTimeMillis();
        if (now - lastUmmsSkipLogMs < UMMS_LOG_THROTTLE_MS) {
            return;
        }
        lastUmmsSkipLogMs = now;
        String procName = getStringFieldQuiet(entry, "processName");
        if (procName == null) {
            procName = getStringFieldQuiet(app, "processName");
        }
        int desiredAdj = getIntFieldQuiet(entry, "desiredAdj", -1);
        int realAdj = getIntFieldQuiet(entry, "realAdj", -1);
        log("exempted " + procName + " from UMMS kill (realAdj=" + realAdj
                + " desiredAdj=" + desiredAdj + " minAdj=" + minAdjObj + ")");
    }

    private static Object getObjectFieldQuiet(Object obj, String fieldName) {
        if (obj == null) {
            return null;
        }
        try {
            return XposedHelpers.getObjectField(obj, fieldName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getStringFieldQuiet(Object obj, String fieldName) {
        Object val = getObjectFieldQuiet(obj, fieldName);
        return val instanceof String ? (String) val : null;
    }

    private static int getIntFieldQuiet(Object obj, String fieldName, int fallback) {
        if (obj == null) {
            return fallback;
        }
        try {
            return XposedHelpers.getIntField(obj, fieldName);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static void resolveDbColumnNames(ClassLoader classLoader) {
        Class<?> colClass = findClass(IM_DB_COLUMNS, classLoader);
        if (colClass == null) {
            return;
        }
        try {
            Object recallCol = XposedHelpers.getStaticObjectField(colClass, "NAME_RECALL");
            if (recallCol instanceof String && !((String) recallCol).isEmpty()) {
                dbRecallColumn = (String) recallCol;
            }
            Object shieldCol = XposedHelpers.getStaticObjectField(colClass, "NAME_SHIELD_STATUS");
            if (shieldCol instanceof String && !((String) shieldCol).isEmpty()) {
                dbShieldColumn = (String) shieldCol;
            }
        } catch (Throwable ignored) {
            // Keep default column names.
        }
    }

    private static void hookStatusGetters(Class<?> messageClass) {
        hookMethod(messageClass, "recallStatus", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(0);
            }
        });

        hookMethod(messageClass, "shieldStatus", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(0);
            }
        });
    }

    private static void hookStealthReadSuppression(Class<?> messageClass) {
        // Suppress read/view RPCs for messages whose recall/shield was intercepted locally
        // so opening the chat will not send anomalous read receipts to the server.
        hookMethod(messageClass, "ignoreRead", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isMarkedRecalled(param.thisObject)) {
                    param.setResult(true);
                }
            }
        });

        hookMethod(messageClass, "iHaveRead", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isMarkedRecalled(param.thisObject)) {
                    param.setResult(true);
                }
            }
        });

        int readHooked = 0;
        for (Method method : messageClass.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            String name = method.getName();
            if (("read".equals(name) || "viewMessage".equals(name))
                    && method.getReturnType() == void.class) {
                if (hookExactMethod(method, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isMarkedRecalled(param.thisObject)) {
                            param.setResult(null);
                        }
                    }
                })) {
                    readHooked++;
                }
            }
        }
        log("hooked stealth read/view suppression methods=" + readHooked);
    }

    private static void hookLocalStatusUpdates(Class<?> messageClass) {
        XC_MethodHook blockRecallStatus = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isBlockedStatus(param.args[0])) {
                    markRecalled(param.thisObject);
                    param.setResult(null);
                    log("blocked local " + param.method.getName());
                }
            }
        };

        hookMethod(messageClass, "updateLocalRecallStatus", int.class, blockRecallStatus);
        hookMethod(messageClass, "updateLocalShieldStatus", int.class, blockRecallStatus);
    }

    private static void hookMessageCacheAndDb(ClassLoader classLoader, Class<?> messageClass) {
        Class<?> cacheClass = findClass(MESSAGE_CACHE, classLoader);
        if (cacheClass == null) {
            log("MessageCache is not available; status getter hooks remain active");
            return;
        }

        // Capture live MessageCache singleton instance without depending on obfuscated IMContext.
        for (Constructor<?> ctor : cacheClass.getDeclaredConstructors()) {
            try {
                XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject != null) {
                            messageCacheInstance = param.thisObject;
                        }
                    }
                });
            } catch (Throwable throwable) {
                log("hook failed: MessageCache constructor: " + throwable);
            }
        }

        Class<?> messageContentClass = findClass(MESSAGE_CONTENT_INTERFACE, classLoader);

        XC_MethodHook rememberSingleLookup = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                captureCacheInstance(param.thisObject);
                if (Boolean.TRUE.equals(inInternalLookup.get())) {
                    return;
                }
                rememberReceivedMessage(param.getResult());
            }
        };

        XC_MethodHook insertOrMergeHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                captureCacheInstance(param.thisObject);
                if (param.args.length >= 3 && Boolean.TRUE.equals(param.args[2])) {
                    preserveIncomingCollection(param.args[0], param.args[1], messageClass, true);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length > 1) {
                    rememberMessages(param.args[1], messageClass);
                }
                rememberMessages(param.getResult(), messageClass);
            }
        };

        XC_MethodHook bulkMergeHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                captureCacheInstance(param.thisObject);
                // Signature: (String cid, MessageImpl cursor, List<MessageImpl> list, boolean, boolean)
                // Runs BEFORE MessageCache acquires writeLock and calls DBManager.replace().
                preserveIncomingCollection(param.args[0], param.args[2], messageClass, true);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                rememberMessages(param.args[2], messageClass);
                rememberMessages(param.getResult(), messageClass);
            }
        };

        XC_MethodHook blockPlaceholderContentUpdate = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                captureCacheInstance(param.thisObject);
                if (param.args.length >= 3 && isRecallPlaceholderContent(param.args[2])) {
                    param.setResult(false);
                    log("blocked placeholder content update via MessageCache."
                            + param.method.getName());
                }
            }
        };

        cacheLookupMethods.clear();
        int lookupCount = 0;
        int insertCount = 0;
        int bulkMergeCount = 0;
        int contentUpdateCount = 0;

        for (Method method : cacheClass.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            Class<?> ret = method.getReturnType();

            // Read-only single-message lookups: MessageImpl *(String, long)
            if (ret == messageClass
                    && params.length == 2
                    && params[0] == String.class
                    && params[1] == long.class) {
                method.setAccessible(true);
                cacheLookupMethods.add(method);
                if (hookExactMethod(method, rememberSingleLookup)) {
                    lookupCount++;
                }
                continue;
            }

            // Batch insert/merge: ArrayList *(String, Collection[, boolean[, int]])
            if (ret == ArrayList.class
                    && params.length >= 2 && params.length <= 4
                    && params[0] == String.class
                    && params[1] == Collection.class
                    && (params.length < 3 || params[2] == boolean.class)
                    && (params.length < 4 || params[3] == int.class)) {
                if (hookExactMethod(method, insertOrMergeHook)) {
                    insertCount++;
                }
                continue;
            }

            // RPC pagination bulkMerge: ArrayList *(String, MessageImpl, List, boolean, boolean)
            if (ret == ArrayList.class
                    && params.length == 5
                    && params[0] == String.class
                    && params[1] == messageClass
                    && params[2] == List.class
                    && params[3] == boolean.class
                    && params[4] == boolean.class) {
                if (hookExactMethod(method, bulkMergeHook)) {
                    bulkMergeCount++;
                }
                continue;
            }

            // Content updates: boolean *(String, MessageImpl, MessageContent, ...)
            if (messageContentClass != null
                    && ret == boolean.class
                    && params.length >= 3
                    && params[0] == String.class
                    && params[1] == messageClass
                    && params[2] == messageContentClass) {
                if (hookExactMethod(method, blockPlaceholderContentUpdate)) {
                    contentUpdateCount++;
                }
            }
        }

        log("hooked MessageCache dynamically: lookup=" + lookupCount
                + " insert=" + insertCount
                + " bulkMerge=" + bulkMergeCount
                + " contentUpdate=" + contentUpdateCount);

        hookMessageDbLayer(cacheClass, messageClass);
    }

    /**
     * Dynamically discovers the underlying MessageDs class (e.g. ftj behind proxy htj) from
     * MessageCache's declared fields and intercepts:
     * 1) All int *(..., ContentValues, ...) DB status updates writing recall=1 / shieldStatus=1.
     *    Returning 0 short-circuits MessageCache single/batch recall & shield handlers before they
     *    mutate SQLite, mutate cached MessageImpl fields, fire UI recall listeners, or update
     *    conversation lastMessage — without hardcoding obfuscated MessageCache method names.
     * 2) DB replace/update methods taking Collection<MessageImpl> or MessageImpl as a backup guard.
     */
    private static void hookMessageDbLayer(Class<?> cacheClass, Class<?> messageClass) {
        Class<?> dbBaseClass = findMessageDbBaseClass(cacheClass);
        if (dbBaseClass == null) {
            log("MessageDs base class not found from MessageCache fields");
            return;
        }

        int cvHookCount = 0;
        int replaceHookCount = 0;

        for (Method method : dbBaseClass.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            Class<?> ret = method.getReturnType();
            if (ret != int.class) {
                continue;
            }

            int cvIndex = indexOfType(params, ContentValues.class);
            if (cvIndex >= 0) {
                final int targetCvIndex = cvIndex;
                XC_MethodHook blockDbRecallUpdate = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object arg = param.args[targetCvIndex];
                        if (!(arg instanceof ContentValues)) {
                            return;
                        }
                        ContentValues cv = (ContentValues) arg;
                        boolean blockRecall = isBlockedStatus(cv.get(dbRecallColumn));
                        boolean blockShield = isBlockedStatus(cv.get(dbShieldColumn));
                        if (!blockRecall && !blockShield) {
                            return;
                        }

                        recordBlockedDbRecallTargets(param.args);

                        int blockedKeyCount = (blockRecall ? 1 : 0) + (blockShield ? 1 : 0);
                        if (cv.size() <= blockedKeyCount) {
                            param.setResult(0);
                            log("blocked DB recall/shield update in "
                                    + dbBaseClass.getSimpleName() + "." + param.method.getName()
                                    + " recall=" + cv.get(dbRecallColumn)
                                    + " shield=" + cv.get(dbShieldColumn));
                        } else {
                            if (blockRecall) {
                                cv.remove(dbRecallColumn);
                            }
                            if (blockShield) {
                                cv.remove(dbShieldColumn);
                            }
                            log("stripped recall/shield from mixed DB update in "
                                    + dbBaseClass.getSimpleName() + "." + param.method.getName());
                        }
                    }
                };
                if (hookExactMethod(method, blockDbRecallUpdate)) {
                    cvHookCount++;
                }
                continue;
            }

            // Backup guard on bulkMergeList: int *(String, Collection) -> DBManager.replace
            if (params.length == 2 && params[0] == String.class && params[1] == Collection.class) {
                if (hookExactMethod(method, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        preserveIncomingCollection(param.args[0], param.args[1], messageClass, false);
                    }
                })) {
                    replaceHookCount++;
                }
                continue;
            }

            // Backup guard on single updateMessage: int *(String, MessageImpl)
            if (params.length == 2 && params[0] == String.class && params[1] == messageClass) {
                if (hookExactMethod(method, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        preserveIncomingMessage(
                                param.args[0] instanceof String ? (String) param.args[0] : null,
                                param.args[1], null, false);
                    }
                })) {
                    replaceHookCount++;
                }
            }
        }

        log("hooked MessageDs " + dbBaseClass.getName()
                + ": contentValues=" + cvHookCount + " replace=" + replaceHookCount);
    }

    private static Class<?> findMessageDbBaseClass(Class<?> cacheClass) {
        for (Field field : cacheClass.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            Class<?> candidate = field.getType();
            if (candidate.isPrimitive() || candidate.getName().startsWith("java.")) {
                continue;
            }
            Class<?> baseWithCv = null;
            for (Class<?> cur = candidate; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                if (hasDbContentValuesUpdateMethod(cur)) {
                    baseWithCv = cur;
                }
            }
            if (baseWithCv != null) {
                return baseWithCv;
            }
        }
        return null;
    }

    private static boolean hasDbContentValuesUpdateMethod(Class<?> clazz) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != int.class) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length >= 3 && params[0] == String.class
                    && indexOfType(params, ContentValues.class) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static int indexOfType(Class<?>[] params, Class<?> target) {
        for (int i = 0; i < params.length; i++) {
            if (params[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static void hookMessageSnapshots(Class<?> messageClass) {
        hookMethod(messageClass, "messageContent", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                rememberReceivedMessage(param.thisObject);
            }
        });
    }

    private static void hookCombinedMessages(ClassLoader classLoader, Class<?> messageClass) {
        Class<?> messageInterfaceClass = findClass(MESSAGE_INTERFACE, classLoader);
        Class<?> baseCombinedModelClass = findClass(BASE_COMBINED_MODEL, classLoader);
        if (messageInterfaceClass == null || baseCombinedModelClass == null) {
            log("combined message snapshot hooks are unavailable");
            return;
        }

        XC_MethodHook rememberCombinedModel = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object model = param.thisObject;
                if (model == null) {
                    return;
                }
                ensureCombinedSubclassHooked(model.getClass(), messageInterfaceClass, messageClass);
                rememberCombinedMessages(model, messageClass);
            }
        };

        int ctorCount = 0;
        for (Constructor<?> ctor : baseCombinedModelClass.getDeclaredConstructors()) {
            if (hookExactMethod(ctor, rememberCombinedModel)) {
                ctorCount++;
            }
        }
        hookMethod(baseCombinedModelClass, "combine", Object.class, int.class,
                rememberCombinedModel);
        hookMethod(baseCombinedModelClass, "combineAll", List.class, int.class,
                rememberCombinedModel);
        log("hooked BaseCombinedModel constructors=" + ctorCount);
    }

    private static void ensureCombinedSubclassHooked(
            Class<?> subClass, Class<?> messageInterfaceClass, Class<?> messageClass) {
        if (subClass == null || !hookedCombinedClasses.add(subClass)) {
            return;
        }
        XC_MethodHook snapshotHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                rememberCombinedMessages(param.thisObject, messageClass);
            }
        };
        int hooked = 0;
        for (Method method : subClass.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (method.getReturnType() == void.class
                    && params.length == 1
                    && params[0] == messageInterfaceClass) {
                if (hookExactMethod(method, snapshotHook)) {
                    hooked++;
                }
            }
        }
        if (hooked > 0) {
            log("hooked combined subclass " + subClass.getName() + " methods=" + hooked);
        }
    }

    private static void hookIncomingMessageConversion(
            ClassLoader classLoader, Class<?> messageClass) {
        Class<?> converterClass = findClass(MESSAGE_CONVERTER, classLoader);
        Class<?> messageModelClass = findClass(MESSAGE_MODEL, classLoader);
        Class<?> conversationClass = findClass(CONVERSATION_IMPL, classLoader);
        if (converterClass == null || messageModelClass == null || conversationClass == null) {
            log("message conversion hook is unavailable");
            return;
        }

        Method leafFourArg = null;
        Method fallbackThreeArg = null;
        for (Method method : converterClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != messageClass) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 4
                    && params[0] == messageModelClass
                    && params[1] == long.class
                    && params[2] == conversationClass
                    && !params[3].isPrimitive()) {
                leafFourArg = method;
            } else if (params.length == 3
                    && params[0] == messageModelClass
                    && params[1] == long.class
                    && params[2] == conversationClass) {
                fallbackThreeArg = method;
            }
        }

        Method targetMethod = leafFourArg != null ? leafFourArg : fallbackThreeArg;
        if (targetMethod == null) {
            log("message conversion method not found in " + MESSAGE_CONVERTER);
            return;
        }

        if (hookExactMethod(targetMethod, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object incoming = param.getResult();
                if (incoming == null) {
                    return;
                }

                if (!isRecalledOrPlaceholder(incoming)) {
                    rememberReceivedMessage(incoming);
                    return;
                }

                preserveIncomingMessage(null, incoming, param.args[0], true);
            }
        })) {
            log("hooked message converter " + converterClass.getSimpleName()
                    + "." + targetMethod.getName() + "(" + targetMethod.getParameterCount() + " args)");
        }
    }

    private static void hookRecallSync(ClassLoader classLoader) {
        Class<?> syncPackageClass = findClass(SYNC_PACKAGE_HANDLER, classLoader);
        Class<?> syncAckClass = findClass(SYNC_ACK, classLoader);
        if (syncPackageClass == null || syncAckClass == null) {
            log("recall sync hook is unavailable");
            return;
        }

        // Hook SyncPackageDataHandler constructors to catch the real IM sync handler class
        // dynamically (mug in 8.3.6, ixj in 9.0.15.6, etc.) when it registers type 1001.
        int ctorHooked = 0;
        for (Constructor<?> ctor : syncPackageClass.getDeclaredConstructors()) {
            if (hookExactMethod(ctor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    maybeHookSyncHandler(param.thisObject, syncPackageClass, syncAckClass);
                }
            })) {
                ctorHooked++;
            }
        }

        // Also hook SyncHandlerHolder.registerHandler as a secondary discovery path.
        Class<?> holderClass = findClass(SYNC_HANDLER_HOLDER, classLoader);
        if (holderClass != null) {
            for (Method method : holderClass.getDeclaredMethods()) {
                if ("registerHandler".equals(method.getName())
                        && method.getParameterCount() >= 1) {
                    hookExactMethod(method, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            maybeHookSyncHandler(param.args[0], syncPackageClass, syncAckClass);
                        }
                    });
                }
            }
            // Check if already registered before our hook ran.
            try {
                Object holder = XposedHelpers.getStaticObjectField(holderClass, "INSTANCE");
                if (holder != null) {
                    Object existing = XposedHelpers.callMethod(holder, "getHandlers", 1001);
                    maybeHookSyncHandler(existing, syncPackageClass, syncAckClass);
                }
            } catch (Throwable ignored) {
                // Not registered yet.
            }
        }

        log("installed dynamic SyncPackageDataHandler discovery (ctors=" + ctorHooked + ")");
    }

    private static void maybeHookSyncHandler(
            Object handler, Class<?> syncPackageClass, Class<?> syncAckClass) {
        if (handler == null || !syncPackageClass.isInstance(handler)) {
            return;
        }
        try {
            Object filter = XposedHelpers.callMethod(handler, "getTypeFilter");
            if (filter == null) {
                return;
            }
            Object objectTypes = XposedHelpers.callMethod(filter, "getObjectTypes");
            if (!(objectTypes instanceof Collection)
                    || !((Collection<?>) objectTypes).contains(1001)) {
                return;
            }
        } catch (Throwable ignored) {
            return;
        }

        Class<?> handlerClass = handler.getClass();
        if (!hookedSyncClasses.add(handlerClass)) {
            return;
        }

        hookMethod(handlerClass, "onReceived", List.class, syncAckClass, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.args[0] instanceof List)) {
                    return;
                }

                List<?> syncDataList = (List<?>) param.args[0];
                if (!containsRecallSync(syncDataList)) {
                    return;
                }

                recallSyncLock.lock();
                param.setObjectExtra(SYNC_LOCK_EXTRA, Boolean.TRUE);
                for (Object syncData : syncDataList) {
                    prepareRecallModel(syncData);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(param.getObjectExtra(SYNC_LOCK_EXTRA))) {
                    recallSyncLock.unlock();
                }
            }
        });
    }

    private static void hookKeepAliveService(ClassLoader classLoader) {
        Class<?> serviceClass = findClass(KEEPALIVE_SERVICE, classLoader);
        if (serviceClass == null) {
            log("keepalive host service not found: " + KEEPALIVE_SERVICE);
            return;
        }

        hookMethod(serviceClass, "onStartCommand", Intent.class, int.class, int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Service service = (Service) param.thisObject;
                        Intent intent = (Intent) param.args[0];
                        boolean isKeepAliveIntent = intent == null
                                || intent.getBooleanExtra(EXTRA_KEEPALIVE, false);
                        boolean isLiveStopAction = intent != null
                                && ACTION_LIVE_STOP.equals(intent.getAction());

                        if (isKeepAliveIntent || isLiveStopAction) {
                            promoteToSilentForeground(service);
                            param.setResult(Service.START_STICKY);
                        }
                    }
                });

        try {
            Method onDestroyMethod = serviceClass.getMethod("onDestroy");
            if (hookExactMethod(onDestroyMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (serviceClass.isInstance(param.thisObject)) {
                        keepAliveServiceRunning = false;
                        log("keepalive foreground service destroyed");
                    }
                }
            })) {
                log("hooked " + onDestroyMethod.getDeclaringClass().getSimpleName() + ".onDestroy");
            }
        } catch (Throwable throwable) {
            log("hook failed: " + serviceClass.getName() + ".onDestroy: " + throwable);
        }

        hookMethod(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                final Context ctx = (Context) param.thisObject;
                appContext = ctx;
                loadPersistedRecalledKeys(ctx);
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> startKeepAliveService(ctx, serviceClass, "app_onCreate"),
                        2500L);
            }
        });

        hookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!keepAliveServiceRunning) {
                    Activity activity = (Activity) param.thisObject;
                    startKeepAliveService(
                            activity.getApplicationContext(), serviceClass, "activity_onResume");
                }
            }
        });
    }

    private static void startKeepAliveService(
            Context context, Class<?> serviceClass, String trigger) {
        if (context == null || keepAliveServiceRunning) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastKeepAliveStartAttemptMs < 3000L) {
            return;
        }
        lastKeepAliveStartAttemptMs = now;

        try {
            Intent intent = new Intent(context, serviceClass);
            intent.putExtra(EXTRA_KEEPALIVE, true);
            context.startForegroundService(intent);
            log("requested keepalive foreground service (" + trigger + ")");
        } catch (Throwable throwable) {
            log("start keepalive foreground service deferred (" + trigger + "): " + throwable);
        }
    }

    private static void promoteToSilentForeground(Service service) {
        try {
            NotificationManager nm =
                    (NotificationManager) service.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel channel = new NotificationChannel(
                        KEEPALIVE_CHANNEL_ID,
                        "后台保活",
                        NotificationManager.IMPORTANCE_MIN);
                channel.setSound(null, null);
                channel.enableLights(false);
                channel.enableVibration(false);
                channel.setShowBadge(false);
                channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
                nm.createNotificationChannel(channel);
            }

            int smallIcon = resolveNotificationIcon(service);
            Notification.Builder builder = new Notification.Builder(service, KEEPALIVE_CHANNEL_ID)
                    .setSmallIcon(smallIcon)
                    .setContentTitle("防撤回保活")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .setShowWhen(false);

            Intent launchIntent = service.getPackageManager()
                    .getLaunchIntentForPackage(service.getPackageName());
            if (launchIntent != null) {
                PendingIntent pi = PendingIntent.getActivity(
                        service, 0, launchIntent, PendingIntent.FLAG_IMMUTABLE);
                builder.setContentIntent(pi);
            }

            Notification notification = builder.build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                service.startForeground(
                        KEEPALIVE_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                service.startForeground(KEEPALIVE_NOTIFICATION_ID, notification);
            }
            if (!keepAliveServiceRunning) {
                keepAliveServiceRunning = true;
                log("keepalive foreground service active (type=mediaPlayback)");
            }
        } catch (Throwable throwable) {
            log("promote keepalive foreground failed: " + throwable);
        }
    }

    private static int resolveNotificationIcon(Context context) {
        String pkg = context.getPackageName();
        int id = context.getResources().getIdentifier("notification_icon_small", "drawable", pkg);
        if (id != 0) {
            return id;
        }
        id = context.getResources().getIdentifier("notification_icon_big", "drawable", pkg);
        if (id != 0) {
            return id;
        }
        int appIcon = context.getApplicationInfo().icon;
        return appIcon != 0 ? appIcon : android.R.drawable.stat_notify_sync_noanim;
    }

    private static boolean containsRecallSync(List<?> syncDataList) {
        for (Object syncData : syncDataList) {
            try {
                if (syncData != null && XposedHelpers.getIntField(syncData, "type") == 1001) {
                    Object changeModel = XposedHelpers.getObjectField(syncData, "model");
                    if (changeModel != null && hasRecallOrShieldModelStatus(changeModel)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // Ignore unrelated or malformed sync entries.
            }
        }
        return false;
    }

    private static void prepareRecallModel(Object syncData) {
        try {
            if (syncData == null || XposedHelpers.getIntField(syncData, "type") != 1001) {
                return;
            }

            Object changeModel = XposedHelpers.getObjectField(syncData, "model");
            if (changeModel == null || !hasRecallOrShieldModelStatus(changeModel)) {
                return;
            }

            String conversationId = (String) XposedHelpers.getObjectField(
                    changeModel, "conversationId");
            Object messageIdValue = XposedHelpers.getObjectField(changeModel, "messageId");
            if (!(messageIdValue instanceof Number)) {
                log("recall sync has no target message id");
                return;
            }

            long messageId = ((Number) messageIdValue).longValue();
            markRecalled(conversationId, messageId);
            ContentSnapshot snapshot = findRememberedMessage(conversationId, messageId);
            if (snapshot == null) {
                snapshot = findStoredSnapshot(conversationId, messageId);
            }
            if (snapshot == null) {
                log("target message has no local content before recall sync (mid=" + messageId + ")");
                return;
            }

            Object messageModel = XposedHelpers.getObjectField(changeModel, "messageModel");
            if (messageModel == null) {
                return;
            }

            synchronized (pendingRecallModels) {
                pendingRecallModels.put(messageModel, snapshot);
            }
            log("prepared local content before recall sync (mid=" + messageId + ")");
        } catch (Throwable throwable) {
            log("recall sync preparation failed: " + throwable);
        }
    }

    private static void preserveIncomingCollection(
            Object cidArg, Object messages, Class<?> messageClass, boolean allowDbLookup) {
        String cid = cidArg instanceof String ? (String) cidArg : null;
        if (messages instanceof Iterable) {
            for (Object message : (Iterable<?>) messages) {
                if (messageClass.isInstance(message) && isRecalledOrPlaceholder(message)) {
                    preserveIncomingMessage(cid, message, null, allowDbLookup);
                }
            }
        }
    }

    private static void preserveIncomingMessage(
            String cidHint, Object incoming, Object sourceModel, boolean allowDbLookup) {
        if (incoming == null || !isRecalledOrPlaceholder(incoming)) {
            return;
        }
        try {
            ContentSnapshot snapshot = null;
            if (sourceModel != null) {
                synchronized (pendingRecallModels) {
                    snapshot = pendingRecallModels.remove(sourceModel);
                }
            }

            String cid = cidHint;
            if (cid == null) {
                cid = (String) XposedHelpers.callMethod(incoming, "conversationId");
            }
            long mid = ((Number) XposedHelpers.callMethod(incoming, "messageId")).longValue();
            markRecalled(cid, mid);

            if (snapshot == null) {
                snapshot = findRememberedMessage(cid, mid);
            }
            if (snapshot == null && allowDbLookup) {
                snapshot = findStoredSnapshot(cid, mid);
            }
            if (snapshot == null) {
                log("recalled message has no local content to preserve (mid=" + mid + ")");
                return;
            }

            snapshot.applyTo(incoming);
            XposedHelpers.setIntField(incoming, "mRecallStatus", 0);
            XposedHelpers.setIntField(incoming, "mShieldStatus", 0);
            log("preserved local content for recalled message (mid=" + mid + ")");
        } catch (Throwable throwable) {
            log("content preservation failed: " + throwable);
        }
    }

    private static boolean hasRecallOrShieldStatus(Object message) {
        return XposedHelpers.getIntField(message, "mRecallStatus") == 1
                || XposedHelpers.getIntField(message, "mShieldStatus") == 1;
    }

    private static boolean hasAnyRecallOrShieldStatus(Object message) {
        return XposedHelpers.getIntField(message, "mRecallStatus") != 0
                || XposedHelpers.getIntField(message, "mShieldStatus") != 0;
    }

    private static boolean isRecalledOrPlaceholder(Object message) {
        if (message == null) {
            return false;
        }
        if (hasRecallOrShieldStatus(message)) {
            return true;
        }
        Object content = XposedHelpers.getObjectField(message, "mMessageContent");
        return content != null && isRecallPlaceholderContent(content);
    }

    private static boolean hasRecallOrShieldModelStatus(Object changeModel) {
        return isBlockedStatus(XposedHelpers.getObjectField(changeModel, "recallStatus"))
                || isBlockedStatus(XposedHelpers.getObjectField(changeModel, "shieldStatus"));
    }

    private static void captureCacheInstance(Object instance) {
        if (instance != null && messageCacheInstance == null) {
            messageCacheInstance = instance;
        }
    }

    private static ContentSnapshot findStoredSnapshot(String conversationId, long messageId) {
        Object cache = messageCacheInstance;
        if (cache == null || conversationId == null || messageId == 0) {
            return null;
        }

        Boolean previous = inInternalLookup.get();
        inInternalLookup.set(Boolean.TRUE);
        try {
            for (Method getter : cacheLookupMethods) {
                try {
                    Object stored = getter.invoke(cache, conversationId, messageId);
                    ContentSnapshot snapshot = ContentSnapshot.fromMessage(stored);
                    if (snapshot != null) {
                        return snapshot;
                    }
                } catch (Throwable ignored) {
                    // Try next lookup method.
                }
            }
            return null;
        } finally {
            if (previous == null) {
                inInternalLookup.remove();
            } else {
                inInternalLookup.set(previous);
            }
        }
    }

    private static void rememberReceivedMessage(Object message) {
        try {
            if (message == null) {
                return;
            }
            String key = messageKey(message);
            if (key == null || hasAnyRecallOrShieldStatus(message)) {
                return;
            }

            Object content = XposedHelpers.getObjectField(message, "mMessageContent");
            if (content == null || isRecallPlaceholderContent(content)) {
                return;
            }

            synchronized (receivedMessages) {
                ContentSnapshot current = receivedMessages.get(key);
                if (current != null && current.hasSameContent(message)) {
                    return;
                }

                ContentSnapshot snapshot = ContentSnapshot.fromMessage(message);
                if (snapshot != null) {
                    receivedMessages.put(key, snapshot);
                }
            }
        } catch (Throwable throwable) {
            log("message snapshot failed: " + throwable);
        }
    }

    private static void rememberMessages(Object messages, Class<?> messageClass) {
        if (messages instanceof Iterable) {
            for (Object message : (Iterable<?>) messages) {
                if (messageClass.isInstance(message)) {
                    rememberReceivedMessage(message);
                }
            }
            return;
        }

        if (messages != null && messages.getClass().isArray()) {
            int length = Array.getLength(messages);
            for (int i = 0; i < length; i++) {
                Object message = Array.get(messages, i);
                if (messageClass.isInstance(message)) {
                    rememberReceivedMessage(message);
                }
            }
        }
    }

    private static void rememberCombinedMessages(Object model, Class<?> messageClass) {
        if (model == null) {
            return;
        }

        try {
            rememberMessages(XposedHelpers.callMethod(model, "getAllItems"), messageClass);
        } catch (Throwable throwable) {
            log("combined message snapshot failed: " + throwable);
        }
    }

    private static ContentSnapshot findRememberedMessage(
            String conversationId, long messageId) {
        String key = messageKey(conversationId, messageId);
        if (key == null) {
            return null;
        }
        synchronized (receivedMessages) {
            return receivedMessages.get(key);
        }
    }

    private static String messageKey(Object message) {
        String conversationId = (String) XposedHelpers.callMethod(message, "conversationId");
        long messageId = ((Number) XposedHelpers.callMethod(message, "messageId")).longValue();
        return messageKey(conversationId, messageId);
    }

    private static String messageKey(String conversationId, long messageId) {
        if (conversationId == null || messageId == 0) {
            return null;
        }
        return conversationId + '|' + messageId;
    }

    private static void recordBlockedDbRecallTargets(Object[] args) {
        if (args == null || args.length < 2 || !(args[0] instanceof String)) {
            return;
        }
        String cid = (String) args[0];
        Object target = args[1];
        if (target instanceof Number) {
            markRecalled(cid, ((Number) target).longValue());
        } else if (target instanceof Iterable) {
            for (Object item : (Iterable<?>) target) {
                if (item instanceof Number) {
                    markRecalled(cid, ((Number) item).longValue());
                }
            }
        }
    }

    private static void markRecalled(Object message) {
        if (message == null) {
            return;
        }
        try {
            String key = messageKey(message);
            if (key != null) {
                markRecalledKey(key);
            }
        } catch (Throwable ignored) {
            // Ignore malformed message objects.
        }
    }

    private static void markRecalled(String conversationId, long messageId) {
        String key = messageKey(conversationId, messageId);
        if (key != null) {
            markRecalledKey(key);
        }
    }

    private static void markRecalledKey(String key) {
        boolean added;
        Set<String> snapshotToSave = null;
        synchronized (recalledMessageKeys) {
            added = recalledMessageKeys.put(key, Boolean.TRUE) == null;
            if (added) {
                snapshotToSave = new HashSet<>(recalledMessageKeys.keySet());
            }
        }
        if (added && snapshotToSave != null) {
            persistRecalledKeys(snapshotToSave);
        }
    }

    private static boolean isMarkedRecalled(Object message) {
        if (message == null) {
            return false;
        }
        try {
            if (hasAnyRecallOrShieldStatus(message)) {
                return true;
            }
            String key = messageKey(message);
            if (key == null) {
                return false;
            }
            synchronized (recalledMessageKeys) {
                return recalledMessageKeys.containsKey(key);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void loadPersistedRecalledKeys(Context context) {
        if (context == null) {
            return;
        }
        try {
            SharedPreferences prefs =
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            Set<String> saved = prefs.getStringSet(PREF_RECALLED_KEYS, null);
            if (saved == null || saved.isEmpty()) {
                return;
            }
            synchronized (recalledMessageKeys) {
                for (String key : saved) {
                    if (key != null && !key.isEmpty()) {
                        recalledMessageKeys.put(key, Boolean.TRUE);
                    }
                }
            }
            log("loaded persisted recalled keys: " + saved.size());
        } catch (Throwable throwable) {
            log("load persisted recalled keys failed: " + throwable);
        }
    }

    private static void persistRecalledKeys(Set<String> keys) {
        Context ctx = appContext;
        if (ctx == null) {
            return;
        }
        try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(PREF_RECALLED_KEYS, keys)
                    .apply();
        } catch (Throwable throwable) {
            log("persist recalled keys failed: " + throwable);
        }
    }

    private static final class ContentSnapshot {
        private final Map<String, Object> fields;

        private ContentSnapshot(Map<String, Object> fields) {
            this.fields = fields;
        }

        static ContentSnapshot fromMessage(Object message) {
            if (message == null || hasAnyRecallOrShieldStatus(message)) {
                return null;
            }

            Object content = XposedHelpers.getObjectField(message, "mMessageContent");
            if (content == null || isRecallPlaceholderContent(content)) {
                return null;
            }

            Map<String, Object> fields = new HashMap<>();
            for (String fieldName : CONTENT_FIELDS) {
                try {
                    fields.put(fieldName, copyFieldValue(
                            XposedHelpers.getObjectField(message, fieldName)));
                } catch (Throwable ignored) {
                    // Tolerate optional fields across DingTalk versions.
                }
            }
            return new ContentSnapshot(fields);
        }

        boolean hasSameContent(Object message) {
            return fields.get("mMessageContent")
                    == XposedHelpers.getObjectField(message, "mMessageContent");
        }

        void applyTo(Object message) {
            for (Map.Entry<String, Object> entry : fields.entrySet()) {
                try {
                    XposedHelpers.setObjectField(
                            message, entry.getKey(), copyFieldValue(entry.getValue()));
                } catch (Throwable ignored) {
                    // Ignore missing optional fields.
                }
            }
        }
    }

    private static boolean isRecallPlaceholderContent(Object content) {
        try {
            Object type = XposedHelpers.callMethod(content, "type");
            if (type instanceof Number && ((Number) type).intValue() == 1) {
                return RECALL_PLACEHOLDER.equals(
                        XposedHelpers.callMethod(content, "text"));
            }
        } catch (Throwable ignored) {
            // Unknown content implementations are still eligible for preservation.
        }
        return false;
    }

    private static Object copyFieldValue(Object value) {
        if (value instanceof Map) {
            return new HashMap<>((Map<?, ?>) value);
        }
        if (value instanceof List) {
            return new ArrayList<>((List<?>) value);
        }
        if (value instanceof Set) {
            return new HashSet<>((Set<?>) value);
        }
        if (value != null && value.getClass().isArray()) {
            int length = Array.getLength(value);
            Object copy = Array.newInstance(value.getClass().getComponentType(), length);
            System.arraycopy(value, 0, copy, 0, length);
            return copy;
        }
        return value;
    }

    private static boolean isBlockedStatus(Object value) {
        return value instanceof Number && ((Number) value).intValue() == 1;
    }

    private static Class<?> findClass(String className, ClassLoader classLoader) {
        try {
            return XposedHelpers.findClass(className, classLoader);
        } catch (Throwable throwable) {
            log("class lookup failed: " + className + ": " + throwable);
            return null;
        }
    }

    private static void hookMethod(Class<?> targetClass, String methodName, Object... args) {
        try {
            XposedHelpers.findAndHookMethod(targetClass, methodName, args);
            log("hooked " + targetClass.getSimpleName() + "." + methodName);
        } catch (Throwable throwable) {
            log("hook failed: " + targetClass.getName() + "." + methodName + ": " + throwable);
        }
    }

    private static boolean hookExactMethod(
            java.lang.reflect.Member member, XC_MethodHook callback) {
        try {
            XposedBridge.hookMethod(member, callback);
            return true;
        } catch (Throwable throwable) {
            log("hook failed: " + member + ": " + throwable);
            return false;
        }
    }

    private static void log(String message) {
        XposedBridge.log(TAG + ": " + message);
    }
}
