package com.xiaomi.moseynetfix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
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
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MoseyNetFixHook implements IXposedHookLoadPackage {
    private static final String TAG = "MoseyNetFix";
    private static final String MOSEY_PKG = "com.google.android.mosey";
    private static final String PERM_NETWORK_FACTORY = "android.permission.NETWORK_FACTORY";
    private static final String PERM_CREATE_APP_NET = "android.permission.CREATE_APP_SPECIFIC_NETWORK";

    private static volatile int cachedAppId = -1;
    private static volatile long lastLookupMs = 0L;
    private static volatile BroadcastReceiver lastWifiStateReceiver;
    private static volatile Context lastWifiStateContext;
    private static volatile long lastLivePhotoDurUs = -1L;
    private static volatile boolean lastLivePhotoRemuxedMp4 = false;

    private static final ThreadLocal<Boolean> IN_PULLER_RETRY = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final ThreadLocal<Boolean> IN_MOTION_CONVERTER = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final Set<String> CONFIRMED_MOTION_URIS =
        Collections.synchronizedSet(new LinkedHashSet<String>());

    private static final Pattern XIAOMI_MOTION_NAME_PATTERN =
        Pattern.compile("^(?:MVIMG_.*|.*[._-]MP)\\.(?:jpe?g|heic|avif)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern XMP_ITEM_PATTERN =
        Pattern.compile("<Container:Item\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern XMP_LEN_PATTERN =
        Pattern.compile("Item:Length=\"(\\d+)\"");
    private static final Pattern XMP_MICROVIDEO_OFFSET_PATTERN =
        Pattern.compile("MicroVideoOffset=\"(\\d+)\"");

    private static final String[] COPY_EXIF_TAGS = new String[] {
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP
    };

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

    private static boolean isCandidateMotionPhotoFile(String name, String mime) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg")
            || lower.endsWith(".heic") || lower.endsWith(".avif");
    }

    private static void recordConfirmedMotionUri(Uri uri) {
        if (uri == null) {
            return;
        }
        String key = uri.toString();
        synchronized (CONFIRMED_MOTION_URIS) {
            if (CONFIRMED_MOTION_URIS.size() > 128) {
                CONFIRMED_MOTION_URIS.clear();
            }
            CONFIRMED_MOTION_URIS.add(key);
        }
    }

    private static boolean hasMotionPhotoHeader(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return false;
        }
        InputStream is = null;
        try {
            String scheme = uri.getScheme();
            if ("content".equals(scheme)) {
                is = ctx.getContentResolver().openInputStream(uri);
            } else if ("file".equals(scheme) && uri.getPath() != null) {
                is = new FileInputStream(uri.getPath());
            } else {
                return false;
            }
            if (is == null) {
                return false;
            }
            byte[] buf = new byte[262144];
            int total = 0;
            while (total < buf.length) {
                int n = is.read(buf, total, buf.length - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            if (total < 32) {
                return false;
            }
            boolean isJpeg = (buf[0] & 0xff) == 0xff && (buf[1] & 0xff) == 0xd8;
            boolean isIsoBmff = buf[4] == 'f' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p';
            if (!isJpeg && !isIsoBmff) {
                return false;
            }
            String head = new String(buf, 0, total, StandardCharsets.ISO_8859_1);
            if (head.contains("GCamera:MotionPhoto=\"1\"") || head.contains("GCamera:MicroVideo=\"1\"")) {
                return true;
            }
            if (head.contains("Semantic=\"MotionPhoto\"") && head.contains("Item:Length=\"")) {
                return true;
            }
            if (head.contains("Semantic=\"MicroVideo\"") && head.contains("Item:Length=\"")) {
                return true;
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "hasMotionPhotoHeader failed for " + uri + ": " + t.getMessage());
            return false;
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean isValidFtypAt(RandomAccessFile raf, long pos, long fileLen) throws IOException {
        if (pos <= 16L || pos + 12L > fileLen) {
            return false;
        }
        raf.seek(pos);
        byte[] hdr = new byte[8];
        raf.readFully(hdr);
        long boxSize = ((hdr[0] & 0xffL) << 24)
            | ((hdr[1] & 0xffL) << 16)
            | ((hdr[2] & 0xffL) << 8)
            | (hdr[3] & 0xffL);
        return boxSize >= 12L && boxSize <= 128L
            && hdr[4] == 'f' && hdr[5] == 't' && hdr[6] == 'y' && hdr[7] == 'p';
    }

    private static long findMp4StartOffset(RandomAccessFile raf, long fileLen) throws IOException {
        if (fileLen < 32L) {
            return -1L;
        }
        int headLen = (int) Math.min(fileLen, 262144L);
        byte[] head = new byte[headLen];
        raf.seek(0L);
        raf.readFully(head);
        if ((head[0] & 0xff) != 0xff || (head[1] & 0xff) != 0xd8) {
            return -2L; // Not a JPEG; let original apa.a handle it
        }

        String headStr = new String(head, StandardCharsets.ISO_8859_1);
        int xmpStart = headStr.indexOf("<x:xmpmeta");
        int xmpEnd = (xmpStart >= 0) ? headStr.indexOf("</x:xmpmeta>", xmpStart) : -1;
        if (xmpStart >= 0 && xmpEnd > xmpStart) {
            String xmp = headStr.substring(xmpStart, xmpEnd + 12);
            Matcher itemMatcher = XMP_ITEM_PATTERN.matcher(xmp);
            while (itemMatcher.find()) {
                String tag = itemMatcher.group();
                if (tag.contains("Semantic=\"MotionPhoto\"") || tag.contains("Semantic=\"MicroVideo\"")) {
                    Matcher lenMatcher = XMP_LEN_PATTERN.matcher(tag);
                    if (lenMatcher.find()) {
                        long len = Long.parseLong(lenMatcher.group(1));
                        long candidate = fileLen - len;
                        if (isValidFtypAt(raf, candidate, fileLen)) {
                            return candidate;
                        }
                    }
                }
            }
            Matcher mvMatcher = XMP_MICROVIDEO_OFFSET_PATTERN.matcher(xmp);
            if (mvMatcher.find()) {
                long offset = Long.parseLong(mvMatcher.group(1));
                long candidate = fileLen - offset;
                if (isValidFtypAt(raf, candidate, fileLen)) {
                    return candidate;
                }
            }
        }

        // Buffered fallback scan for ftyp box preceded within 64 bytes by JPEG EOI (0xFF 0xD9)
        final int chunkSize = 65536;
        final int overlap = 80;
        byte[] buf = new byte[chunkSize + overlap];
        int carry = 0;
        long filePos = 0L;
        long lastValid = -1L;
        while (filePos < fileLen) {
            int toRead = (int) Math.min(chunkSize, fileLen - filePos);
            raf.seek(filePos);
            raf.readFully(buf, carry, toRead);
            int total = carry + toRead;
            long bufStartOffset = filePos - carry;
            for (int i = 4; i <= total - 8; i++) {
                if (buf[i] == 'f' && buf[i + 1] == 't' && buf[i + 2] == 'y' && buf[i + 3] == 'p') {
                    long boxSize = ((buf[i - 4] & 0xffL) << 24)
                        | ((buf[i - 3] & 0xffL) << 16)
                        | ((buf[i - 2] & 0xffL) << 8)
                        | (buf[i - 1] & 0xffL);
                    if (boxSize < 12L || boxSize > 128L) {
                        continue;
                    }
                    int boxIdx = i - 4;
                    int scanFrom = Math.max(0, boxIdx - 64);
                    boolean sawEoi = false;
                    for (int j = boxIdx - 2; j >= scanFrom; j--) {
                        if ((buf[j] & 0xff) == 0xff && (buf[j + 1] & 0xff) == 0xd9) {
                            sawEoi = true;
                            break;
                        }
                    }
                    if (sawEoi) {
                        long absPos = bufStartOffset + boxIdx;
                        if (absPos > 16L && absPos + 12L <= fileLen) {
                            lastValid = absPos;
                        }
                    }
                }
            }
            filePos += toRead;
            if (filePos < fileLen) {
                carry = Math.min(overlap, total);
                System.arraycopy(buf, total - carry, buf, 0, carry);
            }
        }
        return lastValid;
    }

    private static boolean extractJpegMotionVideo(File inFile, File outVideo) {
        if (inFile == null || outVideo == null || !inFile.isFile()) {
            return false;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(inFile, "rw");
            long fileLen = raf.length();
            long mp4Start = findMp4StartOffset(raf, fileLen);
            if (mp4Start == -2L) {
                return false; // Non-JPEG, fall through
            }
            if (mp4Start <= 0L) {
                Log.w(TAG, "No embedded MP4 found in JPEG: " + inFile.getName());
                return false;
            }
            long mp4Len = fileLen - mp4Start;
            raf.seek(mp4Start);
            byte[] copyBuf = new byte[65536];
            try (FileOutputStream fos = new FileOutputStream(outVideo)) {
                long remaining = mp4Len;
                while (remaining > 0L) {
                    int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, remaining));
                    if (n <= 0) {
                        break;
                    }
                    fos.write(copyBuf, 0, n);
                    remaining -= n;
                }
                fos.flush();
            }
            if (outVideo.length() == mp4Len) {
                if (inFile.getAbsolutePath().contains("/cache/")) {
                    raf.setLength(mp4Start);
                }
                Log.i(TAG, "Extracted MP4 (" + mp4Len + "B @ " + mp4Start + ") from " + inFile.getName());
                return true;
            }
            Log.w(TAG, "Extracted MP4 size mismatch: expected=" + mp4Len + " got=" + outVideo.length());
            outVideo.delete();
        } catch (Throwable t) {
            Log.w(TAG, "extractJpegMotionVideo failed for " + inFile.getName(), t);
            try {
                outVideo.delete();
            } catch (Throwable ignored) {}
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static String baseNameWithoutExt(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }

    private static boolean convertHeicOrAvifToJpeg(File imgFile) {
        String base = baseNameWithoutExt(imgFile.getName());
        File jpgFile = new File(imgFile.getParentFile(), base + ".jpg");
        Bitmap bmp = null;
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(imgFile);
            bmp = ImageDecoder.decodeBitmap(src, new ImageDecoder.OnHeaderDecodedListener() {
                @Override
                public void onHeaderDecoded(ImageDecoder decoder, ImageDecoder.ImageInfo info, ImageDecoder.Source source) {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                }
            });
            try (FileOutputStream fos = new FileOutputStream(jpgFile)) {
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 96, fos)) {
                    Log.w(TAG, "JPEG compress returned false for " + imgFile.getName());
                    jpgFile.delete();
                    return false;
                }
                fos.flush();
            }
            try {
                ExifInterface dstExif = new ExifInterface(jpgFile);
                try {
                    ExifInterface srcExif = new ExifInterface(imgFile);
                    for (String tag : COPY_EXIF_TAGS) {
                        String val = srcExif.getAttribute(tag);
                        if (val != null) {
                            dstExif.setAttribute(tag, val);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Failed to read EXIF from " + imgFile.getName(), t);
                }
                dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
                dstExif.saveAttributes();
            } catch (Throwable t) {
                Log.w(TAG, "Failed to save APP1 EXIF to " + jpgFile.getName(), t);
            }
            if (jpgFile.exists() && jpgFile.length() > 1024L) {
                long oldLen = imgFile.length();
                imgFile.delete();
                Log.i(TAG, "Converted " + imgFile.getName() + " (" + oldLen + "B) -> "
                    + jpgFile.getName() + " (" + jpgFile.length() + "B)");
                return true;
            }
            jpgFile.delete();
        } catch (Throwable t) {
            Log.w(TAG, "convertHeicOrAvifToJpeg failed for " + imgFile.getName(), t);
            jpgFile.delete();
        } finally {
            if (bmp != null) {
                bmp.recycle();
            }
        }
        return false;
    }

    private static long probeVideoDurationUs(File videoFile) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            try (FileInputStream fis = new FileInputStream(videoFile)) {
                extractor.setDataSource(fis.getFD());
            }
            int count = extractor.getTrackCount();
            for (int i = 0; i < count; i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/") && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    return fmt.getLong(MediaFormat.KEY_DURATION);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {}
        }
        return -1L;
    }

    private static boolean sanitizeJpegExifInPlace(File jpgFile, boolean stripAllAppMetadata) {
        if (jpgFile == null || !jpgFile.isFile()) {
            return false;
        }
        String[] savedVals = new String[COPY_EXIF_TAGS.length];
        int orientVal = ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface srcExif = new ExifInterface(jpgFile);
            for (int i = 0; i < COPY_EXIF_TAGS.length; i++) {
                savedVals[i] = srcExif.getAttribute(COPY_EXIF_TAGS[i]);
            }
            int rawOrient = srcExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (rawOrient >= ExifInterface.ORIENTATION_NORMAL && rawOrient <= ExifInterface.ORIENTATION_ROTATE_270) {
                orientVal = rawOrient;
            }
        } catch (Throwable t) {
            Log.w(TAG, "sanitizeJpegExifInPlace: failed to read EXIF from " + jpgFile.getName(), t);
        }

        File tmpFile = new File(jpgFile.getParentFile(), jpgFile.getName() + ".clean.tmp");
        int skipped = 0;
        long oldLen = jpgFile.length();
        try (RandomAccessFile raf = new RandomAccessFile(jpgFile, "r");
             FileOutputStream fos = new FileOutputStream(tmpFile)) {
            int soi0 = raf.read();
            int soi1 = raf.read();
            if (soi0 != 0xff || soi1 != 0xd8) {
                Log.w(TAG, "sanitizeJpegExifInPlace: not a JPEG: " + jpgFile.getName());
                tmpFile.delete();
                return false;
            }
            fos.write(0xff);
            fos.write(0xd8);

            byte[] buf = new byte[65536];
            while (true) {
                int b = raf.read();
                if (b < 0) {
                    break;
                }
                if (b != 0xff) {
                    fos.write(b);
                    break;
                }
                int m = raf.read();
                while (m == 0xff) {
                    m = raf.read();
                }
                if (m < 0) {
                    break;
                }
                if (m == 0xda || m == 0xd9) {
                    fos.write(0xff);
                    fos.write(m);
                    int n;
                    while ((n = raf.read(buf)) >= 0) {
                        fos.write(buf, 0, n);
                    }
                    break;
                }
                if (m == 0x01 || (m >= 0xd0 && m <= 0xd7)) {
                    fos.write(0xff);
                    fos.write(m);
                    continue;
                }
                int lenHi = raf.read();
                int lenLo = raf.read();
                if (lenHi < 0 || lenLo < 0) {
                    break;
                }
                int segLen = (lenHi << 8) | lenLo;
                if (segLen < 2) {
                    Log.w(TAG, "sanitizeJpegExifInPlace: bad segment len=" + segLen + " marker=0x"
                        + Integer.toHexString(m));
                    tmpFile.delete();
                    return false;
                }
                byte[] seg = new byte[segLen - 2];
                raf.readFully(seg);
                boolean skip = false;
                if (!stripAllAppMetadata) {
                    if (m == 0xe1 && seg.length >= 6
                        && seg[0] == 'E' && seg[1] == 'x' && seg[2] == 'i'
                        && seg[3] == 'f' && seg[4] == 0 && seg[5] == 0) {
                        skip = true;
                    }
                } else {
                    if (m == 0xe1 || m == 0xe3 || m == 0xe4) {
                        skip = true;
                    }
                }
                if (skip) {
                    skipped++;
                } else {
                    fos.write(0xff);
                    fos.write(m);
                    fos.write(lenHi);
                    fos.write(lenLo);
                    fos.write(seg);
                }
            }
            fos.flush();
        } catch (Throwable t) {
            Log.w(TAG, "sanitizeJpegExifInPlace stream failed for " + jpgFile.getName(), t);
            tmpFile.delete();
            return false;
        }

        if (!tmpFile.exists() || tmpFile.length() <= 1024L) {
            tmpFile.delete();
            return false;
        }
        if (!tmpFile.renameTo(jpgFile)) {
            jpgFile.delete();
            if (!tmpFile.renameTo(jpgFile)) {
                tmpFile.delete();
                return false;
            }
        }
        try {
            ExifInterface dstExif = new ExifInterface(jpgFile);
            for (int i = 0; i < COPY_EXIF_TAGS.length; i++) {
                if (savedVals[i] != null) {
                    dstExif.setAttribute(COPY_EXIF_TAGS[i], savedVals[i]);
                }
            }
            dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientVal));
            dstExif.saveAttributes();
        } catch (Throwable t) {
            Log.w(TAG, "sanitizeJpegExifInPlace: failed to save clean EXIF to " + jpgFile.getName(), t);
            return false;
        }
        Log.i(TAG, "Sanitized JPEG EXIF (" + (stripAllAppMetadata ? "stage2-strip-app" : "stage1-exif")
            + ", skipped=" + skipped + "): " + jpgFile.getName() + " " + oldLen + "B -> " + jpgFile.length() + "B");
        return true;
    }

    private static boolean remuxMp4InPlace(File mp4File) {
        if (mp4File == null || !mp4File.isFile()) {
            return false;
        }
        File cleanFile = new File(mp4File.getParentFile(), mp4File.getName() + ".clean.mp4");
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean started = false;
        long samplesWritten = 0L;
        long durationUs = -1L;
        try {
            extractor.setDataSource(mp4File.getAbsolutePath());
            int trackCount = extractor.getTrackCount();
            int[] dstTrackMap = new int[trackCount];
            for (int i = 0; i < trackCount; i++) {
                dstTrackMap[i] = -1;
            }
            int rotation = 0;
            int maxInputSize = 2 * 1024 * 1024;
            int addedTracks = 0;
            muxer = new MediaMuxer(cleanFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for (int i = 0; i < trackCount; i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime == null || (!mime.startsWith("video/") && !mime.startsWith("audio/"))) {
                    continue;
                }
                if (mime.startsWith("video/")) {
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = fmt.getInteger(MediaFormat.KEY_ROTATION);
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        long d = fmt.getLong(MediaFormat.KEY_DURATION);
                        if (d > durationUs) {
                            durationUs = d;
                        }
                    }
                }
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    int sz = fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
                    if (sz > maxInputSize) {
                        maxInputSize = sz;
                    }
                }
                try {
                    dstTrackMap[i] = muxer.addTrack(fmt);
                    extractor.selectTrack(i);
                    addedTracks++;
                } catch (Throwable t) {
                    Log.w(TAG, "Skipping incompatible track " + i + " (" + mime + "): " + t.getMessage());
                }
            }
            if (addedTracks == 0) {
                Log.w(TAG, "No video/audio tracks found in " + mp4File.getName());
                return false;
            }
            if (rotation != 0) {
                muxer.setOrientationHint(rotation);
            }
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(Math.max(2 * 1024 * 1024, maxInputSize));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                buf.clear();
                int sampleSize = extractor.readSampleData(buf, 0);
                if (sampleSize < 0) {
                    break;
                }
                int srcTrack = extractor.getSampleTrackIndex();
                long pts = extractor.getSampleTime();
                if (srcTrack >= 0 && srcTrack < trackCount && dstTrackMap[srcTrack] >= 0 && pts >= 0L) {
                    int exFlags = extractor.getSampleFlags();
                    int muxFlags = 0;
                    if ((exFlags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        muxFlags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    }
                    if ((exFlags & MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                        muxFlags |= MediaCodec.BUFFER_FLAG_PARTIAL_FRAME;
                    }
                    info.offset = 0;
                    info.size = sampleSize;
                    info.presentationTimeUs = pts;
                    info.flags = muxFlags;
                    muxer.writeSampleData(dstTrackMap[srcTrack], buf, info);
                    samplesWritten++;
                }
                extractor.advance();
            }
            muxer.stop();
            started = false;
            muxer.release();
            muxer = null;

            if (cleanFile.exists() && cleanFile.length() > 1024L && samplesWritten > 0L) {
                long oldLen = mp4File.length();
                if (!cleanFile.renameTo(mp4File)) {
                    mp4File.delete();
                    if (!cleanFile.renameTo(mp4File)) {
                        cleanFile.delete();
                        return false;
                    }
                }
                Log.i(TAG, "Remuxed MP4 in-place: " + mp4File.getName() + " " + oldLen + "B -> "
                    + mp4File.length() + "B (samples=" + samplesWritten
                    + ", durUs=" + durationUs + ", rot=" + rotation + ")");
                return true;
            }
            Log.w(TAG, "Remuxed MP4 invalid (samples=" + samplesWritten + ", size=" + cleanFile.length() + ")");
            cleanFile.delete();
        } catch (Throwable t) {
            Log.w(TAG, "remuxMp4InPlace failed for " + mp4File.getName(), t);
            cleanFile.delete();
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {}
            if (muxer != null) {
                try {
                    if (started) {
                        muxer.stop();
                    }
                } catch (Throwable ignored) {}
                try {
                    muxer.release();
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private void hookLivePhotoSupport(ClassLoader loader) {
        // 1. Enable Motion Photo -> Apple Live Photo (.pvt) on Send (flag 45759116)
        try {
            XposedHelpers.findAndHookMethod("cyp", loader, "h",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            Log.i(TAG, "Hooked cyp.h() -> true (send MotionPhoto as LivePhoto)");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 2. Enable Apple Live Photo (.pvt) -> Motion Photo on Receive (flag 45764063)
        try {
            XposedHelpers.findAndHookMethod("cyp", loader, "i",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            Log.i(TAG, "Hooked cyp.i() -> true (receive LivePhoto as MotionPhoto)");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 3. Accept Xiaomi MVIMG_*.jpg, other *_MP / -MP names, and confirmed content-detected Motion Photos
        try {
            XposedHelpers.findAndHookMethod("qe", loader, "l", String.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (Boolean.FALSE.equals(param.getResult())) {
                            if (Boolean.TRUE.equals(IN_MOTION_CONVERTER.get())) {
                                param.setResult(Boolean.TRUE);
                                return;
                            }
                            if (param.args[0] instanceof String) {
                                String name = (String) param.args[0];
                                if (XIAOMI_MOTION_NAME_PATTERN.matcher(name).matches()) {
                                    param.setResult(Boolean.TRUE);
                                    Log.i(TAG, "Matched Xiaomi/Android MotionPhoto filename: " + name);
                                }
                            }
                        }
                    }
                });
            Log.i(TAG, "Hooked qe.l(String) for Xiaomi MVIMG_* & content-detected MotionPhoto names");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 4. Fast JPEG Motion Photo (incl. Ultra HDR GainMap) MP4 extractor for apa.a(File, File)
        try {
            XposedHelpers.findAndHookMethod("apa", loader, "a", File.class, File.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if ((param.args[0] instanceof File) && (param.args[1] instanceof File)) {
                            File inFile = (File) param.args[0];
                            File outVideo = (File) param.args[1];
                            if (extractJpegMotionVideo(inFile, outVideo)) {
                                param.setResult(null);
                            }
                        }
                    }
                });
            Log.i(TAG, "Hooked apa.a(File, File) for fast JPEG MotionPhoto extraction");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 5. Preprocess unpacked Apple .pvt directory for Xiaomi HyperOS 4 Gallery compatibility:
        //    - Convert HEIC/AVIF -> JPEG (Gallery rejects non-JPEG with "not a jpeg" in xmp_helper.rs)
        //    - Strip existing APP1 XMP segment(s) on JPEG so bge.b() produces exactly ONE XMP APP1
        //    - Remux QuickTime .mov (lpcm + mebx) -> clean MP4 (H.264/HEVC copy + AAC audio)
        try {
            Class<?> dczClass = loader.loadClass("dcz");
            XposedHelpers.findAndHookMethod("bly", loader, "a", File.class, File.class, dczClass,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        lastLivePhotoDurUs = -1L;
                        lastLivePhotoRemuxedMp4 = false;
                        try {
                            if (!(param.args[0] instanceof File)) {
                                XposedBridge.log(TAG + ": bly.a skipped (arg0 not File)");
                                return;
                            }
                            File inDir = (File) param.args[0];
                            if (!inDir.isDirectory()) {
                                XposedBridge.log(TAG + ": bly.a skipped (not dir): " + inDir);
                                return;
                            }
                            File[] files = inDir.listFiles();
                            if (files == null) {
                                XposedBridge.log(TAG + ": bly.a skipped (listFiles null): " + inDir);
                                return;
                            }
                            File imgFile = null;
                            File vidFile = null;
                            for (File f : files) {
                                if (f.isHidden() || !f.isFile()) {
                                    continue;
                                }
                                String lower = f.getName().toLowerCase(Locale.ROOT);
                                if (imgFile == null && (lower.endsWith(".heic") || lower.endsWith(".avif")
                                    || lower.endsWith(".jpg") || lower.endsWith(".jpeg"))) {
                                    imgFile = f;
                                } else if (vidFile == null && (lower.endsWith(".mov") || lower.endsWith(".mp4"))) {
                                    vidFile = f;
                                }
                            }
                            if (imgFile == null || vidFile == null) {
                                XposedBridge.log(TAG + ": bly.a skipped (img=" + imgFile + ", vid=" + vidFile
                                    + ") in " + inDir);
                                return;
                            }
                            String imgLower = imgFile.getName().toLowerCase(Locale.ROOT);
                            if (imgLower.endsWith(".heic") || imgLower.endsWith(".avif")) {
                                convertHeicOrAvifToJpeg(imgFile);
                            } else if (imgLower.endsWith(".jpg") || imgLower.endsWith(".jpeg")) {
                                LivePhotoRepair.stripJpegXmpInPlace(imgFile);
                            }
                            LivePhotoRepair.RemuxResult res = LivePhotoRepair.remuxLivePhotoVideoToMp4InPlace(vidFile);
                            lastLivePhotoRemuxedMp4 = res.remuxedMp4;
                            lastLivePhotoDurUs = (res.durationUs > 0L) ? res.durationUs : probeVideoDurationUs(vidFile);
                            XposedBridge.log(TAG + ": bly.a prepared dir=" + inDir.getName()
                                + " img=" + imgFile.getName() + " vid=" + vidFile.getName()
                                + " remuxedMp4=" + res.remuxedMp4 + " durUs=" + lastLivePhotoDurUs);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": bly.a beforeHook error: " + Log.getStackTraceString(t));
                        }
                    }
                });
            Log.i(TAG, "Hooked bly.a for LivePhoto receive compatibility (single XMP + MP4/AAC remux)");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 6. Clamp MotionPhoto presentation timestamp and patch Item:Mime="video/quicktime" -> video/mp4
        try {
            XposedHelpers.findAndHookMethod("bdx", loader, "h",
                int.class, String.class, int.class, Long.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Long origPts = (Long) param.args[3];
                        long fixedPts = LivePhotoRepair.clampPresentationTimestampUs(origPts, lastLivePhotoDurUs);
                        if (origPts == null || origPts.longValue() != fixedPts) {
                            Log.i(TAG, "Adjusted MotionPhoto ptsUs: " + origPts + " -> " + fixedPts
                                + " (durUs=" + lastLivePhotoDurUs + ")");
                            param.args[3] = Long.valueOf(fixedPts);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getThrowable() == null && (param.getResult() instanceof byte[])) {
                            byte[] orig = (byte[]) param.getResult();
                            byte[] patched = LivePhotoRepair.patchMotionPhotoXmpMime(orig, lastLivePhotoRemuxedMp4);
                            if (patched != orig) {
                                XposedBridge.log(TAG + ": Patched MotionPhoto XMP Item:Mime -> video/mp4");
                                Log.i(TAG, "Patched MotionPhoto XMP Item:Mime -> video/mp4");
                                param.setResult(patched);
                            }
                        }
                    }
                });
            Log.i(TAG, "Hooked bdx.h for MotionPhoto XMP timestamp clamp & MIME patch");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 7. Ensure MediaStore indexes converted .MP.jpg as image/jpeg (not image/heic)
        try {
            Class<?> dczClass = loader.loadClass("dcz");
            XposedHelpers.findAndHookMethod("bud", loader, "a",
                Context.class, File.class, String.class, boolean.class, dczClass,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args[1] instanceof File) {
                            File file = (File) param.args[1];
                            String lower = file.getName().toLowerCase(Locale.ROOT);
                            if ((lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
                                && !"image/jpeg".equals(param.args[2])) {
                                Log.i(TAG, "Fixed MediaStore MIME " + param.args[2]
                                    + " -> image/jpeg for " + file.getName());
                                param.args[2] = "image/jpeg";
                            }
                        }
                    }
                });
            Log.i(TAG, "Hooked bud.a for MediaStore JPEG MIME fix");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 8. LivePhotoPuller native JNI content ID writers with lossless EXIF / MP4 fallback retry
        try {
            String pullerCls = "com.google.android.mosey.livephoto.LivePhotoPuller";
            XposedHelpers.findAndHookMethod(pullerCls, loader, "writeImageContentId",
                String.class, UUID.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        String path = (param.args[0] instanceof String) ? (String) param.args[0] : "";
                        File f = new File(path);
                        Throwable th = param.getThrowable();
                        if (th == null) {
                            Log.i(TAG, "LivePhotoPuller.writeImageContentId OK: " + path
                                + " (size=" + f.length() + ", uuid=" + param.args[1] + ")");
                            return;
                        }
                        if (Boolean.TRUE.equals(IN_PULLER_RETRY.get())) {
                            return;
                        }
                        Log.w(TAG, "LivePhotoPuller.writeImageContentId FAILED for " + path
                            + " (size=" + f.length() + "): " + th);
                        if (!path.contains("/cache/") || !f.isFile()) {
                            return;
                        }
                        IN_PULLER_RETRY.set(Boolean.TRUE);
                        try {
                            if (sanitizeJpegExifInPlace(f, false)) {
                                try {
                                    XposedBridge.invokeOriginalMethod(param.method, null, param.args);
                                    param.setResult(null);
                                    Log.i(TAG, "LivePhotoPuller.writeImageContentId RETRY OK (stage1-exif, size="
                                        + f.length() + "): " + path);
                                    return;
                                } catch (Throwable t1) {
                                    Log.w(TAG, "writeImageContentId stage1 retry failed: " + t1);
                                }
                            }
                            if (sanitizeJpegExifInPlace(f, true)) {
                                try {
                                    XposedBridge.invokeOriginalMethod(param.method, null, param.args);
                                    param.setResult(null);
                                    Log.i(TAG, "LivePhotoPuller.writeImageContentId RETRY OK (stage2-strip-app, size="
                                        + f.length() + "): " + path);
                                } catch (Throwable t2) {
                                    Log.w(TAG, "writeImageContentId stage2 retry failed: " + t2);
                                }
                            }
                        } finally {
                            IN_PULLER_RETRY.set(Boolean.FALSE);
                        }
                    }
                });
            XposedHelpers.findAndHookMethod(pullerCls, loader, "writeVideoContentId",
                String.class, UUID.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        String path = (param.args[0] instanceof String) ? (String) param.args[0] : "";
                        File f = new File(path);
                        Throwable th = param.getThrowable();
                        if (th == null) {
                            Log.i(TAG, "LivePhotoPuller.writeVideoContentId OK: " + path
                                + " (size=" + f.length() + ", uuid=" + param.args[1] + ")");
                            return;
                        }
                        if (Boolean.TRUE.equals(IN_PULLER_RETRY.get())) {
                            return;
                        }
                        Log.w(TAG, "LivePhotoPuller.writeVideoContentId FAILED for " + path
                            + " (size=" + f.length() + "): " + th);
                        if (!path.contains("/cache/") || !f.isFile()) {
                            return;
                        }
                        IN_PULLER_RETRY.set(Boolean.TRUE);
                        try {
                            if (remuxMp4InPlace(f)) {
                                try {
                                    XposedBridge.invokeOriginalMethod(param.method, null, param.args);
                                    param.setResult(null);
                                    Log.i(TAG, "LivePhotoPuller.writeVideoContentId RETRY OK (remux, size="
                                        + f.length() + "): " + path);
                                } catch (Throwable t1) {
                                    Log.w(TAG, "writeVideoContentId remux retry failed: " + t1);
                                }
                            }
                        } finally {
                            IN_PULLER_RETRY.set(Boolean.FALSE);
                        }
                    }
                });
            Log.i(TAG, "Hooked LivePhotoPuller JNI with EXIF/MP4 fallback retry");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 9. Content-based Motion Photo detection on Send (handles renamed privacy-share files from Xiaomi Gallery/zman)
        try {
            final Class<?> faCls = loader.loadClass("com.google.android.gms.nearby.sharing.FileAttachment");
            final Class<?> bkhCls = loader.loadClass("bkh");
            final Class<?> bkdCls = loader.loadClass("bkd");
            final Class<?> blwCls = loader.loadClass("blw");
            final Field bkhListField = bkhCls.getField("b");
            final Method bkhCopyMethod = bkhCls.getMethod("b", bkhCls, List.class, List.class, int.class);
            final Field bkdIsLiveField = bkdCls.getField("a");
            final Field bkdIsNoteField = bkdCls.getField("b");
            final Field bkdAttachmentField = bkdCls.getField("c");
            final Method bkdCopyMethod = bkdCls.getMethod("d", bkdCls, boolean.class, faCls, blwCls, int.class);
            final Field faNameField = faCls.getField("a");
            final Field faSizeField = faCls.getField("c");
            final Field faUriField = faCls.getField("d");
            final Field faMimeField = faCls.getField("f");

            XposedHelpers.findAndHookMethod("po", loader, "l", Context.class, List.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getThrowable() != null || param.getResult() == null
                            || !(param.args[0] instanceof Context)) {
                            return;
                        }
                        try {
                            Context ctx = (Context) param.args[0];
                            Object bkhObj = param.getResult();
                            List<?> items = (List<?>) bkhListField.get(bkhObj);
                            if (items == null || items.isEmpty()) {
                                return;
                            }
                            List<Object> updated = new ArrayList<>(items.size());
                            boolean changed = false;
                            for (Object bkdObj : items) {
                                if (bkdObj == null) {
                                    updated.add(null);
                                    continue;
                                }
                                boolean isLive = bkdIsLiveField.getBoolean(bkdObj);
                                boolean isNote = bkdIsNoteField.getBoolean(bkdObj);
                                Object fa = bkdAttachmentField.get(bkdObj);
                                String name = (fa != null) ? (String) faNameField.get(fa) : null;
                                long size = (fa != null) ? faSizeField.getLong(fa) : -1L;
                                Uri uri = (fa != null) ? (Uri) faUriField.get(fa) : null;
                                String mime = (fa != null) ? (String) faMimeField.get(fa) : null;
                                Log.i(TAG, "Send FileAttachment: name=" + name + " size=" + size
                                    + " mime=" + mime + " isLive=" + isLive + " uri=" + uri);
                                if (isLive && uri != null) {
                                    recordConfirmedMotionUri(uri);
                                } else if (!isLive && !isNote && uri != null
                                    && isCandidateMotionPhotoFile(name, mime)
                                    && hasMotionPhotoHeader(ctx, uri)) {
                                    bkdObj = bkdCopyMethod.invoke(null, bkdObj, Boolean.TRUE,
                                        null, null, Integer.valueOf(30));
                                    recordConfirmedMotionUri(uri);
                                    changed = true;
                                    Log.i(TAG, "Detected MotionPhoto by XMP header (renamed/privacy-share): "
                                        + name + " size=" + size + " uri=" + uri);
                                }
                                updated.add(bkdObj);
                            }
                            if (changed) {
                                Object newBkh = bkhCopyMethod.invoke(null, bkhObj, updated,
                                    null, Integer.valueOf(2));
                                param.setResult(newBkh);
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "po.l MotionPhoto detection failed", t);
                        }
                    }
                });
            Log.i(TAG, "Hooked po.l(Context, List) for XMP MotionPhoto detection on Send");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        // 10. Bypass filename gate inside bma.a for confirmed Motion Photos & broaden bfg.a SourcePolicy
        try {
            final Class<?> faCls = loader.loadClass("com.google.android.gms.nearby.sharing.FileAttachment");
            final Class<?> dczCls = loader.loadClass("dcz");
            final Class<?> bffCls = loader.loadClass("bff");
            final Class<?> buaCls = loader.loadClass("bua");
            final Method buaHMethod = buaCls.getMethod("h");
            final Field faUriField = faCls.getField("d");
            final Field faNameField = faCls.getField("a");

            XposedHelpers.findAndHookMethod("bma", loader, "a", faCls, dczCls,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args[0] == null) {
                            return;
                        }
                        try {
                            Uri uri = (Uri) faUriField.get(param.args[0]);
                            String name = (String) faNameField.get(param.args[0]);
                            boolean matchUri = uri != null && CONFIRMED_MOTION_URIS.contains(uri.toString());
                            boolean matchName = name != null && XIAOMI_MOTION_NAME_PATTERN.matcher(name).matches();
                            if (matchUri || matchName) {
                                IN_MOTION_CONVERTER.set(Boolean.TRUE);
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "bma.a beforeHook failed", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args[0] != null) {
                            IN_MOTION_CONVERTER.set(Boolean.FALSE);
                        }
                    }
                });

            XposedHelpers.findAndHookMethod("bfg", loader, "a", Context.class, Uri.class, bffCls,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(IN_MOTION_CONVERTER.get())) {
                            return;
                        }
                        try {
                            param.args[2] = buaHMethod.invoke(null);
                        } catch (Throwable t) {
                            Log.w(TAG, "bfg.a SourcePolicy override failed", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(IN_MOTION_CONVERTER.get())
                            || param.getThrowable() == null
                            || !(param.args[0] instanceof Context)
                            || !(param.args[1] instanceof Uri)) {
                            return;
                        }
                        Uri uri = (Uri) param.args[1];
                        if (!"content".equals(uri.getScheme())) {
                            return;
                        }
                        Log.w(TAG, "bfg.a threw for MotionPhoto " + uri + ": " + param.getThrowable()
                            + ", retrying via ContentResolver.openInputStream");
                        try {
                            InputStream is = ((Context) param.args[0]).getContentResolver().openInputStream(uri);
                            if (is != null) {
                                param.setResult(is);
                                Log.i(TAG, "bfg.a fallback openInputStream OK for " + uri);
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "bfg.a fallback openInputStream failed for " + uri, t);
                        }
                    }
                });
            Log.i(TAG, "Hooked bma.a and bfg.a for confirmed MotionPhoto conversion & URI fallback");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void hookMoseyApp(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log(TAG + ": hooking ProxySelector & Wi-Fi coexistence in " + MOSEY_PKG);
        LivePhotoRepair.setExternalLogger(new LivePhotoRepair.Logger() {
            @Override
            public void log(String msg) {
                XposedBridge.log(TAG + ": " + msg);
            }
        });
        hookMoseyWifiCoexistence();
        hookMoseyConfig(lpparam);
        hookReceiveCompletion(lpparam.classLoader);
        hookLivePhotoSupport(lpparam.classLoader);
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
