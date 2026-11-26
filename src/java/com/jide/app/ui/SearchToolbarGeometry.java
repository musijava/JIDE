package com.jide.app.ui;

public final class SearchToolbarGeometry {
    private SearchToolbarGeometry() { }

    public static final class Plan {
        public final boolean inline;
        public final int fieldWidth, fieldTop, firstLineHeight, height;
        public final int[] controlLeft, controlTop;

        private Plan(boolean inline, int fieldWidth, int fieldTop, int firstLineHeight,
                int height, int[] controlLeft, int[] controlTop) {
            this.inline = inline;
            this.fieldWidth = fieldWidth;
            this.fieldTop = fieldTop;
            this.firstLineHeight = firstLineHeight;
            this.height = height;
            this.controlLeft = controlLeft;
            this.controlTop = controlTop;
        }
    }

    /**
     * 宽度不含父级 padding。各控件保留自身测量宽度；调用方测量每个控件时至多给
     * width-leadingWidth。共享预留空间包含初始间距与控件之间间距。
     * Width excludes parent padding. Controls retain their measured widths; callers measure each
     * control at most width-leadingWidth. The shared reserve includes the initial/between gaps.
     */
    public static Plan layout(int width, int leadingWidth, int trailingWidth,
            int minimumFieldWidth, int fieldHeight, int gap, int rowGap,
            int reservedControlsWidth, int[] controlWidths, int[] controlHeights) {
        int available = Math.max(0, width), leading = Math.max(0, leadingWidth);
        int trailing = Math.max(0, trailingWidth), minimum = Math.max(0, minimumFieldWidth);
        int field = Math.max(0, fieldHeight), spacing = Math.max(0, gap);
        int lineGap = Math.max(0, rowGap), count = controlWidths == null ? 0 : controlWidths.length;
        int[] left = new int[count], top = new int[count];
        long naturalControls = 0;
        int inlineHeight = field;
        for (int i = 0; i < count; i++) {
            naturalControls += Math.max(0, controlWidths[i]) + (long) spacing;
            inlineHeight = Math.max(inlineHeight, controlHeight(controlHeights, i));
        }
        long reserve = Math.max(Math.max(0, reservedControlsWidth), naturalControls);
        long remaining = (long) available - leading - trailing - reserve;
        if (remaining >= minimum) {
            int fieldWidth = bounded(remaining);
            long cursor = (long) leading + fieldWidth;
            for (int i = 0; i < count; i++) {
                cursor += spacing;
                left[i] = bounded(cursor);
                top[i] = (inlineHeight - controlHeight(controlHeights, i)) / 2;
                cursor += Math.max(0, controlWidths[i]);
            }
            return new Plan(true, fieldWidth, (inlineHeight - field) / 2,
                    inlineHeight, inlineHeight, left, top);
        }

        int fieldWidth = bounded((long) available - leading - trailing);
        if (count == 0) return new Plan(false, fieldWidth, 0, field, field, left, top);
        long rowTop = (long) field + lineGap;
        int rowStart = 0, rowHeight = 0;
        long cursor = leading;
        for (int i = 0; i < count; i++) {
            int childWidth = Math.max(0, controlWidths[i]);
            long next = cursor + (i > rowStart ? spacing : 0L);
            if (i > rowStart && next + childWidth > available) {
                centerRow(top, controlHeights, rowStart, i, rowTop, rowHeight);
                rowTop += (long) rowHeight + lineGap;
                rowStart = i;
                rowHeight = 0;
                next = leading;
            }
            left[i] = bounded(next);
            cursor = next + childWidth;
            rowHeight = Math.max(rowHeight, controlHeight(controlHeights, i));
        }
        centerRow(top, controlHeights, rowStart, count, rowTop, rowHeight);
        return new Plan(false, fieldWidth, 0, field,
                bounded(rowTop + rowHeight), left, top);
    }

    private static void centerRow(int[] top, int[] heights, int start, int end,
            long rowTop, int rowHeight) {
        for (int i = start; i < end; i++)
            top[i] = bounded(rowTop + (rowHeight - controlHeight(heights, i)) / 2);
    }

    private static int controlHeight(int[] heights, int index) {
        return heights == null || index >= heights.length ? 0 : Math.max(0, heights[index]);
    }

    private static int bounded(long value) {
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, value));
    }
}
