package com.jide.app.editor;

public final class CaretReveal {

    private CaretReveal() { }

    /**
     * @param scrollX    当前水平滚动量 / Current horizontal scroll offset.
     * @param caretLeft  光标左缘(内容坐标) / Caret left edge in content coordinates.
     * @param caretWidth 光标宽(右缘 = caretLeft + caretWidth) / Caret width; right edge = caretLeft + caretWidth.
     * @param leftEdge   左界: 光标左缘在屏幕上不得比它更靠左 / Left bound: the caret's left edge must not appear further left on screen.
     * @param rightEdge  右界: 光标右缘在屏幕上不得比它更靠右 / Right bound: the right edge must not appear further right on screen.
     * @param maxScrollX 水平滚动上限 / Maximum horizontal scroll offset.
     * @return 满足两侧约束的 scrollX, 夹在 [0, maxScrollX] 内 / scrollX that meets both bounds, clamped to [0, maxScrollX].
     */
    public static int scrollX(int scrollX, int caretLeft, int caretWidth,
                              int leftEdge, int rightEdge, int maxScrollX) {
        int sx = scrollX;
        if (caretLeft < sx + leftEdge) sx = caretLeft - leftEdge;
        if (sx < 0) sx = 0;
        if (caretLeft + caretWidth > sx + rightEdge) sx = caretLeft + caretWidth - rightEdge;
        if (sx < 0) sx = 0;
        if (sx > maxScrollX) sx = maxScrollX;
        return sx;
    }
}
