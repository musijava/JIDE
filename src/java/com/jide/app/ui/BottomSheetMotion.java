package com.jide.app.ui;

public final class BottomSheetMotion {
    public static final int EXPANDED = 0;
    public static final int COMPACT = 1;
    public static final int HIDDEN = 2;

    private BottomSheetMotion() { }

    /**
     * 拖动范围包含隐藏边界，紧凑态面板仍可继续下移。
     * The drag range includes the hidden edge, so a compact sheet can move down.
     */
    public static float clampOffset(float offset, float hiddenOffset) {
        return Math.max(0f, Math.min(offset, Math.max(0f, hiddenOffset)));
    }

    public static boolean shouldExpand(float offset, float collapsedOffset,
            float velocityY, float minFlingVelocity) {
        if (collapsedOffset <= 0f) return true;
        if (Math.abs(velocityY) >= minFlingVelocity && velocityY != 0f) return velocityY < 0f;
        return clampOffset(offset, collapsedOffset) < collapsedOffset / 2f;
    }

    /**
     * 缓慢松手取最近的停靠位；快速滑动则前进到下一个停靠位。
     * Slow releases use the closest stop; a fling advances to the next stop.
     */
    public static int releaseTarget(float offset, float collapsedOffset, float hiddenOffset,
            float velocityY, float minFlingVelocity) {
        float hidden = Math.max(0f, hiddenOffset);
        if (hidden == 0f) return EXPANDED;
        float compact = clampOffset(collapsedOffset, hidden);
        float position = clampOffset(offset, hidden);
        boolean flinging = velocityY != 0f
                && Math.abs(velocityY) >= Math.max(0f, minFlingVelocity);
        if (flinging) {
            if (velocityY < 0f) return position > compact && compact > 0f ? COMPACT : EXPANDED;
            return position < compact && compact > 0f ? COMPACT : HIDDEN;
        }
        if (position > compact && compact < hidden) {
            return position < compact + (hidden - compact) / 2f
                    ? compact > 0f ? COMPACT : EXPANDED : HIDDEN;
        }
        if (compact == 0f) return EXPANDED;
        return position < compact / 2f ? EXPANDED : COMPACT;
    }

    /**
     * 展开时保持常规遮罩深度，仅在越过紧凑态后随行程淡出。
     * Keep the usual dim level while open and fade only on travel below compact.
     */
    public static float visibleFraction(float offset, float collapsedOffset, float hiddenOffset) {
        float hidden = Math.max(0f, hiddenOffset);
        float compact = clampOffset(collapsedOffset, hidden);
        float position = clampOffset(offset, hidden);
        if (hidden <= compact) return position < hidden ? 1f : 0f;
        return Math.max(0f, Math.min(1f, (hidden - position) / (hidden - compact)));
    }
}
