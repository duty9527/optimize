package com.pandaer.hyperos.protocol;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import com.pandaer.hyperos.ipc.PandaerContract;
import com.pandaer.hyperos.ipc.PandaerState;
import de.robv.android.xposed.XposedBridge;
import java.io.ByteArrayOutputStream;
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
 * Manages the RFCOMM OPO v1 session for PANDAER Air Pro 3 (062012, FW 111.111.111).
 * Live-verified hardware protocol:
 * - Autonomous 0x0204 pushes without requiring 0x0205/0x0201 subscription:
 *   01=battery, 02=wearing, 03 01 01=ANC mode, 03 04 01=Smart ANC level, 05=game mode.
 * - ANC bitmasks (0x010C / 0x0404): 0x01=Off, 0x02=Transparency, 0x04=Light, 0x08=Deep,
 *   0x10=Medium, 0x20=Smart; status 0x0E=not in ear.
 * - Hold cycle: shared 0x010C 02 01 / 0x0404 02 01 <mask> (0x01/0x02/0x08).
 * - EQ: 0x010F / 0x0406 presets 0..3; BassWave level: 0x0124 / 0x041B FB 05 <s8> (-5..+5).
 * - Features (0x010D / 0x0403): 04=wear, 06=game mode, 11=dual, 1A=wind noise, 1B=spatial, 1D=BassWave.
 * - Gestures (0x0108 / 0x0401): 11-entry table (L/R x act 01..05 + side 04 act 05=0D).
 *   CRITICAL: 0x0401 writes MUST omit side=0x04 fan-out entries so L/R act=05 are never overwritten!
 * - Find buds: 0x0400 <01|00> (rings both buds).
 */
public final class PandaerSession {
    private static final String TAG = "[Pandaer-Proto] ";
    private static final UUID UUID_079A = UUID.fromString(PandaerContract.TARGET_UUID_STR);
    private static final long CONNECT_WATCHDOG_MS = 10000L;
    private static final long REPLY_TIMEOUT_MS = 1500L;

    public interface Listener {
        void onStateChanged(PandaerState state);
        void onError(String address, String cmd, int errorCode);
        void onDisconnected(String address, boolean caseClosed);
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
    private final PandaerState state = new PandaerState();
    private final Object stateLock = new Object();
    private final Object pendingLock = new Object();
    private final Object writeLock = new Object();

    private final ExecutorService cmdExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Pandaer-Cmd");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService timerExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Pandaer-Timer");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean closed = false;
    private volatile boolean caseClosedHint = false;
    private volatile BluetoothSocket socket;
    private volatile OutputStream outStream;
    private PendingReply pending;
    private int nextSeq = 1;

    public PandaerSession(BluetoothDevice device, String deviceName, boolean a2dpConnected, Listener listener) {
        this.device = device;
        this.listener = listener;
        synchronized (stateLock) {
            state.address = device.getAddress();
            state.name = (deviceName != null && !deviceName.isEmpty())
                    ? deviceName : PandaerContract.DEFAULT_DEVICE_NAME;
            state.a2dpConnected = a2dpConnected;
            state.connected = false;
            state.timestampMs = System.currentTimeMillis();
        }
    }

    public String getAddress() {
        return device.getAddress();
    }

    public PandaerState getStateSnapshot() {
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
        Thread io = new Thread(this::runSession, "Pandaer-IO-" + device.getAddress());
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
                    listener.onDisconnected(device.getAddress(), caseClosedHint);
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
                listener.onDisconnected(device.getAddress(), caseClosedHint);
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

            boolean nameOk = PandaerContract.isPandaerAirPro3Name(state.name);
            if (!PandaerContract.TARGET_PRODUCT_ID.equals(pid) && !nameOk) {
                XposedBridge.log(TAG + "Device " + device.getAddress() + " is productId=" + pid + ", not 062012; closing.");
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
        OpoWire.OpoFrame bass = sendAndWait(0x0124, nextSeq(), new byte[0]);
        parseBassLevelReply(bass);
        OpoWire.OpoFrame feat = sendAndWait(0x010D, 0x00,
                new byte[]{0x06, 0x04, 0x06, 0x11, 0x1A, 0x1B, 0x1D});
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

    // --- Public Control Methods ---

    public void setAnc(final int mask) {
        if (mask != PandaerContract.ANC_OFF
                && mask != PandaerContract.ANC_TRANSPARENCY
                && mask != PandaerContract.ANC_LIGHT
                && mask != PandaerContract.ANC_DEEP
                && mask != PandaerContract.ANC_MEDIUM
                && mask != PandaerContract.ANC_SMART) {
            return;
        }
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0404, nextSeq(), new byte[]{0x01, 0x01, (byte) mask});
            if (ack == null) {
                emitError(PandaerContract.CMD_SET_ANC, PandaerContract.ERR_DISCONNECTED);
                return;
            }
            int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
            if (status == 0) {
                clearError();
            } else if (status == PandaerContract.ERR_NOT_IN_EAR) {
                emitError(PandaerContract.CMD_SET_ANC, PandaerContract.ERR_NOT_IN_EAR);
            } else {
                emitError(PandaerContract.CMD_SET_ANC, status);
            }
            OpoWire.OpoFrame readback = sendAndWait(0x010C, nextSeq(), new byte[]{0x01, 0x01});
            parseAncReply(readback);
            notifyStateChanged();
        });
    }

    public void setHoldCycle(final int mask) {
        final int clean = mask & PandaerContract.ANC_HOLD_VALID_MASK;
        if (Integer.bitCount(clean) < 2) return;
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0404, nextSeq(), new byte[]{0x02, 0x01, (byte) clean});
            checkAckError(PandaerContract.CMD_SET_HOLD_CYCLE, ack);
            OpoWire.OpoFrame readback = sendAndWait(0x010C, nextSeq(), new byte[]{0x02, 0x01});
            parseHoldCycleReply(readback);
            notifyStateChanged();
        });
    }

    public void setEq(final int preset) {
        if (preset < 0 || preset > 3) return;
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0406, nextSeq(), new byte[]{(byte) preset});
            checkAckError(PandaerContract.CMD_SET_EQ, ack);
            OpoWire.OpoFrame readback = sendAndWait(0x010F, nextSeq(), new byte[0]);
            parseEqReply(readback);
            notifyStateChanged();
        });
    }

    public void setWearDetection(boolean enabled) {
        setFeatureSwitch(0x04, enabled, PandaerContract.CMD_SET_WEAR_DETECTION);
    }

    public void setGameMode(boolean enabled) {
        setFeatureSwitch(0x06, enabled, PandaerContract.CMD_SET_GAME_MODE);
    }

    public void setWindNoise(boolean enabled) {
        setFeatureSwitch(0x1A, enabled, PandaerContract.CMD_SET_WIND_NOISE);
    }

    public void setDualConnect(boolean enabled) {
        setFeatureSwitch(0x11, enabled, PandaerContract.CMD_SET_DUAL_CONNECT);
    }

    public void setSpatialAudio(boolean enabled) {
        setFeatureSwitch(0x1B, enabled, PandaerContract.CMD_SET_SPATIAL_AUDIO);
    }

    public void setBassWave(boolean enabled) {
        setFeatureSwitch(0x1D, enabled, PandaerContract.CMD_SET_BASS_WAVE);
    }

    public void setBassLevel(final int level) {
        final int clamped = Math.max(PandaerContract.BASS_LEVEL_MIN,
                Math.min(PandaerContract.BASS_LEVEL_MAX, level));
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x041B, nextSeq(),
                    new byte[]{(byte) 0xFB, 0x05, (byte) clamped});
            checkAckError(PandaerContract.CMD_SET_BASS_LEVEL, ack);
            OpoWire.OpoFrame rb = sendAndWait(0x0124, nextSeq(), new byte[0]);
            parseBassLevelReply(rb);
            notifyStateChanged();
        });
    }

    private void setFeatureSwitch(final int featureId, final boolean enabled, final String cmdName) {
        cmdExec.submit(() -> {
            if (closed) return;
            OpoWire.OpoFrame ack = sendAndWait(0x0403, nextSeq(),
                    new byte[]{(byte) featureId, (byte) (enabled ? 1 : 0)});
            checkAckError(cmdName, ack);
            OpoWire.OpoFrame rb = sendAndWait(0x010D, nextSeq(), new byte[]{0x01, (byte) featureId});
            parseFeaturesReply(rb);
            notifyStateChanged();
        });
    }

    public void setGesture(final int side, final int act, final int fn) {
        if ((side != PandaerContract.SIDE_LEFT && side != PandaerContract.SIDE_RIGHT)
                || act < PandaerContract.ACT_SINGLE || act > PandaerContract.ACT_LONG_HOLD) {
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
                emitError(PandaerContract.CMD_SET_GESTURE, PandaerContract.ERR_DISCONNECTED);
                return;
            }

            // CRITICAL: omit side==0x04 both-buds fan-out row when writing 0x0401 so it
            // never overwrites L/R act=0x05 (verified on PANDAER Air Pro 3 firmware 111.111.111).
            ByteArrayOutputStream bos = new ByteArrayOutputStream(table.length);
            bos.write(0); // placeholder for count
            int writtenCount = 0;
            boolean modified = false;
            for (int i = 1; i + 3 < table.length; i += 4) {
                int entrySide = table[i] & 0xFF;
                int entryBtn = table[i + 1] & 0xFF;
                int entryAct = table[i + 2] & 0xFF;
                int entryFn = table[i + 3] & 0xFF;
                if (entrySide == PandaerContract.SIDE_BOTH) {
                    continue;
                }
                if (entrySide == side && entryBtn == 0x01 && entryAct == act) {
                    entryFn = fn & 0xFF;
                    modified = true;
                }
                bos.write(entrySide);
                bos.write(entryBtn);
                bos.write(entryAct);
                bos.write(entryFn);
                writtenCount++;
            }
            if (!modified || writtenCount == 0) {
                emitError(PandaerContract.CMD_SET_GESTURE, PandaerContract.ERR_UNSUPPORTED);
                return;
            }
            byte[] payload = bos.toByteArray();
            payload[0] = (byte) writtenCount;

            OpoWire.OpoFrame ack = sendAndWait(0x0401, nextSeq(), payload);
            checkAckError(PandaerContract.CMD_SET_GESTURE, ack);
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
                emitError(PandaerContract.CMD_FIND_BUDS, PandaerContract.ERR_DISCONNECTED);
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
                emitError(PandaerContract.CMD_FIND_BUDS, status);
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
                        if (val != PandaerContract.ANC_SMART) {
                            state.smartAncLevel = PandaerContract.ANC_UNKNOWN;
                        }
                        state.timestampMs = System.currentTimeMillis();
                        changed = true;
                    }
                }
            } else if (sub1 == 0x04 && sub2 == 0x01) {
                synchronized (stateLock) {
                    if (state.smartAncLevel != val) {
                        state.smartAncLevel = val;
                        state.timestampMs = System.currentTimeMillis();
                        changed = true;
                    }
                }
            } else if (sub1 == 0x02 && sub2 == 0x01) {
                int masked = val & PandaerContract.ANC_HOLD_VALID_MASK;
                synchronized (stateLock) {
                    if (state.ancHoldCycleMask != masked) {
                        state.ancHoldCycleMask = masked;
                        state.timestampMs = System.currentTimeMillis();
                        changed = true;
                    }
                }
            }
        } else if (code == 0x05 && pay.length >= 2) {
            boolean gameOn = (pay[1] & 0xFF) != 0;
            synchronized (stateLock) {
                if (state.gameMode != gameOn) {
                    state.gameMode = gameOn;
                    state.timestampMs = System.currentTimeMillis();
                    changed = true;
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
                    boolean nextChg = normalized > 0 && charging;
                    if (state.caseBattery != normalized || state.caseCharging != nextChg) {
                        state.caseBattery = normalized;
                        state.caseCharging = nextChg;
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
            if ("1".equals(verType)) {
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
            int mode = f.payload[3] & 0xFF;
            synchronized (stateLock) {
                state.ancMode = mode;
                if (mode != PandaerContract.ANC_SMART) {
                    state.smartAncLevel = PandaerContract.ANC_UNKNOWN;
                }
                state.timestampMs = System.currentTimeMillis();
            }
        }
    }

    private void parseHoldCycleReply(OpoWire.OpoFrame f) {
        if (f != null && f.payload.length >= 4 && f.payload[0] == 0
                && f.payload[1] == 0x02 && f.payload[2] == 0x01) {
            synchronized (stateLock) {
                state.ancHoldCycleMask = f.payload[3] & PandaerContract.ANC_HOLD_VALID_MASK;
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

    private void parseBassLevelReply(OpoWire.OpoFrame f) {
        // Reply format: 00 FB 05 <s8>
        if (f != null && f.payload.length >= 4 && f.payload[0] == 0) {
            int val = (int) f.payload[3];
            if (val >= PandaerContract.BASS_LEVEL_MIN && val <= PandaerContract.BASS_LEVEL_MAX) {
                synchronized (stateLock) {
                    state.bassLevel = val;
                    state.timestampMs = System.currentTimeMillis();
                }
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
        } else if (id == 0x06) {
            if (state.gameMode == val) return false;
            state.gameMode = val;
            return true;
        } else if (id == 0x11) {
            if (state.dualConnect == val) return false;
            state.dualConnect = val;
            return true;
        } else if (id == 0x1A) {
            if (state.windNoise == val) return false;
            state.windNoise = val;
            return true;
        } else if (id == 0x1B) {
            if (state.spatialAudio == val) return false;
            state.spatialAudio = val;
            return true;
        } else if (id == 0x1D) {
            if (state.bassWave == val) return false;
            state.bassWave = val;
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
                if (btn == 0x01 && (side == PandaerContract.SIDE_LEFT || side == PandaerContract.SIDE_RIGHT)) {
                    state.setGestureFn(side, act, fn);
                }
            }
            state.timestampMs = System.currentTimeMillis();
        }
    }

    // --- Low-level TX/RX ---

    private int nextSeq() {
        int s = nextSeq;
        nextSeq = (nextSeq >= 0xFE) ? 1 : (nextSeq + 1);
        return s;
    }

    private OpoWire.OpoFrame sendAndWait(int cmd, int seq, byte[] payload) {
        if (closed) return null;
        PendingReply pr = new PendingReply(cmd | 0x8000, seq);
        synchronized (pendingLock) {
            pending = pr;
        }
        try {
            writeRaw(OpoWire.encodeFrame(cmd, seq, payload));
            long deadline = System.currentTimeMillis() + REPLY_TIMEOUT_MS;
            synchronized (pendingLock) {
                while (!pr.done && !closed) {
                    long rem = deadline - System.currentTimeMillis();
                    if (rem <= 0) break;
                    pendingLock.wait(rem);
                }
                if (pending == pr) pending = null;
                return pr.reply;
            }
        } catch (Throwable t) {
            synchronized (pendingLock) {
                if (pending == pr) pending = null;
            }
            return null;
        }
    }

    private void writeRaw(byte[] data) throws IOException {
        OutputStream os = outStream;
        if (os == null) throw new IOException("Socket closed");
        synchronized (writeLock) {
            os.write(data);
            os.flush();
        }
    }

    private void checkAckError(String cmd, OpoWire.OpoFrame ack) {
        if (ack == null) {
            emitError(cmd, PandaerContract.ERR_DISCONNECTED);
            return;
        }
        int status = ack.payload.length > 0 ? (ack.payload[0] & 0xFF) : 0xFF;
        if (status == 0) {
            clearError();
        } else {
            emitError(cmd, status);
        }
    }

    private void clearError() {
        synchronized (stateLock) {
            state.lastErrorCode = PandaerContract.ERR_NONE;
            state.lastErrorCommand = "";
            state.lastErrorTimeMs = 0L;
        }
    }

    private void emitError(String cmd, int errorCode) {
        synchronized (stateLock) {
            state.lastErrorCode = errorCode;
            state.lastErrorCommand = cmd != null ? cmd : "";
            state.lastErrorTimeMs = System.currentTimeMillis();
            state.timestampMs = state.lastErrorTimeMs;
        }
        if (listener != null) {
            listener.onError(device.getAddress(), cmd, errorCode);
        }
    }

    private void notifyStateChanged() {
        if (listener != null) {
            listener.onStateChanged(getStateSnapshot());
        }
    }

    private static void closeSocketQuietly(BluetoothSocket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }
}
