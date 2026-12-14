package com.ooxxcc.doubaoime;

/**
 * 空格键「原地长按进语音 / 按下即左右滑移光标」意图分流纯 Java 状态机。
 *
 * <p>零 {@code android.*} 依赖，可在主机 JVM 直接做行为回归：
 * <ul>
 *   <li>手指落到空格键后进入 {@link State#HOLDING}；</li>
 *   <li>在长按阈值之前若发生超过 {@code slopPx} 的位移，立刻锁死为
 *       {@link State#LOCKED_CURSOR_SWIPE}，本轮触摸全程放行给 Gboard 原生移光标，
 *       即使中途停住也不会误触发语音；</li>
 *   <li>若手指原地静止持续满 {@code holdMs}，进入 {@link State#TRIGGERED_VOICE}，
 *       由调用方震动提示、向 Gboard 发送 {@code ACTION_CANCEL} 抑制原生切换弹窗并切豆包语音；</li>
 *   <li>未满 {@code holdMs} 抬手则回到 {@link State#IDLE}，放行普通空格输入。</li>
 * </ul>
 */
public final class SpacebarVoiceGesture {

    public static final int DEFAULT_HOLD_MS = 260;
    public static final int MIN_HOLD_MS = 180;
    public static final int MAX_HOLD_MS = 600;

    public enum State {
        IDLE,
        HOLDING,
        LOCKED_CURSOR_SWIPE,
        TRIGGERED_VOICE
    }

    private State mState = State.IDLE;
    private float mDownX;
    private float mDownY;
    private long mDownMs;
    private float mSlopPx;
    private long mHoldMs;

    public static int clampHoldMs(int raw) {
        if (raw < MIN_HOLD_MS) return MIN_HOLD_MS;
        if (raw > MAX_HOLD_MS) return MAX_HOLD_MS;
        return raw;
    }

    public State state() {
        return mState;
    }

    /** 手指按下空格键。 */
    public void onDown(float x, float y, long nowMs, float slopPx, long holdMs) {
        mDownX = x;
        mDownY = y;
        mDownMs = nowMs;
        mSlopPx = Math.max(1f, slopPx);
        mHoldMs = clampHoldMs((int) holdMs);
        mState = State.HOLDING;
    }

    /**
     * 处理移动事件。
     *
     * @return true 表示刚刚从 {@link State#HOLDING} 锁死为光标滑动（调用方应取消长按定时器）。
     */
    public boolean onMove(float x, float y) {
        if (mState != State.HOLDING) return false;
        float dx = Math.abs(x - mDownX);
        float dy = Math.abs(y - mDownY);
        if (dx >= mSlopPx || dy >= mSlopPx) {
            mState = State.LOCKED_CURSOR_SWIPE;
            return true;
        }
        return false;
    }

    /**
     * 长按定时器到期检查。
     *
     * @return true 表示命中「原地静止长按」，状态转为 {@link State#TRIGGERED_VOICE}。
     */
    public boolean onHoldTimeout(long nowMs) {
        if (mState != State.HOLDING) return false;
        if (nowMs - mDownMs < mHoldMs) return false;
        mState = State.TRIGGERED_VOICE;
        return true;
    }

    /**
     * 抬手、取消或多指打断时复位。
     *
     * @return true 表示本轮手势已触发语音（调用方应吞掉本次 UP 防止误打空格）。
     */
    public boolean onUpOrCancel() {
        boolean triggered = (mState == State.TRIGGERED_VOICE);
        mState = State.IDLE;
        return triggered;
    }

    /** 强制取消等待（例如第二根手指按下）。 */
    public void cancelPending() {
        if (mState == State.HOLDING) {
            mState = State.LOCKED_CURSOR_SWIPE;
        }
    }
}
