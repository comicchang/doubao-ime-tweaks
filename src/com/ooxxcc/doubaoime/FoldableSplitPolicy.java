package com.ooxxcc.doubaoime;

/**
 * 折叠屏内屏竖屏解锁豆包原生 26 键分体键盘的纯 Java 判定策略（零 Android 依赖，便于单元测试）。
 *
 * <p>背景根因：
 * 豆包输入法 C++ 引擎（{@code ui::ApplyLandscape26Layout}）与皮肤 XML（{@code split_g}、{@code split_v}）
 * 已经内置了完整的原生左右分体布局，且默认开启 {@code landscape_26_split_enabled=true}；
 * 但在折叠屏展开竖屏（如 Xiaomi 18 Fold 1672×2364 / 608dp）下，{@code ImeService.b0()} 仅在
 * {@code orientation == ORIENTATION_LANDSCAPE (2)} 时返回 {@code WindowState=1}，
 * {@code InputViewModel.G(w, h)} 也仅在 {@code w > h} 时置 {@code L=true}，导致展开内屏竖屏永远进不了原生分体。</p>
 */
public final class FoldableSplitPolicy {

    /** 展开内屏最小短边 dp 阈值（外屏通常 380~450dp，展开内屏 600~850dp；留 20dp 容差适配用户调大 DPI）。 */
    public static final int UNFOLDED_MIN_DP = 580;

    /** Android Configuration.ORIENTATION_PORTRAIT / LANDSCAPE 常量副本，避免纯 Java 单测依赖框架类。 */
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_LANDSCAPE = 2;

    /** 豆包 WindowState 枚举：0=竖屏普通，1=横屏/分体，2=悬浮窗。 */
    public static final int WINDOW_STATE_PORTRAIT = 0;
    public static final int WINDOW_STATE_LANDSCAPE_SPLIT = 1;
    public static final int WINDOW_STATE_FLOATING = 2;

    private FoldableSplitPolicy() {
    }

    /** 当前是否处于折叠屏展开内屏态（仅凭屏幕短边 dp 即可可靠区分内/外屏，不受横竖屏影响）。 */
    public static boolean isUnfoldedInnerScreen(int screenWidthDp, int screenHeightDp) {
        if (screenWidthDp <= 0 || screenHeightDp <= 0) return false;
        return Math.min(screenWidthDp, screenHeightDp) >= UNFOLDED_MIN_DP;
    }

    /** 折叠屏展开内屏且处于竖屏时，应将豆包 WindowState 0（竖屏普通）提升为 1（原生分体模式）。 */
    public static boolean shouldPromoteUnfoldedPortraitToSplit(
            boolean featureEnabled,
            int orientation,
            int screenWidthDp,
            int screenHeightDp) {
        if (!featureEnabled) return false;
        if (orientation != ORIENTATION_PORTRAIT) return false;
        return isUnfoldedInnerScreen(screenWidthDp, screenHeightDp);
    }

    /**
     * 解析最终传给豆包 C++ 引擎的 WindowState：
     * - 悬浮窗（2）保持原样不干预；
     * - 原生横屏（1）保持原样；
     * - 仅在「展开内屏竖屏」且原值为 0 时提升为 1。
     */
    public static int resolveWindowState(
            int rawWindowState,
            boolean featureEnabled,
            int orientation,
            int screenWidthDp,
            int screenHeightDp) {
        if (rawWindowState != WINDOW_STATE_PORTRAIT) {
            return rawWindowState;
        }
        return shouldPromoteUnfoldedPortraitToSplit(featureEnabled, orientation, screenWidthDp, screenHeightDp)
                ? WINDOW_STATE_LANDSCAPE_SPLIT
                : rawWindowState;
    }
}
