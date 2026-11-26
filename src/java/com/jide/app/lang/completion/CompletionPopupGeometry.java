package com.jide.app.lang.completion;

public final class CompletionPopupGeometry {
    public static final float FIXED_MARGIN_DP = 8f;
    public static final float FIXED_TEXT_SP = 14f;
    public static final int MAX_LOOKUP_ROWS = 6;
    private static final float LOOKUP_PADDING_DP = 4f;

    private CompletionPopupGeometry() { }

    public static final class Bounds {
        public final int left, top, width, height;
        private Bounds(int left, int top, int width, int height) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }
    }

    /**
     * 在 IME 之上最多容纳六行原生行，外加容器 4dp 的上下内边距。
     * 优先放在光标下方；放不下时，若上方放得下就用上方，否则取更大的一侧。
     * 内容宽度跟随实测的行，固定宽度则是对称的 8dp 两侧边距。
     * Fits at most six native rows plus the container's 4dp top/bottom padding above the IME.
     * Prefer below the caret; when it cannot fit, use above if it fits, otherwise the larger side.
     * Content width follows the measured rows, while fixed width has symmetric 8dp side margins.
     */
    public static Bounds lookupBounds(int frameLeft, int frameTop, int frameRight, int frameBottom,
            float caretX, float caretTop, float caretBottom, float preferredWidth,
            float rowHeight, int totalItems, boolean fixedWidth, float density) {
        long frameWidth = Math.max(0L, (long) frameRight - frameLeft);
        long frameHeight = Math.max(0L, (long) frameBottom - frameTop);
        if (frameWidth == 0 || frameHeight == 0 || totalItems <= 0)
            return new Bounds(frameLeft, frameTop, 0, 0);
        double scale = finitePositive(density, 1);
        long margin = Math.min(Math.round((fixedWidth ? FIXED_MARGIN_DP : 4f) * scale),
                (frameWidth - 1) / 2);
        long availableWidth = Math.min(Integer.MAX_VALUE, frameWidth - 2 * margin);
        long measuredWidth = Math.max(1, (long) Math.ceil(finitePositive(preferredWidth, 1)));
        int width = (int) (fixedWidth ? availableWidth : Math.min(measuredWidth, availableWidth));
        long left = fixedWidth ? frameLeft + margin : Math.max(frameLeft + margin,
                Math.min((long) Math.floor(finite(caretX, frameLeft)), (long) frameRight - margin - width));
        long start = Math.max(frameTop, Math.min((long) Math.floor(finite(caretTop, frameTop)), frameBottom));
        long end = Math.max(start, Math.min((long) Math.ceil(finite(caretBottom, start)), frameBottom));
        long below = (long) frameBottom - end, above = start - frameTop;
        long row = Math.max(1, (long) Math.ceil(finitePositive(rowHeight, 1)));
        long padding = 2 * Math.min(Integer.MAX_VALUE, Math.round(LOOKUP_PADDING_DP * scale));
        long wanted = Math.min(Integer.MAX_VALUE,
                Math.min(MAX_LOOKUP_ROWS, totalItems) * Math.min(row, Integer.MAX_VALUE) + padding);
        boolean belowCaret = below >= wanted || (above < wanted && below >= above);
        int height = (int) Math.min(wanted, belowCaret ? below : above);
        long top = belowCaret ? end : start - height;
        return new Bounds((int) left, (int) top, width, height);
    }

    /**
     * 参数提示保留原有的内容宽度限制。
     * Parameter hints retain their original content-width clamp.
     */
    public static float width(boolean fixedWidth, float contentWidth, float viewWidth,
            float density) {
        if (fixedWidth) return Math.max(1f, viewWidth - 2 * FIXED_MARGIN_DP * density);
        return Math.max(1f, Math.min(contentWidth, viewWidth - 8 * density));
    }

    /**
     * 参数提示文字跟随编辑器字号，直到同样的 14sp 可读性上限。
     * Parameter hint text follows the editor up to the same 14sp readability cap.
     */
    public static float textSizePx(boolean fixedWidth, float editorTextSizePx, float scaledDensity) {
        float base = FIXED_TEXT_SP * scaledDensity;
        return fixedWidth ? base : Math.min(editorTextSizePx, base);
    }

    /**
     * 拖动或调整签名视口时，钳制签名的水平偏移。
     * Clamp a signature's horizontal offset when dragging or resizing its viewport.
     */
    public static float horizontalScrollPx(float requestedPx, float contentWidthPx,
            float viewportWidthPx) {
        float max = Math.max(0, contentWidthPx - Math.max(0, viewportWidthPx));
        return Math.max(0, Math.min(requestedPx, max));
    }

    private static double finite(float value, double fallback) {
        return Float.isNaN(value) || Float.isInfinite(value) ? fallback : value;
    }

    private static double finitePositive(float value, double fallback) {
        double result = finite(value, fallback);
        return result > 0 ? result : fallback;
    }
}
