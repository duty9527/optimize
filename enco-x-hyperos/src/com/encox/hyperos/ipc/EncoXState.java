package com.encox.hyperos.ipc;

import android.content.Intent;
import android.os.Bundle;

/**
 * Immutable-friendly state snapshot for OPPO Enco X (061410) shared across processes
 * via primitive Bundle/Intent extras (avoids cross-ClassLoader Parcelable issues).
 */
public final class EncoXState {
    public boolean connected;
    public boolean a2dpConnected;
    public String address = "";
    public String name = "OPPO Enco X";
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

    public int leftWear = EncoXContract.WEAR_UNKNOWN;
    public int rightWear = EncoXContract.WEAR_UNKNOWN;
    public int caseWear = EncoXContract.WEAR_UNKNOWN;

    public int ancMode = EncoXContract.ANC_UNKNOWN;
    public int ancHoldCycleMask = EncoXContract.ANC_STRONG | EncoXContract.ANC_TRANSPARENCY;
    public int eqPreset = EncoXContract.EQ_UNKNOWN;

    public boolean wearDetection = true;
    public boolean hiRes = false;
    public boolean goldenSound = false;

    public int leftDoubleFn = -1;
    public int leftTripleFn = -1;
    public int leftHoldFn = -1;
    public int leftSlideFn = -1;
    public int leftLongHoldFn = -1;

    public int rightDoubleFn = -1;
    public int rightTripleFn = -1;
    public int rightHoldFn = -1;
    public int rightSlideFn = -1;
    public int rightLongHoldFn = -1;

    public byte[] rawGestureTable;
    public boolean findingBuds = false;

    public int lastErrorCode = EncoXContract.ERR_NONE;
    public String lastErrorCommand = "";
    public long lastErrorTimeMs = 0L;
    public long timestampMs = 0L;

    public EncoXState() {}

    public EncoXState copy() {
        EncoXState s = new EncoXState();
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
        s.ancHoldCycleMask = ancHoldCycleMask;
        s.eqPreset = eqPreset;
        s.wearDetection = wearDetection;
        s.hiRes = hiRes;
        s.goldenSound = goldenSound;
        s.leftDoubleFn = leftDoubleFn;
        s.leftTripleFn = leftTripleFn;
        s.leftHoldFn = leftHoldFn;
        s.leftSlideFn = leftSlideFn;
        s.leftLongHoldFn = leftLongHoldFn;
        s.rightDoubleFn = rightDoubleFn;
        s.rightTripleFn = rightTripleFn;
        s.rightHoldFn = rightHoldFn;
        s.rightSlideFn = rightSlideFn;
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
        return leftWear >= 0 && (leftWear & EncoXContract.WEAR_BIT_IN_EAR) != 0;
    }

    public boolean isRightInEar() {
        return rightWear >= 0 && (rightWear & EncoXContract.WEAR_BIT_IN_EAR) != 0;
    }

    public boolean isAnyInEar() {
        return isLeftInEar() || isRightInEar();
    }

    public boolean isLidOpen() {
        return (caseWear >= 0 && (caseWear & EncoXContract.WEAR_BIT_LID_OPEN) != 0)
                || (leftWear >= 0 && (leftWear & EncoXContract.WEAR_BIT_LID_OPEN) != 0)
                || (rightWear >= 0 && (rightWear & EncoXContract.WEAR_BIT_LID_OPEN) != 0);
    }

    public int getGestureFn(int side, int act) {
        if (side == EncoXContract.SIDE_LEFT) {
            switch (act) {
                case EncoXContract.ACT_DOUBLE: return leftDoubleFn;
                case EncoXContract.ACT_TRIPLE: return leftTripleFn;
                case EncoXContract.ACT_HOLD: return leftHoldFn;
                case EncoXContract.ACT_SLIDE: return leftSlideFn;
                case EncoXContract.ACT_LONG_HOLD: return leftLongHoldFn;
            }
        } else if (side == EncoXContract.SIDE_RIGHT) {
            switch (act) {
                case EncoXContract.ACT_DOUBLE: return rightDoubleFn;
                case EncoXContract.ACT_TRIPLE: return rightTripleFn;
                case EncoXContract.ACT_HOLD: return rightHoldFn;
                case EncoXContract.ACT_SLIDE: return rightSlideFn;
                case EncoXContract.ACT_LONG_HOLD: return rightLongHoldFn;
            }
        }
        return -1;
    }

    public void setGestureFn(int side, int act, int fn) {
        if (side == EncoXContract.SIDE_LEFT) {
            switch (act) {
                case EncoXContract.ACT_DOUBLE: leftDoubleFn = fn; break;
                case EncoXContract.ACT_TRIPLE: leftTripleFn = fn; break;
                case EncoXContract.ACT_HOLD: leftHoldFn = fn; break;
                case EncoXContract.ACT_SLIDE: leftSlideFn = fn; break;
                case EncoXContract.ACT_LONG_HOLD: leftLongHoldFn = fn; break;
            }
        } else if (side == EncoXContract.SIDE_RIGHT) {
            switch (act) {
                case EncoXContract.ACT_DOUBLE: rightDoubleFn = fn; break;
                case EncoXContract.ACT_TRIPLE: rightTripleFn = fn; break;
                case EncoXContract.ACT_HOLD: rightHoldFn = fn; break;
                case EncoXContract.ACT_SLIDE: rightSlideFn = fn; break;
                case EncoXContract.ACT_LONG_HOLD: rightLongHoldFn = fn; break;
            }
        }
    }

    public Bundle toBundle() {
        Bundle b = new Bundle();
        b.putBoolean("connected", connected);
        b.putBoolean("a2dpConnected", a2dpConnected);
        b.putString("address", address != null ? address : "");
        b.putString("name", name != null ? name : "OPPO Enco X");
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
        b.putInt("ancHoldCycleMask", ancHoldCycleMask);
        b.putInt("eqPreset", eqPreset);

        b.putBoolean("wearDetection", wearDetection);
        b.putBoolean("hiRes", hiRes);
        b.putBoolean("goldenSound", goldenSound);

        b.putInt("leftDoubleFn", leftDoubleFn);
        b.putInt("leftTripleFn", leftTripleFn);
        b.putInt("leftHoldFn", leftHoldFn);
        b.putInt("leftSlideFn", leftSlideFn);
        b.putInt("leftLongHoldFn", leftLongHoldFn);
        b.putInt("rightDoubleFn", rightDoubleFn);
        b.putInt("rightTripleFn", rightTripleFn);
        b.putInt("rightHoldFn", rightHoldFn);
        b.putInt("rightSlideFn", rightSlideFn);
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

    public static EncoXState fromBundle(Bundle b) {
        EncoXState s = new EncoXState();
        if (b == null) return s;
        s.connected = b.getBoolean("connected", false);
        s.a2dpConnected = b.getBoolean("a2dpConnected", false);
        s.address = b.getString("address", "");
        s.name = b.getString("name", "OPPO Enco X");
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

        s.leftWear = b.getInt("leftWear", EncoXContract.WEAR_UNKNOWN);
        s.rightWear = b.getInt("rightWear", EncoXContract.WEAR_UNKNOWN);
        s.caseWear = b.getInt("caseWear", EncoXContract.WEAR_UNKNOWN);

        s.ancMode = b.getInt("ancMode", EncoXContract.ANC_UNKNOWN);
        s.ancHoldCycleMask = b.getInt("ancHoldCycleMask", EncoXContract.ANC_STRONG | EncoXContract.ANC_TRANSPARENCY);
        s.eqPreset = b.getInt("eqPreset", EncoXContract.EQ_UNKNOWN);

        s.wearDetection = b.getBoolean("wearDetection", true);
        s.hiRes = b.getBoolean("hiRes", false);
        s.goldenSound = b.getBoolean("goldenSound", false);

        s.leftDoubleFn = b.getInt("leftDoubleFn", -1);
        s.leftTripleFn = b.getInt("leftTripleFn", -1);
        s.leftHoldFn = b.getInt("leftHoldFn", -1);
        s.leftSlideFn = b.getInt("leftSlideFn", -1);
        s.leftLongHoldFn = b.getInt("leftLongHoldFn", -1);
        s.rightDoubleFn = b.getInt("rightDoubleFn", -1);
        s.rightTripleFn = b.getInt("rightTripleFn", -1);
        s.rightHoldFn = b.getInt("rightHoldFn", -1);
        s.rightSlideFn = b.getInt("rightSlideFn", -1);
        s.rightLongHoldFn = b.getInt("rightLongHoldFn", -1);

        s.rawGestureTable = b.getByteArray("rawGestureTable");
        s.findingBuds = b.getBoolean("findingBuds", false);
        s.lastErrorCode = b.getInt("lastErrorCode", EncoXContract.ERR_NONE);
        s.lastErrorCommand = b.getString("lastErrorCommand", "");
        s.lastErrorTimeMs = b.getLong("lastErrorTimeMs", 0L);
        s.timestampMs = b.getLong("timestampMs", 0L);
        return s;
    }

    public void writeToIntent(Intent intent) {
        if (intent != null) {
            intent.putExtra(EncoXContract.EXTRA_STATE_BUNDLE, toBundle());
        }
    }

    public static EncoXState fromIntent(Intent intent) {
        if (intent == null) return null;
        Bundle b = intent.getBundleExtra(EncoXContract.EXTRA_STATE_BUNDLE);
        return b != null ? fromBundle(b) : null;
    }
}
