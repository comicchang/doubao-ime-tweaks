package com.ooxxcc.doubaoime;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 顶部工具栏 / 候选栏原生同源等比缩高控制器（中/英/符号全盘统一）：
 *
 * 1. C++ 皮肤层（SkinXmlPatcher 运行期补丁）：
 *    按统一比例缩放 style.xml / land/style.xml 中 cls_input_kbd*_adaptive* 的 padding1x 顶部值，
 *    使所有键盘面板保持恒定高度与自然顶边留白，彻底避免切换中/英或弹出粘贴条时的拉伸与闪烁。
 * 2. Java 布局真源层（Hook InputViewModel.a/b/o/l/i/p/q）：
 *    以本进程已加载的皮肤缩放比例 sSkinBarScale 为唯一真源，保证从第 0 帧起
 *    mKeyboardBoardArea、mKeyboardMainContainerArea、native_candidate_bar、MoreCandidateView、
 *    KeyboardView.updateScaleForHeight 与 C++ 皮肤顶部留白 1:1 像素对齐，
 *    KeyboardView 始终保持 MATCH_PARENT、topMargin=0、mViewStretchScale=1.0。
 * 3. 父容器统一缩放层（keyboard_main_container_area）：
 *    在共同父容器 RelativeLayout 的 onMeasure/onLayout 阶段，对所有位于顶栏槽位的直接子视图
 *    （CandidateToolbarHostLayout、ImeToolBarContainer 跨平台粘贴条、AsrWaveView、
 *    SmartOrganizeRichTextWarningView 等）统一施加逻辑逆向放大 + pivot(0,0) 等比缩放，
 *    满宽重排且触摸事件由父容器按子视图逆矩阵原生精确映射。
 */
public final class TopBarController {

    // 本进程启动时实际注入 C++ 皮肤 XML 的生效缩放系数（保证 Java 与 C++ 永远 1:1 恒定对齐）
    private static volatile boolean sSkinOverlayReady = false;
    private static volatile float sSkinBarScale = 1.0f;

    // 用户在配置页保存的最新期望参数（用于状态页提示是否需要重启豆包输入法）
    private static volatile boolean sWantShrink = true;
    private static volatile int sWantScalePercent = 80;

    private static volatile int sLastOrigBarH = 0;
    private static volatile int sLastTargetBarH = 0;
    private static volatile int sLastAreaH = 0;
    private static volatile float sLastActiveScale = 1.0f;
    private static volatile String sLastModeTag = "init";
    private static volatile int sLastLoggedKbdH = -1;

    private static volatile WeakReference<View> sRootRef = new WeakReference<>(null);
    private static volatile WeakReference<ViewGroup> sMainContainerRef = new WeakReference<>(null);
    private static volatile WeakReference<View> sCandidateBarRef = new WeakReference<>(null);
    private static volatile Class<?> sInputViewModelClass;
    private static volatile Class<?> sKeyboardViewClass;
    private static volatile Field sFieldIsLand;
    private static volatile Field sFieldToolbarH;
    private static volatile Field sFieldEditorLess;
    private static volatile Method sMethodUseEditor;
    private static volatile Method sMethodTargetBarHeight;

    private static final ThreadLocal<Integer> sModelHookDepth = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    /**
     * 标记当前是否正处于 KeyboardView -> native_candidate_bar 绕过父容器直发触摸事件的路径
     * （覆盖 l0.onTouch 单指主路径与 InputViewRoot.P 多指辅路径，使用可重入深度计数）。
     */
    private static final ThreadLocal<Integer> sSyntheticForwardDepth = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    private TopBarController() {
    }

    /**
     * 由 MainHook 在 AssetManager 叠加皮肤 XML 并校验通过后调用一次，锁定本进程 C++/Java 对齐比例。
     */
    public static void onSkinOverlayReady(float barScale) {
        sSkinBarScale = (barScale > 0.05f && barScale < 0.995f) ? barScale : 1.0f;
        sSkinOverlayReady = (sSkinBarScale < 0.995f);
        MainHook.logTrace("TopBarController skin locked: barScale=" + Math.round(sSkinBarScale * 100) + "%");
        scheduleRefresh("skinReady", true);
    }

    public static void updateConfig(boolean shrinkTopBar, int scalePercent) {
        sWantShrink = shrinkTopBar;
        sWantScalePercent = Math.max(60, Math.min(100, scalePercent));
    }

    public static boolean isRestartPending() {
        float wantScale = (sWantShrink && sWantScalePercent < 100) ? (sWantScalePercent / 100f) : 1.0f;
        return Math.abs(wantScale - sSkinBarScale) > 0.005f;
    }

    public static int getLastTargetBarHeightPx() {
        return sLastTargetBarH;
    }

    public static String statusSummary() {
        String pending = isRestartPending() ? "（改动需重启豆包生效）" : "";
        if (!sSkinOverlayReady && sLastOrigBarH <= 0) {
            return "未启用或等待首次启动" + pending;
        }
        if (sLastOrigBarH <= 0) {
            return "皮肤已对齐（顶栏统一=" + Math.round(sSkinBarScale * 100) + "%），等待弹起键盘" + pending;
        }
        return "模式=" + sLastModeTag
                + " 原栏=" + sLastOrigBarH + "px"
                + " 现栏=" + sLastTargetBarH + "px"
                + " 缩放=" + Math.round(sLastActiveScale * 100) + "%"
                + pending;
    }

    public static void installHooks(ClassLoader cl) {
        installHooks(cl, DexSymbolResolver.DoubaoSymbols.empty());
    }

    public static void installHooks(ClassLoader cl, DexSymbolResolver.DoubaoSymbols symbols) {
        try {
            sInputViewModelClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewModel", cl);
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController find InputViewModel err: " + t);
        }
        try {
            sKeyboardViewClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.KeyboardView", cl);
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController find KeyboardView err: " + t);
        }
        if (sInputViewModelClass != null) {
            try { sFieldIsLand = sInputViewModelClass.getDeclaredField("L"); sFieldIsLand.setAccessible(true); } catch (Throwable ignored) {}
            try { sFieldToolbarH = sInputViewModelClass.getDeclaredField("i"); sFieldToolbarH.setAccessible(true); } catch (Throwable ignored) {}
            try { sFieldEditorLess = sInputViewModelClass.getDeclaredField("l"); sFieldEditorLess.setAccessible(true); } catch (Throwable ignored) {}
        }

        hookInputViewModel();
        hookInputViewRoot(cl, symbols);
        hookMainContainerTopBarScaling();
        hookSyntheticCandidateTouch(cl);
        hookKeyboardViewMetrics();
        MainHook.logTrace("TopBarController uniform native-source hooks installed");
    }

    /**
     * 修复候选栏缩放后触摸区域与视觉错位问题：
     * 豆包在 {@code InputViewRoot.addKeyboardView} 中将 {@code KeyboardView.bringToFront()}
     * 置于 {@code native_candidate_bar} 之上，再通过 {@code KeyboardView.setOnTouchListener(l0)}
     * 拦截落在候选栏区域的触摸并直接调用 {@code frameLayout.dispatchTouchEvent(...)}，
     * 既绕过了父容器 {@code keyboard_main_container_area} 对 {@code scaleX/scaleY} 的逆矩阵变换，
     * 又按未缩放的 {@code frameLayout.getWidth()/getHeight()} 做命中判定（导致点歪与抢占首行按键）。
     *
     * 此处做两层精确对齐：
     * 1. 包装 {@code KeyboardView} 的 {@code OnTouchListener}：在按下落入“逻辑宽高内、可见缩放宽高外”
     *    的溢出带时直接放行给 {@code KeyboardView}；其余事件进入直发深度计数。
     * 2. 在 {@code CandidateToolbarHostLayout.dispatchTouchEvent} 中对直发路径收到的事件施加
     *    {@code scale(1/sx, 1/sy)} 逆变换，覆盖全部触点与历史采样，与视觉 1:1 像素对齐。
     */
    private static void hookSyntheticCandidateTouch(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    View.class,
                    "setOnTouchListener",
                    View.OnTouchListener.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sKeyboardViewClass == null || !sKeyboardViewClass.isInstance(param.thisObject)) {
                                return;
                            }
                            Object arg = param.args[0];
                            if (!(arg instanceof View.OnTouchListener)) {
                                return;
                            }
                            if (arg instanceof ScaledCandidateForwardingListener) {
                                return;
                            }
                            param.args[0] = new ScaledCandidateForwardingListener((View.OnTouchListener) arg);
                        }
                    });

            Class<?> rootCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewRoot", cl);
            Class<?> kbdCls = sKeyboardViewClass;
            int forwardHooked = 0;
            for (Method m : rootCls.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 5
                        && (kbdCls == null || p[0] == kbdCls)
                        && FrameLayout.class.isAssignableFrom(p[1])
                        && p[2] == MotionEvent.class
                        && p[3] == int.class
                        && p[4] == int.class) {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            sSyntheticForwardDepth.set(sSyntheticForwardDepth.get() + 1);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            sSyntheticForwardDepth.set(Math.max(0, sSyntheticForwardDepth.get() - 1));
                        }
                    });
                    forwardHooked++;
                }
            }

            Class<?> hostCls = XposedHelpers.findClass(
                    "com.bytedance.common_biz.tool_bar.view.views.CandidateToolbarHostLayout", cl);
            XposedHelpers.findAndHookMethod(
                    hostCls, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sSyntheticForwardDepth.get() <= 0) return;
                            if (!(param.thisObject instanceof View)) return;
                            MotionEvent ev = (MotionEvent) param.args[0];
                            if (ev == null) return;
                            View v = (View) param.thisObject;
                            float sx = v.getScaleX();
                            float sy = v.getScaleY();
                            if (ScaledTouchGeometry.isScaled(sx, sy)) {
                                float invX = 1.0f / ScaledTouchGeometry.effectiveScale(sx);
                                float invY = 1.0f / ScaledTouchGeometry.effectiveScale(sy);
                                Matrix inv = new Matrix();
                                inv.setScale(invX, invY);
                                ev.transform(inv);
                            }
                        }
                    });
            MainHook.logTrace("TopBarController synthetic candidate touch aligned: forwarders="
                    + forwardHooked + " + kbdTouchWrapper");
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookSyntheticCandidateTouch err: " + t.getMessage());
        }
    }

    private static final class ScaledCandidateForwardingListener implements View.OnTouchListener {
        private final View.OnTouchListener mDelegate;
        private final int[] mKbdLoc = new int[2];
        private final int[] mBarLoc = new int[2];
        private boolean mPrimaryForwarded = false;

        ScaledCandidateForwardingListener(View.OnTouchListener delegate) {
            this.mDelegate = delegate;
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (event == null) {
                return mDelegate.onTouch(v, null);
            }
            int action = event.getActionMasked();
            View bar = resolveCandidateBar(v);
            if (action == MotionEvent.ACTION_DOWN) {
                if (isPointerInOverhang(v, bar, event, 0)) {
                    if (mPrimaryForwarded) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        try {
                            callDelegateWithDepth(v, cancel);
                        } finally {
                            cancel.recycle();
                        }
                    }
                    mPrimaryForwarded = false;
                    return false;
                }
                boolean handled = callDelegateWithDepth(v, event);
                mPrimaryForwarded = handled;
                return handled;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN && !mPrimaryForwarded) {
                int idx = event.getActionIndex();
                if (idx >= 0 && idx < event.getPointerCount()
                        && isPointerInOverhang(v, bar, event, idx)) {
                    return false;
                }
            }
            boolean handled = callDelegateWithDepth(v, event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mPrimaryForwarded = false;
            }
            return handled;
        }

        private boolean callDelegateWithDepth(View v, MotionEvent event) {
            sSyntheticForwardDepth.set(sSyntheticForwardDepth.get() + 1);
            try {
                return mDelegate.onTouch(v, event);
            } finally {
                sSyntheticForwardDepth.set(Math.max(0, sSyntheticForwardDepth.get() - 1));
            }
        }

        private boolean isPointerInOverhang(View kbd, View bar, MotionEvent event, int pointerIndex) {
            if (bar == null || bar.getVisibility() != View.VISIBLE
                    || !bar.isAttachedToWindow() || bar.getWidth() <= 0 || bar.getHeight() <= 0) {
                return false;
            }
            float sx = bar.getScaleX();
            float sy = bar.getScaleY();
            if (!ScaledTouchGeometry.isScaled(sx, sy)) {
                return false;
            }
            kbd.getLocationInWindow(mKbdLoc);
            bar.getLocationInWindow(mBarLoc);
            float localX = event.getX(pointerIndex) + mKbdLoc[0] - mBarLoc[0];
            float localY = event.getY(pointerIndex) + mKbdLoc[1] - mBarLoc[1];
            return ScaledTouchGeometry.isInScaledOverhang(
                    localX, localY, bar.getWidth(), bar.getHeight(), sx, sy);
        }

        private View resolveCandidateBar(View kbd) {
            View cached = sCandidateBarRef.get();
            if (cached != null && cached.isAttachedToWindow()) {
                return cached;
            }
            ViewParent p = kbd.getParent();
            if (p instanceof View) {
                View found = findByIdName((View) p, "native_candidate_bar");
                if (found != null) {
                    sCandidateBarRef = new WeakReference<>(found);
                    return found;
                }
            }
            return cached;
        }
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
                try {
                    XposedHelpers.findAndHookMethod(sInputViewModelClass, mName, barHeightHook);
                } catch (Throwable t) {
                    MainHook.logTrace("TopBarController hook " + mName + " err: " + t);
                }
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

            for (String mName : new String[]{"i", "p"}) {
                try {
                    XposedHelpers.findAndHookMethod(sInputViewModelClass, mName, boolean.class, areaHeightHook);
                } catch (Throwable t) {
                    MainHook.logTrace("TopBarController hook " + mName + "(boolean) err: " + t);
                }
            }

            // 3. KeyboardView.updateScaleForHeight 参考默认高度：q()
            try {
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
                                try {
                                    Object res = param.getResult();
                                    if (!(res instanceof Integer)) return;
                                    int orig = (Integer) res;
                                    Object rawEditorLess = XposedHelpers.callStaticMethod(sInputViewModelClass, "e");
                                    if (!(rawEditorLess instanceof Number)) return;
                                    int editorLess = ((Number) rawEditorLess).intValue();
                                    int delta = computeBarDelta(editorLess > 0);
                                    if (delta > 0 && orig > delta) {
                                        param.setResult(orig - delta);
                                    }
                                } catch (Throwable t) {
                                    MainHook.logTrace("TopBarController q() after err: " + t);
                                }
                            }
                        });
            } catch (Throwable t) {
                MainHook.logTrace("TopBarController hook q() err: " + t);
            }
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookInputViewModel err: " + t);
        }
    }

    private static void hookInputViewRoot(ClassLoader cl, DexSymbolResolver.DoubaoSymbols symbols) {
        try {
            Class<?> rootCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewRoot", cl);
            DexSymbolResolver.DoubaoSymbols syms = (symbols != null)
                    ? symbols : DexSymbolResolver.DoubaoSymbols.empty();

            sMethodUseEditor = resolveZeroArgMethod(rootCls, syms.rootUseEditor, boolean.class, "g0", "c0");
            sMethodTargetBarHeight = resolveZeroArgMethod(rootCls, syms.rootTargetBarHeight, int.class, "H", "E");

            XC_MethodHook rootTrackHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    View root = (View) param.thisObject;
                    sRootRef = new WeakReference<>(root);
                    ViewGroup mainContainer = sMainContainerRef.get();
                    if (mainContainer == null) {
                        View mc = findByIdName(root, "keyboard_main_container_area");
                        if (mc instanceof ViewGroup) {
                            mainContainer = (ViewGroup) mc;
                            sMainContainerRef = new WeakReference<>(mainContainer);
                        }
                    }
                    View bar = findByIdName(root, "native_candidate_bar");
                    if (bar != null) {
                        sCandidateBarRef = new WeakReference<>(bar);
                    }
                    KeyboardPaddingAndGestureController.bindViews(root, mainContainer, bar);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    View root = (View) param.thisObject;
                    sRootRef = new WeakReference<>(root);
                    syncLayout(root, param.method.getName());
                    ViewGroup mainContainer = sMainContainerRef.get();
                    View bar = findByIdName(root, "native_candidate_bar");
                    if (bar != null) {
                        sCandidateBarRef = new WeakReference<>(bar);
                    }
                    KeyboardPaddingAndGestureController.bindViews(root, mainContainer, bar);
                }
            };

            StringBuilder hookedNames = new StringBuilder();
            try {
                XposedHelpers.findAndHookMethod(rootCls, "setAreaLayout", boolean.class, rootTrackHook);
                hookedNames.append("setAreaLayout");
            } catch (Throwable t) {
                MainHook.logTrace("TopBarController hook setAreaLayout err: " + t);
            }

            java.util.LinkedHashSet<Method> layoutMethods = new java.util.LinkedHashSet<>();
            addVoidZeroArgMethod(layoutMethods, rootCls, syms.rootRefreshMainArea, "w0", "n1");
            addVoidZeroArgMethod(layoutMethods, rootCls, syms.rootApplyCandidateRefactor, "t1", "s0");
            addVoidZeroArgMethod(layoutMethods, rootCls, syms.rootUpdateCandidateBarHeight, "x1", "r1");
            for (Method m : layoutMethods) {
                try {
                    XposedBridge.hookMethod(m, rootTrackHook);
                    if (hookedNames.length() > 0) hookedNames.append(',');
                    hookedNames.append(m.getName());
                } catch (Throwable t) {
                    MainHook.logTrace("TopBarController hook " + m.getName() + " err: " + t);
                }
            }
            MainHook.logTrace("TopBarController InputViewRoot ready: useEditor="
                    + (sMethodUseEditor != null ? sMethodUseEditor.getName() : "null")
                    + " barH=" + (sMethodTargetBarHeight != null ? sMethodTargetBarHeight.getName() : "null")
                    + " hooks=[" + hookedNames + "]");
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookInputViewRoot err: " + t);
        }
    }

    private static Method resolveZeroArgMethod(
            Class<?> cls, String preferred, Class<?> returnType, String... fallbacks) {
        if (preferred != null && !preferred.isEmpty()) {
            Method m = tryZeroArgMethod(cls, preferred, returnType);
            if (m != null) return m;
        }
        for (String name : fallbacks) {
            Method m = tryZeroArgMethod(cls, name, returnType);
            if (m != null) return m;
        }
        return null;
    }

    private static void addVoidZeroArgMethod(
            java.util.Set<Method> out, Class<?> cls, String preferred, String... fallbacks) {
        Method m = resolveZeroArgMethod(cls, preferred, void.class, fallbacks);
        if (m != null) {
            out.add(m);
        }
    }

    private static Method tryZeroArgMethod(Class<?> cls, String name, Class<?> returnType) {
        if (cls == null || name == null || name.isEmpty()) return null;
        try {
            Method m = cls.getDeclaredMethod(name);
            if (m.getReturnType() == returnType && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean invokeUseEditor(View root) {
        Method m = sMethodUseEditor;
        if (m == null || root == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(root));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int invokeTargetBarHeight(View root, boolean useEditor) {
        Method m = sMethodTargetBarHeight;
        if (m != null && root != null) {
            try {
                Object res = m.invoke(root);
                if (res instanceof Integer) {
                    return (Integer) res;
                }
            } catch (Throwable ignored) {
            }
        }
        return computeTargetBarHeight(computeRawBarHeight(useEditor));
    }

    /**
     * 在共同父容器 keyboard_main_container_area（RelativeLayout）层统一对「顶部栏槽位」子视图施加等比缩放：
     * 自动覆盖 CandidateToolbarHostLayout、ImeToolBarContainer（跨平台粘贴/剪贴板/提示条）、
     * AsrWaveView（语音识别波形与文字条）、SmartOrganizeRichTextWarningView 及未来新增的任意顶栏组件。
     */
    private static void hookMainContainerTopBarScaling() {
        try {
            XposedHelpers.findAndHookMethod(
                    android.widget.RelativeLayout.class,
                    "onMeasure",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            ViewGroup mainContainer = sMainContainerRef.get();
                            if (mainContainer == null || param.thisObject != mainContainer) return;
                            float scale = getActiveBarScale();
                            if (scale >= 0.995f) return;

                            int mainW = mainContainer.getMeasuredWidth()
                                    - mainContainer.getPaddingLeft() - mainContainer.getPaddingRight();
                            int mainH = mainContainer.getMeasuredHeight()
                                    - mainContainer.getPaddingTop() - mainContainer.getPaddingBottom();
                            if (mainW <= 0 || mainH <= 0) return;

                            int refBarH = resolveExpectedTopBarHeight();
                            if (refBarH <= 0) return;

                            int count = mainContainer.getChildCount();
                            for (int i = 0; i < count; i++) {
                                View child = mainContainer.getChildAt(i);
                                if (!isTopBarSlotChild(child, mainH, refBarH)) continue;
                                int childH = resolveTopBarSlotHeight(child);
                                int marginL = 0;
                                int marginR = 0;
                                ViewGroup.LayoutParams lp = child.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    marginL = ((ViewGroup.MarginLayoutParams) lp).leftMargin;
                                    marginR = ((ViewGroup.MarginLayoutParams) lp).rightMargin;
                                }
                                int availW = mainW - marginL - marginR;
                                if (availW <= 0 || childH <= 0) continue;

                                if (child instanceof ViewGroup) {
                                    ViewGroup vg = (ViewGroup) child;
                                    if (!vg.getClipChildren()) vg.setClipChildren(true);
                                    if (!vg.getClipToPadding()) vg.setClipToPadding(true);
                                }

                                int logicalW = Math.max(1, Math.round(availW / scale));
                                int logicalH = Math.max(1, Math.round(childH / scale));
                                int wSpec = View.MeasureSpec.makeMeasureSpec(logicalW, View.MeasureSpec.EXACTLY);
                                int hSpec = View.MeasureSpec.makeMeasureSpec(logicalH, View.MeasureSpec.EXACTLY);
                                child.measure(wSpec, hSpec);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    android.widget.RelativeLayout.class,
                    "onLayout",
                    boolean.class,
                    int.class,
                    int.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            ViewGroup mainContainer = sMainContainerRef.get();
                            if (mainContainer == null || param.thisObject != mainContainer) return;

                            float scale = getActiveBarScale();
                            int padL = mainContainer.getPaddingLeft();
                            int padT = mainContainer.getPaddingTop();
                            int mainW = mainContainer.getWidth() - padL - mainContainer.getPaddingRight();
                            int mainH = mainContainer.getHeight() - padT - mainContainer.getPaddingBottom();
                            int refBarH = resolveExpectedTopBarHeight();
                            int count = mainContainer.getChildCount();

                            for (int i = 0; i < count; i++) {
                                View child = mainContainer.getChildAt(i);
                                if (child == null) continue;
                                boolean isTopBar = (scale < 0.995f && mainW > 0 && mainH > 0 && refBarH > 0
                                        && isTopBarSlotChild(child, mainH, refBarH));
                                if (!isTopBar) {
                                    if (child.getScaleX() != 1.0f) child.setScaleX(1.0f);
                                    if (child.getScaleY() != 1.0f) child.setScaleY(1.0f);
                                    continue;
                                }
                                int childH = resolveTopBarSlotHeight(child);
                                int marginL = 0;
                                int marginR = 0;
                                ViewGroup.LayoutParams lp = child.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    marginL = ((ViewGroup.MarginLayoutParams) lp).leftMargin;
                                    marginR = ((ViewGroup.MarginLayoutParams) lp).rightMargin;
                                }
                                int availW = mainW - marginL - marginR;
                                if (availW <= 0 || childH <= 0) continue;

                                if (child instanceof ViewGroup) {
                                    ViewGroup vg = (ViewGroup) child;
                                    if (!vg.getClipChildren()) vg.setClipChildren(true);
                                    if (!vg.getClipToPadding()) vg.setClipToPadding(true);
                                }

                                int logicalW = Math.max(1, Math.round(availW / scale));
                                int logicalH = Math.max(1, Math.round(childH / scale));
                                int left = padL + marginL;
                                child.layout(left, padT, left + logicalW, padT + logicalH);
                                child.setPivotX(0f);
                                child.setPivotY(0f);
                                if (child.getScaleX() != scale) child.setScaleX(scale);
                                if (child.getScaleY() != scale) child.setScaleY(scale);
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController hookMainContainer err: " + t);
        }
    }

    private static int resolveExpectedTopBarHeight() {
        View root = sRootRef.get();
        if (root != null) {
            try {
                boolean useEditor = invokeUseEditor(root);
                int raw = computeRawBarHeight(useEditor);
                if (raw > 0) {
                    return Math.max(1, Math.round(raw * sSkinBarScale));
                }
            } catch (Throwable ignored) {
            }
        }
        return sLastTargetBarH;
    }

    private static boolean isTopBarSlotChild(View child, int mainH, int refBarH) {
        if (child == null || child.getVisibility() != View.VISIBLE) return false;
        if (sKeyboardViewClass != null && sKeyboardViewClass.isInstance(child)) return false;
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp == null) return false;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            if (((ViewGroup.MarginLayoutParams) lp).topMargin > 4) {
                return false;
            }
        }
        int h = resolveTopBarSlotHeight(child);
        if (h <= 0) return false;
        // 仅匹配位于顶部的顶栏高度组件（高度 <= refBarH + 8 且严格小于半个键盘区，排除全盘子面板）
        return h <= refBarH + 8 && h < (mainH / 2);
    }

    private static int resolveTopBarSlotHeight(View child) {
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp != null && lp.height > 0) {
            return lp.height;
        }
        int mh = child.getMeasuredHeight();
        if (mh <= 0) return 0;
        float sy = child.getScaleY();
        return (sy > 0.1f && sy < 0.995f) ? Math.round(mh * sy) : mh;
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

    private static float getActiveBarScale() {
        if (!sSkinOverlayReady || isFloatingMode()) {
            return 1.0f;
        }
        return sSkinBarScale;
    }

    private static boolean isFloatingMode() {
        if (sInputViewModelClass == null) return false;
        try {
            return Boolean.TRUE.equals(XposedHelpers.callStaticMethod(sInputViewModelClass, "x"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int computeTargetBarHeight(int origBarH) {
        if (origBarH <= 0 || !sSkinOverlayReady || isFloatingMode()) {
            return origBarH;
        }
        if (sSkinBarScale < 0.995f) {
            return Math.max(1, Math.round(origBarH * sSkinBarScale));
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
            if (isFloatingMode()) return;

            View boardArea = findByIdName(root, "keyboard_whole_board_area");
            ViewGroup mainContainer = (ViewGroup) findByIdName(root, "keyboard_main_container_area");
            View bar = findByIdName(root, "native_candidate_bar");
            if (boardArea == null || mainContainer == null || bar == null) return;
            sMainContainerRef = new WeakReference<>(mainContainer);
            sCandidateBarRef = new WeakReference<>(bar);

            boolean useEditor = invokeUseEditor(root);
            float childScale = getActiveBarScale();

            int targetWholeH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "p", useEditor);
            int targetAreaH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "i", useEditor);
            int targetBarH = invokeTargetBarHeight(root, useEditor);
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

            String modeTag = (childScale < 0.995f)
                    ? ("uniform_" + Math.round(childScale * 100) + "%")
                    : "normal";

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
                MainHook.logTrace("topBar(" + reason + ") " + modeTag
                        + " origBar=" + rawBarH + " targetBar=" + targetBarH
                        + " areaH=" + targetAreaH + " real(bar=" + barRealH
                        + ",kbd=" + kbdRealH + ",root=" + rootRealH + ") editor=" + useEditor);
            }
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController.syncLayout err: " + t);
        }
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
