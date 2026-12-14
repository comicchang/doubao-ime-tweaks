package com.ooxxcc.doubaoime;

/**
 * 顶栏父容器缩放后的触摸命中与逆缩放几何计算（无 Android 依赖，便于单测）。
 *
 * 顶栏子视图以逻辑尺寸 (rawW, rawH) 布局、pivot=(0,0) 施加 (scaleX, scaleY) 缩放后：
 * - 实际可见区域为 [0, rawW * scaleX) × [0, rawH * scaleY)
 * - 视觉像素偏移 (localX, localY) 对应的逻辑坐标为 (localX / scaleX, localY / scaleY)
 * - 落在逻辑矩形内但超出可见区域的区域为“过裁溢出带”，不得被候选栏抢占。
 */
final class ScaledTouchGeometry {

    static final float MIN_VALID_SCALE = 0.05f;
    static final float MAX_ACTIVE_SCALE = 0.995f;

    private ScaledTouchGeometry() {
    }

    static boolean isScaled(float scale) {
        return scale > MIN_VALID_SCALE && scale < MAX_ACTIVE_SCALE;
    }

    static boolean isScaled(float scaleX, float scaleY) {
        return isScaled(scaleX) || isScaled(scaleY);
    }

    static float effectiveScale(float scale) {
        return isScaled(scale) ? scale : 1.0f;
    }

    static float visualDimension(int rawDimension, float scale) {
        if (rawDimension <= 0) return 0f;
        return rawDimension * effectiveScale(scale);
    }

    static int visualDimensionPx(int rawDimension, float scale) {
        if (rawDimension <= 0) return 0;
        return Math.max(1, Math.round(visualDimension(rawDimension, scale)));
    }

    /**
     * 判断相对于缩放视图视觉左上角（getLocationInWindow 原点）的坐标 (localX, localY)，
     * 是否落在了“逻辑宽高内、但可见缩放宽高外”的溢出带中。
     */
    static boolean isInScaledOverhang(
            float localX, float localY, int rawW, int rawH, float scaleX, float scaleY) {
        if (rawW <= 0 || rawH <= 0 || !isScaled(scaleX, scaleY)) {
            return false;
        }
        boolean insideRaw = localX >= 0f && localX < rawW && localY >= 0f && localY < rawH;
        if (!insideRaw) {
            return false;
        }
        float visW = visualDimension(rawW, scaleX);
        float visH = visualDimension(rawH, scaleY);
        boolean insideVisual = localX >= 0f && localX < visW && localY >= 0f && localY < visH;
        return !insideVisual;
    }

    static float toLogicalCoord(float visualLocalCoord, float scale) {
        return visualLocalCoord / effectiveScale(scale);
    }
}
