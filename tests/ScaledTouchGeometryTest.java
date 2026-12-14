package com.ooxxcc.doubaoime;

public final class ScaledTouchGeometryTest {

    private static void assertTrue(String name, boolean cond) {
        if (!cond) {
            throw new AssertionError("FAIL: " + name);
        }
    }

    private static void assertFalse(String name, boolean cond) {
        if (cond) {
            throw new AssertionError("FAIL: " + name);
        }
    }

    private static void assertNear(String name, float actual, float expected) {
        if (Math.abs(actual - expected) > 0.01f) {
            throw new AssertionError("FAIL: " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // 80% 缩放：物理屏幕宽 1080、目标顶栏高 140 => 逻辑布局 1350 × 175
        int rawW = 1350;
        int rawH = 175;
        float s = 0.8f;

        assertTrue("scale active at 0.8", ScaledTouchGeometry.isScaled(s, s));
        assertFalse("scale inactive at 1.0", ScaledTouchGeometry.isScaled(1.0f, 1.0f));
        assertNear("visual width", ScaledTouchGeometry.visualDimension(rawW, s), 1080f);
        assertNear("visual height", ScaledTouchGeometry.visualDimension(rawH, s), 140f);
        assertTrue("visual height px", ScaledTouchGeometry.visualDimensionPx(rawH, s) == 140);

        // 可见顶栏内点击：不应视为溢出，且逆缩放后 1:1 映射回逻辑坐标
        assertFalse("inside visual bar", ScaledTouchGeometry.isInScaledOverhang(400f, 70f, rawW, rawH, s, s));
        assertNear("logical X", ScaledTouchGeometry.toLogicalCoord(400f, s), 500f);
        assertNear("logical Y", ScaledTouchGeometry.toLogicalCoord(70f, s), 87.5f);
        assertNear("rightmost button visual->logical", ScaledTouchGeometry.toLogicalCoord(1072f, s), 1340f);

        // 落在顶栏下方（[140, 175) 紧贴第一行 QWERTY 顶边）：命中溢出带，绝不能被候选栏抢占
        assertTrue("bottom overhang y=140", ScaledTouchGeometry.isInScaledOverhang(400f, 140f, rawW, rawH, s, s));
        assertTrue("bottom overhang y=165", ScaledTouchGeometry.isInScaledOverhang(400f, 165f, rawW, rawH, s, s));

        // 落在右侧溢出带（[1080, 1350)）：命中溢出带
        assertTrue("right overhang x=1080", ScaledTouchGeometry.isInScaledOverhang(1080f, 70f, rawW, rawH, s, s));

        // 彻底在键盘下方或负坐标：不属于溢出带（原逻辑本身也会拒绝）
        assertFalse("below logical box", ScaledTouchGeometry.isInScaledOverhang(400f, 200f, rawW, rawH, s, s));
        assertFalse("negative y", ScaledTouchGeometry.isInScaledOverhang(400f, -5f, rawW, rawH, s, s));

        // 未缩放时永不触发溢出带
        assertFalse("unscaled never overhang", ScaledTouchGeometry.isInScaledOverhang(400f, 165f, rawW, rawH, 1.0f, 1.0f));

        System.out.println("ScaledTouchGeometryTest OK");
    }
}
