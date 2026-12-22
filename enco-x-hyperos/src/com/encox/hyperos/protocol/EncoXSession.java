package com.encox.hyperos.protocol;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import com.encox.hyperos.ipc.EncoXContract;
import com.encox.hyperos.ipc.EncoXState;
import de.robv.android.xposed.XposedBridge;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Manages the RFCOMM OPO v1 session for OPPO Enco X (061410).
 * Verified hardware protocol behavior:
 * - Uses 0x0201 single-code subscription (01, 02, 03 intersected with 0x8200); 0x0205 is unsupported.
 * - No periodic polling after handshake; 0x0204 pushes battery/wear/ANC autonomously so ACL stays in sniff mode.
 * - Pushes (0x0204) arrive with seq=00; 0x8401 gesture ack also returns seq=00.
 * - ANC bitmasks (0x010C / 0x0404): 0x01=Off, 0x02=Transparency, 0x04=Weak, 0x08=Strong; 0x0E=not in ear.
 * - Hold cycle uses shared 0x010C 02 01 / 0x0404 02 01 <mask>.
 * - EQ uses 0x010F / 0x0406 with presets 0, 1, 2.
 * - Features via 0x010D / 0x0403: 04=wear detection, 18=Hi-Res (toggling 18 restarts link ~4s).
 * - Gestures via 0x0108 / 0x0401: 10 entries (L/R x act 02,03,04,05,06).
 * - Find buds via 0x0400 <01|00> (rings both buds).
 */
public final class EncoXSession {
    private static final String TAG = "[EncoX-Proto] ";
    private static final UUID UUID_079A = UUID.fromString(EncoXContract.TARGET_UUID_STR);
    private static final long CONNECT_WATCHDOG_MS = 10000L;
    private static final long REPLY_TIMEOUT_MS = 1500L;
    private static final int[] DESIRED_PUSH_CODES = new int[]{0x01, 0x02, 0x03};

    public interface Listener {
        void onStateChanged(EncoXState state);
        void onError(String address, String cmd, int errorCode);
        void onDisconnected(String address, boolean caseClosed, boolean expectedRestart);
        void onNotTargetModel(String address, String productId);
    }

    private static final class PendingReply {
        final int expectedCmd;
        final int expectedSeq;
        OpoWire.OpoFrame reply;
        boolean done;

        PendingReply(int expectedCmd, int expectedSeq) {
            this.expectedCmd = expectedCmd & 0xFFFF;
            this.expectedSeq = expectedSeq & 0xFF;
        }
    }

    private final BluetoothDevice device;
    private final Listener listener;
    private final EncoXState state = new EncoXState();
    private final Object stateLock = new Object();
    private final Object pendingLock = new Object();
    private final Object writeLock = new Object();

    private final ExecutorService cmdExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "EncoX-Cmd");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService timerExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "EncoX-Timer");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean closed = false;
    private volatile boolean caseClosedHint = false;
    private volatile boolean expectedRestartHint = false;
    private volatile BluetoothSocket socket;
    private volatile OutputStream outStream;
    private PendingReply pending;
    private int nextSeq = 1;

    public EncoXSession(BluetoothDevice device, String deviceName, boolean a2dpConnected, Listener listener) {
        this.device = device;
        this.listener = listener;
        synchronized (stateLock) {
            state.address = device.getAddress();
            state.name = (deviceName != null && !deviceName.isEmpty()) ? deviceName : "OPPO Enco X";
            state.a2dpConnected = a2dpConnected;
            state.connected = false;
            state.timestampMs = System.currentTimeMillis();
        }
    }

    public String getAddress() {
        return device.getAddress();
    }

    public boolean isExpectedRestart() {
        return expectedRestartHint;
    }

    public EncoXState getStateSnapshot() {
        synchronized (stateLock) {
            return state.copy();
        }
    }

    public void setA2dpConnected(boolean a2dpConnected) {
        synchronized (stateLock) {
            state.a2dpConnected = a2dpConnected;
            state.timestampMs = System.currentTimeMillis();
        }
    }

    public void start() {
        Thread io = new Thread(this::runSession, "EncoX-IO-" + device.getAddress());
        io.setDaemon(true);
        io.start();
    }

    public void close() {
        closed = true;
        closeSocketQuietly(socket);
        cmdExec.shutdownNow();
        timerExec.shutdownNow();
    }

    private void runSession() {
        BluetoothSocket sock = null;
        try {
            sock = connectRfcomm();
            if (sock == null || closed) {
                closeSocketQuietly(sock);
                if (!closed && listener != null) {
                    listener.onDisconnected(device.getAddress(), caseClosedHint, expectedRestartHint);
                }
                return;
            }
            this.socket = sock;
            this.outStream = sock.getOutputStream();
            final InputStream in = sock.getInputStream();

            cmdExec.submit(this::performHandshakeAndInitialSync);
            readLoop(in);
        } catch (Throwable t) {
            if (!closed) {
                XposedBridge.log(TAG + "Session error for " + device.getAddress() + ": " + t.getMessage());
            }
        } finally {
            closeSocketQuietly(sock);
            synchronized (pendingLock) {
                if (pending != null) {
                    pending.done = true;
                    pendingLock.notifyAll();
                }
            }
            synchronized (stateLock) {
                state.connected = false;
                state.findingBuds = false;
                state.timestampMs = System.currentTimeMillis();
            }
            if (!closed && listener != null) {
                listener.onDisconnected(device.getAddress(), caseClosedHint, expectedRestartHint);
            }
        }
    }

    private BluetoothSocket connectRfcomm() {
        BluetoothSocket s = tryConnectUuid(true);
        if (s != null) return s;
        if (closed) return null;
        s = tryConnectUuid(false);
        if (s != null) return s;
        if (closed) return null;
        return tryConnectChannel(15);
    }

    private BluetoothSocket tryConnectUuid(boolean secure) {
        BluetoothSocket s = null;
        ScheduledFuture<?> watchdog = null;
        try {
            s = secure
                    ? device.createRfcommSocketToServiceRecord(UUID_079A)
                    : device.createInsecureRfcommSocketToServiceRecord(UUID_079A);
            final BluetoothSocket target = s;
            watchdog = timerExec.schedule(() -> closeSocketQuietly(target), CONNECT_WATCHDOG_MS, TimeUnit.MILLISECONDS);
            s.connect();
            watchdog.cancel(false);
            XposedBridge.log(TAG + "Connected " + device.getAddress() + " via " + (secure ? "secure" : "insecure") + " 079A");
            return s;
        } catch (Throwable t) {
            if (watchdog != null) watchdog.cancel(false);
            closeSocketQuietly(s);
            return null;
        }
    }

    private BluetoothSocket tryConnectChannel(int channel) {
        BluetoothSocket s = null;
        ScheduledFuture<?> watchdog = null;
        try {
            Method m = BluetoothDevice.class.getMethod("createInsecureRfcommSocket", int.class);
            s = (BluetoothSocket) m.invoke(device, channel);
            final BluetoothSocket target = s;
            watchdog = timerExec.schedule(() -> closeSocketQuietly(target), CONNECT_WATCHDOG_MS, TimeUnit.MILLISECONDS);
            s.connect();
            watchdog.cancel(false);
            XposedBridge.log(TAG + "Connected " + device.getAddress() + " via ch " + channel);
            return s;
        } catch (Throwable t) {
            if (watchdog != null) watchdog.cancel(false);
            closeSocketQuietly(s);
            return null;
        }
    }

    private void readLoop(InputStream in) throws IOException {
        byte[] buf = new byte[4096];
        OpoWire.StreamDecoder decoder = new OpoWire.StreamDecoder();
        while (!closed) {
            int n = in.read(buf);
            if (n <= 0) break;
            List<OpoWire.OpoFrame> frames = decoder.feed(buf, 0, n);
            for (int i = 0; i < frames.size(); i++) {
                handleIncomingFrame(frames.get(i));
            }
        }
    }

    private void handleIncomingFrame(OpoWire.OpoFrame frame) {
        // Check if it resolves the active synchronous request
        if ((frame.cmd & 0x8000) != 0) {
            synchronized (pendingLock) {
                if (pending != null && !pending.done
                        && frame.cmd == pending.expectedCmd
                        && (frame.seq == pending.expectedSeq || frame.seq == 0)) {
                    pending.reply = frame;
                    pending.done = true;
                    pendingLock.notifyAll();
                    return;
                }
            }
        }

        // Async push or bud-initiated request
        if (frame.cmd == 0x0204) {
            handlePush0204(frame.payload);
        } else if (frame.cmd == 0x0503) {
            handleFeaturePush0503(frame.payload);
        } else if (frame.cmd == 0x0504 && frame.payload.length >= 1) {
            synchronized (stateLock) {
                state.eqPreset = frame.payload[0] & 0xFF;
                state.timestampMs = System.currentTimeMillis();
            }
            notifyStateChanged();
        } else if (frame.cmd == 0x0500 || frame.cmd == 0x050C || frame.cmd == 0x051C || frame.cmd == 0x051D) {
            replyBudRequest(frame);
        }
    }

    private void replyBudRequest(final OpoWire.OpoFrame req) {
        cmdExec.submit(() -> {
            try {
                if (req.cmd == 0x0500) {
                    int sec = (int) (System.currentTimeMillis() / 1000L);
                    writeRaw(OpoWire.encodeFrame(0x8500, req.seq, new byte[]{
                            0x00, (byte) sec, (byte) (sec >>> 8), (byte) (sec >>> 16), (byte) (sec >>> 24)
                    }));
                } else if (req.cmd == 0x050C) {
                    writeRaw(OpoWire.encodeFrame(0x850C, req.seq, new byte[]{0x00, 0x01, 0x00}));
                } else if (req.cmd == 0x051C) {
                    writeRaw(OpoWire.encodeFrame(0x851C, req.seq, new byte[]{0x00, 0x00, 0x00}));
                } else if (req.cmd == 0x051D) {
                    writeRaw(OpoWire.encodeFrame(0x851D, req.seq, new byte[]{0x01}));
                }
            } catch (Throwable ignored) {}
        });
    }

    private void performHandshakeAndInitialSync() {
        try {
            Thread.sleep(250);
            if (closed) return;

            sendAndWait(0x0100, nextSeq(), new byte[0]);
            OpoWire.OpoFrame pidFrame = sendAndWait(0x0103, nextSeq(), new byte[0]);
            String pid = parseProductId(pidFrame);
            if (!pid.isEmpty()) {
                synchronized (stateLock) {
                    state.productId = pid;
                }
            }

            boolean nameOk = EncoXContract.isEncoXName(state.name);
            if (!EncoXContract.TARGET_PRODUCT_ID.equals(pid) && !nameOk) {
                XposedBridge.log(TAG + "Device " + device.getAddress() + " is productId=" + pid + ", not 061410; closing.");
                if (listener != null) listener.onNotTargetModel(device.getAddress(), pid);
                close();
                return;
            }

            OpoWire.OpoFrame fwFrame = sendAndWait(0x0105, nextSeq(), new byte[0]);
            parseFirmware(fwFrame);

            OpoWire.OpoFrame colorFrame = sendAndWait(0x010B, nextSeq(), new byte[0]);
            if (colorFrame != null && colorFrame.payload.length >= 2 && colorFrame.payload[0] == 0) {
                synchronized (stateLock) {
                    state.colorId = colorFrame.payload[1] & 0xFF;
                }
            }

            OpoWire.OpoFrame evtFrame = sendAndWait(0x0200, nextSeq(), new byte[0]);
            // OPPO Enco X 061410 subscribes via 0x0201 per event code; keep only needed codes
            // (0x01 battery, 0x02 wear, 0x03 ANC) intersected with what 0x8200 advertises.
            subscribePushCodesLocked(evtFrame);

            pollStatusQueriesLocked();
            clearError();

            synchronized (stateLock) {
                state.connected = true;
                state.timestampMs = System.currentTimeMillis();
            }
            notifyStateChanged();
        } catch (Throwable t) {
            if (!closed) {
                XposedBridge.log(TAG + "Handshake error: " + t.getMessage());
            }
        }
    }

    private void pollStatusQueriesLocked() {
        queryBatteryAndWearLocked();
        OpoWire.OpoFrame anc = sendAndWait(0x010C, nextSeq(), new byte[]{0x01, 0x01});
        parseAncReply(anc);
        OpoWire.OpoFrame hold = sendAndWait(0x010C, nextSeq(), new byte[]{0x02, 0x01});
        parseHoldCycleReply(hold);
        OpoWire.OpoFrame eq = sendAndWait(0x010F, nextSeq(), new byte[0]);
        parseEqReply(eq);
        OpoWire.OpoFrame feat = sendAndWait(0x010D, 0x00, new byte[]{0x02, 0x04, 0x18});
        parseFeaturesReply(feat);
        OpoWire.OpoFrame gest = sendAndWait(0x0108, nextSeq(), new byte[0]);
        parseGesturesReply(gest);
        OpoWire.OpoFrame codec = sendAndWait(0x0114, nextSeq(), new byte[0]);
        if (codec != null && codec.payload.length >= 2 && codec.payload[0] == 0) {
            synchronized (stateLock) {
                state.codec = codec.payload[1] & 0xFF;
            }
        }
    }

    private void queryBatteryAndWearLocked() {
        OpoWire.OpoFrame bat = sendAndWait(0x0106, 0xF0, new byte[0]);
        if (bat != null && bat.payload.length >= 2 && bat.payload[0] == 0) {
            applyBatteryList(bat.payload, 1);
        }
        OpoWire.OpoFrame wear = sendAndWait(0x0109, 0xF2, new byte[0]);
        if (wear != null && wear.payload.length >= 2) {
            int start = (wear.payload[0] == 0) ? 1 : 0;
            applyWearList(wear.payload, start);
        }
    }

    // --- Public Control Methods (async on serialized cmdExec) ---

    public void setAnc(final int mask) {
        if (mask != EncoXContract.ANC_OFF && mask != EncoXContract.ANC_TRANSPARENCY
                && mask != EncoXContract.ANC_WEAK && mask != EncoXContract.ANC_STRONG) {
            return;
        }
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0404, nextSeq(), new byte[]{0x01, 0x01, (byte) mask});
            if (ack == null) {
                emitError(EncoXContract.CMD_SET_ANC, EncoXContract.ERR_DISCONNECTED);
                return;
            }
            int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
            if (status == 0) {
                clearError();
            } else if (status == EncoXContract.ERR_NOT_IN_EAR) {
                emitError(EncoXContract.CMD_SET_ANC, EncoXContract.ERR_NOT_IN_EAR);
            } else {
                emitError(EncoXContract.CMD_SET_ANC, status);
            }
            OpoWire.OpoFrame readback = sendAndWait(0x010C, nextSeq(), new byte[]{0x01, 0x01});
            parseAncReply(readback);
            notifyStateChanged();
        });
    }

    public void setHoldCycle(final int mask) {
        final int clean = mask & EncoXContract.ANC_ALL_MASK;
        if (clean == 0) return;
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0404, nextSeq(), new byte[]{0x02, 0x01, (byte) clean});
            checkAckError(EncoXContract.CMD_SET_HOLD_CYCLE, ack);
            OpoWire.OpoFrame readback = sendAndWait(0x010C, nextSeq(), new byte[]{0x02, 0x01});
            parseHoldCycleReply(readback);
            notifyStateChanged();
        });
    }

    public void setEq(final int preset) {
        if (preset < 0 || preset > 2) return;
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0406, nextSeq(), new byte[]{(byte) preset});
            checkAckError(EncoXContract.CMD_SET_EQ, ack);
            OpoWire.OpoFrame readback = sendAndWait(0x010F, nextSeq(), new byte[0]);
            parseEqReply(readback);
            notifyStateChanged();
        });
    }

    public void setWearDetection(final boolean enabled) {
        setFeatureSwitch(0x04, enabled, EncoXContract.CMD_SET_WEAR_DETECTION);
    }

    public void setHiRes(final boolean enabled) {
        cmdExec.submit(() -> {
            if (closed) return;
            // Toggling 0x18 on Enco X 061410 triggers a ~4s BT link restart on the buds.
            expectedRestartHint = true;
            OpoWire.OpoFrame ack = sendAndWait(0x0403, nextSeq(), new byte[]{0x18, (byte) (enabled ? 1 : 0)});
            if (ack != null) {
                int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
                if (status != 0) {
                    expectedRestartHint = false;
                    emitError(EncoXContract.CMD_SET_HIRES, status);
                    return;
                }
                clearError();
                OpoWire.OpoFrame rb = sendAndWait(0x010D, nextSeq(), new byte[]{0x01, 0x18});
                parseFeaturesReply(rb);
                notifyStateChanged();
            } else {
                clearError();
                // Socket restarted immediately on 18 write; optimistically update until reconnect finishes
                synchronized (stateLock) {
                    state.hiRes = enabled;
                    state.timestampMs = System.currentTimeMillis();
                }
                notifyStateChanged();
            }
        });
    }

    private void setFeatureSwitch(final int featureId, final boolean enabled, final String cmdName) {
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0403, nextSeq(), new byte[]{(byte) featureId, (byte) (enabled ? 1 : 0)});
            checkAckError(cmdName, ack);
            OpoWire.OpoFrame rb = sendAndWait(0x010D, nextSeq(), new byte[]{0x01, (byte) featureId});
            parseFeaturesReply(rb);
            notifyStateChanged();
        });
    }

    public void setGesture(final int side, final int act, final int fn) {
        if ((side != EncoXContract.SIDE_LEFT && side != EncoXContract.SIDE_RIGHT)
                || act < EncoXContract.ACT_DOUBLE || act > EncoXContract.ACT_LONG_HOLD) {
            return;
        }
        cmdExec.submit(() -> {
            if (closed) return;
            byte[] table;
            synchronized (stateLock) {
                table = state.rawGestureTable;
            }
            if (table == null || table.length < 5) {
                OpoWire.OpoFrame gest = sendAndWait(0x0108, nextSeq(), new byte[0]);
                parseGesturesReply(gest);
                synchronized (stateLock) {
                    table = state.rawGestureTable;
                }
            }
            if (table == null || table.length < 5) {
                emitError(EncoXContract.CMD_SET_GESTURE, EncoXContract.ERR_DISCONNECTED);
                return;
            }
            byte[] mod = Arrays.copyOf(table, table.length);
            boolean modified = false;
            for (int i = 1; i + 3 < mod.length; i += 4) {
                int entrySide = mod[i] & 0xFF;
                int entryBtn = mod[i + 1] & 0xFF;
                int entryAct = mod[i + 2] & 0xFF;
                if (entrySide == side && entryBtn == 0x01 && entryAct == act) {
                    mod[i + 3] = (byte) fn;
                    modified = true;
                }
            }
            if (!modified) {
                emitError(EncoXContract.CMD_SET_GESTURE, EncoXContract.ERR_UNSUPPORTED);
                return;
            }
            OpoWire.OpoFrame ack = sendAndWait(0x0401, nextSeq(), mod);
            checkAckError(EncoXContract.CMD_SET_GESTURE, ack);
            OpoWire.OpoFrame rb = sendAndWait(0x0108, nextSeq(), new byte[0]);
            parseGesturesReply(rb);
            notifyStateChanged();
        });
    }

    public void findBuds(final boolean ring) {
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0400, nextSeq(), new byte[]{(byte) (ring ? 1 : 0)});
            if (ack == null) {
                emitError(EncoXContract.CMD_FIND_BUDS, EncoXContract.ERR_DISCONNECTED);
                return;
            }
            int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
            if (status == 0) {
                clearError();
                synchronized (stateLock) {
                    state.findingBuds = ring;
                    state.timestampMs = System.currentTimeMillis();
                }
                notifyStateChanged();
            } else {
                emitError(EncoXContract.CMD_FIND_BUDS, status);
            }
        });
    }

    public void refresh() {
        cmdExec.submit(() -> {
            if (closed) return;
            pollStatusQueriesLocked();
            notifyStateChanged();
        });
    }

    private void subscribePushCodesLocked(OpoWire.OpoFrame evtFrame) {
        boolean hasAdvertised = evtFrame != null
                && evtFrame.payload != null
                && evtFrame.payload.length >= 2
                && evtFrame.payload[0] == 0;
        int advertisedCount = hasAdvertised ? (evtFrame.payload[1] & 0xFF) : 0;
        if (hasAdvertised && (advertisedCount == 0 || 2 + advertisedCount > evtFrame.payload.length)) {
            hasAdvertised = false;
        }
        for (int code : DESIRED_PUSH_CODES) {
            if (closed) return;
            if (hasAdvertised && !containsByte(evtFrame.payload, 2, advertisedCount, code)) {
                continue;
            }
            sendAndWait(0x0201, nextSeq(), new byte[]{(byte) code});
        }
    }

    private static boolean containsByte(byte[] buf, int offset, int length, int target) {
        for (int i = 0; i < length; i++) {
            if ((buf[offset + i] & 0xFF) == target) {
                return true;
            }
        }
        return false;
    }

    // --- Wire Parsing ---

    private void handlePush0204(byte[] pay) {
        if (pay == null || pay.length < 2) return;
        int code = pay[0] & 0xFF;
        boolean changed = false;
        if (code == 0x01) {
            changed = applyBatteryList(pay, 1);
        } else if (code == 0x02) {
            changed = applyWearList(pay, 1);
        } else if (code == 0x03 && pay.length >= 4) {
            int sub1 = pay[1] & 0xFF;
            int sub2 = pay[2] & 0xFF;
            int val = pay[3] & 0xFF;
            if (sub1 == 0x01 && sub2 == 0x01) {
                synchronized (stateLock) {
                    if (state.ancMode != val) {
                        state.ancMode = val;
                        state.timestampMs = System.currentTimeMillis();
                        changed = true;
                    }
                }
            } else if (sub1 == 0x02 && sub2 == 0x01) {
                int masked = val & EncoXContract.ANC_ALL_MASK;
                synchronized (stateLock) {
                    if (state.ancHoldCycleMask != masked) {
                        state.ancHoldCycleMask = masked;
                        state.timestampMs = System.currentTimeMillis();
                        changed = true;
                    }
                }
            }
        }
        if (changed) notifyStateChanged();
    }

    private void handleFeaturePush0503(byte[] pay) {
        if (pay == null || pay.length < 3) return;
        int count = pay[0] & 0xFF;
        boolean changed = false;
        synchronized (stateLock) {
            for (int i = 0; i < count && (1 + i * 2 + 1) < pay.length; i++) {
                int id = pay[1 + i * 2] & 0xFF;
                boolean val = (pay[1 + i * 2 + 1] & 0xFF) != 0;
                if (applyFeaturePairLocked(id, val)) {
                    changed = true;
                }
            }
            if (changed) state.timestampMs = System.currentTimeMillis();
        }
        if (changed) notifyStateChanged();
    }

    private boolean applyBatteryList(byte[] buf, int countIdx) {
        if (buf == null || countIdx >= buf.length) return false;
        int count = buf[countIdx] & 0xFF;
        if (count == 0 || countIdx + 1 + count * 2 > buf.length) return false;
        boolean changed = false;
        synchronized (stateLock) {
            for (int i = 0; i < count; i++) {
                int part = buf[countIdx + 1 + i * 2] & 0xFF;
                int raw = buf[countIdx + 2 + i * 2] & 0xFF;
                int level = raw & 0x7F;
                boolean charging = (raw & 0x80) != 0;
                int normalized = (level > 0 && level <= 100) ? level : -1;
                if (part == 0x01) {
                    if (normalized > 0 && (state.leftBattery != normalized || state.leftCharging != charging)) {
                        state.leftBattery = normalized;
                        state.leftCharging = charging;
                        changed = true;
                    }
                } else if (part == 0x02) {
                    if (normalized > 0 && (state.rightBattery != normalized || state.rightCharging != charging)) {
                        state.rightBattery = normalized;
                        state.rightCharging = charging;
                        changed = true;
                    }
                } else if (part == 0x03) {
                    if (normalized > 0 && (state.caseBattery != normalized || state.caseCharging != charging)) {
                        state.caseBattery = normalized;
                        state.caseCharging = charging;
                        changed = true;
                    }
                }
            }
            if (changed) {
                state.timestampMs = System.currentTimeMillis();
            }
        }
        return changed;
    }

    private boolean applyWearList(byte[] buf, int countIdx) {
        if (buf == null || countIdx >= buf.length) return false;
        int count = buf[countIdx] & 0xFF;
        if (count == 0 || countIdx + 1 + count * 2 > buf.length) return false;
        boolean changed = false;
        synchronized (stateLock) {
            for (int i = 0; i < count; i++) {
                int part = buf[countIdx + 1 + i * 2] & 0xFF;
                int val = buf[countIdx + 2 + i * 2] & 0x07;
                if (part == 0x01 && state.leftWear != val) {
                    state.leftWear = val;
                    changed = true;
                } else if (part == 0x02 && state.rightWear != val) {
                    state.rightWear = val;
                    changed = true;
                } else if (part == 0x03 && state.caseWear != val) {
                    state.caseWear = val;
                    changed = true;
                }
            }
            if (state.leftWear == 0 && state.rightWear == 0 && state.caseWear == 0) {
                caseClosedHint = true;
            } else if (state.leftWear > 0 || state.rightWear > 0 || state.caseWear > 0) {
                caseClosedHint = false;
            }
            if (changed) {
                state.timestampMs = System.currentTimeMillis();
            }
        }
        return changed;
    }

    private String parseProductId(OpoWire.OpoFrame f) {
        if (f == null || f.payload.length < 4 || f.payload[0] != 0) return "";
        return String.format("%02X%02X%02X",
                f.payload[3] & 0xFF, f.payload[2] & 0xFF, f.payload[1] & 0xFF);
    }

    private void parseFirmware(OpoWire.OpoFrame f) {
        if (f == null || f.payload.length < 3 || f.payload[0] != 0) return;
        String text = new String(f.payload, 2, f.payload.length - 2, StandardCharsets.UTF_8);
        String[] parts = text.split(",");
        String vLeft = "";
        String vRight = "";
        String vCase = "";
        for (int i = 0; i + 2 < parts.length; i += 3) {
            String devType = parts[i].trim();
            String verType = parts[i + 1].trim();
            String ver = parts[i + 2].trim();
            if ("2".equals(verType)) {
                if ("1".equals(devType)) vLeft = ver;
                else if ("2".equals(devType)) vRight = ver;
                else if ("3".equals(devType)) vCase = ver;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (!vLeft.isEmpty()) sb.append(vLeft);
        if (!vRight.isEmpty()) {
            if (sb.length() > 0) sb.append('.');
            sb.append(vRight);
        }
        if (!vCase.isEmpty()) {
            if (sb.length() > 0) sb.append('.');
            sb.append(vCase);
        }
        if (sb.length() > 0) {
            synchronized (stateLock) {
                state.firmwareVersion = sb.toString();
            }
        }
    }

    private void parseAncReply(OpoWire.OpoFrame f) {
        if (f != null && f.payload.length >= 4 && f.payload[0] == 0
                && f.payload[1] == 0x01 && f.payload[2] == 0x01) {
            synchronized (stateLock) {
                state.ancMode = f.payload[3] & 0xFF;
                state.timestampMs = System.currentTimeMillis();
            }
        }
    }

    private void parseHoldCycleReply(OpoWire.OpoFrame f) {
        if (f != null && f.payload.length >= 4 && f.payload[0] == 0
                && f.payload[1] == 0x02 && f.payload[2] == 0x01) {
            synchronized (stateLock) {
                state.ancHoldCycleMask = f.payload[3] & EncoXContract.ANC_ALL_MASK;
                state.timestampMs = System.currentTimeMillis();
            }
        }
    }

    private void parseEqReply(OpoWire.OpoFrame f) {
        if (f != null && f.payload.length >= 2 && f.payload[0] == 0) {
            synchronized (stateLock) {
                state.eqPreset = f.payload[1] & 0xFF;
                state.timestampMs = System.currentTimeMillis();
            }
        }
    }

    private void parseFeaturesReply(OpoWire.OpoFrame f) {
        if (f == null || f.payload.length < 2 || f.payload[0] != 0) return;
        int count = f.payload[1] & 0xFF;
        synchronized (stateLock) {
            for (int i = 0; i < count && (2 + i * 2 + 1) < f.payload.length; i++) {
                int id = f.payload[2 + i * 2] & 0xFF;
                boolean val = (f.payload[2 + i * 2 + 1] & 0xFF) != 0;
                applyFeaturePairLocked(id, val);
            }
            state.timestampMs = System.currentTimeMillis();
        }
    }

    private boolean applyFeaturePairLocked(int id, boolean val) {
        if (id == 0x04) {
            if (state.wearDetection == val) return false;
            state.wearDetection = val;
            return true;
        } else if (id == 0x18) {
            if (state.hiRes == val) return false;
            state.hiRes = val;
            return true;
        }
        return false;
    }

    private void parseGesturesReply(OpoWire.OpoFrame f) {
        if (f == null || f.payload.length < 2 || f.payload[0] != 0) return;
        int count = f.payload[1] & 0xFF;
        if (count == 0 || 2 + count * 4 > f.payload.length) return;
        byte[] raw = Arrays.copyOfRange(f.payload, 1, 2 + count * 4);
        synchronized (stateLock) {
            state.rawGestureTable = raw;
            for (int i = 1; i + 3 < raw.length; i += 4) {
                int side = raw[i] & 0xFF;
                int btn = raw[i + 1] & 0xFF;
                int act = raw[i + 2] & 0xFF;
                int fn = raw[i + 3] & 0xFF;
                if (btn == 0x01) {
                    state.setGestureFn(side, act, fn);
                }
            }
            state.timestampMs = System.currentTimeMillis();
        }
    }

    // --- Transport Helpers ---

    private int nextSeq() {
        int s = nextSeq++;
        if (nextSeq > 0xBF) nextSeq = 1;
        return s;
    }

    private OpoWire.OpoFrame sendAndWait(int cmd, int seq, byte[] payload) {
        if (closed) return null;
        PendingReply p = new PendingReply(cmd | 0x8000, seq);
        synchronized (pendingLock) {
            pending = p;
        }
        try {
            writeRaw(OpoWire.encodeFrame(cmd, seq, payload));
            long deadline = System.currentTimeMillis() + REPLY_TIMEOUT_MS;
            synchronized (pendingLock) {
                while (!p.done && !closed) {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0) break;
                    pendingLock.wait(rem);
                }
            }
            return p.reply;
        } catch (Throwable t) {
            return null;
        } finally {
            synchronized (pendingLock) {
                if (pending == p) pending = null;
            }
        }
    }

    private void writeRaw(byte[] bytes) throws IOException {
        OutputStream os = this.outStream;
        if (os == null) throw new IOException("No output stream");
        synchronized (writeLock) {
            os.write(bytes);
            os.flush();
        }
    }

    private void checkAckError(String cmdName, OpoWire.OpoFrame ack) {
        if (ack == null) {
            emitError(cmdName, EncoXContract.ERR_DISCONNECTED);
            return;
        }
        int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
        if (status == 0) {
            clearError();
        } else {
            emitError(cmdName, status);
        }
    }

    private void clearError() {
        synchronized (stateLock) {
            state.lastErrorCode = EncoXContract.ERR_NONE;
            state.lastErrorCommand = "";
            state.lastErrorTimeMs = 0L;
        }
    }

    private void emitError(String cmdName, int errorCode) {
        synchronized (stateLock) {
            state.lastErrorCode = errorCode;
            state.lastErrorCommand = cmdName;
            state.lastErrorTimeMs = System.currentTimeMillis();
        }
        if (listener != null) {
            listener.onError(device.getAddress(), cmdName, errorCode);
        }
    }

    private void notifyStateChanged() {
        if (!closed && listener != null) {
            listener.onStateChanged(getStateSnapshot());
        }
    }

    private static void closeSocketQuietly(BluetoothSocket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }
}
