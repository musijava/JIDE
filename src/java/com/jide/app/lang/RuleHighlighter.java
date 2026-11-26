package com.jide.app.lang;

import java.util.Arrays;

public final class RuleHighlighter {

    public static final int STATE_NORMAL = 0;
    public static final int STATE_BLOCK_COMMENT = 1;
    public static final int STATE_TEXT_BLOCK = 2;

    private RuleHighlighter() { }

    public static boolean isNonCodeAtColumn(JavaHighlighter.Token[] tokens, int count, int column) {
        int lo = 0, hi = count;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (tokens[mid].end <= column) lo = mid + 1;
            else hi = mid;
        }
        if (lo == count || tokens[lo].start > column) return false;
        int type = tokens[lo].type;
        return type == JavaHighlighter.T_STRING || type == JavaHighlighter.T_CHAR
                || type == JavaHighlighter.T_COMMENT || type == JavaHighlighter.T_JAVADOC;
    }

    /**
     * 检测字形之间的间隙，使用与行绘制相同的已排序 token。
     * Tests the gap between glyphs, using the same sorted tokens as the line painter.
     */
    public static boolean isNonCodeAtCaret(JavaHighlighter.Token[] tokens, int count,
            int startState, int column) {
        // 延续区域拥有第一个间隙，空行也是如此。
        // A continued region owns the first gap, including on an empty line.
        if (column == 0 && startState != STATE_NORMAL) return true;
        int low = 0, high = count;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (tokens[mid].end < column) low = mid + 1;
            else high = mid;
        }
        // 一个间隙可以同时接触两侧相邻的绘制 token(例如 Javadoc 配色切分)。
        // A gap can touch both neighboring paint tokens, for example a Javadoc color split.
        for (int i = low; i < count && tokens[i].start <= column; i++) {
            if (tokens[i].containsNonCodeCaret(column)) return true;
        }
        return false;
    }

    public static JavaHighlighter.LineTokens highlight(CharSequence line,
            boolean startsInBlockComment, JavaHighlighter.Token[] reuse, LanguageSpec spec) {
        return highlightState(line, startsInBlockComment ? STATE_BLOCK_COMMENT : STATE_NORMAL,
                reuse, spec);
    }

    /**
     * Java 文本块使用独立的延续状态；其他语言沿用各自既有规则。
     * Java text blocks use a distinct carry state; other languages keep their existing rules.
     */
    public static JavaHighlighter.LineTokens highlightState(CharSequence line,
            int startState, JavaHighlighter.Token[] reuse, LanguageSpec spec) {
        if ("SQL".equalsIgnoreCase(spec.name))
            return com.jide.app.database.DatabaseSqlLanguage.highlightLine(line, startState, reuse);
        int n = line.length();
        JavaHighlighter.Token[] out = reuse;
        if (out == null) out = new JavaHighlighter.Token[8];
        int count = 0;
        int i = 0;
        boolean javaTextBlocks = "Java".equalsIgnoreCase(spec.name);
        int state = startState == STATE_BLOCK_COMMENT ? STATE_BLOCK_COMMENT
                : startState == STATE_TEXT_BLOCK && javaTextBlocks ? STATE_TEXT_BLOCK : STATE_NORMAL;
        String lc = spec.lineComment, bo = spec.blockOpen, bc = spec.blockClose;
        String dc = spec.docComment, ap = spec.annotationPrefix;

        while (i < n) {
            char c = line.charAt(i);
            if (state == STATE_TEXT_BLOCK) {
                int close = textBlockClose(line, i);
                int end = close < 0 ? n : close + 3;
                out = putNonCode(out, count++, i, end, JavaHighlighter.T_STRING, true, close < 0);
                i = end;
                if (close >= 0) state = STATE_NORMAL;
                continue;
            }
            if (state == STATE_BLOCK_COMMENT) {
                int j = (bc != null) ? indexOfString(line, i, bc) : -1;
                if (j < 0) {
                    out = putNonCode(out, count++, i, n, JavaHighlighter.T_COMMENT, true, true);
                    i = n;
                } else {
                    out = putNonCode(out, count++, i, j + bc.length(), JavaHighlighter.T_COMMENT, true, false);
                    i = j + bc.length();
                    state = STATE_NORMAL;
                }
                continue;
            }
            if (lc != null && matchesAt(line, i, lc)) {
                out = putNonCode(out, count++, i, n, JavaHighlighter.T_COMMENT, false, true);
                i = n;
                continue;
            }
            if (bo != null && matchesAt(line, i, bo)) {
                boolean javadoc = (dc != null && matchesAt(line, i, dc));
                int j = indexOfString(line, i + bo.length(), bc);
                if (j < 0) {
                    if (javadoc) {
                        // 分隔符按普通注释标点处理；
                        // 只有文档正文使用 Javadoc 配色。
                        // Keep the delimiters as ordinary comment punctuation;
                        // only the documentation text receives the Javadoc color.
                        out = putNonCode(out, count++, i, i + bo.length(), JavaHighlighter.T_COMMENT, false, true);
                        out = putNonCode(out, count++, i + bo.length(), n, JavaHighlighter.T_JAVADOC, true, true);
                    } else out = putNonCode(out, count++, i, n, JavaHighlighter.T_COMMENT, false, true);
                    i = n;
                    state = STATE_BLOCK_COMMENT;
                } else {
                    // 文档起始符在同一行就闭合时，
                    // 其全部内容按普通块注释样式着色。
                    // A documentation opener closed on this same line uses the
                    // ordinary block-comment style for its entire contents.
                    out = putNonCode(out, count++, i, j + bc.length(), JavaHighlighter.T_COMMENT, false, false);
                    i = j + bc.length();
                }
                continue;
            }
            if (c == '"') {
                if (javaTextBlocks && matchesAt(line, i, "\"\"\"")) {
                    int close = textBlockClose(line, i + 3);
                    int end = close < 0 ? n : close + 3;
                    out = putNonCode(out, count++, i, end, JavaHighlighter.T_STRING, false, close < 0);
                    i = end;
                    state = close < 0 ? STATE_TEXT_BLOCK : STATE_NORMAL;
                    continue;
                }
                int close = quotedClose(line, i, '"');
                int end = close < 0 ? n : close + 1;
                out = putNonCode(out, count++, i, end, JavaHighlighter.T_STRING, false, close < 0);
                i = end;
                continue;
            }
            if (spec.charLiteral && c == '\'') {
                int close = quotedClose(line, i, '\'');
                int end = close < 0 ? n : close + 1;
                out = putNonCode(out, count++, i, end, JavaHighlighter.T_CHAR, false, close < 0);
                i = end;
                continue;
            }
            if (ap != null && c == ap.charAt(0) && i + 1 < n
                    && Character.isJavaIdentifierStart(line.charAt(i + 1))) {
                int j = i + 2;
                while (j < n && Character.isJavaIdentifierPart(line.charAt(j))) j++;
                out = put(out, count++, i, j, JavaHighlighter.T_ANNOTATION);
                i = j;
                continue;
            }
            if (isNumberStart(line, i, n)) {
                int j = scanNumber(line, i, n);
                out = put(out, count++, i, j, JavaHighlighter.T_NUMBER);
                i = j;
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(line.charAt(j))) j++;
                String word = line.subSequence(i, j).toString();
                out = put(out, count++, i, j,
                        spec.keywords.contains(word) ? JavaHighlighter.T_KEYWORD
                                : JavaHighlighter.T_PLAIN);
                i = j;
                continue;
            }
            // 普通字符连续段
            // A run of ordinary characters.
            int j = i;
            while (j < n) {
                char d = line.charAt(j);
                if (d == '"' || (spec.charLiteral && d == '\'')
                        || (ap != null && d == ap.charAt(0))
                        || Character.isJavaIdentifierStart(d)
                        || (d == '.' && j + 1 < n && isDigit(line.charAt(j + 1)))
                        || (lc != null && matchesAt(line, j, lc))
                        || (bo != null && matchesAt(line, j, bo))) break;
                if (isDigit(d)) break;
                j++;
            }
            if (j > i) {
                out = put(out, count++, i, j, JavaHighlighter.T_PLAIN);
                i = j;
            } else {
                // 孤立边界字符也必须产出 token, 否则该字符不会渲染
                // A lone boundary character must also produce a token, or it is never rendered.
                out = put(out, count++, i, i + 1, JavaHighlighter.T_PLAIN);
                i++;
            }
        }
        return new JavaHighlighter.LineTokens(out, count, state);
    }

    private static JavaHighlighter.Token[] put(JavaHighlighter.Token[] arr, int idx,
            int start, int end, int type) {
        return put(arr, idx, new JavaHighlighter.Token(start, end, type));
    }

    private static JavaHighlighter.Token[] putNonCode(JavaHighlighter.Token[] arr, int idx,
            int start, int end, int type, boolean includesStart, boolean includesEnd) {
        return put(arr, idx, JavaHighlighter.Token.nonCode(start, end, type, includesStart, includesEnd));
    }

    private static JavaHighlighter.Token[] put(JavaHighlighter.Token[] arr, int idx, JavaHighlighter.Token token) {
        if (idx >= arr.length) arr = Arrays.copyOf(arr, Math.max(arr.length * 2, 16));
        arr[idx] = token;
        return arr;
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }

    private static boolean isNumberStart(CharSequence s, int i, int n) {
        char c = s.charAt(i);
        if (isDigit(c)) return true;
        return c == '.' && i + 1 < n && isDigit(s.charAt(i + 1));
    }

    private static int scanNumber(CharSequence s, int i, int n) {
        int j = i;
        if (s.charAt(j) == '0' && j + 1 < n && (s.charAt(j + 1) == 'x' || s.charAt(j + 1) == 'X')) {
            j += 2;
            while (j < n && (isHex(s.charAt(j)) || s.charAt(j) == '_')) j++;
            return j;
        }
        boolean seenDot = false, seenExp = false;
        if (s.charAt(j) == '.') { seenDot = true; j++; }
        while (j < n) {
            char c = s.charAt(j);
            if (isDigit(c) || c == '_') { j++; continue; }
            if (!seenDot && c == '.') { seenDot = true; j++; continue; }
            if (!seenExp && (c == 'e' || c == 'E')) {
                seenExp = true;
                j++;
                if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) j++;
                continue;
            }
            if (c == 'l' || c == 'L' || c == 'd' || c == 'D' || c == 'f' || c == 'F') j++;
            break;
        }
        return j;
    }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static int quotedClose(CharSequence s, int i, char quote) {
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char c = s.charAt(j);
            if (c == '\\') { j = Math.min(n, j + 2); continue; }
            if (c == quote) return j;
            j++;
        }
        return -1;
    }

    /**
     * 转义的首引号会阻止三引号分隔符；成对的反斜杠则相互抵消。
     * An escaped first quote prevents a triple delimiter; paired backslashes cancel.
     */
    private static int textBlockClose(CharSequence source, int from) {
        int n = source.length();
        for (int i = from; i < n;) {
            char c = source.charAt(i);
            if (c == '\\') {
                i = Math.min(n, i + 2);
            } else if (c == '"' && matchesAt(source, i, "\"\"\"")) {
                return i;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static boolean matchesAt(CharSequence s, int i, String pat) {
        if (pat == null || i < 0 || i + pat.length() > s.length()) return false;
        for (int k = 0; k < pat.length(); k++) {
            if (s.charAt(i + k) != pat.charAt(k)) return false;
        }
        return true;
    }

    private static int indexOfString(CharSequence s, int from, String pat) {
        if (pat == null || pat.length() == 0) return -1;
        for (int k = from; k + pat.length() <= s.length(); k++) {
            if (matchesAt(s, k, pat)) return k;
        }
        return -1;
    }
}
