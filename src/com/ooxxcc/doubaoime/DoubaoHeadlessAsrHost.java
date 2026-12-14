package com.ooxxcc.doubaoime;

import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Messenger;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.json.JSONObject;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 豆包侧无头（Headless）语音识别引擎宿主（运行在 com.bytedance.android.doubaoime 主进程）。
 *
 * <p>完全不弹豆包键盘 UI、不切输入法：
 * <ol>
 *   <li>通过 Hook 豆包主进程已导出的 {@code MIPushMessageHandler.onReceive} 接收来自 Gboard 的显式唤醒广播
 *       {@link HeadlessAsrProtocol#ACTION_HEADLESS_ASR_BIND}，即使豆包进程此前被冷杀也可零 UI 静默拉起；</li>
 *   <li>与 Gboard 交换双向 {@link Messenger} 后，直接驱动豆包原生无头接口
 *       {@code com.bytedance.android.input.common.asr.api.IAsr}（{@code SdkImpl} / {@code SAMICore}），
 *       保留 100% 原生账号鉴权、云端 SeedASR、离线兜底与 {@code TypeMode.SMART} + {@code deepTextFormatV2}；</li>
 *   <li>接收 Gboard 前台采集的 16kHz PCM 音频块，将流式识别结果与最终文本实时通过 Messenger 回传 Gboard。</li>
 * </ol>
 */
public final class DoubaoHeadlessAsrHost {

    private static final String TAG = "DoubaoHeadlessAsr";
    private static final String IASR_CLASS = "com.bytedance.android.input.common.asr.api.IAsr";
    private static final String IASR_CB_CLASS = "com.bytedance.android.input.common.asr.api.IAsr$a";
    private static final String IASR_COMPANION_CLASS = "com.bytedance.android.input.common.asr.api.IAsr$b";
    private static final String IASR_STARTINFO_CLASS = "com.bytedance.android.input.common.asr.api.IAsr$c";
    private static final String IASR_TYPE_CLASS = "com.bytedance.android.input.common.asr.api.IAsr$Type";
    private static final String IASR_TYPEMODE_CLASS = "com.bytedance.android.input.common.asr.api.IAsr$TypeMode";
    private static final long STOP_FINISH_TIMEOUT_MS = 8000L;

    private static volatile ClassLoader sClassLoader;
    private static volatile HandlerThread sWorkerThread;
    private static volatile Handler sWorkerHandler;
    private static volatile Messenger sHostMessenger;
    private static volatile boolean sDynamicReceiverRegistered = false;
    private static final CountDownLatch sAppReadyLatch = new CountDownLatch(1);

    /** 用于在 SdkImpl.e(null, startInfo) 构造会话载体 (b6.b) 时注入我们的 IAsr.a 动态代理。 */
    private static final ThreadLocal<Object> sPendingCallback = new ThreadLocal<>();
    private static volatile boolean sSessionHolderHooked = false;
    private static volatile boolean sAsrInited = false;

    private static volatile int sActiveSessionId = 0;
    private static volatile Messenger sActiveClient = null;
    private static volatile Object sActiveCallbackProxy = null;
    private static volatile Object sActiveIAsr = null;
    private static volatile Runnable sStopTimeoutTask = null;

    private DoubaoHeadlessAsrHost() {
    }

    public static void installHooks(ClassLoader cl) {
        sClassLoader = cl;
        ensureWorker();
        hookBindProvider();
        hookWakeReceiver(cl);
    }

    /**
     * 通过豆包主进程已导出的 {@code SecShareDataProvider.call} 提供同步 Binder 握手入口：
     * 1. ContentResolver/ContentProviderClient 调用会自动穿透并解冻 HyperOS Greezer 后台冻结，
     *    若豆包进程被杀也能零 UI 同步拉起；
     * 2. Gboard 在单次录音期间持有 ContentProviderClient，系统自动提升豆包进程优先级防止说到一半被冻住；
     * 3. 仅放行 Gboard / 自身 / root+shell（用于本地诊断），拒绝无关第三方应用调用。
     */
    private static void hookBindProvider() {
        try {
            XposedHelpers.findAndHookMethod(
                    ContentProvider.class,
                    "call",
                    String.class,
                    String.class,
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject == null) return;
                            if (!HeadlessAsrProtocol.DOUBAO_PROVIDER_CLASS.equals(
                                    param.thisObject.getClass().getName())) {
                                return;
                            }
                            Object methodObj = param.args[0];
                            boolean isBind = HeadlessAsrProtocol.PROVIDER_METHOD_BIND.equals(methodObj);
                            boolean isStop = HeadlessAsrProtocol.PROVIDER_METHOD_STOP.equals(methodObj);
                            if (!isBind && !isStop) {
                                return;
                            }
                            ContentProvider provider = (ContentProvider) param.thisObject;
                            String callingPkg = null;
                            try {
                                callingPkg = provider.getCallingPackage();
                            } catch (Throwable ignored) {
                            }
                            int callingUid = Binder.getCallingUid();
                            boolean allowed = MainHook.GBOARD_PKG.equals(callingPkg)
                                    || MainHook.TARGET_PKG.equals(callingPkg)
                                    || callingUid == 0
                                    || callingUid == 2000;
                            if (!allowed) {
                                MainHook.logTrace(TAG + " provider call rejected caller=" + callingPkg
                                        + " uid=" + callingUid);
                                param.setResult(null);
                                return;
                            }
                            ensureWorker();
                            int sessionId = parseIntSafe(param.args[1]);
                            if (isStop) {
                                Message stopMsg = Message.obtain(null, HeadlessAsrProtocol.MSG_STOP, sessionId, 0);
                                sWorkerHandler.sendMessage(stopMsg);
                                Bundle reply = new Bundle();
                                reply.putInt(HeadlessAsrProtocol.EXTRA_SESSION_ID, sessionId);
                                param.setResult(reply);
                                MainHook.logTrace(TAG + " provider stop caller=" + callingPkg
                                        + " session=" + sessionId);
                                return;
                            }
                            Bundle reply = new Bundle();
                            reply.putParcelable(HeadlessAsrProtocol.EXTRA_HOST_MESSENGER, sHostMessenger);
                            reply.putInt(HeadlessAsrProtocol.EXTRA_SESSION_ID, sessionId);
                            param.setResult(reply);
                            MainHook.logTrace(TAG + " provider bound caller=" + callingPkg
                                    + " session=" + sessionId);
                        }
                    });
            MainHook.logTrace(TAG + " bind provider hooked: " + HeadlessAsrProtocol.DOUBAO_PROVIDER_AUTHORITY);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hookBindProvider err: " + t);
        }
    }

    private static int parseIntSafe(Object arg) {
        if (!(arg instanceof String)) return 0;
        try {
            return Integer.parseInt((String) arg);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 在 Application.onCreate 之后释放冷启门闩并注册动态接收器。 */
    public static void registerDynamicReceiver(Context ctx) {
        sAppReadyLatch.countDown();
        if (ctx == null || sDynamicReceiverRegistered) return;
        sDynamicReceiverRegistered = true;
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    handleBindIntent(intent);
                }
            };
            IntentFilter filter = new IntentFilter(HeadlessAsrProtocol.ACTION_HEADLESS_ASR_BIND);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
            MainHook.logTrace(TAG + " dynamic bind receiver registered");
        } catch (Throwable t) {
            sDynamicReceiverRegistered = false;
            MainHook.logTrace(TAG + " registerDynamicReceiver err: " + t.getMessage());
        }
    }

    private static synchronized void ensureWorker() {
        if (sWorkerHandler != null) return;
        sWorkerThread = new HandlerThread("xdoubao-headless-asr");
        sWorkerThread.start();
        sWorkerHandler = new Handler(sWorkerThread.getLooper(), DoubaoHeadlessAsrHost::handleClientMessage);
        sHostMessenger = new Messenger(sWorkerHandler);
    }

    private static void hookWakeReceiver(ClassLoader cl) {
        try {
            final Class<?> rxCls = XposedHelpers.findClass(HeadlessAsrProtocol.DOUBAO_WAKE_RECEIVER, cl);
            // MIPushMessageHandler 的 onReceive 声明在父类 PushMessageReceiver 上，需通过 getMethod 沿继承链查找
            Method onReceive = rxCls.getMethod("onReceive", Context.class, Intent.class);
            XposedBridge.hookMethod(
                    onReceive,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!rxCls.isInstance(param.thisObject)) return;
                            Intent intent = (Intent) param.args[1];
                            if (intent == null) return;
                            if (HeadlessAsrProtocol.ACTION_HEADLESS_ASR_BIND.equals(intent.getAction())) {
                                // 截断不走原 MiPush 逻辑，零副作用
                                param.setResult(null);
                                handleBindIntent(intent);
                            }
                        }
                    });
            MainHook.logTrace(TAG + " wake receiver hooked: "
                    + onReceive.getDeclaringClass().getName() + ".onReceive");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hookWakeReceiver err: " + t);
        }
    }

    private static void handleBindIntent(Intent intent) {
        if (intent == null) return;
        try {
            ensureWorker();
            Messenger client = intent.getParcelableExtra(HeadlessAsrProtocol.EXTRA_CLIENT_MESSENGER);
            int sessionId = intent.getIntExtra(HeadlessAsrProtocol.EXTRA_SESSION_ID, 0);
            if (client == null) {
                MainHook.logTrace(TAG + " bind intent missing client messenger");
                return;
            }
            Message reply = Message.obtain(null, HeadlessAsrProtocol.MSG_BOUND, sessionId, 0);
            reply.replyTo = sHostMessenger;
            client.send(reply);
            MainHook.logTrace(TAG + " bound to Gboard client session=" + sessionId);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " handleBindIntent err: " + t);
        }
    }

    private static boolean handleClientMessage(Message msg) {
        if (msg == null) return true;
        int sessionId = msg.arg1;
        switch (msg.what) {
            case HeadlessAsrProtocol.MSG_START:
                handleStart(sessionId, msg.replyTo, msg.getData());
                return true;
            case HeadlessAsrProtocol.MSG_AUDIO:
                handleAudio(sessionId, msg.getData());
                return true;
            case HeadlessAsrProtocol.MSG_STOP:
                handleStop(sessionId);
                return true;
            case HeadlessAsrProtocol.MSG_CANCEL:
                handleCancel(sessionId);
                return true;
            default:
                return false;
        }
    }

    private static void handleStart(int sessionId, Messenger client, Bundle data) {
        if (client == null) return;
        cancelStopTimeout();
        // 先清理旧会话，避免残留占用
        if (sActiveIAsr != null && sActiveCallbackProxy != null) {
            try {
                XposedHelpers.callMethod(sActiveIAsr, "f", sActiveCallbackProxy);
            } catch (Throwable ignored) {
            }
        }
        sActiveSessionId = sessionId;
        sActiveClient = client;

        try {
            // 冷启通过 ContentProvider 拉起时，等待 Application.onCreate 完成再初始化 IAsr/SAMICore
            sAppReadyLatch.await(1500L, TimeUnit.MILLISECONDS);
            ClassLoader cl = sClassLoader;
            if (cl == null) {
                sendError(client, sessionId, "CLASSLOADER_NULL", -1);
                return;
            }
            Object iAsr = resolveSdkIAsr(cl);
            if (iAsr == null) {
                sendError(client, sessionId, "IASR_UNAVAILABLE", -2);
                return;
            }
            ensureSessionHolderHooked(cl, iAsr.getClass());
            if (!sAsrInited) {
                try {
                    XposedHelpers.callMethod(iAsr, "c", true);
                    sAsrInited = true;
                } catch (Throwable t) {
                    MainHook.logTrace(TAG + " iAsr.c(true) err: " + t);
                }
            }

            Object cbProxy = createCallbackProxy(cl, sessionId, client);
            Object startInfo = buildStartInfo(cl, data);

            sActiveIAsr = iAsr;
            sActiveCallbackProxy = cbProxy;

            Method startMethod = findStartMethod(iAsr.getClass());
            if (startMethod == null) {
                sendError(client, sessionId, "START_METHOD_NOT_FOUND", -3);
                return;
            }

            sPendingCallback.set(cbProxy);
            try {
                startMethod.invoke(iAsr, null, startInfo);
            } finally {
                sPendingCallback.remove();
            }
            MainHook.logTrace(TAG + " headless IAsr started session=" + sessionId);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " handleStart err: " + t);
            sendError(client, sessionId, t.getClass().getSimpleName() + ":" + t.getMessage(), -4);
        }
    }

    private static void handleAudio(int sessionId, Bundle data) {
        if (sessionId != sActiveSessionId || data == null) return;
        Object iAsr = sActiveIAsr;
        Object cb = sActiveCallbackProxy;
        if (iAsr == null || cb == null) return;
        byte[] pcm = data.getByteArray(HeadlessAsrProtocol.EXTRA_PCM_BYTES);
        int len = data.getInt(HeadlessAsrProtocol.EXTRA_PCM_LEN, pcm != null ? pcm.length : 0);
        boolean forceVad = data.getBoolean(HeadlessAsrProtocol.EXTRA_FORCE_VAD, false);
        boolean touchUp = data.getBoolean(HeadlessAsrProtocol.EXTRA_TOUCH_UP, false);
        if (pcm == null || len <= 0) return;
        try {
            XposedHelpers.callMethod(iAsr, "b", cb, pcm, len, forceVad, touchUp);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " feedAudio err: " + t.getMessage());
        }
    }

    private static void handleStop(final int sessionId) {
        if (sessionId != sActiveSessionId) return;
        final Object iAsr = sActiveIAsr;
        final Object cb = sActiveCallbackProxy;
        final Messenger client = sActiveClient;
        if (iAsr == null || cb == null) {
            sendFinished(client, sessionId);
            return;
        }
        try {
            // 调用 i(IAsr.a) 触发 SAMICorePropertyId_ASR_Online_Wait_Stop_V2 优雅等待最终润色文本
            XposedHelpers.callMethod(iAsr, "i", cb);
            MainHook.logTrace(TAG + " graceful stop requested session=" + sessionId);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " iAsr.i err: " + t.getMessage());
            try {
                XposedHelpers.callMethod(iAsr, "f", cb);
            } catch (Throwable ignored) {
            }
            sendFinished(client, sessionId);
            return;
        }

        cancelStopTimeout();
        sStopTimeoutTask = () -> {
            if (sActiveSessionId == sessionId && sActiveCallbackProxy == cb) {
                MainHook.logTrace(TAG + " stop timeout -> force finish session=" + sessionId);
                try {
                    XposedHelpers.callMethod(iAsr, "f", cb);
                } catch (Throwable ignored) {
                }
                clearIfCurrent(sessionId, cb);
                sendFinished(client, sessionId);
            }
        };
        sWorkerHandler.postDelayed(sStopTimeoutTask, STOP_FINISH_TIMEOUT_MS);
    }

    private static void handleCancel(int sessionId) {
        if (sessionId != sActiveSessionId) return;
        cancelStopTimeout();
        Object iAsr = sActiveIAsr;
        Object cb = sActiveCallbackProxy;
        sActiveCallbackProxy = null;
        sActiveClient = null;
        if (iAsr != null && cb != null) {
            try {
                XposedHelpers.callMethod(iAsr, "f", cb);
                MainHook.logTrace(TAG + " session cancelled session=" + sessionId);
            } catch (Throwable t) {
                MainHook.logTrace(TAG + " cancel err: " + t.getMessage());
            }
        }
    }

    private static void cancelStopTimeout() {
        Runnable r = sStopTimeoutTask;
        if (r != null && sWorkerHandler != null) {
            sWorkerHandler.removeCallbacks(r);
        }
        sStopTimeoutTask = null;
    }

    private static void clearIfCurrent(int sessionId, Object cb) {
        if (sActiveSessionId == sessionId && sActiveCallbackProxy == cb) {
            cancelStopTimeout();
            sActiveCallbackProxy = null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object resolveSdkIAsr(ClassLoader cl) throws Exception {
        Class<?> typeCls = XposedHelpers.findClass(IASR_TYPE_CLASS, cl);
        Object sdkType = Enum.valueOf((Class<Enum>) typeCls, "SDK");
        Class<?> companionCls = XposedHelpers.findClass(IASR_COMPANION_CLASS, cl);
        for (Method m : companionCls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == typeCls) {
                m.setAccessible(true);
                Object instance = m.invoke(null, sdkType);
                if (instance != null) return instance;
            }
        }
        // 兜底：通过 IAsr 静态字段 f5321a / a 实例调用
        Class<?> iAsrCls = XposedHelpers.findClass(IASR_CLASS, cl);
        for (Field f : iAsrCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == companionCls) {
                f.setAccessible(true);
                Object comp = f.get(null);
                if (comp != null) {
                    for (Method m : companionCls.getDeclaredMethods()) {
                        if (m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == typeCls) {
                            m.setAccessible(true);
                            return m.invoke(comp, sdkType);
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * 定位 SdkImpl 内部会话载体类（如 b6.b，持有一个类型为 IAsr$a 的字段），并 Hook 其构造以注入我们的代理回调。
     */
    private static synchronized void ensureSessionHolderHooked(ClassLoader cl, Class<?> sdkImplCls) {
        if (sSessionHolderHooked) return;
        try {
            Class<?> cbInterface = XposedHelpers.findClass(IASR_CB_CLASS, cl);
            Class<?> holderCls = null;
            Field cbField = null;

            for (Field f : sdkImplCls.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft.getName().startsWith("java.") || ft.getName().startsWith("android.")) {
                    continue;
                }
                Field matchField = findIAsrCallbackField(ft, cbInterface);
                if (matchField != null) {
                    holderCls = ft;
                    cbField = matchField;
                    break;
                }
            }

            if (holderCls == null || cbField == null) {
                MainHook.logTrace(TAG + " session holder class not found on " + sdkImplCls.getName());
                return;
            }
            final Field targetField = cbField;
            targetField.setAccessible(true);
            for (Constructor<?> ctor : holderCls.getDeclaredConstructors()) {
                XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object pending = sPendingCallback.get();
                        if (pending != null) {
                            try {
                                targetField.set(param.thisObject, pending);
                            } catch (Throwable t) {
                                MainHook.logTrace(TAG + " inject holder cb err: " + t);
                            }
                        }
                    }
                });
            }
            sSessionHolderHooked = true;
            MainHook.logTrace(TAG + " hooked session holder " + holderCls.getName() + "." + targetField.getName());
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " ensureSessionHolderHooked err: " + t);
        }
    }

    private static Field findIAsrCallbackField(Class<?> cls, Class<?> cbInterface) {
        try {
            for (Field f : cls.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == cbInterface) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findStartMethod(Class<?> sdkImplCls) {
        for (Method m : sdkImplCls.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if ("e".equals(m.getName()) && pt.length == 2
                    && IASR_STARTINFO_CLASS.equals(pt[1].getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        // 兜底：按第二个参数类型为 IAsr$c 查找
        for (Method m : sdkImplCls.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 2 && IASR_STARTINFO_CLASS.equals(pt[1].getName())) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object buildStartInfo(ClassLoader cl, Bundle data) throws Exception {
        Class<?> startInfoCls = XposedHelpers.findClass(IASR_STARTINFO_CLASS, cl);
        Class<?> typeModeCls = XposedHelpers.findClass(IASR_TYPEMODE_CLASS, cl);
        Object smartMode = Enum.valueOf((Class<Enum>) typeModeCls, "SMART");
        String ctxInfo = (data != null) ? data.getString(HeadlessAsrProtocol.EXTRA_CONTEXT_INFO, "") : "";
        if (ctxInfo == null) ctxInfo = "";
        for (Constructor<?> c : startInfoCls.getDeclaredConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 6
                    && pt[0] == String.class
                    && pt[1] == String.class
                    && pt[2] == typeModeCls
                    && pt[3] == boolean.class
                    && List.class.isAssignableFrom(pt[4])
                    && pt[5] == Boolean.class) {
                c.setAccessible(true);
                // deepTextFormatV2 = true 开启豆包原版智能标点与口语润色排版
                return c.newInstance(ctxInfo, "tool", smartMode, false, Collections.emptyList(), Boolean.TRUE);
            }
        }
        Constructor<?> defCtor = startInfoCls.getDeclaredConstructor();
        defCtor.setAccessible(true);
        return defCtor.newInstance();
    }

    private static Object createCallbackProxy(ClassLoader cl, final int sessionId, final Messenger client) throws Exception {
        Class<?> cbInterface = XposedHelpers.findClass(IASR_CB_CLASS, cl);
        final Object[] selfHolder = new Object[1];
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) {
                return "HeadlessAsrCallback#" + sessionId;
            }
            if (sessionId != sActiveSessionId) {
                return null;
            }
            if ("c".equals(name) && args != null && args.length == 2) {
                // onSuccess(taskId, createHandle)
                MainHook.logTrace(TAG + " onReady session=" + sessionId + " taskId=" + args[0]);
                sendSimple(client, HeadlessAsrProtocol.MSG_READY, sessionId, 0);
            } else if ("o".equals(name) && args != null && args.length >= 5) {
                // onText(String text, boolean isFinish, long startTime, boolean isVad, boolean isOffline, ...)
                String text = (args[0] instanceof String) ? (String) args[0] : "";
                boolean isFinish = Boolean.TRUE.equals(args[1]);
                boolean isVad = Boolean.TRUE.equals(args[3]);
                boolean isOffline = Boolean.TRUE.equals(args[4]);
                if (isFinish || isOffline) {
                    MainHook.logTrace(TAG + " onText session=" + sessionId
                            + " len=" + text.length()
                            + " finish=" + isFinish
                            + " vad=" + isVad
                            + " offline=" + isOffline);
                }
                sendText(client, sessionId, text, isFinish, isVad, isOffline);
            } else if ("g".equals(name) && args != null && args.length >= 3) {
                // onOrganize(event, dataJson, errStr, firstPktLatency, latency) — deep_text_format_v2 AI 润色/去口水词
                String event = (args[0] instanceof String) ? (String) args[0] : "";
                String dataJson = (args[1] instanceof String) ? (String) args[1] : "";
                String errStr = (args[2] instanceof String) ? (String) args[2] : null;
                handleOrganizeCallback(client, sessionId, event, dataJson, errStr);
            } else if ("k".equals(name)) {
                // onFinished()
                MainHook.logTrace(TAG + " onFinished session=" + sessionId);
                clearIfCurrent(sessionId, selfHolder[0]);
                sendFinished(client, sessionId);
            } else if ("i".equals(name) && args != null && args.length == 2) {
                // onFail(ErrorType, int code)
                String errName = (args[0] != null) ? args[0].toString() : "UNKNOWN";
                int code = (args[1] instanceof Integer) ? (Integer) args[1] : -1;
                MainHook.logTrace(TAG + " onError session=" + sessionId + " err=" + errName + " code=" + code);
                clearIfCurrent(sessionId, selfHolder[0]);
                sendError(client, sessionId, errName, code);
            }
            return null;
        };
        Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{cbInterface}, handler);
        selfHolder[0] = proxy;
        return proxy;
    }

    private static void sendSimple(Messenger client, int what, int sessionId, int arg2) {
        if (client == null) return;
        try {
            client.send(Message.obtain(null, what, sessionId, arg2));
        } catch (Throwable ignored) {
        }
    }

    private static void sendText(Messenger client, int sessionId, String text,
                                 boolean isFinish, boolean isVad, boolean isOffline) {
        if (client == null) return;
        try {
            Message m = Message.obtain(null, HeadlessAsrProtocol.MSG_TEXT, sessionId, isFinish ? 1 : 0);
            Bundle b = new Bundle();
            b.putString(HeadlessAsrProtocol.EXTRA_TEXT, text != null ? text : "");
            b.putBoolean(HeadlessAsrProtocol.EXTRA_IS_VAD, isVad);
            b.putBoolean(HeadlessAsrProtocol.EXTRA_IS_OFFLINE, isOffline);
            m.setData(b);
            client.send(m);
        } catch (Throwable ignored) {
        }
    }

    private static void handleOrganizeCallback(
            Messenger client, int sessionId, String event, String dataJson, String errStr) {
        if (errStr != null && !errStr.isEmpty()) {
            MainHook.logTrace(TAG + " onOrganize err session=" + sessionId
                    + " event=" + event + " err=" + errStr);
            sendOrganize(client, sessionId, "scene.error", "", true);
            return;
        }
        String content = "";
        boolean noRewrite = false;
        if (dataJson != null && !dataJson.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(dataJson);
                content = obj.optString("content", "");
                if (obj.has("no_rewrite") && !obj.isNull("no_rewrite")) {
                    noRewrite = obj.optBoolean("no_rewrite", false);
                }
            } catch (Throwable t) {
                // ["DONE"] 等数组形态 = 流结束哨兵：保留 event、空 content
                String trimmed = dataJson.trim();
                if (!trimmed.startsWith("[")) {
                    MainHook.logTrace(TAG + " parse organize json err: " + t.getMessage());
                }
            }
        }
        if ("scene.completed".equals(event) || "scene.error".equals(event) || "abort".equals(event)
                || noRewrite) {
            MainHook.logTrace(TAG + " onOrganize session=" + sessionId
                    + " event=" + event
                    + " len=" + content.length()
                    + " noRewrite=" + noRewrite);
        }
        sendOrganize(client, sessionId, event, content, noRewrite);
    }

    private static void sendOrganize(
            Messenger client, int sessionId, String event, String content, boolean noRewrite) {
        if (client == null) return;
        try {
            Message m = Message.obtain(null, HeadlessAsrProtocol.MSG_ORGANIZE, sessionId, noRewrite ? 1 : 0);
            Bundle b = new Bundle();
            b.putString(HeadlessAsrProtocol.EXTRA_ORGANIZE_EVENT, event != null ? event : "");
            b.putString(HeadlessAsrProtocol.EXTRA_ORGANIZE_CONTENT, content != null ? content : "");
            b.putBoolean(HeadlessAsrProtocol.EXTRA_NO_REWRITE, noRewrite);
            m.setData(b);
            client.send(m);
        } catch (Throwable ignored) {
        }
    }

    private static void sendFinished(Messenger client, int sessionId) {
        sendSimple(client, HeadlessAsrProtocol.MSG_FINISHED, sessionId, 0);
    }

    private static void sendError(Messenger client, int sessionId, String errName, int code) {
        if (client == null) return;
        try {
            Message m = Message.obtain(null, HeadlessAsrProtocol.MSG_ERROR, sessionId, code);
            Bundle b = new Bundle();
            b.putString(HeadlessAsrProtocol.EXTRA_ERROR_NAME, errName != null ? errName : "ERROR");
            m.setData(b);
            client.send(m);
        } catch (Throwable ignored) {
        }
    }
}
