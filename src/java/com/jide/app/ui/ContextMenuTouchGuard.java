package com.jide.app.ui;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

final class ContextMenuTouchGuard {
    interface CancelDispatcher { void dispatch(MotionEvent cancel); }

    private final View owner;
    private final CancelDispatcher dispatcher;
    private MotionEvent down;
    private boolean blocked;
    private ViewParent lockedParent;

    ContextMenuTouchGuard(View owner, CancelDispatcher dispatcher) {
        this.owner = owner;
        this.dispatcher = dispatcher;
    }

    /**
     * 在容器的滚动、下拉刷新或缩放手势处理之前调用。
     * Called before the container's scroll, pull-to-refresh or pinch handling.
     */
    boolean consume(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            down = MotionEvent.obtain(event);
        } else if (blocked) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) reset();
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            reset();
        }
        return false;
    }

    void cancelForMenu() {
        // 键盘/无障碍操作没有可接管的进行中触摸事件流。
        // Keyboard/accessibility actions have no active touch stream to take over.
        if (down == null || blocked) return;
        blocked = true;
        MotionEvent cancel = down;
        down = null;
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try {
            dispatcher.dispatch(cancel);
        } finally {
            cancel.recycle();
            // 原生取消可能释放父级拦截。直到真正的 UP/CANCEL 之前都保持接管，
            // 即使菜单在手指抬起前已经关闭。
            // Native cancellation can release parent interception. Retain ownership
            // until the real UP/CANCEL, even if the menu closes before the finger lifts.
            if (blocked) {
                lockedParent = owner.getParent();
                if (lockedParent != null) lockedParent.requestDisallowInterceptTouchEvent(true);
            }
        }
    }

    void reset() {
        if (down != null) { down.recycle(); down = null; }
        blocked = false;
        if (lockedParent != null) {
            lockedParent.requestDisallowInterceptTouchEvent(false);
            lockedParent = null;
        }
    }
}
