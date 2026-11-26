package com.jide.app.ui;

public final class ConsoleScrollbarGeometry {
    public final int range, scroll;
    public final float trackStart, trackEnd, thumbStart, thumbLength, thumbEnd;
    private final float travel;

    public ConsoleScrollbarGeometry(int viewport, int content, int position,
            float start, float end, float density) {
        range = (int) Math.min(Integer.MAX_VALUE,
                Math.max(0L, (long) Math.max(0, content) - Math.max(0, viewport)));
        scroll = Math.max(0, Math.min(range, position));
        trackStart = start;
        trackEnd = Math.max(start, end);
        float safeDensity = density > 0f && !Float.isInfinite(density) ? density : 1f;
        thumbLength = Math.min(48f * safeDensity, trackEnd - trackStart);
        travel = Math.max(0f, trackEnd - trackStart - thumbLength);
        thumbStart = trackStart + (range == 0 ? 0f : travel * (scroll / (float) range));
        thumbEnd = thumbStart + thumbLength;
    }

    public boolean visible() { return range > 0 && thumbLength > 0f; }

    public boolean hitsThumb(float pointer, float expansion) {
        float extra = Math.max(0f, expansion);
        return visible() && pointer >= Math.max(trackStart, thumbStart - extra)
                && pointer <= Math.min(trackEnd, thumbEnd + extra);
    }

    /**
     * 保留用户抓住滑块的相对位置；点击滑块不会把视口重新居中。
     * Preserve where the user grabbed the thumb; tapping it never recentres the viewport.
     */
    public int scrollForDrag(float pointer, float grabOffset) {
        if (!visible() || travel <= 0f) return scroll;
        float fraction = Math.max(0f, Math.min(1f, (pointer - grabOffset - trackStart) / travel));
        return Math.round(fraction * range);
    }
}
