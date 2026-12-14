package com.ooxxcc.doubaoime;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * 键盘底边距实时可调（防漂移双 Tag）与顶栏下滑收起键盘控制器（参考 Leekin2/XGboard）：
 *
 * 1. 底边距实时调节（0~48dp，无需重启输入法）：
 *    以 TAG_BASE_PADDING + TAG_LAST_PADDING 两个 Tag 跟踪宿主原生 paddingBottom；
 *    宿主因横竖屏/单手模式/系统 insets 自行调整边距时自动识别新基准，绝不累加漂移。
 * 2. 顶栏单指下滑收起键盘（无需重启输入法）：
 *    仅在 keyboard_main_container_area 顶栏高度槽位内响应快速纵向单指下滑，
 *    触发后先以 ThreadLocal 防重入派发 ACTION_CANCEL 取消顶栏按钮误触，再收起键盘。
 */
public final class KeyboardPaddingAndGestureController {

    private static final int TAG_BASE_PADDING = 0x7f0b5a01;
    private static final int TAG_LAST_PADDING = 0x7f0b5a02;
    private static final int TAG_WATCHED_ATTACH = 0x7f0b5a03;
    private static final int TAG_ORIG_BG = 0x7f0b5a04;
    private static final int TAG_BG_APPLIED = 0x7f0b5a05;

    private static volatile int sBottomPaddingDp = 0;
    private static volatile boolean sSwipeDismissEnabled = true;
    private static volatile int sSwipeDismissCount = 0;
    private static volatile int sLastAppliedBottomPx = 0;

    private static volatile WeakReference<View> sPaddingTargetRef = new WeakReference<>(null);
    private static volatile WeakReference<ViewGroup> sMainContainerRef = new WeakReference<>(null);
    private static volatile WeakReference<View> sCandidateBarRef = new WeakReference<>(null);

    private static final Map<View, SwipeDismissGesture> GESTURES = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> sCancelling = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private KeyboardPaddingAndGestureController() {
    }

    public static void updateConfig(int bottomPaddingDp, boolean swipeDismissEnabled) {
        sBottomPaddingDp = Math.max(0, Math.min(48, bottomPaddingDp));
        sSwipeDismissEnabled = swipeDismissEnabled;
        refreshPaddingNow();
    }

    public static int getSwipeDismissCount() {
        return sSwipeDismissCount;
    }

    public static String statusSummary() {
        String padStr = sBottomPaddingDp > 0
                ? ("底边距 +" + sBottomPaddingDp + "dp(" + sLastAppliedBottomPx + "px)")
                : "底边距原厂";
        String swipeStr = sSwipeDismissEnabled
                ? ("下滑收起开(已触发 " + sSwipeDismissCount + " 次)")
                : "下滑收起关";
        return padStr + " · " + swipeStr;
    }

    /** 由 TopBarController 在捕获 InputViewRoot / mainContainer / native_candidate_bar 时登记。 */
    public static void bindViews(View rootView, ViewGroup mainContainer, View candidateBar) {
        if (rootView != null) {
            // InputViewRoot 自身由 InputViewModel 锁定固定像素高度；优先作用于其外层 WRAP_CONTENT 容器
            // （如 InputMethodService 的 android.R.id.inputArea），才能真正抬高键盘而不挤压最底行按键。
            View padTarget = resolvePaddingTarget(rootView);
            sPaddingTargetRef = new WeakReference<>(padTarget);
            if (padTarget.getTag(TAG_WATCHED_ATTACH) == null) {
                padTarget.setTag(TAG_WATCHED_ATTACH, Boolean.TRUE);
                padTarget.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        applyBottomPadding(v);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                    }
                });
            }
            applyBottomPadding(padTarget);
        }
        if (mainContainer != null) {
            sMainContainerRef = new WeakReference<>(mainContainer);
        }
        if (candidateBar != null) {
            sCandidateBarRef = new WeakReference<>(candidateBar);
        }
    }

    private static View resolvePaddingTarget(View rootView) {
        ViewParent p = rootView.getParent();
        if (p instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) p;
            ViewGroup.LayoutParams lp = parent.getLayoutParams();
            if (lp == null || lp.height == ViewGroup.LayoutParams.WRAP_CONTENT) {
                return parent;
            }
        }
        return rootView;
    }

    /** 每次 onWindowShown / 配置变更时刷新底边距，无需重启输入法即可生效。 */
    public static void refreshPaddingNow() {
        final View target = sPaddingTargetRef.get();
        if (target == null) return;
        target.post(new Runnable() {
            @Override
            public void run() {
                if (target.isAttachedToWindow()) {
                    applyBottomPadding(target);
                }
            }
        });
    }

    private static void applyBottomPadding(View v) {
        if (v == null) return;
        try {
            int dp = sBottomPaddingDp;
            Object last = v.getTag(TAG_LAST_PADDING);
            if (dp <= 0 && last == null) {
                sLastAppliedBottomPx = 0;
                return;
            }
            int current = v.getPaddingBottom();
            Object saved = v.getTag(TAG_BASE_PADDING);
            // 若宿主自己改过 paddingBottom（旋转/单手/insets），自动以宿主当前值作为新基准
            int base = (last instanceof Integer && current == (Integer) last && saved instanceof Integer)
                    ? (Integer) saved
                    : current;
            float density = v.getResources() != null ? v.getResources().getDisplayMetrics().density : 3f;
            int extraPx = Math.round(dp * density);
            int want = base + extraPx;
            v.setTag(TAG_BASE_PADDING, base);
            v.setTag(TAG_LAST_PADDING, want);
            sLastAppliedBottomPx = extraPx;
            if (current != want) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), want);
                MainHook.logTrace("KeyboardPadding applied: view=" + v.getClass().getSimpleName()
                        + " dp=" + dp + " base=" + base + " extraPx=" + extraPx + " want=" + want);
            }
            syncPaddingBackground(v, extraPx);
        } catch (Throwable t) {
            MainHook.logTrace("KeyboardPadding apply err: " + t.getMessage());
        }
    }

    private static void syncPaddingBackground(View v, int extraPx) {
        if (v == null) return;
        if (extraPx <= 0) {
            if (Boolean.TRUE.equals(v.getTag(TAG_BG_APPLIED))) {
                Object origBg = v.getTag(TAG_ORIG_BG);
                v.setBackground(origBg instanceof Drawable ? (Drawable) origBg : null);
                v.setTag(TAG_BG_APPLIED, Boolean.FALSE);
            }
            return;
        }
        int navColor = MainHook.getImeNavigationBarColor();
        if (Color.alpha(navColor) == 0) return;
        if (!Boolean.TRUE.equals(v.getTag(TAG_BG_APPLIED))) {
            Drawable cur = v.getBackground();
            if (cur != null) {
                // 宿主已有自带背景，不覆盖
                return;
            }
            v.setTag(TAG_ORIG_BG, null);
            v.setTag(TAG_BG_APPLIED, Boolean.TRUE);
            v.setBackground(new ColorDrawable(navColor));
        } else if (v.getBackground() instanceof ColorDrawable) {
            ColorDrawable cd = (ColorDrawable) v.getBackground();
            if (cd.getColor() != navColor) {
                cd.setColor(navColor);
            }
        }
    }

    public static void installHooks() {
        try {
            // RelativeLayout 未重写 dispatchTouchEvent，该方法声明在 ViewGroup 上
            XposedHelpers.findAndHookMethod(
                    ViewGroup.class,
                    "dispatchTouchEvent",
                    MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sSwipeDismissEnabled || Boolean.TRUE.equals(sCancelling.get())) return;
                            ViewGroup mainContainer = sMainContainerRef.get();
                            if (mainContainer == null || param.thisObject != mainContainer) return;
                            Object arg0 = param.args != null && param.args.length > 0 ? param.args[0] : null;
                            if (!(arg0 instanceof MotionEvent)) return;
                            if (handleContainerTouch(mainContainer, (MotionEvent) arg0)) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
            MainHook.logTrace("KeyboardPaddingAndGesture swipe-dismiss hook installed");
        } catch (Throwable t) {
            MainHook.logTrace("KeyboardPaddingAndGesture hook err: " + t.getMessage());
        }
    }

    private static boolean handleContainerTouch(ViewGroup container, MotionEvent event) {
        try {
            SwipeDismissGesture gesture;
            synchronized (GESTURES) {
                gesture = GESTURES.get(container);
                if (gesture == null) {
                    gesture = new SwipeDismissGesture();
                    GESTURES.put(container, gesture);
                }
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                int headerH = resolveTopBarHeightPx(container);
                float y = event.getY();
                boolean insideHeader = container.isShown() && headerH > 0 && y >= 0f && y <= headerH;
                gesture.begin(insideHeader, event.getPointerId(0),
                        event.getRawX(), event.getRawY(), event.getDownTime());
                return false;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                if (gesture.isConsumed()) return true;
                gesture.cancelForMultiTouch();
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                return gesture.finish();
            }
            if (action != MotionEvent.ACTION_MOVE || !gesture.isActive()) {
                return gesture.isConsumed();
            }
            if (gesture.isConsumed()) return true;
            if (!container.isShown() || event.getPointerCount() != 1) {
                gesture.reset();
                return false;
            }
            int idx = event.findPointerIndex(event.getPointerId(0));
            if (idx < 0) {
                gesture.reset();
                return false;
            }
            float density = container.getResources() != null
                    ? container.getResources().getDisplayMetrics().density : 3f;
            float slop = ViewConfiguration.get(container.getContext()).getScaledTouchSlop();
            if (!gesture.onMove(event.getPointerId(idx), event.getRawX(), event.getRawY(),
                    density, slop, event.getEventTime())) {
                return false;
            }

            // 命中顶栏下滑：先向子视图派发 ACTION_CANCEL 消除误触，再收起键盘
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            sCancelling.set(Boolean.TRUE);
            try {
                container.dispatchTouchEvent(cancel);
            } finally {
                sCancelling.set(Boolean.FALSE);
                cancel.recycle();
            }
            sSwipeDismissCount++;
            MainHook.hideSoftInputNow("topBarSwipeDown");
            return true;
        } catch (Throwable t) {
            MainHook.logTrace("swipeDismiss touch err: " + t.getMessage());
            return false;
        }
    }

    private static int resolveTopBarHeightPx(ViewGroup container) {
        View bar = sCandidateBarRef.get();
        if (bar != null && bar.getHeight() > 0) {
            return ScaledTouchGeometry.visualDimensionPx(bar.getHeight(), bar.getScaleY());
        }
        int cached = TopBarController.getLastTargetBarHeightPx();
        if (cached > 0) return cached;
        float density = container.getResources() != null
                ? container.getResources().getDisplayMetrics().density : 3f;
        return Math.round(48f * density);
    }
}
