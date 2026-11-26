package com.jide.app.editor;

public final class CaretViewportCenter {
    private CaretViewportCenter() { }

    public static final class Viewport {
        public final int top, bottom;
        public final boolean visible;
        private Viewport(int top, int bottom) {
            this.top = top;
            this.bottom = bottom;
            visible = bottom > top;
        }
    }

    /**
     * 可见窗口帧与编辑器局部边界求交，pan inset 与窗口裁切取较严边界，避免重复扣除键盘。
     * Intersects the visible window frame with the editor's local bounds; the pan inset and the
     * window clip take the stricter bound so the keyboard inset is not subtracted twice.
     */
    public static Viewport viewport(int editorScreenTop, int editorHeight,
            int frameTop, int frameBottom, int paddingTop, int paddingBottom, int keyboardInset) {
        int height = Math.max(0, editorHeight);
        int top = Math.max(Math.max(0, paddingTop), frameTop - editorScreenTop);
        int bottom = Math.min(height - Math.max(0, paddingBottom) - Math.max(0, keyboardInset),
                frameBottom - editorScreenTop);
        top = Math.max(0, Math.min(top, height));
        bottom = Math.max(0, Math.min(bottom, height));
        return new Viewport(top, bottom);
    }

    public static int scrollY(int displayRow, float lineHeight, float paddingTop,
            int viewportTop, int viewportBottom, int maxScrollY) {
        if (displayRow < 0 || lineHeight <= 0 || viewportBottom <= viewportTop) return 0;
        double lineCenter = Math.max(0, paddingTop) + (displayRow + 0.5d) * lineHeight;
        double viewportCenter = (viewportTop + (double) viewportBottom) / 2d;
        return (int) Math.max(0d, Math.min(Math.max(0, maxScrollY), Math.round(lineCenter - viewportCenter)));
    }

    /**
     * 顶部浮层允许负滚动下限；仍以实际未遮挡区域居中，并限制在合法范围内。
     * A top overlay allows a negative lower scroll bound; centering still uses the actually
     * uncovered area and the result stays inside the legal range.
     */
    public static int scrollY(int displayRow, float lineHeight, float paddingTop,
            int viewportTop, int viewportBottom, int minScrollY, int maxScrollY) {
        int upper = Math.max(minScrollY, maxScrollY);
        if (displayRow < 0 || lineHeight <= 0 || viewportBottom <= viewportTop)
            return Math.max(minScrollY, Math.min(upper, 0));
        double lineCenter = Math.max(0, paddingTop) + (displayRow + 0.5d) * lineHeight;
        double viewportCenter = (viewportTop + (double) viewportBottom) / 2d;
        return (int) Math.max(minScrollY, Math.min(upper, Math.round(lineCenter - viewportCenter)));
    }

    /**
     * 把可见匹配的完整区间在任一轴上居中，并限制在实际滚动范围内。
     * Center a displayed match's full extent on either axis, within the actual scroll limits.
     */
    public static int scrollRange(double contentStart, double contentEnd,
            int viewportStart, int viewportEnd, int minScroll, int maxScroll) {
        int upper = Math.max(minScroll, maxScroll);
        if (viewportEnd <= viewportStart) return Math.max(minScroll, Math.min(upper, 0));
        double center = (contentStart + contentEnd) / 2d;
        double viewportCenter = (viewportStart + (double) viewportEnd) / 2d;
        return (int) Math.max(minScroll, Math.min(upper, Math.round(center - viewportCenter)));
    }

    public static final class Pending {
        public static final long MIN_OBSERVE_MS = 450L;
        public static final long STABLE_MS = 160L;
        public static final long MAX_WAIT_MS = 1200L;
        private boolean active, observed;
        private int line, col, top, bottom, row;
        private float lineHeight, paddingTop;
        private long started, lastChange;
        public void begin(int line, int col, long now) {
            this.line = line; this.col = col; started = now; lastChange = now;
            observed = false; active = true;
        }
        public boolean accepts(int currentLine, int currentCol, long now) {
            if (active && (currentLine != line || currentCol != col
                    || now - started >= MAX_WAIT_MS)) cancel();
            return active;
        }
        /**
         * 调用方先完成本次居中，再观察是否还需等候下一次尺寸变化。
         * The caller applies this centering first, then observes whether another size change is
         * still worth waiting for.
         */
        public boolean observe(int top, int bottom, int row, float lineHeight, float paddingTop, long now) {
            if (!active) return false;
            if (!observed || this.top != top || this.bottom != bottom || this.row != row
                    || this.lineHeight != lineHeight || this.paddingTop != paddingTop) {
                this.top = top; this.bottom = bottom; this.row = row;
                this.lineHeight = lineHeight; this.paddingTop = paddingTop;
                observed = true; lastChange = now;
            }
            if (now - started >= MIN_OBSERVE_MS && now - lastChange >= STABLE_MS) cancel();
            return active;
        }
        public boolean isActive() { return active; }
        public void cancel() { active = false; observed = false; }
    }
}
