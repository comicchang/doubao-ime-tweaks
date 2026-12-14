package com.mammon.audiosdk.structures;

/** Minimal WebSocket connection event struct matching libaudioeffect.so ABI. */
public class SAMICoreWebSocketConnectionEvent {
    public int state;
    public String textMsg;
    public String url;
}
