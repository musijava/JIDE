package com.jide.app.ui;

import java.util.Arrays;

public final class TabRows {
    private TabRows() { }

    public static final class Plan {
        public final int[] row, width;
        public final int rows, visibleCount, overflowRow, overflowWidth;
        Plan(int[] row, int[] width, int rows, int visible, int overflowRow, int overflowWidth) {
            this.row = row;
            this.width = width;
            this.rows = rows;
            visibleCount = visible;
            this.overflowRow = overflowRow;
            this.overflowWidth = overflowWidth;
        }
    }

    public static Plan pack(int[] widths, int availableWidth, int maximumRows, int overflowWidth) {
        int available = Math.max(1, availableWidth), limit = Math.max(1, maximumRows);
        int[] row = new int[widths.length], bounded = new int[widths.length];
        Arrays.fill(row, -1);
        int current = 0, used = 0, visible = 0;
        for (int i = 0; i < widths.length; i++) {
            bounded[i] = Math.max(1, Math.min(available, widths[i]));
            if (used > 0 && bounded[i] > available - used) { current++; used = 0; }
            if (current >= limit) break;
            row[i] = current;
            used += bounded[i];
            visible++;
        }
        if (visible == widths.length)
            return new Plan(row, bounded, widths.length == 0 ? 0 : current + 1, visible, -1, 0);
        // 替换最后一行上的最后一个页签；若仍放不下溢出标记，继续减少页签。
        // Replace the last final-row tab, then remove more if needed to fit the marker.
        int marker = Math.max(1, Math.min(available, overflowWidth));
        current = limit - 1;
        used = 0;
        for (int i = 0; i < visible; i++) if (row[i] == current) used += bounded[i];
        if (visible > 0 && row[visible - 1] == current) {
            used -= bounded[visible - 1];
            row[--visible] = -1;
        }
        while (visible > 0 && row[visible - 1] == current && used > available - marker) {
            used -= bounded[visible - 1];
            row[--visible] = -1;
        }
        return new Plan(row, bounded, limit, visible, current, marker);
    }
}
