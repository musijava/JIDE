package com.jide.app.ui;

public final class QuickKeysDragGeometry {
    private QuickKeysDragGeometry() {}

    public static int height(int start, float deltaUp, int collapsed, int expanded) {
        int low = Math.max(1, collapsed);
        int high = Math.max(low, expanded);
        if (Float.isNaN(deltaUp)) deltaUp = 0f;
        return Math.round(Math.max(low, Math.min(high, start + deltaUp)));
    }

    public static boolean expanded(int height, float velocityUp, float flingThreshold,
            int collapsed, int expanded, boolean previous, boolean cancelled) {
        if (cancelled || expanded <= collapsed) return previous;
        float threshold = Math.max(1f, flingThreshold);
        if (velocityUp >= threshold) return true;
        if (velocityUp <= -threshold) return false;
        return height - (long) collapsed >= (expanded - (long) collapsed) / 2f;
    }
}
