package com.jide.app.ui;

public final class FileTreePullGesture {
    public static final int WAITING = 0;
    public static final int CHILD = 1;
    public static final int PULL = 2;

    private final float mSlop;
    private final float mThreshold;
    private float mStartX, mStartY, mDistance;
    private int mDecision = WAITING;
    private boolean mActive;

    public FileTreePullGesture(float touchSlop, float threshold) {
        mSlop = Math.max(0f, touchSlop);
        mThreshold = Math.max(1f, threshold);
    }

    public void begin(float x, float y, boolean atTop, boolean enabled, boolean busy) {
        mStartX = x;
        mStartY = y;
        mDistance = 0f;
        mActive = true;
        mDecision = atTop && enabled && !busy ? WAITING : CHILD;
    }

    public int move(float x, float y, boolean atTop) {
        if (!mActive) return mDecision;
        float dx = Math.abs(x - mStartX);
        float dy = y - mStartY;
        if (mDecision == WAITING) {
            if (!atTop) mDecision = CHILD;
            else if (dx > mSlop || Math.abs(dy) > mSlop) {
                // 水平或向上的手势在整个生命周期内都归原生处理。
                // A horizontal or upward gesture stays native for its entire lifetime.
                mDecision = dy > mSlop && dy > dx * 1.1f ? PULL : CHILD;
            }
        }
        if (mDecision == PULL) mDistance = Math.max(0f, dy - mSlop);
        return mDecision;
    }

    /**
     * 手指距离先被衰减, 超过释放阈值后衰减得更多。
     * Finger distance is resisted, then resisted more beyond the release threshold.
     */
    public float offset() {
        float resisted = mDistance * .5f;
        return Math.min(mThreshold * 2f, resisted <= mThreshold ? resisted
                : mThreshold + (resisted - mThreshold) * .5f);
    }

    public boolean owns() { return mActive && mDecision == PULL; }
    public boolean ready() { return owns() && offset() >= mThreshold; }

    /**
     * 消费这次手势, 使第二次 UP 不会再次请求刷新。
     * Consumes the stroke, so a second UP cannot request a second refresh.
     */
    public boolean release() {
        boolean refresh = ready();
        cancel();
        return refresh;
    }

    public void cancel() {
        mActive = false;
        mDecision = CHILD;
        mDistance = 0f;
    }
}
