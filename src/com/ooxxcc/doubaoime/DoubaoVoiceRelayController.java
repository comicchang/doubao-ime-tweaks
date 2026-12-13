package com.ooxxcc.doubaoime;

import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 豆包侧语音接力控制器（作用域：com.bytedance.android.doubaoime）。
 *
 * <p>当 Gboard 通过 {@link GboardVoiceRelayHook} 切换到豆包并留下一次性回程令牌时：
 * <ol>
 *   <li>键盘视图弹起后 120ms 内消费令牌，开启 {@link VoiceRelayState} 会话；</li>
 *   <li>发送 HyperOS 官方语音广播 {@code miui.intent.action.START_IME_VOICE_INPUT}
 *       自动开麦；350ms 后若语音面板未拉起，则在 IME 根视图树内兜底点击语音键一次；</li>
 *   <li>识别文本上屏后静默 900ms、或语音面板关闭时，自动切回 Gboard；</li>
 *   <li>键盘隐藏/换输入时清空会话，绝不影响后续手动使用豆包。</li>
 * </ol>
 */
public final class DoubaoVoiceRelayController {

    private static final String TAG = "DoubaoVoiceRelay";

    /** HyperOS 官方语音输入广播（与 InputMethodBottomManager 完全一致）。 */
    private static final String MIUI_VOICE_ACTION = "miui.intent.action.START_IME_VOICE_INPUT";

    /** 等待新键盘窗口就绪后再消费令牌，避免窗口尚未创建导致广播失效。 */
    private static final long CONSUME_DELAY_MS = 120L;
    /** 广播发出后等待语音面板拉起的兜底窗口。 */
    private static final long FALLBACK_CLICK_DELAY_MS = 350L;
    /** 静默收尾检查点（略大于状态机 debounce，避免边界抖动）。 */
    private static final long QUIET_CHECK_DELAY_MS = VoiceRelayState.QUIET_RETURN_DEBOUNCE_MS + 50L;

    private static final String[] VOICE_VIEW_MARKERS = {
            "语音", "麦克风", "voice", "asr", "mic_", "_mic", "microphone"
    };

    private static final VoiceRelayState STATE = new VoiceRelayState();
    private static volatile WeakReference<InputMethodService> sServiceRef = new WeakReference<>(null);

    /** 会话活跃快速门（避免每次按键都进状态机锁）。 */
    private static volatile boolean sSessionActive = false;
    /** 会话代次，用于失效所有延迟任务（静默收尾/兜底点击）。 */
    private static volatile int sSessionGen = 0;
    private static volatile boolean sAutoReturn = true;
    private static volatile boolean sFallbackClicked = false;
    private static volatile boolean sComposingSeen = false;
    private static volatile Integer sBaseBoardType = null;

    private static volatile Class<?> sJniClass;
    private static volatile boolean sHooksInstalled = false;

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

    // ---------------------------------------------------------------- lifecycle

    private static void hookImeLifecycle(ClassLoader cl) {
        XC_MethodHook onViewShown = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof InputMethodService)) return;
                InputMethodService svc = (InputMethodService) param.thisObject;
                sServiceRef = new WeakReference<>(svc);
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
        // 宿主若重写 onStartInputView 且不回调 super，需要在具体服务类上补一层 Hook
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

    /** 120ms 后消费令牌：此时豆包键盘窗口已就绪，可安全发送语音广播。 */
    private static void scheduleConsume(final InputMethodService svc) {
        if (svc == null || sSessionActive) return;
        MainHook.getMainHandler().postDelayed(() -> tryConsumeAndStart(svc), CONSUME_DELAY_MS);
    }

    private static void tryConsumeAndStart(final InputMethodService svc) {
        if (sSessionActive) return;
        Bundle resp;
        try {
            resp = svc.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_CONSUME_VOICE_RELAY,
                    null, null);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " consume err: " + t.getMessage());
            return;
        }
        if (resp == null || !resp.getBoolean(ConfigProvider.EXTRA_ARMED, false)) return;
        String returnImeId = resp.getString(ConfigProvider.EXTRA_RETURN_IME_ID);
        if (returnImeId == null || returnImeId.isEmpty()) return;

        sAutoReturn = readAutoReturn(svc);
        if (!STATE.startSession(returnImeId, SystemClock.uptimeMillis())) return;

        sSessionGen++;
        sSessionActive = true;
        sFallbackClicked = false;
        sComposingSeen = false;
        sBaseBoardType = currentBoardType(svc.getClass().getClassLoader());
        MainHook.logTrace(TAG + " relay session start return=" + returnImeId
                + " trigger=" + resp.getString(ConfigProvider.EXTRA_TRIGGER_SOURCE));

        sendVoiceBroadcast(svc);
        scheduleFallbackClick(sSessionGen);
    }

    private static boolean readAutoReturn(InputMethodService svc) {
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
                // 无法观测键盘面板类型时保守跳过，避免在广播已开麦时误点导致停止录音
                MainHook.logTrace(TAG + " board type unobservable, skip fallback");
                return;
            }
            if (!now.equals(sBaseBoardType)) {
                // 键盘面板类型已变化，说明语音面板已被广播拉起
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
                // 该类不存在于当前宿主版本，继续尝试下一个候选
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
                        // 上屏后键盘从语音面板切回普通键盘 → 语音面板已关闭，立即收尾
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

    /** 诊断：当前是否有接力会话（供状态页/日志使用）。 */
    public static boolean isSessionActive() {
        return sSessionActive;
    }
}
