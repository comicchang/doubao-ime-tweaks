package com.mammon.audiosdk.enums;

import java.util.HashMap;

/** Minimal token type enum matching libaudioeffect.so ABI. */
public enum SAMICoreTokenType {
    TOKEN_TO_B(0),
    TOKEN_TO_C_D(1),
    TOKEN_TO_B_MIXED(2);

    public static final HashMap<Integer, SAMICoreTokenType> intToEnumMap = new HashMap<>();
    private final int value;

    static {
        for (SAMICoreTokenType t : values()) {
            intToEnumMap.put(t.value, t);
        }
    }

    SAMICoreTokenType(int v) {
        this.value = v;
    }

    public static SAMICoreTokenType fromInt(int v) {
        return intToEnumMap.get(v);
    }

    public int getValue() {
        return value;
    }
}
