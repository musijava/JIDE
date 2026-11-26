package com.jide.app.editor;

import android.view.MotionEvent;

public final class EditorPinchGesture {
    public interface Listener {
        void onScaleBegin();
        void onScale(float factor, float focusX, float focusY);
    }

    private final Listener listener;
    private int firstId = -1, secondId = -1;
    private double previousSpan;
    private boolean captured;

    public EditorPinchGesture(Listener listener) {
        if (listener == null) throw new IllegalArgumentException("listener == null");
        this.listener = listener;
    }

    public boolean isInProgress() { return firstId >= 0 && secondId >= 0; }

    /**
     * 剩余手指仍归属本次捏合, 直到最后的 UP 或 CANCEL。
     * A remaining finger belongs to this pinch until the last UP or CANCEL.
     */
    public boolean isCaptured() { return captured; }

    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            return false;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean consumed = captured;
            reset();
            return consumed;
        }
        int excluded = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        int count = event.getPointerCount();
        if (count - (excluded >= 0 && excluded < count ? 1 : 0) < 2) {
            firstId = secondId = -1;
            previousSpan = 0;
            return captured;
        }
        int first = indexOf(event, firstId, excluded), second = indexOf(event, secondId, excluded);
        if (first < 0 || second < 0) {
            boolean beginning = !isInProgress();
            if (first < 0) first = second >= 0 ? second : firstAvailable(count, excluded, -1);
            second = firstAvailable(count, excluded, first);
            firstId = event.getPointerId(first);
            secondId = event.getPointerId(second);
            captured = true;
            previousSpan = span(event, first, second);
            if (beginning) listener.onScaleBegin();
            return true; // 新的一对指针没有可比对的旧几何 / A new pair has no comparable old geometry.
        }
        if (action == MotionEvent.ACTION_MOVE) {
            double span = span(event, first, second), oldSpan = previousSpan;
            // 先消费所有采样点再触发回调, 包括超出一个字号边界的移动。
            // Consume every sample before callbacks, including motion beyond a font-size boundary.
            previousSpan = span;
            if (oldSpan > 0 && span > 0) {
                float factor = (float) (span / oldSpan);
                if (finite(factor) && factor > 0) {
                    float focusX = (float) (((double) event.getX(first) + event.getX(second)) / 2);
                    float focusY = (float) (((double) event.getY(first) + event.getY(second)) / 2);
                    listener.onScale(factor, focusX, focusY);
                }
            }
        }
        return captured;
    }

    private static int indexOf(MotionEvent event, int id, int excluded) {
        if (id < 0) return -1;
        int index = event.findPointerIndex(id);
        return index == excluded ? -1 : index;
    }

    private static int firstAvailable(int count, int excluded, int other) {
        for (int i = 0; i < count; i++) if (i != excluded && i != other) return i;
        throw new IllegalStateException("Missing pinch pointer");
    }

    private static double span(MotionEvent event, int first, int second) {
        float x1 = event.getX(first), y1 = event.getY(first);
        float x2 = event.getX(second), y2 = event.getY(second);
        if (!finite(x1) || !finite(y1) || !finite(x2) || !finite(y2)) return 0;
        return Math.hypot((double) x2 - x1, (double) y2 - y1);
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private void reset() {
        firstId = secondId = -1;
        previousSpan = 0;
        captured = false;
    }
}
