package com.ooxxcc.doubaoime;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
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
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Gboard 侧语音桥接拦截器（作用域：com.google.android.inputmethod.latin）。
 *
 * <p>在日常使用 Gboard 打字时，一旦用户点击 Gboard 原生麦克风或 HyperOS 底部栏语音键，
 * 拦截 Gboard 原生语音行为，先向 {@link ConfigProvider} 写入一次性回程 IME ID，
 * 再切换到豆包输入法，由 {@link DoubaoVoiceRelayController} 自动开启豆包语音并在结束后切回。
 *
 * <p>设计要点：
 * <ul>
 *   <li>总开关 {@link MainHook#KEY_GBOARD_VOICE_RELAY_ENABLE} 默认关闭，关闭时零拦截、零副作用；</li>
 *   <li>IME ID 全部运行期经 {@link InputMethodManager#getEnabledInputMethodList()} 解析，零硬编码服务类名；</li>
 *   <li>豆包未启用或 Provider 不可达时直接放行 Gboard 原生行为，绝不吞掉用户操作；</li>
 *   <li>所有拦截入口共享 500ms 防抖，避免广播与点击重复触发。</li>
 * </ul>
 */
public final class GboardVoiceRelayHook {

    private static final String TAG = "GboardVoiceRelay";

    /** 桥接动作最小间隔，防止广播/点击/Intent 多入口重复触发。 */
    private static final long BRIDGE_DEBOUNCE_MS = 500L;

    private static final String MIUI_BOTTOM_MANAGER = "com.miui.inputmethod.InputMethodBottomManager";

    /** Gboard 语音相关 IME ID 特征（小写匹配）。 */
    private static final String[] VOICE_IME_MARKERS = {
            "com.google.android.tts",
            "com.google.android.googlequicksearchbox",
            "voiceinput",
            "voice_input",
            "voicesearch"
    };

    /** Gboard 语音搜索 Intent action 白名单。 */
    private static final String[] VOICE_INTENT_ACTIONS = {
            "android.speech.action.RECOGNIZE_SPEECH",
            "android.speech.action.WEB_SEARCH",
            "android.intent.action.VOICE_COMMAND",
            "com.google.android.voicesearch.action.VOICE_SEARCH"
    };

    /** 语音/麦克风控件特征（小写匹配，避免 "economic" 之类的 "mic" 误命中）。 */
    private static final String[] VOICE_VIEW_MARKERS = {
            "语音", "麦克风", "voice", "asr", "microphone", "mic_", "_mic", " mic", "mic "
    };

    private static volatile boolean sEnabled = false;
    private static volatile boolean sInterceptMic = true;
    private static volatile boolean sInterceptHyperBar = true;
    private static volatile long sConfigRev = Long.MIN_VALUE;
    private static volatile boolean sConfigErrorLogged = false;
    private static volatile boolean sMissingDoubaoLogged = false;
    private static volatile boolean sMissingGboardIdLogged = false;

    private static volatile WeakReference<InputMethodService> sServiceRef = new WeakReference<>(null);
    private static volatile long sLastBridgeMs = 0L;
    private static volatile boolean sBridging = false;

    private static volatile Field sPluginLoaderField;
    private static volatile boolean sBottomBarVoiceHooked = false;
    private static volatile boolean sConcreteServiceHooked = false;

    private GboardVoiceRelayHook() {
    }

    public static void installHooks(ClassLoader cl) {
        try {
            refreshConfig(null);
            hookImeLifecycle();
            hookSwitchInputMethod();
            hookStartActivity();
            hookViewPerformClick();
            hookHyperBottomBarVoice(cl);
            MainHook.logTrace(TAG + " hooks installed in Gboard");
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " install err: " + t);
        }
    }

    // ------------------------------------------------------------------ config

    private static void refreshConfig(Context ctx) {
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
        } catch (Throwable t) {
            if (!sConfigErrorLogged) {
                sConfigErrorLogged = true;
                MainHook.logTrace(TAG + " config pull failed: " + t.getMessage());
            }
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

    /**
     * 宿主若重写 {@code onStartInputView} 且不回调 super，基类 Hook 不会触发；
     * 因此在拿到具体 IME 服务类后再补一层实例方法 Hook（幂等）。
     */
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
                    String.class, InputMethodSubtype.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sEnabled || !sInterceptMic || sBridging) return;
                            if (param.args == null || param.args.length == 0) return;
                            if (!(param.args[0] instanceof String)) return;
                            String target = (String) param.args[0];
                            if (!isVoiceImeId(target)) return;
                            if (bridgeToDoubao("switchSubtype:" + target)) {
                                param.setResult(null);
                            }
                        }
                    });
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

    // ------------------------------------------- mic entry (in-keyboard button)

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

    /** 控件是否明确是语音/麦克风键；返回可用于日志的标识，非语音键返回 null。 */
    private static String voiceViewLabel(View v) {
        String desc = str(v.getContentDescription());
        String entry = null;
        try {
            int id = v.getId();
            if (id != View.NO_ID) {
                entry = v.getResources().getResourceEntryName(id);
            }
        } catch (Throwable ignored) {
        }
        String hit = matchVoiceMarker(desc);
        if (hit == null) hit = matchVoiceMarker(entry);
        if (hit == null) return null;
        return (entry != null) ? entry : hit;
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

    /** 仅当控件属于当前 Gboard IME 窗口（非 Gboard 设置页等 Activity）时才允许拦截。 */
    private static boolean isInImeWindow(View v) {
        InputMethodService svc = sServiceRef.get();
        if (svc == null) return false;
        try {
            if (svc.getWindow() == null || svc.getWindow().getWindow() == null) return false;
            View decor = svc.getWindow().getWindow().getDecorView();
            return decor != null && v.getRootView() == decor;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // -------------------------------------------- HyperOS bottom bar voice key

    /**
     * 复用 {@link HyperBottomBarController} 相同的 HyperOS 注入路径：
     * {@code InputMethodServiceInjector.reflectModule} 首次加载 {@code com.miui.phrase} 插件时
     * 取其 {@code sClassLoader}，再挂载 {@code MiuiVoiceInputListener#onClick} 与
     * {@code InputMethodBottomManager#voiceInput}，从广播源头阻止原生语音并改为桥接豆包。
     */
    private static void hookHyperBottomBarVoice(ClassLoader cl) {
        try {
            Class<?> injector = Class.forName(
                    "android.inputmethodservice.InputMethodServiceInjector", false, cl);
            Field loaderField = injector.getDeclaredField("sClassLoader");
            loaderField.setAccessible(true);
            sPluginLoaderField = loaderField;

            Method reflectMethod = injector.getDeclaredMethod(
                    "reflectModule", String.class, String.class, Class[].class, Object[].class);
            XposedBridge.hookMethod(reflectMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sInterceptHyperBar) return;
                    if (param.args == null || param.args.length == 0) return;
                    if (!MIUI_BOTTOM_MANAGER.equals(param.args[0])) return;
                    tryHookBottomBarVoice();
                }
            });
            tryHookBottomBarVoice();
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
                    true, pluginCl);
            for (Method m : listener.getDeclaredMethods()) {
                if (!"onClick".equals(m.getName())) continue;
                m.setAccessible(true);
                XposedBridge.hookMethod(m, hyperVoiceCallback("bottomBar.onClick"));
                hooked = true;
            }

            Class<?> mgr = Class.forName(MIUI_BOTTOM_MANAGER, true, pluginCl);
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

    /**
     * 执行一次桥接：解析 Gboard/豆包 IME ID → arm 一次性回程令牌 → 切到豆包。
     *
     * @return true 表示已接管并完成切换（调用方应阻断原行为）；false 表示应放行原生行为。
     */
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

        try {
            Bundle req = new Bundle();
            req.putString(ConfigProvider.EXTRA_RETURN_IME_ID, gboardId);
            req.putString(ConfigProvider.EXTRA_TRIGGER_SOURCE, trigger);
            Bundle resp = svc.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_ARM_VOICE_RELAY, null, req);
            if (resp == null || !resp.getBoolean(ConfigProvider.EXTRA_ARMED, false)) {
                MainHook.logTrace(TAG + " arm failed, passthrough trigger=" + trigger);
                return false;
            }
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " arm err: " + t.getMessage());
            return false;
        }

        sLastBridgeMs = now;
        sBridging = true;
        try {
            svc.switchInputMethod(doubaoId);
            MainHook.logTrace(TAG + " bridged to doubao via " + trigger
                    + " return=" + gboardId);
        } catch (Throwable t) {
            MainHook.logTrace(TAG + " switch to doubao err: " + t.getMessage());
        } finally {
            sBridging = false;
        }
        return true;
    }

    private static String str(CharSequence cs) {
        return cs == null ? null : cs.toString();
    }
}
