package com.jide.app.ui;

public final class FileTreeScrollbarGeometry {
    public final float top;
    public final float height;
    public final float bottom;
    public final int range;
    /**
     * 在两个滚动端点处 thumb 到达的边界。
     * Bounds reached by the thumb at the two scroll endpoints.
     */
    public final float trackTop;
    public final float trackBottom;
    private final float travel;
    private final float viewportHeight;

    public FileTreeScrollbarGeometry(int viewport, int content, int scrollY, float density) {
        this(viewport, content, scrollY, density, 4f);
    }

    /**
     * inset 以 dp 为单位；为 0 时 thumb 可以到达视口的两端。
     * The inset is in dp; zero lets the thumb reach both viewport edges.
     */
    public FileTreeScrollbarGeometry(int viewport, int content, int scrollY, float density, float insetDp) {
        float safeDensity = Math.max(0.1f, density);
        float viewHeight = Math.max(0, viewport);
        viewportHeight = viewHeight;
        range = Math.max(0, content - Math.max(0, viewport));
        trackTop = Math.min(Math.max(0f, insetDp) * safeDensity, viewHeight / 2f);
        float trackHeight = Math.max(0f, viewHeight - 2f * trackTop);
        // 与编辑器的固定 thumb 保持一致；轨道较短时仍保留可拖动的空间。
        // Match the editor's fixed thumb; short tracks still retain room to drag.
        height = Math.min(56f * safeDensity, trackHeight / 2f);
        travel = Math.max(0f, trackHeight - height);
        trackBottom = trackTop + travel + height;
        float fraction = range == 0 ? 0f : Math.max(0, Math.min(range, scrollY)) / (float) range;
        top = trackTop + travel * fraction;
        bottom = top + height;
    }

    public boolean scrollable() { return range > 0 && travel > 0f; }

    /**
     * 命中扩展范围保持在列表视口之内。
     * Hit expansion stays inside the list viewport.
     */
    public boolean hitsThumb(float y, float extra) {
        return scrollable() && y >= Math.max(0f, top - extra)
                && y <= Math.min(viewportHeight, bottom + extra);
    }

    public int scrollForDrag(float pointerY, float grabOffset) {
        if (!scrollable()) return 0;
        float thumbTop = pointerY - grabOffset;
        float fraction = Math.max(0f, Math.min(1f, (thumbTop - trackTop) / travel));
        return Math.round(fraction * range);
    }

    /**
     * inset 由调用方给出；紧贴的边缘使用 0。
     * The caller supplies any inset; the flush edge uses zero.
     */
    public static boolean inScrollLane(float x, float panelWidth, float resizeWidth, float laneWidth) {
        float right = Math.max(0f, panelWidth - Math.max(0f, resizeWidth));
        float left = Math.max(0f, right - Math.max(0f, laneWidth));
        return x >= left && x < right;
    }

    public static final class EdgeGesture {
        public static final int WAITING = 0, RESIZE = 1, SCROLL = 2;
        private final float slop;
        private float startX, startY;
        private boolean thumb;
        private int axis;

        public EdgeGesture(float slop) { this.slop = Math.max(0f, slop); }

        public void start(float x, float y, boolean onThumb) {
            startX = x; startY = y; thumb = onThumb; axis = WAITING;
        }

        public int move(float x, float y) {
            if (axis != WAITING) return axis;
            float dx = Math.abs(x - startX), dy = Math.abs(y - startY);
            if (Math.max(dx, dy) <= slop) return WAITING;
            // 只有始于可见 thumb 的竖直手势才能滚动。
            // A vertical gesture can scroll only if it began on the visible thumb.
            if (dx >= dy) axis = RESIZE;
            else if (thumb) axis = SCROLL;
            return axis;
        }

        public int axis() { return axis; }
    }
}
