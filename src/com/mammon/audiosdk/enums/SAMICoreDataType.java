package com.mammon.audiosdk.enums;

import java.util.HashMap;

/** Minimal data type enum matching libaudioeffect.so ABI. */
public enum SAMICoreDataType {
    SAMICoreDataType_Float(0),
    SAMICoreDataType_Int(1),
    SAMICoreDataType_String(2),
    SAMICoreDataType_Null(5),
    SAMICoreDataType_ASR_Result(503),
    SAMICoreDataType_AudioBin(504),
    SAMICoreDataType_WebSocket_Server_Event(600),
    SAMICoreDataType_WebSocket_Connection_Event(601),
    SAMICoreDataType_WebSocket_Asr(602),
    SAMICoreDataType_WebSocket_Asr_Context_Param(650);

    public static final HashMap<Integer, SAMICoreDataType> intToEnumMap = new HashMap<>();
    private final int value;

    static {
        for (SAMICoreDataType t : values()) {
            intToEnumMap.put(t.value, t);
        }
    }

    SAMICoreDataType(int v) {
        this.value = v;
    }

    public static SAMICoreDataType fromInt(int v) {
        return intToEnumMap.get(v);
    }

    public int getValue() {
        return value;
    }
}
