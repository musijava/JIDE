package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;
import android.widget.FrameLayout;
import android.widget.ScrollView;

public final class FileTreeScrollbarView extends View {
    private final float mDensity;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ScrollView mScroll;
    private HorizontalScrollView mHorizontal;
    private ViewTreeObserver mObserver;
    private boolean mFromRight;
    private int mAxis, mPointerId = -1;
    private float mGrabOffset;
    private int mNormalColor = 0xff8a8f98;
    private int mActiveColor = 0xff4b8bf5;

    public FileTreeScrollbarView(Context context) { this(context, null); }

    public FileTreeScrollbarView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDensity = context.getResources().getDisplayMetrics().density;
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void bind(ScrollView scroll, HorizontalScrollView horizontal) {
        removeObservers();
        cancelDrag();
        mScroll = scroll;
        mHorizontal = horizontal;
        if (isAttachedToWindow()) addObservers();
        invalidate();
    }

    /**
     * 垂直滑块位于面板打开侧对面的那一侧边缘。
     * The vertical thumb is on the edge opposite the panel's opening side.
     */
    public void setFromRight(boolean fromRight) {
        if (mFromRight == fromRight) return;
        cancelDrag();
        mFromRight = fromRight;
        invalidate();
    }

    public void setColors(int normal, int active) {
        mNormalColor = normal;
        mActiveColor = active;
        invalidate();
    }

    /**
     * 只缩短覆盖层轨道；底层的滚动视口仍保持完整高度。
     * Shorten only the overlay track; the underlying scroll viewport remains full height.
     */
    public void setNavigationBarInset(int inset) {
        FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) getLayoutParams();
        int bottom = Math.max(0, inset);
        if (size.bottomMargin == bottom) return;
        cancelDrag();
        size.bottomMargin = bottom;
        setLayoutParams(size);
    }

    private final ViewTreeObserver.OnScrollChangedListener mScrollListener = this::updateOverflow;
    private final ViewTreeObserver.OnGlobalLayoutListener mLayoutListener = this::updateOverflow;

    private void updateOverflow() {
        if (mAxis != 0 && !geometry(mAxis == 2).scrollable()) cancelDrag();
        invalidate();
    }

    private int dp(int value) { return Math.round(value * mDensity); }

    private FileTreeScrollbarGeometry geometry(boolean across) {
        int track = Math.max(0, across ? getWidth() : getHeight());
        int content = 0, viewport = 0, offset = 0;
        if (across && mHorizontal != null) {
            if (mHorizontal.getChildCount() > 0) content = mHorizontal.getChildAt(0).getWidth();
            viewport = mHorizontal.getWidth() - mHorizontal.getPaddingLeft() - mHorizontal.getPaddingRight();
            offset = mHorizontal.getScrollX();
        } else if (!across && mScroll != null) {
            if (mScroll.getChildCount() > 0) content = mScroll.getChildAt(0).getHeight();
            viewport = mScroll.getHeight() - mScroll.getPaddingTop() - mScroll.getPaddingBottom();
            offset = mScroll.getScrollY();
        }
        int range = getWidth() <= 0 || getHeight() <= 0 || viewport <= 0
                ? 0 : Math.max(0, content - viewport);
        return new FileTreeScrollbarGeometry(track, track + range, offset, mDensity, 0f);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!isEnabled()) return;
        FileTreeScrollbarGeometry vertical = geometry(false), across = geometry(true);
        float width = dp(6);
        float left = mFromRight ? 0 : Math.max(0, getWidth() - width);
        float right = Math.min(getWidth(), left + width);
        if (vertical.scrollable()) {
            mPaint.setColor(0x22000000);
            canvas.drawRect(left, vertical.trackTop, right, vertical.trackBottom, mPaint);
        }
        if (across.scrollable()) {
            mPaint.setColor(mAxis == 2 ? mActiveColor : mNormalColor);
            canvas.drawRect(across.top, Math.max(0, getHeight() - width), across.bottom, getHeight(), mPaint);
        }
        // 垂直滑块同时也拥有重叠的角落按压区域。
        // The vertical thumb also owns an overlapping corner press.
        if (vertical.scrollable()) {
            mPaint.setColor(mAxis == 1 ? mActiveColor : mNormalColor);
            canvas.drawRect(left, vertical.top, right, vertical.bottom, mPaint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelDrag();
            if (!isShown() || !isEnabled() || event.getPointerCount() != 1) return false;
            float x = event.getX(), y = event.getY();
            if (x < 0 || y < 0 || x >= getWidth() || y >= getHeight()) return false;
            FileTreeScrollbarGeometry vertical = geometry(false), across = geometry(true);
            boolean verticalLane = mFromRight ? x < dp(12) : x >= getWidth() - dp(12);
            if (verticalLane && vertical.hitsThumb(y, dp(6))) mAxis = 1;
            else if (y >= getHeight() - dp(12) && across.hitsThumb(x, dp(6))) mAxis = 2;
            else return false;
            mPointerId = event.getPointerId(0);
            FileTreeScrollbarGeometry selected = mAxis == 1 ? vertical : across;
            mGrabOffset = Math.max(0, Math.min(selected.height, position(event, 0) - selected.top));
            disallowParent(true);
            View target = mAxis == 1 ? mScroll : mHorizontal;
            // 中止原生惯性滑动，且不把滑块手势派发给任何文件行。
            // Abort the native fling without delivering the thumb gesture to any file row.
            MotionEvent down = MotionEvent.obtain(event);
            target.onTouchEvent(down);
            down.recycle();
            target.scrollTo(target.getScrollX(), target.getScrollY());
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            target.onTouchEvent(cancel);
            cancel.recycle();
            invalidate();
            return true;
        }
        if (mAxis == 0) return false;
        if (!isEnabled() || !isShown() || !geometry(mAxis == 2).scrollable()) {
            cancelDrag();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int index = event.findPointerIndex(mPointerId);
            if (index < 0) cancelDrag();
            else {
                int scroll = geometry(mAxis == 2).scrollForDrag(position(event, index), mGrabOffset);
                if (mAxis == 1) mScroll.scrollTo(mScroll.getScrollX(), scroll);
                else mHorizontal.scrollTo(scroll, mHorizontal.getScrollY());
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int lifted = event.getActionIndex();
            if (event.getPointerId(lifted) == mPointerId) {
                int next = lifted == 0 ? 1 : 0;
                if (next < event.getPointerCount()) {
                    mPointerId = event.getPointerId(next);
                    mGrabOffset = position(event, next) - geometry(mAxis == 2).top;
                } else cancelDrag();
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) cancelDrag();
        invalidate();
        return true;
    }

    private float position(MotionEvent event, int index) {
        return mAxis == 1 ? event.getY(index) : event.getX(index);
    }

    private void cancelDrag() {
        mAxis = 0;
        mPointerId = -1;
        disallowParent(false);
        invalidate();
    }

    private void disallowParent(boolean disallow) {
        ViewParent parent = getParent();
        if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        addObservers();
    }

    @Override protected void onDetachedFromWindow() {
        cancelDrag();
        removeObservers();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != View.VISIBLE && mPaint != null) cancelDrag();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled && mPaint != null) cancelDrag();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) cancelDrag();
    }

    private void addObservers() {
        if (mScroll == null || mObserver != null) return;
        mObserver = mScroll.getViewTreeObserver();
        mObserver.addOnScrollChangedListener(mScrollListener);
        mObserver.addOnGlobalLayoutListener(mLayoutListener);
    }

    private void removeObservers() {
        if (mObserver != null && mObserver.isAlive()) {
            mObserver.removeOnScrollChangedListener(mScrollListener);
            mObserver.removeOnGlobalLayoutListener(mLayoutListener);
        }
        mObserver = null;
    }
}
