package com.jide.app.editor;

import com.jide.app.lang.JavaHighlighter;
import java.util.ArrayList;

public final class IndentFormatter {

    private IndentFormatter() { }

    /**
     * @param lines 各行文本(不含换行符); 块注释状态由本方法自行扫描跟踪 / Line texts without newlines; block-comment state is tracked here
     */
    public static String[] reindent(String[] lines, CodeStyle style, boolean javaSyntax) {
        if (lines == null) return null;
        CodeStyle st = (style == null) ? new CodeStyle() : style;
        int n = lines.length;
        String[] out = new String[n];
        int[] bareIndent = javaSyntax ? BareControlIndent.compute(lines) : new int[n];
        int depth = 0;
        ArrayList<CaseFrame> cases = new ArrayList<CaseFrame>();
        boolean prevContinues = false;
        boolean prevEndsLambdaArrow = false;
        boolean prevWasLabel = false;
        // 上一行结束时仍在块注释内(来自词法扫描)。
        // Still inside a block comment when the previous line ended, per the lexer.
        boolean inBlock = false;
        int commentIndentCols = 0;    // 块注释起始行的缩进列 / Indent column where the block comment starts
        for (int i = 0; i < n; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            JavaHighlighter.LineTokens lt = JavaHighlighter.highlight(line, inBlock, null);
            if (inBlock) {
                // 块注释内部: 行首 '*' 对齐到注释起始缩进 +1, 其余原样保留
                // Inside a block comment a leading '*' aligns one column past the comment's
                // indent, and the rest stays as written.
                if (trimmed.length() == 0) out[i] = "";
                else if (trimmed.charAt(0) == '*') {
                    out[i] = st.indentOf(commentIndentCols + 1) + trimmed;
                } else {
                    out[i] = line;
                }
                inBlock = lt.endsInBlockComment;
                // 注释结束的同一行后面可能还有代码。
                // 这些代码的括号与续行状态仍会影响后续行。
                // A closing comment may be followed by code on this same line.
                // Its braces and continuation state still affect later lines.
                if (!inBlock && javaSyntax) {
                    int commentEnd = lt.count > 0 ? lt.tokens[0].end : line.length();
                    String suffix = CodeText.tail(line.subSequence(commentEnd, line.length()), false);
                    boolean bracedLabel = isBracedSwitchLabel(suffix);
                    boolean label = SmartEnter.isSwitchLabel(suffix) || bracedLabel;
                    if (label) {
                        while (!cases.isEmpty()
                                && depth < cases.get(cases.size() - 1).labelDepth) {
                            cases.remove(cases.size() - 1);
                        }
                        CaseFrame frame = !cases.isEmpty()
                                && depth == cases.get(cases.size() - 1).labelDepth
                                ? cases.get(cases.size() - 1) : new CaseFrame(depth);
                        if (cases.isEmpty() || cases.get(cases.size() - 1) != frame) {
                            cases.add(frame);
                        }
                        frame.directBlockOpen = bracedLabel;
                        frame.directBlockDepth = depth + 1;
                    }
                    depth += CodeText.braceDelta(line, lt.tokens, lt.count);
                    if (depth < 0) depth = 0;
                    for (CaseFrame frame : cases) {
                        if (frame.directBlockOpen && depth < frame.directBlockDepth) {
                            frame.directBlockOpen = false;
                        }
                    }
                    prevContinues = SmartEnter.continuesExpression(suffix);
                    prevEndsLambdaArrow = prevContinues && suffix.endsWith("->") && !label;
                    prevWasLabel = label;
                } else {
                    prevContinues = false;
                    prevEndsLambdaArrow = false;
                    prevWasLabel = false;
                }
                continue;
            }
            if (trimmed.length() == 0) {
                out[i] = "";
                prevContinues = false;
                prevEndsLambdaArrow = false;
                continue;
            }
            // 行尾注释剥离后再判定结构(注释里的 / * = 不算运算符)
            // 注意: token 偏移属于整行, 必须用 line 而非 trimmed 查找(否则行首缩进会错位)
            // Structure is judged after stripping the trailing comment, so / * = inside a
            // comment are not operators. Token offsets are line-relative, so look them up in
            // line rather than trimmed, or leading indentation shifts every match.
            String code = CodeText.tail(line, lt.tokens, lt.count);
            boolean closes = javaSyntax && code.startsWith("}");
            int lineDepth = depth - (closes ? 1 : 0);
            if (lineDepth < 0) lineDepth = 0;
            boolean bracedLabel = javaSyntax && isBracedSwitchLabel(code);
            boolean label = javaSyntax && (SmartEnter.isSwitchLabel(code) || bracedLabel);
            // 每个活跃的 switch 标签贡献一级缩进；遍历嵌套 switch 时外层 case 体保持活跃。
            // 以 '{' 开头的 case 体，其缩进取自该花括号，直到那一层块闭合。
            // Each active switch label contributes one level. Keep outer case bodies
            // active while traversing a nested switch. A case body starting with '{'
            // gets its indentation from the brace until that particular block closes.
            while (!cases.isEmpty() && lineDepth < cases.get(cases.size() - 1).labelDepth) {
                cases.remove(cases.size() - 1);
            }
            CaseFrame own = label && !cases.isEmpty()
                    && lineDepth == cases.get(cases.size() - 1).labelDepth
                    ? cases.get(cases.size() - 1) : null;
            int caseLevels = 0;
            for (CaseFrame frame : cases) {
                if (frame == own) continue; // 标签不含自身主体层级 / Label excludes its own body level
                if (frame.directBlockOpen && (lineDepth >= frame.directBlockDepth
                        || closes && depth == frame.directBlockDepth)) continue;
                caseLevels++;
            }
            if (label) {
                if (own == null) {
                    own = new CaseFrame(lineDepth);
                    cases.add(own);
                }
                own.directBlockOpen = bracedLabel;
                own.directBlockDepth = lineDepth + 1;
            }
            int cols = (lineDepth + caseLevels + bareIndent[i]) * st.getIndentSize();
            // 标签行本身不续行, 标签的下一行也不是续行(否则 '->' 会被当成运算符)
            // The label line itself is not a continuation, and neither is the line after a
            // label, or '->' would be read as an operator.
            if (prevContinues && !label && !prevWasLabel
                    && !(prevEndsLambdaArrow && code.startsWith("{"))) {
                cols += st.getContinuationIndent();
            }
            out[i] = st.indentOf(cols) + trimmed;

            if (javaSyntax) depth += CodeText.braceDelta(line, lt.tokens, lt.count);
            if (depth < 0) depth = 0;
            for (CaseFrame frame : cases) {
                if (frame.directBlockOpen && depth < frame.directBlockDepth) {
                    frame.directBlockOpen = false;
                }
            }
            inBlock = lt.endsInBlockComment;
            if (inBlock) commentIndentCols = cols;
            prevContinues = javaSyntax && SmartEnter.continuesExpression(code);
            prevEndsLambdaArrow = prevContinues && code.endsWith("->") && !label;
            prevWasLabel = label;
        }
        return out;
    }

    private static boolean isBracedSwitchLabel(String code) {
        if (!code.endsWith("{")) return false;
        return SmartEnter.isSwitchLabel(code.substring(0, code.length() - 1).trim());
    }

    private static final class CaseFrame {
        final int labelDepth;
        int directBlockDepth;
        boolean directBlockOpen;
        CaseFrame(int labelDepth) { this.labelDepth = labelDepth; }
    }

    /**
     * 单行净花括号增量(便捷入口: 自行取词法结果)。
     * Net brace delta of one line; convenience entry that lexes the line itself.
     */
    public static int braceDelta(CharSequence s, boolean startsInBlock) {
        return CodeText.braceDelta(s, startsInBlock);
    }

    /**
     * 只靠花括号深度认不出无花括号控制语句的语句体。
     * 这里扫描词法代码、跳过注释与字面量，标出每个此类语句体占用的行。
     * 递归解析语句即可处理嵌套的 if/else。
     * Brace depth alone cannot identify the body of an unbraced control statement.
     * Scan lexical code, skipping comments and literals, and mark the lines occupied
     * by each such body. Parsing statements recursively handles nested if/else.
     */
    private static final class BareControlIndent {
        private final ArrayList<SyntaxToken> tokens = new ArrayList<SyntaxToken>();
        private final int[] levels;
        private final boolean[] visited;

        private BareControlIndent(String[] lines) {
            levels = new int[lines.length];
            boolean inBlock = false;
            for (int line = 0; line < lines.length; line++) {
                String source = lines[line];
                JavaHighlighter.LineTokens lt = JavaHighlighter.highlight(source, inBlock, null);
                char[] code = source.toCharArray();
                for (int t = 0; t < lt.count; t++) {
                    JavaHighlighter.Token token = lt.tokens[t];
                    if (token.type == JavaHighlighter.T_COMMENT
                            || token.type == JavaHighlighter.T_JAVADOC
                            || token.type == JavaHighlighter.T_STRING
                            || token.type == JavaHighlighter.T_CHAR) {
                        for (int pos = token.start; pos < token.end; pos++) code[pos] = ' ';
                    }
                }
                for (int pos = 0; pos < code.length; ) {
                    char ch = code[pos];
                    if (Character.isWhitespace(ch)) { pos++; continue; }
                    int start = pos++;
                    if (Character.isJavaIdentifierStart(ch)) {
                        while (pos < code.length && Character.isJavaIdentifierPart(code[pos])) pos++;
                    } else if (Character.isDigit(ch)) {
                        while (pos < code.length && Character.isJavaIdentifierPart(code[pos])) pos++;
                    }
                    tokens.add(new SyntaxToken(new String(code, start, pos - start), line));
                }
                inBlock = lt.endsInBlockComment;
            }
            visited = new boolean[tokens.size()];
        }

        static int[] compute(String[] lines) {
            BareControlIndent parser = new BareControlIndent(lines);
            for (int i = 0; i < parser.tokens.size(); i++) {
                if (parser.visited[i]) continue;
                String word = parser.word(i);
                if (word.equals("if") || word.equals("for") || word.equals("while")
                        || word.equals("do")) parser.statement(i, 0);
            }
            return parser.levels;
        }

        private String word(int i) {
            return i < tokens.size() ? tokens.get(i).text : "";
        }

        private int line(int i) {
            return tokens.get(i).line;
        }

        private int statement(int start, int nesting) {
            if (start >= tokens.size()) return start;
            // 未完成的文档可能带有任意深度的嵌套。
            // Incomplete documents may contain arbitrary nesting.
            if (nesting > 256) return simpleStatement(start);
            String word = word(start);
            if (word.equals("{")) return afterMatching(start, "{", "}");
            if (word.equals("if")) return ifStatement(start, nesting);
            if (word.equals("for") || word.equals("while"))
                return loopStatement(start, nesting);
            if (word.equals("do")) return doStatement(start, nesting);
            if (word.equals("try")) return tryStatement(start);
            if (word.equals("switch") || word.equals("synchronized"))
                return blockStatement(start);
            return simpleStatement(start);
        }

        private int ifStatement(int start, int nesting) {
            visited[start] = true;
            if (!word(start + 1).equals("(")) return simpleStatement(start);
            int body = afterMatching(start + 1, "(", ")");
            if (body >= tokens.size()) return body;
            int end = statement(body, nesting + 1);
            markBody(body, end, line(body - 1));
            if (word(end).equals("else")) {
                int other = end + 1;
                int afterElse = statement(other, nesting + 1);
                markBody(other, afterElse, line(end));
                return afterElse;
            }
            return end;
        }

        private int loopStatement(int start, int nesting) {
            visited[start] = true;
            if (!word(start + 1).equals("(")) return simpleStatement(start);
            int body = afterMatching(start + 1, "(", ")");
            if (body >= tokens.size()) return body;
            int end = statement(body, nesting + 1);
            markBody(body, end, line(body - 1));
            return end;
        }

        private int doStatement(int start, int nesting) {
            visited[start] = true;
            int body = start + 1;
            int end = statement(body, nesting + 1);
            markBody(body, end, line(start));
            if (word(end).equals("while") && word(end + 1).equals("(")) {
                visited[end] = true; // while 结束该 do 语句 / The while ends this do statement.
                end = afterMatching(end + 1, "(", ")");
                if (word(end).equals(";")) end++;
            }
            return end;
        }

        private void markBody(int start, int end, int headerLine) {
            if (start >= tokens.size() || end <= start || word(start).equals("{")) return;
            if (line(start) <= headerLine) return;
            int last = line(Math.min(end, tokens.size()) - 1);
            for (int i = headerLine + 1; i <= last; i++) levels[i]++;
        }

        private int tryStatement(int start) {
            int i = start + 1;
            if (word(i).equals("(")) i = afterMatching(i, "(", ")");
            if (!word(i).equals("{")) return simpleStatement(start);
            i = afterMatching(i, "{", "}");
            while (word(i).equals("catch")) {
                i++;
                if (word(i).equals("(")) i = afterMatching(i, "(", ")");
                if (!word(i).equals("{")) break;
                i = afterMatching(i, "{", "}");
            }
            if (word(i).equals("finally") && word(i + 1).equals("{"))
                i = afterMatching(i + 1, "{", "}");
            return i;
        }

        private int blockStatement(int start) {
            int i = start + 1;
            if (word(i).equals("(")) i = afterMatching(i, "(", ")");
            return word(i).equals("{") ? afterMatching(i, "{", "}")
                    : simpleStatement(start);
        }

        private int simpleStatement(int start) {
            int parens = 0, brackets = 0;
            for (int i = start; i < tokens.size(); i++) {
                String s = word(i);
                if (s.equals("(")) parens++;
                else if (s.equals(")")) { if (parens == 0) return i; parens--; }
                else if (s.equals("[")) brackets++;
                else if (s.equals("]")) { if (brackets > 0) brackets--; }
                else if (parens == 0 && brackets == 0) {
                    if (s.equals(";")) return i + 1;
                    if (s.equals("}")) return i;
                    if (s.equals("{")) {
                        int after = afterMatching(i, "{", "}");
                        // 局部类型声明在其闭合花括号处结束。
                        // Local type declarations end at their closing brace.
                        String first = word(start);
                        if (first.equals("class") || first.equals("interface")
                                || first.equals("enum") || first.equals("record")) return after;
                        i = after - 1;
                    }
                }
            }
            return tokens.size();
        }

        private int afterMatching(int start, String open, String close) {
            int depth = 0;
            for (int i = start; i < tokens.size(); i++) {
                String s = word(i);
                if (s.equals(open)) depth++;
                else if (s.equals(close)) {
                    depth--;
                    if (depth == 0) return i + 1;
                }
            }
            return tokens.size();
        }
    }

    private static final class SyntaxToken {
        final String text;
        final int line;
        SyntaxToken(String text, int line) {
            this.text = text;
            this.line = line;
        }
    }
}
