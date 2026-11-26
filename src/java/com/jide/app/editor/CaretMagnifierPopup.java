package com.jide.app.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.PopupWindow;

final class CaretMagnifierPopup {
    interface Renderer { void drawSample(Canvas canvas, int width, int height, float zoom); }

    private final LensView lens;
    private final PopupWindow popup;
    private final float density;
    private final Rect viewport = new Rect();
    private final int[] screen = new int[2], window = new int[2];
    private int lastX = Integer.MIN_VALUE, lastY, lastWidth, lastHeight;

    CaretMagnifierPopup(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        lens = new LensView(context);
        popup = new PopupWindow(lens, 1, 1, false);
        popup.setBackgroundDrawable(new ColorDrawable(0));
        popup.setTouchable(false);
        popup.setOutsideTouchable(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setClippingEnabled(true);
        popup.setAnimationStyle(0);
    }

    void show(View anchor, float fingerX, float lineTop,
            int background, int border, boolean resample, Renderer renderer) {
        show(anchor, fingerX, lineTop, Integer.MIN_VALUE, background, border, resample, renderer);
    }

    void show(View anchor, float fingerX, float lineTop, int localViewportTop,
            int background, int border, boolean resample, Renderer renderer) {
        if (!anchor.isShown() || !anchor.isFocused() || !anchor.hasWindowFocus()
                || anchor.getWindowToken() == null) { dismiss(); return; }
        anchor.getWindowVisibleDisplayFrame(viewport);
        anchor.getLocationOnScreen(screen);
        anchor.getLocationInWindow(window);
        if (localViewportTop != Integer.MIN_VALUE)
            viewport.top = Math.max(viewport.top, screen[1] + localViewportTop);
        CaretMagnifierGeometry.Placement p = CaretMagnifierGeometry.aboveCaretLine(
                viewport.left, viewport.top, viewport.right, viewport.bottom,
                screen[0] + fingerX, screen[1] + lineTop,
                Math.round(172f * density), Math.round(80f * density),
                Math.round(2f * density), Math.round(16f * density));
        if (!p.visible || !lens.render(p.width, p.height, background, border, resample, renderer)) {
            dismiss(); return;
        }
        int x = p.left - (screen[0] - window[0]);
        int y = p.top - (screen[1] - window[1]);
        if (!popup.isShowing()) {
            popup.setWidth(p.width);
            popup.setHeight(p.height);
            popup.showAtLocation(anchor, Gravity.TOP | Gravity.LEFT, x, y);
        } else if (x != lastX || y != lastY || p.width != lastWidth || p.height != lastHeight) {
            popup.update(x, y, p.width, p.height);
        }
        lastX = x; lastY = y; lastWidth = p.width; lastHeight = p.height;
        lens.invalidate();
    }

    void dismiss() { popup.dismiss(); lastX = Integer.MIN_VALUE; }

    void release() { dismiss(); lens.release(); }

    private static final class LensView extends View {
        private static final float ZOOM = 1.7f;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path clip = new Path();
        private final RectF body = new RectF();
        private final float density, radius;
        private Bitmap sample;
        private Canvas sampleCanvas;

        LensView(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            radius = 9f * density;
            // 软件小 View 使 API 21 的圆角阴影与裁剪稳定，编辑器本身仍保持原有渲染。
            // A software layer keeps API 21 rounded shadows and clipping stable, while the editor keeps its own rendering.
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(Math.max(1f, density));
            fill.setShadowLayer(5f * density, 0, 2f * density, 0x66000000);
        }

        boolean render(int width, int height, int background, int border, boolean resample, Renderer renderer) {
            int inset = Math.round(8f * density);
            int sampleWidth = width - 2 * inset, sampleHeight = height - 2 * inset;
            if (sampleWidth < 1 || sampleHeight < 1) return false;
            if (sample == null || sample.getWidth() != sampleWidth || sample.getHeight() != sampleHeight) {
                release();
                sample = Bitmap.createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888);
                sampleCanvas = new Canvas(sample);
                resample = true;
            }
            body.set(inset, inset, width - inset, height - inset);
            clip.rewind();
            clip.addRoundRect(body, radius, radius, Path.Direction.CW);
            fill.setColor(background);
            frame.setColor(border);
            if (resample) {
                sampleCanvas.drawColor(background);
                int saved = sampleCanvas.save();
                renderer.drawSample(sampleCanvas, sampleWidth, sampleHeight, ZOOM);
                sampleCanvas.restoreToCount(saved);
            }
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (sample == null) return;
            canvas.drawRoundRect(body, radius, radius, fill);
            int saved = canvas.save();
            canvas.clipPath(clip);
            canvas.drawBitmap(sample, body.left, body.top, bitmapPaint);
            canvas.restoreToCount(saved);
            canvas.drawRoundRect(body, radius, radius, frame);
        }

        void release() {
            if (sample != null) sample.recycle();
            sample = null;
            sampleCanvas = null;
        }
    }
}
