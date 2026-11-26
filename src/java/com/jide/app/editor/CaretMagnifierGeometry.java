package com.jide.app.editor;

public final class CaretMagnifierGeometry {
    private CaretMagnifierGeometry() { }

    public static final class Placement {
        public final int left, top, width, height;
        public final boolean visible;
        private Placement(int left, int top, int width, int height, boolean visible) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
            this.visible = visible;
        }
    }

    public static Placement above(int viewportLeft, int viewportTop,
            int viewportRight, int viewportBottom, float sourceX, float lineTop,
            float fingerY, int naturalWidth, int naturalHeight, int margin, int gap) {
        int width = Math.max(0, Math.min(naturalWidth,
                viewportRight - viewportLeft - 2 * margin));
        int height = Math.max(0, Math.min(naturalHeight,
                viewportBottom - viewportTop - 2 * margin));
        int minX = viewportLeft + margin, minY = viewportTop + margin;
        int left = Math.max(minX, Math.min(Math.round(sourceX - width / 2f),
                viewportRight - margin - width));
        int top = Math.round(Math.min(lineTop, fingerY) - gap - height);
        top = Math.max(minY, Math.min(top, viewportBottom - margin - height));
        return new Placement(left, top, width, height, width > 0 && height > 0);
    }

    /**
     * 水平位置轻阻尼跟手；垂直位置只由合法光标显示行决定。
     * Horizontal follows the finger with light damping; vertical follows the valid caret line.
     */
    public static Placement aboveCaretLine(int viewportLeft, int viewportTop,
            int viewportRight, int viewportBottom, float fingerX, float lineTop,
            int naturalWidth, int naturalHeight, int margin, int gap) {
        return above(viewportLeft, viewportTop, viewportRight, viewportBottom,
                fingerX, lineTop, lineTop, naturalWidth, naturalHeight, margin, gap);
    }

    /**
     * 连续取样跟随触点，在短行末尾/文档外仍保留真实光标，不伪造镜片边缘光标。
     * Sampling follows the finger continuously and keeps the real caret at a short line end
     * or outside the document, without faking a lens-edge caret.
     */
    public static float sampleCenter(float source, float caretStart, float caretEnd,
            float halfExtent, float inset) {
        float room = Math.max(0, halfExtent - Math.max(0, inset));
        float min = caretEnd - room, max = caretStart + room;
        if (min > max) return (caretStart + caretEnd) / 2f;
        return Math.max(min, Math.min(source, max));
    }

    /**
     * touchY 使用内容坐标；把手抓取偏移只扣一次，与 hitTest 的行内坐标一致。
     * 再扣半行会把取样移到上一行，使真实光标行持续落在镜片下半部。
     * 长按拖选没有把手抓取偏移，传 0，仍保留行内连续取样。
     * touchY is a content coordinate; the grab offset is subtracted once, as in hitTest.
     * Subtracting another half line moves sampling to the previous line,
     * keeping the real caret row in the lower half of the lens.
     * Drag selection has no grab offset: pass 0 and keep continuous in-line sampling.
     */
    public static float sampleCenterY(float touchY, float grabOffsetY,
            float caretTop, float caretBottom, float halfExtent, float inset) {
        return sampleCenter(touchY - grabOffsetY, caretTop, caretBottom, halfExtent, inset);
    }

    public static final class FingerMotion {
        private static final double RESPONSE_MS = 32d;
        private boolean active, moving;
        private float x, y, targetX, targetY;
        private long lastFrame;
        public void target(float x, float y, long now) {
            targetX = x; targetY = y;
            if (!active) { this.x = x; this.y = y; lastFrame = now; active = true; }
            // 静止期间不排帧；再次 MOVE 从本次触点时间起算，不能把整段停顿用于一步追赶。
            // No frames are scheduled while at rest; the next MOVE starts from this touch time,
            // so the whole pause never becomes one catch-up step.
            else if (!moving) lastFrame = now;
            moving = this.x != targetX || this.y != targetY;
        }
        public boolean advance(long now) {
            if (!active) return false;
            long elapsed = Math.max(0, now - lastFrame);
            lastFrame = Math.max(lastFrame, now);
            float response = (float) (1d - Math.exp(-elapsed / RESPONSE_MS));
            x += (targetX - x) * response;
            y += (targetY - y) * response;
            if (Math.abs(targetX - x) <= 0.25f && Math.abs(targetY - y) <= 0.25f) {
                x = targetX; y = targetY;
                moving = false;
                return false;
            }
            moving = true;
            return true;
        }
        public float x() { return x; }
        public float y() { return y; }
        public boolean isActive() { return active; }
        public void cancel() { active = false; moving = false; }
    }

    public static final class TouchSession {
        private boolean eligible, active;
        public void beginTouch() { eligible = true; active = false; }
        public boolean move(int pointerCount, boolean dragging, boolean moved) {
            if (pointerCount != 1) cancel();
            active = eligible && dragging && moved;
            return active;
        }
        public void cancel() { eligible = false; active = false; }
        public boolean isActive() { return active; }
    }
}
