package com.mammon.audiosdk;

import com.mammon.audiosdk.enums.SAMICoreCallBackEventType;
import com.mammon.audiosdk.structures.SAMICoreBlock;

/** Minimal JNI callback interface matching libaudioeffect.so ABI. */
public interface SAMICoreCallBackListener {
    void onMessageReceived(SAMICoreCallBackEventType type, SAMICoreBlock block);
}
