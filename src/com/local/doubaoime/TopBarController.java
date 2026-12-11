package com.local.doubaoime;

import android.content.Context;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * 顶部工具栏 / 候选栏（CandidateToolbarHostLayout）原生同源改造控制器：
 *
 * 与旧版「布局后强改高度 + KeyboardView 负 topMargin」彻底不同，本实现从唯一真源同时对齐 C++ 与 Java：
 * 1. C++ 皮肤层（SkinXmlPatcher 运行期补丁）：
 *    - 中文模式：按比例缩放 style.xml / land/style.xml 中 cls_input_kbd*_adaptive* 的 padding1x 顶部值；
 *    - 英文 26 键主盘：独立克隆 cls_input_kbd_en_adaptive（padding1x 顶部归零）与 cls_input_kbd_en
 *      绑定至 input_kbd_english26.xml，避免被 C++ SyncPinyinEditorLayout 覆写。
 * 2. Java 布局真源层（Hook InputViewModel.a/b/o/l/i/p/q）：
 *    - 严格以本进程已加载的皮肤参数（sSkinEnHide / sSkinCnScale）为唯一依据，保证从第 0 帧起
 *      mKeyboardBoardArea、mKeyboardMainContainerArea、native_candidate_bar、MoreCandidateView、
 *      KeyboardView.updateScaleForHeight 与 C++ 皮肤顶部留白 1:1 像素对齐；
 *    - KeyboardView 始终保持 MATCH_PARENT、topMargin=0、mViewStretchScale=1.0，零闪烁、零按钮遮挡按键。
 * 3. 配套组件等比缩放层（CandidateToolbarHostLayout）：
 *    - 在中文缩小模式下开启 clipChildren/clipToPadding，对直接子视图（CandidateIdleView / CandidateListView 等）
 *      以 (availW/scale, availH/scale) 测量布局并施加 pivot(0,0) 等比缩放，满宽重排且触摸逆矩阵原生兼容。
 */
public final class TopBarController {

    private static final int BOARD_ENGLISH26 = 2;

    // 本进程启动时实际注入 C++ 皮肤 XML 的生效参数（保证 Java 与 C++ 永远 1:1 对齐）
    private static volatile boolean sSkinOverlayReady = false;
    private static volatile boolean sSkinEnHide = false;
    private static volatile float sSkinCnScale = 1.0f;

    // 用户在配置页保存的最新期望参数（用于状态页提示是否需要重启豆包输入法）
    private static volatile boolean sWantEnHide = true;
    private static volatile boolean sWantCnShrink = true;
    private static volatile int sWantScalePercent = 80;

    private static volatile boolean sEnglish26Active = false;
    private static volatile boolean sNativeWantedVisible = true;
    private static volatile boolean sSelfUpdatingVisibility = false;
    private static volatile boolean sCurrentlyHidden = false;

    private static volatile int sLastOrigBarH = 0;
    private static volatile int sLastTargetBarH = 0;
    private static volatile int sLastAreaH = 0;
    private static volatile float sLastActiveScale = 1.0f;
    private static volatile String sLastBoardEventName = "";
    private static volatile int sLastKbdType = -1;
    private static volatile boolean sLastIsEnKbd = false;
    private static volatile String sLastModeTag = "init";
    private static volatile int sLastLoggedKbdH = -1;

    private static volatile WeakReference<View> sRootRef = new WeakReference<>(null);
    private static volatile Class<?> sInputViewModelClass;
    private static volatile Class<?> sKeyboardViewClass;
    private static volatile Class<?> sKeyboardJniClass;
    private static volatile Field sFieldIsLand;
    private static volatile Field sFieldToolbarH;
    private static volatile Field sFieldEditorLess;

    private static final ThreadLocal<Integer> sModelHookDepth = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    private TopBarController() {
    }

    /**
     * 由 MainHook 在 AssetManager 叠加皮肤 XML 并校验通过后调用一次，锁定本进程 C++/Java 对齐参数。
     */
    public static void onSkinOverlayReady(boolean enHideActive, float cnScale) {
        sSkinEnHide = enHideActive;
        sSkinCnScale = (cnScale > 0.05f && cnScale < 0.995f) ? cnScale : 1.0f;
        sSkinOverlayReady = (sSkinEnHide || sSkinCnScale < 0.995f);
        MainHook.logTrace("TopBarController skin locked: enHide=" + sSkinEnHide
                + " cnScale=" + Math.round(sSkinCnScale * 100) + "%");
        scheduleRefresh("skinReady", true);
    }

    public static void updateConfig(boolean hideInEnglish, boolean shrinkInChinese, int scalePercent) {
        sWantEnHide = hideInEnglish;
        sWantCnShrink = shrinkInChinese;
        sWantScalePercent = Math.max(60, Math.min(100, scalePercent));
    }

    public static boolean isRestartPending() {
        float wantScale = (sWantCnShrink && sWantScalePercent < 100) ? (sWantScalePercent / 100f) : 1.0f;
        return (sWantEnHide != sSkinEnHide) || (Math.abs(wantScale - sSkinCnScale) > 0.005f);
    }

    public static String statusSummary() {
        String pending = isRestartPending() ? "（改动需重启豆包生效）" : "";
        if (!sSkinOverlayReady && sLastOrigBarH <= 0) {
            return "未启用或等待首次启动" + pending;
        }
        if (sLastOrigBarH <= 0) {
            return "皮肤已对齐（英隐=" + (sSkinEnHide ? "开" : "关")
                    + " 中缩=" + Math.round(sSkinCnScale * 100) + "%），等待弹起键盘" + pending;
        }
        return "模式=" + sLastModeTag
                + " 面板=" + (sLastBoardEventName.isEmpty() ? "?" : sLastBoardEventName)
                + " 原栏=" + sLastOrigBarH + "px"
                + " 现栏=" + sLastTargetBarH + "px"
                + " 缩放=" + Math.round(sLastActiveScale * 100) + "%"
                + pending;
    }

    public static void installHooks(ClassLoader cl) {
        try {
            sInputViewModelClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewModel", cl);
            sKeyboardViewClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.KeyboardView", cl);
            sKeyboardJniClass = XposedHelpers.findClass(
                    "com.bytedance.android.doubaoime.KeyboardJni", cl);
            sFieldIsLand = sInputViewModelClass.getDeclaredField("L");
            sFieldIsLand.setAccessible(true);
            sFieldToolbarH = sInputViewModelClass.getDeclaredField("i");
            sFieldToolbarH.setAccessible(true);
            sFieldEditorLess = sInputViewModelClass.getDeclaredField("l");
            sFieldEditorLess.setAccessible(true);
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController findClass err: " + t);
            return;
        }

        hookInputViewModel();
        hookInputViewRoot(cl);
        hookCandidateToolbarHostLayout(cl);
        hookKeyboardViewMetrics();
        MainHook.logTrace("TopBarController native-source hooks installed");
    }

    private static void hookKeyboardViewMetrics() {
        if (sKeyboardViewClass == null) return;
        try {
            XposedHelpers.findAndHookMethod(
                    sKeyboardViewClass,
                    "onSizeChanged",
                    int.class,
                    int.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            int w = (Integer) param.args[0];
                            int h = (Integer) param.args[1];
                            if (h <= 0 || h == sLastLoggedKbdH) return;
                            sLastLoggedKbdH = h;
                            try {
                                Object winName = XposedHelpers.getObjectField(param.thisObject, "mWindowName");
                                Object mScale = XposedHelpers.getObjectField(param.thisObject, "mScale");
                                Object stretch = XposedHelpers.getObjectField(param.thisObject, "mViewStretchScale");
                                Object mHeight = XposedHelpers.getObjectField(param.thisObject, "mHeight");
                                MainHook.logTrace("kbdSize(" + winName + ") " + w + "x" + h
                                        + " mH=" + mHeight
                                        + " scale=" + mScale
                                        + " stretch=" + stretch);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookKbdMetrics err: " + t);
        }
    }

    private static void hookInputViewModel() {
        if (sInputViewModelClass == null) return;
        try {
            // 1. 顶部栏高度 getter：a() / b() / o() / l()
            XC_MethodHook barHeightHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    sModelHookDepth.set(sModelHookDepth.get() + 1);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    int remaining = Math.max(0, sModelHookDepth.get() - 1);
                    sModelHookDepth.set(remaining);
                    if (remaining > 0 || !sSkinOverlayReady) return;
                    Object res = param.getResult();
                    if (!(res instanceof Integer)) return;
                    int orig = (Integer) res;
                    int target = computeTargetBarHeight(orig);
                    if (target != orig) {
                        param.setResult(target);
                    }
                }
            };

            for (String mName : new String[]{"a", "b", "o", "l"}) {
                XposedHelpers.findAndHookMethod(sInputViewModelClass, mName, barHeightHook);
            }

            // 2. 键盘总高 / 主容器高度 getter：p(boolean) / i(boolean)
            XC_MethodHook areaHeightHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    sModelHookDepth.set(sModelHookDepth.get() + 1);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    int remaining = Math.max(0, sModelHookDepth.get() - 1);
                    sModelHookDepth.set(remaining);
                    if (remaining > 0 || !sSkinOverlayReady) return;
                    Object res = param.getResult();
                    if (!(res instanceof Integer)) return;
                    int orig = (Integer) res;
                    boolean useEditor = Boolean.TRUE.equals(param.args[0]);
                    int delta = computeBarDelta(useEditor);
                    if (delta > 0 && orig > delta) {
                        param.setResult(orig - delta);
                    }
                }
            };

            XposedHelpers.findAndHookMethod(sInputViewModelClass, "i", boolean.class, areaHeightHook);
            XposedHelpers.findAndHookMethod(sInputViewModelClass, "p", boolean.class, areaHeightHook);

            // 3. KeyboardView.updateScaleForHeight 参考默认高度：q()
            //    与 i()/o()/l() 同步减去完全相同的 delta，保证 mViewStretchScale == 1.0f、按键零拉伸
            XposedHelpers.findAndHookMethod(
                    sInputViewModelClass,
                    "q",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            sModelHookDepth.set(sModelHookDepth.get() + 1);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            int remaining = Math.max(0, sModelHookDepth.get() - 1);
                            sModelHookDepth.set(remaining);
                            if (remaining > 0 || !sSkinOverlayReady) return;
                            Object res = param.getResult();
                            if (!(res instanceof Integer)) return;
                            int orig = (Integer) res;
                            int editorLess = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "e");
                            int delta = computeBarDelta(editorLess > 0);
                            if (delta > 0 && orig > delta) {
                                param.setResult(orig - delta);
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookInputViewModel err: " + t);
        }
    }

    private static void hookInputViewRoot(ClassLoader cl) {
        try {
            Class<?> rootCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewRoot", cl);

            // 在布局方法执行前先刷新当前是否英文 26 键面板，确保 InputViewModel.p/i/E 从第 0 帧即返回正确高度
            XC_MethodHook preBoardSyncHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    View root = (View) param.thisObject;
                    sRootRef = new WeakReference<>(root);
                    refreshBoardState();
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    View root = (View) param.thisObject;
                    sRootRef = new WeakReference<>(root);
                    syncLayout(root, param.method.getName());
                }
            };

            XposedHelpers.findAndHookMethod(rootCls, "setAreaLayout", boolean.class, preBoardSyncHook);
            XposedHelpers.findAndHookMethod(rootCls, "n1", preBoardSyncHook);
            XposedHelpers.findAndHookMethod(rootCls, "s0", preBoardSyncHook);
            XposedHelpers.findAndHookMethod(rootCls, "r1", preBoardSyncHook);

            // KeyboardJni.onKeyboardBoardTypeChanged 在主线程同步调用 InputViewRoot.t0()
            XposedHelpers.findAndHookMethod(
                    rootCls,
                    "t0",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            syncLayout(root, "t0");
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    rootCls,
                    "setNativeCandidateBarVisible",
                    boolean.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sSelfUpdatingVisibility) return;
                            boolean reqVisible = Boolean.TRUE.equals(param.args[0]);
                            sNativeWantedVisible = reqVisible;
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            refreshBoardState();
                            if (reqVisible && isEnglishHiddenActive()) {
                                param.args[0] = Boolean.FALSE;
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sSelfUpdatingVisibility) return;
                            View root = (View) param.thisObject;
                            if (isEnglishHiddenActive()) {
                                View bar = findByIdName(root, "native_candidate_bar");
                                if (bar != null && bar.getVisibility() != View.GONE) {
                                    setBarVisibilityInternal(bar, View.GONE);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookInputViewRoot err: " + t);
        }
    }

    private static void hookCandidateToolbarHostLayout(ClassLoader cl) {
        try {
            final Class<?> hostCls = XposedHelpers.findClass(
                    "com.bytedance.common_biz.tool_bar.view.views.CandidateToolbarHostLayout", cl);

            // 英文隐藏状态下拦截任何直接把 CandidateToolbarHostLayout 置为 VISIBLE 的调用，彻底杜绝闪现
            XposedHelpers.findAndHookMethod(
                    View.class,
                    "setVisibility",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sSelfUpdatingVisibility || !hostCls.isInstance(param.thisObject)) return;
                            int vis = (Integer) param.args[0];
                            if (vis == View.VISIBLE && isEnglishHiddenActive()) {
                                param.args[0] = View.GONE;
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    hostCls,
                    "onMeasure",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            FrameLayout host = (FrameLayout) param.thisObject;
                            float scale = getActiveChildScale();
                            if (scale >= 0.995f || host.getVisibility() != View.VISIBLE) {
                                return;
                            }
                            if (!host.getClipChildren()) host.setClipChildren(true);
                            if (!host.getClipToPadding()) host.setClipToPadding(true);

                            int availW = host.getMeasuredWidth() - host.getPaddingLeft() - host.getPaddingRight();
                            int availH = host.getMeasuredHeight() - host.getPaddingTop() - host.getPaddingBottom();
                            if (availW <= 0 || availH <= 0) return;

                            int logicalW = Math.max(1, Math.round(availW / scale));
                            int logicalH = Math.max(1, Math.round(availH / scale));
                            int wSpec = View.MeasureSpec.makeMeasureSpec(logicalW, View.MeasureSpec.EXACTLY);
                            int hSpec = View.MeasureSpec.makeMeasureSpec(logicalH, View.MeasureSpec.EXACTLY);

                            int count = host.getChildCount();
                            for (int i = 0; i < count; i++) {
                                View child = host.getChildAt(i);
                                if (child != null && child.getVisibility() != View.GONE) {
                                    child.measure(wSpec, hSpec);
                                }
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    FrameLayout.class,
                    "onLayout",
                    boolean.class,
                    int.class,
                    int.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!hostCls.isInstance(param.thisObject)) return;
                            FrameLayout host = (FrameLayout) param.thisObject;
                            float scale = getActiveChildScale();
                            int count = host.getChildCount();
                            if (scale >= 0.995f || host.getVisibility() != View.VISIBLE) {
                                for (int i = 0; i < count; i++) {
                                    View child = host.getChildAt(i);
                                    if (child != null) {
                                        if (child.getScaleX() != 1.0f) child.setScaleX(1.0f);
                                        if (child.getScaleY() != 1.0f) child.setScaleY(1.0f);
                                    }
                                }
                                return;
                            }
                            if (!host.getClipChildren()) host.setClipChildren(true);
                            if (!host.getClipToPadding()) host.setClipToPadding(true);

                            int padL = host.getPaddingLeft();
                            int padT = host.getPaddingTop();
                            int availW = host.getWidth() - padL - host.getPaddingRight();
                            int availH = host.getHeight() - padT - host.getPaddingBottom();
                            if (availW <= 0 || availH <= 0) return;

                            int logicalW = Math.max(1, Math.round(availW / scale));
                            int logicalH = Math.max(1, Math.round(availH / scale));
                            for (int i = 0; i < count; i++) {
                                View child = host.getChildAt(i);
                                if (child != null && child.getVisibility() != View.GONE) {
                                    child.layout(padL, padT, padL + logicalW, padT + logicalH);
                                    child.setPivotX(0f);
                                    child.setPivotY(0f);
                                    if (child.getScaleX() != scale) child.setScaleX(scale);
                                    if (child.getScaleY() != scale) child.setScaleY(scale);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookHost err: " + t);
        }
    }

    public static void scheduleRefresh(final String reason) {
        scheduleRefresh(reason, false);
    }

    public static void scheduleRefresh(final String reason, boolean frontOfQueue) {
        final View root = sRootRef.get();
        if (root == null) return;
        Runnable r = () -> syncLayout(root, reason);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            Handler h = MainHook.getMainHandler();
            if (h != null) {
                if (frontOfQueue) {
                    h.postAtFrontOfQueue(r);
                } else {
                    h.post(r);
                }
            }
        }
    }

    private static float getActiveChildScale() {
        if (!sSkinOverlayReady || isFloatingMode() || isEnglishHiddenActive()) {
            return 1.0f;
        }
        return sSkinCnScale;
    }

    private static boolean isFloatingMode() {
        if (sInputViewModelClass == null) return false;
        try {
            return Boolean.TRUE.equals(XposedHelpers.callStaticMethod(sInputViewModelClass, "x"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void refreshBoardState() {
        sEnglish26Active = queryIsEnglish26Board();
    }

    private static boolean queryIsEnglish26Board() {
        Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return false;
        try {
            Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
            if (jni == null) return false;
            String name = "";
            try {
                Object nameObj = XposedHelpers.callMethod(jni, "getBoardEventName");
                if (nameObj instanceof String) {
                    name = (String) nameObj;
                    if (!name.isEmpty()) sLastBoardEventName = name;
                }
            } catch (Throwable ignored) {
            }
            int kbdType = -1;
            try {
                kbdType = (Integer) XposedHelpers.callMethod(jni, "getCurrentKbdType");
                sLastKbdType = kbdType;
            } catch (Throwable ignored) {
            }
            boolean isEnKbd = false;
            try {
                isEnKbd = Boolean.TRUE.equals(XposedHelpers.callMethod(jni, "IsEnglishKeyboard"));
                sLastIsEnKbd = isEnKbd;
            } catch (Throwable ignored) {
            }
            if (kbdType == BOARD_ENGLISH26) {
                return true;
            }
            if ("key_letter_english".equals(name) || "key_26_land_letter_english".equals(name)) {
                return true;
            }
            // 若 IsEnglishKeyboard() 为真且当前不是数字符号/九宫格/手写盘，也视为英文 26 键主盘
            if (isEnKbd && !name.contains("number") && !name.contains("symbol")
                    && !name.contains("9") && !name.contains("write") && !name.contains("stroke")) {
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isEnglishHiddenActive() {
        if (!sSkinEnHide || !sEnglish26Active || isFloatingMode()) {
            return false;
        }
        View root = sRootRef.get();
        if (root != null) {
            ViewGroup mainContainer = (ViewGroup) findByIdName(root, "keyboard_main_container_area");
            View bar = findByIdName(root, "native_candidate_bar");
            View kbd = findKeyboardView(mainContainer);
            if (hasOverlayPanelVisible(mainContainer, kbd, bar)) {
                return false;
            }
        }
        return true;
    }

    private static int computeTargetBarHeight(int origBarH) {
        if (origBarH <= 0 || !sSkinOverlayReady || isFloatingMode()) {
            return origBarH;
        }
        if (isEnglishHiddenActive()) {
            return 0;
        }
        if (sSkinCnScale < 0.995f) {
            return Math.max(1, Math.round(origBarH * sSkinCnScale));
        }
        return origBarH;
    }

    /**
     * 读取未 Hook 改动的原生顶部栏像素高度（自动压入深度保护，避免触发 l() 的二次缩放）。
     */
    private static int computeRawBarHeight(boolean useEditor) {
        Class<?> cls = sInputViewModelClass;
        if (cls == null) return 0;
        int prevDepth = sModelHookDepth.get();
        sModelHookDepth.set(prevDepth + 1);
        try {
            boolean isLand = (sFieldIsLand != null && sFieldIsLand.getBoolean(null))
                    || Boolean.TRUE.equals(XposedHelpers.callStaticMethod(cls, "A"));
            if (isLand) {
                return (Integer) XposedHelpers.callStaticMethod(cls, "l");
            }
            int baseToolbarH = (sFieldToolbarH != null) ? sFieldToolbarH.getInt(null) : 0;
            int editorLess = (sFieldEditorLess != null) ? sFieldEditorLess.getInt(null) : 0;
            return useEditor ? Math.max(0, baseToolbarH - editorLess) : baseToolbarH;
        } catch (Throwable ignored) {
            return 0;
        } finally {
            sModelHookDepth.set(prevDepth);
        }
    }

    private static int computeBarDelta(boolean useEditor) {
        if (!sSkinOverlayReady || isFloatingMode()) return 0;
        int orig = computeRawBarHeight(useEditor);
        if (orig <= 0) return 0;
        int target = computeTargetBarHeight(orig);
        return Math.max(0, orig - target);
    }

    private static void syncLayout(View root, String reason) {
        if (root == null || sInputViewModelClass == null || !sSkinOverlayReady) return;
        try {
            refreshBoardState();
            if (isFloatingMode()) return;

            View boardArea = findByIdName(root, "keyboard_whole_board_area");
            ViewGroup mainContainer = (ViewGroup) findByIdName(root, "keyboard_main_container_area");
            View bar = findByIdName(root, "native_candidate_bar");
            if (boardArea == null || mainContainer == null || bar == null) return;

            boolean useEditor = Boolean.TRUE.equals(XposedHelpers.callMethod(root, "c0"));
            boolean hideNow = isEnglishHiddenActive();
            float childScale = getActiveChildScale();

            int targetWholeH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "p", useEditor);
            int targetAreaH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "i", useEditor);
            int targetBarH = (Integer) XposedHelpers.callMethod(root, "E");
            if (targetWholeH <= 0 || targetAreaH <= 0) return;

            int rawBarH = computeRawBarHeight(useEditor);

            boolean needLayout = false;

            ViewGroup.LayoutParams boardLp = boardArea.getLayoutParams();
            if (boardLp != null && boardLp.height != targetWholeH) {
                boardLp.height = targetWholeH;
                boardArea.setLayoutParams(boardLp);
                needLayout = true;
            }

            ViewGroup.LayoutParams containerLp = mainContainer.getLayoutParams();
            if (containerLp != null && containerLp.height != targetAreaH) {
                containerLp.height = targetAreaH;
                mainContainer.setLayoutParams(containerLp);
                needLayout = true;
            }

            // 确保 KeyboardView 永远保持原生 MATCH_PARENT 且 topMargin=0（彻底消除负 margin 错位）
            View kbd = findKeyboardView(mainContainer);
            if (kbd != null) {
                ViewGroup.LayoutParams kbdLp = kbd.getLayoutParams();
                if (kbdLp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) kbdLp;
                    if (mlp.height != ViewGroup.LayoutParams.MATCH_PARENT || mlp.topMargin != 0) {
                        mlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                        mlp.topMargin = 0;
                        kbd.setLayoutParams(mlp);
                        needLayout = true;
                    }
                }
            }

            ViewGroup.LayoutParams barLp = bar.getLayoutParams();
            if (barLp != null && barLp.height != targetBarH) {
                barLp.height = targetBarH;
                bar.setLayoutParams(barLp);
                needLayout = true;
            }

            if (hideNow) {
                if (bar.getVisibility() != View.GONE) {
                    setBarVisibilityInternal(bar, View.GONE);
                    needLayout = true;
                }
                sCurrentlyHidden = true;
            } else {
                if (sCurrentlyHidden && sNativeWantedVisible && bar.getVisibility() != View.VISIBLE) {
                    setBarVisibilityInternal(bar, View.VISIBLE);
                    needLayout = true;
                }
                sCurrentlyHidden = false;
            }

            String modeTag = hideNow
                    ? "en_hidden"
                    : (childScale < 0.995f ? "cn_shrink_" + Math.round(childScale * 100) + "%" : "normal");

            if (needLayout || !modeTag.equals(sLastModeTag)) {
                bar.requestLayout();
                mainContainer.requestLayout();
                boardArea.requestLayout();
                root.requestLayout();
            }

            boolean changedLog = (sLastOrigBarH != rawBarH
                    || sLastTargetBarH != targetBarH
                    || sLastAreaH != targetAreaH
                    || !modeTag.equals(sLastModeTag));
            sLastOrigBarH = rawBarH;
            sLastTargetBarH = targetBarH;
            sLastAreaH = targetAreaH;
            sLastActiveScale = childScale;
            sLastModeTag = modeTag;
            if (changedLog) {
                int barRealH = bar.getHeight();
                int kbdRealH = (kbd != null) ? kbd.getHeight() : -1;
                int rootRealH = root.getHeight();
                MainHook.logTrace("topBar(" + reason + ") board=" + sLastBoardEventName
                        + "/t=" + sLastKbdType + "/en=" + sLastIsEnKbd
                        + " " + modeTag
                        + " origBar=" + rawBarH + " targetBar=" + targetBarH
                        + " areaH=" + targetAreaH + " real(bar=" + barRealH
                        + ",kbd=" + kbdRealH + ",root=" + rootRealH + ") editor=" + useEditor);
            }
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController.syncLayout err: " + t);
        }
    }

    private static void setBarVisibilityInternal(View bar, int visibility) {
        sSelfUpdatingVisibility = true;
        try {
            bar.setVisibility(visibility);
        } finally {
            sSelfUpdatingVisibility = false;
        }
    }

    private static boolean hasOverlayPanelVisible(ViewGroup container, View kbdView, View bar) {
        if (container == null) return false;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = container.getChildAt(i);
            if (child == null || child == kbdView || child == bar) continue;
            if (child.getVisibility() == View.VISIBLE) {
                String cn = child.getClass().getSimpleName();
                if (cn.contains("HandWriting")
                        || cn.contains("Toolbox")
                        || cn.contains("Clipboard")
                        || cn.contains("CommonPhrase")
                        || cn.contains("Asr")
                        || cn.contains("MoreCandidate")
                        || cn.contains("SuperAssociation")
                        || cn.contains("Stretch")
                        || cn.contains("Wizard")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static View findKeyboardView(ViewGroup container) {
        if (container == null || sKeyboardViewClass == null) return null;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = container.getChildAt(i);
            if (child != null && sKeyboardViewClass.isInstance(child)) {
                return child;
            }
        }
        return null;
    }

    private static View findByIdName(View root, String idName) {
        if (root == null) return null;
        Context ctx = root.getContext();
        if (ctx == null) return null;
        Resources res = ctx.getResources();
        if (res == null) return null;
        int id = res.getIdentifier(idName, "id", MainHook.TARGET_PKG);
        if (id == 0) return null;
        return root.findViewById(id);
    }
}
