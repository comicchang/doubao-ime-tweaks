package com.ooxxcc.doubaoime;

/**
 * 顶部栏单指下滑收起键盘手势状态机（纯 Java，无 Android 依赖，便于 JVM 回归测试）。
 *
 * 借鉴 XGboard 的下滑手势设计，判定条件：
 * - 单指在顶栏区域内按下（ACTION_DOWN）；
 * - 向下位移 >= max(36dp, touchSlop * 2)；
 * - 纵向主导（dy > |dx| * 1.35），避免误伤候选栏横向滑动翻页；
 * - 时长不超过 450ms（区分快速下滑与长按拖拽）。
 */
public final class SwipeDismissGesture {

    public static final float MIN_SWIPE_DP = 36f;
    public static final float VERTICAL_RATIO = 1.35f;
    public static final long MAX_DURATION_MS = 450L;

    private boolean active;
    private boolean consumed;
    private int pointerId = -1;
    private float downX;
    private float downY;
    private long downTimeMs;

    public void begin(boolean insideHeader, int pointerId, float x, float y, long downTimeMs) {
        reset();
        if (!insideHeader) return;
        this.active = true;
        this.pointerId = pointerId;
        this.downX = x;
        this.downY = y;
        this.downTimeMs = downTimeMs;
    }

    public boolean isConsumed() {
        return consumed;
    }

    public boolean isActive() {
        return active;
    }

    public void cancelForMultiTouch() {
        if (!consumed) {
            reset();
        }
    }

    public boolean finish() {
        boolean wasConsumed = consumed;
        reset();
        return wasConsumed;
    }

    public void reset() {
        active = false;
        consumed = false;
        pointerId = -1;
        downX = 0f;
        downY = 0f;
        downTimeMs = 0L;
    }

    /**
     * 处理单指移动事件。首次满足下滑收起条件时置 consumed=true 并返回 true；
     * 明显横向滑动、向上滑动或超时则立即放弃本次手势避免干扰正常横向滚动。
     */
    public boolean onMove(int pointerId, float x, float y, float density, float touchSlop, long eventTimeMs) {
        if (!active || consumed || pointerId != this.pointerId) {
            return false;
        }
        long elapsed = eventTimeMs - downTimeMs;
        if (elapsed < 0L || elapsed > MAX_DURATION_MS) {
            reset();
            return false;
        }
        float dx = Math.abs(x - downX);
        float dy = y - downY;

        // 先识别明显横向滑动或向上滑动，尽早放行给候选栏横向滚动
        if (dy < -touchSlop || (dx > touchSlop && dx > Math.max(0f, dy) * 0.9f)) {
            reset();
            return false;
        }

        float threshold = Math.max(MIN_SWIPE_DP * Math.max(1f, density), touchSlop * 2f);
        if (dy >= threshold && dy >= dx * VERTICAL_RATIO) {
            consumed = true;
            return true;
        }
        return false;
    }
}
