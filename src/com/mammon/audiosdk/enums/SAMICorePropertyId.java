package com.mammon.audiosdk.enums;

import java.util.HashMap;

/** Minimal property ID enum matching libaudioeffect.so ABI. */
public enum SAMICorePropertyId {
    SAMICorePropertyID_Base_UNKNOWN(1),
    SAMICorePropertyId_ASR_Online_Wait_Stop(1709),
    SAMICorePropertyId_ASR_Online_Wait_Stop_V2(2602);

    public static final HashMap<Integer, SAMICorePropertyId> intToEnumMap = new HashMap<>();
    private final int value;

    static {
        for (SAMICorePropertyId t : values()) {
            intToEnumMap.put(t.value, t);
        }
    }

    SAMICorePropertyId(int v) {
        this.value = v;
    }

    public static SAMICorePropertyId fromInt(int v) {
        return intToEnumMap.get(v);
    }

    public int getValue() {
        return value;
    }
}
