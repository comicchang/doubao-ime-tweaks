package com.mammon.audiosdk.structures;

import com.mammon.audiosdk.enums.SAMICoreDataType;

/** Minimal data block struct matching libaudioeffect.so ABI. */
public class SAMICoreBlock {
    public Object[] audioData;
    public SAMICoreDataType dataType;
    public String extra;
    public int numberAudioData = 1;
    public Object userContext;

    public int getDataType() {
        return dataType != null ? dataType.getValue() : SAMICoreDataType.SAMICoreDataType_Null.getValue();
    }

    public void setDataType(int v) {
        this.dataType = SAMICoreDataType.fromInt(v);
    }
}
