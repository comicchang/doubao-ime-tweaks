package com.mammon.audiosdk.enums;

import java.util.HashMap;

/** SAMICore 上下文类型（与 com.mammon.audiosdk.enums.SAMICoreContextType 对齐）。 */
public enum SAMICoreContextType {
    SAMICoreContextType_Lic_Auth(0),
    TokenVerifyOnlineContext(1),
    TokenVerifyOfflineContext(2),
    TokenVerifyMixedContext(3),
    SAMICoreContextType_AbConfig(4),
    WebSocketConnectPoolContext(5),
    WebSocketConnectPoolContextShutDown(6),
    ConnectPoolInit(7),
    ConnectPoolAddConnectClient(8),
    ConnectPoolRemoveConnectClient(9),
    ConnectPoolShutDown(10),
    TTNETDynamicInit(11),
    FrontierClientInit(12),
    FrontierClientClose(13),
    FrontierClientUpdatePingInterval(14),
    GlobalContextInit(28),
    GlobalContextSetListener(29),
    GlobalContextAddModifyPair(30),
    GlobalContextAddUserWords(31),
    GlobalContextClose(32),
    GlobalContextSetParameter(33),
    LoadOfflineAsrModel(35),
    UnloadOfflineAsrModel(36),
    StartAsrGlobalMetrics(37),
    ResetAsrGlobalMetrics(38),
    SendAsrGlobalMetrics(39),
    FtxPoolInit(47),
    FtxPoolAdd(48),
    FtxPoolRemove(49),
    FtxPoolShutDown(50),
    FrontierClientInitCell(112),
    FrontierClientCloseCell(113),
    FrontierClientUpdatePingIntervalCell(114);

    private static final HashMap<Integer, SAMICoreContextType> INT_TO_ENUM = new HashMap<>();

    private final int value;

    SAMICoreContextType(int value) {
        this.value = value;
    }

    static {
        for (SAMICoreContextType t : values()) {
            INT_TO_ENUM.put(Integer.valueOf(t.value), t);
        }
    }

    public int getValue() {
        return value;
    }

    public static SAMICoreContextType fromInt(int i) {
        return INT_TO_ENUM.get(Integer.valueOf(i));
    }
}