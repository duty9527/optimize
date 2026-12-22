package com.encox.hyperos.protocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * OPO v1 RFCOMM frame codec (OPPO / OnePlus / realme).
 * Wire format: AA [TotalLen LEB128] [Slice] 00 [Fsn if sliced] [Cmd 2B LE] [Seq] [PayLen 2B LE] [Payload...]
 */
public final class OpoWire {
    private OpoWire() {}

    public static final int FRAME_MAGIC = 0xAA;
    public static final int MAX_FRAME_LEN = 4096;

    public static final class OpoFrame {
        public final int cmd;
        public final int seq;
        public final int slice;
        public final byte[] payload;

        public OpoFrame(int cmd, int seq, int slice, byte[] payload) {
            this.cmd = cmd & 0xFFFF;
            this.seq = seq & 0xFF;
            this.slice = slice & 0xFF;
            this.payload = payload != null ? payload : new byte[0];
        }
    }

    public static byte[] encodeFrame(int cmd, int seq, byte[] payload) {
        int payLen = payload == null ? 0 : payload.length;
        int totalLen = 7 + payLen;
        ByteArrayOutputStream bos = new ByteArrayOutputStream(2 + totalLen);
        bos.write(FRAME_MAGIC);
        int v = totalLen;
        while (true) {
            int b = v & 0x7F;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            bos.write(b);
            if (v == 0) break;
        }
        bos.write(0x00); // slice = 0 (whole message)
        bos.write(0x00);
        bos.write(cmd & 0xFF);
        bos.write((cmd >>> 8) & 0xFF);
        bos.write(seq & 0xFF);
        bos.write(payLen & 0xFF);
        bos.write((payLen >>> 8) & 0xFF);
        if (payLen > 0) {
            bos.write(payload, 0, payLen);
        }
        return bos.toByteArray();
    }

    public static final class StreamDecoder {
        private final ByteArrayOutputStream rxAcc = new ByteArrayOutputStream();
        private final ByteArrayOutputStream sliceAcc = new ByteArrayOutputStream();
        private boolean slicing = false;
        private int expectedFsn = 0;

        public List<OpoFrame> feed(byte[] chunk, int offset, int length) {
            List<OpoFrame> out = new ArrayList<OpoFrame>();
            if (chunk == null || length <= 0) return out;
            rxAcc.write(chunk, offset, length);
            byte[] data = rxAcc.toByteArray();
            int pos = 0;
            while (pos < data.length) {
                if ((data[pos] & 0xFF) != FRAME_MAGIC) {
                    pos++;
                    continue;
                }
                int idx = pos + 1;
                int totalLen = 0;
                int shift = 0;
                boolean lenOk = false;
                while (idx < data.length && shift <= 21) {
                    int b = data[idx++] & 0xFF;
                    totalLen |= (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) {
                        lenOk = true;
                        break;
                    }
                    shift += 7;
                }
                if (!lenOk) {
                    // Need more bytes for LEB128 length (unless malformed > 3 bytes)
                    if (idx - (pos + 1) >= 3) {
                        pos++;
                        continue;
                    }
                    break;
                }
                if (totalLen < 2 || totalLen > MAX_FRAME_LEN) {
                    pos++;
                    continue;
                }
                if (idx + totalLen > data.length) {
                    break;
                }
                byte[] body = Arrays.copyOfRange(data, idx, idx + totalLen);
                pos = idx + totalLen;
                OpoFrame frame = decodeBody(body);
                if (frame != null) {
                    out.add(frame);
                }
            }
            rxAcc.reset();
            if (pos < data.length) {
                rxAcc.write(data, pos, data.length - pos);
            }
            return out;
        }

        private OpoFrame decodeBody(byte[] body) {
            if (body.length < 3) return null;
            int slice = body[0] & 0xFF;
            if (slice == 0x00 || slice == 0x08) {
                slicing = false;
                sliceAcc.reset();
                return parseMessage(slice, body, 2);
            }
            if (slice == 0x01) {
                slicing = true;
                expectedFsn = 1;
                sliceAcc.reset();
                sliceAcc.write(body, 3, body.length - 3);
                return null;
            }
            if (slice == 0x02 && slicing) {
                int fsn = body[2] & 0xFF;
                if (fsn != expectedFsn) {
                    slicing = false;
                    sliceAcc.reset();
                    return null;
                }
                expectedFsn = (expectedFsn + 1) & 0xFF;
                sliceAcc.write(body, 3, body.length - 3);
                return null;
            }
            if (slice == 0x03 && slicing) {
                int fsn = body[2] & 0xFF;
                slicing = false;
                if (fsn != expectedFsn) {
                    sliceAcc.reset();
                    return null;
                }
                sliceAcc.write(body, 3, body.length - 3);
                byte[] joined = sliceAcc.toByteArray();
                sliceAcc.reset();
                return parseMessage(0x03, joined, 0);
            }
            return null;
        }

        private OpoFrame parseMessage(int slice, byte[] buf, int off) {
            if (buf.length - off < 5) return null;
            int cmd = (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
            int seq = buf[off + 2] & 0xFF;
            int payLen = (buf[off + 3] & 0xFF) | ((buf[off + 4] & 0xFF) << 8);
            int payStart = off + 5;
            int avail = Math.max(0, Math.min(payLen, buf.length - payStart));
            byte[] payload = Arrays.copyOfRange(buf, payStart, payStart + avail);
            return new OpoFrame(cmd, seq, slice, payload);
        }
    }

    public static String hex(byte[] b) {
        if (b == null || b.length == 0) return "";
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (int i = 0; i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }
}
