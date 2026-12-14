package com.mammon.audiosdk.structures;

import com.mammon.audiosdk.enums.SAMICoreDataType;
import com.mammon.audiosdk.enums.SAMICorePropertyId;

/** Minimal property struct matching libaudioeffect.so ABI. */
public class SAMICoreProperty {
    public int dataArrayLen;
    public byte[] dataByteArray;
    public Object[] dataObjectArray;
    public Object userContext;
    public int writable;
    public SAMICoreDataType type = SAMICoreDataType.SAMICoreDataType_Null;
    public SAMICorePropertyId id = SAMICorePropertyId.SAMICorePropertyID_Base_UNKNOWN;
    public String extraInfo = "";

    public int getDataType() {
        return type != null ? type.getValue() : SAMICoreDataType.SAMICoreDataType_Null.getValue();
    }

    public int getExtraInfoLen() {
        return extraInfo == null ? 0 : extraInfo.length();
    }

    public int getPropertyId() {
        return id != null ? id.getValue() : SAMICorePropertyId.SAMICorePropertyID_Base_UNKNOWN.getValue();
    }

    public void setDataType(int v) {
        this.type = SAMICoreDataType.fromInt(v);
    }

    public void setPropertyId(int v) {
        this.id = SAMICorePropertyId.fromInt(v);
    }
}
