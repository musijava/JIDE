package com.jide.app.editor;

public final class InlinePreviewLayout {
    public static final class Position {
        public final int row, column;
        private Position(int row, int column) { this.row = row; this.column = column; }
    }

    public final int anchorRow, anchorColumn;
    public final int leadingColumns;
    public final int extraRows, suffixRow, suffixColumn;
    public final boolean hasSuffix;
    private final int[] ghostLineColumns;
    private final int maximumPreviewColumn;

    public InlinePreviewLayout(int anchorRow, int anchorColumn, int[] ghostLineColumns,
            boolean hasSuffix) {
        this(anchorRow, anchorColumn, ghostLineColumns, hasSuffix, 0);
    }

    public InlinePreviewLayout(int anchorRow, int anchorColumn, int[] ghostLineColumns,
            boolean hasSuffix, int leadingColumns) {
        if (anchorRow < 0 || anchorColumn < 0 || ghostLineColumns == null
                || ghostLineColumns.length == 0 || leadingColumns < 0)
            throw new IllegalArgumentException("Invalid inline preview geometry");
        this.anchorRow = anchorRow;
        this.anchorColumn = anchorColumn;
        this.leadingColumns = leadingColumns;
        this.hasSuffix = hasSuffix;
        this.ghostLineColumns = ghostLineColumns.clone();
        int firstColumn = add(anchorColumn, leadingColumns);
        int maximum = firstColumn;
        for (int i = 0; i < ghostLineColumns.length; i++) {
            if (ghostLineColumns[i] < 0) throw new IllegalArgumentException("Negative preview width");
            maximum = Math.max(maximum, add(i == 0 ? firstColumn : 0, ghostLineColumns[i]));
        }
        this.extraRows = ghostLineColumns.length - 1;
        this.suffixRow = add(anchorRow, extraRows);
        this.suffixColumn = add(ghostLineColumns.length == 1 ? firstColumn : 0,
                        ghostLineColumns[ghostLineColumns.length - 1]);
        this.maximumPreviewColumn = maximum;
    }

    public int ghostLineCount() { return ghostLineColumns.length; }

    public int ghostRow(int index) {
        checkGhostIndex(index);
        return add(anchorRow, index);
    }

    public int ghostStartColumn(int index) {
        checkGhostIndex(index);
        return index == 0 ? add(anchorColumn, leadingColumns) : 0;
    }

    public int ghostEndColumn(int index) {
        return add(ghostStartColumn(index), ghostLineColumns[index]);
    }

    private void checkGhostIndex(int index) {
        if (index < 0 || index >= ghostLineColumns.length)
            throw new IllegalArgumentException("Invalid preview line index");
    }

    /**
     * 锚点源行停留在其前缀处；其后的源行整体下移。
     * Anchor source row stays at its prefix; following source rows move down.
     */
    public int baseRowToVisualRow(int row) {
        nonnegative(row);
        return row <= anchorRow ? row : add(row, extraRows);
    }

    /**
     * 插入行返回 -1，包括被移走的仅后缀行。锚点前缀与后缀必须由调用方分别渲染。
     * Returns -1 for inserted rows, including a relocated suffix-only row. The
     * anchor's prefix and suffix must be rendered separately by the caller.
     */
    public int visualRowToBaseRow(int row) {
        nonnegative(row);
        if (row <= anchorRow) return row;
        return row <= suffixRow ? -1 : row - extraRows;
    }

    public int visualRowCount(int baseRowCount) {
        if (baseRowCount <= anchorRow) throw new IllegalArgumentException("Anchor outside source rows");
        return add(baseRowCount, extraRows);
    }

    /**
     * 实际插入位置始终在预览之前，多行占位文本也不例外。
     * The actual insertion boundary stays before the preview, even for multiline ghosts.
     */
    public Position sourceToVisual(int row, int column) {
        nonnegative(row); nonnegative(column);
        if (row == anchorRow && column > anchorColumn)
            return new Position(suffixRow, add(suffixColumn, column - anchorColumn));
        return new Position(baseRowToVisualRow(row), column);
    }

    /**
     * 预览单元格映射到插入位置。后缀单元格映射回原始源单元格；调用方将其夹到源行实际末尾。
     * Preview cells map to the insertion boundary. Suffix cells map back to
     * the original source cells; callers clamp to the source line's actual end.
     */
    public Position visualToSource(int row, int column) {
        nonnegative(row); nonnegative(column);
        if (row < anchorRow) return new Position(row, column);
        if (row > suffixRow) return new Position(row - extraRows, column);
        if (row == anchorRow && column <= anchorColumn) return new Position(anchorRow, column);
        if (hasSuffix && row == suffixRow && column >= suffixColumn)
            return new Position(anchorRow, add(anchorColumn, column - suffixColumn));
        return new Position(anchorRow, anchorColumn);
    }

    /**
     * 属于锚点行的最后一个可视位置，包含预览占位。
     * Last visual boundary belonging to the anchor row, including preview space.
     */
    public Position anchorLineEnd(int sourceLineColumns) {
        int tail = suffixWidth(sourceLineColumns);
        if (hasSuffix) return new Position(suffixRow, add(suffixColumn, tail));
        return new Position(suffixRow, suffixColumn);
    }

    /**
     * 锚点前缀、占位预览和原后缀中占用的最大列。
     * Maximum occupied column across the anchor prefix, ghost and original suffix.
     */
    public int maxVisualColumn(int sourceLineColumns) {
        int tail = suffixWidth(sourceLineColumns);
        return Math.max(maximumPreviewColumn, hasSuffix ? add(suffixColumn, tail) : 0);
    }

    private int suffixWidth(int sourceLineColumns) {
        if (sourceLineColumns < anchorColumn) throw new IllegalArgumentException("Source line ends before anchor");
        return hasSuffix ? sourceLineColumns - anchorColumn : 0;
    }

    private static void nonnegative(int value) {
        if (value < 0) throw new IllegalArgumentException("Negative preview coordinate");
    }

    private static int add(int first, int second) {
        long sum = (long) first + second;
        if (sum > Integer.MAX_VALUE) throw new IllegalArgumentException("Inline preview geometry overflow");
        return (int) sum;
    }
}
