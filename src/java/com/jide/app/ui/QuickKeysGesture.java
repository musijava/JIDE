package com.jide.app.ui;

public final class QuickKeysGesture {
    public static final int UNDECIDED = 0;
    public static final int PASS_TO_CHILD = 1;
    public static final int EXPAND = 2;
    public static final int COLLAPSE = 3;

    private QuickKeysGesture() { }

    public static final class Drag {
        private int decision = UNDECIDED;
        private boolean active, expanded, canScrollUp;
        private float originX, originY, dx, dy;

        public void begin(float screenX, float screenY, boolean expanded, boolean canScrollUp) {
            clear();
            active = true;
            originX = screenX;
            originY = screenY;
            this.expanded = expanded;
            this.canScrollUp = canScrollUp;
        }

        public void move(float screenX, float screenY) {
            if (!active) return;
            dx = screenX - originX;
            dy = screenY - originY;
        }

        public int decide(float touchSlop) {
            if (active && decision == UNDECIDED)
                decision = QuickKeysGesture.decision(dx, dy, touchSlop, expanded, canScrollUp);
            return decision;
        }

        public int decision() { return decision; }
        public boolean owns() { return decision == EXPAND || decision == COLLAPSE; }
        public float deltaUp() { return -dy; }

        public void clear() {
            active = false;
            decision = UNDECIDED;
            dx = dy = 0f;
        }
    }

    public static int decision(float dx, float dy, float touchSlop,
            boolean expanded, boolean contentCanScrollUp) {
        float threshold = Math.max(0f, touchSlop);
        if (Math.max(Math.abs(dx), Math.abs(dy)) <= threshold) return UNDECIDED;
        if (Math.abs(dx) >= Math.abs(dy)) return PASS_TO_CHILD;
        if (!expanded && dy < 0f) return EXPAND;
        if (expanded && dy > 0f && !contentCanScrollUp) return COLLAPSE;
        return PASS_TO_CHILD;
    }
}
