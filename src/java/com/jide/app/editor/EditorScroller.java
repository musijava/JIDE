package com.jide.app.editor;

import android.content.Context;
import android.view.animation.AnimationUtils;
import android.widget.OverScroller;

public final class EditorScroller {
    private final OverScroller mScroll;
    private final double mDensity;
    private int mDecelerationDp = 500;
    private double mDeceleration;
    private boolean mSystemInertia;
    private boolean mReleaseInertia;
    private boolean mFlingMode;
    private boolean mFlingFinished = true;
    private long mStartedAt;
    private double mStartX, mStartY, mVelocityX, mVelocityY, mSpeed, mDuration;
    private int mMinX, mMaxX, mMinY, mMaxY;
    private int mCurrX, mCurrY, mFinalX, mFinalY;

    public EditorScroller(Context context) {
        mScroll = new OverScroller(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        mDeceleration = mDecelerationDp * mDensity;
    }

    /**
     * 正的减速度大小，单位 dp/s²；改变该值会在当前显示帧结束释放惯性。
     * Positive deceleration magnitude in dp/s²; a change stops release inertia at its frame.
     */
    public void setDeceleration(int dpPerSecondSquared) {
        int next = Math.max(100, Math.min(5000, dpPerSecondSquared));
        if (next == mDecelerationDp) return;
        if (mFlingMode) mFlingFinished = true;
        mDecelerationDp = next;
        mDeceleration = next * mDensity;
    }

    public int getDeceleration() { return mDecelerationDp; }

    /**
     * 切换惯性模型会在当前显示帧停止释放滑动，定时滚动不受影响。
     * Switching inertia models stops release motion at its displayed frame and keeps timed scrolls.
     */
    public void setSystemInertia(boolean enabled) {
        if (enabled == mSystemInertia) return;
        if (mReleaseInertia) forceFinished(true);
        mSystemInertia = enabled;
    }

    public boolean isSystemInertia() { return mSystemInertia; }

    public void fling(int x, int y, int velocityX, int velocityY,
            int minX, int maxX, int minY, int maxY) {
        mReleaseInertia = true;
        if (mSystemInertia) {
            mFlingMode = false;
            mFlingFinished = true;
            mScroll.fling(x, y, velocityX, velocityY, minX, maxX, minY, maxY);
            return;
        }
        mScroll.forceFinished(true);
        mFlingMode = true;
        mStartedAt = AnimationUtils.currentAnimationTimeMillis();
        mStartX = x;
        mStartY = y;
        mVelocityX = velocityX;
        mVelocityY = velocityY;
        mSpeed = Math.hypot(velocityX, velocityY);
        mDuration = mSpeed / mDeceleration;
        mMinX = minX;
        mMaxX = maxX;
        mMinY = minY;
        mMaxY = maxY;
        mCurrX = x;
        mCurrY = y;
        mFinalX = bounded(x + velocityX * mDuration * 0.5, minX, maxX);
        mFinalY = bounded(y + velocityY * mDuration * 0.5, minY, maxY);
        mFlingFinished = mSpeed == 0 || (!canMove(x, velocityX, minX, maxX)
                && !canMove(y, velocityY, minY, maxY));
    }

    public void startScroll(int x, int y, int dx, int dy, int duration) {
        mReleaseInertia = false;
        mFlingMode = false;
        mFlingFinished = true;
        mScroll.startScroll(x, y, dx, dy, duration);
    }

    public boolean computeScrollOffset() {
        if (!mFlingMode) return mScroll.computeScrollOffset();
        if (mFlingFinished) return false;
        double elapsed = Math.max(0, AnimationUtils.currentAnimationTimeMillis() - mStartedAt) / 1000.0;
        double time = Math.min(elapsed, mDuration);
        // 从原始起点积分 v(t) = v0 - a*t，与帧节奏无关。
        // Integrate v(t) = v0 - a*t from the original start, independent of frame cadence.
        double travelTime = time * (1.0 - time / (2.0 * mDuration));
        mCurrX = bounded(mStartX + mVelocityX * travelTime, mMinX, mMaxX);
        mCurrY = bounded(mStartY + mVelocityY * travelTime, mMinY, mMaxY);
        if (elapsed >= mDuration) {
            mCurrX = mFinalX;
            mCurrY = mFinalY;
            mFlingFinished = true;
        } else if (!canMove(mCurrX, mVelocityX, mMinX, mMaxX)
                && !canMove(mCurrY, mVelocityY, mMinY, mMaxY)) {
            mFlingFinished = true;
        }
        return true;
    }

    public void forceFinished(boolean finished) {
        if (mFlingMode) mFlingFinished = finished;
        else mScroll.forceFinished(finished);
    }

    public boolean isFinished() { return mFlingMode ? mFlingFinished : mScroll.isFinished(); }
    public int getCurrX() { return mFlingMode ? mCurrX : mScroll.getCurrX(); }
    public int getCurrY() { return mFlingMode ? mCurrY : mScroll.getCurrY(); }
    public int getFinalX() { return mFlingMode ? mFinalX : mScroll.getFinalX(); }
    public int getFinalY() { return mFlingMode ? mFinalY : mScroll.getFinalY(); }

    private static boolean canMove(int position, double velocity, int min, int max) {
        return velocity > 0 ? position < max : velocity < 0 && position > min;
    }

    private static int bounded(double value, int min, int max) {
        return (int) Math.round(Math.max(min, Math.min(max, value)));
    }
}
