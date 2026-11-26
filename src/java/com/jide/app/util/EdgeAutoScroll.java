package com.jide.app.util;

public final class EdgeAutoScroll {
    private EdgeAutoScroll() { }

    private static float speed(float pointer, float start, float end,
            float edgeSize, float maxPixelsPerFrame) {
        if (Float.isNaN(pointer) || Float.isNaN(start) || Float.isNaN(end)
                || end <= start || edgeSize <= 0 || maxPixelsPerFrame <= 0) return 0;
        float edge = Math.min(edgeSize, (end - start) * .5f);
        float nearStart = start + edge, nearEnd = end - edge;
        if (pointer < nearStart)
            return -maxPixelsPerFrame * Math.min(1f, (nearStart - pointer) / edge);
        if (pointer > nearEnd)
            return maxPixelsPerFrame * Math.min(1f, (pointer - nearEnd) / edge);
        return 0;
    }

    /**
     * 名义 16 ms 一帧下的有符号像素量；中心区域是静止带。
     * Signed pixels for a nominal 16 ms frame; the center is a stationary band.
     */
    public static int delta(float pointer, float start, float end,
            float edgeSize, float maxPixelsPerFrame) {
        return delta(pointer, start, end, edgeSize, maxPixelsPerFrame, 16L);
    }

    /**
     * UI 线程卡顿不会造成无上限的追赶跳变。
     * A stalled UI thread cannot cause an unbounded catch-up jump.
     */
    public static int delta(float pointer, float start, float end,
            float edgeSize, float maxPixelsPerFrame, long elapsedMillis) {
        if (elapsedMillis <= 0) return 0;
        float amount = speed(pointer, start, end, edgeSize, maxPixelsPerFrame)
                * Math.min(64L, elapsedMillis) / 16f;
        if (amount == 0) return 0;
        return amount < 0 ? (int) Math.floor(amount) : (int) Math.ceil(amount);
    }

    public static int clamp(int scroll, int delta, int min, int max) {
        return (int) Math.max(min, Math.min(Math.max(min, max), (long) scroll + delta));
    }

    /**
     * 把被抓住的端点投影到最后一个可见像素内，不改变手指位置。
     * Project a grabbed endpoint into the last visible pixel, without changing the finger.
     */
    public static float hitCoordinate(float pointer, float grabOffset, float start, float end) {
        if (end <= start || Float.isNaN(pointer)) return start;
        return Math.max(start, Math.min(pointer - grabOffset, Math.max(start, end - 1f)));
    }

    public static final class Session {
        private boolean active;
        private float x, y, remainderX, remainderY;
        private int dx, dy;
        private long lastFrame;

        public void update(float x, float y, long now) {
            this.x = x; this.y = y;
            if (!active) { lastFrame = now; remainderX = remainderY = 0; }
            active = true;
        }

        /**
         * 任一轴请求滚动时返回 true，即使该帧只有亚像素位移。
         * True while either axis requests scrolling, even if this frame has subpixel motion.
         */
        public boolean advance(float left, float top, float right, float bottom,
                float edgeSize, float maxX, float maxY, long now) {
            dx = dy = 0;
            if (!active) return false;
            float vx = speed(x, left, right, edgeSize, maxX);
            float vy = speed(y, top, bottom, edgeSize, maxY);
            if (vx == 0 || Math.signum(vx) != Math.signum(remainderX)) remainderX = 0;
            if (vy == 0 || Math.signum(vy) != Math.signum(remainderY)) remainderY = 0;
            long elapsed = Math.max(0L, Math.min(64L, now - lastFrame));
            if (now > lastFrame) lastFrame = now;
            remainderX += vx * elapsed / 16f;
            remainderY += vy * elapsed / 16f;
            dx = (int) remainderX; dy = (int) remainderY;
            remainderX -= dx; remainderY -= dy;
            return vx != 0 || vy != 0;
        }

        public float x() { return x; }
        public float y() { return y; }
        public int dx() { return dx; }
        public int dy() { return dy; }
        public boolean isActive() { return active; }
        public void cancel() { active = false; dx = dy = 0; remainderX = remainderY = 0; }
    }
}
