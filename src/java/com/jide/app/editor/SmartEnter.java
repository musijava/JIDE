package com.jide.app.editor;

public final class SmartEnter {

    /**
     * 可继承的行首空白上限（视觉列）。超过即不视为缩进（16 级缩进已是病态嵌套），
     * 行首的长串空白不能当成缩进无限复制，否则每按回车会插入大量空格，
     * 文档持续膨胀直至卡死。
     * Upper bound of inheritable leading whitespace in visual columns. Beyond it the whitespace is
     * not indentation (16 levels is already pathological nesting); a long run of leading spaces must
     * not be copied as indentation on every Enter, which inserts masses of spaces and grows the
     * document until it stalls.
     */
    public static final int MAX_INHERIT_COLS = 64;

    private SmartEnter() { }

    /**
     * @param lineText 光标所在行的完整文本 / Full text of the caret's line.
     * @param col 光标行内列 / Caret column within the line.
     * @param style 缩进风格 / Indentation style.
     * @param javaSyntax 是否按 Java 语法规则处理（字符串/注释内传 false） / Whether Java syntax applies (false in strings/comments).
     * @param inBlockComment 光标是否位于块注释内（用于 `* ` 续行） / Whether the caret is inside a block comment (`* ` continuation).
     */
    public static EditorTextOps.Result insert(String lineText, int col, CodeStyle style,
            boolean javaSyntax, boolean inBlockComment) {
        return insert(lineText, col, style, javaSyntax, inBlockComment, inBlockComment);
    }

    /**
     * @param lineStartsInBlockComment 该行是否以块注释进入（剥行尾注释） / Whether the line starts in a block comment (strip the tail).
     */
    public static EditorTextOps.Result insert(String lineText, int col, CodeStyle style,
            boolean javaSyntax, boolean inBlockComment, boolean lineStartsInBlockComment) {
        return insert(lineText, col, style, javaSyntax, inBlockComment, lineStartsInBlockComment,
                null);
    }

    /**
     * 本行是块注释续行时必须用 commentOwnerIndent 当基准：续行里常有 ` * ` 或对齐空格，
     * 拿本行行首空白当缩进基准会得出“多一个空格/多三个”这种错缩进。
     * A continuation line of a block comment must use commentOwnerIndent as its base: such a line
     * often carries ` * ` or alignment spaces, so taking its own leading whitespace as the indent
     * base yields off-by-one or off-by-three indentation.
     *
     * @param commentOwnerIndent 块注释开行的行首空白（即所属代码的缩进） / Leading whitespace of the line that opened the block comment.
     */
    public static EditorTextOps.Result insert(String lineText, int col, CodeStyle style,
            boolean javaSyntax, boolean inBlockComment, boolean lineStartsInBlockComment,
            String commentOwnerIndent) {
        if (style == null) style = new CodeStyle();
        int c = Math.max(0, Math.min(col, lineText.length()));
        String before = lineText.substring(0, c);
        int w = 0;
        while (w < before.length()
                && (before.charAt(w) == ' ' || before.charAt(w) == '\t')) w++;
        String indentText = before.substring(0, w);
        int baseCols = style.visualWidth(indentText);
        if (baseCols > MAX_INHERIT_COLS) {
            // 行首空白过长：视为内容而非缩进，不继承。
            // Leading whitespace too long: treated as content, not inherited.
            indentText = "";
            baseCols = 0;
        }
        String trimmed = before.substring(w).trim();

        // 缩进基准：本行是块注释续行时用“注释起始行的缩进”，其余情况才用本行行首空白。
        // Indent base: the comment's opening-line indent when this line continues a block comment,
        // otherwise this line's own leading whitespace.
        String baseIndentText = indentText;
        if (lineStartsInBlockComment && commentOwnerIndent != null) {
            baseIndentText = commentOwnerIndent;
        }

        if (inBlockComment) {
            // 块注释内回车，两种情况：
            // ① 注释在光标之后已经闭合（如光标停在一行 `/*...*/` 之内，或停在多行注释末行的 `*/` 之后）：
            // 新行是代码行 -> 只给基准缩进，不补 ` * `；
            // ② 注释仍未闭合：续行 `*` 与注释开行对齐 -> 基准缩进 + " * "。
            // 基准缩进取“注释起始行的缩进”（见 commentOwnerIndent），而不是本行行首空白。
            // Enter inside a block comment has two cases:
            // ① the comment already closes after the caret (the caret is inside a one-line `/*...*/`,
            // or after the `*/` of the last line of a multi-line comment): the new line is a code
            // line, so it gets only the base indent and no ` * `;
            // ② the comment is still open: the continuation `*` aligns with the comment's opening
            // line, so the base indent plus " * ".
            // The base indent is the comment's opening-line indent (see commentOwnerIndent), not this
            // line's leading whitespace.
            boolean closedAfterCaret = lineText.indexOf("*/", c) >= 0;
            if (closedAfterCaret) {
                return new EditorTextOps.Result("\n" + baseIndentText, baseIndentText.length(), 0);
            }
            String add;
            if (lineStartsInBlockComment) {
                // 本行已是注释续行：有“注释起始缩进”当基准时对齐到开行的 `*`（基准 + " * "）；
                // 没有基准（旧调用方）时沿用原行为 —— 按本行缩进直接接 `* `。
                // This line already continues a comment: with a comment-start indent as base, align
                // to the opening line's `*` (base + " * "); without a base (older callers) keep the old
                // behavior of appending `* ` after this line's own indent.
                add = (commentOwnerIndent != null) ? " * "
                        : (trimmed.startsWith("/*") ? " * "
                                : (trimmed.startsWith("*") ? "* " : ""));
            } else if (trimmed.startsWith("/*")) {
                add = " * ";
            } else if (trimmed.startsWith("*")) {
                add = "* ";
            } else {
                // 本行注释刚敲到 `/` 之类：只给缩进。
                // The comment on this line just reached `/`: indent only.
                add = "";
            }
            return new EditorTextOps.Result("\n" + baseIndentText + add,
                    baseIndentText.length() + add.length(), 0);
        }

        if (!javaSyntax) {
            return new EditorTextOps.Result("\n" + indentText, indentText.length(), 0);
        }

        // 行尾注释里的 `/`、`*`、`=` 等不算未完成表达式：按词法 token 剥掉注释再判定。
        // A `/`, `*` or `=` inside a trailing comment does not make an unfinished expression: strip comments
        // by lexical token first, then decide.
        String code = CodeText.tail(trimmed, lineStartsInBlockComment);
        int baseIndentCols = style.visualWidth(baseIndentText);
        boolean openBrace = code.endsWith("{");
        if (openBrace) {
            String indent = style.indentOf(baseIndentCols + style.getIndentSize());
            int after = c;
            while (after < lineText.length()
                    && (lineText.charAt(after) == ' ' || lineText.charAt(after) == '\t')) after++;
            boolean between = after < lineText.length() && lineText.charAt(after) == '}';
            if (between) {
                // 空行缩进一层，`}` 另起一行与开行缩进对齐。
                // The empty line takes one more indent level; `}` goes on its own line aligned
                // with the opening line.
                return new EditorTextOps.Result(
                        "\n" + indent + "\n" + baseIndentText, indent.length(), 1);
            }
            return new EditorTextOps.Result("\n" + indent, indent.length(), 0);
        }

        if (isSwitchLabel(code)) {
            String indent = style.indentOf(baseIndentCols + style.getIndentSize());
            return new EditorTextOps.Result("\n" + indent, indent.length(), 0);
        }

        if (continuesExpression(code)) {
            String indent = style.indentOf(baseIndentCols + style.getContinuationIndent());
            return new EditorTextOps.Result("\n" + indent, indent.length(), 0);
        }

        return new EditorTextOps.Result("\n" + baseIndentText, baseIndentText.length(), 0);
    }

    /**
     * switch 标签：case X:、case X ->、default:、default ->（排除三元与标签语句）。
     * switch label: case X:, case X ->, default:, default -> (excluding ternaries and labelled statements).
     */
    static boolean isSwitchLabel(String trimmed) {
        if (trimmed.length() == 0) return false;
        if (trimmed.startsWith("case ") && (trimmed.endsWith(":")
                || trimmed.endsWith("->"))) return true;
        return trimmed.equals("default:") || trimmed.equals("default ->");
    }

    /**
     * 行尾处于未完成的表达式：括号/逗号/运算符/点号。
     * The line ends inside an unfinished expression: bracket, comma, operator or dot.
     */
    static boolean continuesExpression(String trimmed) {
        if (trimmed.length() == 0) return false;
        char last = trimmed.charAt(trimmed.length() - 1);
        if (last == '(' || last == '[' || last == ',' || last == '.') return true;
        if (last == '+' || last == '-' || last == '*' || last == '/' || last == '%') return true;
        if (last == '=' || last == '?' || last == '&' || last == '|') return true;
        if (trimmed.endsWith("&&") || trimmed.endsWith("||") || trimmed.endsWith("->")) return true;
        return false;
    }
}
