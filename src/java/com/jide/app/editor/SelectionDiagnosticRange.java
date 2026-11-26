package com.jide.app.editor;

public final class SelectionDiagnosticRange {
    private SelectionDiagnosticRange() { }

    public static boolean overlaps(int selectionStart, int selectionEnd,
            int errorStart, int errorEnd) {
        if (selectionStart < 0 || selectionEnd <= selectionStart || errorStart < 0
                || errorEnd < errorStart) return false;
        if (errorStart == errorEnd) {
            // 插入点必须在选区内；恰好停在选区右边界不算选中错误。
            // The insertion point must lie inside the selection; stopping exactly on the
            // right edge is not a selected error.
            return selectionStart <= errorStart && selectionEnd > errorStart;
        }
        return selectionStart < errorEnd && selectionEnd > errorStart;
    }
}
