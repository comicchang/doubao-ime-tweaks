package com.mammon.audiosdk.enums;

import java.util.HashMap;

/** Minimal callback event enum matching libaudioeffect.so ABI. */
public enum SAMICoreCallBackEventType {
    ASR_Started(5),
    ASR_GetResulted(6),
    ASR_Finished(7),
    ASR_Failed(8),
    ASR_WebSocketStateChanged(9),
    WebSocketStateChanged(217);

    public static final HashMap<Integer, SAMICoreCallBackEventType> intToEnumMap = new HashMap<>();
    private final int value;

    static {
        for (SAMICoreCallBackEventType t : values()) {
            intToEnumMap.put(t.value, t);
        }
    }

    SAMICoreCallBackEventType(int v) {
        this.value = v;
    }

    public static SAMICoreCallBackEventType fromInt(int v) {
        return intToEnumMap.get(v);
    }

    public int getValue() {
        return value;
    }
}
