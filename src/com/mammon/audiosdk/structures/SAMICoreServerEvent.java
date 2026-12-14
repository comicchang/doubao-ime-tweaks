package com.mammon.audiosdk.structures;

/** Minimal server event struct matching libaudioeffect.so ABI. */
public class SAMICoreServerEvent {
    public byte[] binaryData;
    public int binaryDateLen;
    public String event;
    public String messageId;
    public String sessionId;
    public int statusCode;
    public String statusText;
    public String taskId;
    public String textMsg;
}
