package com.jide.app.editor;

import com.jide.app.lang.JavaHighlighter;

public final class CodeText {

    private CodeText() { }

    /**
     * 行尾注释剥离后的代码尾(trim 过); 无 token 时退化为整行 trim。
     * Code tail after stripping a trailing comment, trimmed; without tokens it falls back to
     * trimming the whole line.
     */
    public static String tail(CharSequence line, JavaHighlighter.Token[] tokens, int count) {
        return line.subSequence(0, codeEnd(line, tokens, count)).toString().trim();
    }

    /**
     * 自行取词法结果(单行场景)。
     * Lexes the line itself; single-line use.
     */
    public static String tail(CharSequence line, boolean startsInBlockComment) {
        JavaHighlighter.LineTokens lt =
                JavaHighlighter.highlight(line, startsInBlockComment, null);
        return tail(line, lt.tokens, lt.count);
    }

    /**
     * 代码区结束位置: 从尾部剥掉"后面只剩空白"的注释 token 链。
     * 注释之后的代码(如 {@code /* c *}{@code / foo();})不算行尾注释, 不剥离。
     * End of the code region: strips the chain of comment tokens that only have blanks after
     * them. Code after a comment, as in {@code /* c *}{@code / foo();}, is not a trailing
     * comment and stays.
     */
    public static int codeEnd(CharSequence line, JavaHighlighter.Token[] tokens, int count) {
        int cut = line.length();
        if (tokens == null) return cut;
        for (int k = count - 1; k >= 0; k--) {
            JavaHighlighter.Token t = tokens[k];
            if (t == null || t.end > cut) continue;
            // 已剥离区域与 token 之间有代码。
            // Code sits between the stripped region and this token.
            if (!isBlank(line, t.end, cut)) break;
            if (t.type == JavaHighlighter.T_COMMENT
                    || t.type == JavaHighlighter.T_JAVADOC) {
                cut = t.start;
                continue;
            }
            // 空白 token: 继续往前剥。
            // Blank token: keep stripping backwards.
            if (isBlank(line, t.start, t.end)) continue;
            break; // 真正的代码 token / A real code token
        }
        return cut;
    }

    /**
     * 代码区净花括号增量: 跳过注释/字符串/字符字面量 token。
     * Net brace delta of the code region; comment, string and char-literal tokens are
     * skipped.
     */
    public static int braceDelta(CharSequence line, JavaHighlighter.Token[] tokens, int count) {
        int delta = 0;
        int i = 0;
        int n = line.length();
        for (int k = 0; k <= count; k++) {
            int stop = (k < count && tokens[k] != null) ? tokens[k].start : n;
            for (; i < stop && i < n; i++) {
                char c = line.charAt(i);
                if (c == '{') delta++;
                else if (c == '}') delta--;
            }
            if (k < count && tokens[k] != null) {
                JavaHighlighter.Token t = tokens[k];
                if (t.type == JavaHighlighter.T_COMMENT || t.type == JavaHighlighter.T_JAVADOC
                        || t.type == JavaHighlighter.T_STRING
                        || t.type == JavaHighlighter.T_CHAR) {
                    if (t.end > i) i = t.end;
                }
            }
        }
        return delta;
    }

    /**
     * 自行取词法结果(单行场景)。
     * Lexes the line itself; single-line use.
     */
    public static int braceDelta(CharSequence line, boolean startsInBlockComment) {
        JavaHighlighter.LineTokens lt =
                JavaHighlighter.highlight(line, startsInBlockComment, null);
        return braceDelta(line, lt.tokens, lt.count);
    }

    private static boolean isBlank(CharSequence s, int from, int to) {
        for (int i = from; i < to && i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }
}
