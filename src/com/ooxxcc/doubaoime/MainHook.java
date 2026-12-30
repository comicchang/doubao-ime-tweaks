package com.ooxxcc.doubaoime;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 豆包输入法增强 Hook（目标：com.bytedance.android.doubaoime）
 *
 * 1. 英文模式直接上屏：
 *    利用豆包原生 EnglishDirectInput 引擎，向 KeyboardJni.setEnglishDirectTriggers
 *    注入全量 ASCII 英文字母单字符触发集，仅在 ENGLISH26 (mode=2) 生效，中文模式零影响。
 *
 * 2. 中文输入中途切英文直接以原字母上屏：
 *    拦截 KeyboardJni.finishModeConfig(newMode, lastChineseMode)，
 *    当切入 ENGLISH26 且原生引擎保留了中文候选（isKeepingCompositionOnEnglishSwitch == true）时，
 *    立即将原始拼音文本（getCurrentPreeditCommitText）同步上屏，并清理引擎残留的候选状态。
 *
 * 3. 26 键数字符号盘中的「1234 九宫格数字」键改为「切换输入法」：
 *    - 外观：运行期从宿主自身 AssetManager 读取原厂数字符号盘 XML，经 SkinXmlPatcher 仅将
 *      button_switch_123 的字形替换为键盘切换图标 (\ue327)，动态打包至宿主缓存目录并通过
 *      AssetManager.addAssetPath 叠加（本模块零专有 XML 资产，且自动兼容宿主后续版本）；
 *    - 行为：拦截 KeyboardJni.onKeyboardBoardTypeChanged()，当切入 kNumberFrom26 (10) 时，
 *      立刻弹回原 26 键数字符号盘（8 或 9）并触发切换系统输入法（直切下一个输入法或弹选择框）。
 */
public class MainHook implements IXposedHookZygoteInit, IXposedHookLoadPackage {

    public static final String MODULE_PKG = "com.ooxxcc.doubaoime";
    public static final String TARGET_PKG = "com.bytedance.android.doubaoime";
    public static final String TAG = "DoubaoImeTweaks";

    public static final String ACTION_QUERY_STATE = "com.ooxxcc.doubaoime.QUERY_STATE";
    public static final String ACTION_SET_CONFIG = "com.ooxxcc.doubaoime.SET_CONFIG";
    public static final String ACTION_STATE_RESULT = "com.ooxxcc.doubaoime.STATE_RESULT";

    public static final String KEY_EN_DIRECT = HiddenConfigSpec.KEY_EN_DIRECT;
    public static final String KEY_CN_TO_EN_RAW = HiddenConfigSpec.KEY_CN_TO_EN_RAW;
    public static final String KEY_CN_NUM_RAW = HiddenConfigSpec.KEY_CN_NUM_RAW;
    public static final String KEY_NUM1234_TO_SWITCH_IME = HiddenConfigSpec.KEY_NUM1234_TO_SWITCH_IME;
    public static final String KEY_SWITCH_IME_PICKER = HiddenConfigSpec.KEY_SWITCH_IME_PICKER;
    public static final String KEY_SHRINK_TOPBAR_CN = HiddenConfigSpec.KEY_SHRINK_TOPBAR_CN;
    public static final String KEY_TOPBAR_SCALE_PERCENT = HiddenConfigSpec.KEY_TOPBAR_SCALE_PERCENT;
    public static final String KEY_COMPACT_BOTTOM_BAR = HiddenConfigSpec.KEY_COMPACT_BOTTOM_BAR;
    public static final String KEY_BOTTOM_BAR_HEIGHT_DP = HiddenConfigSpec.KEY_BOTTOM_BAR_HEIGHT_DP;
    public static final String KEY_BOTTOM_BAR_GLASS = HiddenConfigSpec.KEY_BOTTOM_BAR_GLASS;
    public static final String KEY_BOTTOM_BAR_OPACITY = HiddenConfigSpec.KEY_BOTTOM_BAR_OPACITY;
    public static final String KEY_BOTTOM_BAR_BLUR = HiddenConfigSpec.KEY_BOTTOM_BAR_BLUR;
    public static final String KEY_KEYBOARD_BOTTOM_PADDING_DP = HiddenConfigSpec.KEY_KEYBOARD_BOTTOM_PADDING_DP;
    public static final String KEY_SWIPE_DISMISS_TOPBAR = HiddenConfigSpec.KEY_SWIPE_DISMISS_TOPBAR;
    public static final String KEY_FOLDABLE_NATIVE_SPLIT = HiddenConfigSpec.KEY_FOLDABLE_NATIVE_SPLIT;
    public static final String KEY_HIDDEN_OVERRIDES_JSON = "hidden_overrides_json";

    private static final String PREF_NAME = "doubao_ime_tweaks_prefs";
    private static final String MODULE_CACHE_VER = "1.4";

    private static final int MODE_ENGLISH26 = 2;
    private static final int BOARD_NUMBER = 5;
    private static final int BOARD_NUMBER_SYMBOL_EN = 8;
    private static final int BOARD_NUMBER_SYMBOL_CN = 9;
    private static final int BOARD_NUMBER_FROM_26 = 10;

    private static final String[] ENGLISH_ALPHA_TRIGGERS = buildEnglishAlphaTriggers();

    private static volatile String sModulePath;
    private static volatile boolean sEnableEnDirect = true;
    private static volatile boolean sEnableCnToEnRaw = true;
    private static volatile boolean sEnableCnNumRaw = true;
    private static volatile boolean sEnable1234ToSwitchIme = true;
    private static volatile boolean sSwitchImeUsePicker = false;
    private static volatile boolean sShrinkTopBarInChinese = true;
    private static volatile int sTopBarScalePercent = 80;
    private static volatile boolean sCompactBottomBar = false;
    private static volatile int sBottomBarHeightDp = 36;
    private static volatile boolean sBottomBarGlass = false;
    private static volatile int sBottomBarOpacity = 40;
    private static volatile int sBottomBarBlur = 20;
    private static volatile int sKeyboardBottomPaddingDp = 0;
    private static volatile boolean sSwipeDismissTopBar = true;
    private static volatile boolean sFoldableNativeSplit = true;
    private static volatile long sLastPulledConfigRev = 0L;

    private static volatile String[] sLastOriginalTriggers = new String[0];
    private static volatile boolean sTriggersInjected = false;
    private static volatile boolean sSelfCallingTriggers = false;
    private static volatile int sEnDirectApplyCount = 0;
    private static volatile int sCnToEnCommitCount = 0;
    private static volatile int sCnNumRawCommitCount = 0;
    private static volatile int sSwitchImeTriggerCount = 0;
    private static volatile File sCachedOverlayApk = null;
    private static final java.util.WeakHashMap<AssetManager, Boolean> sOverlaidAssets = new java.util.WeakHashMap<>();
    private static volatile boolean sAssetOverlayVerified = false;

    private static volatile int sLastNonNumFrom26Board = BOARD_NUMBER_SYMBOL_CN;
    private static volatile long sLastSwitchImeTriggerMs = 0L;

    private static volatile Class<?> sKeyboardJniClass;
    private static volatile Method sIcWrapperGetter;
    private static volatile boolean sIcWrapperGetterSearched = false;
    private static volatile WeakReference<InputMethodService> sImeServiceRef = new WeakReference<>(null);
    private static volatile Context sAppContext;
    private static volatile boolean sReceiverRegistered = false;
    private static volatile boolean sProviderUnreachableLogged = false;

    private static volatile Handler sMainHandler;
    private static final ArrayDeque<String> TRACE = new ArrayDeque<>(32);

    static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper != null) {
                h = new Handler(looper);
                sMainHandler = h;
            }
        }
        return h;
    }

    private static String[] buildEnglishAlphaTriggers() {
        String[] arr = new String[52];
        int idx = 0;
        for (char c = 'a'; c <= 'z'; c++) {
            arr[idx++] = String.valueOf(c);
        }
        for (char c = 'A'; c <= 'Z'; c++) {
            arr[idx++] = String.valueOf(c);
        }
        return arr;
    }

    static void logTrace(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String line = ts + " " + msg;
        synchronized (TRACE) {
            if (TRACE.size() >= 30) {
                TRACE.removeFirst();
            }
            TRACE.addLast(line);
        }
        XposedBridge.log(TAG + ": " + msg);
    }

    private static String dumpTrace() {
        StringBuilder sb = new StringBuilder();
        synchronized (TRACE) {
            for (String s : TRACE) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
        }
        return sb.toString();
    }

    @Override
    public void initZygote(StartupParam startupParam) {
        if (startupParam != null) {
            sModulePath = startupParam.modulePath;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;
        // 仅在主进程（IME 服务所在进程）安装 Hook
        if (!TARGET_PKG.equals(lpparam.processName)) return;

        logTrace("loaded in " + lpparam.processName + " modPath=" + (sModulePath != null));
        String hostApk = (lpparam.appInfo != null) ? lpparam.appInfo.sourceDir : null;
        DexSymbolResolver.DoubaoSymbols dexSymbols = DexSymbolResolver.resolveFromApk(hostApk);
        logTrace("DexSymbols: " + dexSymbols);
        hookApplication(lpparam.classLoader);
        hookKeyboardView(lpparam.classLoader);
        hookImeService(lpparam.classLoader);
        hookKeyboardJni(lpparam.classLoader);
        TopBarController.installHooks(lpparam.classLoader, dexSymbols);
        HyperBottomBarController.installHooks(lpparam.classLoader);
        KeyboardPaddingAndGestureController.installHooks();
        FoldableSplitController.installHooks(lpparam.classLoader, dexSymbols);
        HiddenConfigHook.installHooks(lpparam.classLoader);
    }

    private void hookApplication(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context ctx = (Context) param.thisObject;
                            if (ctx != null) {
                                Context appCtx = ctx.getApplicationContext();
                                initContext(appCtx);
                                if (needsSkinOverlay()) {
                                    ensureAssetOverlay(ctx.getAssets(), "App.onCreate");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            logTrace("hookApplication err: " + t);
        }
    }

    private void hookKeyboardView(ClassLoader cl) {
        try {
            Class<?> kvCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.KeyboardView", cl);
            XposedHelpers.findAndHookMethod(
                    kvCls,
                    "getAssetsMgr",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!needsSkinOverlay()) return;
                            Object res = param.getResult();
                            if (res instanceof AssetManager) {
                                ensureAssetOverlay((AssetManager) res, "KeyboardView.getAssetsMgr");
                            }
                        }
                    });
        } catch (Throwable t) {
            logTrace("hookKeyboardView err: " + t);
        }
    }

    private void hookImeService(ClassLoader cl) {
        try {
            Class<?> imeServiceCls = XposedHelpers.findClass(
                    "com.bytedance.android.doubaoime.ImeService", cl);

            XposedHelpers.findAndHookMethod(
                    imeServiceCls,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            InputMethodService svc = (InputMethodService) param.thisObject;
                            sImeServiceRef = new WeakReference<>(svc);
                            initContext(svc.getApplicationContext());
                            if (needsSkinOverlay()) {
                                ensureAssetOverlay(svc.getAssets(), "ImeService.onCreate");
                            }
                            logTrace("ImeService.onCreate");
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    imeServiceCls,
                    "onStartInputView",
                    EditorInfo.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            InputMethodService svc = (InputMethodService) param.thisObject;
                            sImeServiceRef = new WeakReference<>(svc);
                            initContext(svc.getApplicationContext());
                            pullConfigFromProvider(svc.getApplicationContext(), "onStartInputView");
                            pullConfigFromXSharedPrefs(svc.getApplicationContext(), "onStartInputView");
                            if (sEnableEnDirect && !sTriggersInjected) {
                                applyEnglishDirectTriggers("onStartInputView");
                            }
                            TopBarController.scheduleRefresh("onStartInputView");
                            KeyboardPaddingAndGestureController.refreshPaddingNow();
                            HyperBottomBarController.refreshNow();
                        }
                    });

            try {
                XposedHelpers.findAndHookMethod(
                        imeServiceCls,
                        "onWindowShown",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                KeyboardPaddingAndGestureController.refreshPaddingNow();
                                HyperBottomBarController.refreshNow();
                            }
                        });
            } catch (Throwable t) {
                logTrace("hook onWindowShown err: " + t.getMessage());
            }
        } catch (Throwable t) {
            logTrace("hookImeService err: " + t);
        }
    }

    private void hookKeyboardJni(ClassLoader cl) {
        try {
            Class<?> jniCls = XposedHelpers.findClass(
                    "com.bytedance.android.doubaoime.KeyboardJni", cl);
            sKeyboardJniClass = jniCls;

            // 需求 1：拦截 setEnglishDirectTriggers(String[])
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        "setEnglishDirectTriggers",
                        String[].class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (sSelfCallingTriggers) return;
                                String[] orig = (String[]) param.args[0];
                                sLastOriginalTriggers = (orig != null) ? orig.clone() : new String[0];
                                if (sEnableEnDirect) {
                                    String[] merged = mergeTriggers(sLastOriginalTriggers);
                                    param.args[0] = merged;
                                    sTriggersInjected = true;
                                    sEnDirectApplyCount++;
                                    logTrace("setEnglishDirectTriggers injected count=" + merged.length);
                                } else {
                                    sTriggersInjected = false;
                                    logTrace("setEnglishDirectTriggers passthrough count=" + sLastOriginalTriggers.length);
                                }
                            }
                        });
            } catch (Throwable t) {
                logTrace("hook setEnglishDirectTriggers err: " + t);
            }

            // 需求 2：拦截 finishModeConfig(int newMode, int lastChineseMode)
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        "finishModeConfig",
                        int.class,
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                int newMode = (Integer) param.args[0];
                                int lastChineseMode = (Integer) param.args[1];
                                TopBarController.scheduleRefresh("finishModeConfig:" + newMode, true);
                                if (!sEnableCnToEnRaw) return;
                                if (newMode != MODE_ENGLISH26) return;
                                handleSwitchedToEnglish(lastChineseMode);
                            }
                        });
            } catch (Throwable t) {
                logTrace("hook finishModeConfig err: " + t);
            }

            // 需求 3：拦截切入 kNumberFrom26 (10) -> 弹回原 26 键数字符号盘并切换系统输入法
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        "onKeyboardBoardTypeChanged",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                handleNumberBoardSwitchPreedit();
                                handleBoardTypeChanged();
                                TopBarController.scheduleRefresh("boardTypeChanged", true);
                            }
                        });
            } catch (Throwable t) {
                logTrace("hook onKeyboardBoardTypeChanged err: " + t);
            }

            // 需求 4：拼音 composing 中触发数字输入时，将「首候选汉字+数字」提交改写为「原字母+数字」。
            // 按名 hook 全部 executeCommit 重载（含 u6.b 混淆参数类型，规避按签名反射），9 参为提交漏斗。
            try {
                XposedBridge.hookAllMethods(jniCls, "executeCommit", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        rewriteDigitCommitIfNeeded(param);
                    }
                });
            } catch (Throwable t) {
                logTrace("hook executeCommit err: " + t);
            }

            // 在 C++ 启动时传入 AssetManager 前也确保叠加皮肤覆盖
            try {
                for (Method m : jniCls.getDeclaredMethods()) {
                    String mn = m.getName();
                    if ("prepareKeyboardAsync".equals(mn) || "beginKeyboardStartup".equals(mn)) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!needsSkinOverlay() || param.args == null) return;
                                for (Object a : param.args) {
                                    if (a instanceof AssetManager) {
                                        ensureAssetOverlay((AssetManager) a, "KeyboardJni." + mn);
                                    }
                                }
                            }
                        });
                    }
                }
            } catch (Throwable t) {
                logTrace("hook startup AssetManager err: " + t);
            }

            logTrace("KeyboardJni hooks installed");
        } catch (Throwable t) {
            logTrace("hookKeyboardJni err: " + t);
        }
    }

    private static final String[] NUM1234_SKIN_TARGETS = {
            "skin/default/layout/input_kbd_number_symbol_cn.xml",
            "skin/default/layout/input_kbd_number_symbol_en.xml"
    };
    private static final String[] STYLE_SKIN_TARGETS = {
            "skin/default/style.xml",
            "skin/default/land/style.xml"
    };

    private static boolean needsSkinOverlay() {
        return sEnable1234ToSwitchIme
                || (sShrinkTopBarInChinese && sTopBarScalePercent < 100);
    }

    private static synchronized void ensureAssetOverlay(AssetManager am, String source) {
        if (am == null || Boolean.TRUE.equals(sOverlaidAssets.get(am))) return;
        String apkPath = resolveModuleApkPath();
        Context ctx = sAppContext;
        if (apkPath == null || apkPath.isEmpty() || ctx == null) {
            logTrace("overlay skip(" + source + "): modulePath or ctx unavailable");
            return;
        }
        boolean want1234 = sEnable1234ToSwitchIme;
        float wantBarScale = (sShrinkTopBarInChinese && sTopBarScalePercent < 100)
                ? (sTopBarScalePercent / 100f)
                : 1.0f;
        try {
            File overlayApk = sCachedOverlayApk;
            if (overlayApk == null || !overlayApk.isFile()) {
                overlayApk = buildRuntimeSkinOverlayApk(ctx, am, apkPath, want1234, wantBarScale);
                if (overlayApk == null || !overlayApk.isFile()) {
                    logTrace("overlay skip(" + source + "): runtime overlay build returned null");
                    return;
                }
                sCachedOverlayApk = overlayApk;
            }
            Method addAssetPath = AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
            addAssetPath.setAccessible(true);
            Object cookie = addAssetPath.invoke(am, overlayApk.getAbsolutePath());
            int cookieInt = (cookie instanceof Integer) ? (Integer) cookie : 0;
            if (cookieInt <= 0) {
                logTrace("overlay(" + source + ") addAssetPath failed cookie=" + cookie);
                return;
            }
            sOverlaidAssets.put(am, Boolean.TRUE);

            boolean num1234Ok = !want1234 || verifyAssetContains(am, NUM1234_SKIN_TARGETS[0], SkinXmlPatcher.SWITCH_IME_GLYPH);
            boolean styleOk = (wantBarScale >= 0.995f)
                    || verifyStyleOverlayEffective(am, wantBarScale);

            sAssetOverlayVerified = num1234Ok && styleOk;
            TopBarController.onSkinOverlayReady(styleOk ? wantBarScale : 1.0f);
            logTrace("overlay(" + source + ") am=" + Integer.toHexString(System.identityHashCode(am))
                    + " cookie=" + cookie
                    + " 1234=" + num1234Ok + " style=" + styleOk);
        } catch (Throwable t) {
            logTrace("overlay(" + source + ") err: " + t);
        }
    }

    private static File buildRuntimeSkinOverlayApk(
            Context ctx, AssetManager am, String moduleApkPath,
            boolean want1234, float wantBarScale) throws Exception {
        java.util.LinkedHashMap<String, byte[]> entries = new java.util.LinkedHashMap<>();

        if (want1234) {
            for (String path : NUM1234_SKIN_TARGETS) {
                String orig = readAssetUtf8(am, path);
                if (orig == null) continue;
                String patched = SkinXmlPatcher.patchNumberSymbolXml(orig);
                if (patched != null) {
                    entries.put(path, patched.getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        if (wantBarScale < 0.995f) {
            for (String path : STYLE_SKIN_TARGETS) {
                String orig = readAssetUtf8(am, path);
                if (orig == null) continue;
                String patched = SkinXmlPatcher.patchStyleXml(orig, wantBarScale);
                if (patched != null) {
                    entries.put(path, patched.getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        if (entries.isEmpty()) {
            return null;
        }
        File outFile = new File(ctx.getCacheDir(), "doubao_tweaks_skin_overlay.apk");
        File tmpFile = new File(ctx.getCacheDir(), "doubao_tweaks_skin_overlay.apk.tmp");
        try (ZipFile srcApk = new ZipFile(moduleApkPath);
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(tmpFile))) {
            for (String skeleton : new String[]{"AndroidManifest.xml", "resources.arsc"}) {
                ZipEntry ze = srcApk.getEntry(skeleton);
                if (ze != null) {
                    copyZipEntry(srcApk, ze, zos);
                }
            }
            for (java.util.Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry outEntry = new ZipEntry("assets/" + e.getKey());
                zos.putNextEntry(outEntry);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        if (outFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
        }
        if (!tmpFile.renameTo(outFile)) {
            return tmpFile;
        }
        return outFile;
    }

    private static boolean verifyStyleOverlayEffective(AssetManager am, float wantBarScale) {
        String content = readAssetUtf8(am, STYLE_SKIN_TARGETS[0]);
        if (content == null) return false;
        if (wantBarScale >= 0.995f) return true;
        // 正向核验：读取 cls_input_kbd_adaptive 的 padding1x 顶边距，确认已被缩小且不再等于原厂 57
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("cls_input_kbd_adaptive[^>]*padding1x=\"0,([0-9.]+),")
                .matcher(content);
        if (m.find()) {
            try {
                float top = Float.parseFloat(m.group(1));
                return top > 0f && top < 56.5f;
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    private static boolean verifyAssetContains(AssetManager am, String assetPath, String needle) {
        try (InputStream is = am.open(assetPath);
             BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains(needle)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            logTrace("verifyOverlay(" + assetPath + ") err: " + t);
        }
        return false;
    }

    private static String readAssetUtf8(AssetManager am, String assetPath) {
        try (InputStream is = am.open(assetPath);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            return baos.toString("UTF-8");
        } catch (Throwable t) {
            logTrace("readAssetUtf8(" + assetPath + ") err: " + t.getMessage());
            return null;
        }
    }

    private static void copyZipEntry(ZipFile zf, ZipEntry ze, ZipOutputStream zos) throws Exception {
        ZipEntry copy = new ZipEntry(ze.getName());
        zos.putNextEntry(copy);
        try (InputStream is = zf.getInputStream(ze)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                zos.write(buf, 0, n);
            }
        }
        zos.closeEntry();
    }

    private static String resolveModuleApkPath() {
        if (sModulePath != null && !sModulePath.isEmpty()) {
            return sModulePath;
        }
        Context ctx = sAppContext;
        if (ctx != null) {
            try {
                String dir = ctx.getPackageManager().getApplicationInfo(MODULE_PKG, 0).sourceDir;
                if (dir != null && !dir.isEmpty()) {
                    sModulePath = dir;
                    return dir;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void handleBoardTypeChanged() {
        final Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        Runnable task = () -> {
            try {
                Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
                if (jni == null) return;
                int board = (Integer) XposedHelpers.callMethod(jni, "getCurrentKbdType");
                if (board != BOARD_NUMBER_FROM_26) {
                    sLastNonNumFrom26Board = board;
                    return;
                }
                if (!sEnable1234ToSwitchIme) return;

                long now = SystemClock.uptimeMillis();
                if (now - sLastSwitchImeTriggerMs < 350L) {
                    return;
                }
                sLastSwitchImeTriggerMs = now;

                int restoreBoard = (sLastNonNumFrom26Board == BOARD_NUMBER_SYMBOL_EN
                        || sLastNonNumFrom26Board == BOARD_NUMBER_SYMBOL_CN)
                        ? sLastNonNumFrom26Board
                        : BOARD_NUMBER_SYMBOL_CN;
                XposedHelpers.callMethod(jni, "switchKeyboard", restoreBoard);

                sSwitchImeTriggerCount++;
                logTrace("1234 intercepted -> restore=" + restoreBoard
                        + " switchIme picker=" + sSwitchImeUsePicker);
                performSwitchIme();
            } catch (Throwable t) {
                logTrace("handleBoardTypeChanged err: " + t);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(task);
        }
    }

    private static void performSwitchIme() {
        InputMethodService svc = resolveImeService(sKeyboardJniClass);
        boolean switched = false;
        if (svc != null && !sSwitchImeUsePicker) {
            try {
                switched = svc.switchToNextInputMethod(false);
            } catch (Throwable t) {
                logTrace("switchToNextInputMethod err: " + t);
            }
        }
        if (!switched) {
            Context ctx = (svc != null) ? svc : sAppContext;
            if (ctx != null) {
                try {
                    InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showInputMethodPicker();
                        logTrace("showInputMethodPicker invoked");
                    }
                } catch (Throwable t) {
                    logTrace("showInputMethodPicker err: " + t);
                }
            }
        } else {
            logTrace("switchToNextInputMethod succeeded");
        }
    }

    private static String[] mergeTriggers(String[] orig) {
        Set<String> set = new LinkedHashSet<>();
        if (orig != null) {
            for (String s : orig) {
                if (s != null && !s.isEmpty()) set.add(s);
            }
        }
        for (String s : ENGLISH_ALPHA_TRIGGERS) {
            set.add(s);
        }
        return set.toArray(new String[0]);
    }

    private static void applyEnglishDirectTriggers(String reason) {
        final Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        Runnable task = () -> {
            try {
                Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
                if (jni == null) return;
                String[] target = sEnableEnDirect
                        ? mergeTriggers(sLastOriginalTriggers)
                        : sLastOriginalTriggers;
                sSelfCallingTriggers = true;
                try {
                    XposedHelpers.callMethod(jni, "setEnglishDirectTriggers", (Object) target);
                    sTriggersInjected = sEnableEnDirect;
                    if (sEnableEnDirect) sEnDirectApplyCount++;
                    logTrace("applyTriggers(" + reason + ") enDirect=" + sEnableEnDirect + " count=" + target.length);
                } finally {
                    sSelfCallingTriggers = false;
                }
            } catch (Throwable t) {
                logTrace("applyTriggers err: " + t);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(task);
        }
    }

    private static void handleSwitchedToEnglish(int lastChineseMode) {
        final Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        try {
            Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
            if (jni == null) return;

            boolean keeping = Boolean.TRUE.equals(
                    XposedHelpers.callMethod(jni, "isKeepingCompositionOnEnglishSwitch"));
            if (!keeping) {
                return;
            }

            boolean hwLookup = Boolean.TRUE.equals(
                    XposedHelpers.callMethod(jni, "isHandwritingLookupActive"));
            if (hwLookup) {
                logTrace("cn2en skip: handwritingLookupActive");
                return;
            }

            String rawText = (String) XposedHelpers.callStaticMethod(jniCls, "getCurrentPreeditCommitText");
            if (rawText == null || rawText.isEmpty()) {
                logTrace("cn2en keeping=true but rawText empty");
                return;
            }

            commitRawPreeditAndClear(jniCls, rawText, "cn2en fromMode=" + lastChineseMode,
                    () -> sCnToEnCommitCount++);
        } catch (Throwable t) {
            logTrace("handleSwitchedToEnglish err: " + t);
        }
    }

    /**
     * 需求 4 路径 A：拼音 composing 中切入数字面板（kNumber / 数字符号盘 / 1234 数字盘）时，
     * 抢在引擎把拼音按首候选汉字上屏之前，将未上屏原始拼音字母原样上屏并清理引擎残留。
     */
    private static void handleNumberBoardSwitchPreedit() {
        if (!sEnableCnNumRaw) return;
        final Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        Runnable task = () -> {
            try {
                Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
                if (jni == null) return;
                int board = (Integer) XposedHelpers.callMethod(jni, "getCurrentKbdType");
                if (board != BOARD_NUMBER && board != BOARD_NUMBER_SYMBOL_EN
                        && board != BOARD_NUMBER_SYMBOL_CN && board != BOARD_NUMBER_FROM_26) {
                    return;
                }
                String rawText = currentLatinPreedit(jniCls, jni);
                if (rawText == null) return;
                commitRawPreeditAndClear(jniCls, rawText, "numBoard=" + board,
                        () -> sCnNumRawCommitCount++);
            } catch (Throwable t) {
                logTrace("handleNumberBoardSwitchPreedit err: " + t);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(task);
        }
    }

    /**
     * 需求 4 路径 B/C：顶行数字键、字母键上滑数字、数字面板按键等数字输入统一走 executeCommit 漏斗，
     * 引擎默认把拼音按首候选汉字上屏再补数字（"x"+"2" -> "汉2"），此处改写为「原字母+数字」（"x2"）。
     * 候选点选（CommitSchemaSync.candidateClick）与无数字后缀提交（空格/回车/普通候选）零改写。
     */
    private static void rewriteDigitCommitIfNeeded(XC_MethodHook.MethodHookParam param) {
        if (!sEnableCnNumRaw || param.args == null || param.args.length < 8) return;
        if (!(param.args[0] instanceof String)) return;
        final Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        try {
            boolean candidateClick = false;
            Object sync = param.args[7];
            if (sync != null) {
                try {
                    candidateClick = XposedHelpers.getBooleanField(sync, "candidateClick");
                } catch (Throwable ignored) {
                    // 字段缺失（宿主升级）时退化为纯形状判定
                }
            }
            if (candidateClick) return;

            String rawText = (String) XposedHelpers.callStaticMethod(jniCls, "getCurrentPreeditCommitText");
            if (rawText == null || rawText.isEmpty()) return;

            String commitStr = (String) param.args[0];
            String rewritten = PinyinDigitRewrite.rewrite(commitStr, rawText, false);
            if (rewritten == null) return;

            Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
            if (jni != null && Boolean.TRUE.equals(
                    XposedHelpers.callMethod(jni, "isHandwritingLookupActive"))) {
                return;
            }

            param.args[0] = rewritten;
            sCnNumRawCommitCount++;
            logTrace("numRaw rewrite len=" + commitStr.length() + " -> len=" + rewritten.length());
        } catch (Throwable t) {
            logTrace("rewriteDigitCommitIfNeeded err: " + t);
        }
    }

    /** 当前未上屏的原始拼音（仅纯 ASCII 字母形态），手写找字或非字母 composing 返回 null。 */
    private static String currentLatinPreedit(Class<?> jniCls, Object jni) {
        try {
            if (jni != null && Boolean.TRUE.equals(
                    XposedHelpers.callMethod(jni, "isHandwritingLookupActive"))) {
                return null;
            }
            String rawText = (String) XposedHelpers.callStaticMethod(jniCls, "getCurrentPreeditCommitText");
            if (rawText == null || rawText.isEmpty()) return null;
            return PinyinDigitRewrite.isLatinLetters(rawText) ? rawText : null;
        } catch (Throwable t) {
            logTrace("currentLatinPreedit err: " + t);
            return null;
        }
    }

    /** 原字母上屏三步：setComposingText 原文 + finishComposingText + 清理引擎残留候选（与中切英同款）。 */
    private static void commitRawPreeditAndClear(
            final Class<?> jniCls, final String commitStr, final String reason, final Runnable onSuccess) {
        Runnable commitAndClear = () -> {
            try {
                InputConnection ic = resolveInputConnection(jniCls);
                if (ic == null) {
                    logTrace(reason + " err: InputConnection null len=" + commitStr.length());
                    return;
                }
                boolean committed = false;
                ic.beginBatchEdit();
                try {
                    boolean setOk = ic.setComposingText(commitStr, 1);
                    boolean finOk = setOk && ic.finishComposingText();
                    committed = finOk;
                } finally {
                    ic.endBatchEdit();
                }
                if (!committed) {
                    logTrace(reason + " skip clear: InputConnection commit failed len=" + commitStr.length());
                    return;
                }

                XposedHelpers.callStaticMethod(jniCls, "clearCompStr");

                // 通知原生引擎丢弃 kept composition 并收起候选栏
                BooleanSupplier alwaysTrue = () -> true;
                Runnable noop = () -> {};
                XposedHelpers.callStaticMethod(
                        jniCls,
                        "discardPreeditAfterRestart",
                        alwaysTrue,
                        noop,
                        noop);

                if (onSuccess != null) {
                    onSuccess.run();
                }
                logTrace(reason + " raw committed len=" + commitStr.length());
            } catch (Throwable t) {
                logTrace(reason + " commitAndClear err: " + t);
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            commitAndClear.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(commitAndClear);
        }
    }

    private static InputMethodService resolveImeService(Class<?> jniCls) {
        InputMethodService svc = sImeServiceRef.get();
        if (svc == null && jniCls != null) {
            try {
                Object fieldVal = XposedHelpers.getStaticObjectField(jniCls, "mImeService");
                if (fieldVal instanceof InputMethodService) {
                    svc = (InputMethodService) fieldVal;
                    sImeServiceRef = new WeakReference<>(svc);
                }
            } catch (Throwable ignored) {
            }
        }
        return svc;
    }

    static int getImeNavigationBarColor() {
        try {
            InputMethodService svc = sImeServiceRef.get();
            if (svc != null && svc.getWindow() != null && svc.getWindow().getWindow() != null) {
                return svc.getWindow().getWindow().getNavigationBarColor();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static void hideSoftInputNow(String reason) {
        try {
            InputMethodService svc = resolveImeService(sKeyboardJniClass);
            if (svc != null) {
                svc.requestHideSelf(0);
                logTrace("hideSoftInputNow(" + reason + ")");
            }
        } catch (Throwable t) {
            logTrace("hideSoftInputNow err: " + t.getMessage());
        }
    }

    private static File symbolCacheFile(Context ctx, String name) {
        if (ctx == null) return null;
        try {
            Context base = ctx;
            if (Build.VERSION.SDK_INT >= 24) {
                Context de = ctx.createDeviceProtectedStorageContext();
                if (de != null) base = de;
            }
            return new File(base.getFilesDir(), name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String hostApkStamp(Context ctx) {
        if (ctx == null) return "";
        try {
            String src = ctx.getApplicationInfo().sourceDir;
            if (src == null) return "";
            File apk = new File(src);
            return ApkSymbolCache.buildStamp(apk.length(), apk.lastModified(), MODULE_CACHE_VER);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static InputConnection resolveInputConnection(Class<?> jniCls) {
        InputMethodService svc = resolveImeService(jniCls);
        if (svc == null) return null;

        // 优先走豆包原生 InputConnectionWrapper（保持 SelectionTracker 同步），带 APK 版本戳与负缓存
        try {
            if (!sIcWrapperGetterSearched) {
                sIcWrapperGetterSearched = true;
                Context ctx = sAppContext != null ? sAppContext : svc.getApplicationContext();
                File cacheFile = symbolCacheFile(ctx, "xdoubao_ic_wrapper_cache");
                String stamp = hostApkStamp(ctx);
                ApkSymbolCache.Entry cached = ApkSymbolCache.read(cacheFile, stamp);
                if (cached != null) {
                    if (cached.found && svc.getClass().getName().equals(cached.className)) {
                        try {
                            Method m = svc.getClass().getDeclaredMethod(cached.memberName);
                            m.setAccessible(true);
                            sIcWrapperGetter = m;
                        } catch (Throwable ignored) {
                        }
                    }
                    // 负缓存命中（cached.found == false）直接跳过扫描
                } else {
                    for (Method m : svc.getClass().getDeclaredMethods()) {
                        if (m.getParameterCount() == 0
                                && "com.bytedance.android.input.editor.InputConnectionWrapper"
                                        .equals(m.getReturnType().getName())) {
                            m.setAccessible(true);
                            sIcWrapperGetter = m;
                            break;
                        }
                    }
                    if (!stamp.isEmpty() && cacheFile != null) {
                        if (sIcWrapperGetter != null) {
                            ApkSymbolCache.writeHit(cacheFile, stamp,
                                    svc.getClass().getName(), sIcWrapperGetter.getName());
                        } else {
                            ApkSymbolCache.writeFail(cacheFile, stamp, "not_found");
                        }
                    }
                }
            }
            if (sIcWrapperGetter != null) {
                Object wrapper = sIcWrapperGetter.invoke(svc);
                if (wrapper instanceof InputConnection) {
                    return (InputConnection) wrapper;
                }
            }
        } catch (Throwable t) {
            logTrace("resolveWrapper fallback: " + t.getMessage());
        }

        return svc.getCurrentInputConnection();
    }

    private static synchronized void initContext(Context ctx) {
        if (ctx == null) return;
        sAppContext = ctx;
        loadPrefs(ctx);
        pullConfigFromProvider(ctx, "initContext");
        pullConfigFromXSharedPrefs(ctx, "initContext");
        if (!sReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_QUERY_STATE);
            filter.addAction(ACTION_SET_CONFIG);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    String nonce = intent.getStringExtra("query_nonce");
                    if (ACTION_SET_CONFIG.equals(action)) {
                        // 安全设计：仅允许持有本模块 signature 权限的发送方触发，且权威配置从 ConfigProvider 拉取
                        sLastPulledConfigRev = -1L;
                        pullConfigFromProvider(context, "setConfigNotify");
                        pullConfigFromXSharedPrefs(context, "setConfigNotify");
                        broadcastState(context, nonce);
                    } else if (ACTION_QUERY_STATE.equals(action)) {
                        broadcastState(context, nonce);
                    }
                }
            };
            final String permControl = "com.ooxxcc.doubaoime.permission.CONTROL";
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(receiver, filter, permControl, null, Context.RECEIVER_EXPORTED);
                } else {
                    ctx.registerReceiver(receiver, filter, permControl, null);
                }
                sReceiverRegistered = true;
            } catch (Throwable t) {
                logTrace("registerReceiver err: " + t);
            }
        }
    }

    private static void pullConfigFromProvider(Context ctx, String source) {
        if (ctx == null) return;
        try {
            Bundle b = ctx.getContentResolver().call(
                    ConfigProvider.CONTENT_URI, ConfigProvider.METHOD_GET_CONFIG, null, null);
            if (b == null) return;
            long rev = b.getLong(ConfigProvider.KEY_CONFIG_REV, 0L);
            if (rev <= 0L || rev == sLastPulledConfigRev) return;
            sLastPulledConfigRev = rev;

            boolean oldEn = sEnableEnDirect;
            boolean oldShrink = sShrinkTopBarInChinese;
            int oldScale = sTopBarScalePercent;

            sEnableEnDirect = b.getBoolean(KEY_EN_DIRECT, sEnableEnDirect);
            sEnableCnToEnRaw = b.getBoolean(KEY_CN_TO_EN_RAW, sEnableCnToEnRaw);
            sEnableCnNumRaw = b.getBoolean(KEY_CN_NUM_RAW, sEnableCnNumRaw);
            sEnable1234ToSwitchIme = b.getBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            sSwitchImeUsePicker = b.getBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            sShrinkTopBarInChinese = b.getBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            sTopBarScalePercent = Math.max(60, Math.min(100, b.getInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)));
            sCompactBottomBar = b.getBoolean(KEY_COMPACT_BOTTOM_BAR, sCompactBottomBar);
            sBottomBarHeightDp = Math.max(28, Math.min(52, b.getInt(KEY_BOTTOM_BAR_HEIGHT_DP, sBottomBarHeightDp)));
            sBottomBarGlass = b.getBoolean(KEY_BOTTOM_BAR_GLASS, sBottomBarGlass);
            sBottomBarOpacity = Math.max(0, Math.min(95, b.getInt(KEY_BOTTOM_BAR_OPACITY, sBottomBarOpacity)));
            sBottomBarBlur = Math.max(4, Math.min(60, b.getInt(KEY_BOTTOM_BAR_BLUR, sBottomBarBlur)));
            sKeyboardBottomPaddingDp = Math.max(0, Math.min(48, b.getInt(KEY_KEYBOARD_BOTTOM_PADDING_DP, sKeyboardBottomPaddingDp)));
            sSwipeDismissTopBar = b.getBoolean(KEY_SWIPE_DISMISS_TOPBAR, sSwipeDismissTopBar);
            sFoldableNativeSplit = b.getBoolean(KEY_FOLDABLE_NATIVE_SPLIT, sFoldableNativeSplit);
            String json = b.getString(KEY_HIDDEN_OVERRIDES_JSON, "{}");
            HiddenConfigHook.applyLiveUpdate(json);
            savePrefs(ctx);
            if (oldEn != sEnableEnDirect) {
                applyEnglishDirectTriggers("providerSync");
            }
            if (oldShrink != sShrinkTopBarInChinese || oldScale != sTopBarScalePercent) {
                TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
            }
            applyLiveUiControllers();
            logTrace("providerSync(" + source + ") rev=" + rev + " hidden=" + HiddenConfigHook.getActiveOverrideCount());
        } catch (Throwable t) {
            if (!sProviderUnreachableLogged) {
                sProviderUnreachableLogged = true;
                logTrace("providerSync(" + source + ") fallback to xsp: " + t.getMessage());
            }
        }
    }

    private static void pullConfigFromXSharedPrefs(Context ctx, String source) {
        if (ctx == null) return;
        try {
            XSharedPreferences xsp = new XSharedPreferences(MODULE_PKG, ConfigActivity.LOCAL_UI_PREF);
            xsp.reload();
            long rev = xsp.getLong(ConfigProvider.KEY_CONFIG_REV, 0L);
            if (rev <= 0L || rev <= sLastPulledConfigRev) return;
            sLastPulledConfigRev = rev;

            boolean oldEn = sEnableEnDirect;
            boolean oldShrink = sShrinkTopBarInChinese;
            int oldScale = sTopBarScalePercent;

            sEnableEnDirect = xsp.getBoolean(KEY_EN_DIRECT, sEnableEnDirect);
            sEnableCnToEnRaw = xsp.getBoolean(KEY_CN_TO_EN_RAW, sEnableCnToEnRaw);
            sEnableCnNumRaw = xsp.getBoolean(KEY_CN_NUM_RAW, sEnableCnNumRaw);
            sEnable1234ToSwitchIme = xsp.getBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            sSwitchImeUsePicker = xsp.getBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            sShrinkTopBarInChinese = xsp.getBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            sTopBarScalePercent = Math.max(60, Math.min(100, xsp.getInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)));
            sCompactBottomBar = xsp.getBoolean(KEY_COMPACT_BOTTOM_BAR, sCompactBottomBar);
            sBottomBarHeightDp = Math.max(28, Math.min(52, xsp.getInt(KEY_BOTTOM_BAR_HEIGHT_DP, sBottomBarHeightDp)));
            sBottomBarGlass = xsp.getBoolean(KEY_BOTTOM_BAR_GLASS, sBottomBarGlass);
            sBottomBarOpacity = Math.max(0, Math.min(95, xsp.getInt(KEY_BOTTOM_BAR_OPACITY, sBottomBarOpacity)));
            sBottomBarBlur = Math.max(4, Math.min(60, xsp.getInt(KEY_BOTTOM_BAR_BLUR, sBottomBarBlur)));
            sKeyboardBottomPaddingDp = Math.max(0, Math.min(48, xsp.getInt(KEY_KEYBOARD_BOTTOM_PADDING_DP, sKeyboardBottomPaddingDp)));
            sSwipeDismissTopBar = xsp.getBoolean(KEY_SWIPE_DISMISS_TOPBAR, sSwipeDismissTopBar);
            sFoldableNativeSplit = xsp.getBoolean(KEY_FOLDABLE_NATIVE_SPLIT, sFoldableNativeSplit);
            String json = xsp.getString(KEY_HIDDEN_OVERRIDES_JSON, "{}");
            HiddenConfigHook.applyLiveUpdate(json);
            savePrefs(ctx);
            if (oldEn != sEnableEnDirect) {
                applyEnglishDirectTriggers("xspSync");
            }
            if (oldShrink != sShrinkTopBarInChinese || oldScale != sTopBarScalePercent) {
                TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
            }
            applyLiveUiControllers();
            logTrace("xspSync(" + source + ") rev=" + rev + " hidden=" + HiddenConfigHook.getActiveOverrideCount());
        } catch (Throwable t) {
            logTrace("xspSync(" + source + ") err: " + t.getMessage());
        }
    }

    private static void applyLiveUiControllers() {
        HyperBottomBarController.updateConfig(
                sCompactBottomBar, sBottomBarHeightDp, sBottomBarGlass, sBottomBarOpacity, sBottomBarBlur);
        KeyboardPaddingAndGestureController.updateConfig(
                sKeyboardBottomPaddingDp, sSwipeDismissTopBar);
        FoldableSplitController.updateConfig(sFoldableNativeSplit);
    }

    private static void loadPrefs(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            sEnableEnDirect = sp.getBoolean(KEY_EN_DIRECT, true);
            sEnableCnToEnRaw = sp.getBoolean(KEY_CN_TO_EN_RAW, true);
            sEnableCnNumRaw = sp.getBoolean(KEY_CN_NUM_RAW, true);
            sEnable1234ToSwitchIme = sp.getBoolean(KEY_NUM1234_TO_SWITCH_IME, true);
            sSwitchImeUsePicker = sp.getBoolean(KEY_SWITCH_IME_PICKER, false);
            sShrinkTopBarInChinese = sp.getBoolean(KEY_SHRINK_TOPBAR_CN, true);
            sTopBarScalePercent = sp.getInt(KEY_TOPBAR_SCALE_PERCENT, 80);
            sCompactBottomBar = sp.getBoolean(KEY_COMPACT_BOTTOM_BAR, false);
            sBottomBarHeightDp = sp.getInt(KEY_BOTTOM_BAR_HEIGHT_DP, 36);
            sBottomBarGlass = sp.getBoolean(KEY_BOTTOM_BAR_GLASS, false);
            sBottomBarOpacity = sp.getInt(KEY_BOTTOM_BAR_OPACITY, 40);
            sBottomBarBlur = sp.getInt(KEY_BOTTOM_BAR_BLUR, 20);
            sKeyboardBottomPaddingDp = sp.getInt(KEY_KEYBOARD_BOTTOM_PADDING_DP, 0);
            sSwipeDismissTopBar = sp.getBoolean(KEY_SWIPE_DISMISS_TOPBAR, true);
            sFoldableNativeSplit = sp.getBoolean(KEY_FOLDABLE_NATIVE_SPLIT, true);
            TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
            applyLiveUiControllers();
            HiddenConfigHook.loadFromJson(sp.getString(KEY_HIDDEN_OVERRIDES_JSON, "{}"));
        } catch (Throwable ignored) {
        }
    }

    private static void savePrefs(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            sp.edit()
                    .putBoolean(KEY_EN_DIRECT, sEnableEnDirect)
                    .putBoolean(KEY_CN_TO_EN_RAW, sEnableCnToEnRaw)
                    .putBoolean(KEY_CN_NUM_RAW, sEnableCnNumRaw)
                    .putBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme)
                    .putBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker)
                    .putBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese)
                    .putInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)
                    .putBoolean(KEY_COMPACT_BOTTOM_BAR, sCompactBottomBar)
                    .putInt(KEY_BOTTOM_BAR_HEIGHT_DP, sBottomBarHeightDp)
                    .putBoolean(KEY_BOTTOM_BAR_GLASS, sBottomBarGlass)
                    .putInt(KEY_BOTTOM_BAR_OPACITY, sBottomBarOpacity)
                    .putInt(KEY_BOTTOM_BAR_BLUR, sBottomBarBlur)
                    .putInt(KEY_KEYBOARD_BOTTOM_PADDING_DP, sKeyboardBottomPaddingDp)
                    .putBoolean(KEY_SWIPE_DISMISS_TOPBAR, sSwipeDismissTopBar)
                    .putBoolean(KEY_FOLDABLE_NATIVE_SPLIT, sFoldableNativeSplit)
                    .putString(KEY_HIDDEN_OVERRIDES_JSON, HiddenConfigHook.exportToJson())
                    .commit();
        } catch (Throwable ignored) {
        }
    }

    private static void broadcastState(Context ctx, String nonce) {
        try {
            Intent out = new Intent(ACTION_STATE_RESULT);
            out.setPackage(MODULE_PKG);
            if (nonce != null && !nonce.isEmpty()) {
                out.putExtra("query_nonce", nonce);
            }
            out.putExtra("active", true);
            out.putExtra(KEY_EN_DIRECT, sEnableEnDirect);
            out.putExtra(KEY_CN_TO_EN_RAW, sEnableCnToEnRaw);
            out.putExtra(KEY_CN_NUM_RAW, sEnableCnNumRaw);
            out.putExtra(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            out.putExtra(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            out.putExtra(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            out.putExtra(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent);
            out.putExtra(KEY_HIDDEN_OVERRIDES_JSON, HiddenConfigHook.exportToJson());
            out.putExtra("triggers_injected", sTriggersInjected);
            out.putExtra("en_direct_apply_count", sEnDirectApplyCount);
            out.putExtra("cn_to_en_commit_count", sCnToEnCommitCount);
            out.putExtra("cn_num_raw_commit_count", sCnNumRawCommitCount);
            out.putExtra("switch_ime_count", sSwitchImeTriggerCount);
            out.putExtra("overlay_verified", sAssetOverlayVerified);
            out.putExtra("topbar_status", TopBarController.statusSummary());
            out.putExtra("bottombar_status", HyperBottomBarController.statusSummary());
            out.putExtra("gesture_status", KeyboardPaddingAndGestureController.statusSummary());
            out.putExtra("hidden_status", HiddenConfigHook.statusSummary());
            out.putExtra("trace", dumpTrace());
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            logTrace("broadcastState err: " + t);
        }
    }
}
