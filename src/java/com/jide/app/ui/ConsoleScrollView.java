package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.ScrollView;

public final class ConsoleScrollView extends ScrollView {
    public interface Listener {
        void onTouchChanged(boolean touching);
        void onPositionChanged();
    }
    private Listener listener;
    private boolean touching;

    public ConsoleScrollView(Context context, AttributeSet attrs) { super(context, attrs); }
    public void setListener(Listener value) { listener = value; }
    public boolean isTouching() { return touching; }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            if (listener != null) listener.onTouchChanged(true);
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) endTouch();
        return handled;
    }

    private void endTouch() {
        if (!touching) return;
        touching = false;
        if (listener != null) listener.onTouchChanged(false);
    }

    @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        if (y != oldY && listener != null) listener.onPositionChanged();
    }

    /**
     * 跟随输出，不与原生惯性滑动或光标的平滑显现争用。
     * Follow output without competing with a native fling or smooth caret reveal.
     */
    public void stopFling() {
        if (getChildCount() == 0) return;
        super.fling(0);
        super.computeScroll();
    }

    @Override protected void onDetachedFromWindow() {
        endTouch();
        super.onDetachedFromWindow();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        if (!focused) endTouch();
        super.onWindowFocusChanged(focused);
    }
}
