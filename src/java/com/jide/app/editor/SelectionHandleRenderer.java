package com.jide.app.editor;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import com.jide.app.R;

public final class SelectionHandleRenderer {
    private final Resources resources;
    private final float density;
    private final Paint caretPaint = new Paint();
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path drop = new Path();
    private final RectF bounds = new RectF();
    private final RectF arc = new RectF();
    private Bitmap caret, start, end;

    public SelectionHandleRenderer(Context context) {
        resources = context.getResources();
        density = resources.getDisplayMetrics().density;
        bitmapPaint.setFilterBitmap(true);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(2 * density);
    }

    private Bitmap bitmap(int id) {
        try { return BitmapFactory.decodeResource(resources, id); }
        catch (Throwable unavailable) { return null; }
    }

    public Bitmap caretBitmap() {
        if (caret == null) caret = bitmap(R.drawable.draw006f);
        return caret;
    }

    public Bitmap selectionStartBitmap() {
        if (start == null) start = bitmap(R.drawable.draw006e);
        return start;
    }

    public Bitmap selectionEndBitmap() {
        if (end == null) end = bitmap(R.drawable.draw0070);
        return end;
    }

    public void drawCaret(Canvas canvas, float x, float top, float bottom, float width, int color) {
        caretPaint.setColor(color);
        canvas.drawRect(x, top, x + width, bottom, caretPaint);
    }

    public void caretBounds(float x, float caretBottom, RectF result) {
        Bitmap bitmap = caretBitmap();
        float height = 8 * density * 2.6f, width = 16 * density;
        if (bitmap != null) {
            float scale = 24 * density / bitmap.getHeight();
            width = bitmap.getWidth() * scale;
            height = bitmap.getHeight() * scale;
        }
        result.set(x - width / 2f, caretBottom + density,
                x + width / 2f, caretBottom + density + height);
    }

    public void selectionBounds(float x, float lineBottom, boolean leading, RectF result) {
        Bitmap first = selectionStartBitmap(), last = selectionEndBitmap();
        if (first == null || last == null) {
            float radius = 6 * density;
            result.set(x - radius, lineBottom - radius, x + radius, lineBottom + radius);
            return;
        }
        selectionBitmapBounds(x, lineBottom, leading ? first : last, leading, result);
    }

    private void selectionBitmapBounds(float x, float lineBottom, Bitmap bitmap,
            boolean leading, RectF result) {
        float scale = 24 * density / bitmap.getHeight();
        float width = bitmap.getWidth() * scale, height = bitmap.getHeight() * scale;
        result.set(leading ? x - width : x, lineBottom + density,
                leading ? x : x + width, lineBottom + density + height);
    }

    public void drawCaretHandle(Canvas canvas, float x, float caretBottom, int color) {
        Bitmap bitmap = caretBitmap();
        if (bitmap != null) {
            caretBounds(x, caretBottom, bounds);
            canvas.drawBitmap(bitmap, null, bounds, bitmapPaint);
            return;
        }
        float tipY = caretBottom + density, radius = 8 * density;
        float height = radius * 2.6f, bottomY = tipY + height;
        drop.reset();
        drop.moveTo(x, tipY);
        drop.cubicTo(x - radius * 0.45f, tipY + height * 0.45f,
                x - radius, tipY + height * 0.85f, x - radius, bottomY - radius);
        arc.set(x - radius, bottomY - 2 * radius, x + radius, bottomY);
        drop.arcTo(arc, 180f, 180f, false);
        drop.cubicTo(x + radius, tipY + height * 0.85f,
                x + radius * 0.45f, tipY + height * 0.45f, x, tipY);
        drop.close();
        fillPaint.setColor(color);
        canvas.drawPath(drop, fillPaint);
        outlinePaint.setColor(0x66FFFFFF);
        canvas.drawPath(drop, outlinePaint);
    }

    public void drawSelectionHandle(Canvas canvas, float x, float lineBottom,
            boolean leading, int color) {
        Bitmap first = selectionStartBitmap(), last = selectionEndBitmap();
        if (first != null && last != null)
            drawSelectionBitmap(canvas, x, lineBottom, leading ? first : last, leading);
        else drawSelectionCircle(canvas, x, lineBottom, 6 * density, color);
    }

    /**
     * 编辑器放大镜也用它，由放大镜传入已选好的端点位图。
     * Also used by the editor magnifier, which passes its already chosen endpoint bitmap.
     */
    public void drawSelectionBitmap(Canvas canvas, float x, float lineBottom,
            Bitmap bitmap, boolean leading) {
        selectionBitmapBounds(x, lineBottom, bitmap, leading, bounds);
        canvas.drawBitmap(bitmap, null, bounds, bitmapPaint);
    }

    public void drawSelectionCircle(Canvas canvas, float x, float lineBottom, float radius, int color) {
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(x, lineBottom, radius, fillPaint);
        outlinePaint.setColor(color);
        canvas.drawCircle(x, lineBottom, radius, outlinePaint);
    }
}
