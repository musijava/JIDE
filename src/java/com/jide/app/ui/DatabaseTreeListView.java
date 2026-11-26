package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;

public final class DatabaseTreeListView extends ListView {
    private final ContextMenuTouchGuard menuTouch = new ContextMenuTouchGuard(this, this::cancelMenuTouch);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private int normalColor = 0xFF818594, activeColor = 0xFF3574F0;
    private int trackColor;
    private int navigationBarInset;
    private int pointer = -1;
    private boolean ownsGesture;
    private float grab;
    private int targetPosition = -1, targetCount;
    private double targetFraction;
    private boolean targetBottom;
    private boolean fromRight, framePosted, settlingAfterRelease;
    private int gestureCount, gestureWidth, gestureHeight;
    private double gestureRows, queuedFraction = Double.NaN, lastFraction = Double.NaN;
    private final Runnable scrollFrame = new Runnable() {
        @Override public void run() { framePosted = false; flushThumbScroll(); }
    };

    public DatabaseTreeListView(Context context) { this(context, null); }
    public DatabaseTreeListView(Context context, AttributeSet attributes) {
        this(context, attributes, android.R.attr.listViewStyle);
    }
    public DatabaseTreeListView(Context context, AttributeSet attributes, int style) {
        super(context, attributes, style);
        density = getResources().getDisplayMetrics().density;
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        setFastScrollEnabled(false);
        setFastScrollAlwaysVisible(false);
        setSmoothScrollbarEnabled(true);
    }

    /**
     * 在适配器的可见行被替换或过滤之前结束滑块手势。
     * Stop a thumb gesture before the adapter's visible rows are replaced or filtered.
     */
    public void cancelScrollbarDrag() { resetDrag(); }

    /**
     * 让滑块在导航栏之上仍可操作，同时列表内容可以画在它后面。
     * Keep the thumb operable above navigation while list content can draw behind it.
     */
    public void setNavigationBarInset(int inset) {
        inset = Math.max(0, inset);
        if (navigationBarInset == inset) return;
        resetDrag();
        navigationBarInset = inset;
        invalidate();
    }

    private int scrollbarHeight() { return Math.max(0, getHeight() - navigationBarInset); }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return menuTouch.consume(event) || super.dispatchTouchEvent(event);
    }

    public void cancelTouchForMenu() { menuTouch.cancelForMenu(); }

    private void cancelMenuTouch(MotionEvent cancel) {
        resetDrag();
        super.dispatchTouchEvent(cancel);
    }

    public void setColors(int normal, int active) {
        setColors(0, normal, active);
    }

    public void setColors(int track, int normal, int active) {
        trackColor = track;
        normalColor = normal;
        activeColor = active;
        invalidate();
    }

    /**
     * 从右侧打开的面板把滚动条放在内侧(左)边缘。
     * A panel opening from the right keeps its scrollbar on its inside (left) edge.
     */
    public void setFromRight(boolean value) {
        if (fromRight == value) return;
        resetDrag();
        fromRight = value;
        invalidate();
    }

    private int pixelRange() {
        int viewport = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
        if (getWidth() <= 0 || viewport <= 0 || !(canScrollVertically(-1) || canScrollVertically(1))) return 0;
        int extent = Math.max(1, computeVerticalScrollExtent());
        return (int) Math.min(Integer.MAX_VALUE - getHeight(), Math.max(0,
                (computeVerticalScrollRange() - extent) * (double) viewport / extent));
    }

    private FileTreeScrollbarGeometry geometry() {
        int range = pixelRange(), extent = Math.max(1, computeVerticalScrollExtent());
        int viewport = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
        int offset = Math.max(0, (int) Math.min(range, computeVerticalScrollOffset() * (double) viewport / extent));
        if (!canScrollVertically(-1)) offset = 0;
        else if (!canScrollVertically(1)) offset = range;
        int height = scrollbarHeight();
        return new FileTreeScrollbarGeometry(height, height + range, offset, density, 0f);
    }

    private boolean validDrag() {
        return ownsGesture && pointer >= 0 && isEnabled() && isShown()
                && getCount() == gestureCount && getWidth() == gestureWidth && getHeight() == gestureHeight;
    }

    private void queueThumbScroll(float y) {
        FileTreeScrollbarGeometry thumb = geometry();
        float travel = Math.max(0f, thumb.trackBottom - thumb.trackTop - thumb.height);
        double fraction = travel <= 0 ? 0d : Math.max(0d, Math.min(1d, (y - grab) / travel));
        if (fraction == lastFraction && Double.isNaN(queuedFraction)) return;
        queuedFraction = fraction;
        clearThumbTarget();
        if (!framePosted) { framePosted = true; postOnAnimation(scrollFrame); }
    }

    private void flushThumbScroll() {
        if (Double.isNaN(queuedFraction)) return;
        double fraction = queuedFraction;
        queuedFraction = Double.NaN;
        if (!validDrag() || !geometry().scrollable()) { resetDrag(); return; }
        lastFraction = fraction;
        clearThumbTarget();
        double rows = fraction * gestureRows;
        targetBottom = fraction >= 1d;
        targetPosition = targetBottom ? gestureCount - 1 : Math.min(gestureCount - 1, (int) rows);
        targetFraction = targetBottom ? 0d : Math.max(0d, Math.min(1d, rows - targetPosition));
        targetCount = gestureCount;
        int childIndex = targetPosition - getFirstVisiblePosition();
        View child = childIndex < 0 || childIndex >= getChildCount() ? null : getChildAt(childIndex);
        // 近距离移动复用已量过的行并直接平移像素。只有尚未见过的行才需要布局。
        // Nearby moves reuse measured rows and move pixels directly. Only an unseen row needs layout.
        if (child != null && child.getHeight() > 0) positionThumbTarget(child);
        else setSelectionFromTop(targetPosition, 0);
    }

    private void clearThumbTarget() { targetPosition = -1; settlingAfterRelease = false; }

    private void positionThumbTarget(View child) {
        int position = targetPosition;
        int top = targetBottom ? getHeight() - getPaddingTop() - getPaddingBottom() - child.getHeight()
                : -(int) Math.round(targetFraction * child.getHeight());
        int distance = child.getTop() - getPaddingTop() - top;
        clearThumbTarget();
        if (distance == 0) return;
        // 原生 scrollListBy 每步最多移动视口高度减 1；更大的跳转改用精确落位。
        // Native scrollListBy caps each step to viewport - 1; larger jumps use exact placement.
        int limit = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom() - 1);
        if (Math.abs((long) distance) <= limit) scrollListBy(distance);
        else setSelectionFromTop(position, top);
    }

    private void finishThumbScroll() {
        if (targetPosition < 0) return;
        if ((!validDrag() && !settlingAfterRelease) || !isEnabled() || !isShown()
                || getCount() != targetCount || getWidth() != gestureWidth || getHeight() != gestureHeight) {
            clearThumbTarget();
            return;
        }
        int childIndex = targetPosition - getFirstVisiblePosition();
        if (childIndex < 0 || childIndex >= getChildCount()) return;
        View child = getChildAt(childIndex);
        if (child == null || child.getHeight() <= 0) return;
        positionThumbTarget(child);
    }

    private void resetDrag() {
        removeCallbacks(scrollFrame);
        framePosted = false;
        queuedFraction = lastFraction = Double.NaN;
        clearThumbTarget();
        boolean captured = ownsGesture || pointer >= 0;
        ownsGesture = false;
        pointer = -1;
        if (captured && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        if (captured) invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        FileTreeScrollbarGeometry thumb = geometry();
        if (!thumb.scrollable() || !isEnabled() || !isShown()) { resetDrag(); return; }
        double draggingFraction = Double.isNaN(queuedFraction) ? lastFraction : queuedFraction;
        if (pointer >= 0 && !Double.isNaN(draggingFraction)) thumb = new FileTreeScrollbarGeometry(
                scrollbarHeight(), scrollbarHeight() + thumb.range, (int) Math.round(draggingFraction * thumb.range), density, 0f);
        int saved = canvas.save();
        canvas.translate(getScrollX(), getScrollY());
        float width = Math.min(getWidth(), 6f * density);
        float left = fromRight ? 0f : getWidth() - width;
        if (trackColor != 0) {
            paint.setColor(trackColor);
            canvas.drawRect(left, thumb.trackTop, left + width, thumb.trackBottom, paint);
        }
        paint.setColor(pointer >= 0 ? activeColor : normalColor);
        canvas.drawRect(left, thumb.top, left + width, thumb.bottom, paint);
        canvas.restoreToCount(saved);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            resetDrag();
            FileTreeScrollbarGeometry thumb = geometry();
            if (isEnabled() && isShown() && event.getPointerCount() == 1 && thumb.scrollable()
                    && (fromRight ? event.getX() >= 0 && event.getX() < Math.min(getWidth(), 12f * density)
                            : FileTreeScrollbarGeometry.inScrollLane(event.getX(), getWidth(), 0, 12f * density))
                    && event.getY() >= 0 && event.getY() < scrollbarHeight()) {
                boolean onThumb = thumb.hitsThumb(event.getY(), 4f * density);
                ownsGesture = true;
                pointer = event.getPointerId(0);
                gestureCount = getCount(); gestureWidth = getWidth(); gestureHeight = getHeight();
        // 在手势期间冻结条目空间的跨度，使可变的行高不会把已变化的
        // 视口估计反馈回同一个绝对指针目标。
        // Freeze item-space extent for this gesture so variable row heights cannot feed
        // a changed viewport estimate back into the same absolute pointer target.
                gestureRows = Math.max(0d, gestureCount - Math.max(1, computeVerticalScrollExtent()) / 100d);
                grab = onThumb ? Math.max(0, Math.min(thumb.height, event.getY() - thumb.top))
                        : thumb.height / 2f;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                smoothScrollBy(0, 0);
                if (!onThumb) queueThumbScroll(event.getY());
                invalidate();
                return true;
            }
        }
        return ownsGesture || super.onInterceptTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!ownsGesture) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { resetDrag(); return true; }
        if (action == MotionEvent.ACTION_UP) {
            removeCallbacks(scrollFrame); framePosted = false;
            flushThumbScroll();
            settlingAfterRelease = targetPosition >= 0 && validDrag();
            ownsGesture = false; pointer = -1;
            queuedFraction = lastFraction = Double.NaN;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
            return true;
        }
        if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_POINTER_UP || !validDrag() || !geometry().scrollable()) {
            removeCallbacks(scrollFrame); framePosted = false; queuedFraction = Double.NaN;
            clearThumbTarget();
            pointer = -1;
        } else {
            int index = event.findPointerIndex(pointer);
            if (index < 0) {
                removeCallbacks(scrollFrame); framePosted = false; queuedFraction = Double.NaN;
                clearThumbTarget(); pointer = -1;
            } else if (action == MotionEvent.ACTION_MOVE) queueThumbScroll(event.getY(index));
        }
        invalidate();
        return true;
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!geometry().scrollable() || (ownsGesture && !validDrag())) resetDrag();
        else finishThumbScroll();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != View.VISIBLE) resetDrag();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) resetDrag();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) resetDrag();
    }

    @Override protected void onDetachedFromWindow() {
        menuTouch.reset();
        resetDrag();
        super.onDetachedFromWindow();
    }
}
