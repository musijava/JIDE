package com.jide.app.editor;

public final class EditorSyntaxStyle {
    private EditorSyntaxStyle() {}

    public static final int NORMAL = 0;
    public static final int BOLD = 1;
    public static final int ITALIC = 2;
    public static final int STRIKE = 4;
    public static final int EFFECT_NONE = 0;
    public static final int EFFECT_UNDERLINE = 1;
    public static final int EFFECT_WAVE = 2;

    public enum Kind {
        TEXT, KEYWORD, NUMBER, STRING, CHAR, COMMENT, JAVADOC, ANNOTATION,
        COMMA, SEMICOLON, ANNOTATION_ATTRIBUTE,
        FIELD, STATIC_FIELD, CONSTANT, LOCAL, PARAMETER,
        METHOD_DECLARATION, METHOD_CALL, STATIC_METHOD, CONSTRUCTOR, CONSTRUCTOR_CALL,
        TYPE, TYPE_PARAMETER, ENUM_CONSTANT,
        VALID_ESCAPE, INVALID_ESCAPE,
        JAVADOC_TAG, JAVADOC_MARKUP, JAVADOC_TAG_VALUE, LABEL, UNUSED_IMPORT
    }

    public static final class Style {
        public final int color;
        public final int fontStyle;
        /** 取 0 表示不单独绘制背景。 / Zero means no independently painted background. */
        public final int backgroundColor;
        /** 取 0 表示效果使用前景色。 / Zero means use the foreground for the effect. */
        public final int effectColor;
        public final int effectType;

        public Style(int color, int fontStyle) {
            this(color, fontStyle, 0, 0, EFFECT_NONE);
        }

        public Style(int color, int fontStyle, int backgroundColor, int effectColor,
                int effectType) {
            this.color = color;
            this.fontStyle = fontStyle & (BOLD | ITALIC | STRIKE);
            this.backgroundColor = backgroundColor;
            this.effectColor = effectColor;
            this.effectType = effectType;
        }

        public boolean isBold() { return (fontStyle & BOLD) != 0; }
        public boolean isItalic() { return (fontStyle & ITALIC) != 0; }
    }
}
