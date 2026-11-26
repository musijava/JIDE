package com.jide.app.editor;

public final class SelectionActionGeometry {
    private SelectionActionGeometry() { }

    public static final class Placement {
        public final int left, top, width;
        public final boolean visible;
        private Placement(int left, int top, int width, boolean visible) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.visible = visible;
        }
    }

    public static Placement above(int viewportLeft, int viewportTop,
            int viewportRight, int viewportBottom, int anchorX, int lineTop,
            int naturalWidth, int height, int margin, int gap) {
        int minX = viewportLeft + margin;
        int maxX = viewportRight - margin;
        int width = Math.max(0, Math.min(naturalWidth, maxX - minX));
        int top = lineTop - gap - height;
        int left = Math.max(minX, Math.min(anchorX - width / 2, maxX - width));
        boolean visible = width > 0 && height > 0 && top >= viewportTop + margin
                && top + height <= viewportBottom - margin;
        return new Placement(left, top, width, visible);
    }

    /**
     * 顶部没有应用工具栏等空间时，仅在选区静止期间预留固定内边距。
     * When no app toolbar occupies the top, reserve the fixed padding only while the selection is at rest.
     */
    public static int topReserve(int viewportTop, int editorTop, int basePadding,
            int height, int margin, int gap) {
        return Math.max(0, viewportTop + margin + height + gap - editorTop - basePadding);
    }
}
