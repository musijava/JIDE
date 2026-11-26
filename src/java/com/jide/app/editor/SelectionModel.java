package com.jide.app.editor;

public final class SelectionModel {

    private SelectionModel() { }

    /**
     * 光标与锚点不同即存在选区。
     * A selection exists when the caret differs from the anchor position.
     */
    public static boolean hasSelection(int caretLine, int caretCol, int anchorLine, int anchorCol) {
        return caretLine != anchorLine || caretCol != anchorCol;
    }

    /**
     * 归一化选区：{startLine, startCol, endLine, endCol}，起点在前。
     * Normalizes a selection to {startLine, startCol, endLine, endCol} with the start first.
     */
    public static int[] normalize(int caretLine, int caretCol, int anchorLine, int anchorCol) {
        boolean swap = (anchorLine > caretLine)
                || (anchorLine == caretLine && anchorCol > caretCol);
        if (!swap) return new int[] { anchorLine, anchorCol, caretLine, caretCol };
        return new int[] { caretLine, caretCol, anchorLine, anchorCol };
    }

    /**
     * 归一化后的选区长（以“行优先”偏移序计，仅用于比较）。
     * Length of a normalized selection in row-major offset order; used only for comparison.
     */
    public static boolean isBefore(int line1, int col1, int line2, int col2) {
        return line1 < line2 || (line1 == line2 && col1 < col2);
    }

    /**
     * 归一化选区是否覆盖 (line, col)：起点闭、终点开，与替换语义一致。
     * Whether the normalized selection covers (line, col): start closed, end open, as in replace.
     */
    public static boolean contains(int[] sel, int line, int col) {
        if (sel == null || sel.length < 4) return false;
        if (isBefore(line, col, sel[0], sel[1])) return false;
        return isBefore(line, col, sel[2], sel[3]);
    }
}
