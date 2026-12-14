package com.ooxxcc.doubaoime;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Gboard 侧语音桥接拦截器（作用域：com.google.android.inputmethod.latin）。
 *
 * <p>统一接管三条语音入口，均切到豆包输入法并拉起豆包原生语音界面：
 * <ol>
 *   <li>Gboard 顶部建议栏/工具栏麦克风键（触摸分发层命中 SoftKeyView，0ms 判定，无长按等待）；</li>
 *   <li>HyperOS 底部栏语音键（Hook {@code MiuiVoiceInputListener#onClick} 与 {@code voiceInput}，0ms 触发）；</li>
 *   <li>空格键原地长按（{@link SpacebarVoiceGesture}：静止满阈值轻震切豆包；按下即横滑 > 12dp 锁死光标模式，
 *       100% 保留 Gboard 原生空格左右滑移光标）。</li>
 * </ol>
 *
 * <p>跨进程通道：配置读取优先走 {@link XSharedPreferences}（彻底绕开 Android 11+ 包可见性
 * 导致的 {@code Unknown authority}）；向豆包交接回程 IME ID 改为显式前台广播
 * {@link MainHook#ACTION_VOICE_RELAY_ARM}（0ms + 220ms 双发防冷启动丢包，由豆包按 token 去重）。
 */
public final class GboardVoiceRelayHook {

    private static final String TAG = "GboardVoiceRelay";

    private static final long BRIDGE_DEBOUNCE_MS = 500L;
    private static final long COLD_START_REPLAY_DELAY_MS = 220L;
    private static final String MIUI_BOTTOM_MANAGER = "com.miui.inputmethod.InputMethodBottomManager";

    private static final String[] VOICE_IME_MARKERS = {
            "com.google.android.tts",
            "com.google.android.googlequicksearchbox",
            "voiceinput",
            "voice_input",
            "voicesearch"
    };

    private static final String[] VOICE_INTENT_ACTIONS = {
            "android.speech.action.RECOGNIZE_SPEECH",
            "android.speech.action.WEB_SEARCH",
            "android.intent.action.VOICE_COMMAND",
            "com.google.android.voicesearch.action.VOICE_SEARCH"
    };

    /** 语音/麦克风控件特征（小写匹配，避免 "economic" 之类的 "mic" 误命中）。 */
    private static final String[] VOICE_VIEW_MARKERS = {
            "语音", "麦克风", "voice", "asr", "microphone", "dictation", "speech",
            "mic_", "_mic", " mic", "mic "
    };

    /** 空格键明确特征（配合底部居中宽键几何特征，兼容多语言空格文案如"英语"/"拼音"）。 */
    private static final String[] SPACE_VIEW_MARKERS = {
            "空格", "space", "key_pos_space"
    };

    private static volatile boolean sEnabled = false;
    private static volatile boolean sInterceptMic = true;
    private static volatile boolean sInterceptHyperBar = true;
    private static volatile boolean sSpaceLongPress = true;
    private static volatile int sSpaceHoldMs = SpacebarVoiceGesture.DEFAULT_HOLD_MS;
    private static volatile long sConfigRev = Long.MIN_VALUE;
    private static volatile boolean sMissingDoubaoLogged = false;
    private static volatile boolean sMissingGboardIdLogged = false;

    private static volatile WeakReference<InputMethodService> sServiceRef = new WeakReference<>(null);
    private static volatile long sLastBridgeMs = 0L;
    private static volatile boolean sBridging = false;
    private static volatile int sTokenSeq = 0;

    private static volatile Field sPluginLoaderField;
    private static volatile boolean sBottomBarVoiceHooked = false;
    private static volatile boolean sConcreteServiceHooked = false;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SpacebarVoiceGesture SPACE_GESTURE = new SpacebarVoiceGesture();
    private static Runnable sPendingSpaceHold;
    private static boolean sSynthesizingCancel = false;
    private static boolean sPendingMicTap = false;
    private static float sMicDownX = 0f;
    private static float sMicDownY = 0f;
    private static String sMicLabel = null;
    private static int sTouchDiagCount = 0;
    private static int sHeaderVoiceId = 0;
    private static int sSpaceKeyId = 0;
    private static boolean sIdsResolved = false;

    private GboardVoiceRelayHook() {
    }

    public static void installHooks(ClassLoader cl) {
        try {
            refreshConfig(null);
            hookImeLifecycle();
            hookDecorTouchDispatch();
            hookSwitchInputMethod();
            hookStartActivity();
            hookViewPerformClick();
            hookHyperBottomBarVoice(cl);
            MainHook.logTrace(TAG + " hooks installed in Gboard (enabled=" + sEnabled
                    + " spaceHoldMs=" + sSpaceHoldMs + ")");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " install err: " + t);
        }
    }

    // ------------------------------------------------------------------ config

    private static void refreshConfig(Context ctx) {
        if (refreshFromXsp()) return;
        if (ctx == null) {
            InputMethodService svc = sServiceRef.get();
            if (svc != null) ctx = svc.getApplicationContext();
        }
        if (ctx == null) return;
        try {
            Bundle b = ctx.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_GET_CONFIG, null, null);
            if (b == null) return;
            long rev = b.getLong(ConfigProvider.KEY_CONFIG_REV, 0L);
            if (rev == sConfigRev) return;
            sConfigRev = rev;
            sEnabled = b.getBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, false);
            sInterceptMic = b.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, true);
            sInterceptHyperBar = b.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, true);
            sSpaceLongPress = b.getBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, true);
            sSpaceHoldMs = SpacebarVoiceGesture.clampHoldMs(b.getInt(
                    MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, SpacebarVoiceGesture.DEFAULT_HOLD_MS));
        } catch (Throwable ignored) {
            // Android 11+ 包可见性拦截 ConfigProvider 时静默忽略，由 XSP 主通道负责同步
        }
    }

    private static boolean refreshFromXsp() {
        try {
            XSharedPreferences xsp = new XSharedPreferences(
                    MainHook.MODULE_PKG, ConfigActivity.LOCAL_UI_PREF);
            xsp.reload();
            if (!xsp.getFile().canRead()) return false;
            long rev = xsp.getLong(ConfigProvider.KEY_CONFIG_REV, 0L);
            if (rev == sConfigRev && rev != 0L) return true;
            sConfigRev = rev;
            sEnabled = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, false);
            sInterceptMic = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, true);
            sInterceptHyperBar = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, true);
            sSpaceLongPress = xsp.getBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, true);
            sSpaceHoldMs = SpacebarVoiceGesture.clampHoldMs(xsp.getInt(
                    MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, SpacebarVoiceGesture.DEFAULT_HOLD_MS));
            MainHook.logTrace(TAG + " xspSync rev=" + rev + " enabled=" + sEnabled
                    + " mic=" + sInterceptMic + " bar=" + sInterceptHyperBar
                    + " space=" + sSpaceLongPress + "(" + sSpaceHoldMs + "ms)");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private static void hookImeLifecycle() {
        XposedHelpers.findAndHookMethod(
                InputMethodService.class, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof InputMethodService)) return;
                        InputMethodService svc = (InputMethodService) param.thisObject;
                        sServiceRef = new WeakReference<>(svc);
                        refreshConfig(svc.getApplicationContext());
                        hookConcreteService(svc.getClass());
                        tryHookBottomBarVoice();
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class, "onStartInputView", EditorInfo.class, boolean.class,
                startInputViewCallback());
    }

    private static XC_MethodHook startInputViewCallback() {
        return new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof InputMethodService)) return;
                InputMethodService svc = (InputMethodService) param.thisObject;
                sServiceRef = new WeakReference<>(svc);
                refreshConfig(svc.getApplicationContext());
                tryHookBottomBarVoice();
            }
        };
    }

    private static void hookConcreteService(Class<?> cls) {
        if (cls == null || cls == InputMethodService.class || sConcreteServiceHooked) return;
        sConcreteServiceHooked = true;
        try {
            for (Method m : cls.getDeclaredMethods()) {
                if (!"onStartInputView".equals(m.getName()) || m.getParameterTypes().length != 2) {
                    continue;
                }
                m.setAccessible(true);
                XposedBridge.hookMethod(m, startInputViewCallback());
            }
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook concrete service err: " + t.getMessage());
        }
    }

    // ------------------------------------ IME decor touch (top bar mic + spacebar)

    /**
     * 在 Gboard IME 窗口根 {@code DecorView} 的 {@code dispatchTouchEvent} 拦截两类自定义 SoftKeyView：
     * <ol>
     *   <li>顶部建议栏/工具栏麦克风键：抬手时发 {@code ACTION_CANCEL} 阻断 Gboard 原生语音并 0ms 切豆包；</li>
     *   <li>空格键：使用 {@link SpacebarVoiceGesture} 区分原地静止长按（轻震切豆包）与横滑（原生移光标）。</li>
     * </ol>
     */
    private static void hookDecorTouchDispatch() {
        try {
            XposedHelpers.findAndHookMethod(
                    ViewGroup.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sEnabled || sSynthesizingCancel) return;
                            if (!sInterceptMic && !sSpaceLongPress) return;
                            if (!(param.thisObject instanceof ViewGroup)) return;
                            View decor = currentImeDecorView();
                            if (decor == null || param.thisObject != decor) return;
                            MotionEvent ev = (MotionEvent) param.args[0];
                            if (ev == null) return;
                            if (handleImeDecorTouch(decor, ev)) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook decor dispatchTouchEvent err: " + t.getMessage());
        }
    }

    private static boolean handleImeDecorTouch(View decor, MotionEvent ev) {
        int action = ev.getActionMasked();
        float x = ev.getX();
        float y = ev.getY();
        float density = decor.getResources().getDisplayMetrics().density;
        float micSlop = 16f * density;
        float spaceSlop = 12f * density;

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                cancelSpaceHoldTimer();
                SPACE_GESTURE.onUpOrCancel();
                sPendingMicTap = false;
                sMicLabel = null;

                resolveGboardIds(decor);

                // 优先直接按 Gboard 原生 ID 命中所有可见节点（穿透透明全屏手势/浮层兄弟容器！）
                if (sInterceptMic && sHeaderVoiceId != 0
                        && findVisibleViewByIdAt(decor, sHeaderVoiceId, x, y, 0) != null) {
                    sPendingMicTap = true;
                    sMicDownX = x;
                    sMicDownY = y;
                    sMicLabel = "key_pos_header_voice";
                    MainHook.logTrace(TAG + " touchDown hit key_pos_header_voice at ("
                            + (int) x + "," + (int) y + ")");
                    return false;
                }

                if (sSpaceLongPress && sSpaceKeyId != 0
                        && findVisibleViewByIdAt(decor, sSpaceKeyId, x, y, 0) != null) {
                    startSpaceLongPress(decor, x, y, spaceSlop);
                    return false;
                }

                // 兜底：若宿主版本改了资源 ID，再按叶节点特征回退
                View leaf = findLeafAt(decor, x, y, 0);
                if (leaf == null) return false;

                if (sInterceptMic) {
                    String micHit = findMicLabelUpwards(leaf, decor, density);
                    if (micHit != null) {
                        sPendingMicTap = true;
                        sMicDownX = x;
                        sMicDownY = y;
                        sMicLabel = micHit;
                        MainHook.logTrace(TAG + " touchDown hit mic=" + micHit);
                        return false;
                    }
                }

                if (sSpaceLongPress && isSpacebarHit(leaf, decor, x, y, density)) {
                    startSpaceLongPress(decor, x, y, spaceSlop);
                }
                return false;

            case MotionEvent.ACTION_POINTER_DOWN:
                sPendingMicTap = false;
                cancelSpaceHoldTimer();
                SPACE_GESTURE.cancelPending();
                return false;

            case MotionEvent.ACTION_MOVE:
                if (sPendingMicTap) {
                    if (Math.abs(x - sMicDownX) > micSlop || Math.abs(y - sMicDownY) > micSlop) {
                        sPendingMicTap = false;
                    }
                }
                if (SPACE_GESTURE.state() == SpacebarVoiceGesture.State.TRIGGERED_VOICE) {
                    return true;
                }
                if (SPACE_GESTURE.onMove(x, y)) {
                    cancelSpaceHoldTimer();
                }
                return false;

            case MotionEvent.ACTION_UP:
                cancelSpaceHoldTimer();
                if (SPACE_GESTURE.onUpOrCancel()) {
                    return true;
                }
                if (sPendingMicTap) {
                    String label = sMicLabel;
                    sPendingMicTap = false;
                    sMicLabel = null;
                    if (Math.abs(x - sMicDownX) <= micSlop && Math.abs(y - sMicDownY) <= micSlop) {
                        sendSyntheticCancel(decor, x, y);
                        if (bridgeToDoubao("topBarMic:" + label)) {
                            return true;
                        }
                    }
                }
                return false;

            case MotionEvent.ACTION_CANCEL:
                sPendingMicTap = false;
                sMicLabel = null;
                cancelSpaceHoldTimer();
                SPACE_GESTURE.onUpOrCancel();
                return false;

            default:
                return false;
        }
    }

    private static void cancelSpaceHoldTimer() {
        if (sPendingSpaceHold != null) {
            MAIN.removeCallbacks(sPendingSpaceHold);
            sPendingSpaceHold = null;
        }
    }

    private static void sendSyntheticCancel(View decor, float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, x, y, 0);
        sSynthesizingCancel = true;
        try {
            decor.dispatchTouchEvent(cancel);
        } catch (Throwable ignored) {
        } finally {
            sSynthesizingCancel = false;
            cancel.recycle();
        }
    }

    private static void startSpaceLongPress(View decor, float x, float y, float spaceSlop) {
        final long holdMs = sSpaceHoldMs;
        SPACE_GESTURE.onDown(x, y, SystemClock.uptimeMillis(), spaceSlop, holdMs);
        MainHook.logTrace(TAG + " touchDown hit spacebar holdMs=" + holdMs
                + " at (" + (int) x + "," + (int) y + ")");
        final WeakReference<View> decorRef = new WeakReference<>(decor);
        final float downX = x;
        final float downY = y;
        sPendingSpaceHold = () -> {
            sPendingSpaceHold = null;
            if (!SPACE_GESTURE.onHoldTimeout(SystemClock.uptimeMillis())) return;
            View d = decorRef.get();
            if (d != null) {
                d.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                sendSyntheticCancel(d, downX, downY);
            }
            bridgeToDoubao("spaceLongPress");
        };
        MAIN.postDelayed(sPendingSpaceHold, holdMs);
    }

    /**
     * 遍历所有可见分支（不被透明全屏手势/浮层兄弟容器截断），查找命中 (winX, winY) 且 ID 匹配的视图。
     */
    private static View findVisibleViewByIdAt(View v, int targetId, float winX, float winY, int depth) {
        if (v == null || depth > 32 || v.getVisibility() != View.VISIBLE || !v.isShown()) {
            return null;
        }
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (v.getId() == targetId) {
            int[] loc = new int[2];
            v.getLocationInWindow(loc);
            if (winX >= loc[0] && winX <= loc[0] + w && winY >= loc[1] && winY <= loc[1] + h) {
                return v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View hit = findVisibleViewByIdAt(g.getChildAt(i), targetId, winX, winY, depth + 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void resolveGboardIds(View decor) {
        if (sIdsResolved || decor == null) return;
        sIdsResolved = true;
        try {
            sHeaderVoiceId = decor.getResources().getIdentifier(
                    "key_pos_header_voice", "id", MainHook.GBOARD_PKG);
            sSpaceKeyId = decor.getResources().getIdentifier(
                    "key_pos_space", "id", MainHook.GBOARD_PKG);
            MainHook.logTrace(TAG + " resolved gboard ids voice=" + sHeaderVoiceId
                    + " space=" + sSpaceKeyId);
        } catch (Throwable ignored) {
        }
    }

    private static View findLeafAt(View v, float winX, float winY, int depth) {
        if (v == null || depth > 32 || v.getVisibility() != View.VISIBLE || !v.isShown()) {
            return null;
        }
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        int left = loc[0];
        int top = loc[1];
        int right = left + v.getWidth();
        int bottom = top + v.getHeight();
        if (winX < left || winX > right || winY < top || winY > bottom) {
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View hit = findLeafAt(g.getChildAt(i), winX, winY, depth + 1);
                if (hit != null) return hit;
            }
        }
        return v;
    }

    /**
     * 从命中叶节点向上查最多 6 层，优先命中 Gboard 原生 {@code key_pos_header_voice}，
     * 同时排除 HyperOS 底栏（{@code input_bottom_layout_*} 已由 {@code MiuiVoiceInputListener} 专属接管）。
     */
    private static String findMicLabelUpwards(View leaf, View decor, float density) {
        float maxW = 140f * density;
        float maxH = 110f * density;
        View cur = leaf;
        for (int step = 0; step < 6 && cur != null && cur != decor; step++) {
            String entry = resEntryName(cur);
            if (entry != null && entry.startsWith("input_bottom_layout")) {
                return null;
            }
            if (sHeaderVoiceId != 0 && cur.getId() == sHeaderVoiceId) {
                return "key_pos_header_voice";
            }
            if (cur.getWidth() > 0 && cur.getWidth() <= maxW
                    && cur.getHeight() > 0 && cur.getHeight() <= maxH) {
                String label = voiceViewLabel(cur);
                if (label != null) return label;
            }
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return null;
    }

    /**
     * 判定命中控件是否为 Gboard 空格键：
     * 1) 优先精确命中 Gboard 原生资源 ID {@code key_pos_space}；
     * 2) 其次匹配空格文案/资源名或底部居中横条几何特征（兼容多语言文案）。
     */
    private static boolean isSpacebarHit(View leaf, View decor, float winX, float winY, float density) {
        int decorW = decor.getWidth();
        int decorH = decor.getHeight();
        if (decorW <= 0 || decorH <= 0) return false;
        float maxKeyH = 95f * density;
        View cur = leaf;
        for (int step = 0; step < 6 && cur != null && cur != decor; step++) {
            if (sSpaceKeyId != 0 && cur.getId() == sSpaceKeyId) {
                return true;
            }
            int w = cur.getWidth();
            int h = cur.getHeight();
            if (h > 0 && h <= maxKeyH && w >= h * 1.8f
                    && w >= decorW * 0.24f && w <= decorW * 0.78f) {
                String desc = str(cur.getContentDescription());
                String entry = resEntryName(cur);
                if (matchesAny(desc, SPACE_VIEW_MARKERS) || matchesAny(entry, SPACE_VIEW_MARKERS)) {
                    return true;
                }
                int[] loc = new int[2];
                cur.getLocationInWindow(loc);
                float cx = loc[0] + w * 0.5f;
                float cy = loc[1] + h * 0.5f;
                if (cx >= decorW * 0.30f && cx <= decorW * 0.70f
                        && cy >= decorH * 0.72f
                        && voiceViewLabel(cur) == null) {
                    return true;
                }
            }
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return false;
    }

    // ------------------------------------------------------- mic entry (IME id)

    private static void hookSwitchInputMethod() {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!sEnabled || !sInterceptMic || sBridging) return;
                if (param.args == null || param.args.length == 0) return;
                if (!(param.args[0] instanceof String)) return;
                String target = (String) param.args[0];
                if (!isVoiceImeId(target)) return;
                if (bridgeToDoubao("switchInputMethod:" + target)) {
                    param.setResult(null);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "switchInputMethod", String.class, cb);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook switchInputMethod(String) err: " + t.getMessage());
        }
        try {
            XposedHelpers.findAndHookMethod(
                    InputMethodService.class, "switchInputMethod",
                    String.class, InputMethodSubtype.class, cb);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook switchInputMethod(String,Subtype) err: " + t.getMessage());
        }
    }

    private static boolean isVoiceImeId(String id) {
        if (id == null || id.isEmpty()) return false;
        String lower = id.toLowerCase(Locale.ROOT);
        for (String marker : VOICE_IME_MARKERS) {
            if (lower.contains(marker)) return true;
        }
        return false;
    }

    // ------------------------------------------------- mic entry (Intent launch)

    private static void hookStartActivity() {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!sEnabled || !sInterceptMic) return;
                if (param.args == null || param.args.length == 0) return;
                if (!(param.args[0] instanceof Intent)) return;
                Intent intent = (Intent) param.args[0];
                if (!isVoiceIntent(intent)) return;
                if (bridgeToDoubao("startActivity:" + intent.getAction())) {
                    param.setResult(null);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ContextWrapper.class, "startActivity", Intent.class, cb);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook ContextWrapper.startActivity err: " + t.getMessage());
        }
        try {
            XposedHelpers.findAndHookMethod(
                    ContextWrapper.class, "startActivity", Intent.class, Bundle.class, cb);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook ContextWrapper.startActivity(Bundle) err: " + t.getMessage());
        }
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "startActivity", Intent.class, cb);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isVoiceIntent(Intent intent) {
        String action = intent.getAction();
        if (action == null) return false;
        for (String a : VOICE_INTENT_ACTIONS) {
            if (a.equals(action)) return true;
        }
        return false;
    }

    // ------------------------------------------- mic entry (standard View click)

    private static void hookViewPerformClick() {
        try {
            XposedHelpers.findAndHookMethod(View.class, "performClick", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sEnabled || !sInterceptMic) return;
                    if (!(param.thisObject instanceof View)) return;
                    View v = (View) param.thisObject;
                    String label = voiceViewLabel(v);
                    if (label == null) return;
                    if (!isInImeWindow(v)) return;
                    if (bridgeToDoubao("performClick:" + label)) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook View.performClick err: " + t.getMessage());
        }
    }

    private static String voiceViewLabel(View v) {
        String desc = str(v.getContentDescription());
        String entry = resEntryName(v);
        String hit = matchVoiceMarker(desc);
        if (hit == null) hit = matchVoiceMarker(entry);
        if (hit == null) return null;
        return (entry != null) ? entry : hit;
    }

    private static String resEntryName(View v) {
        try {
            int id = v.getId();
            if (id != View.NO_ID) {
                return v.getResources().getResourceEntryName(id);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String matchVoiceMarker(String s) {
        if (s == null || s.isEmpty()) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        for (String marker : VOICE_VIEW_MARKERS) {
            if (marker.equals(" mic") || marker.equals("mic ")) {
                if (lower.endsWith(" mic") || lower.startsWith("mic ")) return marker;
                continue;
            }
            if (lower.contains(marker)) return marker;
        }
        return null;
    }

    private static boolean matchesAny(String s, String[] markers) {
        if (s == null || s.isEmpty()) return false;
        String lower = s.toLowerCase(Locale.ROOT);
        for (String m : markers) {
            if (lower.contains(m)) return true;
        }
        return false;
    }

    private static View currentImeDecorView() {
        InputMethodService svc = sServiceRef.get();
        if (svc == null) return null;
        try {
            if (svc.getWindow() == null || svc.getWindow().getWindow() == null) return null;
            return svc.getWindow().getWindow().getDecorView();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isInImeWindow(View v) {
        View decor = currentImeDecorView();
        return decor != null && v.getRootView() == decor;
    }

    // -------------------------------------------- HyperOS bottom bar voice key

    private static void hookHyperBottomBarVoice(ClassLoader cl) {
        try {
            Class<?> injector = Class.forName(
                    "android.inputmethodservice.InputMethodServiceInjector", false, cl);
            Field loaderField = injector.getDeclaredField("sClassLoader");
            loaderField.setAccessible(true);
            sPluginLoaderField = loaderField;

            Method reflectMethod = injector.getDeclaredMethod(
                    "reflectModule", String.class, String.class, Class[].class, Object[].class);
            // 仅在 afterHookedMethod 挂钩，且 initialize=false，绝不抢在 XGboard ImeUnlockHook 之前触发 <clinit>
            XposedBridge.hookMethod(reflectMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0) return;
                    if (!MIUI_BOTTOM_MANAGER.equals(param.args[0])) return;
                    tryHookBottomBarVoice();
                }
            });
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hyper bottom bar unavailable: " + t.getMessage());
        }
    }

    private static synchronized void tryHookBottomBarVoice() {
        if (sBottomBarVoiceHooked) return;
        Field loaderField = sPluginLoaderField;
        if (loaderField == null) return;
        try {
            ClassLoader pluginCl = (ClassLoader) loaderField.get(null);
            if (pluginCl == null) return;
            boolean hooked = false;

            Class<?> listener = Class.forName(
                    "com.miui.inputmethod.InputMethodBottomManager$MiuiVoiceInputListener",
                    false, pluginCl);
            for (Method m : listener.getDeclaredMethods()) {
                if (!"onClick".equals(m.getName())) continue;
                m.setAccessible(true);
                XposedBridge.hookMethod(m, hyperVoiceCallback("bottomBar.onClick"));
                hooked = true;
            }

            Class<?> mgr = Class.forName(MIUI_BOTTOM_MANAGER, false, pluginCl);
            for (Method m : mgr.getDeclaredMethods()) {
                if (!"voiceInput".equals(m.getName())) continue;
                m.setAccessible(true);
                XposedBridge.hookMethod(m, hyperVoiceCallback("bottomBar.voiceInput"));
                hooked = true;
            }

            if (hooked) {
                sBottomBarVoiceHooked = true;
                MainHook.logTrace(TAG + " hyper bottom voice hooked");
            }
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " hook bottom voice err: " + t.getMessage());
        }
    }

    private static XC_MethodHook hyperVoiceCallback(final String source) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!sEnabled || !sInterceptHyperBar) return;
                if (!sBridging && bridgeToDoubao(source)) {
                    param.setResult(null);
                }
            }
        };
    }

    // ------------------------------------------------------------------ bridge

    private static boolean bridgeToDoubao(String trigger) {
        if (sBridging) return false;
        InputMethodService svc = sServiceRef.get();
        if (svc == null) return false;

        long now = SystemClock.uptimeMillis();
        if (now - sLastBridgeMs < BRIDGE_DEBOUNCE_MS) return false;

        String gboardId = null;
        String doubaoId = null;
        try {
            InputMethodManager imm = (InputMethodManager) svc.getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (imm == null) return false;
            List<InputMethodInfo> enabled = imm.getEnabledInputMethodList();
            if (enabled != null) {
                for (InputMethodInfo info : enabled) {
                    String pkg = info.getPackageName();
                    if (MainHook.GBOARD_PKG.equals(pkg)) {
                        if (gboardId == null) gboardId = info.getId();
                    } else if (MainHook.TARGET_PKG.equals(pkg)) {
                        doubaoId = info.getId();
                    }
                }
            }
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " resolve ime err: " + t.getMessage());
            return false;
        }

        if (doubaoId == null) {
            if (!sMissingDoubaoLogged) {
                sMissingDoubaoLogged = true;
                MainHook.logTrace(TAG + " doubao IME not enabled, passthrough");
            }
            return false;
        }
        if (gboardId == null) {
            if (!sMissingGboardIdLogged) {
                sMissingGboardIdLogged = true;
                MainHook.logTrace(TAG + " gboard IME id unresolved, passthrough");
            }
            return false;
        }

        final String token = Long.toHexString(now) + "-" + (++sTokenSeq);
        final String returnId = gboardId;
        final String src = trigger;

        // 主通道：直发显式前台广播给豆包进程（不受 Android 11+ ConfigProvider 包可见性限制）
        sendArmBroadcast(svc, returnId, src, token);

        // 辅通道：尽力写入 ConfigProvider（在包可见放开时作为冷启动备份，失败不阻断）
        try {
            Bundle req = new Bundle();
            req.putString(ConfigProvider.EXTRA_RETURN_IME_ID, returnId);
            req.putString(ConfigProvider.EXTRA_TRIGGER_SOURCE, src);
            svc.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_ARM_VOICE_RELAY, null, req);
        } catch (Throwable ignored) {
        }

        sLastBridgeMs = now;
        sBridging = true;
        try {
            svc.switchInputMethod(doubaoId);
            MainHook.logTrace(TAG + " bridged to doubao via " + src
                    + " token=" + token + " return=" + returnId);
            // 若豆包此前未驻留进程，220ms 后补发一次同 token 前台广播供刚启动的接收器消费
            final Context appCtx = svc.getApplicationContext();
            MAIN.postDelayed(() -> sendArmBroadcast(appCtx, returnId, src, token),
                    COLD_START_REPLAY_DELAY_MS);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " switch to doubao err: " + t.getMessage());
            return false;
        } finally {
            sBridging = false;
        }
        return true;
    }

    private static void sendArmBroadcast(Context ctx, String returnImeId, String trigger, String token) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(MainHook.ACTION_VOICE_RELAY_ARM);
            i.setPackage(MainHook.TARGET_PKG);
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            i.putExtra(ConfigProvider.EXTRA_RETURN_IME_ID, returnImeId);
            i.putExtra(ConfigProvider.EXTRA_TRIGGER_SOURCE, trigger);
            i.putExtra("relay_token", token);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " sendArmBroadcast err: " + t.getMessage());
        }
    }

    private static String str(CharSequence cs) {
        return cs == null ? null : cs.toString();
    }
}
