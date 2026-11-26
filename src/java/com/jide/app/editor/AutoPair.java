package com.jide.app.editor;

import java.util.ArrayList;
import java.util.List;

public final class AutoPair {

    /**
     * 需要展开骨架的语句头关键字(都以"括号头"开始)
     * Statement-head keywords whose skeleton expands; each starts with a parenthesized header.
     */
    private static final String[] HEAD_KEYWORDS = { "if", "while", "for", "switch", "catch",
        "synchronized" };

    /**
     * `else if`: 与 `if` 同形(括号头 + 体), 只是带 `else ` 前缀
     * `else if` has the `if` shape (parenthesized header plus body) with an `else ` prefix.
     */
    public static final String ELSE_IF = "else if";

    /**
     * 只展开 `{}` 体、没有括号头的关键字(光标落在花括号内那行)
     * Keywords that expand only a `{}` body without a parenthesized header; the caret lands
     * on the line inside the braces.
     */
    private static final String[] BLOCK_KEYWORDS = { "else", "try" };

    public static final class Skeleton {
        public final String text;
        public final int caretLine;
        public final int caretCol;
        Skeleton(String text, int caretLine, int caretCol) {
            this.text = text;
            this.caretLine = caretLine;
            this.caretCol = caretCol;
        }
    }

    private AutoPair() { }

    /**
     * 该候选文本是否需要展开骨架(语句头关键字 / `else if` / `else`)
     * Whether this candidate text expands a skeleton: a statement-head keyword, `else if`
     * or `else`.
     */
    public static boolean isHeadKeyword(String word) {
        if (word == null) return false;
        if (ELSE_IF.equals(word)) return true;
        for (String k : HEAD_KEYWORDS) if (k.equals(word)) return true;
        for (String k : BLOCK_KEYWORDS) if (k.equals(word)) return true;
        return false;
    }

    /**
     * 补全后成为后续表达式/类型前缀的关键字。
     * Keywords whose completion is a prefix for the following expression or type.
     */
    public static boolean needsTrailingSpace(String word) {
        if (word == null) return false;
        return "return".equals(word) || "new".equals(word) || "throw".equals(word)
                || "case".equals(word) || "instanceof".equals(word)
                || "extends".equals(word) || "implements".equals(word)
                || "import".equals(word) || "package".equals(word)
                || "assert".equals(word) || "yield".equals(word);
    }

    /**
     * 生成展开骨架。indentCols = 关键字所在行行首空白折算成列的宽度(即该语句的缩进列数),
     * 空体行缩进一层, 收尾的 `}` 与语句对齐。
     * Build the expanded skeleton. indentCols is the width in columns of the leading whitespace
     * of the keyword's line, that is the indentation of the statement; the empty body line is
     * indented one level and the closing `}` aligns with the statement.
     */
    public static Skeleton skeleton(String keyword, int indentCols, CodeStyle style) {
        if (!isHeadKeyword(keyword)) return null;
        if (style == null) style = new CodeStyle();
        int base = Math.max(0, indentCols);
        String bodyIndent = style.indentOf(base + style.getIndentSize());
        String closeIndent = style.indentOf(base);
        if (isBlockOnly(keyword)) {
            // `else { ... }`: 没有括号头, 光标落在花括号内那行(该行已带缩进)
            // `else { ... }` has no parenthesized header; the caret lands on the line inside the
            // braces, which already carries the indentation.
            String text = keyword + " {\n" + bodyIndent + "\n" + closeIndent + "}";
            return new Skeleton(text, 1, bodyIndent.length());
        }
        String text = keyword + " () {\n" + bodyIndent + "\n" + closeIndent + "}";
        return new Skeleton(text, 0, keyword.length() + 2);   // `kw (` 之后 / Right after `kw (`.
    }

    private static boolean isBlockOnly(String word) {
        for (String k : BLOCK_KEYWORDS) if (k.equals(word)) return true;
        return false;
    }
}
