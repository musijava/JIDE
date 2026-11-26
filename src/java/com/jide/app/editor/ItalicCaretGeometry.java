package com.jide.app.editor;

public final class ItalicCaretGeometry {
    private ItalicCaretGeometry() { }

    public static final class Fit {
        /** 把局部墨迹 x 变换为 offsetX + x * scaleX / Transform local ink x as offsetX + x * scaleX. */
        public final float scaleX;
        public final float offsetX;
        /**
         * 原始的字符步进: 它绝不会为斜体墨迹而放大。
         * The original cell advance: this is never enlarged for italic ink.
         */
        public final float advance;
        public final float leftInset;
        public final float rightInset;

        private Fit(float scaleX, float offsetX, float advance, float leftInset, float rightInset) {
            this.scaleX = scaleX;
            this.offsetX = offsetX;
            this.advance = advance;
            this.leftInset = leftInset;
            this.rightInset = rightInset;
        }

        public float inkX(float localX) { return offsetX + scaleX * localX; }
        public boolean isIdentity() { return scaleX == 1f && offsetX == 0f; }
    }

    /**
     * @param advance 现有的一格/两格等单元格步进, 以像素计 / width of the existing one/two/etc. cells in pixels
     * @param inkLeft 带样式字形的墨迹边界, 相对其未修改的原点 / styled glyph ink bound, relative to its unmodified origin
     * @param inkRight 带样式字形的墨迹边界, 相对其未修改的原点 / styled glyph ink bound, relative to its unmodified origin
     * @param caretWidth 原始右向插入光标的像素宽度 / pixel width of the original rightward insertion caret
     */
    public static Fit fit(float advance, float inkLeft, float inkRight, float caretWidth) {
        return fit(advance, inkLeft, inkRight, caretWidth, 1f);
    }

    /**
     * 同一 run 的统一变换。一个编辑器里的每个字形都使用同一个水平比例;
     * 与 fit() 不同, 这里刻意忽略单个字形的墨迹宽度,
     * 好让窄字母和宽字母保持同一套连贯的字形。
     * Uniform transform for a run. Every glyph in one editor uses the same
     * horizontal ratio; unlike fit(), this deliberately ignores per-glyph ink
     * width so narrow and wide letters keep one coherent typeface.
     */
    public static Fit uniform(float advance, float scale) {
        if (!finite(advance) || advance <= 0f) return new Fit(1f, 0f,
                finite(advance) ? advance : 0f, 0f, 0f);
        float ratio = finite(scale) && scale > 0f ? scale : 1f;
        return new Fit(ratio, 0f, advance, 0f, 0f);
    }

    /**
     * 横向加宽墨迹, 但不合成加粗笔画, 也不移动单元格。
     * Widen ink horizontally without synthesizing bold strokes or moving cells.
     */
    public static Fit fit(float advance, float inkLeft, float inkRight, float caretWidth,
            float preferredScale) {
        if (!finite(advance) || advance <= 0f || !finite(inkLeft) || !finite(inkRight)
                || inkRight <= inkLeft) {
            return new Fit(1f, 0f, finite(advance) ? advance : 0f, 0f, 0f);
        }
        float width = finite(caretWidth) ? Math.max(0f, caretWidth) : 0f;
        // 在病态的亚像素单元格宽度下, 仍保留可用的中间一半。
        // 普通编辑器的度量不会触及这个上限。
        // At pathological subpixel cell widths retain a usable middle half.
        // The ordinary editor metrics never reach this cap.
        float insetRatio = Math.min(1f, advance * 0.5f / (width + 1f));
        float leftInset = (width + 0.5f) * insetRatio;
        float rightInset = 0.5f * insetRatio;
        float available = advance - leftInset - rightInset;
        float scale = Math.min(finite(preferredScale) && preferredScale > 0f ? preferredScale : 1f,
                available / (inkRight - inkLeft));
        float minOffset = leftInset - inkLeft * scale;
        float maxOffset = advance - rightInset - inkRight * scale;
        float offset = Math.max(minOffset, Math.min(0f, maxOffset));
        return new Fit(scale, offset, advance, leftInset, rightInset);
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
