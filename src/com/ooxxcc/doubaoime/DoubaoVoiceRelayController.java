package com.ooxxcc.doubaoime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 豆包侧语音接力控制器（作用域：com.bytedance.android.doubaoime）。
 *
 * <p>当 Gboard 通过 {@link GboardVoiceRelayHook} 切换到豆包时：
 * <ol>
 *   <li>接收显式前台广播 {@link MainHook#ACTION_VOICE_RELAY_ARM}（按 {@code relay_token} 去重，
 *       彻底绕开 Android 11+ 包可见性对 {@link ConfigProvider} 的拦截）；</li>
 *   <li>键盘视图就绪后消费令牌并发送 {@code miui.intent.action.START_IME_VOICE_INPUT}
 *       （带 {@code FLAG_RECEIVER_FOREGROUND}）立即拉起豆包原生语音 UI；</li>
 *   <li>识别文本上屏后静默 900ms、或语音面板关闭时，自动切回 Gboard；</li>
 *   <li>键盘隐藏/换输入时清空会话，绝不影响后续手动使用豆包。</li>
 * </ol>
 */
public final class DoubaoVoiceRelayController {

    private static final String TAG = "DoubaoVoiceRelay";

    private static final String MIUI_VOICE_ACTION = "miui.intent.action.START_IME_VOICE_INPUT";

    private static final long CONSUME_DELAY_MS = 100L;
    private static final long FALLBACK_CLICK_DELAY_MS = 350L;
    private static final long QUIET_CHECK_DELAY_MS = VoiceRelayState.QUIET_RETURN_DEBOUNCE_MS + 50L;

    private static final String[] VOICE_VIEW_MARKERS = {
            "语音", "麦克风", "voice", "asr", "mic_", "_mic", "microphone"
    };

    private static final VoiceRelayState STATE = new VoiceRelayState();
    private static volatile WeakReference<InputMethodService> sServiceRef = new WeakReference<>(null);

    private static volatile boolean sSessionActive = false;
    private static volatile int sSessionGen = 0;
    private static volatile boolean sAutoReturn = true;
    private static volatile boolean sFallbackClicked = false;
    private static volatile boolean sComposingSeen = false;
    private static volatile Integer sBaseBoardType = null;
    private static volatile String sLastAcceptedToken = null;

    private static volatile Class<?> sJniClass;
    private static volatile boolean sHooksInstalled = false;
    private static volatile boolean sArmReceiverRegistered = false;

    private DoubaoVoiceRelayController() {
    }

    public static void installHooks(ClassLoader cl) {
        if (sHooksInstalled) return;
        try {
            hookImeLifecycle(cl);
            hookTextCommits(cl);
            hookBoardTypeChanged(cl);
            sHooksInstalled = true;
            MainHook.logTrace(TAG + " hooks installed in doubao");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " install err: " + t);
        }
    }

    // --------------------------------------------------------- arm broadcast rx

    private static synchronized void ensureArmReceiverRegistered(Context ctx) {
        if (sArmReceiverRegistered || ctx == null) return;
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        try {
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !MainHook.ACTION_VOICE_RELAY_ARM.equals(intent.getAction())) {
                        return;
                    }
                    String returnId = intent.getStringExtra(ConfigProvider.EXTRA_RETURN_IME_ID);
                    String trigger = intent.getStringExtra(ConfigProvider.EXTRA_TRIGGER_SOURCE);
                    String token = intent.getStringExtra("relay_token");
                    // 安全护栏：仅接受回程目标为 Gboard 的桥接广播
                    if (returnId == null || !returnId.startsWith(MainHook.GBOARD_PKG + "/")) {
                        return;
                    }
                    if (token != null && token.equals(sLastAcceptedToken)) {
                        return;
                    }
                    sLastAcceptedToken = token;
                    STATE.arm(returnId, trigger, SystemClock.uptimeMillis());
                    MainHook.logTrace(TAG + " armed via broadcast trigger=" + trigger
                            + " token=" + token);
                    InputMethodService svc = sServiceRef.get();
                    if (svc != null && svc.isInputViewShown() && !sSessionActive) {
                        scheduleConsume(svc);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(MainHook.ACTION_VOICE_RELAY_ARM);
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(rx, filter);
            }
            sArmReceiverRegistered = true;
            MainHook.logTrace(TAG + " arm broadcast receiver registered");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " register arm receiver err: " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private static void hookImeLifecycle(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "onCreate", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof InputMethodService)) return;
                            InputMethodService svc = (InputMethodService) param.thisObject;
                            sServiceRef = new WeakReference<>(svc);
                            ensureArmReceiverRegistered(svc);
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook onCreate err: " + t.getMessage());
        }

        XC_MethodHook onViewShown = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof InputMethodService)) return;
                InputMethodService svc = (InputMethodService) param.thisObject;
                sServiceRef = new WeakReference<>(svc);
                ensureArmReceiverRegistered(svc);
                scheduleConsume(svc);
            }
        };

        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "onStartInputView", EditorInfo.class, boolean.class,
                    onViewShown);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook onStartInputView err: " + t.getMessage());
        }
        try {
            Class<?> imeCls = XposedHelpers.findClass(
                    "com.bytedance.android.doubaoime.ImeService", cl);
            for (Method m : imeCls.getDeclaredMethods()) {
                if (!"onStartInputView".equals(m.getName()) || m.getParameterTypes().length != 2) {
                    continue;
                }
                m.setAccessible(true);
                XposedBridge.hookMethod(m, onViewShown);
            }
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook concrete ImeService err: " + t.getMessage());
        }
        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "onWindowShown", onViewShown);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook onWindowShown err: " + t.getMessage());
        }

        XC_MethodHook onFinish = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (sSessionActive) {
                    MainHook.logTrace(TAG + " session cleared by input view finish");
                }
                endSession();
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "onFinishInputView", boolean.class, onFinish);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook onFinishInputView err: " + t.getMessage());
        }
        try {
            XposedHelpers.findAndHookMethod(InputMethodService.class, "onFinishInput", onFinish);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook onFinishInput err: " + t.getMessage());
        }
    }

    private static void scheduleConsume(final InputMethodService svc) {
        if (svc == null || sSessionActive) return;
        MainHook.getMainHandler().postDelayed(() -> tryConsumeAndStart(svc), CONSUME_DELAY_MS);
    }

    private static void tryConsumeAndStart(final InputMethodService svc) {
        if (sSessionActive) return;
        long now = SystemClock.uptimeMillis();

        String returnImeId = null;
        String triggerSource = null;

        // 主通道：消费广播写入的本地待执行令牌
        VoiceRelayState.Pending local = STATE.consumePending(now);
        if (local != null) {
            returnImeId = local.returnImeId;
            triggerSource = local.triggerSource;
        } else {
            // 辅通道：兜底查询 ConfigProvider（若可用）
            try {
                Bundle resp = svc.getContentResolver().call(
                        ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_CONSUME_VOICE_RELAY,
                        null, null);
                if (resp != null && resp.getBoolean(ConfigProvider.EXTRA_ARMED, false)) {
                    returnImeId = resp.getString(ConfigProvider.EXTRA_RETURN_IME_ID);
                    triggerSource = resp.getString(ConfigProvider.EXTRA_TRIGGER_SOURCE);
                }
            } catch (Throwable ignored) {
            }
        }

        if (returnImeId == null || returnImeId.isEmpty()) return;

        sAutoReturn = readAutoReturn(svc);
        if (!STATE.startSession(returnImeId, now)) return;

        sSessionGen++;
        sSessionActive = true;
        sFallbackClicked = false;
        sComposingSeen = false;
        sBaseBoardType = currentBoardType(svc.getClass().getClassLoader());
        MainHook.logTrace(TAG + " relay session start return=" + returnImeId
                + " trigger=" + triggerSource + " autoReturn=" + sAutoReturn);

        sendVoiceBroadcast(svc);
        scheduleFallbackClick(sSessionGen);
    }

    private static boolean readAutoReturn(InputMethodService svc) {
        try {
            XSharedPreferences xsp = new XSharedPreferences(
                    MainHook.MODULE_PKG, ConfigActivity.LOCAL_UI_PREF);
            xsp.reload();
            if (xsp.getFile().canRead()) {
                return xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, true);
            }
        } catch (Throwable ignored) {
        }
        try {
            Bundle cfg = svc.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_GET_CONFIG, null, null);
            if (cfg != null) {
                return cfg.getBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, true);
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static void sendVoiceBroadcast(InputMethodService svc) {
        try {
            Intent i = new Intent(MIUI_VOICE_ACTION);
            i.setPackage(MainHook.TARGET_PKG);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            svc.sendBroadcast(i);
            MainHook.logTrace(TAG + " voice broadcast sent");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " voice broadcast err: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------ fallback click

    private static void scheduleFallbackClick(final int gen) {
        MainHook.getMainHandler().postDelayed(() -> {
            if (!sSessionActive || gen != sSessionGen || sFallbackClicked) return;
            if (STATE.hasCommittedText()) return;
            Integer now = currentBoardType(serviceClassLoader());
            if (sBaseBoardType == null || now == null) {
                MainHook.logTrace(TAG + " board type unobservable, skip fallback");
                return;
            }
            if (!now.equals(sBaseBoardType)) {
                MainHook.logTrace(TAG + " voice panel launched by broadcast, skip fallback");
                return;
            }
            sFallbackClicked = true;
            View root = imeRootView();
            View button = findVoiceButton(root);
            if (button == null) {
                MainHook.logTrace(TAG + " fallback voice button not found");
                return;
            }
            try {
                button.performClick();
                MainHook.logTrace(TAG + " fallback voice button clicked");
            } catch (Throwable t) {
                MainHook.logTrace(TAG + " fallback click err: " + t.getMessage());
            }
        }, FALLBACK_CLICK_DELAY_MS);
    }

    private static ClassLoader serviceClassLoader() {
        InputMethodService svc = sServiceRef.get();
        return svc == null ? null : svc.getClass().getClassLoader();
    }

    private static View imeRootView() {
        InputMethodService svc = sServiceRef.get();
        if (svc == null) return null;
        try {
            if (svc.getWindow() == null || svc.getWindow().getWindow() == null) return null;
            return svc.getWindow().getWindow().getDecorView();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View findVoiceButton(View root) {
        if (root == null) return null;
        return scanVoiceButton(root, 0, new int[]{400});
    }

    private static View scanVoiceButton(View v, int depth, int[] budget) {
        if (v == null || depth > 12 || budget[0] <= 0) return null;
        budget[0]--;
        if (v.getVisibility() == View.VISIBLE && v.isShown() && v.isClickable()
                && isVoiceLabel(v)) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = scanVoiceButton(g.getChildAt(i), depth + 1, budget);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static boolean isVoiceLabel(View v) {
        String desc = v.getContentDescription() == null
                ? null : v.getContentDescription().toString();
        if (matchesVoice(desc)) return true;
        try {
            int id = v.getId();
            if (id != View.NO_ID) {
                return matchesVoice(v.getResources().getResourceEntryName(id));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean matchesVoice(String s) {
        if (s == null || s.isEmpty()) return false;
        String lower = s.toLowerCase(Locale.ROOT);
        for (String marker : VOICE_VIEW_MARKERS) {
            if (lower.contains(marker)) return true;
        }
        return false;
    }

    // ----------------------------------------------------------- text commits

    private static void hookTextCommits(ClassLoader cl) {
        String[] candidates = {
                "com.bytedance.android.input.editor.InputConnectionWrapper",
                "com.android.internal.inputmethod.IInputConnectionWrapper",
                "com.android.internal.view.IInputConnectionWrapper",
                "android.inputmethodservice.IInputConnectionWrapper"
        };
        int hooked = 0;
        for (String name : candidates) {
            try {
                Class<?> cls = XposedHelpers.findClass(name, cl);
                hooked += hookConnectionObservation(cls);
            } catch (Throwable ignored) {
            }
        }
        if (hooked == 0) {
            MainHook.logTrace(TAG + " text commit hook unavailable in this host version");
        } else {
            MainHook.logTrace(TAG + " text commit observation installed: " + hooked);
        }
    }

    private static int hookConnectionObservation(Class<?> cls) {
        int hooked = 0;
        for (Method m : cls.getDeclaredMethods()) {
            String name = m.getName();
            final boolean isCommit = "commitText".equals(name);
            final boolean isComposing = "setComposingText".equals(name);
            final boolean isFinish = "finishComposingText".equals(name);
            if (!isCommit && !isComposing && !isFinish) continue;
            try {
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sSessionActive) return;
                        long now = SystemClock.uptimeMillis();
                        if (isCommit) {
                            String text = firstCharSequence(param.args);
                            if (text != null && !text.trim().isEmpty()) {
                                STATE.onCommitText(text, now);
                                scheduleQuietCheck(sSessionGen);
                            }
                        } else if (isComposing) {
                            String text = firstCharSequence(param.args);
                            sComposingSeen = text != null && !text.trim().isEmpty();
                        } else if (isFinish && sComposingSeen) {
                            sComposingSeen = false;
                            STATE.onCommitText("composing", now);
                            scheduleQuietCheck(sSessionGen);
                        }
                    }
                });
                hooked++;
            } catch (Throwable ignored) {
            }
        }
        return hooked;
    }

    private static String firstCharSequence(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof CharSequence) return a.toString();
        }
        return null;
    }

    // ------------------------------------------------------- panel / auto return

    private static void hookBoardTypeChanged(ClassLoader cl) {
        Class<?> jni;
        try {
            jni = XposedHelpers.findClass("com.bytedance.android.doubaoime.KeyboardJni", cl);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " KeyboardJni unavailable: " + t.getMessage());
            return;
        }
        sJniClass = jni;
        for (Method m : jni.getDeclaredMethods()) {
            if (!"onKeyboardBoardTypeChanged".equals(m.getName())) continue;
            try {
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sSessionActive || !STATE.hasCommittedText()) return;
                        STATE.onVoicePanelClosed(SystemClock.uptimeMillis());
                        maybeReturn(sSessionGen);
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void scheduleQuietCheck(final int gen) {
        MainHook.getMainHandler().postDelayed(() -> maybeReturn(gen), QUIET_CHECK_DELAY_MS);
    }

    private static void maybeReturn(int gen) {
        if (!sSessionActive || gen != sSessionGen) return;
        long now = SystemClock.uptimeMillis();
        if (!STATE.shouldReturnNow(now)) return;
        String returnImeId = STATE.activeReturnImeId(now);
        boolean autoReturn = sAutoReturn;
        endSession();
        if (!autoReturn || returnImeId == null) {
            MainHook.logTrace(TAG + " auto return disabled, stay in doubao");
            return;
        }
        switchBack(returnImeId);
    }

    private static void switchBack(String returnImeId) {
        InputMethodService svc = sServiceRef.get();
        if (svc == null) {
            MainHook.logTrace(TAG + " service gone, cannot return");
            return;
        }
        try {
            svc.switchInputMethod(returnImeId);
            MainHook.logTrace(TAG + " returned to " + returnImeId);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " return err: " + t.getMessage());
        }
    }

    private static void endSession() {
        sSessionActive = false;
        sSessionGen++;
        sFallbackClicked = false;
        sComposingSeen = false;
        sBaseBoardType = null;
        STATE.clear();
    }

    private static Integer currentBoardType(ClassLoader cl) {
        try {
            Class<?> jni = sJniClass;
            if (jni == null && cl != null) {
                jni = XposedHelpers.findClass(
                        "com.bytedance.android.doubaoime.KeyboardJni", cl);
                sJniClass = jni;
            }
            if (jni == null) return null;
            Object inst = XposedHelpers.callStaticMethod(jni, "getKeyboardJni");
            if (inst == null) return null;
            Object type = XposedHelpers.callMethod(inst, "getCurrentKbdType");
            return (type instanceof Integer) ? (Integer) type : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isSessionActive() {
        return sSessionActive;
    }
}
