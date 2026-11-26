package com.jide.app.ui;

public final class QuickKeyRows {
    private final int availableWidth;
    private final int fixedWidth;
    private int rowIndex = -1;
    private int rowWidth;

    public QuickKeyRows(int availableWidth) {
        this(availableWidth, 0);
    }

    /**
     * 固定宽度让每个符号等宽，不受其显示字符数影响。
     * A fixed width makes every symbol equal regardless of its displayed character count.
     */
    public QuickKeyRows(int availableWidth, int fixedWidth) {
        this.availableWidth = Math.max(1, availableWidth);
        this.fixedWidth = fixedWidth > 0 ? Math.min(fixedWidth, this.availableWidth) : 0;
    }

    /**
     * 超宽键单独占一行，并限制在可用宽度内。
     * An oversized key occupies its own row and is clamped to the available width.
     */
    public int itemWidth(int measuredWidth) {
        return fixedWidth > 0 ? fixedWidth : Math.max(1, Math.min(measuredWidth, availableWidth));
    }

    /**
     * 添加一个键，返回其所在行，行号从 0 开始。
     * Adds a key and returns the row it occupies, starting from 0.
     */
    public int append(int measuredWidth) {
        int width = itemWidth(measuredWidth);
        if (rowIndex < 0 || width > availableWidth - rowWidth) {
            rowIndex++;
            rowWidth = 0;
        }
        rowWidth += width;
        return rowIndex;
    }
}
