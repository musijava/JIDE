package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

public final class ConsoleScrollbars extends View {
    private static final int NONE = 0, VERTICAL = 1, HORIZONTAL = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect viewport = new Rect(), window = new Rect(), dragViewport = new Rect();
    private final int[] location = new int[2];
    private ScrollView vertical;
    private HorizontalScrollView horizontal;
    private ViewTreeObserver observer;
    private Runnable dragChanged;
    private ConsoleScrollbarGeometry verticalGeometry, horizontalGeometry;
    private int axis, pointerId = -1, normalColor = 0xff7a8087, activeColor = 0xff2675bf;
    private float grabOffset;
    private boolean ownsGesture;

    public ConsoleScrollbars(Context context, AttributeSet attributes) {
        super(context, attributes);
        setFocusable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void attach(ScrollView scroll, HorizontalScrollView hscroll, Runnable changed) {
        removeObservers(); cancelDrag();
        vertical = scroll; horizontal = hscroll; dragChanged = changed;
        if (isAttachedToWindow()) addObservers();
        invalidate();
    }

    public boolean isDragging() { return axis != NONE; }

    public void setColors(int normal, int active) {
        normalColor = normal; activeColor = active; invalidate();
    }

    public void cancelDrag() {
        boolean wasDragging = isDragging();
        axis = NONE; pointerId = -1;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        invalidate();
        if (wasDragging && dragChanged != null) dragChanged.run();
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }

    private boolean updateGeometry() {
        if (vertical == null || horizontal == null || !vertical.getGlobalVisibleRect(viewport)) return false;
        getWindowVisibleDisplayFrame(window);
        if (!viewport.intersect(window) || viewport.isEmpty()) return false;
        getLocationOnScreen(location); viewport.offset(-location[0], -location[1]);
        if (!viewport.intersect(0, 0, getWidth(), getHeight())) return false;
        int height = Math.max(0, vertical.getHeight() - vertical.getPaddingTop() - vertical.getPaddingBottom());
        int width = Math.max(0, horizontal.getWidth() - horizontal.getPaddingLeft() - horizontal.getPaddingRight());
        int contentHeight = vertical.getChildCount() == 0 ? 0 : vertical.getChildAt(0).getHeight();
        int contentWidth = horizontal.getChildCount() == 0 ? 0 : horizontal.getChildAt(0).getWidth();
        boolean verticalOverflow = contentHeight > height, horizontalOverflow = contentWidth > width;
        float inset = dp(4), corner = dp(20), density = getResources().getDisplayMetrics().density;
        verticalGeometry = new ConsoleScrollbarGeometry(height, contentHeight, vertical.getScrollY(),
                viewport.top + inset, viewport.bottom - (horizontalOverflow ? corner : inset), density);
        horizontalGeometry = new ConsoleScrollbarGeometry(width, contentWidth, horizontal.getScrollX(),
                viewport.left + inset, viewport.right - (verticalOverflow ? corner : inset), density);
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!updateGeometry()) return;
        float thickness = dp(6), inset = dp(4), radius = thickness / 2f;
        if (verticalGeometry.visible()) {
            float right = viewport.right - inset;
            paint.setColor(axis == VERTICAL ? activeColor : normalColor);
            canvas.drawRoundRect(right - thickness, verticalGeometry.thumbStart, right,
                    verticalGeometry.thumbEnd, radius, radius, paint);
        }
        if (horizontalGeometry.visible()) {
            float bottom = viewport.bottom - inset;
            paint.setColor(axis == HORIZONTAL ? activeColor : normalColor);
            canvas.drawRoundRect(horizontalGeometry.thumbStart, bottom - thickness,
                    horizontalGeometry.thumbEnd, bottom, radius, radius, paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelDrag(); ownsGesture = false;
            if (!updateGeometry()) return false;
            float x = event.getX(), y = event.getY(), lane = dp(20), expansion = dp(8);
            if (x >= Math.max(viewport.left, viewport.right - lane) && x < viewport.right
                    && verticalGeometry.hitsThumb(y, expansion)) axis = VERTICAL;
            else if (y >= Math.max(viewport.top, viewport.bottom - lane) && y < viewport.bottom
                    && horizontalGeometry.hitsThumb(x, expansion)) axis = HORIZONTAL;
            else return false;
            ownsGesture = true; pointerId = event.getPointerId(0);
            grabOffset = axis == VERTICAL ? y - verticalGeometry.thumbStart : x - horizontalGeometry.thumbStart;
            dragViewport.set(viewport);
            // 原生 DOWN 会中止惯性滑动，但从不会派发给可编辑文本或选择手柄。
            // Native DOWN aborts flings, but never dispatches to the editable text or selection handles.
            stopFling(vertical, event); stopFling(horizontal, event);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (dragChanged != null) dragChanged.run();
            invalidate(); return true;
        }
        if (!ownsGesture) return false;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            // 指针数量变化时取消；其余事件全部消费，不再把滑块转交给另一根手指。
            // Cancel on a pointer-count change; consume the rest without transferring a thumb to another finger.
            cancelDrag(); return true;
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (isDragging()) {
                int index = event.findPointerIndex(pointerId);
                if (index < 0 || !updateGeometry() || !viewport.equals(dragViewport)) cancelDrag();
                else if (axis == VERTICAL && verticalGeometry.visible()) {
                    vertical.scrollTo(vertical.getScrollX(), verticalGeometry.scrollForDrag(event.getY(index), grabOffset));
                } else if (axis == HORIZONTAL && horizontalGeometry.visible()) {
                    horizontal.scrollTo(horizontalGeometry.scrollForDrag(event.getX(index), grabOffset), horizontal.getScrollY());
                } else cancelDrag();
                invalidate();
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelDrag(); ownsGesture = false;
        }
        return true;
    }

    private void stopFling(View scroll, MotionEvent event) {
        MotionEvent down = MotionEvent.obtain(event);
        scroll.onTouchEvent(down); down.recycle();
        // 压制已有的过滚动量，使 CANCEL 无法启动一个争抢的弹簧动画。
        // Clamp an existing overscroll so CANCEL cannot start a competing spring animation.
        scroll.scrollTo(scroll.getScrollX(), scroll.getScrollY());
        MotionEvent cancel = MotionEvent.obtain(event); cancel.setAction(MotionEvent.ACTION_CANCEL);
        scroll.onTouchEvent(cancel); cancel.recycle();
    }

    private final ViewTreeObserver.OnScrollChangedListener scrollChanged =
            new ViewTreeObserver.OnScrollChangedListener() {
        @Override public void onScrollChanged() { invalidate(); }
    };
    private final ViewTreeObserver.OnGlobalLayoutListener layoutChanged =
            new ViewTreeObserver.OnGlobalLayoutListener() {
        @Override public void onGlobalLayout() {
            if (isDragging() && (!updateGeometry() || !viewport.equals(dragViewport))) cancelDrag();
            invalidate();
        }
    };

    private void addObservers() {
        if (vertical == null || observer != null) return;
        observer = vertical.getViewTreeObserver();
        observer.addOnScrollChangedListener(scrollChanged);
        observer.addOnGlobalLayoutListener(layoutChanged);
    }

    private void removeObservers() {
        if (observer != null && observer.isAlive()) {
            observer.removeOnScrollChangedListener(scrollChanged);
            observer.removeOnGlobalLayoutListener(layoutChanged);
        }
        observer = null;
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); addObservers(); }
    @Override protected void onDetachedFromWindow() {
        cancelDrag(); ownsGesture = false; removeObservers(); super.onDetachedFromWindow();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) cancelDrag();
    }
    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != View.VISIBLE && paint != null) cancelDrag();
    }
}
