package com.jide.app.editor;

public final class EditorDragGeometry {
    private EditorDragGeometry() { }

    public interface CellWidth {
        int width(char current, char next);
    }

    /**
     * 选择最近的完整字符边界，包括末尾的插入位置。
     * Choose the nearest complete character boundary, including the final insertion position.
     */
    public static int nearestColumn(CharSequence text, float visualColumn, int tabSize,
            CellWidth widths) {
        if (text == null || visualColumn <= 0 || Float.isNaN(visualColumn)) return 0;
        int tab = Math.max(1, tabSize), visual = 0;
        for (int i = 0; i < text.length();) {
            char current = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : '\0';
            int count = Character.isHighSurrogate(current) && Character.isLowSurrogate(next) ? 2 : 1;
            int width = current == '\t' ? tab - visual % tab
                    : Math.max(1, widths.width(current, next));
            if (visualColumn < visual + width * .5f) return i;
            visual += width;
            i += count;
            if (visualColumn <= visual) return i;
        }
        return text.length();
    }

    /**
     * 短行可以阻止继续右移，而不会把已滚动的视图拉回来。
     * A short row may stop rightward motion without pulling an already scrolled view back.
     */
    public static int scrollX(int current, int delta, int globalMax,
            boolean atRowEnd, float rowEndContentX, float projectedEndpointX, float viewportRight) {
        if (delta <= 0)
            return (int) Math.max(0, Math.min(Math.max(0, globalMax), (long) current + delta));
        if (atRowEnd && rowEndContentX - current <= viewportRight - 1f) return current;
        // 投影保留手柄的抓取偏移；端点可以落在边界左侧。
        // 命中最近边界时可能在末尾字符仍有一半被裁切的情况下选中它。
        // The projection retains the handle's grab offset; the endpoint can be left of the edge.
        // Nearest-boundary hits can select the last character while half of it is still clipped.
        float target = atRowEnd ? viewportRight - 1f : projectedEndpointX;
        long rowMax = Math.max(0L, (long) Math.ceil(rowEndContentX - target));
        long limit = Math.max(current, Math.min(Math.max(0, globalMax), rowMax));
        return (int) Math.min(limit, (long) current + delta);
    }
}
