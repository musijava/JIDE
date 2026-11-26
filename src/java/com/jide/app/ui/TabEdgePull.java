package com.jide.app.ui;

public final class TabEdgePull {
    private float distance;
    private boolean scrollOverride;
    private int scrollX;

    public boolean isPulled() { return distance != 0f; }
    public boolean overridesScroll() { return scrollOverride; }
    public int scrollX() { return scrollX; }

    public void reset() {
        distance = 0f;
        scrollOverride = false;
    }

    /**
     * 原生滚动先消耗自己那一份位移；回程拉动先消耗行程，再滚动。
     * Native scrolling consumes its part first; a returning pull consumes travel before scrolling.
     */
    public void moved(float fingerDelta, int beforeScroll, int actualScroll, int scrollRange) {
        int range = Math.max(0, scrollRange);
        scrollOverride = false;
        scrollX = Math.max(0, Math.min(range, actualScroll));
        if (Float.isNaN(fingerDelta) || Float.isInfinite(fingerDelta)) {
            reset();
            return;
        }
        if (distance != 0f) {
            double next = (double) distance + fingerDelta;
            int edge = distance > 0f ? 0 : range;
            if (distance > 0f && next > 0d || distance < 0f && next < 0d) {
                distance = boundedDistance(next);
                scrollX = edge;
            } else {
                double target = edge - next;
                scrollX = (int) Math.round(Math.max(0d, Math.min(range, target)));
                distance = boundedDistance(target < 0d ? -target : target > range ? range - target : 0d);
            }
            scrollOverride = true;
            return;
        }
        int before = Math.max(0, Math.min(range, beforeScroll));
        double unused = (double) fingerDelta + scrollX - before;
        if (scrollX == 0 && unused > 0d || scrollX == range && unused < 0d)
            distance = boundedDistance(unused);
    }

    /**
     * 接近边缘时半速，阻力递增，上限严格等于视口高度。
     * Half-speed near the edge, with increasing resistance and a strict viewport-sized limit.
     */
    public float offset(float limit) {
        if (!(limit > 0f) || Float.isInfinite(limit) || distance == 0f) return 0f;
        double travel = Math.abs((double) distance) * 0.5d;
        return (float) Math.copySign(limit * travel / (limit + travel), distance);
    }

    private static float boundedDistance(double value) {
        return (float) Math.max(-1000000d, Math.min(1000000d, value));
    }
}
