package com.jide.app.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class FileDiagnosticBlockDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path fill = new Path();
    private final Path edge = new Path();
    private final RectF bounds = new RectF();
    private final int normal, pressed, border, accent;
    private final float radius, stroke, accentWidth;
    private final boolean header, last;
    private float closed;
    private int alpha = 255;

    FileDiagnosticBlockDrawable(int normal, int pressed, int border, int accent, float accentWidth,
            float radius, float stroke, boolean header, boolean last, float closed) {
        this.normal = normal;
        this.pressed = pressed;
        this.border = border;
        this.accent = accent;
        this.accentWidth = accentWidth;
        this.radius = radius;
        this.stroke = stroke;
        this.header = header;
        this.last = last;
        this.closed = closed;
    }

    void setClosedFraction(float fraction) {
        closed = Math.max(0f, Math.min(1f, fraction));
        invalidateSelf();
    }

    private void buildFill() {
        Rect r = getBounds();
        bounds.set(r.left, r.top, r.right, r.bottom);
        float top = header ? radius : 0f;
        float bottom = header ? radius * closed : last ? radius : 0f;
        fill.reset();
        fill.addRoundRect(bounds, new float[] { top, top, top, top,
                bottom, bottom, bottom, bottom }, Path.Direction.CW);
    }

    @Override public void draw(Canvas canvas) {
        buildFill();
        boolean down = false;
        for (int state : getState()) if (state == android.R.attr.state_pressed) down = true;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(down ? pressed : normal);
        paint.setAlpha(alpha);
        canvas.drawPath(fill, paint);
        // 自己裁剪强调色：部分 API 21 视图不支持凸轮廓裁剪。
        // Clip the accent ourselves: convex outline clipping is unavailable on some API 21 views.
        int accentSave = canvas.save();
        canvas.clipPath(fill);
        paint.setColor(accent);
        paint.setAlpha(alpha);
        canvas.drawRect(bounds.left, bounds.top, bounds.left + accentWidth, bounds.bottom, paint);
        canvas.restoreToCount(accentSave);
        float inset = stroke / 2f;
        float left = bounds.left + inset, right = bounds.right - inset;
        float top = bounds.top + inset, bottom = bounds.bottom - inset;
        float topRadius = header ? radius : 0f;
        float bottomRadius = header ? radius * closed : last ? radius : 0f;
        edge.reset();
        float sideBottom = bottomRadius > 0f ? bottom - bottomRadius : bounds.bottom;
        if (header) {
            // 表头负责顶边；中间的条目行没有横向分隔线。
            // The header owns the top edge. Middle rows never get horizontal item separators.
            edge.moveTo(left, sideBottom);
            edge.lineTo(left, top + topRadius);
            edge.quadTo(left, top, left + topRadius, top);
            edge.lineTo(right - topRadius, top);
            edge.quadTo(right, top, right, top + topRadius);
            edge.lineTo(right, sideBottom);
        } else {
            // 贴合行边界，让相邻的虚拟化切片连成一条连续的轮廓。
            // Touch the row boundaries so adjacent virtualized slices form one continuous outline.
            edge.moveTo(left, bounds.top);
            edge.lineTo(left, sideBottom);
            edge.moveTo(right, bounds.top);
            edge.lineTo(right, sideBottom);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setColor(border);
        paint.setAlpha(alpha);
        canvas.drawPath(edge, paint);
        // 展开的表头没有横向分隔线；只有最后一个切片才闭合整个文件。
        // Expanded headers have no horizontal separator; only the final slice closes the file.
        float bottomAlpha = header ? closed : last ? 1f : 0f;
        if (bottomAlpha > 0f) {
            edge.reset();
            edge.moveTo(right, sideBottom);
            edge.quadTo(right, bottom, right - bottomRadius, bottom);
            edge.lineTo(left + bottomRadius, bottom);
            edge.quadTo(left, bottom, left, bottom - bottomRadius);
            paint.setAlpha(Math.round(alpha * bottomAlpha));
            canvas.drawPath(edge, paint);
        }
    }

    @Override public void getOutline(Outline outline) {
        buildFill();
        if (!fill.isEmpty()) outline.setConvexPath(fill);
    }
    @Override public boolean isStateful() { return true; }
    @Override protected boolean onStateChange(int[] state) { invalidateSelf(); return true; }
    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
