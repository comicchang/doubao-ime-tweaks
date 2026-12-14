package com.mammon.audiosdk;

import com.mammon.audiosdk.enums.SAMICoreCallBackEventType;
import com.mammon.audiosdk.structures.SAMICoreBlock;

/** Minimal host callback interface matching libaudioeffect.so ABI. */
public interface SAMICoreHostCallBackListener {
    void onSendToHost(SAMICoreCallBackEventType type, SAMICoreBlock block);
}
