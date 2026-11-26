package com.jide.app.ui;

public final class SidebarGeometry {
    public static final float DEFAULT_RATIO = 0.72f;
    public static final int MIN_WIDTH_DP = 120;
    public static final int EDITOR_RESERVE_DP = 50;

    private SidebarGeometry() { }

    /**
     * 面板的物理边(与入口相对的一侧), 在同一屏幕坐标下用中心点比较。
     * Physical panel edge opposite the entry, using centers in the same screen coordinates.
     */
    public static boolean panelFromRight(int entryLeft, int entryWidth, int viewportLeft,
            int viewportWidth, boolean savedEntryRight) {
        if (entryWidth <= 0 || viewportWidth <= 0) return !savedEntryRight;
        return (long) entryLeft * 2 + entryWidth < (long) viewportLeft * 2 + viewportWidth;
    }

    private static int dp(int value, float density) {
        float scale = density > 0f && !Float.isInfinite(density) ? density : 1f;
        return Math.round(value * scale);
    }

    /**
     * 整条侧栏(含它的调宽边)会为窗口留下 50dp 的可见区域。
     * The complete sidebar, including its resize edge, leaves 50dp of the window visible.
     */
    public static int maximumWidthPx(int viewportWidthPx, float density) {
        return Math.max(0, Math.max(0, viewportWidthPx) - dp(EDITOR_RESERVE_DP, density));
    }

    /**
     * 内容过宽时把拖动能到的最小宽度锁到最大宽度; 内容仍然可以横向滚动。
     * Oversized content locks the gesture minimum to the maximum; it still scrolls horizontally.
     */
    public static int minimumWidthPx(int viewportWidthPx, float density, int contentWidthPx) {
        return Math.min(maximumWidthPx(viewportWidthPx, density),
                Math.max(dp(MIN_WIDTH_DP, density), Math.max(0, contentWidthPx)));
    }

    public static int defaultWidthPx(int viewportWidthPx, float density) {
        return defaultWidthPx(viewportWidthPx, density, 0);
    }

    public static int defaultWidthPx(int viewportWidthPx, float density, int contentWidthPx) {
        return clampWidthPx(Math.round(viewportWidthPx * DEFAULT_RATIO),
                viewportWidthPx, density, contentWidthPx);
    }

    public static int clampWidthPx(int widthPx, int viewportWidthPx, float density) {
        return clampWidthPx(widthPx, viewportWidthPx, density, 0);
    }

    public static int clampWidthPx(int widthPx, int viewportWidthPx, float density, int contentWidthPx) {
        int maximum = maximumWidthPx(viewportWidthPx, density);
        int minimum = minimumWidthPx(viewportWidthPx, density, contentWidthPx);
        return Math.max(minimum, Math.min(maximum, widthPx));
    }

    public static int widthForDragX(float x, int viewportWidthPx, float density) {
        return widthForDragX(x, viewportWidthPx, density, 0);
    }

    public static int widthForDragX(float x, int viewportWidthPx, float density, int contentWidthPx) {
        return clampWidthPx(Math.round(x), viewportWidthPx, density, contentWidthPx);
    }

    public static int ratioPermille(int widthPx, int viewportWidthPx) {
        if (viewportWidthPx <= 0) return Math.round(DEFAULT_RATIO * 1000);
        int pm = Math.round(widthPx * 1000f / viewportWidthPx);
        return Math.max(0, Math.min(1000, pm));
    }

    public static int widthFromPermille(int permille, int viewportWidthPx, float density) {
        return widthFromPermille(permille, viewportWidthPx, density, 0);
    }

    public static int widthFromPermille(int permille, int viewportWidthPx, float density, int contentWidthPx) {
        if (permille <= 0 || viewportWidthPx <= 0)
            return defaultWidthPx(viewportWidthPx, density, contentWidthPx);
        return clampWidthPx(Math.round(viewportWidthPx * (Math.min(1000, permille) / 1000f)),
                viewportWidthPx, density, contentWidthPx);
    }
}
