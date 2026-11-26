package com.jide.app.ui;

import android.content.Context;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;

import com.jide.app.R;

public final class QuickKeysContainer extends LinearLayout {
    public interface OnSwipeListener {
        void onSwipe(boolean expanded);
    }

    public interface OnDragListener {
        void onDragBegin();
        void onDragProgress(float deltaUp);
        void onDragEnd(float velocityUp, boolean cancelled);
    }

    private final int mTouchSlop;
    private final int mMaximumVelocity;
    private boolean mExpanded;
    private final QuickKeysGesture.Drag mDrag = new QuickKeysGesture.Drag();
    private int mPointerId = -1;
    private boolean mDragStarted;
    private VelocityTracker mVelocity;
    private long mVelocityEventTime = Long.MIN_VALUE;
    private float mVelocityRawX, mVelocityRawY;
    private OnSwipeListener mSwipeListener;
    private OnDragListener mDragListener;
    private OnDragListener mActiveDragListener;

    public QuickKeysContainer(Context context) {
        this(context, null);
    }

    public QuickKeysContainer(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public QuickKeysContainer(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        ViewConfiguration configuration = ViewConfiguration.get(context);
        mTouchSlop = configuration.getScaledTouchSlop();
        mMaximumVelocity = configuration.getScaledMaximumFlingVelocity();
        setClickable(true);
    }

    public void setExpanded(boolean expanded) {
        mExpanded = expanded;
    }

    public void setOnSwipeListener(OnSwipeListener listener) {
        mSwipeListener = listener;
    }

    public void setOnDragListener(OnDragListener listener) {
        if (mDragListener != listener) cancelGesture();
        mDragListener = listener;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                beginGesture(event);
                return false;
            case MotionEvent.ACTION_MOVE:
                updateDecision(event);
                return ownsGesture();
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                // 另一根手指不得继承进行中的高度变化。
                // A different finger must not inherit an in-progress height change.
                boolean owned = ownsGesture();
                cancelGesture();
                return owned;
            case MotionEvent.ACTION_UP:
                if (ownsGesture()) return true;
                resetGesture();
                return false;
            case MotionEvent.ACTION_CANCEL:
                cancelGesture();
                return false;
            default:
                return ownsGesture();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // 栏内空白处仍允许滑动；子按键照常接收点击。
        // Blank space in the bar still permits a swipe; child keys receive ordinary taps.
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (mPointerId < 0) beginGesture(event);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            updateDecision(event);
            if (ownsGesture()) dispatchDragProgress();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                || event.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
            cancelGesture();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (!updateDelta(event)) return true;
            int decision = mDrag.decision();
            boolean owned = ownsGesture();
            if (owned) dispatchDragProgress();
            // 回调可能改变层级或焦点，并同步取消手势。
            // Callbacks may change hierarchy/focus and cancel the gesture synchronously.
            boolean started = mDragStarted;
            OnDragListener listener = mActiveDragListener;
            float velocityUp = 0f;
            if (owned && mVelocity != null) {
                mVelocity.computeCurrentVelocity(1000, mMaximumVelocity);
                velocityUp = -mVelocity.getYVelocity(mPointerId);
            }
            boolean completed = decision == QuickKeysGesture.EXPAND ? mDrag.deltaUp() > mTouchSlop
                    : decision == QuickKeysGesture.COLLAPSE && mDrag.deltaUp() < -mTouchSlop;
            resetGesture();
            if (started && listener != null)
                listener.onDragEnd(velocityUp, false);
            else if (completed && mDragListener == null && mSwipeListener != null)
                mSwipeListener.onSwipe(decision == QuickKeysGesture.EXPAND);
            else if (!owned && decision == QuickKeysGesture.UNDECIDED) performClick();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            cancelGesture();
            return true;
        }
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    private boolean ownsGesture() {
        return mDrag.owns();
    }

    private void beginGesture(MotionEvent event) {
        cancelGesture();
        if (event.getPointerCount() != 1) return;
        mPointerId = event.getPointerId(0);
        View content = findViewById(R.id.editor_keys_expanded_scroll);
        mDrag.begin(event.getRawX(), event.getRawY(), mExpanded,
                content != null && content.canScrollVertically(-1));
        mVelocity = VelocityTracker.obtain();
        recordVelocity(event);
    }

    private void updateDecision(MotionEvent event) {
        if (!updateDelta(event)) return;
        mDrag.decide(mTouchSlop);
    }

    private boolean updateDelta(MotionEvent event) {
        int index = event.findPointerIndex(mPointerId);
        if (index < 0 || event.getPointerCount() != 1) {
            cancelGesture();
            return false;
        }
        mDrag.move(rawX(event, index), rawY(event, index));
        recordVelocity(event);
        return true;
    }

    private void recordVelocity(MotionEvent event) {
        if (mVelocity == null) return;
        if (mVelocityEventTime == event.getEventTime()
                && mVelocityRawX == event.getRawX() && mVelocityRawY == event.getRawY()) return;
        mVelocityEventTime = event.getEventTime();
        mVelocityRawX = event.getRawX();
        mVelocityRawY = event.getRawY();
        // 拖动过程中布局会伸缩: 用本地坐标会算出多余的速度。
        // Layout grows/shrinks during the drag: local coordinates would invent extra velocity.
        MotionEvent screenEvent = MotionEvent.obtain(event);
        screenEvent.offsetLocation(event.getRawX() - event.getX(), event.getRawY() - event.getY());
        mVelocity.addMovement(screenEvent);
        screenEvent.recycle();
    }

    private void dispatchDragProgress() {
        if (!mDragStarted && mDragListener != null) {
            mDragStarted = true;
            mActiveDragListener = mDragListener;
            mActiveDragListener.onDragBegin();
        }
        if (mDragStarted && mActiveDragListener != null)
            mActiveDragListener.onDragProgress(mDrag.deltaUp());
    }

    private float rawX(MotionEvent event, int index) {
        return event.getX(index) + event.getRawX() - event.getX();
    }

    private float rawY(MotionEvent event, int index) {
        return event.getY(index) + event.getRawY() - event.getY();
    }

    private void resetGesture() {
        mDrag.clear();
        mPointerId = -1;
        mDragStarted = false;
        mActiveDragListener = null;
        mVelocityEventTime = Long.MIN_VALUE;
        if (mVelocity != null) {
            mVelocity.recycle();
            mVelocity = null;
        }
    }

    private void cancelGesture() {
        OnDragListener listener = mActiveDragListener;
        boolean started = mDragStarted;
        resetGesture();
        if (started && listener != null) listener.onDragEnd(0f, true);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(mExpanded ? AccessibilityNodeInfo.ACTION_COLLAPSE : AccessibilityNodeInfo.ACTION_EXPAND);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) {
            if (mSwipeListener != null) {
                mSwipeListener.onSwipe(action == AccessibilityNodeInfo.ACTION_EXPAND);
                return true;
            }
        }
        return super.performAccessibilityAction(action, args);
    }

    @Override protected void onDetachedFromWindow() {
        cancelGesture();
        super.onDetachedFromWindow();
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) cancelGesture();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        // XML 里的可见性可能在 View 构造函数中分发，此时本类的字段还不存在。
        // XML visibility may be dispatched from the View constructor before our fields exist.
        if (visibility != VISIBLE && mDrag != null) cancelGesture();
    }
}
