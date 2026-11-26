package com.jide.app.ui;

public final class ConsoleScroll {

    /**
     * @param scrollY 当前滚动位置 / Current scroll position.
     * @param viewHeight 视口高度 / Viewport height.
     * @param contentHeight 内容高度 / Content height.
     * @param slopPx 距底部的容差(在此范围内算"还在底部") / Bottom tolerance; within it the view counts as still at the bottom.
     */
    public static boolean shouldFollow(int scrollY, int viewHeight, int contentHeight, int slopPx) {
        // 还没量出来: 跟到底
        // Not measured yet: follow to the bottom.
        if (viewHeight <= 0) return true;
        // 内容没满屏: 没有历史可看
        // Content shorter than one screen: there is no history to view.
        if (contentHeight <= viewHeight) return true;
        int bottom = Math.max(0, scrollY) + viewHeight;
        return bottom >= contentHeight - Math.max(0, slopPx);
    }

    private ConsoleScroll() { }
}
