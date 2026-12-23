package com.duty.xarticledeeplinkfix;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * X (com.twitter.android) 12.19.x 的旧版主入口 com.twitter.deeplink.implementation.UrlInterpreterActivity
 * 在 Airbnb DeepLinkDispatch 路由表中缺失单篇 X Article 路径:
 *   - https://x.com/{handle}/article/{id}
 *   - https://x.com/i/article/{id}
 * 导致浏览器/App Links/剪贴板跳转后无法加载文章。
 *
 * 本模块在 UrlInterpreterActivity 的 DeepLink 分发前识别上述文章链接，
 * 构造 X 内置的 ArticleWebViewContentViewArgs 并交由 ContentViewArgsIntentFactory
 * 拉起原生带登录态的 ArticleWebViewActivity 打开全文。
 */
public class XArticleDeeplinkHook implements IXposedHookLoadPackage {

    private static final String TAG = "[XArticleDeeplinkFix] ";
    private static final String TARGET_PKG = "com.twitter.android";
    private static final String URL_INTERPRETER_CLS = "com.twitter.deeplink.implementation.UrlInterpreterActivity";
    private static final String DEEPLINK_DISPATCHER_CLS = "com.twitter.deeplink.implementation.a";
    private static final String ARTICLE_ARGS_CLS = "com.twitter.articles.web.ArticleWebViewContentViewArgs";
    private static final String CONTENT_VIEW_ARGS_SUBGRAPH_CLS = "com.twitter.app.common.args.di.ContentViewArgsApplicationSubgraph";
    private static final String CONTENT_VIEW_ARGS_IFACE = "com.twitter.app.common.ContentViewArgs";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        try {
            ClassLoader cl = lpparam.classLoader;
            Class<?> urlInterpreterCls = XposedHelpers.findClass(URL_INTERPRETER_CLS, cl);
            Class<?> dispatcherCls = XposedHelpers.findClass(DEEPLINK_DISPATCHER_CLS, cl);

            Method dispatchMethod = findDispatchMethod(dispatcherCls, urlInterpreterCls);
            if (dispatchMethod == null) {
                XposedBridge.log(TAG + "Could not locate dispatch(UrlInterpreterActivity) on " + DEEPLINK_DISPATCHER_CLS);
                return;
            }

            XposedBridge.hookMethod(dispatchMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Activity activity = (Activity) param.args[0];
                        if (activity == null) {
                            return;
                        }
                        Intent srcIntent = activity.getIntent();
                        if (srcIntent == null) {
                            return;
                        }
                        Uri uri = srcIntent.getData();
                        ArticleTarget target = parseArticleTarget(uri);
                        if (target == null) {
                            return;
                        }

                        Intent articleIntent = buildArticleIntent(cl, activity, target.canonicalUrl, target.articleId);
                        if (articleIntent == null) {
                            XposedBridge.log(TAG + "Failed to build ArticleWebViewActivity intent for " + target.canonicalUrl);
                            return;
                        }

                        XposedBridge.log(TAG + "Routing X article deeplink -> ArticleWebViewActivity: " + target.canonicalUrl);
                        activity.startActivity(articleIntent);
                        param.setResult(null);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "Error intercepting article deeplink: " + t);
                        XposedBridge.log(t);
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked " + dispatcherCls.getName() + "#" + dispatchMethod.getName()
                    + "(" + urlInterpreterCls.getSimpleName() + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Init failed: " + t);
            XposedBridge.log(t);
        }
    }

    private static Method findDispatchMethod(Class<?> dispatcherCls, Class<?> urlInterpreterCls) {
        for (Method m : dispatcherCls.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1
                    && params[0] == urlInterpreterCls
                    && m.getReturnType() == Void.TYPE) {
                return m;
            }
        }
        return null;
    }

    private static final class ArticleTarget {
        final String canonicalUrl;
        final long articleId;

        ArticleTarget(String canonicalUrl, long articleId) {
            this.canonicalUrl = canonicalUrl;
            this.articleId = articleId;
        }
    }

    private static ArticleTarget parseArticleTarget(Uri uri) {
        if (uri == null) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            return null;
        }
        String host = uri.getHost();
        if (!isSupportedXHost(host)) {
            return null;
        }
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() < 3) {
            return null;
        }
        String seg0 = segments.get(0);
        String seg1 = segments.get(1);
        String seg2 = segments.get(2);
        if (!"article".equalsIgnoreCase(seg1) || !isDigits(seg2)) {
            return null;
        }
        long id = 0L;
        try {
            id = Long.parseLong(seg2);
        } catch (NumberFormatException ignored) {
        }
        String canonicalUrl;
        if ("i".equalsIgnoreCase(seg0)) {
            canonicalUrl = "https://x.com/i/article/" + seg2;
        } else {
            canonicalUrl = "https://x.com/" + seg0 + "/article/" + seg2;
        }
        return new ArticleTarget(canonicalUrl, id);
    }

    private static boolean isSupportedXHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.US);
        return h.equals("x.com") || h.equals("www.x.com") || h.equals("mobile.x.com")
                || h.equals("twitter.com") || h.equals("www.twitter.com") || h.equals("mobile.twitter.com")
                || h.equals("fxtwitter.com") || h.endsWith(".fxtwitter.com")
                || h.equals("vxtwitter.com") || h.endsWith(".vxtwitter.com")
                || h.equals("fixupx.com") || h.endsWith(".fixupx.com")
                || h.equals("fixvx.com") || h.endsWith(".fixvx.com")
                || h.equals("twittpr.com") || h.endsWith(".twittpr.com")
                || h.equals("xcancel.com") || h.endsWith(".xcancel.com");
    }

    private static boolean isDigits(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static Intent buildArticleIntent(ClassLoader cl, Context context, String url, long postId) throws Exception {
        Class<?> argsCls = cl.loadClass(ARTICLE_ARGS_CLS);
        Constructor<?> ctor = argsCls.getConstructor(String.class, long.class);
        Object argsObj = ctor.newInstance(url, postId);

        Class<?> subgraphCls = cl.loadClass(CONTENT_VIEW_ARGS_SUBGRAPH_CLS);
        Class<?> contentViewArgsIface = cl.loadClass(CONTENT_VIEW_ARGS_IFACE);

        Object subgraph = obtainSubgraph(subgraphCls);
        if (subgraph == null) {
            XposedBridge.log(TAG + "ContentViewArgsApplicationSubgraph instance not found");
            return null;
        }

        // Find factory getter on ContentViewArgsApplicationSubgraph and invoke createIntent(Context, ContentViewArgs)
        for (Method m : subgraphCls.getMethods()) {
            if (m.getParameterTypes().length != 0 || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?> factoryType = m.getReturnType();
            if (factoryType == Object.class || factoryType.isPrimitive() || factoryType == String.class) {
                continue;
            }
            Method createIntent = findCreateIntentMethod(factoryType, contentViewArgsIface);
            if (createIntent != null) {
                Object factory = m.invoke(subgraph);
                if (factory == null) {
                    continue;
                }
                Class<?>[] p = createIntent.getParameterTypes();
                if (p.length == 2) {
                    return (Intent) createIntent.invoke(factory, context, argsObj);
                } else if (p.length == 3) {
                    return (Intent) createIntent.invoke(factory, context, argsObj, null);
                }
            }
        }
        return null;
    }

    private static Object obtainSubgraph(Class<?> subgraphCls) throws Exception {
        // 1. Check static zero-arg factory method directly on subgraphCls
        for (Method m : subgraphCls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getParameterTypes().length == 0
                    && subgraphCls.isAssignableFrom(m.getReturnType())) {
                m.setAccessible(true);
                return m.invoke(null);
            }
        }
        // 2. Check Companion inner classes (e.g., ContentViewArgsApplicationSubgraph$a)
        for (Class<?> inner : subgraphCls.getDeclaredClasses()) {
            for (Method m : inner.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())
                        && m.getParameterTypes().length == 0
                        && subgraphCls.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    return m.invoke(null);
                }
            }
        }
        return null;
    }

    private static Method findCreateIntentMethod(Class<?> factoryType, Class<?> contentViewArgsIface) {
        Method fallback3 = null;
        for (Method m : factoryType.getMethods()) {
            if (m.getReturnType() != Intent.class) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 2 && p[0] == Context.class && p[1].isAssignableFrom(contentViewArgsIface)) {
                return m;
            }
            if (p.length == 3 && p[0] == Context.class && p[1].isAssignableFrom(contentViewArgsIface)) {
                fallback3 = m;
            }
        }
        return fallback3;
    }
}
