package com.jide.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

public final class AnimatedTabBar extends LinearLayout {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path indicator = new Path();
    private final RectF bounds = new RectF();
    private final float lineHeight, indicatorHeight, indicatorWidth;
    private final float[] radii;
    private int selected = -1, accent, baseline;
    private float left, right, targetLeft, targetRight;
    private boolean positioned;
    private ValueAnimator animation;

    public AnimatedTabBar(Context context) { this(context, null); }
    public AnimatedTabBar(Context context, AttributeSet attrs) { this(context, attrs, 0); }
    public AnimatedTabBar(Context context, AttributeSet attrs, int style) {
        super(context, attrs, style);
        float density = getResources().getDisplayMetrics().density;
        lineHeight = density;
        indicatorHeight = 2f * density;
        indicatorWidth = 24f * density;
        radii = new float[] {indicatorHeight, indicatorHeight, indicatorHeight, indicatorHeight, 0, 0, 0, 0};
    }

    public void setSelection(int index, int accentColor, int baselineColor) {
        boolean changed = selected != index;
        selected = index;
        accent = accentColor;
        baseline = baselineColor;
        if (changed) updateIndicator(true);
        invalidate();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // 选中的粗体标题会在同一次切换中改变宽度。
        // 从当前位置改向，而不是提前结束这段移动。
        // A selected bold caption can change widths during the same switch.
        // Redirect from the current position rather than ending that movement early.
        updateIndicator(true);
    }

    private void updateIndicator(boolean animate) {
        if (selected < 0 || selected >= getChildCount()) return;
        View tab = getChildAt(selected);
        if (tab.getWidth() <= 0 || getWidth() <= 0) return;
        float center = (tab.getLeft() + tab.getRight()) / 2f;
        float nextLeft = center - indicatorWidth / 2f, nextRight = center + indicatorWidth / 2f;
        if (positioned && targetLeft == nextLeft && targetRight == nextRight) return;
        if (animation != null) { animation.cancel(); animation = null; }
        targetLeft = nextLeft;
        targetRight = nextRight;
        if (!positioned || !animate || !isShown()) {
            left = targetLeft;
            right = targetRight;
            positioned = true;
            invalidate();
            return;
        }
        final float startLeft = left, startRight = right;
        final float endLeft = targetLeft, endRight = targetRight;
        animation = ValueAnimator.ofFloat(0f, 1f);
        animation.setDuration(180);
        animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(value -> {
            float fraction = (Float) value.getAnimatedValue();
            left = startLeft + (endLeft - startLeft) * fraction;
            right = startRight + (endRight - startRight) * fraction;
            invalidate();
        });
        animation.start();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        float bottom = getHeight();
        paint.setColor(baseline);
        canvas.drawRect(0, bottom - lineHeight, getWidth(), bottom, paint);
        if (!positioned) return;
        paint.setColor(accent);
        bounds.set(left, bottom - indicatorHeight, right, bottom);
        indicator.reset();
        indicator.addRoundRect(bounds, radii, Path.Direction.CW);
        canvas.drawPath(indicator, paint);
    }

    @Override protected void onDetachedFromWindow() {
        if (animation != null) { animation.cancel(); animation = null; }
        positioned = false;
        super.onDetachedFromWindow();
    }
}
