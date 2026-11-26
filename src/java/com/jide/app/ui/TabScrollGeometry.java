package com.jide.app.ui;

public final class TabScrollGeometry {
    private TabScrollGeometry() { }

    /**
     * 按全部标签按钮隐藏时的容量比较，使其自身宽度无法引发反复切换。
     * Compare with the capacity when the all-tabs button is absent, so its width cannot
     * toggle itself.
     */
    public static boolean overflows(int availableWidth, int pinnedWidth, int contentWidth) {
        if (availableWidth <= 0) return false;
        return (long) Math.max(0, pinnedWidth) + Math.max(0, contentWidth) > availableWidth;
    }

    /**
     * 限制固定页的视口，让标题本身保持完整、其他控件仍可触达。
     * Limit the pinned viewport, keeping the title itself intact and the other controls
     * reachable.
     */
    public static int pinnedViewportWidth(int availableWidth, int naturalPinnedWidth,
            int trailingDecoration, int contentWidth, int buttonFootprint, int normalMinimum) {
        int available = Math.max(0, availableWidth), natural = Math.max(0, naturalPinnedWidth);
        int content = Math.max(0, contentWidth);
        int pinnedEdge = content == 0 ? Math.max(0, natural - Math.max(0, trailingDecoration)) : natural;
        int buttons = overflows(available, pinnedEdge, content) ? Math.max(0, buttonFootprint) : 0;
        int normal = Math.min(content, Math.max(0, normalMinimum));
        return (int) Math.min(natural, Math.max(0L, (long) available - buttons - normal));
    }

    /**
     * 尾部渐隐跟随真实标签边界，两个方向上的装饰性余留空都不计入。
     * The tail fade follows real tab edges, excluding decorative trailing space in either
     * direction.
     */
    public static float trailingFadeStrength(int tailEdge, int viewportLeft, int viewportRight,
            int fadingLength, boolean rtl) {
        if (fadingLength <= 0 || viewportRight <= viewportLeft) return 0f;
        long hidden = rtl ? (long) viewportLeft - tailEdge : (long) tailEdge - viewportRight;
        return (float) Math.max(0d, Math.min(1d, hidden / (double) fadingLength));
    }

    /**
     * 在标签条现有滚动范围允许的限度内居中该标签。
     * Center the tab as far as the strip's existing scroll range allows.
     */
    public static int centeredOffset(int tabLeft, int tabRight, int viewportWidth, int contentWidth) {
        int viewport = Math.max(0, viewportWidth);
        int range = Math.max(0, Math.max(0, contentWidth) - viewport);
        if (viewport == 0 || range == 0) return 0;
        double center = ((double) tabLeft + Math.max(tabLeft, tabRight)) / 2.0;
        return (int) Math.round(Math.max(0.0, Math.min(range, center - viewport / 2.0)));
    }
}
