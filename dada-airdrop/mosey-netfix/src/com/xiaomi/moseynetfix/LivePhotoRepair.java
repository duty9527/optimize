package com.xiaomi.moseynetfix;

import android.media.AudioFormat;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.util.Log;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Android/Java repair utilities for Apple Live Photo (.pvt) -> Motion Photo (.MP.JPG)
 * compatibility with Xiaomi HyperOS 4 Gallery (com.miui.gallery).
 *
 * Zero Xposed dependencies so it can be invoked both from MoseyNetFixHook and via app_process.
 */
public final class LivePhotoRepair {
    private static final String TAG = "MoseyNetFix";

    private static final byte[] XMP_HEADER =
        "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] XMP_EXT_HEADER =
        "http://ns.adobe.com/xmp/extension/\0".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] EXIF_HEADER =
        "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);

    private static final Pattern XMP_ITEM_PATTERN =
        Pattern.compile("<Container:Item\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern XMP_LEN_PATTERN =
        Pattern.compile("Item:Length=\"(\\d+)\"");
    private static final Pattern XMP_MIME_PATTERN =
        Pattern.compile("Item:Mime=\"([^\"]+)\"");
    private static final Pattern XMP_PTS_PATTERN =
        Pattern.compile("GCamera:MotionPhotoPresentationTimestampUs=\"(-?\\d+)\"");

    private LivePhotoRepair() {}

    public static final class RemuxResult {
        public final boolean remuxedMp4;
        public final long durationUs;

        public RemuxResult(boolean remuxedMp4, long durationUs) {
            this.remuxedMp4 = remuxedMp4;
            this.durationUs = durationUs;
        }
    }

    public interface Logger {
        void log(String msg);
    }

    private static volatile Logger externalLogger;

    public static void setExternalLogger(Logger logger) {
        externalLogger = logger;
    }

    private static void logI(String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {}
        Logger ext = externalLogger;
        if (ext != null) {
            try {
                ext.log(msg);
            } catch (Throwable ignored) {}
        }
    }

    private static void logW(String msg, Throwable t) {
        try {
            if (t != null) {
                Log.w(TAG, msg, t);
            } else {
                Log.w(TAG, msg);
            }
        } catch (Throwable ignored) {}
        Logger ext = externalLogger;
        if (ext != null) {
            try {
                String full = (t != null) ? (msg + " | " + Log.getStackTraceString(t)) : msg;
                ext.log("WARN: " + full);
            } catch (Throwable ignored) {}
        }
    }

    private static File createTempSiblingOrCache(File target, String suffix) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) {
            File candidate = new File(parent, target.getName() + suffix);
            try {
                if (candidate.exists()) {
                    candidate.delete();
                }
                if (candidate.createNewFile()) {
                    return candidate;
                }
            } catch (Throwable ignored) {}
        }
        return File.createTempFile("mosey_live_", suffix);
    }

    private static boolean replaceFileInPlace(File src, File dst) {
        if (src.renameTo(dst)) {
            return true;
        }
        // FUSE / cross-filesystem fallback: overwrite dst directly from src
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst, false)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            src.delete();
            return true;
        } catch (Throwable t) {
            logW("replaceFileInPlace fallback copy failed: " + src + " -> " + dst, t);
            src.delete();
            return false;
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Strips any pre-existing APP1 XMP segment(s) before bge.b() inserts Mosey's MotionPhoto XMP,
     * while preserving EXIF (including Apple MakerNote & orientation), JFIF, MPF, ISO 21496-1
     * HDR GainMap, ICC_PROFILE, AROT, and all image scan data verbatim.
     *
     * If the JPEG has no EXIF APP1 segment at all, writes a minimal valid EXIF APP1 so bge.b()
     * never throws IOException("App1 not found!").
     */
    public static boolean stripJpegXmpInPlace(File jpgFile) {
        if (jpgFile == null || !jpgFile.isFile()) {
            return false;
        }
        File tmpFile;
        try {
            tmpFile = createTempSiblingOrCache(jpgFile, ".noxmp.tmp");
        } catch (Throwable t) {
            logW("stripJpegXmpInPlace: cannot create temp file for " + jpgFile.getName(), t);
            return false;
        }
        int skippedXmp = 0;
        boolean hasExifApp1 = false;
        long oldLen = jpgFile.length();

        try (RandomAccessFile raf = new RandomAccessFile(jpgFile, "r");
             FileOutputStream fos = new FileOutputStream(tmpFile)) {
            int soi0 = raf.read();
            int soi1 = raf.read();
            if (soi0 != 0xff || soi1 != 0xd8) {
                logW("stripJpegXmpInPlace: not a JPEG: " + jpgFile.getName(), null);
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
                    int n;
                    while ((n = raf.read(buf)) >= 0) {
                        fos.write(buf, 0, n);
                    }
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
                    logW("stripJpegXmpInPlace: bad segment len=" + segLen
                        + " marker=0x" + Integer.toHexString(m), null);
                    tmpFile.delete();
                    return false;
                }
                byte[] seg = new byte[segLen - 2];
                raf.readFully(seg);

                if (m == 0xe1) {
                    if (startsWith(seg, XMP_HEADER) || startsWith(seg, XMP_EXT_HEADER)) {
                        skippedXmp++;
                        continue;
                    }
                    if (startsWith(seg, EXIF_HEADER)) {
                        hasExifApp1 = true;
                    }
                }
                fos.write(0xff);
                fos.write(m);
                fos.write(lenHi);
                fos.write(lenLo);
                fos.write(seg);
            }
            fos.flush();
        } catch (Throwable t) {
            logW("stripJpegXmpInPlace failed for " + jpgFile.getName(), t);
            tmpFile.delete();
            return false;
        }

        if (skippedXmp == 0 && hasExifApp1) {
            tmpFile.delete();
            return false;
        }

        if (!tmpFile.exists() || tmpFile.length() <= 1024L) {
            tmpFile.delete();
            return false;
        }

        if (!hasExifApp1) {
            try {
                ExifInterface dstExif = new ExifInterface(tmpFile.getAbsolutePath());
                dstExif.setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    String.valueOf(ExifInterface.ORIENTATION_NORMAL));
                dstExif.saveAttributes();
                logI("stripJpegXmpInPlace: added minimal EXIF APP1 to " + jpgFile.getName());
            } catch (Throwable t) {
                logW("stripJpegXmpInPlace: failed to add minimal EXIF APP1 to " + jpgFile.getName(), t);
                tmpFile.delete();
                return false;
            }
        }

        if (!replaceFileInPlace(tmpFile, jpgFile)) {
            return false;
        }
        logI("Stripped XMP APP1 (skipped=" + skippedXmp + ", hadExif=" + hasExifApp1 + "): "
            + jpgFile.getName() + " " + oldLen + "B -> " + jpgFile.length() + "B");
        return true;
    }

    private static final class QuickTimePcmTrack {
        final byte[] pcm16le;
        final int sampleRate;
        final int channelCount;
        final long baseAudioPtsUs;

        QuickTimePcmTrack(byte[] pcm16le, int sampleRate, int channelCount, long baseAudioPtsUs) {
            this.pcm16le = pcm16le;
            this.sampleRate = sampleRate;
            this.channelCount = channelCount;
            this.baseAudioPtsUs = baseAudioPtsUs;
        }
    }

    private static int readUInt16BE(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static int readIntBE(byte[] b, int off) {
        return ((b[off] & 0xff) << 24)
            | ((b[off + 1] & 0xff) << 16)
            | ((b[off + 2] & 0xff) << 8)
            | (b[off + 3] & 0xff);
    }

    private static long readUInt32BE(byte[] b, int off) {
        return readIntBE(b, off) & 0xffffffffL;
    }

    private static long readLongBE(byte[] b, int off) {
        return ((readUInt32BE(b, off)) << 32) | readUInt32BE(b, off + 4);
    }

    private static String readFourCc(byte[] b, int off) {
        return new String(b, off, 4, StandardCharsets.ISO_8859_1);
    }

    private static QuickTimePcmTrack extractQuickTimeLpcmTrack(File vidFile) {
        if (vidFile == null || !vidFile.isFile()) {
            return null;
        }
        try (RandomAccessFile raf = new RandomAccessFile(vidFile, "r")) {
            long fileLen = raf.length();
            long pos = 0L;
            long moovContentStart = -1L;
            long moovContentLen = -1L;
            byte[] hdr8 = new byte[8];
            while (pos + 8L <= fileLen) {
                raf.seek(pos);
                raf.readFully(hdr8);
                long boxSize = readUInt32BE(hdr8, 0);
                String boxType = readFourCc(hdr8, 4);
                long hdrLen = 8L;
                if (boxSize == 1L) {
                    if (pos + 16L > fileLen) break;
                    byte[] ext = new byte[8];
                    raf.readFully(ext);
                    boxSize = readLongBE(ext, 0);
                    hdrLen = 16L;
                } else if (boxSize == 0L) {
                    boxSize = fileLen - pos;
                }
                if (boxSize < hdrLen || pos + boxSize > fileLen) {
                    break;
                }
                if ("moov".equals(boxType)) {
                    moovContentStart = pos + hdrLen;
                    moovContentLen = boxSize - hdrLen;
                    break;
                }
                pos += boxSize;
            }
            if (moovContentStart < 0L || moovContentLen <= 0L || moovContentLen > 8L * 1024L * 1024L) {
                return null;
            }
            byte[] moov = new byte[(int) moovContentLen];
            raf.seek(moovContentStart);
            raf.readFully(moov);

            long mvhdTimescale = 0L;
            // First pass: find mvhd timescale
            int p = 0;
            while (p + 8 <= moov.length) {
                long sz = readUInt32BE(moov, p);
                String tp = readFourCc(moov, p + 4);
                int hl = 8;
                if (sz == 1L && p + 16 <= moov.length) {
                    sz = readLongBE(moov, p + 8);
                    hl = 16;
                } else if (sz == 0L) {
                    sz = moov.length - p;
                }
                if (sz < hl || p + sz > moov.length) break;
                if ("mvhd".equals(tp)) {
                    int c = p + hl;
                    int ver = moov[c] & 0xff;
                    if (ver == 0 && c + 16 <= p + sz) {
                        mvhdTimescale = readUInt32BE(moov, c + 12);
                    } else if (ver == 1 && c + 24 <= p + sz) {
                        mvhdTimescale = readUInt32BE(moov, c + 20);
                    }
                    break;
                }
                p += (int) sz;
            }

            // Second pass: find soun trak with lpcm/sowt/twos
            p = 0;
            while (p + 8 <= moov.length) {
                long sz = readUInt32BE(moov, p);
                String tp = readFourCc(moov, p + 4);
                int hl = 8;
                if (sz == 1L && p + 16 <= moov.length) {
                    sz = readLongBE(moov, p + 8);
                    hl = 16;
                } else if (sz == 0L) {
                    sz = moov.length - p;
                }
                if (sz < hl || p + sz > moov.length) break;
                if ("trak".equals(tp)) {
                    QuickTimePcmTrack parsed = parseQuickTimeAudioTrak(
                        raf, fileLen, moov, p + hl, p + (int) sz, mvhdTimescale);
                    if (parsed != null) {
                        return parsed;
                    }
                }
                p += (int) sz;
            }
        } catch (Throwable t) {
            logW("extractQuickTimeLpcmTrack failed for " + vidFile.getName(), t);
        }
        return null;
    }

    private static QuickTimePcmTrack parseQuickTimeAudioTrak(
        RandomAccessFile raf,
        long fileLen,
        byte[] moov,
        int trakStart,
        int trakEnd,
        long mvhdTimescale
    ) throws IOException {
        boolean isSoun = false;
        long mdhdTimescale = 0L;
        long baseAudioPtsUs = 0L;
        long elstMediaTime = 0L;
        long elstSegDur = 0L;

        int stsdStart = -1, stsdEnd = -1;
        int stszStart = -1, stszEnd = -1;
        int stscStart = -1, stscEnd = -1;
        int stcoStart = -1, stcoEnd = -1;
        boolean isCo64 = false;

        int p2 = trakStart;
        while (p2 + 8 <= trakEnd) {
            long sz2 = readUInt32BE(moov, p2);
            String tp2 = readFourCc(moov, p2 + 4);
            int hl2 = 8;
            if (sz2 == 1L && p2 + 16 <= trakEnd) {
                sz2 = readLongBE(moov, p2 + 8);
                hl2 = 16;
            } else if (sz2 == 0L) {
                sz2 = trakEnd - p2;
            }
            if (sz2 < hl2 || p2 + sz2 > trakEnd) break;
            int c2 = p2 + hl2;
            int e2 = p2 + (int) sz2;

            if ("edts".equals(tp2)) {
                int p3 = c2;
                while (p3 + 8 <= e2) {
                    long sz3 = readUInt32BE(moov, p3);
                    String tp3 = readFourCc(moov, p3 + 4);
                    int hl3 = 8;
                    if (sz3 == 0L) sz3 = e2 - p3;
                    if (sz3 < hl3 || p3 + sz3 > e2) break;
                    if ("elst".equals(tp3)) {
                        int c3 = p3 + hl3;
                        int ver = moov[c3] & 0xff;
                        int cnt = (c3 + 8 <= p3 + sz3) ? readIntBE(moov, c3 + 4) : 0;
                        int o = c3 + 8;
                        boolean gotActive = false;
                        for (int i = 0; i < cnt; i++) {
                            long segDur;
                            long mediaTime;
                            if (ver == 0) {
                                if (o + 12 > p3 + sz3) break;
                                segDur = readUInt32BE(moov, o);
                                mediaTime = readIntBE(moov, o + 4);
                                o += 12;
                            } else {
                                if (o + 20 > p3 + sz3) break;
                                segDur = readLongBE(moov, o);
                                mediaTime = readLongBE(moov, o + 8);
                                o += 20;
                            }
                            if (!gotActive) {
                                if (mediaTime == -1L) {
                                    if (mvhdTimescale > 0L) {
                                        baseAudioPtsUs += (segDur * 1_000_000L) / mvhdTimescale;
                                    }
                                } else {
                                    elstMediaTime = mediaTime;
                                    elstSegDur = segDur;
                                    gotActive = true;
                                }
                            }
                        }
                    }
                    p3 += (int) sz3;
                }
            } else if ("mdia".equals(tp2)) {
                int p3 = c2;
                while (p3 + 8 <= e2) {
                    long sz3 = readUInt32BE(moov, p3);
                    String tp3 = readFourCc(moov, p3 + 4);
                    int hl3 = 8;
                    if (sz3 == 0L) sz3 = e2 - p3;
                    if (sz3 < hl3 || p3 + sz3 > e2) break;
                    int c3 = p3 + hl3;
                    int e3 = p3 + (int) sz3;
                    if ("hdlr".equals(tp3) && c3 + 12 <= e3) {
                        isSoun = "soun".equals(readFourCc(moov, c3 + 8));
                    } else if ("mdhd".equals(tp3)) {
                        int ver = moov[c3] & 0xff;
                        if (ver == 0 && c3 + 16 <= e3) {
                            mdhdTimescale = readUInt32BE(moov, c3 + 12);
                        } else if (ver == 1 && c3 + 24 <= e3) {
                            mdhdTimescale = readUInt32BE(moov, c3 + 20);
                        }
                    } else if ("minf".equals(tp3)) {
                        int p4 = c3;
                        while (p4 + 8 <= e3) {
                            long sz4 = readUInt32BE(moov, p4);
                            String tp4 = readFourCc(moov, p4 + 4);
                            int hl4 = 8;
                            if (sz4 == 0L) sz4 = e3 - p4;
                            if (sz4 < hl4 || p4 + sz4 > e3) break;
                            if ("stbl".equals(tp4)) {
                                int p5 = p4 + hl4;
                                int e5 = p4 + (int) sz4;
                                while (p5 + 8 <= e5) {
                                    long sz5 = readUInt32BE(moov, p5);
                                    String tp5 = readFourCc(moov, p5 + 4);
                                    int hl5 = 8;
                                    if (sz5 == 0L) sz5 = e5 - p5;
                                    if (sz5 < hl5 || p5 + sz5 > e5) break;
                                    int c5 = p5 + hl5;
                                    int end5 = p5 + (int) sz5;
                                    if ("stsd".equals(tp5)) {
                                        stsdStart = c5; stsdEnd = end5;
                                    } else if ("stsz".equals(tp5)) {
                                        stszStart = c5; stszEnd = end5;
                                    } else if ("stsc".equals(tp5)) {
                                        stscStart = c5; stscEnd = end5;
                                    } else if ("stco".equals(tp5)) {
                                        stcoStart = c5; stcoEnd = end5; isCo64 = false;
                                    } else if ("co64".equals(tp5)) {
                                        stcoStart = c5; stcoEnd = end5; isCo64 = true;
                                    }
                                    p5 += (int) sz5;
                                }
                            }
                            p4 += (int) sz4;
                        }
                    }
                    p3 += (int) sz3;
                }
            }
            p2 += (int) sz2;
        }

        if (!isSoun || stsdStart < 0 || stszStart < 0 || stscStart < 0 || stcoStart < 0) {
            return null;
        }
        if (stsdStart + 24 > stsdEnd) {
            return null;
        }

        int es = stsdStart + 8;
        long entrySize = readUInt32BE(moov, es);
        if (entrySize < 36 || es + entrySize > stsdEnd) {
            return null;
        }
        String fourcc = readFourCc(moov, es + 4);
        int version = readUInt16BE(moov, es + 16);

        int sampleRate = 0;
        int channels = 0;
        int bitsPerChannel = 0;
        boolean isBigEndian = false;
        int bytesPerPacket = 0;

        if ("lpcm".equals(fourcc) && version == 2 && entrySize >= 72) {
            sampleRate = (int) Math.round(Double.longBitsToDouble(readLongBE(moov, es + 40)));
            channels = readIntBE(moov, es + 48);
            bitsPerChannel = readIntBE(moov, es + 56);
            int formatFlags = readIntBE(moov, es + 60);
            if ((formatFlags & 0x01) != 0) {
                logW("Skipping floating-point QuickTime lpcm track", null);
                return null;
            }
            isBigEndian = (formatFlags & 0x02) != 0;
            bytesPerPacket = readIntBE(moov, es + 64);
        } else if (("sowt".equals(fourcc) || "twos".equals(fourcc)) && (version == 0 || version == 1)) {
            channels = readUInt16BE(moov, es + 24);
            bitsPerChannel = readUInt16BE(moov, es + 26);
            sampleRate = (int) (readUInt32BE(moov, es + 32) >>> 16);
            isBigEndian = "twos".equals(fourcc);
            bytesPerPacket = channels * (bitsPerChannel / 8);
        } else {
            return null;
        }

        if (bitsPerChannel != 16 || channels <= 0 || channels > 8 || sampleRate <= 0) {
            logW("Unsupported QuickTime PCM params: fourcc=" + fourcc + " v=" + version
                + " sr=" + sampleRate + " ch=" + channels + " bits=" + bitsPerChannel, null);
            return null;
        }
        int frameBytes = channels * 2;
        if (bytesPerPacket <= 0) {
            bytesPerPacket = frameBytes;
        }

        // Parse stsz
        if (stszStart + 12 > stszEnd) return null;
        long fixedSampleSize = readUInt32BE(moov, stszStart + 4);
        int sampleCount = readIntBE(moov, stszStart + 8);
        if (sampleCount <= 0) return null;
        long effectiveSampleSize = fixedSampleSize > 0L ? fixedSampleSize : bytesPerPacket;
        // For QuickTime uncompressed PCM, stsz stores either fixedSampleSize=frameBytes or 1/2
        if (fixedSampleSize == 0L && stszStart + 12 + sampleCount * 4L > stszEnd) {
            return null;
        }

        // Parse stsc
        if (stscStart + 8 > stscEnd) return null;
        int stscCount = readIntBE(moov, stscStart + 4);
        if (stscCount <= 0 || stscStart + 8 + stscCount * 12L > stscEnd) return null;
        int[] firstChunk = new int[stscCount];
        int[] samplesPerChunk = new int[stscCount];
        for (int i = 0; i < stscCount; i++) {
            int o = stscStart + 8 + i * 12;
            firstChunk[i] = readIntBE(moov, o);
            samplesPerChunk[i] = readIntBE(moov, o + 4);
        }

        // Parse stco / co64
        if (stcoStart + 8 > stcoEnd) return null;
        int numChunks = readIntBE(moov, stcoStart + 4);
        int offSize = isCo64 ? 8 : 4;
        if (numChunks <= 0 || stcoStart + 8 + (long) numChunks * offSize > stcoEnd) return null;
        long[] chunkOffsets = new long[numChunks];
        for (int i = 0; i < numChunks; i++) {
            int o = stcoStart + 8 + i * offSize;
            chunkOffsets[i] = isCo64 ? readLongBE(moov, o) : readUInt32BE(moov, o);
        }

        // Read PCM chunks from file
        ByteArrayOutputStream pcmOut = new ByteArrayOutputStream(
            (int) Math.min(16L * 1024L * 1024L, sampleCount * (long) frameBytes));
        long samplesRead = 0L;
        int stscIdx = 0;
        byte[] copyBuf = new byte[65536];
        long maxPcmBytes = 16L * 1024L * 1024L;

        for (int cIdx = 0; cIdx < numChunks && samplesRead < sampleCount; cIdx++) {
            int chunkNum = cIdx + 1;
            while (stscIdx + 1 < stscCount && chunkNum >= firstChunk[stscIdx + 1]) {
                stscIdx++;
            }
            long count = Math.min((long) samplesPerChunk[stscIdx], sampleCount - samplesRead);
            if (count <= 0L) continue;
            long chunkBytes = 0L;
            if (fixedSampleSize > 0L) {
                chunkBytes = count * effectiveSampleSize;
            } else {
                for (int s = 0; s < count; s++) {
                    int sIdx = (int) (samplesRead + s);
                    chunkBytes += readUInt32BE(moov, stszStart + 12 + sIdx * 4);
                }
            }
            if (chunkBytes <= 0L || pcmOut.size() + chunkBytes > maxPcmBytes) {
                return null;
            }
            long offset = chunkOffsets[cIdx];
            if (offset < 0L || offset + chunkBytes > fileLen) {
                logW("QuickTime lpcm chunk out of bounds: offset=" + offset + " bytes=" + chunkBytes
                    + " fileLen=" + fileLen, null);
                return null;
            }
            raf.seek(offset);
            long rem = chunkBytes;
            while (rem > 0L) {
                int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, rem));
                if (n <= 0) {
                    return null;
                }
                pcmOut.write(copyBuf, 0, n);
                rem -= n;
            }
            samplesRead += count;
        }

        byte[] pcm = pcmOut.toByteArray();
        int usableLen = pcm.length - (pcm.length % frameBytes);
        if (usableLen <= 0) {
            return null;
        }
        if (isBigEndian) {
            for (int i = 0; i + 1 < usableLen; i += 2) {
                byte tmp = pcm[i];
                pcm[i] = pcm[i + 1];
                pcm[i + 1] = tmp;
            }
        }

        // Apply elst trimming to match video duration & lip-sync
        int totalFrames = usableLen / frameBytes;
        int startFrame = 0;
        if (elstMediaTime > 0L) {
            if (mdhdTimescale > 0L && mdhdTimescale != sampleRate) {
                startFrame = (int) Math.min(totalFrames, (elstMediaTime * sampleRate) / mdhdTimescale);
            } else {
                startFrame = (int) Math.min(totalFrames, elstMediaTime);
            }
        }
        int keepFrames = totalFrames - startFrame;
        if (elstSegDur > 0L && mvhdTimescale > 0L) {
            int elstFrames = (int) Math.round(elstSegDur * (double) sampleRate / mvhdTimescale);
            if (elstFrames > 0 && elstFrames < keepFrames) {
                keepFrames = elstFrames;
            }
        }
        if (keepFrames <= 0) {
            return null;
        }
        byte[] sliced;
        if (startFrame == 0 && keepFrames * frameBytes == pcm.length) {
            sliced = pcm;
        } else {
            sliced = new byte[keepFrames * frameBytes];
            System.arraycopy(pcm, startFrame * frameBytes, sliced, 0, sliced.length);
        }

        logI("Parsed QuickTime " + fourcc + " v" + version + ": " + sampleRate + "Hz " + channels
            + "ch, totalFrames=" + totalFrames + ", startFrame=" + startFrame
            + ", keepFrames=" + keepFrames + ", basePtsUs=" + baseAudioPtsUs);
        return new QuickTimePcmTrack(sliced, sampleRate, channels, baseAudioPtsUs);
    }

    private static MediaFormat encodePcm16ToAac(
        byte[] pcmBytes,
        int sampleRate,
        int channelCount,
        long baseAudioPtsUs,
        String debugName,
        List<byte[]> outPayloads,
        List<Long> outPtsUs
    ) {
        if (pcmBytes == null || pcmBytes.length == 0 || sampleRate <= 0 || channelCount <= 0) {
            return null;
        }
        int frameBytes = channelCount * 2;
        int totalBytes = pcmBytes.length - (pcmBytes.length % frameBytes);
        if (totalBytes <= 0) {
            return null;
        }

        MediaCodec encoder = null;
        try {
            MediaFormat encFmt = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount);
            encFmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE, channelCount == 1 ? 96000 : 128000);
            encFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 262144);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            int offset = 0;
            boolean inputEosQueued = false;
            boolean outputEos = false;
            long totalFramesFed = 0L;
            long lastOutPtsUs = -1L;
            MediaFormat aacOutputFormat = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadlineNs = System.nanoTime() + 10_000_000_000L;

            while (!outputEos && System.nanoTime() < deadlineNs) {
                if (!inputEosQueued) {
                    int inIdx = encoder.dequeueInputBuffer(10000L);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                        if (inBuf == null) {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0);
                        } else if (offset < totalBytes) {
                            inBuf.clear();
                            int maxCopy = Math.min(totalBytes - offset, inBuf.remaining());
                            maxCopy -= (maxCopy % frameBytes);
                            if (maxCopy > 0) {
                                long ptsUs = baseAudioPtsUs + (totalFramesFed * 1_000_000L) / sampleRate;
                                inBuf.put(pcmBytes, offset, maxCopy);
                                offset += maxCopy;
                                totalFramesFed += (maxCopy / frameBytes);
                                encoder.queueInputBuffer(inIdx, 0, maxCopy, ptsUs, 0);
                            } else {
                                encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0);
                            }
                        } else {
                            long eosPtsUs = baseAudioPtsUs + (totalFramesFed * 1_000_000L) / sampleRate;
                            encoder.queueInputBuffer(inIdx, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEosQueued = true;
                        }
                    }
                }

                while (true) {
                    int outIdx = encoder.dequeueOutputBuffer(info, inputEosQueued ? 10000L : 0L);
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        aacOutputFormat = encoder.getOutputFormat();
                    } else if (outIdx >= 0) {
                        ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        if (outBuf != null && info.size > 0 && !isConfig) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            byte[] packet = new byte[info.size];
                            outBuf.get(packet);
                            long ptsUs = info.presentationTimeUs;
                            if (ptsUs <= lastOutPtsUs) {
                                ptsUs = lastOutPtsUs + 1L;
                            }
                            lastOutPtsUs = ptsUs;
                            outPayloads.add(packet);
                            outPtsUs.add(Long.valueOf(ptsUs));
                        }
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true;
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        if (outputEos) {
                            break;
                        }
                    } else {
                        break;
                    }
                }
            }

            if (!outputEos || aacOutputFormat == null || outPayloads.isEmpty()) {
                logW("encodePcm16ToAac incomplete for " + debugName
                    + " (eos=" + outputEos + ", pkts=" + outPayloads.size() + ")", null);
                return null;
            }
            logI("Transcoded lpcm (" + sampleRate + "Hz " + channelCount + "ch, " + totalFramesFed
                + " frames) -> AAC (" + outPayloads.size() + " packets) for " + debugName);
            return aacOutputFormat;
        } catch (Throwable t) {
            logW("encodePcm16ToAac failed for " + debugName, t);
            return null;
        } finally {
            if (encoder != null) {
                try {
                    encoder.stop();
                } catch (Throwable ignored) {}
                try {
                    encoder.release();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static MediaFormat encodeRawAudioToAac(
        File vidFile,
        int audioTrackIdx,
        MediaFormat audioFmt,
        List<byte[]> outPayloads,
        List<Long> outPtsUs
    ) {
        int sampleRate = audioFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ? audioFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 48000;
        int channelCount = audioFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ? audioFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
        int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;
        if (audioFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            pcmEncoding = audioFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
        }
        if (pcmEncoding != AudioFormat.ENCODING_PCM_16BIT) {
            logW("Unsupported PCM encoding=" + pcmEncoding + " in " + vidFile.getName(), null);
            return null;
        }
        int frameBytes = channelCount * 2;
        if (frameBytes <= 0 || sampleRate <= 0) {
            return null;
        }

        MediaExtractor audioExtractor = new MediaExtractor();
        MediaCodec encoder = null;
        try {
            try (FileInputStream fis = new FileInputStream(vidFile)) {
                audioExtractor.setDataSource(fis.getFD());
            }
            audioExtractor.selectTrack(audioTrackIdx);

            MediaFormat encFmt = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount);
            encFmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE, channelCount == 1 ? 96000 : 128000);
            encFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 262144);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            ByteBuffer pcmBuf = ByteBuffer.allocate(512 * 1024);
            byte[] pcmBytes = null;
            int pcmOffset = 0;
            int pcmRemaining = 0;
            boolean extractorDone = false;
            boolean inputEosQueued = false;
            boolean outputEos = false;
            long baseAudioPtsUs = -1L;
            long totalFramesFed = 0L;
            long lastOutPtsUs = -1L;
            MediaFormat aacOutputFormat = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadlineNs = System.nanoTime() + 10_000_000_000L;

            while (!outputEos && System.nanoTime() < deadlineNs) {
                if (!inputEosQueued) {
                    if (pcmRemaining == 0 && !extractorDone) {
                        pcmBuf.clear();
                        int sampleSize = audioExtractor.readSampleData(pcmBuf, 0);
                        if (sampleSize < 0) {
                            extractorDone = true;
                        } else if (sampleSize > 0) {
                            if (baseAudioPtsUs < 0L) {
                                long t = audioExtractor.getSampleTime();
                                baseAudioPtsUs = (t >= 0L) ? t : 0L;
                            }
                            if (pcmBytes == null || pcmBytes.length < sampleSize) {
                                pcmBytes = new byte[sampleSize];
                            }
                            pcmBuf.position(0);
                            pcmBuf.get(pcmBytes, 0, sampleSize);
                            pcmOffset = 0;
                            pcmRemaining = sampleSize - (sampleSize % frameBytes);
                            audioExtractor.advance();
                        } else {
                            audioExtractor.advance();
                        }
                    }

                    int inIdx = encoder.dequeueInputBuffer(10000L);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                        if (inBuf == null) {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0);
                        } else if (pcmRemaining > 0) {
                            inBuf.clear();
                            int maxCopy = Math.min(pcmRemaining, inBuf.remaining());
                            maxCopy -= (maxCopy % frameBytes);
                            if (maxCopy > 0) {
                                long ptsUs = baseAudioPtsUs + (totalFramesFed * 1_000_000L) / sampleRate;
                                inBuf.put(pcmBytes, pcmOffset, maxCopy);
                                pcmOffset += maxCopy;
                                pcmRemaining -= maxCopy;
                                totalFramesFed += (maxCopy / frameBytes);
                                encoder.queueInputBuffer(inIdx, 0, maxCopy, ptsUs, 0);
                            } else {
                                encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0);
                            }
                        } else if (extractorDone) {
                            long eosPtsUs = (baseAudioPtsUs >= 0L ? baseAudioPtsUs : 0L)
                                + (totalFramesFed * 1_000_000L) / sampleRate;
                            encoder.queueInputBuffer(inIdx, 0, 0, eosPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEosQueued = true;
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0);
                        }
                    }
                }

                // Drain all currently available encoder outputs
                while (true) {
                    int outIdx = encoder.dequeueOutputBuffer(info, inputEosQueued ? 10000L : 0L);
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        aacOutputFormat = encoder.getOutputFormat();
                    } else if (outIdx >= 0) {
                        ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                        boolean isConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        if (outBuf != null && info.size > 0 && !isConfig) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            byte[] packet = new byte[info.size];
                            outBuf.get(packet);
                            long ptsUs = info.presentationTimeUs;
                            if (ptsUs <= lastOutPtsUs) {
                                ptsUs = lastOutPtsUs + 1L;
                            }
                            lastOutPtsUs = ptsUs;
                            outPayloads.add(packet);
                            outPtsUs.add(Long.valueOf(ptsUs));
                        }
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true;
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        if (outputEos) {
                            break;
                        }
                    } else {
                        break;
                    }
                }
            }

            if (!outputEos) {
                logW("encodeRawAudioToAac timed out for " + vidFile.getName(), null);
                return null;
            }
            if (aacOutputFormat == null || outPayloads.isEmpty()) {
                logW("encodeRawAudioToAac produced no packets for " + vidFile.getName(), null);
                return null;
            }
            logI("Transcoded lpcm (" + sampleRate + "Hz " + channelCount + "ch, " + totalFramesFed
                + " frames) -> AAC (" + outPayloads.size() + " packets) for " + vidFile.getName());
            return aacOutputFormat;
        } catch (Throwable t) {
            logW("encodeRawAudioToAac failed for " + vidFile.getName(), t);
            return null;
        } finally {
            if (encoder != null) {
                try {
                    encoder.stop();
                } catch (Throwable ignored) {}
                try {
                    encoder.release();
                } catch (Throwable ignored) {}
            }
            try {
                audioExtractor.release();
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Remuxes an Apple QuickTime .mov (or .mp4) into a clean MPEG-4 (video/mp4) container in-place,
     * losslessly copying the H.264/HEVC video track, dropping Apple mebx/meta tracks, and
     * transcoding lpcm (audio/raw) to AAC (mp4a-latm) when needed.
     */
    public static RemuxResult remuxLivePhotoVideoToMp4InPlace(File vidFile) {
        if (vidFile == null || !vidFile.isFile()) {
            return new RemuxResult(false, -1L);
        }

        int videoTrackIdx = -1;
        int audioTrackIdx = -1;
        MediaFormat videoFmt = null;
        MediaFormat audioFmt = null;
        String audioMime = null;
        int rotation = 0;
        long durationUs = -1L;
        int maxInputSize = 2 * 1024 * 1024;

        MediaExtractor probe = new MediaExtractor();
        try {
            try (FileInputStream fis = new FileInputStream(vidFile)) {
                probe.setDataSource(fis.getFD());
            }
            int trackCount = probe.getTrackCount();
            for (int i = 0; i < trackCount; i++) {
                MediaFormat fmt = probe.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime == null) {
                    continue;
                }
                if (videoTrackIdx < 0 && mime.startsWith("video/")) {
                    videoTrackIdx = i;
                    videoFmt = fmt;
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = fmt.getInteger(MediaFormat.KEY_ROTATION);
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = fmt.getLong(MediaFormat.KEY_DURATION);
                    }
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        int sz = fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
                        if (sz > maxInputSize) {
                            maxInputSize = sz;
                        }
                    }
                } else if (audioTrackIdx < 0 && mime.startsWith("audio/")) {
                    audioTrackIdx = i;
                    audioFmt = fmt;
                    audioMime = mime;
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        int sz = fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
                        if (sz > maxInputSize) {
                            maxInputSize = sz;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            logW("remuxLivePhotoVideoToMp4InPlace probe failed for " + vidFile.getName(), t);
            return new RemuxResult(false, -1L);
        } finally {
            try {
                probe.release();
            } catch (Throwable ignored) {}
        }

        if (videoTrackIdx < 0 || videoFmt == null) {
            return new RemuxResult(false, -1L);
        }

        // Handle lpcm -> AAC transcode before opening MediaMuxer so we have csd-0 ready
        List<byte[]> aacPayloads = new ArrayList<byte[]>();
        List<Long> aacPtsUs = new ArrayList<Long>();
        MediaFormat aacOutputFormat = null;
        boolean passthroughAudio = false;
        if (audioTrackIdx >= 0 && audioFmt != null) {
            if ("audio/raw".equals(audioMime)) {
                aacOutputFormat = encodeRawAudioToAac(vidFile, audioTrackIdx, audioFmt, aacPayloads, aacPtsUs);
            } else {
                passthroughAudio = true;
            }
        } else {
            // Android Stagefright MPEG4Extractor silently ignores Apple QuickTime lpcm V2 tracks.
            QuickTimePcmTrack qtPcm = extractQuickTimeLpcmTrack(vidFile);
            if (qtPcm != null) {
                aacOutputFormat = encodePcm16ToAac(
                    qtPcm.pcm16le, qtPcm.sampleRate, qtPcm.channelCount,
                    qtPcm.baseAudioPtsUs, vidFile.getName(), aacPayloads, aacPtsUs);
            }
        }

        File cleanFile;
        try {
            cleanFile = createTempSiblingOrCache(vidFile, ".clean.mp4");
        } catch (Throwable t) {
            logW("remuxLivePhotoVideoToMp4InPlace: cannot create temp file for " + vidFile.getName(), t);
            return new RemuxResult(false, durationUs);
        }
        MediaExtractor extractor = new MediaExtractor();
        FileOutputStream muxOut = null;
        MediaMuxer muxer = null;
        boolean started = false;
        long videoSamples = 0L;
        long audioSamples = 0L;
        long maxVideoPtsUs = -1L;

        try {
            try (FileInputStream fis = new FileInputStream(vidFile)) {
                extractor.setDataSource(fis.getFD());
            }
            muxOut = new FileOutputStream(cleanFile);
            muxer = new MediaMuxer(muxOut.getFD(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int dstVideoTrack = muxer.addTrack(videoFmt);
            extractor.selectTrack(videoTrackIdx);

            int dstAudioTrack = -1;
            int srcPassthroughAudioTrack = -1;
            if (aacOutputFormat != null && !aacPayloads.isEmpty()) {
                try {
                    dstAudioTrack = muxer.addTrack(aacOutputFormat);
                } catch (Throwable t) {
                    logW("Failed to add transcoded AAC track for " + vidFile.getName(), t);
                }
            } else if (passthroughAudio && audioFmt != null) {
                try {
                    dstAudioTrack = muxer.addTrack(audioFmt);
                    srcPassthroughAudioTrack = audioTrackIdx;
                    extractor.selectTrack(audioTrackIdx);
                } catch (Throwable t) {
                    logW("Skipping incompatible audio track (" + audioMime + ") in " + vidFile.getName(), t);
                }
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
                if (pts >= 0L) {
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
                    if (srcTrack == videoTrackIdx) {
                        muxer.writeSampleData(dstVideoTrack, buf, info);
                        videoSamples++;
                        if (pts > maxVideoPtsUs) {
                            maxVideoPtsUs = pts;
                        }
                    } else if (srcTrack == srcPassthroughAudioTrack && dstAudioTrack >= 0) {
                        muxer.writeSampleData(dstAudioTrack, buf, info);
                        audioSamples++;
                    }
                }
                extractor.advance();
            }

            if (dstAudioTrack >= 0 && srcPassthroughAudioTrack < 0 && !aacPayloads.isEmpty()) {
                for (int i = 0; i < aacPayloads.size(); i++) {
                    byte[] pkt = aacPayloads.get(i);
                    ByteBuffer aBuf = ByteBuffer.wrap(pkt);
                    info.offset = 0;
                    info.size = pkt.length;
                    info.presentationTimeUs = aacPtsUs.get(i).longValue();
                    info.flags = 0;
                    muxer.writeSampleData(dstAudioTrack, aBuf, info);
                    audioSamples++;
                }
            }

            muxer.stop();
            started = false;
            muxer.release();
            muxer = null;

            long finalDurUs = durationUs > 0L ? Math.max(durationUs, maxVideoPtsUs) : maxVideoPtsUs;
            if (cleanFile.exists() && cleanFile.length() > 1024L && videoSamples > 0L) {
                long oldLen = vidFile.length();
                if (!replaceFileInPlace(cleanFile, vidFile)) {
                    return new RemuxResult(false, finalDurUs);
                }
                logI("Remuxed LivePhoto video to MP4 in-place: " + vidFile.getName()
                    + " " + oldLen + "B -> " + vidFile.length() + "B (vSamples=" + videoSamples
                    + ", aSamples=" + audioSamples + ", durUs=" + finalDurUs + ", rot=" + rotation + ")");
                return new RemuxResult(true, finalDurUs);
            }
            logW("Remuxed MP4 invalid (vSamples=" + videoSamples + ", size=" + cleanFile.length() + ")", null);
            cleanFile.delete();
            return new RemuxResult(false, durationUs);
        } catch (Throwable t) {
            logW("remuxLivePhotoVideoToMp4InPlace failed for " + vidFile.getName(), t);
            cleanFile.delete();
            return new RemuxResult(false, durationUs);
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
            if (muxOut != null) {
                try {
                    muxOut.close();
                } catch (Throwable ignored) {}
            }
        }
    }

    public static long clampPresentationTimestampUs(Long pts, long durUs) {
        if (durUs > 0L) {
            long minValid = 50_000L;
            long maxValid = durUs - 50_000L;
            if (pts == null || pts.longValue() < minValid || pts.longValue() >= maxValid) {
                return durUs / 2L;
            }
            return pts.longValue();
        }
        return (pts != null && pts.longValue() >= 0L) ? pts.longValue() : 0L;
    }

    public static byte[] patchMotionPhotoXmpMime(byte[] xmpBytes, boolean isMp4) {
        if (!isMp4 || xmpBytes == null || xmpBytes.length == 0) {
            return xmpBytes;
        }
        String xml = new String(xmpBytes, StandardCharsets.UTF_8);
        String patched = xml.replace("Item:Mime=\"video/quicktime\"", "Item:Mime=\"video/mp4\"");
        if (!patched.equals(xml)) {
            return patched.getBytes(StandardCharsets.UTF_8);
        }
        return xmpBytes;
    }

    private static long findEmbeddedVideoOffset(RandomAccessFile raf, long fileLen) throws IOException {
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
            long bufStart = filePos - carry;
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
                        long absPos = bufStart + boxIdx;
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

    private static byte[] buildMotionPhotoXmp(long videoLen, String videoMime, long ptsUs) {
        String xml = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.0-jc003\">\n"
            + "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
            + "    <rdf:Description rdf:about=\"\"\n"
            + "        xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\"\n"
            + "        xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n"
            + "        xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"\n"
            + "        GCamera:MotionPhoto=\"1\"\n"
            + "        GCamera:MotionPhotoVersion=\"1\"\n"
            + "        GCamera:MotionPhotoCreator=\"com.google.android.mosey\"\n"
            + "        GCamera:MotionPhotoPresentationTimestampUs=\"" + ptsUs + "\">\n"
            + "      <Container:Directory>\n"
            + "        <rdf:Seq>\n"
            + "          <rdf:li rdf:parseType=\"Resource\">\n"
            + "            <Container:Item\n"
            + "                Item:Mime=\"image/jpeg\"\n"
            + "                Item:Semantic=\"Primary\"\n"
            + "                Item:Length=\"0\"\n"
            + "                Item:Padding=\"0\"/>\n"
            + "          </rdf:li>\n"
            + "          <rdf:li rdf:parseType=\"Resource\">\n"
            + "            <Container:Item\n"
            + "                Item:Mime=\"" + videoMime + "\"\n"
            + "                Item:Semantic=\"MotionPhoto\"\n"
            + "                Item:Length=\"" + videoLen + "\"\n"
            + "                Item:Padding=\"0\"/>\n"
            + "          </rdf:li>\n"
            + "        </rdf:Seq>\n"
            + "      </Container:Directory>\n"
            + "    </rdf:Description>\n"
            + "  </rdf:RDF>\n"
            + "</x:xmpmeta>\n";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    private static int findApp1InsertOffset(byte[] jpeg) {
        if (jpeg.length < 4 || (jpeg[0] & 0xff) != 0xff || (jpeg[1] & 0xff) != 0xd8) {
            return -1;
        }
        int pos = 2;
        int lastExifEnd = -1;
        int lastApp1End = -1;
        while (pos + 2 <= jpeg.length) {
            if ((jpeg[pos] & 0xff) != 0xff) {
                break;
            }
            while (pos < jpeg.length && (jpeg[pos] & 0xff) == 0xff) {
                pos++;
            }
            if (pos >= jpeg.length) {
                break;
            }
            int m = jpeg[pos] & 0xff;
            pos++;
            if (m == 0xda || m == 0xd9) {
                break;
            }
            if (m == 0x01 || (m >= 0xd0 && m <= 0xd7)) {
                continue;
            }
            if (pos + 2 > jpeg.length) {
                break;
            }
            int segLen = ((jpeg[pos] & 0xff) << 8) | (jpeg[pos + 1] & 0xff);
            if (segLen < 2 || pos + segLen > jpeg.length) {
                break;
            }
            int segEnd = pos + segLen;
            if (m == 0xe1) {
                lastApp1End = segEnd;
                if (segLen - 2 >= EXIF_HEADER.length) {
                    boolean isExif = true;
                    for (int i = 0; i < EXIF_HEADER.length; i++) {
                        if (jpeg[pos + 2 + i] != EXIF_HEADER[i]) {
                            isExif = false;
                            break;
                        }
                    }
                    if (isExif) {
                        lastExifEnd = segEnd;
                    }
                }
            }
            pos = segEnd;
        }
        if (lastExifEnd > 0) {
            return lastExifEnd;
        }
        if (lastApp1End > 0) {
            return lastApp1End;
        }
        return 2;
    }

    private static byte[] readAllBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length())) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    public static boolean repairExistingMpJpg(File inFile, File outFile) {
        if (inFile == null || !inFile.isFile() || outFile == null) {
            return false;
        }
        File parent = outFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        long stamp = System.nanoTime();
        File tmpImg = new File(parent, ".repair_" + stamp + ".jpg");
        File tmpVid = new File(parent, ".repair_" + stamp + ".mov");
        File tmpOut = new File(parent, ".repair_" + stamp + ".out.jpg");
        try {
            long videoOffset;
            long fileLen;
            try (RandomAccessFile raf = new RandomAccessFile(inFile, "r")) {
                fileLen = raf.length();
                videoOffset = findEmbeddedVideoOffset(raf, fileLen);
                if (videoOffset <= 0L) {
                    System.err.println("REPAIR FAIL: no embedded ftyp video found in " + inFile.getName());
                    return false;
                }
                byte[] copyBuf = new byte[65536];
                raf.seek(0L);
                try (FileOutputStream fos = new FileOutputStream(tmpImg)) {
                    long rem = videoOffset;
                    while (rem > 0L) {
                        int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, rem));
                        if (n <= 0) break;
                        fos.write(copyBuf, 0, n);
                        rem -= n;
                    }
                }
                raf.seek(videoOffset);
                try (FileOutputStream fos = new FileOutputStream(tmpVid)) {
                    long rem = fileLen - videoOffset;
                    while (rem > 0L) {
                        int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, rem));
                        if (n <= 0) break;
                        fos.write(copyBuf, 0, n);
                        rem -= n;
                    }
                }
            }

            stripJpegXmpInPlace(tmpImg);
            RemuxResult res = remuxLivePhotoVideoToMp4InPlace(tmpVid);
            String videoMime = res.remuxedMp4 ? "video/mp4" : "video/quicktime";
            long ptsUs = clampPresentationTimestampUs(null, res.durationUs);

            byte[] jpgBytes = readAllBytes(tmpImg);
            int insertPos = findApp1InsertOffset(jpgBytes);
            if (insertPos < 0) {
                System.err.println("REPAIR FAIL: invalid JPEG header in " + inFile.getName());
                return false;
            }
            byte[] xmpBody = buildMotionPhotoXmp(tmpVid.length(), videoMime, ptsUs);
            int xmpSegLen = 2 + XMP_HEADER.length + xmpBody.length;

            try (DataOutputStream dos = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(tmpOut)))) {
                dos.write(jpgBytes, 0, insertPos);
                dos.writeShort(0xffe1);
                dos.writeShort(xmpSegLen);
                dos.write(XMP_HEADER);
                dos.write(xmpBody);
                dos.write(jpgBytes, insertPos, jpgBytes.length - insertPos);
                try (FileInputStream vidIn = new FileInputStream(tmpVid)) {
                    byte[] copyBuf = new byte[65536];
                    int n;
                    while ((n = vidIn.read(copyBuf)) >= 0) {
                        dos.write(copyBuf, 0, n);
                    }
                }
                dos.flush();
            }

            if (!tmpOut.renameTo(outFile)) {
                if (outFile.exists()) {
                    outFile.delete();
                }
                if (!tmpOut.renameTo(outFile)) {
                    System.err.println("REPAIR FAIL: cannot move output to " + outFile.getAbsolutePath());
                    return false;
                }
            }
            System.out.println("REPAIR OK: " + inFile.getName() + " (" + fileLen + "B) -> "
                + outFile.getName() + " (" + outFile.length() + "B), mime=" + videoMime
                + ", remuxed=" + res.remuxedMp4 + ", vidLen=" + tmpVid.length()
                + ", durUs=" + res.durationUs + ", ptsUs=" + ptsUs);
            return true;
        } catch (Throwable t) {
            System.err.println("REPAIR ERROR for " + inFile.getName() + ": " + t);
            t.printStackTrace(System.err);
            return false;
        } finally {
            tmpImg.delete();
            tmpVid.delete();
            tmpOut.delete();
        }
    }

    public static boolean verifyMpJpg(File file) {
        if (file == null || !file.isFile()) {
            System.err.println("VERIFY FAIL: missing file " + file);
            return false;
        }
        int xmpCount = 0;
        String xmpText = null;
        long fileLen = file.length();
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            int soi0 = raf.read();
            int soi1 = raf.read();
            if (soi0 != 0xff || soi1 != 0xd8) {
                System.err.println("VERIFY FAIL: not a JPEG: " + file.getName());
                return false;
            }
            while (true) {
                int b = raf.read();
                if (b < 0 || b != 0xff) break;
                int m = raf.read();
                while (m == 0xff) m = raf.read();
                if (m < 0 || m == 0xda || m == 0xd9) break;
                if (m == 0x01 || (m >= 0xd0 && m <= 0xd7)) continue;
                int hi = raf.read();
                int lo = raf.read();
                if (hi < 0 || lo < 0) break;
                int segLen = (hi << 8) | lo;
                if (segLen < 2) break;
                byte[] seg = new byte[segLen - 2];
                raf.readFully(seg);
                if (m == 0xe1 && (startsWith(seg, XMP_HEADER) || startsWith(seg, XMP_EXT_HEADER))) {
                    xmpCount++;
                    if (startsWith(seg, XMP_HEADER)) {
                        xmpText = new String(seg, XMP_HEADER.length,
                            seg.length - XMP_HEADER.length, StandardCharsets.UTF_8);
                    }
                }
            }

            if (xmpCount != 1 || xmpText == null) {
                System.err.println("VERIFY FAIL: " + file.getName() + " xmpCount=" + xmpCount + " (expected 1)");
                return false;
            }
            if (!xmpText.contains("GCamera:MotionPhoto=\"1\"")) {
                System.err.println("VERIFY FAIL: missing GCamera:MotionPhoto=\"1\" in " + file.getName());
                return false;
            }
            long itemLen = -1L;
            String videoMime = null;
            Matcher itemMatcher = XMP_ITEM_PATTERN.matcher(xmpText);
            while (itemMatcher.find()) {
                String tag = itemMatcher.group();
                if (tag.contains("Semantic=\"MotionPhoto\"")) {
                    Matcher lm = XMP_LEN_PATTERN.matcher(tag);
                    if (lm.find()) itemLen = Long.parseLong(lm.group(1));
                    Matcher mm = XMP_MIME_PATTERN.matcher(tag);
                    if (mm.find()) videoMime = mm.group(1);
                }
            }
            if (!"video/mp4".equals(videoMime)) {
                System.err.println("VERIFY FAIL: unexpected videoMime=" + videoMime + " in " + file.getName());
                return false;
            }
            long ptsUs = -1L;
            Matcher pm = XMP_PTS_PATTERN.matcher(xmpText);
            if (pm.find()) ptsUs = Long.parseLong(pm.group(1));

            long ftypOffset = fileLen - itemLen;
            if (itemLen <= 0L || ftypOffset <= 16L || ftypOffset + 12L > fileLen) {
                System.err.println("VERIFY FAIL: invalid itemLen=" + itemLen + " fileLen=" + fileLen);
                return false;
            }
            raf.seek(ftypOffset);
            byte[] hdr = new byte[12];
            raf.readFully(hdr);
            boolean isFtyp = hdr[4] == 'f' && hdr[5] == 't' && hdr[6] == 'y' && hdr[7] == 'p';
            if (!isFtyp) {
                System.err.println("VERIFY FAIL: no ftyp at offset=" + ftypOffset + " in " + file.getName());
                return false;
            }
            String brand = new String(hdr, 8, 4, StandardCharsets.ISO_8859_1);

            File tmpMp4 = new File(file.getAbsoluteFile().getParentFile(),
                ".verify_" + System.nanoTime() + ".mp4");
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                raf.seek(ftypOffset);
                try (FileOutputStream fos = new FileOutputStream(tmpMp4)) {
                    byte[] copyBuf = new byte[65536];
                    long rem = itemLen;
                    while (rem > 0L) {
                        int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, rem));
                        if (n <= 0) break;
                        fos.write(copyBuf, 0, n);
                        rem -= n;
                    }
                }
                mmr.setDataSource(tmpMp4.getAbsolutePath());
                String w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                String rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                String hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
                String mime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
                long durMs = dur != null ? Long.parseLong(dur) : -1L;
                boolean ptsOk = durMs > 0L && ptsUs >= 0L && ptsUs < durMs * 1000L;
                System.out.println("VERIFY " + (ptsOk ? "OK" : "FAIL") + ": " + file.getName()
                    + " xmpCount=" + xmpCount + " mime=" + videoMime + " brand=" + brand
                    + " ftypOffset=" + ftypOffset + " itemLen=" + itemLen
                    + " ptsUs=" + ptsUs + " w=" + w + " h=" + h + " durMs=" + dur
                    + " rot=" + rot + " hasAudio=" + hasAudio + " mmrMime=" + mime);
                return ptsOk;
            } finally {
                try {
                    mmr.release();
                } catch (Throwable ignored) {}
                tmpMp4.delete();
            }
        } catch (Throwable t) {
            System.err.println("VERIFY ERROR for " + file.getName() + ": " + t);
            t.printStackTrace(System.err);
            return false;
        }
    }

    public static void main(String[] args) {
        if (args.length == 2 && "--verify".equals(args[0])) {
            boolean ok = verifyMpJpg(new File(args[1]));
            System.exit(ok ? 0 : 1);
        } else if (args.length == 3 && "--repair".equals(args[0])) {
            boolean ok = repairExistingMpJpg(new File(args[1]), new File(args[2]));
            System.exit(ok ? 0 : 1);
        } else {
            System.err.println("Usage: LivePhotoRepair --repair <in.MP.JPG> <out.MP.JPG> | --verify <file.MP.JPG>");
            System.exit(2);
        }
    }
}
