package com.ooxxcc.doubaoime;

/**
 * FoldableSplitPolicy 折叠屏内外屏判定与 WindowState 提升策略单元测试。
 */
public final class FoldableSplitPolicyTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 小米 18 Fold 展开内屏竖屏（608x859dp）：应提升 0 -> 1（原生真分体）
        check(FoldableSplitPolicy.isUnfoldedInnerScreen(608, 859), "608x859 must be unfolded");
        check(FoldableSplitPolicy.resolveWindowState(0, true, 1, 608, 859) == 1,
                "unfolded portrait must promote WindowState 0 -> 1");

        // 悬浮窗（2）绝不被强行改成分体
        check(FoldableSplitPolicy.resolveWindowState(2, true, 1, 608, 859) == 2,
                "floating window must stay 2");

        // 开关关闭时保持原样
        check(FoldableSplitPolicy.resolveWindowState(0, false, 1, 608, 859) == 0,
                "disabled toggle must keep 0");

        // 折叠外屏（425x622dp）：绝不误触发分体
        check(!FoldableSplitPolicy.isUnfoldedInnerScreen(425, 622), "425x622 must be folded");
        check(FoldableSplitPolicy.resolveWindowState(0, true, 1, 425, 622) == 0,
                "folded outer screen must stay 0");

        // 原生横屏（orientation=2）保持 1 不变
        check(FoldableSplitPolicy.resolveWindowState(1, true, 2, 859, 608) == 1,
                "native landscape must stay 1");

        System.out.println("FoldableSplitPolicyTest: ALL PASSED");
    }
}
