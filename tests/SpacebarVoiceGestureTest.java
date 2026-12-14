package com.ooxxcc.doubaoime;

/** SpacebarVoiceGesture 主机 JVM 行为测试。 */
public final class SpacebarVoiceGestureTest {

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        assertTrue(!cond, msg);
    }

    public static void main(String[] args) {
        // 1. 原地静止满 260ms 触发语音，抬手返回 triggered=true 吞掉空格
        SpacebarVoiceGesture g = new SpacebarVoiceGesture();
        g.onDown(500f, 1800f, 1000L, 36f, 260L);
        assertFalse(g.onMove(505f, 1804f), "微抖不应取消长按");
        assertFalse(g.onHoldTimeout(1259L), "未满阈值不应触发");
        assertTrue(g.onHoldTimeout(1260L), "满 260ms 静止应触发语音");
        assertTrue(g.state() == SpacebarVoiceGesture.State.TRIGGERED_VOICE, "状态应为 TRIGGERED_VOICE");
        assertTrue(g.onUpOrCancel(), "已触发语音的抬手应被吞掉");
        assertTrue(g.state() == SpacebarVoiceGesture.State.IDLE, "抬手后应复位 IDLE");

        // 2. 260ms 内横滑超过 slop 立刻锁死光标滑动，后续停住也不触发语音
        g.onDown(500f, 1800f, 2000L, 36f, 260L);
        assertTrue(g.onMove(540f, 1800f), "横滑 >= slop 应切换为光标滑动");
        assertTrue(g.state() == SpacebarVoiceGesture.State.LOCKED_CURSOR_SWIPE, "状态应锁死光标滑动");
        assertFalse(g.onHoldTimeout(2500L), "光标滑动中途停住绝不能触发语音");
        assertFalse(g.onUpOrCancel(), "光标滑动抬手应放行原厂逻辑");

        // 3. 短按空格（< 260ms 抬手）不触发语音
        g.onDown(500f, 1800f, 3000L, 36f, 260L);
        assertFalse(g.onUpOrCancel(), "短按空格应正常放行");
        assertFalse(g.onHoldTimeout(3500L), "抬手后过期定时器不得误触");

        // 4. 垂直拖出空格键应取消语音等待
        g.onDown(500f, 1800f, 4000L, 36f, 260L);
        assertTrue(g.onMove(502f, 1750f), "纵向拖出 >= slop 应取消长按");
        assertFalse(g.onHoldTimeout(4400L), "纵向拖出后不得触发语音");
        assertFalse(g.onUpOrCancel(), "应放行");

        // 5. 多指打断 cancelPending 防止误触发
        g.onDown(500f, 1800f, 5000L, 36f, 260L);
        g.cancelPending();
        assertFalse(g.onHoldTimeout(5500L), "多指打断后不得触发语音");
        g.onUpOrCancel();

        // 6. 阈值夹紧
        assertTrue(SpacebarVoiceGesture.clampHoldMs(50) == SpacebarVoiceGesture.MIN_HOLD_MS, "下限夹紧");
        assertTrue(SpacebarVoiceGesture.clampHoldMs(2000) == SpacebarVoiceGesture.MAX_HOLD_MS, "上限夹紧");
        assertTrue(SpacebarVoiceGesture.clampHoldMs(260) == 260, "正常值保留");

        System.out.println("SpacebarVoiceGestureTest: ALL PASSED");
    }
}
