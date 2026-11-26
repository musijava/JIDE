package com.jide.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import com.jide.app.R;

public final class TabChipBackground {
    private static final float CORNER_RADIUS_DP = 8f;
    private static final float SELECTED_BORDER_WIDTH_DP = 1.25f;
    private TabChipBackground() { }
    public static void apply(View tab, boolean dark) {
        Context context = tab.getContext();
        int ripple = context.getResources().getColor(dark ? R.color.icon_ripple_dark : R.color.icon_ripple);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(CORNER_RADIUS_DP * context.getResources().getDisplayMetrics().density);
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple),
                new Surface(context, dark), mask));
    }
    private static final class Surface extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rectangle = new RectF();
        private final int normal, selected, accent;
        private final float cornerRadius, selectedStrokeWidth;
        private boolean active;
        private int alpha = 255;
        Surface(Context context, boolean dark) {
            normal = Color.TRANSPARENT;
            selected = context.getResources().getColor(dark ? R.color.ide_tab_selected_dark : R.color.ide_tab_selected);
            accent = context.getResources().getColor(dark ? R.color.ide_tab_outline_dark : R.color.ide_tab_outline);
            float density = context.getResources().getDisplayMetrics().density;
            cornerRadius = CORNER_RADIUS_DP * density;
            selectedStrokeWidth = SELECTED_BORDER_WIDTH_DP * density;
        }
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            rectangle.set(bounds);
            paint.setStyle(Paint.Style.FILL);
            int fill = active ? selected : normal;
            paint.setColor(fill);
            // Paint 的 alpha 会覆盖颜色自身的 alpha，因此需要显式合成两者。
            // Paint alpha replaces the color alpha, so combine the two explicitly.
            paint.setAlpha(Color.alpha(fill) * alpha / 255);
            canvas.drawRoundRect(rectangle, cornerRadius, cornerRadius, paint);
            if (active) {
                // 让居中的选中描边保持在填充与涟漪遮罩内部。
                // Keep the centered selected stroke inside the fill and ripple mask.
                float inset = selectedStrokeWidth * .5f;
                rectangle.inset(inset, inset);
                float borderRadius = Math.max(0f, cornerRadius - inset);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(selectedStrokeWidth);
                paint.setColor(accent);
                paint.setAlpha(alpha);
                canvas.drawRoundRect(rectangle, borderRadius, borderRadius, paint);
            }
        }
        @Override public boolean isStateful() { return true; }
        @Override protected boolean onStateChange(int[] states) {
            boolean next = false;
            for (int state : states) if (state == android.R.attr.state_selected) next = true;
            if (next == active) return false;
            active = next;
            invalidateSelf();
            return true;
        }
        @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
