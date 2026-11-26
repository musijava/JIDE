package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.EditText;

public final class ConsoleEditText extends EditText {
    public interface Listener {
        boolean canEditAt(int offset);
        void onSelectionChanged();
        void onSelectionMenu();
        void afterClipboardAction();
        default boolean canRevealSelection() { return true; }
        default void onInputTap() {}
    }
    private Listener listener;
    private float lastX, lastY;
    private float previousX, previousY;
    private float downX, downY;
    private long previousUp;
    private long gestureToken;
    private boolean touching, moved, selecting;
    private MotionEvent downEvent;
    private Runnable longPress;
    public ConsoleEditText(Context context, AttributeSet attributes) {
        super(context, attributes);
        // ConsoleActivity 自己还原输出记录与输入模型。原生编辑器状态会重复该文本，
        // 且可能因输出刷新带上一份大得多的撤销历史。
        // ConsoleActivity restores its transcript/input model. Native editor state
        // duplicates that text and can include a much larger undo history from output updates.
        setSaveEnabled(false);
        setSaveFromParentEnabled(false);
        // 视口由终端自己掌控。仅聚焦一个历史选区，
        // 不应让任一层父滚动容器去显示整个文本视图。
        // The terminal owns its viewport. Merely focusing a historical selection
        // must not make either parent scroll container reveal the whole text view.
        if (android.os.Build.VERSION.SDK_INT >= 26) setRevealOnFocusHint(false);
    }
    public void setListener(Listener value) { listener = value; }
    @Override public boolean bringPointIntoView(int offset) {
        // 跟随输出并不等于跟随留在旧输出里的光标。
        // TextView 在布局之后也会调用此处，此时不在输出批量编辑内。
        // Following output does not mean following a caret left in old output.
        // TextView also calls this after layout, outside the output batch edit.
        return (listener == null || (listener.canRevealSelection() && listener.canEditAt(offset)))
                && super.bringPointIntoView(offset);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        lastX = event.getX(); lastY = event.getY();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            endTouch();
            touching = true; moved = selecting = false;
            downX = lastX; downY = lastY;
            downEvent = MotionEvent.obtain(event);
            float dx = lastX - previousX, dy = lastY - previousY;
            int slop = android.view.ViewConfiguration.get(getContext()).getScaledDoubleTapSlop();
            boolean doubleTap = previousUp > 0 && event.getEventTime() >= previousUp
                    && event.getEventTime() - previousUp
                    <= android.view.ViewConfiguration.getDoubleTapTimeout() && dx * dx + dy * dy <= slop * slop;
            if (doubleTap) performLongClick();
            else {
                final long gesture = gestureToken;
                longPress = new Runnable() {
                    @Override public void run() {
                        if (touching && gestureToken == gesture) performLongClick();
                    }
                };
                postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout());
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_POINTER_UP) {
            previousUp = 0; moved = true;
            if (action == MotionEvent.ACTION_CANCEL) endTouch();
            else cancelOwnedLongPress();
            return true;
        }
        if (!touching) return true;
        if (action == MotionEvent.ACTION_MOVE) {
            int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            float dx = lastX - downX, dy = lastY - downY;
            if (dx * dx + dy * dy > slop * slop) {
                moved = true; previousUp = 0; cancelOwnedLongPress();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            cancelOwnedLongPress();
            if (!selecting && !moved) {
                int offset = getOffsetForPosition(lastX, lastY);
                if (listener != null && listener.canEditAt(offset)) {
                    listener.onInputTap();
                    // 原始 DOWN 事件从不传给 TextView：在确认本次手势是点击之前，
                    // 它既不能排队框架长按，也不能拉起输入法。
                    // The original DOWN never reaches TextView: it cannot queue a framework
                    // long press or open the IME before this gesture is known to be a tap.
                    super.onTouchEvent(downEvent);
                    super.onTouchEvent(event);
                } else {
                    focusWithoutKeyboard();
                    setSelection(Math.max(0, Math.min(length(), offset)));
                }
                previousUp = event.getEventTime(); previousX = lastX; previousY = lastY;
            } else previousUp = 0;
            endTouch();
            return true;
        }
        return true;
    }
    @Override public boolean performLongClick() {
        // 忽略已取消或迟到的框架回调，以及针对已接管选区的重复回调。
        // Ignore a canceled/late framework callback and duplicate callbacks for an owned selection.
        if (!touching || moved || selecting) return true;
        cancelOwnedLongPress(); selecting = true; previousUp = 0;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        MotionEvent cancel = MotionEvent.obtain(downEvent);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        boolean keyboard = getShowSoftInputOnFocus();
        setShowSoftInputOnFocus(false);
        try { super.onTouchEvent(cancel); requestFocus(); }
        finally { cancel.recycle(); setShowSoftInputOnFocus(keyboard); }
        int[] range = ConsoleSelectionModel.wordRange(getText(), getOffsetForPosition(lastX, lastY));
        setSelection(range[0], range[1]);
        if (listener != null) listener.onSelectionMenu();
        return true;
    }
    private void focusWithoutKeyboard() {
        boolean keyboard = getShowSoftInputOnFocus();
        setShowSoftInputOnFocus(false);
        try { requestFocus(); }
        finally { setShowSoftInputOnFocus(keyboard); }
    }
    private void endTouch() {
        ++gestureToken;
        cancelOwnedLongPress();
        if (selecting && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        touching = selecting = moved = false;
        if (downEvent != null) { downEvent.recycle(); downEvent = null; }
    }
    private void cancelOwnedLongPress() {
        if (longPress != null) { removeCallbacks(longPress); longPress = null; }
    }
    @Override protected void onDetachedFromWindow() {
        previousUp = 0; endTouch(); super.onDetachedFromWindow();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        if (!focus) { previousUp = 0; endTouch(); }
        super.onWindowFocusChanged(focus);
    }
    @Override public android.view.ActionMode startActionMode(android.view.ActionMode.Callback callback) { return null; }
    @Override public android.view.ActionMode startActionMode(android.view.ActionMode.Callback callback, int type) { return null; }
    @Override protected void onSelectionChanged(int start, int end) {
        super.onSelectionChanged(start, end);
        if (listener != null) listener.onSelectionChanged();
    }
    @Override public boolean onTextContextMenuItem(int id) {
        boolean clipboard = id == android.R.id.copy || id == android.R.id.cut
                || id == android.R.id.paste || id == android.R.id.pasteAsPlainText;
        boolean result;
        try { result = super.onTextContextMenuItem(id); }
        finally { if (clipboard && listener != null) listener.afterClipboardAction(); }
        return result;
    }
}
