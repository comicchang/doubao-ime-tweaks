package com.ooxxcc.doubaoime;

import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Messenger;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Gboard 原生语音 UI + 豆包无头语音识别引擎接管器（作用域：com.google.android.inputmethod.latin）。
 *
 * <p>核心原则：
 * <ul>
 *   <li>完全不动 Gboard 任何按键与 UI（空格键、光标滑动、右上角麦克风、录音动画、停止按钮 100% 保持原版 Gboard）；</li>
 *   <li>彻底不切输入法、不在键盘之间跳来跳去；</li>
 *   <li>在 Gboard 内部 {@code SpeechRecognitionFacilitator}（{@code kki}）引擎工厂接缝处注入
 *       {@code SpeechRecognizer}（{@code kms}）动态代理：由 Gboard 前台采集 16kHz PCM 并驱动原生音量波纹，
 *       通过跨进程 {@link Messenger} 喂给后台静默运行的豆包 {@link DoubaoHeadlessAsrHost}（原生 {@code IAsr}/{@code SdkImpl}），
 *       再将豆包流式/最终文本封装为 Gboard 原生 {@code VoiceTranscription}（{@code aaks}/{@code aakw}）回调上屏。</li>
 * </ul>
 */
public final class GboardVoiceRelayHook {

    private static final String TAG = "GboardDoubaoAsr";
    /** 当前 Gboard 版本的 SpeechRecognitionFacilitator 混淆名，挂载前会做严格方法签名校验。 */
    private static final String FACILITATOR_CANDIDATE = "kki";

    private static final long BIND_TIMEOUT_MS = 2500L;
    private static final long STOP_GRACE_MS = 8500L;
    private static final int MAX_PENDING_PCM_FRAMES = 150; // ~6 秒预缓冲，防冷启丢首字

    private static volatile boolean sEnabled = false;
    private static volatile long sConfigRev = Long.MIN_VALUE;
    private static volatile String sSamiDid = "";
    private static volatile String sSamiIid = "";
    private static volatile String sSamiXttToken = "";
private static volatile boolean sOrganizingHint = true;
    private static volatile boolean sDirectCommit = true;
    private static volatile boolean sInProcess = false;
    private static volatile Object sImeService;
    private static volatile int sLastCommittedLen;
    private static volatile Context sAppContext;
    private static volatile ClassLoader sClassLoader;
    private static volatile String sModuleApkPath;

    // 动态解析并验真后的 Gboard 语音接口元数据
    private static volatile GboardVoiceBinding sBinding;

    // Gboard <-> 豆包跨进程 Messenger 状态
    private static volatile HandlerThread sIpcThread;
    private static volatile Handler sIpcHandler;
    private static volatile Messenger sClientMessenger;
    private static volatile Messenger sHostMessenger;
    private static final AtomicInteger sSessionSeq = new AtomicInteger(0);
    private static volatile ActiveSession sCurrentSession;

    private GboardVoiceRelayHook() {
    }

    public static void installHooks(ClassLoader cl, String moduleApkPath) {
        sClassLoader = cl;
        sModuleApkPath = moduleApkPath;
        try {
            refreshConfig();
            hookApplication();
            installFacilitatorHook(cl);
            // 预热：进程内引擎加载 + cronet engine 创建立即执行（幂等；会话复用），
            // 并让 engine 创建异常在进程启动即可见（无需语音会话）
            // 进程内 cronet engine 前置：以默认 loader 栈加载 libsscronet（默认 ns 已注入
            // Gboard lib 目录），其 JNI_OnLoad 的 FindClass("J.N") 命中默认 app loader
            //（Vector 已将模块类合入），native 方法注册成功。不要在模块隔离 loader 栈加载
            //（J.N 不在其自定义 ns，注册失败 → UnsatisfiedLinkError）。
            try {
                System.loadLibrary("sscronet");
                XposedBridge.log(MainHook.TAG + ": " + TAG + " sscronet loaded via default loader");
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " sscronet load err: " + t);
            }
            try {
                // 进程内发布全局 cronet 引擎槽（libttnet_publish.so 的 JNI_OnLoad 执行
                // dlopen+Cronet_Engine_Create+flag 清零+StartWithParams 序列），
                // 使 SAMICore initEngine 的 CanStartWithParams 命中 -> 进程内直跑（不依赖豆包进程）
                System.loadLibrary("ttnet_publish");
                XposedBridge.log(MainHook.TAG + ": " + TAG + " ttnet_publish loaded");
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " ttnet_publish load err: " + t);
            }
            try {
                if (sEnabled && sInProcess) {
                    StandaloneSamiBridge.ensureReady(sAppContext, cl, moduleApkPath);
                }
            } catch (Throwable ignored) {
            }
            XposedBridge.log(MainHook.TAG + ": " + TAG + " installed (enabled=" + sEnabled
                    + " modPath=" + (moduleApkPath != null) + ")");
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " installHooks err: " + t);
        }
    }

    private static void hookApplication() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context ctx = (Context) param.thisObject;
                            if (ctx != null) {
                                sAppContext = ctx.getApplicationContext();
                                try {
                                    if (sInProcess && sModuleApkPath != null) {
                                        StandaloneSamiBridge.ensureReady(
                                                sAppContext, sClassLoader, sModuleApkPath);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " hookApplication err: " + t);
        }
    }

    /** Gboard 进程内活跃 InputMethodService 实例（直上屏 commit 的通用宿主句柄）。 */
    private static void hookImeService(ClassLoader cl) {
        XC_MethodHook recorder = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                sImeService = param.thisObject;
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    android.inputmethodservice.InputMethodService.class,
                    "onCreate",
                    recorder);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " hookImeService(onCreate) err: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(
                    android.inputmethodservice.InputMethodService.class,
                    "onStartInput",
                    android.view.inputmethod.EditorInfo.class,
                    boolean.class,
                    recorder);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " hookImeService(onStartInput) err: " + t);
        }
    }

    private static void installFacilitatorHook(ClassLoader cl) {
        hookImeService(cl);
        GboardVoiceBinding binding = resolveBinding(cl);
        if (binding == null) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " SpeechRecognitionFacilitator signature mismatch; hook skipped");
            return;
        }
        sBinding = binding;

        // 1) Hook getRecognizerType(kmy) -> kmr：确保无 Google 服务/无离线包时 Gboard 仍认为语音就绪
        if (binding.getTypeMethod != null && binding.fallbackTypeEnum != null) {
            XposedBridge.hookMethod(binding.getTypeMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    refreshConfig();
                    if (!sEnabled) return;
                    param.setResult(binding.fallbackTypeEnum);
                }
            });
        }

        // 2) Hook getSpeechRecognizer(kmy) -> kms：返回我们的豆包引擎动态代理
        XposedBridge.hookMethod(binding.getRecognizerMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                refreshConfig();
                if (!sEnabled) return;
                captureContextFromFacilitator(param.thisObject);
                Object proxy = createRecognizerProxy(cl, binding);
                if (proxy != null) {
                    param.setResult(proxy);
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " supplied Doubao headless recognizer to Gboard UI");
                }
            }
        });

        XposedBridge.log(MainHook.TAG + ": " + TAG + " hooked " + binding.describe());
    }

    private static void captureContextFromFacilitator(Object facilitator) {
        if (sAppContext != null || facilitator == null) return;
        try {
            for (Field f : facilitator.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(facilitator);
                if (v instanceof Context) {
                    sAppContext = ((Context) v).getApplicationContext();
                    return;
                }
                if (v != null) {
                    for (Field sub : v.getClass().getDeclaredFields()) {
                        if (Context.class.isAssignableFrom(sub.getType())) {
                            sub.setAccessible(true);
                            Object c = sub.get(v);
                            if (c instanceof Context) {
                                sAppContext = ((Context) c).getApplicationContext();
                                return;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshConfig() {
        try {
            XSharedPreferences xsp = new XSharedPreferences(MainHook.MODULE_PKG, ConfigActivity.LOCAL_UI_PREF);
            xsp.reload();
            if (!xsp.getFile().canRead()) return;
            long rev = xsp.getLong("config_rev", -1L);
            if (rev == sConfigRev && sConfigRev != Long.MIN_VALUE) return;
            sEnabled = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, false);
            sSamiDid = xsp.getString(MainHook.KEY_SAMI_DEVICE_ID, "");
            sSamiIid = xsp.getString(MainHook.KEY_SAMI_INSTALL_ID, "");
            sSamiXttToken = xsp.getString(MainHook.KEY_SAMI_X_TT_TOKEN, "");
            sOrganizingHint = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_ORGANIZING_HINT, true);
            sDirectCommit = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_DIRECT_COMMIT, true);
            // 攻坚验证态：进程内引擎强制开启（用户裁定拒绝跨进程形态）
            sInProcess = true;
            if (sSamiDid == null || sSamiDid.isEmpty() || sSamiIid == null || sSamiIid.isEmpty()) {
                loadSamiFromFile();
            }
            sConfigRev = rev;
            XposedBridge.log(MainHook.TAG + ": " + TAG + " config rev=" + rev + " enabled=" + sEnabled
                    + " hasDid=" + (sSamiDid != null && !sSamiDid.isEmpty()));
        } catch (Throwable ignored) {
        }
    }

    /** Vector XSharedPreferences 进程缓存可能漏读新 key；直接读模块 world-readable 的 prefs XML 兜底。 */
    private static void loadSamiFromFile() {
        try {
            File f = new File("/data/user/0/" + MainHook.MODULE_PKG + "/shared_prefs/"
                    + ConfigActivity.LOCAL_UI_PREF + ".xml");
            if (!f.isFile() || !f.canRead()) return;
            byte[] bytes;
            try (FileInputStream in = new FileInputStream(f)) {
                java.io.ByteArrayOutputStream ba = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && ba.size() < 65536) {
                    ba.write(buf, 0, n);
                }
                bytes = ba.toByteArray();
            }
            String xml = new String(bytes, StandardCharsets.UTF_8);
            String did = extractPrefValue(xml, MainHook.KEY_SAMI_DEVICE_ID);
            String iid = extractPrefValue(xml, MainHook.KEY_SAMI_INSTALL_ID);
            String tok = extractPrefValue(xml, MainHook.KEY_SAMI_X_TT_TOKEN);
            if (did != null && !did.isEmpty()) sSamiDid = did;
            if (iid != null && !iid.isEmpty()) sSamiIid = iid;
            if (tok != null) sSamiXttToken = tok;
        } catch (Throwable ignored) {
        }
    }

    private static String extractPrefValue(String xml, String key) {
        String needle = "<string name=\"" + key + "\">";
        int idx = xml.indexOf(needle);
        if (idx < 0) return null;
        int start = idx + needle.length();
        int end = xml.indexOf("</string>", start);
        if (end <= start) return null;
        String v = xml.substring(start, end);
        return v.contains("&") ? v.replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<") : v;
    }

    private static synchronized void ensureIpc() {
        if (sIpcHandler != null) return;
        sIpcThread = new HandlerThread("gboard-doubao-asr-ipc");
        sIpcThread.start();
        sIpcHandler = new Handler(sIpcThread.getLooper(), GboardVoiceRelayHook::handleHostMessage);
        sClientMessenger = new Messenger(sIpcHandler);
    }

    private static void requestDoubaoBind(int sessionId) {
        Context ctx = sAppContext;
        if (ctx == null) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " bind skip: appContext null");
            return;
        }
        ensureIpc();
        try {
            Intent intent = new Intent(HeadlessAsrProtocol.ACTION_HEADLESS_ASR_BIND);
            intent.setComponent(new ComponentName(MainHook.TARGET_PKG, HeadlessAsrProtocol.DOUBAO_WAKE_RECEIVER));
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            intent.putExtra(HeadlessAsrProtocol.EXTRA_CLIENT_MESSENGER, sClientMessenger);
            intent.putExtra(HeadlessAsrProtocol.EXTRA_SESSION_ID, sessionId);
            ctx.sendBroadcast(intent);
            XposedBridge.log(MainHook.TAG + ": " + TAG + " sent wake/bind broadcast to Doubao session=" + sessionId);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " send bind broadcast err: " + t);
        }
    }

    private static boolean handleHostMessage(Message msg) {
        if (msg == null) return true;
        int sessionId = msg.arg1;
        ActiveSession session = sCurrentSession;
        switch (msg.what) {
            case HeadlessAsrProtocol.MSG_BOUND:
                if (msg.replyTo != null) {
                    sHostMessenger = msg.replyTo;
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " bound to Doubao host session=" + sessionId);
                    if (session != null && session.sessionId == sessionId) {
                        session.onHostBound(msg.replyTo);
                    }
                }
                return true;
            case HeadlessAsrProtocol.MSG_READY:
                if (session != null && session.sessionId == sessionId) {
                    session.onDoubaoReady();
                }
                return true;
            case HeadlessAsrProtocol.MSG_TEXT:
                if (session != null && session.sessionId == sessionId) {
                    Bundle d = msg.getData();
                    String text = (d != null) ? d.getString(HeadlessAsrProtocol.EXTRA_TEXT, "") : "";
                    boolean isFinish = (msg.arg2 == 1);
                    session.onDoubaoText(text, isFinish);
                }
                return true;
            case HeadlessAsrProtocol.MSG_FINISHED:
                if (session != null && session.sessionId == sessionId) {
                    session.onDoubaoFinished();
                }
                return true;
            case HeadlessAsrProtocol.MSG_ERROR:
                if (session != null && session.sessionId == sessionId) {
                    Bundle d = msg.getData();
                    String errName = (d != null) ? d.getString(HeadlessAsrProtocol.EXTRA_ERROR_NAME, "ERROR") : "ERROR";
                    session.onDoubaoError(errName, msg.arg2);
                }
                return true;
            case HeadlessAsrProtocol.MSG_ORGANIZE:
                if (session != null && session.sessionId == sessionId) {
                    Bundle d = msg.getData();
                    String event = (d != null) ? d.getString(HeadlessAsrProtocol.EXTRA_ORGANIZE_EVENT, "") : "";
                    String content = (d != null) ? d.getString(HeadlessAsrProtocol.EXTRA_ORGANIZE_CONTENT, "") : "";
                    boolean noRewrite = (msg.arg2 == 1)
                            || (d != null && d.getBoolean(HeadlessAsrProtocol.EXTRA_NO_REWRITE, false));
                    session.onDoubaoOrganize(event, content, noRewrite);
                }
                return true;
            default:
                return false;
        }
    }

    private static Object createRecognizerProxy(ClassLoader cl, final GboardVoiceBinding binding) {
        sLastCommittedLen = 0;
        final ActiveSession session = new ActiveSession(sSessionSeq.incrementAndGet(), binding);
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) {
                return "DoubaoHeadlessRecognizer#" + session.sessionId;
            }
            if (method.equals(binding.recogGetTypeMethod)) {
                return binding.fallbackTypeEnum;
            }
            if (method.equals(binding.recogStartMethod) && args != null && args.length == 3) {
                session.start(args[2]);
                return null;
            }
            if (method.equals(binding.recogRetryBatchMethod) && args != null && args.length == 4) {
                // 批量重试直接走实时会话或回调停止
                session.start(args[3]);
                return null;
            }
            if (method.equals(binding.recogStopListeningMethod)) {
                session.stopListening();
                return null;
            }
            if (method.equals(binding.recogStopRecognitionMethod) || method.equals(binding.recogShutdownMethod)) {
                session.cancel();
                return null;
            }
            if (method.getReturnType() == byte[].class) {
                return null;
            }
            return null;
        };
        return Proxy.newProxyInstance(cl, new Class<?>[]{binding.recognizerInterface}, handler);
    }

    /**
     * 单次语音识别会话：管理前台 AudioRecord、向豆包推送 PCM、回传 Gboard 原生 RecognizerCallback。
     */
    private static final class ActiveSession {
        final int sessionId;
        final GboardVoiceBinding binding;
        final HeadlessAsrProtocol.TextStreamTracker tracker = new HeadlessAsrProtocol.TextStreamTracker();
        final ArrayDeque<byte[]> pendingFrames = new ArrayDeque<>();

        volatile Object kmqCallback;
        volatile boolean running = false;
        volatile boolean recording = false;
        volatile boolean hostStarted = false;
        volatile boolean inProcessMode = false;
        volatile boolean recognizingNotified = false;
        volatile boolean finishedNotified = false;
        volatile ContentProviderClient providerClient;

        Thread audioThread;
        Runnable bindTimeoutTask;
        Runnable stopGraceTask;

        ActiveSession(int sessionId, GboardVoiceBinding binding) {
            this.sessionId = sessionId;
            this.binding = binding;
        }

        void start(Object kmq) {
            ActiveSession prev = sCurrentSession;
            if (prev != null && prev != this) {
                prev.cancel();
            }
            sCurrentSession = this;
            this.kmqCallback = kmq;
            this.running = true;
            this.recording = true;
            this.hostStarted = false;
            this.inProcessMode = false;
            this.recognizingNotified = false;
            this.finishedNotified = false;
            tracker.reset();
            synchronized (pendingFrames) {
                pendingFrames.clear();
            }

            ensureIpc();
            // 通知 Gboard 原生 UI 进入「启动成功 -> 正在聆听」状态（点亮麦克风光环）
            invokeNoArg(kmq, binding.cbOnStartSuccess);
            invokeNoArg(kmq, binding.cbOnListening);

            // 立刻启动前台 AudioRecord 采集 PCM，避免等待豆包解冻/建连期间吞掉前几个字
            startAudioCapture();

            // 优先在 Gboard 进程内直跑独立 SAMICore（免豆包进程、零冻结、零跨进程）；
            // 未打包本地 .so 时平滑回退到 ContentProvider 跨进程无头模式。
            scheduleBindTimeout();
            sIpcHandler.post(this::startEngine);
        }

        private void startEngine() {
            if (!running) return;
            // 进程内引擎默认关闭（TTNet engine 移植未完成，开启会崩）；跨进程豆包 headless 模式稳定可用。
            if (sInProcess && StandaloneSamiBridge.ensureReady(sAppContext, sClassLoader, sModuleApkPath)) {
                String did = resolveSamiDid();
                String iid = (sSamiIid != null && !sSamiIid.isEmpty()) ? sSamiIid : did;
                int ret = StandaloneSamiBridge.startSession(
                        sessionId, did, iid, sSamiXttToken, this::onStandaloneEvent);
                if (ret == 0) {
                    inProcessMode = true;
                    hostStarted = true;
                    cancelBindTimeout();
                    XposedBridge.log(MainHook.TAG + ": " + TAG
                            + " started IN-PROCESS SAMICore session=" + sessionId);
                    flushPendingFramesInProcess();
                    if (!recording) {
                        StandaloneSamiBridge.stopGracefully(sessionId);
                    }
                    return;
                }
                XposedBridge.log(MainHook.TAG + ": " + TAG
                        + " in-process SAMICore start failed ret=" + ret + ", fallback to provider");
            }
            connectViaProvider();
        }

        private String resolveSamiDid() {
            if (sSamiDid != null && !sSamiDid.isEmpty()) return sSamiDid;
            Context ctx = sAppContext;
            if (ctx != null) {
                try {
                    Bundle cfg = ctx.getContentResolver().call(
                            ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_GET_CONFIG, null, null);
                    if (cfg != null) {
                        String d = cfg.getString(MainHook.KEY_SAMI_DEVICE_ID, "");
                        String i = cfg.getString(MainHook.KEY_SAMI_INSTALL_ID, "");
                        String t = cfg.getString(MainHook.KEY_SAMI_X_TT_TOKEN, "");
                        if (d != null && !d.isEmpty()) {
                            sSamiDid = d;
                            sSamiIid = (i != null && !i.isEmpty()) ? i : d;
                            sSamiXttToken = (t != null) ? t : "";
                            return d;
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    String aid = android.provider.Settings.Secure.getString(
                            ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
                    if (aid != null && !aid.isEmpty()) {
                        long h1 = Math.abs((long) aid.hashCode());
                        long h2 = Math.abs((long) (aid + ":sami").hashCode());
                        return String.format(java.util.Locale.US, "73%08d%09d", h1 % 100000000L, h2 % 1000000000L);
                    }
                } catch (Throwable ignored) {
                }
            }
            return "7300000000000000001";
        }

        private void flushPendingFramesInProcess() {
            while (true) {
                byte[] frame;
                synchronized (pendingFrames) {
                    frame = pendingFrames.pollFirst();
                }
                if (frame == null) break;
                StandaloneSamiBridge.feedAudio(sessionId, frame);
            }
        }

        private void onStandaloneEvent(Object[] ev) {
            if (ev == null || ev.length == 0 || !(ev[0] instanceof String)) return;
            final String kind = (String) ev[0];
            if ("LOG".equals(kind)) {
                if (ev.length >= 2) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " [SAMI] " + ev[1]);
                }
                return;
            }
            if (ev.length < 2 || !(ev[1] instanceof Integer)) return;
            final int sid = (Integer) ev[1];
            if (sid != sessionId) return;
            Handler h = sIpcHandler;
            if (h == null) return;
            h.post(() -> {
                if (!running || sCurrentSession != ActiveSession.this) return;
                if ("READY".equals(kind)) {
                    onDoubaoReady();
                } else if ("TEXT".equals(kind) && ev.length >= 4) {
                    String txt = (ev[2] instanceof String) ? (String) ev[2] : "";
                    boolean isFin = Boolean.TRUE.equals(ev[3]);
                    onDoubaoText(txt, isFin);
                } else if ("ORGANIZE".equals(kind) && ev.length >= 5) {
                    String event = (ev[2] instanceof String) ? (String) ev[2] : "";
                    String content = (ev[3] instanceof String) ? (String) ev[3] : "";
                    boolean noRewrite = Boolean.TRUE.equals(ev[4]);
                    onDoubaoOrganize(event, content, noRewrite);
                } else if ("FINISHED".equals(kind)) {
                    onDoubaoFinished();
                } else if ("ERROR".equals(kind) && ev.length >= 4) {
                    String errName = (ev[2] instanceof String) ? (String) ev[2] : "ERROR";
                    int code = (ev[3] instanceof Integer) ? (Integer) ev[3] : -1;
                    onDoubaoError(errName, code);
                }
            });
        }

        private void connectViaProvider() {
            if (!running) return;
            Context ctx = sAppContext;
            if (ctx == null) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " provider connect skip: appContext null");
                failAndClose(binding.errNetworkEnum);
                return;
            }
            ContentProviderClient client = null;
            try {
                client = ctx.getContentResolver()
                        .acquireUnstableContentProviderClient(HeadlessAsrProtocol.DOUBAO_PROVIDER_AUTHORITY);
                if (client == null) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " acquireProvider returned null, fallback broadcast");
                    requestDoubaoBind(sessionId);
                    return;
                }
                if (!running) {
                    closeProviderQuietly(client);
                    return;
                }
                Bundle req = new Bundle();
                req.putInt(HeadlessAsrProtocol.EXTRA_SESSION_ID, sessionId);
                Bundle reply = client.call(
                        HeadlessAsrProtocol.PROVIDER_METHOD_BIND,
                        String.valueOf(sessionId),
                        req);
                Messenger host = (reply != null)
                        ? reply.getParcelable(HeadlessAsrProtocol.EXTRA_HOST_MESSENGER)
                        : null;
                if (host == null) {
                    closeProviderQuietly(client);
                    XposedBridge.log(MainHook.TAG + ": " + TAG
                            + " provider call returned no host messenger, fallback broadcast");
                    requestDoubaoBind(sessionId);
                    return;
                }
                if (!running) {
                    closeProviderQuietly(client);
                    return;
                }
                this.providerClient = client;
                sHostMessenger = host;
                XposedBridge.log(MainHook.TAG + ": " + TAG + " provider bound Doubao host session=" + sessionId);
                onHostBound(host);
            } catch (Throwable t) {
                closeProviderQuietly(client);
                XposedBridge.log(MainHook.TAG + ": " + TAG + " provider connect err: " + t);
                if (running) {
                    requestDoubaoBind(sessionId);
                }
            }
        }

        private void releaseProviderClient() {
            ContentProviderClient c = this.providerClient;
            this.providerClient = null;
            closeProviderQuietly(c);
        }

        private static void closeProviderQuietly(ContentProviderClient c) {
            if (c == null) return;
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }

        private void scheduleBindTimeout() {
            cancelBindTimeout();
            bindTimeoutTask = () -> {
                if (!running || hostStarted) return;
                XposedBridge.log(MainHook.TAG + ": " + TAG + " bind timeout session=" + sessionId);
                failAndClose(binding.errNetworkEnum);
            };
            sIpcHandler.postDelayed(bindTimeoutTask, BIND_TIMEOUT_MS);
        }

        private void cancelBindTimeout() {
            Runnable r = bindTimeoutTask;
            if (r != null && sIpcHandler != null) {
                sIpcHandler.removeCallbacks(r);
            }
            bindTimeoutTask = null;
        }

        void onHostBound(Messenger host) {
            if (!running) return;
            cancelBindTimeout();
            if (!hostStarted) {
                if (!sendStartToHost(host)) {
                    sHostMessenger = null;
                    requestDoubaoBind(sessionId);
                    scheduleBindTimeout();
                    return;
                }
                hostStarted = true;
            }
            flushPendingFrames(host);
            // 若绑定完成前用户已经点了停止，立刻发送 MSG_STOP
            if (!recording) {
                sendSimpleToHost(host, HeadlessAsrProtocol.MSG_STOP);
            }
        }

        private boolean sendStartToHost(Messenger host) {
            try {
                Message m = Message.obtain(null, HeadlessAsrProtocol.MSG_START, sessionId, 0);
                m.replyTo = sClientMessenger;
                Bundle b = new Bundle();
                b.putString(HeadlessAsrProtocol.EXTRA_CONTEXT_INFO, "");
                m.setData(b);
                host.send(m);
                return true;
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " sendStartToHost err: " + t.getMessage());
                return false;
            }
        }

        private void sendAudioToHost(Messenger host, byte[] pcm, int len) {
            try {
                Message m = Message.obtain(null, HeadlessAsrProtocol.MSG_AUDIO, sessionId, 0);
                Bundle b = new Bundle();
                b.putByteArray(HeadlessAsrProtocol.EXTRA_PCM_BYTES, pcm);
                b.putInt(HeadlessAsrProtocol.EXTRA_PCM_LEN, len);
                b.putBoolean(HeadlessAsrProtocol.EXTRA_FORCE_VAD, false);
                b.putBoolean(HeadlessAsrProtocol.EXTRA_TOUCH_UP, false);
                m.setData(b);
                host.send(m);
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " sendAudio err: " + t.getMessage());
                sHostMessenger = null;
            }
        }

        private void sendSimpleToHost(Messenger host, int what) {
            if (host == null) return;
            try {
                host.send(Message.obtain(null, what, sessionId, 0));
            } catch (Throwable ignored) {
            }
        }

        private void flushPendingFrames(Messenger host) {
            while (true) {
                byte[] frame;
                synchronized (pendingFrames) {
                    frame = pendingFrames.pollFirst();
                }
                if (frame == null) break;
                sendAudioToHost(host, frame, frame.length);
            }
        }

        private void startAudioCapture() {
            audioThread = new Thread(() -> {
                AudioRecord recorder = openAudioRecord();
                if (recorder == null) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " AudioRecord open failed session=" + sessionId);
                    sIpcHandler.post(() -> failAndClose(binding.errAudioEnum));
                    return;
                }
                byte[] buf = new byte[HeadlessAsrProtocol.FRAME_BYTES];
                try {
                    recorder.startRecording();
                    while (running && recording) {
                        int n = recorder.read(buf, 0, buf.length);
                        if (n <= 0) {
                            if (n < 0) break;
                            continue;
                        }
                        int level = HeadlessAsrProtocol.computeSpeechLevel(buf, n);
                        invokeIntArg(kmqCallback, binding.cbOnSpeechLevel, level);
                        if (!recognizingNotified && level >= 20) {
                            recognizingNotified = true;
                            invokeNoArg(kmqCallback, binding.cbOnRecognizing);
                        }

                        byte[] copy = new byte[n];
                        System.arraycopy(buf, 0, copy, 0, n);
                        if (hostStarted && inProcessMode) {
                            StandaloneSamiBridge.feedAudio(sessionId, copy);
                        } else {
                            Messenger host = sHostMessenger;
                            if (hostStarted && host != null) {
                                sendAudioToHost(host, copy, n);
                            } else {
                                synchronized (pendingFrames) {
                                    while (pendingFrames.size() >= MAX_PENDING_PCM_FRAMES) {
                                        pendingFrames.pollFirst();
                                    }
                                    pendingFrames.addLast(copy);
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " audio loop err: " + t.getMessage());
                } finally {
                    try {
                        recorder.stop();
                    } catch (Throwable ignored) {
                    }
                    try {
                        recorder.release();
                    } catch (Throwable ignored) {
                    }
                }
            }, "gboard-doubao-pcm-" + sessionId);
            audioThread.start();
        }

        private AudioRecord openAudioRecord() {
            int minBuf = AudioRecord.getMinBufferSize(
                    HeadlessAsrProtocol.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                minBuf = HeadlessAsrProtocol.FRAME_BYTES * 4;
            }
            int bufSize = Math.max(minBuf * 2, HeadlessAsrProtocol.FRAME_BYTES * 8);
            int[] sources = new int[]{
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
            };
            for (int src : sources) {
                try {
                    AudioRecord ar = new AudioRecord(
                            src,
                            HeadlessAsrProtocol.SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize);
                    if (ar.getState() == AudioRecord.STATE_INITIALIZED) {
                        return ar;
                    }
                    ar.release();
                } catch (Throwable t) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " AudioRecord src=" + src + " err: " + t.getMessage());
                }
            }
            return null;
        }

        void onDoubaoReady() {
            if (!running) return;
            XposedBridge.log(MainHook.TAG + ": " + TAG + " Doubao engine ready session=" + sessionId);
        }

        void onDoubaoText(String text, boolean isFinish) {
            if (!running) return;
            HeadlessAsrProtocol.TextStreamTracker.Emission em = tracker.onDoubaoText(text, isFinish);
            if (em == null) return;
            emitToGboard(em, false);
        }

        void onDoubaoOrganize(String event, String content, boolean noRewrite) {
            if (!running) return;
            HeadlessAsrProtocol.TextStreamTracker.Emission em =
                    tracker.onOrganizeEvent(event, content, noRewrite);
            if (em == null) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " organize event=" + event
                        + " len=" + (content == null ? -1 : content.length()) + " -> no emission");
                return;
            }
            if (!em.isFinal && sOrganizingHint) {
                em = new HeadlessAsrProtocol.TextStreamTracker.Emission("整理中… " + em.text, false);
            }
            XposedBridge.log(MainHook.TAG + ": " + TAG + " organize event=" + event
                    + " displayLen=" + em.text.length());
            emitToGboard(em, true);
        }

        private void emitToGboard(HeadlessAsrProtocol.TextStreamTracker.Emission em, boolean replaceLast) {
            Object kmq = kmqCallback;
            if (kmq == null || em == null || em.text == null || em.text.isEmpty()) return;
            if (sDirectCommit) {
                if (em.isFinal) {
                    // 直上屏：结束时一次性提交输入框；不发 final 候选（Gboard 原生会自动 commit 候选 → 两遍）
                    commitFinal(em.text);
                    return;
                }
                // 说话期间：实时候选（Gboard 原生语音候选；不碰 editor —— 会话内编辑会打断）
                if (!recognizingNotified) {
                    recognizingNotified = true;
                    invokeNoArg(kmq, binding.cbOnRecognizing);
                }
                Object proto = binding.buildTranscription(em.text, false);
                if (proto != null) {
                    invokeObjArg(kmq, binding.cbOnTranscription, proto);
                }
                return;
            }
            if (!recognizingNotified) {
                recognizingNotified = true;
                invokeNoArg(kmq, binding.cbOnRecognizing);
            }
            Object proto = binding.buildTranscription(em.text, em.isFinal);
            if (proto != null) {
                invokeObjArg(kmq, binding.cbOnTranscription, proto);
            }
        }

        /** 结束提交：一次性 commitText 最终文本进输入框（会话已结束，不再打断）。 */
        private void commitFinal(String text) {
            if (text == null || text.isEmpty()) return;
            try {
                Object ims = sImeService;
                Object ic = null;
                if (ims != null) {
                    java.lang.reflect.Method gci = ims.getClass().getMethod("getCurrentInputConnection");
                    ic = gci.invoke(ims);
                }
                if (ic == null) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " commitFinal: no active input connection");
                    return;
                }
                java.lang.reflect.Method cm = ic.getClass().getMethod("commitText", CharSequence.class, int.class);
                cm.invoke(ic, text, 1);
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " commitFinal err: " + t);
            }
        }

        void stopListening() {
            if (!running) return;
            recording = false;
            interruptAudioThread();
            if (hostStarted && inProcessMode) {
                if (sIpcHandler != null) {
                    sIpcHandler.post(() -> StandaloneSamiBridge.stopGracefully(sessionId));
                }
                scheduleStopGraceTimeout();
                return;
            }
            Messenger host = sHostMessenger;
            if (hostStarted && host != null) {
                dispatchStopToHost(host);
                scheduleStopGraceTimeout();
            } else {
                finishNormally();
            }
        }

        private void dispatchStopToHost(final Messenger host) {
            final ContentProviderClient client = this.providerClient;
            if (client != null && sIpcHandler != null) {
                // 优先走同步 ContentProvider.call 发送停止信号，避免系统省电冻结吞掉 oneway Messenger
                sIpcHandler.post(() -> {
                    try {
                        Bundle reply = client.call(
                                HeadlessAsrProtocol.PROVIDER_METHOD_STOP,
                                String.valueOf(sessionId),
                                null);
                        if (reply != null) {
                            return;
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(MainHook.TAG + ": " + TAG + " provider stop err: " + t.getMessage());
                    }
                    sendSimpleToHost(host, HeadlessAsrProtocol.MSG_STOP);
                });
            } else {
                sendSimpleToHost(host, HeadlessAsrProtocol.MSG_STOP);
            }
        }

        private void scheduleStopGraceTimeout() {
            cancelStopGraceTimeout();
            stopGraceTask = () -> {
                if (running && !finishedNotified) {
                    XposedBridge.log(MainHook.TAG + ": " + TAG + " stop grace timeout session=" + sessionId
                            + (tracker.hasEmittedAny()
                            ? ""
                            : " (no text emitted — check if OEM/HyperOS freezer froze com.bytedance.android.doubaoime; set battery policy to noRestrict)"));
                    finishNormally();
                }
            };
            sIpcHandler.postDelayed(stopGraceTask, STOP_GRACE_MS);
        }

        private void cancelStopGraceTimeout() {
            Runnable r = stopGraceTask;
            if (r != null && sIpcHandler != null) {
                sIpcHandler.removeCallbacks(r);
            }
            stopGraceTask = null;
        }

        void onDoubaoFinished() {
            if (!running) return;
            finishNormally();
        }

        void onDoubaoError(String errName, int code) {
            if (!running) return;
            XposedBridge.log(MainHook.TAG + ": " + TAG + " Doubao error session=" + sessionId
                    + " err=" + errName + " code=" + code);
            // 若已经出过字，先把尾字落盘再结束，不要白白报错清掉
            HeadlessAsrProtocol.TextStreamTracker.Emission tail = tracker.flushPendingAsFinal();
            if (tail != null) {
                emitToGboard(tail, true);
            }
            if (tracker.hasEmittedAny()) {
                finishNormally();
            } else {
                failAndClose(binding.errNetworkEnum);
            }
        }

        private void finishNormally() {
            if (finishedNotified) return;
            finishedNotified = true;
            running = false;
            recording = false;
            cancelBindTimeout();
            cancelStopGraceTimeout();
            interruptAudioThread();
            releaseProviderClient();
            if (inProcessMode && sIpcHandler != null) {
                sIpcHandler.post(() -> StandaloneSamiBridge.destroySession(sessionId));
            }

            HeadlessAsrProtocol.TextStreamTracker.Emission tail = tracker.flushPendingAsFinal();
            if (tail != null) {
                emitToGboard(tail, true);
            }
            Object kmq = kmqCallback;
            invokeNoArg(kmq, binding.cbOnStopListening);
            invokeNoArg(kmq, binding.cbOnStopRecognition);
            if (sCurrentSession == this) {
                sCurrentSession = null;
            }
        }

        private void failAndClose(Object errEnum) {
            if (finishedNotified) return;
            finishedNotified = true;
            running = false;
            recording = false;
            cancelBindTimeout();
            cancelStopGraceTimeout();
            interruptAudioThread();
            releaseProviderClient();
            if (inProcessMode && sIpcHandler != null) {
                sIpcHandler.post(() -> StandaloneSamiBridge.destroySession(sessionId));
            }
            Object kmq = kmqCallback;
            if (errEnum != null && binding.cbOnError != null) {
                invokeObjArg(kmq, binding.cbOnError, errEnum);
            } else {
                invokeNoArg(kmq, binding.cbOnStartFailure);
            }
            invokeNoArg(kmq, binding.cbOnStopRecognition);
            if (sCurrentSession == this) {
                sCurrentSession = null;
            }
        }

        void cancel() {
            boolean wasRunning = running;
            running = false;
            recording = false;
            finishedNotified = true;
            cancelBindTimeout();
            cancelStopGraceTimeout();
            interruptAudioThread();
            releaseProviderClient();
            if (wasRunning && hostStarted) {
                if (inProcessMode && sIpcHandler != null) {
                    sIpcHandler.post(() -> StandaloneSamiBridge.destroySession(sessionId));
                } else {
                    sendSimpleToHost(sHostMessenger, HeadlessAsrProtocol.MSG_CANCEL);
                }
            }
            synchronized (pendingFrames) {
                pendingFrames.clear();
            }
            if (sCurrentSession == this) {
                sCurrentSession = null;
            }
        }

        private void interruptAudioThread() {
            Thread t = audioThread;
            if (t != null && t != Thread.currentThread()) {
                t.interrupt();
            }
        }
    }

    private static void invokeNoArg(Object target, Method m) {
        if (target == null || m == null) return;
        try {
            m.invoke(target);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " invoke " + m.getName() + " err: " + t.getMessage());
        }
    }

    private static void invokeIntArg(Object target, Method m, int val) {
        if (target == null || m == null) return;
        try {
            m.invoke(target, val);
        } catch (Throwable ignored) {
        }
    }

    private static void invokeObjArg(Object target, Method m, Object arg) {
        if (target == null || m == null) return;
        try {
            m.invoke(target, arg);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " invoke " + m.getName() + " err: " + t.getMessage());
        }
    }

    /**
     * 运行期经签名验真的 Gboard 语音引擎接口集合。
     */
    private static final class GboardVoiceBinding {
        Class<?> facilitatorClass;
        Method getTypeMethod;         // kki.b(kmy) -> kmr
        Method getRecognizerMethod;   // kki.c(kmy) -> kms

        Class<?> recognizerInterface; // kms
        Method recogGetTypeMethod;    // kms.a() -> kmr
        Method recogStartMethod;      // kms.l(kmy, klw, kmq)
        Method recogRetryBatchMethod; // kms.k(byte[], kmy, klw, kmq)
        Method recogStopListeningMethod; // kms.g(sbi)
        Method recogStopRecognitionMethod; // kms.h()
        Method recogShutdownMethod;   // kms.e()

        Class<?> callbackInterface;   // kmq
        Method cbOnListening;         // a()
        Method cbOnError;             // b(kmp)
        Method cbOnRecognizing;       // d()
        Method cbOnSpeechLevel;       // e(int)
        Method cbOnStartFailure;      // f()
        Method cbOnStartSuccess;      // g()
        Method cbOnStopListening;     // h()
        Method cbOnStopRecognition;   // i()
        Method cbOnTranscription;     // j(aaks)

        Object fallbackTypeEnum;      // kmr.b (FALLBACK_ON_DEVICE)
        Object errAudioEnum;          // kmp.a (AUDIO)
        Object errNetworkEnum;        // kmp.b (NETWORK)

        // VoiceTranscription (aaks) & TranscriptionPart (aakw) 反射构造器
        Constructor<?> aaksCtor;
        Method aaksEnsureMutable;     // aaks.b()
        Field aaksListField;          // aaks.b (List<aakw>)
        Constructor<?> aakwCtor;
        Field aakwBitmaskField;       // aakw.b (int)
        Field aakwTextField;          // aakw.c (String)
        Field aakwIsFinalField;       // aakw.d (boolean)

        Object buildTranscription(String text, boolean isFinal) {
            try {
                Object part = aakwCtor.newInstance();
                if (aakwBitmaskField != null) {
                    aakwBitmaskField.setInt(part, 3); // bit0=text, bit1=isFinal
                }
                aakwTextField.set(part, text);
                aakwIsFinalField.setBoolean(part, isFinal);

                Object container = aaksCtor.newInstance();
                aaksEnsureMutable.invoke(container);
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) aaksListField.get(container);
                if (list == null) return null;
                list.add(part);
                return container;
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " buildTranscription err: " + t);
                return null;
            }
        }

        String describe() {
            return facilitatorClass.getName() + "." + getRecognizerMethod.getName()
                    + " -> " + recognizerInterface.getName()
                    + " cb=" + callbackInterface.getName()
                    + " proto=" + aaksCtor.getDeclaringClass().getName()
                    + "/" + aakwCtor.getDeclaringClass().getName();
        }
    }

    private static GboardVoiceBinding resolveBinding(ClassLoader cl) {
        try {
            Class<?> facCls = XposedHelpers.findClass(FACILITATOR_CANDIDATE, cl);
            if (facCls == null) return null;

            GboardVoiceBinding b = new GboardVoiceBinding();
            b.facilitatorClass = facCls;

            // 在 kki 上按签名找 start(kmy, klw, kmq)、c(kmy)->kms、b(kmy)->kmr
            Method startInternal = null;
            for (Method m : facCls.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!Modifier.isStatic(m.getModifiers())
                        && m.getReturnType() == void.class
                        && pt.length == 3
                        && pt[2].isInterface()) {
                    startInternal = m;
                    break;
                }
            }
            if (startInternal == null) return null;
            Class<?> kmyCls = startInternal.getParameterTypes()[0];
            Class<?> klwCls = startInternal.getParameterTypes()[1];
            Class<?> kmqCls = startInternal.getParameterTypes()[2];
            b.callbackInterface = kmqCls;

            for (Method m : facCls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0] == kmyCls) {
                    Class<?> rt = m.getReturnType();
                    if (rt.isInterface()) {
                        b.getRecognizerMethod = m;
                        b.recognizerInterface = rt;
                    } else if (!rt.isPrimitive() && rt != Object.class && rt != String.class) {
                        b.getTypeMethod = m;
                    }
                }
            }
            if (b.getRecognizerMethod == null || b.recognizerInterface == null) return null;

            // 校验 kms 接口方法
            for (Method m : b.recognizerInterface.getMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 0 && m.getReturnType() != void.class && m.getReturnType() != byte[].class) {
                    b.recogGetTypeMethod = m;
                } else if (pt.length == 3 && pt[0] == kmyCls && pt[1] == klwCls && pt[2] == kmqCls) {
                    b.recogStartMethod = m;
                } else if (pt.length == 4 && pt[0] == byte[].class && pt[1] == kmyCls && pt[2] == klwCls && pt[3] == kmqCls) {
                    b.recogRetryBatchMethod = m;
                } else if (pt.length == 1 && m.getReturnType() == void.class) {
                    b.recogStopListeningMethod = m;
                } else if (pt.length == 0 && m.getReturnType() == void.class) {
                    if ("h".equals(m.getName())) {
                        b.recogStopRecognitionMethod = m;
                    } else if ("e".equals(m.getName())) {
                        b.recogShutdownMethod = m;
                    }
                }
            }
            if (b.recogStartMethod == null || b.recogGetTypeMethod == null) return null;

            // 解析 kmr.b (FALLBACK_ON_DEVICE)
            Class<?> kmrCls = b.recogGetTypeMethod.getReturnType();
            b.fallbackTypeEnum = resolvePseudoEnumField(kmrCls, "b");
            if (b.fallbackTypeEnum == null) {
                b.fallbackTypeEnum = resolveFirstStaticOfType(kmrCls);
            }

            // 解析 kmq 接口的 10 个回调方法
            b.cbOnListening = findDeclaredNoArg(kmqCls, "a");
            b.cbOnRecognizing = findDeclaredNoArg(kmqCls, "d");
            b.cbOnStartFailure = findDeclaredNoArg(kmqCls, "f");
            b.cbOnStartSuccess = findDeclaredNoArg(kmqCls, "g");
            b.cbOnStopListening = findDeclaredNoArg(kmqCls, "h");
            b.cbOnStopRecognition = findDeclaredNoArg(kmqCls, "i");
            for (Method m : kmqCls.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0] == int.class) {
                    b.cbOnSpeechLevel = m;
                } else if (pt.length == 1 && "b".equals(m.getName())) {
                    b.cbOnError = m;
                    Class<?> kmpCls = pt[0];
                    b.errAudioEnum = resolvePseudoEnumField(kmpCls, "a");
                    b.errNetworkEnum = resolvePseudoEnumField(kmpCls, "b");
                } else if (pt.length == 1 && "j".equals(m.getName())) {
                    b.cbOnTranscription = m;
                }
            }
            if (b.cbOnTranscription == null || b.cbOnStartSuccess == null || b.cbOnListening == null) {
                return null;
            }

            // 解析 aaks 和 aakw 构造器与字段
            Class<?> aaksCls = b.cbOnTranscription.getParameterTypes()[0];
            b.aaksCtor = aaksCls.getDeclaredConstructor();
            b.aaksCtor.setAccessible(true);
            b.aaksEnsureMutable = aaksCls.getDeclaredMethod("b");
            b.aaksEnsureMutable.setAccessible(true);
            for (Field f : aaksCls.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && List.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    b.aaksListField = f;
                    break;
                }
            }
            if (b.aaksListField == null) return null;

            Class<?> aakwCls = XposedHelpers.findClass("aakw", cl);
            if (aakwCls == null) return null;
            b.aakwCtor = aakwCls.getDeclaredConstructor();
            b.aakwCtor.setAccessible(true);
            b.aakwBitmaskField = aakwCls.getDeclaredField("b");
            b.aakwBitmaskField.setAccessible(true);
            b.aakwTextField = aakwCls.getDeclaredField("c");
            b.aakwTextField.setAccessible(true);
            b.aakwIsFinalField = aakwCls.getDeclaredField("d");
            b.aakwIsFinalField.setAccessible(true);

            // 启动前自检构造一次 aaks，确保零运行时反射惊喜
            if (b.buildTranscription("ok", true) == null) return null;
            return b;
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " resolveBinding err: " + t);
            return null;
        }
    }

    private static Method findDeclaredNoArg(Class<?> cls, String name) {
        try {
            Method m = cls.getDeclaredMethod(name);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object resolvePseudoEnumField(Class<?> cls, String fieldName) {
        try {
            Field f = cls.getDeclaredField(fieldName);
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == cls) {
                f.setAccessible(true);
                return f.get(null);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object resolveFirstStaticOfType(Class<?> cls) {
        try {
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == cls) {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v != null) return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
