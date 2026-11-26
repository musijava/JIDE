package com.jide.app.editor;

public final class ZoomAnchor {

    private ZoomAnchor() { }

    /**
     * @param oldScroll 旧滚动像素 / Old scroll offset in pixels
     * @param focus     焦点在视口内的像素(相对 View 左/上边) / Focus in the viewport (px), relative to the View's left/top edge
     * @param oldCell   旧单元格尺寸(行高或字宽) / Old cell size (row height or glyph width)
     * @param newCell   新单元格尺寸 / New cell size
     * @param origin    内容原点在 View 内的偏移(纵向为 paddingTop, 横向为 0) / Origin offset in the View (paddingTop vertical, x = 0)
     * @param maxScroll 滚动上限 / Upper scroll limit
     */
    public static int scrollForAnchor(int oldScroll, float focus, float oldCell, float newCell,
            float origin, int maxScroll) {
        return scrollForAnchor(oldScroll, focus, oldCell, newCell, origin, origin, maxScroll);
    }

    /**
     * 带"原点变化"的版本: 横向内容原点含 gutter 宽度, 而 gutter 宽度按字体测量取整,
     * 缩放时每帧可能变 1px; 若不补偿, 文字会相对焦点横向抖动。
     * Variant that also takes an origin change: the horizontal content origin includes the gutter
     * width, and the gutter width is rounded from font metrics, so it can move by 1px per frame
     * while zooming; without compensation the text jitters horizontally around the focus.
     */
    public static int scrollForAnchor(int oldScroll, float focus, float oldCell, float newCell,
            float oldOrigin, float newOrigin, int maxScroll) {
        if (oldCell <= 0 || newCell <= 0) return Math.max(0, Math.min(oldScroll, maxScroll));
        // 焦点处的逻辑位置(可为负)
        // Logical position of the focus (may be negative).
        double logical = (oldScroll + focus - oldOrigin) / oldCell;
        long s = Math.round(newOrigin + logical * newCell - focus);
        if (s < 0) s = 0;
        if (s > maxScroll) s = maxScroll;
        return (int) s;
    }

    /**
     * 顶部浮层的负滚动范围也参与焦点锚定，避免缩放时跳回零滚动位置。
     * The negative scroll range of the top overlay also takes part in focus anchoring, so
     * zooming does not snap back to zero scroll.
     */
    public static int scrollForAnchor(int oldScroll, float focus, float oldCell, float newCell,
            float oldOrigin, float newOrigin, int minScroll, int maxScroll) {
        return (int) Math.round(scrollPositionForAnchor(oldScroll, focus, oldCell, newCell,
                oldOrigin, newOrigin, minScroll, maxScroll));
    }

    /**
     * 保留捏合帧之间的小数滚动量; 只在定位 View 时取整。
     * Preserve fractional scroll between pinch frames; round only when positioning the View.
     */
    public static double scrollPositionForAnchor(double oldScroll, float focus, float oldCell, float newCell,
            float oldOrigin, float newOrigin, int minScroll, int maxScroll) {
        return scrollPositionForAnchor(oldScroll, focus, oldCell, newCell, oldOrigin, newOrigin,
                (double) minScroll, (double) maxScroll);
    }

    /**
     * 逻辑内容边界保持小数; 只有原生滚动器需要整数边界。
     * Logical content limits stay fractional; native scrollers alone need integer bounds.
     */
    public static double scrollPositionForAnchor(double oldScroll, float focus, float oldCell, float newCell,
            float oldOrigin, float newOrigin, double minScroll, double maxScroll) {
        double upper = Math.max(minScroll, maxScroll);
        if (oldCell <= 0 || newCell <= 0) return Math.max(minScroll, Math.min(oldScroll, upper));
        double logical = (oldScroll + (double) focus - oldOrigin) / oldCell;
        double scroll = newOrigin + logical * newCell - focus;
        return Math.max(minScroll, Math.min(upper, scroll));
    }

    /**
     * 缩放步长量化(step 为字号步长): 减少换字号次数 → 减少全屏字形重新栅格化。
     * Quantize the zoom step (step is the font-size step): fewer font size changes mean fewer
     * full-screen glyph re-rasterizations.
     */
    public static float quantize(float sizePx, float step) {
        if (step <= 0) return sizePx;
        return Math.round(sizePx / step) * step;
    }

    /** 默认量化步长(按钮缩放) / Default quantization step (button zoom). */
    public static float quantize(float sizePx) {
        return quantize(sizePx, 0.25f);
    }
}
