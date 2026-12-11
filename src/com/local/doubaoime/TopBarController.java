package com.local.doubaoime;

import android.content.Context;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;

import java.lang.ref.WeakReference;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * 顶部工具栏 / 候选栏（CandidateToolbarHostLayout）改造控制器：
 * 1. 英文 26 键主键盘模式（kEnglish26 = 2）：隐藏顶部栏并同步收起键盘顶部留白（约 57dp），
 *    保持 KeyboardView 自身尺寸不变，仅通过负 topMargin 向上平移，按键零拉伸、触摸零偏移；
 * 2. 中文等非英文模式：按配置比例（默认 80%，即高度减少 20%）缩小顶部栏高度与键盘顶部留白，
 *    并在 CandidateToolbarHostLayout 测量/布局阶段对内部按钮、候选词、拼音串做等比缩放与满宽重排
 *    （已验证 CandidateToolbarHostLayout.drawChild 与 jm.h4 触摸逆矩阵原生兼容）。
 */
public final class TopBarController {

    private static final int BOARD_ENGLISH26 = 2;
    private static final int BOARD_MORE_CAND = 13;
    private static final int BOARD_SETTINGS = 14;
    private static final int BOARD_SWITCH = 12;

    private static volatile boolean sHideInEnglish = true;
    private static volatile boolean sShrinkInChinese = true;
    private static volatile int sScalePercent = 80;

    private static volatile float sActiveScale = 1.0f;
    private static volatile boolean sCurrentlyHidden = false;
    private static volatile boolean sNativeWantedVisible = true;
    private static volatile boolean sSelfUpdatingVisibility = false;

    private static volatile int sLastOrigBarH = 0;
    private static volatile int sLastAppliedBarH = 0;
    private static volatile int sLastDelta = 0;
    private static volatile int sLastBoardType = -1;
    private static volatile String sLastModeTag = "init";

    private static volatile WeakReference<View> sRootRef = new WeakReference<>(null);
    private static volatile Class<?> sInputViewModelClass;
    private static volatile Class<?> sKeyboardViewClass;
    private static volatile Class<?> sKeyboardJniClass;

    private TopBarController() {
    }

    public static void updateConfig(boolean hideInEnglish, boolean shrinkInChinese, int scalePercent) {
        sHideInEnglish = hideInEnglish;
        sShrinkInChinese = shrinkInChinese;
        sScalePercent = Math.max(60, Math.min(100, scalePercent));
        scheduleRefresh("configChanged");
    }

    public static String statusSummary() {
        if (sLastOrigBarH <= 0) {
            return "等待首次弹出键盘布局";
        }
        return "模式=" + sLastModeTag
                + " 原始高=" + sLastOrigBarH + "px"
                + " 现高=" + sLastAppliedBarH + "px"
                + " 收起=" + sLastDelta + "px"
                + " 缩放=" + Math.round(sActiveScale * 100) + "%";
    }

    public static void installHooks(ClassLoader cl) {
        try {
            sInputViewModelClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewModel", cl);
            sKeyboardViewClass = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.KeyboardView", cl);
            sKeyboardJniClass = XposedHelpers.findClass(
                    "com.bytedance.android.doubaoime.KeyboardJni", cl);
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController findClass err: " + t);
            return;
        }

        hookInputViewRoot(cl);
        hookCandidateToolbarHostLayout(cl);
        MainHook.logTrace("TopBarController hooks installed");
    }

    private static void hookInputViewRoot(ClassLoader cl) {
        try {
            Class<?> rootCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewRoot", cl);

            XposedHelpers.findAndHookMethod(
                    rootCls,
                    "setAreaLayout",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            apply(root, "setAreaLayout");
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    rootCls,
                    "n1",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            apply(root, "n1");
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    rootCls,
                    "r1",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            apply(root, "r1");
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
                            boolean reqVisible = (Boolean) param.args[0];
                            sNativeWantedVisible = reqVisible;
                            View root = (View) param.thisObject;
                            sRootRef = new WeakReference<>(root);
                            if (reqVisible && shouldHideTopBar(root)) {
                                param.args[0] = Boolean.FALSE;
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sSelfUpdatingVisibility) return;
                            View root = (View) param.thisObject;
                            if (shouldHideTopBar(root)) {
                                View bar = findByIdName(root, "native_candidate_bar");
                                if (bar != null && bar.getVisibility() != View.GONE) {
                                    bar.setVisibility(View.GONE);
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
            Class<?> hostCls = XposedHelpers.findClass(
                    "com.bytedance.common_biz.tool_bar.view.views.CandidateToolbarHostLayout", cl);

            XposedHelpers.findAndHookMethod(
                    hostCls,
                    "onMeasure",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            FrameLayout host = (FrameLayout) param.thisObject;
                            float scale = sActiveScale;
                            if (scale >= 0.99f || host.getVisibility() != View.VISIBLE) return;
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
                            float scale = sActiveScale;
                            int count = host.getChildCount();
                            if (scale >= 0.99f || host.getVisibility() != View.VISIBLE) {
                                for (int i = 0; i < count; i++) {
                                    View child = host.getChildAt(i);
                                    if (child != null) {
                                        if (child.getScaleX() != 1.0f) child.setScaleX(1.0f);
                                        if (child.getScaleY() != 1.0f) child.setScaleY(1.0f);
                                    }
                                }
                                return;
                            }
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
        final View root = sRootRef.get();
        if (root == null) return;
        Runnable r = () -> apply(root, reason);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            Handler h = MainHook.getMainHandler();
            if (h != null) h.post(r);
        }
    }

    private static int queryCurrentBoardType() {
        Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return -1;
        try {
            Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
            if (jni != null) {
                return (Integer) XposedHelpers.callMethod(jni, "getCurrentKbdType");
            }
        } catch (Throwable ignored) {
        }
        return -1;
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

    private static boolean shouldHideTopBar(View root) {
        if (!sHideInEnglish) return false;
        int board = queryCurrentBoardType();
        if (board != BOARD_ENGLISH26) return false;
        ViewGroup mainContainer = (ViewGroup) findByIdName(root, "keyboard_main_container_area");
        View bar = findByIdName(root, "native_candidate_bar");
        View kbd = findKeyboardView(mainContainer);
        return !hasOverlayPanelVisible(mainContainer, kbd, bar);
    }

    private static void apply(View root, String reason) {
        if (root == null || sInputViewModelClass == null) return;
        try {
            View boardArea = findByIdName(root, "keyboard_whole_board_area");
            ViewGroup mainContainer = (ViewGroup) findByIdName(root, "keyboard_main_container_area");
            View bar = findByIdName(root, "native_candidate_bar");
            if (boardArea == null || mainContainer == null || bar == null) return;
            View kbd = findKeyboardView(mainContainer);

            int origBarH = (Integer) XposedHelpers.callMethod(root, "E");
            if (origBarH <= 0) return;
            boolean useEditorMode = (Boolean) XposedHelpers.callMethod(root, "c0");
            int origWholeH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "p", useEditorMode);
            int origAreaH = (Integer) XposedHelpers.callStaticMethod(sInputViewModelClass, "i", useEditorMode);
            if (origWholeH <= 0 || origAreaH <= 0) return;

            int board = queryCurrentBoardType();
            boolean overlayOpen = hasOverlayPanelVisible(mainContainer, kbd, bar);
            boolean isFullPanelBoard = (board == BOARD_MORE_CAND || board == BOARD_SETTINGS || board == BOARD_SWITCH);

            boolean hideBar = false;
            float scale = 1.0f;
            String modeTag;

            if (overlayOpen || isFullPanelBoard) {
                modeTag = "overlay/panel";
            } else if (sHideInEnglish && board == BOARD_ENGLISH26) {
                hideBar = true;
                scale = 1.0f;
                modeTag = "en_hidden";
            } else if (sShrinkInChinese && sScalePercent < 100) {
                scale = sScalePercent / 100f;
                modeTag = "cn_shrink_" + sScalePercent + "%";
            } else {
                modeTag = "normal";
            }

            int targetBarH = hideBar ? 0 : Math.max(1, Math.round(origBarH * scale));
            int delta = Math.max(0, origBarH - targetBarH);

            sActiveScale = hideBar ? 1.0f : scale;
            boolean needLayout = false;

            ViewGroup.LayoutParams boardLp = boardArea.getLayoutParams();
            int targetWholeH = Math.max(1, origWholeH - delta);
            if (boardLp != null && boardLp.height != targetWholeH) {
                boardLp.height = targetWholeH;
                boardArea.setLayoutParams(boardLp);
                needLayout = true;
            }

            ViewGroup.LayoutParams containerLp = mainContainer.getLayoutParams();
            int targetAreaH = Math.max(1, origAreaH - delta);
            if (containerLp != null && containerLp.height != targetAreaH) {
                containerLp.height = targetAreaH;
                mainContainer.setLayoutParams(containerLp);
                needLayout = true;
            }

            if (kbd != null) {
                ViewGroup.LayoutParams kbdLp = kbd.getLayoutParams();
                if (kbdLp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) kbdLp;
                    int desiredTopMargin = -delta;
                    if (mlp.height != origAreaH || mlp.topMargin != desiredTopMargin) {
                        mlp.height = origAreaH;
                        mlp.topMargin = desiredTopMargin;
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

            if (hideBar) {
                if (bar.getVisibility() != View.GONE) {
                    sSelfUpdatingVisibility = true;
                    try {
                        bar.setVisibility(View.GONE);
                    } finally {
                        sSelfUpdatingVisibility = false;
                    }
                    needLayout = true;
                }
                sCurrentlyHidden = true;
            } else {
                if (sCurrentlyHidden && sNativeWantedVisible && bar.getVisibility() != View.VISIBLE) {
                    sSelfUpdatingVisibility = true;
                    try {
                        bar.setVisibility(View.VISIBLE);
                    } finally {
                        sSelfUpdatingVisibility = false;
                    }
                    needLayout = true;
                }
                sCurrentlyHidden = false;
            }

            if (needLayout || sLastBoardType != board || !modeTag.equals(sLastModeTag)) {
                bar.requestLayout();
                mainContainer.requestLayout();
                boardArea.requestLayout();
                root.requestLayout();
            }

            boolean changedLog = (sLastOrigBarH != origBarH
                    || sLastAppliedBarH != targetBarH
                    || sLastBoardType != board
                    || !modeTag.equals(sLastModeTag));
            sLastOrigBarH = origBarH;
            sLastAppliedBarH = targetBarH;
            sLastDelta = delta;
            sLastBoardType = board;
            sLastModeTag = modeTag;
            if (changedLog) {
                MainHook.logTrace("topBar(" + reason + ") board=" + board + " " + modeTag
                        + " orig=" + origBarH + " target=" + targetBarH + " delta=" + delta);
            }
        } catch (Throwable t) {
            MainHook.logTrace("TopBarController.apply err: " + t);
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
