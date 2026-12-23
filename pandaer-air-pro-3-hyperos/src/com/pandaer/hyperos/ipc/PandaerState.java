package com.pandaer.hyperos.ipc;

import android.content.Intent;
import android.os.Bundle;

/**
 * Cross-process state snapshot for PANDAER Air Pro 3 (062012) serialized via primitive
 * Bundle extras to avoid cross-ClassLoader Parcelable issues.
 */
public final class PandaerState {
    public boolean connected;
    public boolean a2dpConnected;
    public String address = "";
    public String name = PandaerContract.DEFAULT_DEVICE_NAME;
    public String productId = "";
    public String firmwareVersion = "";
    public int colorId = -1;
    public int codec = 0;

    public int leftBattery = -1;
    public boolean leftCharging;
    public int rightBattery = -1;
    public boolean rightCharging;
    public int caseBattery = -1;
    public boolean caseCharging;

    public int leftWear = PandaerContract.WEAR_UNKNOWN;
    public int rightWear = PandaerContract.WEAR_UNKNOWN;
    public int caseWear = PandaerContract.WEAR_UNKNOWN;

    public int ancMode = PandaerContract.ANC_UNKNOWN;
    public int smartAncLevel = PandaerContract.ANC_UNKNOWN;
    public int ancHoldCycleMask = PandaerContract.ANC_OFF | PandaerContract.ANC_DEEP;
    public int eqPreset = PandaerContract.EQ_UNKNOWN;

    public boolean wearDetection = true;
    public boolean gameMode = false;
    public boolean windNoise = true;
    public boolean dualConnect = false;
    public boolean spatialAudio = false;
    public boolean bassWave = false;
    public int bassLevel = 0;

    public int leftSingleFn = -1;
    public int leftDoubleFn = -1;
    public int leftTripleFn = -1;
    public int leftHoldFn = -1;
    public int leftLongHoldFn = -1;

    public int rightSingleFn = -1;
    public int rightDoubleFn = -1;
    public int rightTripleFn = -1;
    public int rightHoldFn = -1;
    public int rightLongHoldFn = -1;

    public byte[] rawGestureTable;
    public boolean findingBuds = false;

    public int lastErrorCode = PandaerContract.ERR_NONE;
    public String lastErrorCommand = "";
    public long lastErrorTimeMs = 0L;
    public long timestampMs = 0L;

    public PandaerState() {}

    public PandaerState copy() {
        PandaerState s = new PandaerState();
        s.connected = connected;
        s.a2dpConnected = a2dpConnected;
        s.address = address;
        s.name = name;
        s.productId = productId;
        s.firmwareVersion = firmwareVersion;
        s.colorId = colorId;
        s.codec = codec;
        s.leftBattery = leftBattery;
        s.leftCharging = leftCharging;
        s.rightBattery = rightBattery;
        s.rightCharging = rightCharging;
        s.caseBattery = caseBattery;
        s.caseCharging = caseCharging;
        s.leftWear = leftWear;
        s.rightWear = rightWear;
        s.caseWear = caseWear;
        s.ancMode = ancMode;
        s.smartAncLevel = smartAncLevel;
        s.ancHoldCycleMask = ancHoldCycleMask;
        s.eqPreset = eqPreset;
        s.wearDetection = wearDetection;
        s.gameMode = gameMode;
        s.windNoise = windNoise;
        s.dualConnect = dualConnect;
        s.spatialAudio = spatialAudio;
        s.bassWave = bassWave;
        s.bassLevel = bassLevel;
        s.leftSingleFn = leftSingleFn;
        s.leftDoubleFn = leftDoubleFn;
        s.leftTripleFn = leftTripleFn;
        s.leftHoldFn = leftHoldFn;
        s.leftLongHoldFn = leftLongHoldFn;
        s.rightSingleFn = rightSingleFn;
        s.rightDoubleFn = rightDoubleFn;
        s.rightTripleFn = rightTripleFn;
        s.rightHoldFn = rightHoldFn;
        s.rightLongHoldFn = rightLongHoldFn;
        if (rawGestureTable != null) {
            s.rawGestureTable = new byte[rawGestureTable.length];
            System.arraycopy(rawGestureTable, 0, s.rawGestureTable, 0, rawGestureTable.length);
        }
        s.findingBuds = findingBuds;
        s.lastErrorCode = lastErrorCode;
        s.lastErrorCommand = lastErrorCommand;
        s.lastErrorTimeMs = lastErrorTimeMs;
        s.timestampMs = timestampMs;
        return s;
    }

    public boolean isLeftInEar() {
        return leftWear >= 0 && (leftWear & PandaerContract.WEAR_BIT_IN_EAR) != 0;
    }

    public boolean isRightInEar() {
        return rightWear >= 0 && (rightWear & PandaerContract.WEAR_BIT_IN_EAR) != 0;
    }

    public boolean isAnyInEar() {
        return isLeftInEar() || isRightInEar();
    }

    public int getGestureFn(int side, int act) {
        if (side == PandaerContract.SIDE_LEFT) {
            switch (act) {
                case PandaerContract.ACT_SINGLE: return leftSingleFn;
                case PandaerContract.ACT_DOUBLE: return leftDoubleFn;
                case PandaerContract.ACT_TRIPLE: return leftTripleFn;
                case PandaerContract.ACT_HOLD: return leftHoldFn;
                case PandaerContract.ACT_LONG_HOLD: return leftLongHoldFn;
            }
        } else if (side == PandaerContract.SIDE_RIGHT) {
            switch (act) {
                case PandaerContract.ACT_SINGLE: return rightSingleFn;
                case PandaerContract.ACT_DOUBLE: return rightDoubleFn;
                case PandaerContract.ACT_TRIPLE: return rightTripleFn;
                case PandaerContract.ACT_HOLD: return rightHoldFn;
                case PandaerContract.ACT_LONG_HOLD: return rightLongHoldFn;
            }
        }
        return -1;
    }

    public void setGestureFn(int side, int act, int fn) {
        if (side == PandaerContract.SIDE_LEFT) {
            switch (act) {
                case PandaerContract.ACT_SINGLE: leftSingleFn = fn; break;
                case PandaerContract.ACT_DOUBLE: leftDoubleFn = fn; break;
                case PandaerContract.ACT_TRIPLE: leftTripleFn = fn; break;
                case PandaerContract.ACT_HOLD: leftHoldFn = fn; break;
                case PandaerContract.ACT_LONG_HOLD: leftLongHoldFn = fn; break;
            }
        } else if (side == PandaerContract.SIDE_RIGHT) {
            switch (act) {
                case PandaerContract.ACT_SINGLE: rightSingleFn = fn; break;
                case PandaerContract.ACT_DOUBLE: rightDoubleFn = fn; break;
                case PandaerContract.ACT_TRIPLE: rightTripleFn = fn; break;
                case PandaerContract.ACT_HOLD: rightHoldFn = fn; break;
                case PandaerContract.ACT_LONG_HOLD: rightLongHoldFn = fn; break;
            }
        }
    }

    public Bundle toBundle() {
        Bundle b = new Bundle();
        b.putBoolean("connected", connected);
        b.putBoolean("a2dpConnected", a2dpConnected);
        b.putString("address", address != null ? address : "");
        b.putString("name", name != null ? name : PandaerContract.DEFAULT_DEVICE_NAME);
        b.putString("productId", productId != null ? productId : "");
        b.putString("firmwareVersion", firmwareVersion != null ? firmwareVersion : "");
        b.putInt("colorId", colorId);
        b.putInt("codec", codec);

        b.putInt("leftBattery", leftBattery);
        b.putBoolean("leftCharging", leftCharging);
        b.putInt("rightBattery", rightBattery);
        b.putBoolean("rightCharging", rightCharging);
        b.putInt("caseBattery", caseBattery);
        b.putBoolean("caseCharging", caseCharging);

        b.putInt("leftWear", leftWear);
        b.putInt("rightWear", rightWear);
        b.putInt("caseWear", caseWear);

        b.putInt("ancMode", ancMode);
        b.putInt("smartAncLevel", smartAncLevel);
        b.putInt("ancHoldCycleMask", ancHoldCycleMask);
        b.putInt("eqPreset", eqPreset);

        b.putBoolean("wearDetection", wearDetection);
        b.putBoolean("gameMode", gameMode);
        b.putBoolean("windNoise", windNoise);
        b.putBoolean("dualConnect", dualConnect);
        b.putBoolean("spatialAudio", spatialAudio);
        b.putBoolean("bassWave", bassWave);
        b.putInt("bassLevel", bassLevel);

        b.putInt("leftSingleFn", leftSingleFn);
        b.putInt("leftDoubleFn", leftDoubleFn);
        b.putInt("leftTripleFn", leftTripleFn);
        b.putInt("leftHoldFn", leftHoldFn);
        b.putInt("leftLongHoldFn", leftLongHoldFn);
        b.putInt("rightSingleFn", rightSingleFn);
        b.putInt("rightDoubleFn", rightDoubleFn);
        b.putInt("rightTripleFn", rightTripleFn);
        b.putInt("rightHoldFn", rightHoldFn);
        b.putInt("rightLongHoldFn", rightLongHoldFn);

        if (rawGestureTable != null) {
            b.putByteArray("rawGestureTable", rawGestureTable);
        }
        b.putBoolean("findingBuds", findingBuds);
        b.putInt("lastErrorCode", lastErrorCode);
        b.putString("lastErrorCommand", lastErrorCommand != null ? lastErrorCommand : "");
        b.putLong("lastErrorTimeMs", lastErrorTimeMs);
        b.putLong("timestampMs", timestampMs);
        return b;
    }

    public static PandaerState fromBundle(Bundle b) {
        PandaerState s = new PandaerState();
        if (b == null) return s;
        s.connected = b.getBoolean("connected", false);
        s.a2dpConnected = b.getBoolean("a2dpConnected", false);
        s.address = b.getString("address", "");
        s.name = b.getString("name", PandaerContract.DEFAULT_DEVICE_NAME);
        s.productId = b.getString("productId", "");
        s.firmwareVersion = b.getString("firmwareVersion", "");
        s.colorId = b.getInt("colorId", -1);
        s.codec = b.getInt("codec", 0);

        s.leftBattery = b.getInt("leftBattery", -1);
        s.leftCharging = b.getBoolean("leftCharging", false);
        s.rightBattery = b.getInt("rightBattery", -1);
        s.rightCharging = b.getBoolean("rightCharging", false);
        s.caseBattery = b.getInt("caseBattery", -1);
        s.caseCharging = b.getBoolean("caseCharging", false);

        s.leftWear = b.getInt("leftWear", PandaerContract.WEAR_UNKNOWN);
        s.rightWear = b.getInt("rightWear", PandaerContract.WEAR_UNKNOWN);
        s.caseWear = b.getInt("caseWear", PandaerContract.WEAR_UNKNOWN);

        s.ancMode = b.getInt("ancMode", PandaerContract.ANC_UNKNOWN);
        s.smartAncLevel = b.getInt("smartAncLevel", PandaerContract.ANC_UNKNOWN);
        s.ancHoldCycleMask = b.getInt("ancHoldCycleMask", PandaerContract.ANC_OFF | PandaerContract.ANC_DEEP);
        s.eqPreset = b.getInt("eqPreset", PandaerContract.EQ_UNKNOWN);

        s.wearDetection = b.getBoolean("wearDetection", true);
        s.gameMode = b.getBoolean("gameMode", false);
        s.windNoise = b.getBoolean("windNoise", true);
        s.dualConnect = b.getBoolean("dualConnect", false);
        s.spatialAudio = b.getBoolean("spatialAudio", false);
        s.bassWave = b.getBoolean("bassWave", false);
        s.bassLevel = b.getInt("bassLevel", 0);

        s.leftSingleFn = b.getInt("leftSingleFn", -1);
        s.leftDoubleFn = b.getInt("leftDoubleFn", -1);
        s.leftTripleFn = b.getInt("leftTripleFn", -1);
        s.leftHoldFn = b.getInt("leftHoldFn", -1);
        s.leftLongHoldFn = b.getInt("leftLongHoldFn", -1);
        s.rightSingleFn = b.getInt("rightSingleFn", -1);
        s.rightDoubleFn = b.getInt("rightDoubleFn", -1);
        s.rightTripleFn = b.getInt("rightTripleFn", -1);
        s.rightHoldFn = b.getInt("rightHoldFn", -1);
        s.rightLongHoldFn = b.getInt("rightLongHoldFn", -1);

        s.rawGestureTable = b.getByteArray("rawGestureTable");
        s.findingBuds = b.getBoolean("findingBuds", false);
        s.lastErrorCode = b.getInt("lastErrorCode", PandaerContract.ERR_NONE);
        s.lastErrorCommand = b.getString("lastErrorCommand", "");
        s.lastErrorTimeMs = b.getLong("lastErrorTimeMs", 0L);
        s.timestampMs = b.getLong("timestampMs", 0L);
        return s;
    }

    public void writeToIntent(Intent intent) {
        if (intent != null) {
            intent.putExtra(PandaerContract.EXTRA_STATE_BUNDLE, toBundle());
        }
    }

    public static PandaerState fromIntent(Intent intent) {
        if (intent == null) return null;
        Bundle b = intent.getBundleExtra(PandaerContract.EXTRA_STATE_BUNDLE);
        return b != null ? fromBundle(b) : null;
    }
}
