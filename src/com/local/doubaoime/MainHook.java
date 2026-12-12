package com.local.doubaoime;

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

    public static final String MODULE_PKG = "com.local.doubaoime";
    public static final String TARGET_PKG = "com.bytedance.android.doubaoime";
    public static final String TAG = "DoubaoImeTweaks";

    public static final String ACTION_QUERY_STATE = "com.local.doubaoime.QUERY_STATE";
    public static final String ACTION_SET_CONFIG = "com.local.doubaoime.SET_CONFIG";
    public static final String ACTION_STATE_RESULT = "com.local.doubaoime.STATE_RESULT";

    public static final String KEY_EN_DIRECT = "english_direct_commit";
    public static final String KEY_CN_TO_EN_RAW = "cn_to_en_commit_raw";
    public static final String KEY_NUM1234_TO_SWITCH_IME = "num1234_to_switch_ime";
    public static final String KEY_SWITCH_IME_PICKER = "switch_ime_use_picker";
    public static final String KEY_SHRINK_TOPBAR_CN = "shrink_topbar_in_chinese";
    public static final String KEY_TOPBAR_SCALE_PERCENT = "topbar_scale_percent";
    public static final String KEY_HIDDEN_OVERRIDES_JSON = "hidden_overrides_json";
    private static final String PREF_NAME = "doubao_ime_tweaks_prefs";

    private static final int MODE_ENGLISH26 = 2;
    private static final int BOARD_NUMBER_SYMBOL_EN = 8;
    private static final int BOARD_NUMBER_SYMBOL_CN = 9;
    private static final int BOARD_NUMBER_FROM_26 = 10;

    private static final String[] ENGLISH_ALPHA_TRIGGERS = buildEnglishAlphaTriggers();

    private static volatile String sModulePath;
    private static volatile boolean sEnableEnDirect = true;
    private static volatile boolean sEnableCnToEnRaw = true;
    private static volatile boolean sEnable1234ToSwitchIme = true;
    private static volatile boolean sSwitchImeUsePicker = false;
    private static volatile boolean sShrinkTopBarInChinese = true;
    private static volatile int sTopBarScalePercent = 80;
    private static volatile long sLastPulledConfigRev = 0L;

    private static volatile String[] sLastOriginalTriggers = new String[0];
    private static volatile boolean sTriggersInjected = false;
    private static volatile boolean sSelfCallingTriggers = false;
    private static volatile int sEnDirectApplyCount = 0;
    private static volatile int sCnToEnCommitCount = 0;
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
        hookApplication(lpparam.classLoader);
        hookKeyboardView(lpparam.classLoader);
        hookImeService(lpparam.classLoader);
        hookKeyboardJni(lpparam.classLoader);
        TopBarController.installHooks(lpparam.classLoader);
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
                                initContext(ctx.getApplicationContext());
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
                        }
                    });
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

            // 需求 2：拦截 finishModeConfig(int newMode, int lastChineseMode)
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

            // 需求 3：拦截切入 kNumberFrom26 (10) -> 弹回原 26 键数字符号盘并切换系统输入法
            XposedHelpers.findAndHookMethod(
                    jniCls,
                    "onKeyboardBoardTypeChanged",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            handleBoardTypeChanged();
                            TopBarController.scheduleRefresh("boardTypeChanged", true);
                        }
                    });

            // 在 C++ 启动时传入 AssetManager 前也确保叠加皮肤覆盖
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
        if (wantBarScale < 0.995f && content.contains("padding1x=\"0,57,0,1.25\"")) {
            return false;
        }
        return true;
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

            final String commitStr = rawText;
            Runnable commitAndClear = () -> {
                try {
                    InputConnection ic = resolveInputConnection(jniCls);
                    if (ic == null) {
                        logTrace("cn2en err: InputConnection null for raw=" + commitStr);
                        return;
                    }
                    ic.beginBatchEdit();
                    ic.setComposingText(commitStr, 1);
                    ic.finishComposingText();
                    ic.endBatchEdit();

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

                    sCnToEnCommitCount++;
                    logTrace("cn2en raw committed='" + commitStr + "' fromMode=" + lastChineseMode);
                } catch (Throwable t) {
                    logTrace("cn2en commitAndClear err: " + t);
                }
            };

            if (Looper.myLooper() == Looper.getMainLooper()) {
                commitAndClear.run();
            } else {
                Handler h = getMainHandler();
                if (h != null) h.post(commitAndClear);
            }
        } catch (Throwable t) {
            logTrace("handleSwitchedToEnglish err: " + t);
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

    private static InputConnection resolveInputConnection(Class<?> jniCls) {
        InputMethodService svc = resolveImeService(jniCls);
        if (svc == null) return null;

        // 优先走豆包原生 InputConnectionWrapper（保持 SelectionTracker 同步）
        try {
            if (!sIcWrapperGetterSearched) {
                sIcWrapperGetterSearched = true;
                for (Method m : svc.getClass().getDeclaredMethods()) {
                    if (m.getParameterCount() == 0
                            && "com.bytedance.android.input.editor.InputConnectionWrapper"
                                    .equals(m.getReturnType().getName())) {
                        m.setAccessible(true);
                        sIcWrapperGetter = m;
                        break;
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
            sReceiverRegistered = true;
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_QUERY_STATE);
            filter.addAction(ACTION_SET_CONFIG);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (ACTION_SET_CONFIG.equals(action)) {
                        boolean changedEn = false;
                        boolean changedTopBar = false;
                        if (intent.hasExtra(KEY_EN_DIRECT)) {
                            boolean v = intent.getBooleanExtra(KEY_EN_DIRECT, true);
                            if (v != sEnableEnDirect) {
                                sEnableEnDirect = v;
                                changedEn = true;
                            }
                        }
                        if (intent.hasExtra(KEY_CN_TO_EN_RAW)) {
                            sEnableCnToEnRaw = intent.getBooleanExtra(KEY_CN_TO_EN_RAW, true);
                        }
                        if (intent.hasExtra(KEY_NUM1234_TO_SWITCH_IME)) {
                            sEnable1234ToSwitchIme = intent.getBooleanExtra(KEY_NUM1234_TO_SWITCH_IME, true);
                        }
                        if (intent.hasExtra(KEY_SWITCH_IME_PICKER)) {
                            sSwitchImeUsePicker = intent.getBooleanExtra(KEY_SWITCH_IME_PICKER, false);
                        }
                        if (intent.hasExtra(KEY_SHRINK_TOPBAR_CN)) {
                            boolean v = intent.getBooleanExtra(KEY_SHRINK_TOPBAR_CN, true);
                            if (v != sShrinkTopBarInChinese) {
                                sShrinkTopBarInChinese = v;
                                changedTopBar = true;
                            }
                        }
                        if (intent.hasExtra(KEY_TOPBAR_SCALE_PERCENT)) {
                            int v = intent.getIntExtra(KEY_TOPBAR_SCALE_PERCENT, 80);
                            if (v != sTopBarScalePercent) {
                                sTopBarScalePercent = Math.max(60, Math.min(100, v));
                                changedTopBar = true;
                            }
                        }
                        if (intent.hasExtra(KEY_HIDDEN_OVERRIDES_JSON)) {
                            String json = intent.getStringExtra(KEY_HIDDEN_OVERRIDES_JSON);
                            HiddenConfigHook.applyLiveUpdate(json);
                        }
                        savePrefs(context);
                        if (changedEn) {
                            applyEnglishDirectTriggers("configChanged");
                        }
                        if (changedTopBar) {
                            TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
                        }
                        logTrace("config updated enDirect=" + sEnableEnDirect
                                + " cn2enRaw=" + sEnableCnToEnRaw
                                + " 1234SwitchIme=" + sEnable1234ToSwitchIme
                                + " topBarScale=" + (sShrinkTopBarInChinese ? sTopBarScalePercent : 100) + "%"
                                + " hiddenOverrides=" + HiddenConfigHook.getActiveOverrideCount());
                        broadcastState(context);
                    } else if (ACTION_QUERY_STATE.equals(action)) {
                        broadcastState(context);
                    }
                }
            };
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    ctx.registerReceiver(receiver, filter);
                }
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
            sEnable1234ToSwitchIme = b.getBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            sSwitchImeUsePicker = b.getBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            sShrinkTopBarInChinese = b.getBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            sTopBarScalePercent = Math.max(60, Math.min(100, b.getInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)));
            String json = b.getString(KEY_HIDDEN_OVERRIDES_JSON, "{}");
            HiddenConfigHook.applyLiveUpdate(json);
            savePrefs(ctx);
            if (oldEn != sEnableEnDirect) {
                applyEnglishDirectTriggers("providerSync");
            }
            if (oldShrink != sShrinkTopBarInChinese || oldScale != sTopBarScalePercent) {
                TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
            }
            logTrace("providerSync(" + source + ") rev=" + rev + " hidden=" + HiddenConfigHook.getActiveOverrideCount());
        } catch (Throwable t) {
            logTrace("providerSync(" + source + ") err: " + t.getMessage());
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
            sEnable1234ToSwitchIme = xsp.getBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            sSwitchImeUsePicker = xsp.getBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            sShrinkTopBarInChinese = xsp.getBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            sTopBarScalePercent = Math.max(60, Math.min(100, xsp.getInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)));
            String json = xsp.getString(KEY_HIDDEN_OVERRIDES_JSON, "{}");
            HiddenConfigHook.applyLiveUpdate(json);
            savePrefs(ctx);
            if (oldEn != sEnableEnDirect) {
                applyEnglishDirectTriggers("xspSync");
            }
            if (oldShrink != sShrinkTopBarInChinese || oldScale != sTopBarScalePercent) {
                TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
            }
            logTrace("xspSync(" + source + ") rev=" + rev + " hidden=" + HiddenConfigHook.getActiveOverrideCount());
        } catch (Throwable t) {
            logTrace("xspSync(" + source + ") err: " + t.getMessage());
        }
    }

    private static void loadPrefs(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            sEnableEnDirect = sp.getBoolean(KEY_EN_DIRECT, true);
            sEnableCnToEnRaw = sp.getBoolean(KEY_CN_TO_EN_RAW, true);
            sEnable1234ToSwitchIme = sp.getBoolean(KEY_NUM1234_TO_SWITCH_IME, true);
            sSwitchImeUsePicker = sp.getBoolean(KEY_SWITCH_IME_PICKER, false);
            sShrinkTopBarInChinese = sp.getBoolean(KEY_SHRINK_TOPBAR_CN, true);
            sTopBarScalePercent = sp.getInt(KEY_TOPBAR_SCALE_PERCENT, 80);
            TopBarController.updateConfig(sShrinkTopBarInChinese, sTopBarScalePercent);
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
                    .putBoolean(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme)
                    .putBoolean(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker)
                    .putBoolean(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese)
                    .putInt(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent)
                    .putString(KEY_HIDDEN_OVERRIDES_JSON, HiddenConfigHook.exportToJson())
                    .commit();
        } catch (Throwable ignored) {
        }
    }

    private static void broadcastState(Context ctx) {
        try {
            Intent out = new Intent(ACTION_STATE_RESULT);
            out.setPackage(MODULE_PKG);
            out.putExtra("active", true);
            out.putExtra(KEY_EN_DIRECT, sEnableEnDirect);
            out.putExtra(KEY_CN_TO_EN_RAW, sEnableCnToEnRaw);
            out.putExtra(KEY_NUM1234_TO_SWITCH_IME, sEnable1234ToSwitchIme);
            out.putExtra(KEY_SWITCH_IME_PICKER, sSwitchImeUsePicker);
            out.putExtra(KEY_SHRINK_TOPBAR_CN, sShrinkTopBarInChinese);
            out.putExtra(KEY_TOPBAR_SCALE_PERCENT, sTopBarScalePercent);
            out.putExtra(KEY_HIDDEN_OVERRIDES_JSON, HiddenConfigHook.exportToJson());
            out.putExtra("triggers_injected", sTriggersInjected);
            out.putExtra("en_direct_apply_count", sEnDirectApplyCount);
            out.putExtra("cn_to_en_commit_count", sCnToEnCommitCount);
            out.putExtra("switch_ime_count", sSwitchImeTriggerCount);
            out.putExtra("overlay_verified", sAssetOverlayVerified);
            out.putExtra("topbar_status", TopBarController.statusSummary());
            out.putExtra("hidden_status", HiddenConfigHook.statusSummary());
            out.putExtra("trace", dumpTrace());
            ctx.sendBroadcast(out);
        } catch (Throwable t) {
            logTrace("broadcastState err: " + t);
        }
    }
}
