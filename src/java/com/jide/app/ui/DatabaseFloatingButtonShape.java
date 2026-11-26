package com.jide.app.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class DatabaseFloatingButtonShape extends Drawable {
    private static final float CORNER_CONTROL = .44771525f;

    private final float density;
    private final int fillColor, borderColor;
    private final boolean mask;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Paint[] shadows={new Paint(Paint.ANTI_ALIAS_FLAG),new Paint(Paint.ANTI_ALIAS_FLAG),new Paint(Paint.ANTI_ALIAS_FLAG)};
    private static final int[] SHADOW_ALPHA={10,14,22};
    private float leftAttachment, rightAttachment, bodyImageShift, tabProgress, tabRadius;
    private int alpha = 255;

    DatabaseFloatingButtonShape(float density, int fillColor, int borderColor, boolean mask) {
        this.density = Float.isNaN(density) || Float.isInfinite(density) || density <= 0f
                ? 1f : density;
        this.fillColor = mask ? Color.WHITE : fillColor;
        this.borderColor = borderColor;
        this.mask = mask;
        fill.setStyle(Paint.Style.FILL);
        border.setStyle(Paint.Style.STROKE);
        for(Paint shadow:shadows)shadow.setStyle(Paint.Style.STROKE);
        updateColors();
    }

    void setAttachment(float left, float right) {
        setAttachment(left,right,0f);
    }

    void setAttachment(float left, float right, float imageShift) {
        left = unit(left);
        right = unit(right);
        imageShift = Float.isNaN(imageShift) ? 0f : Math.max(-1f, Math.min(1f, imageShift));
        if (leftAttachment == left && rightAttachment == right && bodyImageShift == imageShift) return;
        leftAttachment = left;
        rightAttachment = right;
        bodyImageShift = imageShift;
        rebuildPath(getBounds());
        invalidateSelf();
    }

    /**
     * 停靠页签入口使用透明表面与圆形按下遮罩。
     * A docked tab entry has a transparent surface and a circular pressed mask.
     */
    void setTabProgress(float progress, float radius) {
        progress = unit(progress);
        radius = Float.isNaN(radius) || Float.isInfinite(radius) ? 0f : Math.max(0f, radius);
        if (tabProgress == progress && tabRadius == radius) return;
        tabProgress = progress;
        tabRadius = radius;
        updateColors();
        rebuildPath(getBounds());
        invalidateSelf();
    }

    @Override protected void onBoundsChange(Rect bounds) {
        rebuildPath(bounds);
    }

    private void rebuildPath(Rect bounds) {
        path.reset();
        float width = bounds.width(), height = bounds.height();
        if (width <= 0f || height <= 0f) return;
        float inset = Math.min(.5f * density, Math.min(width, height) * .5f);
        float verticalSpace = Math.min(4f * density, Math.max(0f, height * .5f - inset));
        float shadowSpace=Math.min(3.5f*density,Math.max(inset,width*.125f));
        float left = bounds.left + shadowSpace * (1f - leftAttachment);
        float right = bounds.right - shadowSpace * (1f - rightAttachment);
        // 主体图标向贴边方向移动。把对侧轮廓一起带过去，
        // 这样该位移不会变成可见的额外内边距。
        // The body icon moves toward the wall. Bring the opposite outline along
        // with it so that movement does not become extra visible inner padding.
        float trim = Math.min(4f * density, Math.max(0f, (right - left) * .5f));
        left += trim * Math.max(0f, bodyImageShift);
        right -= trim * Math.max(0f, -bodyImageShift);
        float top = bounds.top + inset + verticalSpace;
        float bottom = bounds.bottom - inset - verticalSpace;
        float radius = Math.min(8f * density,
                Math.max(0f, Math.min((right - left) * .5f, (bottom - top) * .5f)));
        float control = radius * CORNER_CONTROL;
        float leftTop = mix(top + radius, bounds.top, leftAttachment);
        float leftBottom = mix(bottom - radius, bounds.bottom, leftAttachment);
        float rightTop = mix(top + radius, bounds.top, rightAttachment);
        float rightBottom = mix(bottom - radius, bounds.bottom, rightAttachment);
        if (mask && tabProgress > 0f) {
            float centerX = (bounds.left + bounds.right) * .5f;
            float centerY = (bounds.top + bounds.bottom) * .5f;
            float circleRadius = Math.min(tabRadius, Math.min(width, height) * .5f);
            left = mix(left, centerX - circleRadius, tabProgress);
            right = mix(right, centerX + circleRadius, tabProgress);
            top = mix(top, centerY - circleRadius, tabProgress);
            bottom = mix(bottom, centerY + circleRadius, tabProgress);
            radius = mix(radius, circleRadius, tabProgress);
            control = radius * CORNER_CONTROL;
            leftTop = mix(leftTop, centerY, tabProgress);
            leftBottom = mix(leftBottom, centerY, tabProgress);
            rightTop = mix(rightTop, centerY, tabProgress);
            rightBottom = mix(rightBottom, centerY, tabProgress);
        }

        // 带符号的角高度把凸角变成凹形外扩，同时不移动它的水平切线，
        // 也不让控制点离开边界。
        // Signed corner height changes a convex corner into a concave flare without
        // moving its horizontal tangent or letting a control point leave the bounds.
        path.moveTo(left, leftTop);
        path.cubicTo(left, top + (leftTop - top) * CORNER_CONTROL,
                left + control, top, left + radius, top);
        path.lineTo(right - radius, top);
        path.cubicTo(right - control, top,
                right, top + (rightTop - top) * CORNER_CONTROL, right, rightTop);
        path.lineTo(right, rightBottom);
        path.cubicTo(right, bottom + (rightBottom - bottom) * CORNER_CONTROL,
                right - control, bottom, right - radius, bottom);
        path.lineTo(left + radius, bottom);
        path.cubicTo(left + control, bottom,
                left, bottom + (leftBottom - bottom) * CORNER_CONTROL, left, leftBottom);
        path.close();
        border.setStrokeWidth(inset * 2f);
        for(int i=0;i<shadows.length;i++)shadows[i].setStrokeWidth(Math.min(6f-2f*i,shadowSpace/density*2f)*density);
    }

    @Override public void draw(Canvas canvas) {
        // 分层描边在 API 21 起的硬件 canvas 上可用，并跟随精确的流线轮廓。
        // 填充覆盖它们内侧的一半，不需要额外的 Z 层。
        // Layered strokes work on hardware canvases back to API 21 and follow the
        // exact flowing outline. The fill covers their inward half; no extra Z layer.
        if(!mask)for(Paint shadow:shadows)canvas.drawPath(path,shadow);
        canvas.drawPath(path, fill);
        if (!mask) canvas.drawPath(path, border);
    }

    @Override public void setAlpha(int alpha) {
        this.alpha = Math.max(0, Math.min(255, alpha));
        updateColors();
        invalidateSelf();
    }

    private void updateColors() {
        int surfaceAlpha = mask ? alpha : Math.round(alpha * (1f - tabProgress));
        fill.setColor(fillColor);
        fill.setAlpha((Color.alpha(fillColor) * surfaceAlpha + 127) / 255);
        border.setColor(borderColor);
        border.setAlpha((Color.alpha(borderColor) * surfaceAlpha + 127) / 255);
        for(int i=0;i<shadows.length;i++){shadows[i].setColor(0xFF000000);shadows[i].setAlpha((SHADOW_ALPHA[i]*surfaceAlpha+127)/255);}
    }

    @Override public void setColorFilter(ColorFilter colorFilter) {
        fill.setColorFilter(colorFilter);
        border.setColorFilter(colorFilter);
        for(Paint shadow:shadows)shadow.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    private static float unit(float value) {
        return Float.isNaN(value) ? 0f : Math.max(0f, Math.min(1f, value));
    }

    private static float mix(float from, float to, float fraction) {
        return from + (to - from) * fraction;
    }
}
