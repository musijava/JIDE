package com.jide.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.HorizontalScrollView;

public final class TabStripScrollView extends HorizontalScrollView {
    private static final int INVALID_POINTER = -1;
    public interface Listener {
        void onTouchStarted();
        void onReturnToSelection();
    }
    private final TabScrollReturn returnState = new TabScrollReturn();
    private final TabEdgePull edgePull = new TabEdgePull();
    private final int touchSlop;
    private float downX, downY, lastX;
    private boolean dragging;
    private boolean edgeGestureEnabled, handlingTouchMove, tabEntryScroll;
    private int activePointerId = INVALID_POINTER;
    private int lastViewportWidth = -1, lastContentWidth = -1, lastTabCount = -1;
    private ValueAnimator bounceAnimation;
    private View pulledContent;
    private Listener listener;
    private Runnable menuResume;
    private Runnable tabListResume;
    private boolean tabListReturnHeld;
    private long tabListGeneration;
    private final Runnable returnToSelection = new Runnable() {
        @Override public void run() {
            if (returnState.isMenuSuspended()) return;
            if (!isShown() || (!hasWindowFocus() && !tabListReturnHeld)) { cancelReturn(); return; }
            if (returnState.takeReturn(SystemClock.uptimeMillis())) {
                if (listener != null) listener.onReturnToSelection();
            } else scheduleReturn();
        }
    };
    public TabStripScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setHorizontalFadingEdgeEnabled(true);
        setFadingEdgeLength(Math.round(24f * getResources().getDisplayMetrics().density));
        setOverScrollMode(OVER_SCROLL_NEVER);
    }
    public void setListener(Listener value) { listener = value; }
    /**
     * 标签列表持有焦点但仍让标签条可见；此时保留它既有的截止时间。
     * The tab list owns focus but leaves the strip visible; retain its existing deadline.
     */
    public long keepReturnForTabList() {
        clearMenuResume();
        clearTabListReturn();
        returnState.continueForTabList(SystemClock.uptimeMillis());
        tabListReturnHeld = true;
        resetGesture();
        scheduleReturn();
        return tabListGeneration;
    }
    public boolean isReturnKeptForTabList() { return tabListReturnHeld; }
    /**
     * 把这个焦点例外一直保留到列表所在窗口真正恢复 Activity 焦点为止。
     * Keep the focus exception until the list's window has actually restored Activity focus.
     */
    public void finishReturnAfterTabList(final long token) {
        if (!tabListReturnHeld || token != tabListGeneration) return;
        if (tabListResume != null) removeCallbacks(tabListResume);
        tabListResume = new Runnable() {
            @Override public void run() {
                if (tabListResume != this || !tabListReturnHeld || token != tabListGeneration) return;
                if (!isShown()) { cancelReturn(); return; }
                if (!hasWindowFocus()) return;
                clearTabListReturn();
                scheduleReturn();
            }
        };
        post(tabListResume);
    }
    private void clearTabListReturn() {
        if (tabListResume != null) removeCallbacks(tabListResume);
        tabListResume = null;
        tabListReturnHeld = false;
        tabListGeneration++;
    }
    /**
     * 在打开可获焦点的标签菜单之前调用，此时手动返回仍然存在。
     * Call before opening a focusable tab menu, while the manual return still exists.
     */
    public long suspendReturnForMenu() {
        clearTabListReturn();
        clearMenuResume();
        removeCallbacks(returnToSelection);
        resetGesture();
        fling(0);
        return returnState.suspendForMenu();
    }
    public boolean isReturnSuspendedForMenu() { return returnState.isMenuSuspended(); }
    /**
     * 在菜单动作完成之后执行；焦点恢复可能要到之后的某一帧才到达。
     * Run after the menu action completes; focus restoration may arrive on a later frame.
     */
    public void resumeReturnAfterMenu(final long token) {
        resumeReturnAfterMenu(token, null);
    }
    public void resumeReturnAfterMenu(final long token, final Runnable afterDismiss) {
        if (!returnState.isMenuSuspended(token)) return;
        clearMenuResume();
        menuResume = new Runnable() {
            @Override public void run() {
                if (menuResume != this || !returnState.isMenuSuspended(token)) return;
                if (!isShown()) { cancelReturn(); return; }
                if (!hasWindowFocus()) return;
                menuResume = null;
                returnState.resumeAfterMenu(token, SystemClock.uptimeMillis());
                if (afterDismiss != null) afterDismiss.run();
                scheduleReturn();
            }
        };
        post(menuResume);
    }
    private void clearMenuResume() {
        if (menuResume != null) removeCallbacks(menuResume);
        menuResume = null;
    }
    public void cancelReturn() {
        clearTabListReturn();
        clearMenuResume();
        returnState.cancel();
        removeCallbacks(returnToSelection);
        edgeGestureEnabled = false;
        resetEdgePull();
    }
    /**
     * 跟随不断变化的标签视口，同时不重新计算已有的手动返回截止时间。
     * Follow a changing tab viewport without renewing an existing manual-return deadline.
     */
    public void scrollForTabEntry(int x) {
        boolean previous = tabEntryScroll;
        tabEntryScroll = true;
        try {
            scrollTo(x, 0);
        } finally {
            tabEntryScroll = previous;
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) {
            resetEdgePull();
            removeCallbacks(returnToSelection);
            returnState.touchStarted();
            activePointerId = event.getPointerId(0);
            downX = event.getX(); downY = event.getY(); lastX = downX;
            dragging = false;
            edgeGestureEnabled = true;
            if (listener != null) listener.onTouchStarted();
        } else if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            edgeGestureEnabled = false;
            resetEdgePull();
            int index = event.getActionIndex();
            if (action == MotionEvent.ACTION_POINTER_DOWN)
                activePointerId = event.getPointerId(index);
            else if (event.getPointerId(index) == activePointerId)
                activePointerId = event.getPointerCount() > 1
                        ? event.getPointerId(index == 0 ? 1 : 0) : INVALID_POINTER;
            int active = event.findPointerIndex(activePointerId);
            if (active >= 0) {
                lastX = event.getX(active);
                if (!dragging) { downX = lastX; downY = event.getY(active); }
            }
        }
        int pointer = event.findPointerIndex(activePointerId);
        boolean wasDragging = dragging;
        if (action == MotionEvent.ACTION_MOVE && pointer >= 0) {
            float dx = Math.abs(event.getX(pointer) - downX), dy = Math.abs(event.getY(pointer) - downY);
            if (dx > touchSlop && dx > dy) dragging = true;
            if (dragging) returnState.dragged(now);
        }
        int beforeScroll = getScrollX();
        handlingTouchMove = action == MotionEvent.ACTION_MOVE;
        boolean handled;
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && edgePull.isPulled()) {
            // 拉伸的边缘在视觉上回弹；不能同时再触发原生的 fling。
            // A stretched edge returns visually; it must not also launch the native fling.
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            handled = super.dispatchTouchEvent(cancel);
            cancel.recycle();
        } else handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_MOVE && pointer >= 0) {
            if (dragging && edgeGestureEnabled && hasTabs()) {
                float travel = event.getX(pointer) - downX;
                float fingerDelta = wasDragging ? event.getX(pointer) - lastX
                        : travel - Math.copySign(touchSlop, travel);
                edgePull.moved(fingerDelta, beforeScroll, getScrollX(), scrollRange());
                if (edgePull.overridesScroll()) scrollTo(edgePull.scrollX(), getScrollY());
                setEdgeOffset(edgePull.offset(pullLimit()));
            }
            lastX = event.getX(pointer);
        }
        handlingTouchMove = false;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            returnState.touchEnded(now);
            boolean pulled = edgePull.isPulled();
            handled |= dragging;
            dragging = false;
            activePointerId = INVALID_POINTER;
            edgeGestureEnabled = false;
            if (pulled) bounceBack(); else scheduleReturn();
        }
        return handled || dragging;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        boolean intercepted = super.onInterceptTouchEvent(event);
        // 行放得下时原生拦截可能拒绝；仍要取消标签的按下/点击状态。
        // Native interception may decline when the row fits. Still cancel a tab's pressed/click state.
        return intercepted || dragging;
    }
    @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        // 框架构造函数可能在初始化之前就派发事件。
        // Framework constructor may dispatch before initialization.
        if (returnState == null) return;
        if (tabEntryScroll) return;
        if (!handlingTouchMove && (edgePull.isPulled() || bounceAnimation != null)) {
            edgeGestureEnabled = false;
            resetEdgePull();
        }
        returnState.scrolled(SystemClock.uptimeMillis());
        scheduleReturn();
    }
    private void scheduleReturn() {
        removeCallbacks(returnToSelection);
        if (bounceAnimation != null || edgePull.isPulled()) return;
        long delay = returnState.remainingDelay(SystemClock.uptimeMillis());
        if (delay >= 0L) postDelayed(returnToSelection, delay);
    }
    private boolean hasTabs() {
        return getChildCount() > 0 && getChildAt(0) instanceof ViewGroup
                && ((ViewGroup) getChildAt(0)).getChildCount() > 0;
    }
    private int scrollRange() {
        if (getChildCount() == 0) return 0;
        View child = getChildAt(0);
        long content = child.getWidth();
        long viewport = Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight());
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, content - viewport));
    }
    private float pullLimit() {
        return Math.min(72f * getResources().getDisplayMetrics().density,
                Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight()) * 0.25f);
    }
    private void setEdgeOffset(float offset) {
        View child = getChildCount() == 0 ? null : getChildAt(0);
        if (pulledContent != null && pulledContent != child) pulledContent.setTranslationX(0f);
        pulledContent = child;
        if (child != null) child.setTranslationX(offset);
        invalidate();
    }
    private void resetEdgePull() {
        ValueAnimator animation = bounceAnimation;
        bounceAnimation = null;
        if (animation != null) animation.cancel();
        if (edgePull != null) edgePull.reset();
        if (pulledContent != null) pulledContent.setTranslationX(0f);
        pulledContent = null;
        invalidate();
    }
    private void bounceBack() {
        removeCallbacks(returnToSelection);
        final ValueAnimator animation = ValueAnimator.ofFloat(edgePull.offset(pullLimit()), 0f);
        bounceAnimation = animation;
        animation.setDuration(180L);
        animation.setInterpolator(new DecelerateInterpolator(1.5f));
        animation.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator value) {
                if (bounceAnimation != animation) return;
                setEdgeOffset((Float) value.getAnimatedValue());
            }
        });
        animation.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator ended) {
                if (bounceAnimation != animation) return;
                bounceAnimation = null;
                edgePull.reset();
                setEdgeOffset(0f);
                returnState.scrolled(SystemClock.uptimeMillis());
                scheduleReturn();
            }
        });
        animation.start();
    }
    private void cancelGestureAndReturn() {
        cancelReturn();
        resetGesture();
    }
    private void resetGesture() {
        edgeGestureEnabled = false;
        resetEdgePull();
        activePointerId = INVALID_POINTER;
        dragging = false;
        handlingTouchMove = false;
    }
    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        boolean previous = tabEntryScroll;
        tabEntryScroll = true;
        try {
            // 原生视口钳制只是几何布局，不是又一次手动滚动。
            // Native viewport clamping is geometry, not another manual-scroll motion.
            super.onLayout(changed, left, top, right, bottom);
        } finally {
            tabEntryScroll = previous;
        }
        int contentWidth = getChildCount() == 0 ? 0 : getChildAt(0).getWidth();
        int tabs = hasTabs() ? ((ViewGroup) getChildAt(0)).getChildCount() : 0;
        if (lastViewportWidth >= 0 && (lastViewportWidth != getWidth()
                || lastContentWidth != contentWidth || lastTabCount != tabs)) {
            edgeGestureEnabled = false;
            resetEdgePull();
            scheduleReturn();
        }
        lastViewportWidth = getWidth();
        lastContentWidth = contentWidth;
        lastTabCount = tabs;
    }
    @Override protected float getLeftFadingEdgeStrength() {
        return getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? trailingFadeStrength(true) : 0f;
    }
    @Override protected float getRightFadingEdgeStrength() {
        return getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 0f : trailingFadeStrength(false);
    }
    private float trailingFadeStrength(boolean rtl) {
        if (getChildCount() == 0 || !(getChildAt(0) instanceof ViewGroup)) return 0f;
        ViewGroup row = (ViewGroup) getChildAt(0);
        int edge = rtl ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        boolean found = false;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            found = true;
            edge = rtl ? Math.min(edge, child.getLeft()) : Math.max(edge, child.getRight());
        }
        if (!found) return 0f;
        return TabScrollGeometry.trailingFadeStrength(row.getLeft() + edge + Math.round(row.getTranslationX()),
                getScrollX() + getPaddingLeft(), getScrollX() + getWidth() - getPaddingRight(),
                getHorizontalFadingEdgeLength(), rtl);
    }
    @Override protected void onDetachedFromWindow() {
        cancelGestureAndReturn();
        super.onDetachedFromWindow();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (returnState != null && visibility != VISIBLE) cancelGestureAndReturn();
    }
    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (returnState != null && visibility != VISIBLE) cancelGestureAndReturn();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (returnState == null) return;
        if (!focused) {
            if (returnState.isMenuSuspended()) {
                removeCallbacks(returnToSelection);
                resetGesture();
            } else if (tabListReturnHeld) {
                resetGesture();
                scheduleReturn();
            } else cancelGestureAndReturn();
        } else {
            if (menuResume != null) {
                removeCallbacks(menuResume);
                post(menuResume);
            }
            if (tabListResume != null) {
                removeCallbacks(tabListResume);
                post(tabListResume);
            }
        }
    }
}
