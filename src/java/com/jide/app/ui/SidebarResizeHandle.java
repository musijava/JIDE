package com.jide.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import com.jide.app.R;

public final class SidebarResizeHandle extends View implements ViewTreeObserver.OnPreDrawListener {
    public interface Listener {
        int width();
        int resize(int requestedWidth);
        void finished();
        void close();
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path edgePath = new Path();
    private final int touchSlop;
    private View panel;
    private Listener listener;
    private ViewTreeObserver observer;
    private boolean rightPanel, databasePanel, dark, dragging, vertical, panelDragOwned;
    private int pointer = -1, startWidth, lastWidth;
    private float startX, startY, closingOffset, startClosingOffset;
    private View reboundPanel;
    private int reboundToken;
    private final int[] panelPosition = new int[2], rootPosition = new int[2];

    public SidebarResizeHandle(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
    }

    public void bind(View boundaryPanel, boolean fromRight, Listener resizeListener) {
        bind(boundaryPanel, fromRight, fromRight, resizeListener);
    }

    public void bind(View boundaryPanel, boolean fromRight, boolean databaseStyle, Listener resizeListener) {
        finishGesture(false);
        abandonRebound();
        panel = boundaryPanel;
        rightPanel = fromRight;
        databasePanel = databaseStyle;
        listener = resizeListener;
        invalidate();
    }

    /**
     * 保持面板的配色，同时镜像它的贴边侧与拖拽方向。
     * Keep the panel's palette while mirroring its edge and drag direction.
     */
    public void setFromRight(boolean fromRight) {
        if (rightPanel == fromRight) return;
        finishGesture(false, false, false);
        abandonRebound();
        rightPanel = fromRight;
        invalidate();
    }

    public void setDarkTheme(boolean value) {
        dark = value;
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        observer = getViewTreeObserver();
        observer.addOnPreDrawListener(this);
    }

    @Override protected void onDetachedFromWindow() {
        finishGesture(false, false, false);
        abandonRebound();
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
        observer = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != VISIBLE) {
            // Main 负责外部的隐藏动画。不要重置它们当前的位置。
            // Main owns external hide animations. Do not reset their current position.
            finishGesture(true, false, false);
            abandonRebound();
        }
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) finishGesture(true);
    }

    @Override public boolean onPreDraw() {
        if (getVisibility() == VISIBLE && panel != null && getParent() instanceof View) {
            View root = (View) getParent();
            panel.getLocationOnScreen(panelPosition);
            root.getLocationOnScreen(rootPosition);
            float x = panelPosition[0] - rootPosition[0]
                    + (rightPanel ? -getWidth() + dp(1) : panel.getWidth() - dp(1));
            float y = panelPosition[1] - rootPosition[1] + (panel.getHeight() - getHeight()) * .5f;
            if (getTranslationX() != x) setTranslationX(x);
            if (getTranslationY() != y) setTranslationY(y);
        }
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int saved = canvas.save();
        // 只绘制贴边的那一侧；对侧抽屉使用它的精确水平镜像。
        // Draw one attached edge; the opposite drawer uses its exact horizontal mirror.
        if (rightPanel) {
            canvas.translate(getWidth(), 0f);
            canvas.scale(-1f, 1f);
        }
        float radius = Math.min(dp(9), getWidth() * .5f);
        float top = (getHeight() - dp(48)) * .5f, bottom = top + dp(48);
        float right = getWidth(), control = radius * .44771525f;
        float flare = Math.max(0f, Math.min(radius, Math.min(top, getHeight() - bottom)));
        // 面向面板的圆角以竖直切线向面板内展开。
        // The panel-facing corners spread into the panel with vertical wall tangents.
        edgePath.reset();
        edgePath.moveTo(0f, top - flare);
        edgePath.cubicTo(0f, top - flare * .44771525f, control, top, radius, top);
        edgePath.lineTo(right - radius, top);
        edgePath.cubicTo(right - control, top, right, top + control, right, top + radius);
        edgePath.lineTo(right, bottom - radius);
        edgePath.cubicTo(right, bottom - control, right - control, bottom, right - radius, bottom);
        edgePath.lineTo(radius, bottom);
        edgePath.cubicTo(control, bottom, 0f, bottom + flare * .44771525f, 0f, bottom + flare);
        edgePath.close();
        paint.setStyle(Paint.Style.FILL);
        int surface = databasePanel ? (dark ? R.color.database_workspace_bg_dark : R.color.database_workspace_bg)
                : (dark ? R.color.panel_bg_dark : R.color.panel_bg);
        paint.setColor(getResources().getColor(surface));
        canvas.drawPath(edgePath, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(getResources().getColor(dragging || isPressed() ? R.color.accent
                : dark ? R.color.panel_subtitle_dark : R.color.panel_subtitle));
        paint.setStrokeWidth(dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        float middle = right * .5f, gripTop = (getHeight() - dp(16)) * .5f;
        canvas.drawLine(middle, gripTop, middle, gripTop + dp(16), paint);
        canvas.restoreToCount(saved);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (listener == null || panel == null || !isShown()) return false;
            if (pointer >= 0) finishGesture(true);
            panelDragOwned = catchRebound();
            pointer = event.getPointerId(0);
            startX = event.getRawX(); startY = event.getRawY();
            startWidth = lastWidth = listener.width();
            closingOffset = startClosingOffset = 0f;
            dragging = vertical = false;
            setPressed(true);
            invalidate();
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (pointer < 0) return false;
        if (action == MotionEvent.ACTION_MOVE) {
            int at = event.findPointerIndex(pointer);
            if (at < 0) finishGesture(true);
            else move(event, at);
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int lifted = event.getActionIndex();
            if (event.getPointerId(lifted) == pointer) {
                move(event, lifted);
                if (pointer < 0) return true;
                int next = lifted == 0 ? 1 : 0;
                if (next < event.getPointerCount()) {
                    pointer = event.getPointerId(next);
                    startX = rawX(event, next);
                    startY = rawY(event, next);
                    startWidth = lastWidth;
                    startClosingOffset = closingOffset;
                } else finishGesture(true);
            }
        } else if (action == MotionEvent.ACTION_UP) {
            int at = event.findPointerIndex(pointer);
            if (at < 0) {
                finishGesture(true);
                return true;
            }
            move(event, at);
            if (pointer < 0) return true;
            boolean clicked = !dragging && !vertical;
            finishGesture(true, true, true);
            if (clicked) performClick();
        } else if (action == MotionEvent.ACTION_CANCEL) {
            finishGesture(true);
        }
        return true;
    }

    private void move(MotionEvent event, int at) {
        float dx = rawX(event, at) - startX, dy = rawY(event, at) - startY;
        if (Float.isNaN(dx) || Float.isNaN(dy) || Float.isInfinite(dx) || Float.isInfinite(dy)) return;
        if (!dragging && !vertical && Math.max(Math.abs(dx), Math.abs(dy)) > touchSlop) {
            dragging = Math.abs(dx) >= Math.abs(dy);
            vertical = !dragging;
            if (dragging) beginPanelDrag();
            invalidate();
        }
        if (!dragging) return;
        int requested = Math.round(startWidth + (rightPanel ? -dx : dx) - startClosingOffset);
        lastWidth = listener.resize(requested);
        closingOffset = clamp((float) lastWidth - requested, 0f, Math.max(0, lastWidth));
        panel.setTranslationX((rightPanel ? 1f : -1f) * closingOffset);
        if (lastWidth > 0 && closingOffset >= lastWidth) finishGesture(true, true, false);
    }

    private void beginPanelDrag() {
        panel.animate().withEndAction(null);
        panel.animate().cancel();
        abandonRebound();
        // 重新抓住未完成的回弹时，从当前显示的位移继续。
        // Re-grabbing an unfinished return continues from its displayed translation.
        startClosingOffset = clamp((rightPanel ? 1f : -1f) * panel.getTranslationX(),
                0f, Math.max(0, startWidth));
        panelDragOwned = true;
    }

    private boolean catchRebound() {
        if (reboundPanel != panel) return false;
        panel.animate().withEndAction(null);
        panel.animate().cancel();
        abandonRebound();
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private void finishGesture(boolean notify) {
        finishGesture(notify, false, true);
    }

    private void finishGesture(boolean notify, boolean allowClose, boolean rebound) {
        boolean changed = pointer >= 0 && dragging;
        boolean close = changed && allowClose && lastWidth > 0
                && closingOffset >= Math.min(dp(48), lastWidth * .5f);
        boolean owned = panelDragOwned;
        View target = panel;
        pointer = -1;
        dragging = vertical = false;
        panelDragOwned = false;
        closingOffset = startClosingOffset = 0f;
        setPressed(false);
        invalidate();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        if (notify && changed && listener != null) listener.finished();
        if (close && listener != null) {
            abandonRebound();
            listener.close();
        } else if (owned && rebound && target != null && isShown()) startRebound(target);
    }

    private void startRebound(final View target) {
        target.animate().withEndAction(null);
        target.animate().cancel();
        final int token = ++reboundToken;
        reboundPanel = target;
        target.animate().translationX(0f).setDuration(180)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(() -> {
                    if (reboundToken == token && reboundPanel == target) reboundPanel = null;
                }).start();
    }

    private void abandonRebound() {
        reboundToken++;
        reboundPanel = null;
    }

    private static float rawX(MotionEvent event, int at) {
        return event.getX(at) + event.getRawX() - event.getX();
    }

    private static float rawY(MotionEvent event, int at) {
        return event.getY(at) + event.getRawY() - event.getY();
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private float dp(int value) { return value * getResources().getDisplayMetrics().density; }
}
