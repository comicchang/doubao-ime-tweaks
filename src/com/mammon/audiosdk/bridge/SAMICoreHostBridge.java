package com.mammon.audiosdk.bridge;

import com.mammon.audiosdk.SAMICoreCallBackListener;
import com.mammon.audiosdk.SAMICoreHostCallBackListener;
import com.mammon.audiosdk.enums.SAMICoreCallBackEventType;
import com.mammon.audiosdk.structures.SAMICoreBlock;
import com.mammon.audiosdk.structures.SAMICoreProperty;

/** Minimal JNI bridge matching libaudioeffect.so exported Java_com_mammon_audiosdk_bridge_SAMICoreHostBridge_* symbols. */
public class SAMICoreHostBridge {
    private SAMICoreHostCallBackListener hostCallBackListener;
    private SAMICoreCallBackListener listener;

    public native long Native_SAMICoreCreateHandleByIdentify(int identify, Object param, int[] ret);

    public native int Native_SAMICoreDestroyHandle(long handle);

    public native int Native_SAMICoreGetPropertyById(long handle, int propertyId, SAMICoreProperty property);

    public native long Native_SAMICoreInitContext(int contextType, Object param);

    public native int Native_SAMICoreProcess(long handle, int identify, SAMICoreBlock inBlock, SAMICoreBlock outBlock);

    public native int Native_SAMICoreReleaseContext(int contextType);

    public native int Native_SAMICoreSetProperty(long handle, int propertyId, SAMICoreProperty property);

    public void onMessageReceived(int eventType, SAMICoreBlock block) {
        SAMICoreCallBackListener l = this.listener;
        if (l != null) {
            l.onMessageReceived(SAMICoreCallBackEventType.fromInt(eventType), block);
        }
    }

    public void onSendToHost(int eventType, SAMICoreBlock block) {
        SAMICoreHostCallBackListener l = this.hostCallBackListener;
        if (l != null) {
            l.onSendToHost(SAMICoreCallBackEventType.fromInt(eventType), block);
        }
    }

    public void setHostCallBackListener(SAMICoreHostCallBackListener l) {
        this.hostCallBackListener = l;
    }

    public void setListener(SAMICoreCallBackListener l) {
        this.listener = l;
    }
}
