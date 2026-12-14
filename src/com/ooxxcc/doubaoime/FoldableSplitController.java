package com.ooxxcc.doubaoime;

import android.content.Context;
import android.content.res.Configuration;
import android.inputmethodservice.InputMethodService;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 豆包输入法折叠屏内屏原生分体键盘解锁器：
 *
 * <ol>
 *   <li>Hook {@code ImeService.b0()}：在展开内屏竖屏（{@code min(swDp, shDp) >= 580}）下，
 *       将 {@code WindowState=0} 提升为 {@code 1}，复用豆包自带的 C++ {@code ApplyLandscape26Layout}
 *       真分体布局（{@code split_g / split_v / 双空格 / 中缝}）；外屏折叠态完全放行保持原样；</li>
 *   <li>Hook {@code InputViewModel.G(int, int)}（类内唯一 {@code static void(int, int)} 签名，
 *       版本抗混淆）：在展开内屏竖屏且处于分体态时同步置 {@code InputViewModel.L = true}，
 *       使豆包原生大屏高度公式 {@code InputViewModel.K() / t()}（{@code 0.35 * min(w,h)}）
 *       与工具栏原生分体切换键全部正常激活；</li>
 *   <li>Hook {@code KeyboardJni.updateWindowState(int)} 兜底防回退为 0。</li>
 * </ol>
 */
final class FoldableSplitController {

    private static volatile boolean sEnabled = true;
    private static volatile boolean sInstalled = false;
    private static volatile Context sAppCtx;
    private static volatile Class<?> sInputViewModelCls;
    private static volatile Field sFieldL;
    private static volatile Field sFieldM;
    private static volatile Field sFieldR;
    private static volatile int sLastLoggedState = -1;

    private FoldableSplitController() {
    }

    static void updateConfig(boolean enabled) {
        sEnabled = enabled;
    }

    static void installHooks(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;

        int hooked = 0;
        hooked += hookImeServiceWindowState(cl);
        hooked += hookInputViewModelSizeUpdate(cl);
        hooked += hookKeyboardJniWindowState(cl);
        XposedBridge.log("DoubaoImeTweaks: FoldableSplitController ready hooks=" + hooked + " enabled=" + sEnabled);
    }

    private static int hookImeServiceWindowState(ClassLoader cl) {
        try {
            Class<?> imeCls = XposedHelpers.findClass("com.bytedance.android.doubaoime.ImeService", cl);
            Method b0 = null;
            try {
                Method m = imeCls.getDeclaredMethod("b0");
                if (m.getReturnType() == int.class && !Modifier.isStatic(m.getModifiers())) {
                    b0 = m;
                }
            } catch (NoSuchMethodException ignored) {
            }
            if (b0 == null) {
                XposedBridge.log("DoubaoImeTweaks: FoldableSplit ImeService.b0() not found");
                return 0;
            }
            XposedBridge.hookMethod(b0, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof InputMethodService)) return;
                    InputMethodService svc = (InputMethodService) param.thisObject;
                    sAppCtx = svc.getApplicationContext();
                    Object res = param.getResult();
                    if (!(res instanceof Integer)) return;
                    int raw = (Integer) res;
                    Configuration cfg = svc.getResources().getConfiguration();
                    int resolved = FoldableSplitPolicy.resolveWindowState(
                            raw, sEnabled, cfg.orientation, cfg.screenWidthDp, cfg.screenHeightDp);
                    if (resolved != raw) {
                        param.setResult(resolved);
                        logStateTransition(resolved, cfg.screenWidthDp, cfg.screenHeightDp, "ImeService.b0");
                    } else if (raw == FoldableSplitPolicy.WINDOW_STATE_PORTRAIT) {
                        logStateTransition(raw, cfg.screenWidthDp, cfg.screenHeightDp, "ImeService.b0");
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log("DoubaoImeTweaks: FoldableSplit hook b0 err: " + t.getMessage());
            return 0;
        }
    }

    private static int hookInputViewModelSizeUpdate(ClassLoader cl) {
        try {
            Class<?> ivmCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.keyboard.areacontrol.InputViewModel", cl);
            sInputViewModelCls = ivmCls;
            sFieldL = findStaticField(ivmCls, "L", boolean.class);
            sFieldM = findStaticField(ivmCls, "M", boolean.class);
            sFieldR = findStaticField(ivmCls, "R", int.class);

            // 类内唯一 public static void(int, int) 方法（当前版本名为 G），天然抗混淆
            Method target = null;
            for (Method m : ivmCls.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (!Modifier.isStatic(mod) || !Modifier.isPublic(mod)) continue;
                if (m.getReturnType() != void.class) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 2 && pt[0] == int.class && pt[1] == int.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log("DoubaoImeTweaks: FoldableSplit InputViewModel.G(int,int) not found");
                return 0;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!sEnabled) return;
                    if (!isUnfoldedPortraitNow()) return;
                    try {
                        int curR = (sFieldR != null) ? sFieldR.getInt(null) : -1;
                        if (curR == FoldableSplitPolicy.WINDOW_STATE_FLOATING) return;
                        if (sFieldM != null) sFieldM.setBoolean(null, true);
                        if (sFieldL != null) sFieldL.setBoolean(null, true);
                        if (sFieldR != null && curR == FoldableSplitPolicy.WINDOW_STATE_PORTRAIT) {
                            sFieldR.setInt(null, FoldableSplitPolicy.WINDOW_STATE_LANDSCAPE_SPLIT);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log("DoubaoImeTweaks: FoldableSplit hook InputViewModel err: " + t.getMessage());
            return 0;
        }
    }

    private static int hookKeyboardJniWindowState(ClassLoader cl) {
        try {
            Class<?> jniCls = XposedHelpers.findClass("com.bytedance.android.doubaoime.KeyboardJni", cl);
            XposedHelpers.findAndHookMethod(
                    jniCls,
                    "updateWindowState",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sEnabled) return;
                            int state = (Integer) param.args[0];
                            if (state == FoldableSplitPolicy.WINDOW_STATE_PORTRAIT && isUnfoldedPortraitNow()) {
                                param.args[0] = FoldableSplitPolicy.WINDOW_STATE_LANDSCAPE_SPLIT;
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log("DoubaoImeTweaks: FoldableSplit hook updateWindowState err: " + t.getMessage());
            return 0;
        }
    }

    private static boolean isUnfoldedPortraitNow() {
        Context ctx = sAppCtx;
        if (ctx == null || ctx.getResources() == null) return false;
        Configuration cfg = ctx.getResources().getConfiguration();
        return FoldableSplitPolicy.shouldPromoteUnfoldedPortraitToSplit(
                sEnabled, cfg.orientation, cfg.screenWidthDp, cfg.screenHeightDp);
    }

    private static Field findStaticField(Class<?> cls, String name, Class<?> type) {
        try {
            Field f = cls.getDeclaredField(name);
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                f.setAccessible(true);
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void logStateTransition(int state, int swDp, int shDp, String where) {
        int key = (state << 16) ^ (swDp << 4) ^ (sEnabled ? 1 : 0);
        if (key == sLastLoggedState) return;
        sLastLoggedState = key;
        XposedBridge.log("DoubaoImeTweaks: FoldableSplit(" + where + ") state=" + state
                + " screen=" + swDp + "x" + shDp + "dp enabled=" + sEnabled);
    }
}
