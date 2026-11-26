package com.jide.app.editor;

public final class FoldIndicatorGeometry {
    public final float radius;
    public final float strokeWidth;
    public final float columnWidth;
    public final float reservedWidth;
    private final float edgeGap;

    public FoldIndicatorGeometry(float lineHeight, float density) {
        this(lineHeight, density, 1f);
    }

    /**
     * visualScale 跟随编辑器缩放；命中几何也随可见的行号栏一起收缩。
     * visualScale follows editor zoom; hit geometry shrinks with the visible gutter too.
     */
    public FoldIndicatorGeometry(float lineHeight, float density, float visualScale) {
        float safeDensity = Math.max(0.1f, density);
        float scale = Math.max(0.35f, Math.min(3f, visualScale));
        radius = Math.max(1f, lineHeight) * 0.20f;
        strokeWidth = Math.max(0.35f * safeDensity * scale, radius * 0.12f);
        columnWidth = Math.max(4f * safeDensity * scale, 3f * radius + strokeWidth);
        edgeGap = 4f * safeDensity * scale;
        reservedWidth = 6f * safeDensity * scale + columnWidth + edgeGap;
    }

    public float centerX(float gutterRight) {
        return gutterRight - edgeGap - columnWidth / 2f;
    }

    public boolean hitsColumn(float x, float gutterRight) {
        float right = gutterRight - edgeGap;
        return x >= right - columnWidth && x <= right;
    }

    /**
     * 严格使用当前可见行，不能把顶端 padding 或相邻行判作该折叠按钮。
     * Uses only the currently visible rows; top padding or an adjacent row is never that fold button.
     */
    public static int rowAt(float y, float paddingTop, float scrollY,
            float lineHeight, int visibleRows) {
        if (lineHeight <= 0f) return -1;
        float contentY = y - paddingTop + scrollY;
        if (contentY < 0f) return -1;
        int row = (int) (contentY / lineHeight);
        return row < visibleRows ? row : -1;
    }
}
