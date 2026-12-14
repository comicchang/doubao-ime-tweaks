package com.mammon.audiosdk.enums;

/** Minimal identify enum matching libaudioeffect.so ABI. */
public enum SAMICoreIdentify {
    SAMICoreIdentify_Streaming_ASR_Online(650),
    SAMICoreIdentify_Streaming_ASR_Async_Online(653),
    SAMICoreIdentify_Streaming_ASR_V2(670);

    private final int value;

    SAMICoreIdentify(int v) {
        this.value = v;
    }

    public int getValue() {
        return value;
    }
}
