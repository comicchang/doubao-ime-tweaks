package com.ooxxcc.doubaoime;

import android.app.Dialog;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.PopupWindow;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * HyperOS 全面屏底部增强栏控制器（参考 Leekin2/XGboard CompactBar 设计，适配豆包输入法）：
 *
 * 1. 底栏瘦身（默认 55dp -> 36dp，可选 32~48dp）：
 *    Hook 系统注入到每个输入法进程的 InputMethodServiceInjector.addMiuiBottomView(..., ViewGroup miuiBottomArea)，
 *    按 com.miui.phrase 资源名幂等压缩高度、居中左右按钮、按比例调整红点与引导图，并将光标滑动条上抬 12dp
 *    避开底部全面屏手势条（同时解除祖先容器裁剪）。关闭开关时自动按保存的原厂 Tag 还原，无需重启输入法。
 * 2. HyperOS 原生毛玻璃 + 弹窗防穿透：
 *    经 ViewRootImpl.createBackgroundBlurDrawable() 叠加系统实时模糊与可调透明度；
 *    Hook PopupWindow.showAtLocation/showAsDropDown 监控剪贴板/切换器弹窗，重叠时自动切回不透明原色，
 *    避免弹窗内容透过毛玻璃穿帮；若系统缺失接口则一次熔断不再重试。
 */
public final class HyperBottomBarController implements View.OnLayoutChangeListener {

    private static final String PHRASE_PKG = "com.miui.phrase";
    private static final int LIFT_DP = 12;
    private static final String[] BUTTONS = {"input_bottom_button_left", "input_bottom_button_right"};
    private static final String[] SCALED = {
            "red_point_left", "red_point_right", "mec_logo",
            "input_bottom_seek_bar", "guide_rec_img", "guide_cir_img"
    };

    // 视图原始尺寸 Tag（确保幂等且关闭开关时可无重启恢复原厂高度/边距）
    private static final int TAG_ORIG_ROOT_HEIGHT = 0x7e0a11b1;
    private static final int TAG_ORIG_TOP_MARGIN = 0x7e0a11b2;

    private static volatile boolean sCompactEnabled = false;
    private static volatile int sTargetDp = 36;
    private static volatile boolean sGlassEnabled = false;
    private static volatile int sGlassOpacityPercent = 40;
    private static volatile int sGlassBlurRadius = 20;

    private static volatile boolean sHooksInstalled = false;
    private static volatile boolean sBottomWhitelistPatched = false;
    private static volatile boolean sBlurBroken = false;
    private static volatile int sLastStockPx = 0;
    private static volatile int sLastAppliedPx = 0;
    private static volatile boolean sLastGlassActive = false;
    private static volatile int sLastNavBarColor = 0;
    private static volatile Class<?> sInjectorClass = null;

    private static final Map<ViewGroup, HyperBottomBarController> ATTACHED = new WeakHashMap<>();
    private static volatile WeakReference<ViewGroup> sLiveAreaRef = new WeakReference<>(null);
    private static volatile WeakReference<View> sLiveBarRef = new WeakReference<>(null);
    private static final Map<View, Boolean> OVERLAPPING_POPUPS = new WeakHashMap<>();

    private HyperBottomBarController() {
    }

    public static void updateConfig(boolean compactEnabled, int targetDp,
                                    boolean glassEnabled, int opacityPercent, int blurRadius) {
        sCompactEnabled = compactEnabled;
        sTargetDp = Math.max(28, Math.min(52, targetDp));
        sGlassEnabled = glassEnabled;
        sGlassOpacityPercent = Math.max(0, Math.min(95, opacityPercent));
        sGlassBlurRadius = Math.max(4, Math.min(60, blurRadius));
        refreshNow();
    }

    public static void refreshNow() {
        final ViewGroup area = sLiveAreaRef.get();
        if (area == null) return;
        area.post(new Runnable() {
            @Override
            public void run() {
                HyperBottomBarController ctrl;
                synchronized (ATTACHED) {
                    ctrl = ATTACHED.get(area);
                }
                if (ctrl != null) {
                    ctrl.apply(area);
                }
            }
        });
    }

    public static String statusSummary() {
        if (!sHooksInstalled) {
            return "未检测到 HyperOS 全面屏底栏注入入口";
        }
        String compactStr = !sBottomWhitelistPatched
                ? "正在等待注入 HyperOS 原生底栏白名单"
                : (sCompactEnabled
                ? (sLastAppliedPx > 0
                ? ("原生底栏已解锁并瘦身 " + sLastStockPx + "px->" + sLastAppliedPx + "px(" + sTargetDp + "dp)")
                : ("原生底栏已解锁(瘦身 " + sTargetDp + "dp 待弹起)"))
                : (sLastStockPx > 0
                ? ("原生底栏已解锁(原厂 " + sLastStockPx + "px)")
                : "原生底栏已解锁(原厂高度，等待弹起键盘)"));
        String glassStr = !sGlassEnabled
                ? "毛玻璃关"
                : (sBlurBroken ? "毛玻璃不可用(系统缺接口)"
                : (sLastGlassActive ? ("毛玻璃生效(透明" + sGlassOpacityPercent + "% 模糊" + sGlassBlurRadius + ")")
                : "毛玻璃待命"));
        return compactStr + " · " + glassStr;
    }

    public static void installHooks(ClassLoader loader) {
        try {
            Class<?> injector = Class.forName(
                    "android.inputmethodservice.InputMethodServiceInjector", false, loader);
            sInjectorClass = injector;

            // 第一层白名单解锁：HyperOS InputMethodServiceInjector 仅对 4 家内置输入法开放全面屏底栏
            // （讯飞/搜狗/百度/小米），将豆包加入 sImeMinVersionSupport 即可由系统原生加载 com.miui.phrase 底栏与按钮。
            patchImeWhitelist(injector, "InputMethodServiceInjector");

            // 第二层白名单解锁：com.miui.phrase 动态加载后，InputMethodBottomManager 内部还有一份同名白名单，
            // 在 reflectModule 首次调用该类之前向其写入豆包并复位缓存标志，同时放行切输入法全量列表与小爱防误触。
            hookReflectModuleForBottomManager(injector);

            // 底栏配色跟随豆包深浅色皮肤 + Edge-to-Edge 贴底兜底（参考 XGboard / HyperClipFix）
            hookNavBarColorSync(injector, loader);
            hookEdgeToEdgeWindow();

            int hooked = 0;
            for (Method m : injector.getDeclaredMethods()) {
                if (!"addMiuiBottomView".equals(m.getName())) continue;
                Class<?>[] types = m.getParameterTypes();
                int areaIdx = -1;
                for (int i = 0; i < types.length; i++) {
                    if (ViewGroup.class.isAssignableFrom(types[i])) {
                        areaIdx = i; // 最后一个 ViewGroup 即 miuiBottomArea
                    }
                }
                if (areaIdx < 0) continue;
                final int idx = areaIdx;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        patchImeWhitelist(injector, "addMiuiBottomView.before");
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args != null && idx < param.args.length
                                    && param.args[idx] instanceof ViewGroup) {
                                ViewGroup area = (ViewGroup) param.args[idx];
                                MainHook.logTrace("HyperBottomBar attached: children=" + area.getChildCount());
                                applyBottomColorFromNavBar(injector);
                                attach(area);
                            }
                        } catch (Throwable t) {
                            MainHook.logTrace("HyperBottomBar attach err: " + t.getMessage());
                        }
                    }
                });
                hooked++;
            }
            if (hooked > 0) {
                sHooksInstalled = true;
                hookPopups();
                MainHook.logTrace("HyperBottomBar hooks ready: methods=" + hooked
                        + " whitelist=" + sBottomWhitelistPatched);
            } else {
                MainHook.logTrace("HyperBottomBar: addMiuiBottomView not found");
            }
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar unavailable: " + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void patchImeWhitelist(Class<?> cls, String tag) {
        if (cls == null) return;
        try {
            Field mapField = cls.getDeclaredField("sImeMinVersionSupport");
            mapField.setAccessible(true);
            Object mapObj = mapField.get(null);
            if (mapObj instanceof Map) {
                Map<Object, Object> map = (Map<Object, Object>) mapObj;
                if (!map.containsKey(MainHook.TARGET_PKG)) {
                    map.put(MainHook.TARGET_PKG, 1);
                    MainHook.logTrace("HyperBottomBar whitelist patched (" + tag + ")");
                }
                sBottomWhitelistPatched = true;
            }
            try {
                Field cachedFlag = cls.getDeclaredField("sIsImeSupport");
                cachedFlag.setAccessible(true);
                int cur = cachedFlag.getInt(null);
                if (cur == 0) {
                    cachedFlag.setInt(null, -1);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar whitelist err(" + tag + "): " + t.getMessage());
        }
    }

    private static void hookReflectModuleForBottomManager(final Class<?> injector) {
        try {
            Method reflectMethod = injector.getDeclaredMethod(
                    "reflectModule", String.class, String.class, Class[].class, Object[].class);
            final Field loaderField = injector.getDeclaredField("sClassLoader");
            loaderField.setAccessible(true);
            XposedBridge.hookMethod(reflectMethod, new XC_MethodHook() {
                private volatile boolean sManagerPatched = false;

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sManagerPatched) return;
                    if (param.args == null || param.args.length == 0) return;
                    if (!"com.miui.inputmethod.InputMethodBottomManager".equals(param.args[0])) return;
                    try {
                        ClassLoader pluginCl = (ClassLoader) loaderField.get(null);
                        if (pluginCl == null) return;
                        Class<?> mgr = Class.forName(
                                "com.miui.inputmethod.InputMethodBottomManager", true, pluginCl);
                        patchImeWhitelist(mgr, "InputMethodBottomManager");
                        hookBottomManagerExtras(mgr, pluginCl);
                        sManagerPatched = true;
                    } catch (Throwable t) {
                        MainHook.logTrace("HyperBottomBar manager patch err: " + t.getMessage());
                    }
                }
            });
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar hook reflectModule err: " + t.getMessage());
        }
    }

    /**
     * 补齐 HyperOS 原生底栏 3 项完整体验（参考 XGboard / HyperClipFix）：
     * 1. getSupportIme() 返回全部已启用输入法 + 短路 deleteNotSupportIme()，切输入法弹窗不隐藏豆包/Gboard；
     * 2. isXiaoAiEnable() 返回 false，避免非内置输入法触发小爱占位异常；
     * 3. 随 PhoneWindow.setNavigationBarColor 联动同步底栏背景与按钮反色。
     */
    private static void hookBottomManagerExtras(final Class<?> mgr, ClassLoader pluginCl) {
        try {
            Method getSupportIme = mgr.getDeclaredMethod("getSupportIme");
            getSupportIme.setAccessible(true);
            XposedBridge.hookMethod(getSupportIme, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Field helperField = mgr.getDeclaredField("sBottomViewHelper");
                        helperField.setAccessible(true);
                        Object helper = helperField.get(null);
                        if (helper != null) {
                            Field immField = helper.getClass().getDeclaredField("mImm");
                            immField.setAccessible(true);
                            Object imm = immField.get(helper);
                            if (imm instanceof InputMethodManager) {
                                param.setResult(((InputMethodManager) imm).getEnabledInputMethodList());
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            MainHook.logTrace("HyperBottomBar: getSupportIme unlocked");
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar getSupportIme skip: " + t.getMessage());
        }

        try {
            Class<?> listenerCls = Class.forName(
                    "com.miui.inputmethod.InputMethodBottomManager$MiuiSwitchInputMethodListener",
                    false, pluginCl);
            for (Method m : listenerCls.getDeclaredMethods()) {
                if ("deleteNotSupportIme".equals(m.getName())) {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(null);
                        }
                    });
                    MainHook.logTrace("HyperBottomBar: deleteNotSupportIme bypassed");
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            Method isXiaoAi = mgr.getDeclaredMethod("isXiaoAiEnable");
            isXiaoAi.setAccessible(true);
            XposedBridge.hookMethod(isXiaoAi, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
            MainHook.logTrace("HyperBottomBar: isXiaoAiEnable disabled");
        } catch (Throwable ignored) {
        }
    }

    private static void hookNavBarColorSync(final Class<?> injector, ClassLoader loader) {
        try {
            Class<?> phoneWindow = Class.forName("com.android.internal.policy.PhoneWindow", false, loader);
            Method setNavColor = phoneWindow.getDeclaredMethod("setNavigationBarColor", int.class);
            setNavColor.setAccessible(true);
            XposedBridge.hookMethod(setNavColor, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    int color = (Integer) param.args[0];
                    if (color != 0 && color != sLastNavBarColor) {
                        sLastNavBarColor = color;
                        applyBottomColorFromNavBar(injector);
                    }
                }
            });
            MainHook.logTrace("HyperBottomBar: navBarColor sync ready");
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar navBarColor sync skip: " + t.getMessage());
        }
    }

    private static void applyBottomColorFromNavBar(Class<?> injector) {
        int color = sLastNavBarColor;
        if (color == 0) {
            color = MainHook.getImeNavigationBarColor();
        }
        if (color == 0 || injector == null) return;
        try {
            int inv = (-1) - color;
            int iconUnpressed = 0xFF000000 | (inv & 0x00FFFFFF);
            int iconPressed = 0x66000000 | (inv & 0x00FFFFFF);
            Method m = injector.getDeclaredMethod(
                    "customizeBottomViewColor", boolean.class, int.class, int.class, int.class);
            m.setAccessible(true);
            m.invoke(null, Boolean.TRUE, color, iconUnpressed, iconPressed);
        } catch (Throwable ignored) {
        }
    }

    private static void hookEdgeToEdgeWindow() {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            for (String name : new String[]{"onCreate", "onWindowShown"}) {
                Method m = InputMethodService.class.getDeclaredMethod(name);
                m.setAccessible(true);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof InputMethodService) {
                                Dialog dlg = ((InputMethodService) param.thisObject).getWindow();
                                Window win = dlg != null ? dlg.getWindow() : null;
                                if (win != null) {
                                    win.setDecorFitsSystemWindows(false);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookPopups() {
        try {
            for (Method m : PopupWindow.class.getDeclaredMethods()) {
                String name = m.getName();
                if (!"showAtLocation".equals(name) && !"showAsDropDown".equals(name)) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof PopupWindow) {
                                watchPopup((PopupWindow) param.thisObject);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            MainHook.logTrace("HyperBottomBar hookPopups err: " + t.getMessage());
        }
    }

    private static void watchPopup(PopupWindow popup) {
        View content = popup.getContentView();
        if (content == null) return;
        final View root = content.getRootView();
        if (root == null) return;
        synchronized (OVERLAPPING_POPUPS) {
            if (!OVERLAPPING_POPUPS.containsKey(root)) {
                OVERLAPPING_POPUPS.put(root, Boolean.FALSE);
                root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                        checkPopupOverlap(v);
                    }
                });
                root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        checkPopupOverlap(v);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        synchronized (OVERLAPPING_POPUPS) {
                            OVERLAPPING_POPUPS.put(v, Boolean.FALSE);
                        }
                        refreshBarGlassOnly();
                    }
                });
            }
        }
        root.post(new Runnable() {
            @Override
            public void run() {
                checkPopupOverlap(root);
            }
        });
        checkPopupOverlap(root);
    }

    private static void checkPopupOverlap(View root) {
        View bar = sLiveBarRef.get();
        boolean covers = false;
        if (bar != null && bar.isAttachedToWindow()
                && root.isAttachedToWindow() && root.isShown() && root.getHeight() > 0) {
            int[] at = new int[2];
            bar.getLocationOnScreen(at);
            int barTop = at[1];
            root.getLocationOnScreen(at);
            covers = at[1] < barTop && at[1] + root.getHeight() > barTop + 1;
        }
        Boolean prev;
        synchronized (OVERLAPPING_POPUPS) {
            prev = OVERLAPPING_POPUPS.put(root, covers);
        }
        if (!Boolean.valueOf(covers).equals(prev)) {
            refreshBarGlassOnly();
        }
    }

    private static boolean hasPopupOverBar() {
        synchronized (OVERLAPPING_POPUPS) {
            for (Map.Entry<View, Boolean> e : OVERLAPPING_POPUPS.entrySet()) {
                if (Boolean.TRUE.equals(e.getValue()) && e.getKey() != null && e.getKey().isAttachedToWindow()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void refreshBarGlassOnly() {
        final View bar = sLiveBarRef.get();
        if (bar == null) return;
        bar.post(new Runnable() {
            @Override
            public void run() {
                applyGlass(bar);
            }
        });
    }

    private static void attach(ViewGroup area) {
        sLiveAreaRef = new WeakReference<>(area);
        HyperBottomBarController ctrl;
        synchronized (ATTACHED) {
            ctrl = ATTACHED.get(area);
            if (ctrl == null) {
                ctrl = new HyperBottomBarController();
                ATTACHED.put(area, ctrl);
                area.addOnLayoutChangeListener(ctrl);
            }
        }
        ctrl.apply(area);
    }

    @Override
    public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
        if (v instanceof ViewGroup) {
            apply((ViewGroup) v);
        }
    }

    /** 幂等布局改写：仅在参数与目标不同时写入并请求重排，绝不产生布局循环。 */
    private void apply(ViewGroup area) {
        if (area.getChildCount() == 0) return;
        View root = area.getChildAt(0);
        if (root == null) return;
        Resources res = root.getResources();
        if (res == null) return;
        float density = res.getDisplayMetrics().density;

        String pkg = root.getContext().getPackageName();
        int stock = dimen(res, pkg, "input_bottom_height");
        if (stock <= 0) {
            pkg = PHRASE_PKG;
            stock = dimen(res, pkg, "input_bottom_height");
        }
        ViewGroup.LayoutParams rootLp = root.getLayoutParams();
        if (stock <= 0 || rootLp == null) return;

        Object origHeightTag = root.getTag(TAG_ORIG_ROOT_HEIGHT);
        int origRootH = (origHeightTag instanceof Integer) ? (Integer) origHeightTag : rootLp.height;
        if (origHeightTag == null) {
            root.setTag(TAG_ORIG_ROOT_HEIGHT, origRootH);
        }
        sLastStockPx = stock;

        boolean changed = false;
        if (!sCompactEnabled) {
            // 关闭紧凑底栏时还原原厂高度、margin 与光标条偏移
            if (rootLp.height != origRootH) {
                rootLp.height = origRootH;
                changed = true;
            }
            for (String name : BUTTONS) {
                View view = find(root, res, pkg, name);
                if (view != null) {
                    Object saved = view.getTag(TAG_ORIG_TOP_MARGIN);
                    if (saved instanceof Integer) {
                        changed |= setTopMargin(view, (Integer) saved);
                    }
                }
            }
            for (String name : SCALED) {
                View view = find(root, res, pkg, name);
                if (view == null) continue;
                Object saved = view.getTag(TAG_ORIG_TOP_MARGIN);
                if (saved instanceof Integer) {
                    changed |= setTopMargin(view, (Integer) saved);
                }
                if ("input_bottom_seek_bar".equals(name) && view.getTranslationY() != 0f) {
                    view.setTranslationY(0f);
                }
            }
            sLastAppliedPx = 0;
        } else {
            int target = Math.round(sTargetDp * density);
            if (target < stock) {
                if (rootLp.height != target) {
                    rootLp.height = target;
                    changed = true;
                }
                int buttonH = dimen(res, pkg, "input_bottom_button_height");
                int buttonTop = Math.max(0, (target - (buttonH > 0 ? buttonH : Math.round(30 * density))) / 2);
                for (String name : BUTTONS) {
                    View view = find(root, res, pkg, name);
                    if (view != null && view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
                        if (view.getTag(TAG_ORIG_TOP_MARGIN) == null) {
                            view.setTag(TAG_ORIG_TOP_MARGIN, mlp.topMargin);
                        }
                        changed |= setTopMargin(view, buttonTop);
                    }
                }
                int stockTop = dimen(res, pkg, "input_bottom_button_margin_top");
                for (String name : SCALED) {
                    View view = find(root, res, pkg, name);
                    if (view == null || !(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) continue;
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
                    Object savedTag = view.getTag(TAG_ORIG_TOP_MARGIN);
                    int original = (savedTag instanceof Integer) ? (Integer) savedTag : mlp.topMargin;
                    if (savedTag == null) {
                        view.setTag(TAG_ORIG_TOP_MARGIN, original);
                    }
                    int scaled = name.startsWith("red_point")
                            ? (buttonTop - (stockTop - original))
                            : Math.round(original * (float) target / stock);
                    if ("input_bottom_seek_bar".equals(name)) {
                        scaled = 0;
                        float lift = -LIFT_DP * density;
                        if (view.getTranslationY() != lift) {
                            view.setTranslationY(lift);
                        }
                        // 解除父链裁剪，使上抬后的光标条不会被底栏边界切掉
                        ViewParent up = view.getParent();
                        for (int depth = 0; up instanceof ViewGroup && depth < 8; depth++) {
                            ViewGroup g = (ViewGroup) up;
                            if (g.getClipChildren()) g.setClipChildren(false);
                            if (g.getClipToPadding()) g.setClipToPadding(false);
                            if (g.getClipToOutline()) g.setClipToOutline(false);
                            if (g == area.getParent()) break;
                            up = g.getParent();
                        }
                    }
                    changed |= setTopMargin(view, Math.max(0, scaled));
                }
                sLastAppliedPx = target;
            }
        }

        if (changed) {
            root.requestLayout();
        }
        View bar = find(root, res, pkg, "input_bottom_view");
        if (bar != null) {
            sLiveBarRef = new WeakReference<>(bar);
            applyGlass(bar);
        }
    }

    private static void applyGlass(View bar) {
        if (bar == null || bar.getWidth() <= 0 || !bar.isAttachedToWindow()) return;
        boolean wantGlass = sGlassEnabled && !sBlurBroken && !hasPopupOverBar();
        Drawable bg = bar.getBackground();
        if (bg instanceof GlassLayer) {
            GlassLayer layer = (GlassLayer) bg;
            if (!wantGlass) {
                bar.setBackground(new ColorDrawable(layer.originalColor));
                sLastGlassActive = false;
                return;
            }
            layer.updateParams(computeBarAlpha(), computeBlurPx());
            bar.invalidate();
            sLastGlassActive = true;
            return;
        }
        if (!wantGlass) {
            sLastGlassActive = false;
            return;
        }
        if (!(bg instanceof ColorDrawable)) {
            return;
        }
        int originalColor = ((ColorDrawable) bg).getColor();
        int alpha = computeBarAlpha();
        int radiusPx = computeBlurPx();
        try {
            Method getViewRoot = View.class.getDeclaredMethod("getViewRootImpl");
            getViewRoot.setAccessible(true);
            Object viewRoot = getViewRoot.invoke(bar);
            if (viewRoot == null) return;
            Method createBlur = viewRoot.getClass().getDeclaredMethod("createBackgroundBlurDrawable");
            createBlur.setAccessible(true);
            Drawable blur = (Drawable) createBlur.invoke(viewRoot);
            if (blur == null) return;
            Method setRadius = blur.getClass().getDeclaredMethod("setBlurRadius", int.class);
            setRadius.setAccessible(true);
            setRadius.invoke(blur, radiusPx);
            int tintColor = (originalColor & 0x00FFFFFF) | (alpha << 24);
            bar.setBackground(new GlassLayer(blur, setRadius, radiusPx, tintColor, originalColor));
            sLastGlassActive = true;
        } catch (Throwable t) {
            if (t instanceof NoSuchMethodException || t instanceof NoSuchFieldException) {
                sBlurBroken = true;
            }
            sLastGlassActive = false;
            MainHook.logTrace("HyperBottomBar glass err: " + t.getMessage());
        }
    }

    private static int computeBarAlpha() {
        return Math.max(0, Math.min(255, Math.round(255f * (100 - sGlassOpacityPercent) / 100f)));
    }

    private static int computeBlurPx() {
        return Math.max(4, Math.round(sGlassBlurRadius * 1.6f));
    }

    /** 系统模糊层 + 半透明底色层，记录原始纯色以便弹窗重叠或关闭开关时无损还原。 */
    private static final class GlassLayer extends LayerDrawable {
        final int originalColor;
        private final Drawable blurDrawable;
        private final Method setBlurRadiusMethod;
        private int lastRadiusPx;

        GlassLayer(Drawable blur, Method setRadius, int radiusPx, int tintColor, int originalColor) {
            super(new Drawable[]{blur, new ColorDrawable(tintColor)});
            this.blurDrawable = blur;
            this.setBlurRadiusMethod = setRadius;
            this.lastRadiusPx = radiusPx;
            this.originalColor = originalColor;
        }

        void updateParams(int alpha, int radiusPx) {
            if (getDrawable(1) instanceof ColorDrawable) {
                ColorDrawable tint = (ColorDrawable) getDrawable(1);
                int want = (tint.getColor() & 0x00FFFFFF) | (alpha << 24);
                if (tint.getColor() != want) {
                    tint.setColor(want);
                }
            }
            if (radiusPx != lastRadiusPx && setBlurRadiusMethod != null) {
                try {
                    setBlurRadiusMethod.invoke(blurDrawable, radiusPx);
                    lastRadiusPx = radiusPx;
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void draw(Canvas canvas) {
            updateParams(computeBarAlpha(), computeBlurPx());
            super.draw(canvas);
        }
    }

    private static boolean setTopMargin(View view, int top) {
        if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return false;
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
        if (mlp.topMargin == top) return false;
        mlp.topMargin = top;
        view.setLayoutParams(mlp);
        return true;
    }

    private static View find(View root, Resources res, String pkg, String name) {
        int id = res.getIdentifier(name, "id", pkg);
        return id == 0 ? null : root.findViewById(id);
    }

    private static int dimen(Resources res, String pkg, String name) {
        try {
            int id = res.getIdentifier(name, "dimen", pkg);
            return id == 0 ? 0 : res.getDimensionPixelSize(id);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
