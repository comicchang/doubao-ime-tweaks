package com.mammon.audiosdk;

import com.mammon.audiosdk.bridge.SAMICoreHostBridge;
import com.mammon.audiosdk.enums.SAMICoreCallBackEventType;
import com.mammon.audiosdk.enums.SAMICoreContextType;
import com.mammon.audiosdk.enums.SAMICoreDataType;
import com.mammon.audiosdk.enums.SAMICoreIdentify;
import com.mammon.audiosdk.enums.SAMICorePropertyId;
import com.mammon.audiosdk.enums.SAMICoreTokenType;
import com.mammon.audiosdk.structures.SAMICoreAppCommonParameter;
import com.mammon.audiosdk.structures.SAMICoreAsrContextCreateParameter;
import com.mammon.audiosdk.structures.SAMICoreAudioBin;
import com.mammon.audiosdk.structures.SAMICoreBlock;
import com.mammon.audiosdk.structures.SAMICoreConnectPoolContextParameter;
import com.mammon.audiosdk.structures.SAMICoreConnectPoolSetting;
import com.mammon.audiosdk.structures.SAMICoreServerEvent;
import com.mammon.audiosdk.structures.SAMICoreWebSocketConnectionEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 进程内独立 SAMICore 流式语音识别与 AI 润色执行器（运行在宿主应用如 Gboard 的 PathClassLoader 内）。
 *
 * <p>通过纯 JDK 类型与外层 Xposed 模块通信，避免跨 ClassLoader 类型冲突；
 * 同时保证 C++ 原生回调线程 {@code AttachCurrentThread -> FindClass} 直接命中同一 ClassLoader。
 */
public final class SamiInProcessRunner {

    private static final String ASR_WS_URL = "wss://frontier-audio-ime-ws.doubao.com/ocean/api/v1/ws";
    private static final String FRONTIERX_WS_URL = "wss://frontierx-audio-ime.doubao.com/api/v1/ws";
    private static final String APP_KEY = "OrnqKvSSrs";
    private static final String APP_ID = "401734";
    private static final String APP_NAME = "oime";
    private static final String APP_VERSION = "1.5.9";
    private static final String APP_VERSION_CODE = "100509018";

    private static final String[] PRELOAD_PURE_NATIVE = new String[]{
            "libc++_shared.so",
            "libttcrypto.so",
            "libttboringssl.so"
    };

    private static final String[] REQUIRED_LIBS = new String[]{
            "libc++_shared.so",
            "libttcrypto.so",
            "libttboringssl.so",
            "libiesapplogger.so",
            "libsscronet.so",
            "libquick.so",
            "libaudioeffect.so"
    };

    private static volatile boolean sLibsLoaded = false;
    private static volatile String sLastLoadError = "";

    private SAMICoreHostBridge mBridge;
    private long mHandle = 0L;
    private int mActiveSessionId = 0;
    private boolean mFinished = false;
    private SAMICoreAudioBin mAudioBin;
    private SAMICoreBlock mAudioBlock;
    private Consumer<Object[]> mCallback;

    public static synchronized boolean loadLibraries(String libDir) {
        if (sLibsLoaded) return true;
        if (libDir == null || libDir.isEmpty()) {
            sLastLoadError = "libDir empty";
            return false;
        }
        File dir = new File(libDir);
        if (!dir.isDirectory()) {
            sLastLoadError = "libDir not found: " + libDir;
            return false;
        }
        for (String name : REQUIRED_LIBS) {
            File f = new File(dir, name);
            if (!f.isFile()) {
                sLastLoadError = "missing lib: " + f.getAbsolutePath();
                return false;
            }
        }
        try {
            // 当前 ClassLoader（PathClassLoader(apk, libDir, appCl)）已把 libDir 写入独立 Linker Namespace；
            // 直接 loadLibrary("audioeffect") 让动态链接器按 DT_NEEDED 自动解析其余 5 个 .so，
            // 避免主动调用 libsscronet.so / libiesapplogger.so 的 JNI_OnLoad。
            System.loadLibrary("audioeffect");
            // libsscronet 由 GboardVoiceRelayHook 默认 loader 栈加载（J.N 类注册需默认 loader）。
            sLibsLoaded = true;
            sLastLoadError = "";
            return true;
        } catch (Throwable t) {
            sLastLoadError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    private static void addNativePathIfPossible(ClassLoader cl, String libDir) {
        if (cl == null) return;
        try {
            java.lang.reflect.Method m = cl.getClass().getMethod("addNativePath", java.util.Collection.class);
            m.invoke(cl, java.util.Collections.singletonList(libDir));
        } catch (Throwable ignored) {
            try {
                Class<?> baseCls = Class.forName("dalvik.system.BaseDexClassLoader");
                if (baseCls.isInstance(cl)) {
                    java.lang.reflect.Method m = baseCls.getDeclaredMethod("addNativePath", java.util.Collection.class);
                    m.setAccessible(true);
                    m.invoke(cl, java.util.Collections.singletonList(libDir));
                }
            } catch (Throwable ignored2) {
            }
        }
    }

    public static String getLastLoadError() {
        return sLastLoadError;
    }

    /** 构建客户端全局参数（appId=401734 / fpId=1077，镜像官方 frontierx 参数）。 */
    private static SAMICoreAppCommonParameter buildAppCommon(String did) {
        SAMICoreAppCommonParameter p = new SAMICoreAppCommonParameter();
        try {
            p.appId = Integer.parseInt(APP_ID);
        } catch (Throwable ignored) {
            p.appId = 401734;
        }
        p.fpId = 1077;
        p.deviceId = (did != null) ? did : "";
        p.devicePlatform = 1;
        p.appVersion = APP_VERSION;
        p.appUpdateVersion = APP_VERSION_CODE;
        p.appChannel = "xiaomi";
        return p;
    }

    /** 连接池客户端 query JSON（镜像官方 f6.g.j 的 query 装配）。 */
    private static String buildPoolQuery(String did, String iid, String model, String brand, String os) {
        try {
            JSONObject q = new JSONObject();
            q.put("uid", 0);
            q.put("aid", APP_ID);
            q.put("app_name", APP_NAME);
            q.put("did", did);
            q.put("iid", iid);
            q.put("install_id", iid);
            q.put("channel", "xiaomi");
            q.put("os_version", os);
            q.put("version_code", APP_VERSION_CODE);
            q.put("update_version_code", APP_VERSION_CODE);
            q.put("version_name", APP_VERSION);
            q.put("device_platform", "android");
            q.put("device_type", model);
            q.put("device_brand", brand);
            q.put("ip", 0);
            q.put("user_agent", "");
            q.put("forwarded", "");
            q.put("target", "");
            q.put("mobile", "");
            return q.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static boolean isLoaded() {
        return sLibsLoaded;
    }

    public synchronized int start(
            final int sessionId,
            String did,
            String iid,
            String xTtToken,
            String model,
            String brand,
            String osVersion,
            String dbPath,
            final Consumer<Object[]> callback) {
        if (!sLibsLoaded) {
            return -1001;
        }
        destroyLocked();

        final String safeDid = (did != null && !did.isEmpty()) ? did : "0";
        final String safeIid = (iid != null && !iid.isEmpty()) ? iid : safeDid;
        final String safeModel = (model != null && !model.isEmpty()) ? model : "Android";
        final String safeBrand = (brand != null && !brand.isEmpty()) ? brand : "Xiaomi";
        final String safeOs = (osVersion != null && !osVersion.isEmpty()) ? osVersion : "15";

        mActiveSessionId = sessionId;
        mFinished = false;
        mCallback = callback;

        SAMICoreHostBridge bridge = new SAMICoreHostBridge();
        bridge.setListener((eventType, block) -> onNativeEvent(sessionId, eventType, block, callback));

        SAMICoreAsrContextCreateParameter param = new SAMICoreAsrContextCreateParameter();
        param.url = ASR_WS_URL;
        param.appKey = APP_KEY;
        param.taskId = UUID.randomUUID().toString();
        param.tokenType = SAMICoreTokenType.TOKEN_TO_C_D;
        param.format = "speech_opus";
        param.sampleRate = 16000;
        param.channel = 1;
        param.enable_punctuation = 1;
        param.connect_timeout = 5000;
        param.enable_audio_cache = 1;
        param.audio_cache_size = 320000;
        param.retry_mode = 1;
        param.retry_count = 3;
        param.max_retry_time_ms = 6000;
        param.retry_interval_time_ms = new int[]{200, 400, 800};
        param.finish_wait_timeout = 4000;
        param.max_buffer_count = 15000;
        param.enable_net_transport_compress = 1;
        param.enable_multi_connection = false;
        param.frame_time_ms = 10;
        param.work_mode = 0; // SMART / online

        try {
            JSONObject tokenObj = new JSONObject();
            tokenObj.put("device_id", safeDid);
            tokenObj.put("aid", APP_ID);
            param.token = tokenObj.toString();

            JSONObject headerObj = new JSONObject();
            headerObj.put("proto-version", "v2");
            headerObj.put("sdk-version", "2");
            if (xTtToken != null && !xTtToken.isEmpty()) {
                headerObj.put("x-tt-token", xTtToken);
            }
            param.header = headerObj.toString();

            JSONObject queryObj = new JSONObject();
            queryObj.put("uid", 0);
            queryObj.put("aid", APP_ID);
            queryObj.put("app_name", APP_NAME);
            queryObj.put("did", safeDid);
            queryObj.put("iid", safeIid);
            queryObj.put("install_id", safeIid);
            queryObj.put("channel", "xiaomi");
            queryObj.put("os_version", safeOs);
            queryObj.put("version_code", APP_VERSION_CODE);
            queryObj.put("update_version_code", APP_VERSION_CODE);
            queryObj.put("version_name", APP_VERSION);
            queryObj.put("device_platform", "android");
            queryObj.put("device_type", safeModel);
            queryObj.put("device_brand", safeBrand);
            queryObj.put("ip", 0);
            queryObj.put("user_agent", "");
            queryObj.put("forwarded", "");
            queryObj.put("target", "");
            queryObj.put("mobile", "");
            param.query = queryObj.toString();

            String deepTextParam = "device_id=" + safeDid
                    + "&iid=" + safeIid
                    + "&aid=" + APP_ID
                    + "&app_name=" + APP_NAME
                    + "&version_code=" + APP_VERSION_CODE
                    + "&version_name=" + APP_VERSION
                    + "&device_platform=android";

            JSONObject extraObj = new JSONObject();
            extraObj.put("app_name", APP_NAME);
            extraObj.put("enable_asr_twopass", true);
            extraObj.put("enable_asr_threepass", true);
            extraObj.put("did", safeDid);
            extraObj.put("end_smooth_window_ms", 800);
            extraObj.put("remove_space_between_han_num", false);
            extraObj.put("remove_space_between_han_eng", false);
            extraObj.put("show_punc_type", 4);
            extraObj.put("deep_text_format", true);
            extraObj.put("deep_text_format_v2", true);
            extraObj.put("deep_text_param", deepTextParam);
            extraObj.put("format_space_at_newline", true);
            extraObj.put("use_twopass_retry", true);
            extraObj.put("input_mode", "tool");
            extraObj.put("enable_print_chinese", false);
            extraObj.put("context", "");
            extraObj.put("join_user_experience_improve_program", false);
            extraObj.put("device_model", safeModel);
            extraObj.put("device_brand", safeBrand);
            extraObj.put("os_version", safeOs);
            extraObj.put("os", "Android");
            extraObj.put("app_version", APP_VERSION);
            extraObj.put("strong_ddc", false);
            extraObj.put("s2a_send_enable", false);
            extraObj.put("s2a_send_commands", new JSONArray());
            param.extra = extraObj.toString();
        } catch (Throwable t) {
            emit(callback, "LOG", "build SAMICore param err: " + t.getMessage());
            return -1002;
        }

        int[] retArr = new int[]{-1};
        // TTNet 动态引擎初始化（SAMICoreInitContext case 11 = GetInstance + setUseDynamicTTInit(true)，
        // 唯一进程内注入通道）：initEngine 遇 CanStart=0 时走非注入分支
        // （SetInitModeWithInject(0)）直接启动 engine，不再依赖 libsscronet 全局引擎槽 0x6d5748。
        // 依赖前置已完备：libquick + vmsdk(VLog) 随包（此前 round-5 崩溃即缺此二者）。
        try {
            long tRet = bridge.Native_SAMICoreInitContext(
                    SAMICoreContextType.TTNETDynamicInit.getValue(), null);
            emit(callback, "LOG", "TTNetDynamicInit ret=" + tRet);
        } catch (Throwable t) {
            emit(callback, "LOG", "TTNetDynamicInit err: " + t.getMessage());
        }
        // 引擎连接池初始化（镜像官方 e6.b：InitConnectPool + AddConnectPoolClient；
        // 缺失时 createHandle 报 185002 SAMI_CREATE_CLIENT_INIT_ERROR）。
        SAMICoreConnectPoolSetting poolSetting = new SAMICoreConnectPoolSetting();
        poolSetting.retryCnt = 5;
        poolSetting.retryIntervalTime = 500;
        poolSetting.pollingIntervalTime = 5000;
        try {
            long initRet = bridge.Native_SAMICoreInitContext(
                    SAMICoreContextType.ConnectPoolInit.getValue(), poolSetting);
            emit(callback, "LOG", "ConnectPoolInit ret=" + initRet);
        } catch (Throwable t) {
            emit(callback, "LOG", "ConnectPoolInit err: " + t.getMessage());
        }
        try {
            SAMICoreConnectPoolContextParameter poolCtx = new SAMICoreConnectPoolContextParameter();
            poolCtx.business = "ime";
            poolCtx.url = "wss://frontier-audio-ime-quic.doubao.com/api/v1/ws;"
                    + "wss://frontier-audio-ime-ws.doubao.com/ocean/api/v1/ws";
            poolCtx.appKey = APP_KEY;
            poolCtx.tokenType = SAMICoreTokenType.TOKEN_TO_C_D.getValue();
            JSONObject tok = new JSONObject();
            tok.put("device_id", safeDid);
            tok.put("aid", APP_ID);
            poolCtx.token = tok.toString();
            JSONObject hdr = new JSONObject();
            hdr.put("proto-version", "v2");
            hdr.put("sdk-version", "2");
            if (xTtToken != null && !xTtToken.isEmpty()) {
                hdr.put("x-tt-token", xTtToken);
            }
            poolCtx.header = hdr.toString();
            poolCtx.timeout = 5000;
            poolCtx.protocolType = 3;
            poolCtx.clientCnt = 2;
            poolCtx.clientConnectTimeout = 5000;
            poolCtx.query = buildPoolQuery(safeDid, safeIid, safeModel, safeBrand, safeOs);
            long addRet = bridge.Native_SAMICoreInitContext(
                    SAMICoreContextType.ConnectPoolAddConnectClient.getValue(), poolCtx);
            emit(callback, "LOG", "AddConnectPoolClient ret=" + addRet);
        } catch (Throwable t) {
            emit(callback, "LOG", "AddConnectPoolClient err: " + t.getMessage());
        }
        // 全局 ASR 上下文初始化（镜像官方 AsrGlobalContextInit：db_path + 云提取开关）
        try {
            JSONObject gctx = new JSONObject();
            gctx.put("db_path", (dbPath != null && !dbPath.isEmpty()) ? dbPath : "asr_context.db");
            gctx.put("enable_cloud_extract", true);
            gctx.put("enable_print_chinese", false);
            long gRet = bridge.Native_SAMICoreInitContext(
                    SAMICoreContextType.GlobalContextInit.getValue(), gctx.toString());
            emit(callback, "LOG", "AsrGlobalContextInit ret=" + gRet);
        } catch (Throwable t) {
            emit(callback, "LOG", "AsrGlobalContextInit err: " + t.getMessage());
        }

        long handle;
        try {
            handle = bridge.Native_SAMICoreCreateHandleByIdentify(
                    SAMICoreIdentify.SAMICoreIdentify_Streaming_ASR_V2.getValue(),
                    param,
                    retArr);
        } catch (Throwable t) {
            emit(callback, "LOG", "createHandle(frontier) threw: " + t);
            return -1004;
        }
        if (retArr[0] != 0 || handle == 0L) {
            if (handle != 0L) {
                try {
                    bridge.Native_SAMICoreDestroyHandle(handle);
                } catch (Throwable ignored) {
                }
            }
            emit(callback, "LOG", "createHandle(frontier) failed ret=" + retArr[0] + " handle=" + handle);
            // 官方重试路径：切换 frontierx 客户端参数再建一次（use_frontierx/fpId=1077/x-tt-e-k）
            param.url = FRONTIERX_WS_URL;
            param.appCommonParameter = buildAppCommon(safeDid);
            try {
                JSONObject hx = new JSONObject(param.header);
                hx.put("x-tt-e-k", safeDid);
                param.header = hx.toString();
            } catch (Throwable ignored) {
            }
            try {
                JSONObject ex = new JSONObject(param.extra);
                ex.put("use_frontierx", true);
                param.extra = ex.toString();
            } catch (Throwable ignored) {
            }
            emit(callback, "LOG", "retrying with frontierx");
            retArr[0] = -1;
            try {
                handle = bridge.Native_SAMICoreCreateHandleByIdentify(
                        SAMICoreIdentify.SAMICoreIdentify_Streaming_ASR_V2.getValue(),
                        param,
                        retArr);
            } catch (Throwable t) {
                emit(callback, "LOG", "createHandle(frontierx) threw: " + t);
                return -1004;
            }
            if (retArr[0] != 0 || handle == 0L) {
                if (handle != 0L) {
                    try {
                        bridge.Native_SAMICoreDestroyHandle(handle);
                    } catch (Throwable ignored) {
                    }
                }
                emit(callback, "LOG", "createHandle(frontierx) failed ret=" + retArr[0] + " handle=" + handle);
                return retArr[0] != 0 ? retArr[0] : -1003;
            }
            emit(callback, "LOG", "createHandle ok via frontierx retry");
        }

        mBridge = bridge;
        mHandle = handle;
        mAudioBin = new SAMICoreAudioBin();
        mAudioBlock = new SAMICoreBlock();
        mAudioBlock.dataType = SAMICoreDataType.SAMICoreDataType_AudioBin;
        mAudioBlock.numberAudioData = 1;
        mAudioBlock.audioData = new Object[]{mAudioBin};
        mAudioBlock.extra = "{\"force_vad\":false,\"touch_up\":false}";
        emit(callback, "LOG", "in-process SAMICore handle created session=" + sessionId + " taskId=" + param.taskId);
        return 0;
    }

    public synchronized int feedAudio(int sessionId, byte[] pcm) {
        if (sessionId != mActiveSessionId || mHandle == 0L || mBridge == null || pcm == null || pcm.length == 0) {
            return -1;
        }
        mAudioBin.audioData = pcm;
        return mBridge.Native_SAMICoreProcess(
                mHandle,
                SAMICoreIdentify.SAMICoreIdentify_Streaming_ASR_V2.getValue(),
                mAudioBlock,
                null);
    }

    public synchronized int stopGracefully(int sessionId) {
        if (sessionId != mActiveSessionId || mHandle == 0L || mBridge == null) {
            return -1;
        }
        return mBridge.Native_SAMICoreSetProperty(
                mHandle,
                SAMICorePropertyId.SAMICorePropertyId_ASR_Online_Wait_Stop_V2.getValue(),
                null);
    }

    public synchronized void destroy(int sessionId) {
        if (sessionId != 0 && sessionId != mActiveSessionId) return;
        destroyLocked();
    }

    private void destroyLocked() {
        long h = mHandle;
        SAMICoreHostBridge b = mBridge;
        mHandle = 0L;
        mBridge = null;
        mAudioBin = null;
        mAudioBlock = null;
        mCallback = null;
        if (h != 0L && b != null) {
            try {
                b.setListener(null);
            } catch (Throwable ignored) {
            }
            try {
                b.Native_SAMICoreDestroyHandle(h);
            } catch (Throwable ignored) {
            }
        }
    }

    private void onNativeEvent(
            int sessionId,
            SAMICoreCallBackEventType type,
            SAMICoreBlock block,
            Consumer<Object[]> callback) {
        if (sessionId != mActiveSessionId || type == null || block == null) return;
        Object first = (block.audioData != null && block.audioData.length > 0) ? block.audioData[0] : null;

        if (type == SAMICoreCallBackEventType.ASR_Started) {
            String taskId = (first instanceof SAMICoreServerEvent) ? ((SAMICoreServerEvent) first).taskId : "";
            emit(callback, "READY", sessionId, taskId != null ? taskId : "");
            return;
        }

        if (type == SAMICoreCallBackEventType.ASR_GetResulted) {
            if (!(first instanceof SAMICoreServerEvent)) return;
            SAMICoreServerEvent ev = (SAMICoreServerEvent) first;
            parseResultJson(sessionId, ev.textMsg, callback);
            return;
        }

        if (type == SAMICoreCallBackEventType.ASR_Finished) {
            mFinished = true;
            emit(callback, "FINISHED", sessionId);
            return;
        }

        if (type == SAMICoreCallBackEventType.ASR_Failed) {
            mFinished = true;
            int code = -1;
            String msg = "SERVER_ERROR";
            if (first instanceof SAMICoreServerEvent) {
                SAMICoreServerEvent ev = (SAMICoreServerEvent) first;
                code = ev.statusCode;
                msg = (ev.statusText != null && !ev.statusText.isEmpty())
                        ? ev.statusText
                        : ("SERVER_" + code);
            }
            emit(callback, "ERROR", sessionId, msg, code);
            return;
        }

        if (type == SAMICoreCallBackEventType.ASR_WebSocketStateChanged
                || type == SAMICoreCallBackEventType.WebSocketStateChanged) {
            if (first instanceof SAMICoreWebSocketConnectionEvent) {
                SAMICoreWebSocketConnectionEvent ws = (SAMICoreWebSocketConnectionEvent) first;
                emit(callback, "LOG", "ws state=" + ws.state + " msg=" + ws.textMsg);
                if (ws.state == 3 && !mFinished) {
                    mFinished = true;
                    emit(callback, "ERROR", sessionId, "NET_CLOSED", ws.state);
                }
            }
        }
    }

    private static void parseResultJson(int sessionId, String textMsg, Consumer<Object[]> callback) {
        if (textMsg == null || textMsg.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(textMsg);
            JSONArray results = root.optJSONArray("results");
            JSONObject rootExtra = root.optJSONObject("extra");

            if (rootExtra != null && rootExtra.optBoolean("deep_text_format_packet", false)) {
                JSONObject firstRes = (results != null && results.length() > 0) ? results.optJSONObject(0) : null;
                JSONObject resExtra = (firstRes != null) ? firstRes.optJSONObject("extra") : null;
                String event = (resExtra != null) ? resExtra.optString("deep_text_format_event", "") : "";
                String dataJson = (resExtra != null) ? resExtra.optString("deep_text_format_data", "") : "";
                String errStr = (resExtra != null && resExtra.has("deep_text_format_err") && !resExtra.isNull("deep_text_format_err"))
                        ? resExtra.optString("deep_text_format_err", "")
                        : "";
                if (!errStr.isEmpty()) {
                    emit(callback, "ORGANIZE", sessionId, "scene.error", "", Boolean.TRUE);
                    return;
                }
                String content = "";
                boolean noRewrite = false;
                if (!dataJson.isEmpty()) {
                    JSONObject dataObj = new JSONObject(dataJson);
                    content = dataObj.optString("content", "");
                    if (dataObj.has("no_rewrite") && !dataObj.isNull("no_rewrite")) {
                        noRewrite = dataObj.optBoolean("no_rewrite", false);
                    }
                }
                emit(callback, "ORGANIZE", sessionId, event, content, Boolean.valueOf(noRewrite));
                return;
            }

            if (results != null && results.length() > 0) {
                JSONObject r0 = results.optJSONObject(0);
                if (r0 != null && !r0.isNull("text")) {
                    String text = r0.optString("text", "");
                    boolean isFinish = r0.optBoolean("is_vad_finished", false);
                    if (!text.isEmpty()) {
                        emit(callback, "TEXT", sessionId, text, Boolean.valueOf(isFinish));
                    }
                }
            }
        } catch (Throwable t) {
            emit(callback, "LOG", "parseResultJson err: " + t.getMessage());
        }
    }

    private static void emit(Consumer<Object[]> cb, Object... args) {
        if (cb == null) return;
        try {
            cb.accept(args);
        } catch (Throwable ignored) {
        }
    }
}
