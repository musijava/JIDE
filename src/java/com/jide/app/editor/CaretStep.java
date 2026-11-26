package com.jide.app.editor;

public final class CaretStep {

    public interface Lines {
        int count();
        int length(int line);
    }

    private CaretStep() { }

    /**
     * 水平走动 dCol 步(正数向右), 返回 {行, 列}。
     * 首行行首再左移、末行行尾再右移都停在边界上(不越出文档)。
     * Move the caret dCol steps horizontally (positive moves right) and return { line, column }.
     * Moving left at the start of the first line or right at the end of the last line
     * stops on the boundary and never leaves the document.
     */
    public static int[] step(Lines lines, int line, int col, int dCol) {
        if (lines == null || lines.count() <= 0) return new int[] { 0, 0 };
        int n = lines.count();
        int curLine = Math.max(0, Math.min(line, n - 1));
        int curCol = Math.max(0, Math.min(col, lines.length(curLine)));
        int step = (dCol >= 0) ? 1 : -1;
        int times = Math.abs(dCol);
        for (int i = 0; i < times; i++) {
            int next = curCol + step;
            if (next < 0) {
                if (curLine > 0) { curLine--; curCol = lines.length(curLine); }
                // 首行行首: 停住。
                // At the start of the first line: stay put.
                else curCol = 0;
            } else if (next > lines.length(curLine)) {
                if (curLine < n - 1) { curLine++; curCol = 0; }
                // 末行行尾: 停住。
                // At the end of the last line: stay put.
                else curCol = lines.length(curLine);
            } else {
                curCol = next;
            }
        }
        return new int[] { curLine, curCol };
    }
}
