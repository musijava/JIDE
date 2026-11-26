package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.Layout;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import com.jide.app.editor.SelectionHandleRenderer;
import com.jide.app.util.EdgeAutoScroll;

public final class ConsoleSelectionHandles extends View {
    private final SelectionHandleRenderer renderer;
    private final Rect viewport = new Rect(), visible = new Rect();
    private final RectF leadingBounds = new RectF(), trailingBounds = new RectF();
    private final ConsoleSelectionModel selection = new ConsoleSelectionModel();
    private final int[] location = new int[2], textLocation = new int[2];
    private ConsoleEditText text;
    private ScrollView vertical;
    private HorizontalScrollView horizontal;
    private Runnable onDragFinished;
    private float pointerX, pointerY, leadingX, leadingY, trailingX, trailingY, caretTop;
    private float grabX, grabY, downX, downY;
    private boolean moved, caretDrag, inputEnabled, anchorAtEnd, caretOn = true;
    private int inputBoundary, caretColor, handleColor;
    private final EdgeAutoScroll.Session scrolling = new EdgeAutoScroll.Session();
    private final Runnable blink = new Runnable() {
        @Override public void run() {
            caretOn = !caretOn; invalidate();
            if (inputEnabled && isAttachedToWindow() && hasWindowFocus()) postDelayed(this, 500);
        }
    };
    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!selection.dragging() || text == null) return;
            if (!isShown() || !hasWindowFocus() || !updateViewport()) { cancelDrag(); return; }
            if (!moved) { postOnAnimation(this); return; }
            scrolling.advance(viewport.left, viewport.top, viewport.right, viewport.bottom,
                    dp(36), dp(20), dp(20), android.os.SystemClock.uptimeMillis());
            int dx = scrolling.dx(), dy = scrolling.dy();
            if (dx != 0) horizontal.scrollBy(dx, 0);
            if (dy != 0) vertical.scrollBy(0, dy);
            updateSelection(); invalidate(); postOnAnimation(this);
        }
    };
    public ConsoleSelectionHandles(Context context, AttributeSet attributes) {
        super(context, attributes); renderer = new SelectionHandleRenderer(context);
    }
    public void attach(ConsoleEditText value, ScrollView scroll, HorizontalScrollView hscroll,
            Runnable finished) {
        if (text != value) {
            // 为右侧的水滴及其扩大的抓取区留出完整空间。
            // 横向滚动到最大时，手指仍须能触到最后的插入点。
            // Reserve the complete right drop and its expanded grab area.
            // At maximum horizontal scroll a finger must still reach the final insertion point.
            renderer.selectionBounds(0, 0, false, trailingBounds);
            float rightDrop = trailingBounds.right;
            renderer.caretBounds(0, 0, trailingBounds);
            // 把右侧水滴的抓取区放在叠加滚动条的 20dp 通道之外。
            // Keep the right drop's grab area outside the overlaid scrollbar's 20dp lane.
            int rightSpace = (int) Math.ceil(Math.max(rightDrop, trailingBounds.right)) + dp(20) + dp(8) + 1;
            value.setPadding(value.getPaddingLeft(), value.getPaddingTop(),
                    Math.max(value.getPaddingRight(), rightSpace), value.getPaddingBottom() + dp(24));
        }
        text = value; vertical = scroll; horizontal = hscroll; onDragFinished = finished;
        text.setCursorVisible(false);
    }
    public boolean isDragging() { return selection.dragging(); }
    public void setColors(int caret, int handle) { caretColor = caret; handleColor = handle; invalidate(); }
    public void setInputState(boolean enabled, int boundary) {
        inputBoundary = boundary;
        if (inputEnabled != enabled) {
            inputEnabled = enabled; caretOn = true; removeCallbacks(blink);
            if (enabled && isAttachedToWindow() && hasWindowFocus()) postDelayed(blink, 500);
            if (!enabled && caretDrag) cancelDrag();
            invalidate();
        }
    }
    public void resetActionAnchor() { anchorAtEnd = false; }
    public int actionAnchorOffset() {
        int a = text.getSelectionStart(), b = text.getSelectionEnd();
        return anchorAtEnd ? Math.max(a, b) : Math.min(a, b);
    }
    public void rebase(int start, int removed, int inserted) { selection.rebase(start, removed, inserted); }
    public void cancelDrag() {
        selection.end(); scrolling.cancel(); removeCallbacks(frame); caretDrag = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        invalidate();
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private boolean updateViewport() {
        if (vertical == null || !vertical.getLocalVisibleRect(viewport)
                || !getLocalVisibleRect(visible)) return false;
        // 让视口、Layout 坐标点与 MotionEvent 都使用本浮层的坐标系。
        // 在移动或缩放的自由窗口里，根可见矩形与原始屏幕点并不一致。
        // Keep the viewport, Layout points and MotionEvent in this overlay's coordinates.
        // Root-visible rectangles and raw screen points differ in a moved/scaled freeform window.
        getLocationInWindow(location);
        vertical.getLocationInWindow(textLocation);
        viewport.offset(textLocation[0] - location[0] - vertical.getScrollX(),
                textLocation[1] - location[1] - vertical.getScrollY());
        visible.offset(-getScrollX(), -getScrollY());
        return viewport.intersect(visible) && !viewport.isEmpty();
    }
    private void position(int offset, boolean leading, boolean caret) {
        Layout layout = text.getLayout(); if (layout == null) return;
        text.getLocationInWindow(textLocation);
        int safe = Math.max(0, Math.min(text.length(), offset));
        int line = layout.getLineForOffset(safe);
        float x = textLocation[0] - location[0] + text.getTotalPaddingLeft()
                - text.getScrollX() + layout.getPrimaryHorizontal(safe);
        float originY = textLocation[1] - location[1] + text.getTotalPaddingTop() - text.getScrollY();
        float bottom = originY + layout.getLineBottom(line) - (caret ? 2 : 0);
        if (leading) { leadingX = x; leadingY = bottom; } else { trailingX = x; trailingY = bottom; }
        if (caret) {
            caretTop = originY + layout.getLineTop(line);
            renderer.caretBounds(x, bottom, trailingBounds);
        } else renderer.selectionBounds(x, bottom, leading, leading ? leadingBounds : trailingBounds);
    }
    private boolean intersects(RectF bounds) {
        return bounds.right >= viewport.left && bounds.left <= viewport.right
                && bounds.bottom >= viewport.top && bounds.top <= viewport.bottom;
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (text == null || text.getLayout() == null || text.getSelectionStart() < 0 || !updateViewport()) return;
        boolean selected = text.getSelectionStart() != text.getSelectionEnd();
        if (!selected && (!inputEnabled || !text.isFocused() || !hasWindowFocus())) return;
        canvas.save(); canvas.clipRect(viewport);
        if (selected) {
            position(Math.min(text.getSelectionStart(), text.getSelectionEnd()), true, false);
            position(Math.max(text.getSelectionStart(), text.getSelectionEnd()), false, false);
            if (intersects(leadingBounds)) renderer.drawSelectionHandle(canvas, leadingX, leadingY, true, handleColor);
            if (intersects(trailingBounds)) renderer.drawSelectionHandle(canvas, trailingX, trailingY, false, handleColor);
        } else {
            position(text.getSelectionEnd(), false, true);
            if (caretOn || isDragging()) renderer.drawCaret(canvas, trailingX, caretTop + 2,
                    trailingY, Math.max(1, Math.round(text.getTextSize() / 12f)), caretColor);
            if (intersects(trailingBounds)) renderer.drawCaretHandle(canvas, trailingX, trailingY, handleColor);
        }
        canvas.restore();
    }
    private boolean hits(float x, float y, RectF bounds) {
        int hit = dp(8);
        return intersects(bounds) && x >= bounds.left - hit && x <= bounds.right + hit
                && y >= bounds.top - hit && y <= bounds.bottom + hit;
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (text == null || text.getLayout() == null) return false;
        pointerX = event.getX(); pointerY = event.getY();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (text.getSelectionStart() < 0 || !updateViewport()) return false;
            caretDrag = text.getSelectionStart() == text.getSelectionEnd();
            boolean leading = false;
            if (caretDrag) {
                if (!inputEnabled || !text.isFocused()) return false;
                position(text.getSelectionEnd(), false, true);
                if (!hits(pointerX, pointerY, trailingBounds)) { caretDrag = false; return false; }
            } else {
                position(Math.min(text.getSelectionStart(), text.getSelectionEnd()), true, false);
                position(Math.max(text.getSelectionStart(), text.getSelectionEnd()), false, false);
                leading = hits(pointerX, pointerY, leadingBounds);
                boolean trailing = hits(pointerX, pointerY, trailingBounds);
                if (!leading && !trailing) return false;
                if (leading && trailing) leading = Math.abs(pointerX - leadingX) + Math.abs(pointerY - leadingY)
                        <= Math.abs(pointerX - trailingX) + Math.abs(pointerY - trailingY);
            }
            selection.begin(text.getSelectionStart(), text.getSelectionEnd(), leading);
            // 保持抓取点相对插入边界，而不是相对水滴中心。
            // Preserve the grab relative to the insertion boundary, not the drop's centre.
            grabX = pointerX - (leading ? leadingX : trailingX);
            grabY = pointerY - (leading ? leadingY : trailingY);
            downX = pointerX; downY = pointerY; moved = false; caretOn = true;
            scrolling.update(pointerX, pointerY, android.os.SystemClock.uptimeMillis());
            getParent().requestDisallowInterceptTouchEvent(true);
            // 拖动期间收起操作栏。
            // Dismiss actions while dragging.
            if (onDragFinished != null) onDragFinished.run();
            removeCallbacks(frame); postOnAnimation(frame); return true;
        }
        if (!selection.dragging()) return false;
        if (action == MotionEvent.ACTION_MOVE) {
            int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if (Math.abs(pointerX - downX) > slop || Math.abs(pointerY - downY) > slop) moved = true;
            scrolling.update(pointerX, pointerY, android.os.SystemClock.uptimeMillis());
            if (moved) updateSelection(); invalidate(); return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (action == MotionEvent.ACTION_UP && moved) updateSelection();
            cancelDrag();
            if (onDragFinished != null) onDragFinished.run(); return true;
        }
        return true;
    }
    private void updateSelection() {
        if (!selection.dragging() || text.getLayout() == null) return;
        if (!updateViewport()) { cancelDrag(); return; }
        text.getLocationInWindow(textLocation);
        float x = Math.max(viewport.left, Math.min(viewport.right - 1, pointerX - grabX));
        float y = Math.max(viewport.top, Math.min(viewport.bottom - 1, pointerY - grabY - 1));
        // TextView.getOffsetForPosition 会把 x 夹在自身右内边距之内。
        // 改用 Layout 的插入边界，并使用与绘制手柄相同的原点。
        // TextView.getOffsetForPosition clamps x inside its own right padding. Use the
        // Layout's insertion boundaries, with the same origin used to draw the handles.
        Layout layout = text.getLayout();
        int line = layout.getLineForVertical((int) (y - textLocation[1] + location[1]
                - text.getTotalPaddingTop() + text.getScrollY()));
        int offset = layout.getOffsetForHorizontal(line, x - textLocation[0] + location[0]
                - text.getTotalPaddingLeft() + text.getScrollX());
        int lineStart = layout.getLineStart(line), lineEnd = layout.getLineEnd(line);
        if (lineEnd > lineStart && text.getText().charAt(lineEnd - 1) == '\n') --lineEnd;
        offset = Math.max(lineStart, Math.min(lineEnd, offset));
        if (caretDrag) offset = Math.max(Math.min(text.length(), inputBoundary), offset);
        selection.move(offset, text.getText());
        if (caretDrag) text.setSelection(selection.movingOffset());
        else {
            anchorAtEnd = selection.movingOffset() == selection.endOffset();
            text.setSelection(selection.start(), selection.endOffset());
        }
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); if (inputEnabled) { removeCallbacks(blink); postDelayed(blink, 500); }
    }
    @Override protected void onDetachedFromWindow() { cancelDrag(); removeCallbacks(blink); super.onDetachedFromWindow(); }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus); removeCallbacks(blink);
        if (!focus) cancelDrag(); else if (inputEnabled) { caretOn = true; postDelayed(blink, 500); }
        if (onDragFinished != null) onDragFinished.run();
    }
}
