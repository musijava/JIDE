package com.jide.app.editor;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;

public final class EditorFont {
    public static final String ASSET = "fonts/JetBrainsMono-Regular.ttf";
    private static final String FEATURES = "'liga' 0, 'calt' 0";
    private static Typeface sTypeface;

    private EditorFont() { }

    private static synchronized Typeface typeface(Context context) {
        if (sTypeface == null) {
            try {
                sTypeface = Typeface.createFromAsset(context.getAssets(), ASSET);
            } catch (RuntimeException unavailable) {
                sTypeface = Typeface.MONOSPACE;
            }
        }
        return sTypeface;
    }

    public static void apply(Paint paint, Context context) {
        paint.setTypeface(typeface(context));
        // 让每个源字符都落在自己量出的代码格里，运算符序列也不例外。
        // Keep each source character in its own measured code cell, including operator sequences.
        paint.setFontFeatureSettings(FEATURES);
    }

    /**
     * 连续缩放编辑器时，字形竖干与步进不得重新贴合每个新的像素网格。
     * Continuous editor zoom must not refit glyph stems/advances to each new pixel grid.
     */
    public static void applyScalable(Paint paint, Context context) {
        apply(paint, context);
        paint.setSubpixelText(true);
        paint.setLinearText(true);
        paint.setHinting(Paint.HINTING_OFF);
    }

    public static void apply(android.widget.TextView text) {
        text.setTypeface(typeface(text.getContext()));
        text.setFontFeatureSettings(FEATURES);
    }
}
