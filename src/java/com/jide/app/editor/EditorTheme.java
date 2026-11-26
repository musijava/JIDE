package com.jide.app.editor;

import com.jide.app.editor.EditorSyntaxStyle.Kind;
import com.jide.app.editor.EditorSyntaxStyle.Style;

public final class EditorTheme {

    /**
     * JetBrains/intellij-community 源码快照，用于解析这些属性。
     * JetBrains/intellij-community source snapshot used to resolve these attributes.
     */
    public static final String IDEA_SCHEME_COMMIT = "5052d670549f435096df5da585444e3401985c69";

    public static final int THEME_LIGHT = 0;
    public static final int THEME_DARK = 1;

    // 背景
    // Background.
    public final int background;          // 编辑区背景 / Editor background.
    public final int gutterBackground;    // 行号栏背景 / Gutter background.
    public final int gutterDivider;       // 行号栏分隔线 / Gutter divider.
    public final int gutterText;          // 行号 / Line number.
    public final int gutterTextCurrent;   // 当前行行号 / Current line number.
    public final int currentLineBg;       // 当前行高亮（caret row） / Current-line highlight (caret row)

    // 选区 / 光标
    // Selection and caret.
    public final int selectionBg;         // 选区背景 / Selection background.
    public final int selectionHandle;     // 选区把手描边 / Selection handle stroke.
    public final int caretColor;          // 光标 / Caret color.

    // 语法 token
    // Syntax tokens.
    public final int foldIcon;           // 折叠指示箭头/省略占位符 / Fold arrow and collapse placeholder.
    public final int textColor;
    public final int keywordColor;
    public final int numberColor;
    public final int stringColor;
    public final int charColor;
    public final int commentColor;
    public final int javadocColor;
    public final int annotationColor;
    private final Style[] syntaxStyles;

    public EditorTheme(int background, int gutterBackground, int gutterDivider,
            int gutterText, int gutterTextCurrent, int currentLineBg,
            int selectionBg, int selectionHandle, int caretColor,
            int textColor, int keywordColor, int numberColor,
            int stringColor, int charColor, int commentColor,
            int javadocColor, int annotationColor) {
        this(background, gutterBackground, gutterDivider, gutterText, gutterTextCurrent,
                currentLineBg, selectionBg, selectionHandle, caretColor,
                textColor, keywordColor, numberColor, stringColor, charColor,
                commentColor, javadocColor, annotationColor, gutterText);
    }

    public EditorTheme(int background, int gutterBackground, int gutterDivider,
            int gutterText, int gutterTextCurrent, int currentLineBg,
            int selectionBg, int selectionHandle, int caretColor,
            int textColor, int keywordColor, int numberColor,
            int stringColor, int charColor, int commentColor,
            int javadocColor, int annotationColor, int foldIcon) {
        this.background = background;
        this.gutterBackground = gutterBackground;
        this.gutterDivider = gutterDivider;
        this.gutterText = gutterText;
        this.gutterTextCurrent = gutterTextCurrent;
        this.currentLineBg = currentLineBg;
        this.selectionBg = selectionBg;
        this.selectionHandle = selectionHandle;
        this.caretColor = caretColor;
        this.foldIcon = foldIcon;
        this.textColor = textColor;
        this.keywordColor = keywordColor;
        this.numberColor = numberColor;
        this.stringColor = stringColor;
        this.charColor = charColor;
        this.commentColor = commentColor;
        this.javadocColor = javadocColor;
        this.annotationColor = annotationColor;
        this.syntaxStyles = legacyStyles();
    }

    private EditorTheme(EditorTheme source, Style[] syntaxStyles) {
        this.background = source.background;
        this.gutterBackground = source.gutterBackground;
        this.gutterDivider = source.gutterDivider;
        this.gutterText = source.gutterText;
        this.gutterTextCurrent = source.gutterTextCurrent;
        this.currentLineBg = source.currentLineBg;
        this.selectionBg = source.selectionBg;
        this.selectionHandle = source.selectionHandle;
        this.caretColor = source.caretColor;
        this.foldIcon = source.foldIcon;
        this.textColor = source.textColor;
        this.keywordColor = source.keywordColor;
        this.numberColor = source.numberColor;
        this.stringColor = source.stringColor;
        this.charColor = source.charColor;
        this.commentColor = source.commentColor;
        this.javadocColor = source.javadocColor;
        this.annotationColor = source.annotationColor;
        this.syntaxStyles = syntaxStyles;
    }

    private Style[] legacyStyles() {
        Style[] styles = new Style[Kind.values().length];
        for (Kind kind : Kind.values()) styles[kind.ordinal()] = new Style(textColor, 0);
        styles[Kind.KEYWORD.ordinal()] = new Style(keywordColor, 0);
        styles[Kind.NUMBER.ordinal()] = new Style(numberColor, 0);
        styles[Kind.STRING.ordinal()] = new Style(stringColor, 0);
        styles[Kind.CHAR.ordinal()] = new Style(charColor, 0);
        styles[Kind.COMMENT.ordinal()] = new Style(commentColor, 0);
        styles[Kind.UNUSED_IMPORT.ordinal()] = new Style(commentColor, 0);
        styles[Kind.JAVADOC.ordinal()] = new Style(javadocColor, 0);
        styles[Kind.ANNOTATION.ordinal()] = new Style(annotationColor, 0);
        styles[Kind.JAVADOC_TAG.ordinal()] = new Style(javadocColor, 0);
        styles[Kind.JAVADOC_MARKUP.ordinal()] = new Style(javadocColor, 0);
        styles[Kind.JAVADOC_TAG_VALUE.ordinal()] = new Style(javadocColor, 0);
        return styles;
    }

    /**
     * 已解析的属性，包含配色方案继承的 Java 默认值。
     * Resolved attributes, including the scheme's inherited Java defaults.
     */
    public Style syntaxStyle(Kind kind) {
        return syntaxStyles[(kind == null ? Kind.TEXT : kind).ordinal()];
    }

    /**
     * 返回带有一个用户语法覆盖的不可变副本。
     * Return an immutable copy with one user syntax override.
     */
    public EditorTheme withSyntaxStyle(Kind kind, int color, int fontStyle) {
        if (kind == null) return this;
        Style current = syntaxStyle(kind);
        return withSyntaxStyle(kind, new Style(color, fontStyle, current.backgroundColor,
                current.effectColor, current.effectType));
    }

    public EditorTheme withSyntaxStyle(Kind kind, Style style) {
        if (kind == null || style == null) return this;
        Style[] copy = syntaxStyles.clone();
        copy[kind.ordinal()] = style;
        return new EditorTheme(this, copy);
    }

    /**
     * 经典 IntelliJ Default Java 配色；界面与注释颜色由用户偏好决定。
     * Classic IntelliJ Default Java attributes; UI and comment colors are user preferences.
     */
    public static EditorTheme light() {
        EditorTheme theme = new EditorTheme(
                0xFFFFFFFF, // 编辑区背景 / Editor background.
                0xFFF7F7F7, // 行号栏背景 / Gutter background.
                0xFFE0E0E0, // 行号栏分隔线 / Gutter divider.
                0xFF9E9E9E, // 行号文字 / Gutter text.
                0xFF1E1E1E, // 当前行行号 / Current line number.
                0xFFE8F2FF, // 当前行高亮 / Current-line highlight.
                0x552E7DD1, // 选区背景 / Selection background.
                0xFF2675BF, // 选区把手描边 / Selection handle stroke.
                0xFF000000, // 光标 / Caret color.
                0xFF000000, // DEFAULT_IDENTIFIER 标识符色 / Identifier color.
                0xFF000080, // DEFAULT_KEYWORD 关键字色 / Keyword color.
                0xFF0000FF, // DEFAULT_NUMBER 数字色 / Number color.
                0xFF2E8B57, // DEFAULT_STRING 浅色降低压黑感 / Lighter in light theme.
                0xFF2E8B57, // Java char 字面量使用 STRING / Java char literal uses STRING.
                0xFF8C8C8C, // 注释色 / Comment color.
                0xFF3F7F5F, // Javadoc 色 / Javadoc color.
                0xFF808000, // 注解色 / Annotation color.
                0xFF6E6E6E  // 折叠图标 / Fold icon.
        );
        return theme.withIdeaSyntax(false);
    }

    /**
     * Darcula Java 配色；界面与注释颜色由用户偏好决定。
     * Darcula Java attributes; UI and comment colors are user preferences.
     */
    public static EditorTheme dark() {
        EditorTheme theme = new EditorTheme(
                0xFF2B2B2B, // 编辑区背景 / Editor background.
                0xFF313335, // 行号栏背景 / Gutter background.
                0xFF3C3F41, // 行号栏分隔线 / Gutter divider.
                0xFF606366, // 行号文字 / Gutter text.
                0xFFA4A3A3, // 当前行行号 / Current line number.
                0xFF323232, // 当前行高亮 / Current-line highlight.
                // 比 Darcula 的实心 #214283 更淡，六成不透明。
                // Lighter than Darcula's solid #214283, 60% opaque.
                0x992C5A9E,
                0xFFA4A3A3, // 选区把手描边 / Selection handle stroke.
                0xFFC8C8C8, // 光标 / Caret color.
                0xFFA9B7C6, // 文本色 / Text color.
                0xFFCC7832, // 关键字色 / Keyword color.
                0xFF6897BB, // 数字色 / Number color.
                0xFF6A8759, // 字符串色 / String color.
                0xFF6A8759, // 字符色 / Char color.
                0xFF808080, // 注释色 / Comment color.
                0xFF629755, // Javadoc 色 / Javadoc color.
                0xFFBBB529, // 注解色 / Annotation color.
                0xFF909599  // 折叠图标 / Fold icon.
        );
        return theme.withIdeaSyntax(true);
    }

    private EditorTheme withIdeaSyntax(boolean dark) {
        Style[] styles = syntaxStyles.clone();
        int normal = EditorSyntaxStyle.NORMAL;
        int bold = EditorSyntaxStyle.BOLD;
        int italic = EditorSyntaxStyle.ITALIC;
        int fieldColor = dark ? 0xFF9876AA : 0xFF660E7A;
        styles[Kind.KEYWORD.ordinal()] = new Style(keywordColor, dark ? normal : bold);
        styles[Kind.STRING.ordinal()] = new Style(stringColor, normal);
        styles[Kind.CHAR.ordinal()] = new Style(charColor, normal);
        styles[Kind.FIELD.ordinal()] = new Style(fieldColor, dark ? normal : bold);
        styles[Kind.STATIC_FIELD.ordinal()] = new Style(fieldColor, italic);
        // Darcula 主题把 Java 的 STATIC_FINAL_FIELD 回退到 STATIC_FIELD；
        // Default 主题则显式用粗体加斜体定义对应的 Java 键。
        // Java's STATIC_FINAL_FIELD falls back to STATIC_FIELD in Darcula; Default
        // explicitly defines the Java key with bold + italic instead.
        styles[Kind.CONSTANT.ordinal()] = new Style(fieldColor, dark ? italic : bold | italic);
        styles[Kind.ENUM_CONSTANT.ordinal()] = styles[Kind.CONSTANT.ordinal()];
        styles[Kind.TYPE_PARAMETER.ordinal()] = new Style(dark ? 0xFF507874 : 0xFF20999D, normal);
        // 用户的蓝色覆盖只作用于声明处；调用处沿用 Darcula 文本色。
        // User's blue override applies only to declarations; calls keep Darcula text.
        int methodColor = dark ? 0xFF56A8F5 : textColor;
        styles[Kind.METHOD_DECLARATION.ordinal()] = new Style(methodColor, normal);
        styles[Kind.CONSTRUCTOR.ordinal()] = styles[Kind.METHOD_DECLARATION.ordinal()];
        styles[Kind.METHOD_CALL.ordinal()] = new Style(textColor, normal);
        styles[Kind.CONSTRUCTOR_CALL.ordinal()] = new Style(textColor, normal);
        styles[Kind.STATIC_METHOD.ordinal()] = new Style(textColor, italic);
        styles[Kind.COMMA.ordinal()] = new Style(dark ? keywordColor : textColor, normal);
        styles[Kind.SEMICOLON.ordinal()] = styles[Kind.COMMA.ordinal()];
        styles[Kind.VALID_ESCAPE.ordinal()] = new Style(keywordColor, dark ? normal : bold);
        styles[Kind.INVALID_ESCAPE.ordinal()] = dark
                ? new Style(stringColor, normal, 0, 0xFFFF0000, EditorSyntaxStyle.EFFECT_WAVE)
                : new Style(stringColor, normal, 0xFFFFCCCC, 0, EditorSyntaxStyle.EFFECT_NONE);
        styles[Kind.LABEL.ordinal()] = dark ? new Style(textColor, normal)
                : new Style(textColor, bold, 0, 0xFF808080, EditorSyntaxStyle.EFFECT_UNDERLINE);
        styles[Kind.UNUSED_IMPORT.ordinal()] = new Style(dark ? 0xFF808080 : 0xFF8C8C8C, normal);
        // 用户明确要求保留现有的普通注释样式与 Javadoc 样式。
        // User explicitly requested retaining current plain comment and Javadoc styles.
        return new EditorTheme(this, styles);
    }

    // 补全弹窗
    // 弹窗底色统一走主题且必须不透明：半透明会和半透明选区叠色。
    // 直接复用 theme.selectionBg 就会叠出灰扑扑的效果。
    // 因此把弹窗底色收进主题，并由选区色派生出不透明的弹窗选中行底色。
    // Completion popup.
    // Popup background colors come from the theme and must be opaque: a translucent color
    // blends with the translucent selection.
    // Reusing theme.selectionBg directly blends into a muddy gray.
    // Popup background therefore lives in the theme, and the opaque selected-row color is
    // derived from the selection color.

    public static final int POPUP_BG_LIGHT = 0xF2FFFFFF;
    public static final int POPUP_BG_DARK = 0xF23C3F41;

    /**
     * 弹窗底色（半透明，让弹窗与编辑区略有融合）。
     * Popup background color (translucent, so the popup blends slightly with the editor).
     */
    public static int popupBackground(boolean dark) {
        return dark ? POPUP_BG_DARK : POPUP_BG_LIGHT;
    }

    /**
     * 弹窗“选中行”底色：两种主题统一取这个不透明深蓝。
     * 选中行在视图里是“深底 + 白字”（sel 行文字固定白色），浅色主题若用淡蓝会把白字衬得读不出；
     * 它与编辑器选区的“淡”是两个不同用途，不应共用一个值。
     * Popup selected-row background: both themes use this same opaque dark blue.
     * A selected row renders as a dark fill with white text (sel row text is always white), so a
     * pale blue in the light theme would leave that white text unreadable.
     * It serves a different purpose from the pale editor selection and must not share its value.
     */
    public static final int POPUP_SEL_BG = 0xFF2C5A9E;

    public static int popupSelectionBg() {
        return POPUP_SEL_BG;
    }

    /**
     * 粘性表头需要比细淡的行号栏分隔线更明显的边界。
     * Sticky headers need a stronger edge than the subtle gutter separator.
     */
    public static int stickyDivider(boolean dark) {
        return dark ? 0xFF676E78 : 0xFF898F98;
    }

    public static EditorTheme of(int which) {
        return which == THEME_DARK ? dark() : light();
    }
}
