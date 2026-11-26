package com.jide.app.lang;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;

public final class JavaLexer {

    /** token 类别(供档 2 解析器复用) / Token kinds, reused by the stage-2 parser. */
    public static final int T_EOF = 0;
    public static final int T_IDENT = 1;
    public static final int T_KEYWORD = 2;
    public static final int T_NUMBER = 3;
    public static final int T_STRING = 4;
    public static final int T_CHAR = 5;
    public static final int T_COMMENT = 6;
    public static final int T_OP = 7;

    public static final class Token {
        public final int start;
        public final int end;
        public final int kind;
        public Token(int start, int end, int kind) {
            this.start = start;
            this.end = end;
            this.kind = kind;
        }
    }

    public static final class Diag {
        public final int start;
        public final int end;
        public final String message;
        public Diag(int start, int end, String message) {
            this.start = start;
            this.end = end;
            this.message = message;
        }
    }

    public static final String MSG_HEX = "Invalid hex literal number";
    public static final String MSG_BIN =
            "Invalid binary literal number (only '0' and '1' are expected)";
    public static final String MSG_OCT = "Invalid octal literal number";
    public static final String MSG_FLOAT = "Invalid float literal number";
    public static final String MSG_NUMBER = "Invalid number literal";
    public static final String MSG_UNDERSCORE = "Underscores have to be located within digits";
    public static final String MSG_CHAR = "Invalid character constant";
    public static final String MSG_STRING = "String literal is not properly closed by a double-quote";
    public static final String MSG_ESCAPE =
            "Invalid escape sequence (valid ones are  \\b  \\t  \\n  \\f  \\r  \\\"  \\'  \\\\ )";
    public static final String MSG_UNICODE = "Invalid unicode";
    public static final String MSG_COMMENT_END = "Unexpected end of comment";
    public static final String MSG_BAD_CHAR = "Syntax error on token \"Invalid Character\", delete this token";
    public static final String MSG_UNDERSCORE_IDENT =
            "'_' should not be used as an identifier, since it is a reserved keyword from source level 1.8 on";
    public static final String MSG_DOTS = "Invalid token \"..\", delete this token";

    private final String src;
    private final int len;
    private final boolean recoverLiterals;
    private final List<Diag> diags = new ArrayList<Diag>();
    private int pos;

    private JavaLexer(String src, boolean recoverLiterals) {
        this.src = src;
        this.len = src.length();
        this.recoverLiterals = recoverLiterals;
    }

    /**
     * 全部 token(含注释); 词法错误处按最长可识别片段收尾, 保证不丢后续 token
     * Every token including comments; at a lexical error, stop at the longest recognizable
     * fragment so later tokens are not lost.
     */
    public static List<Token> tokenize(String src) {
        TokenCursor cursor = new TokenCursor(src);
        List<Token> tokens = new ArrayList<Token>();
        Token token;
        do {
            token = cursor.next();
            tokens.add(token);
        } while (token.kind != T_EOF);
        return tokens;
    }

    public static final class TokenCursor {
        private final JavaLexer lexer;

        public TokenCursor(String source) {
            this(source, 0);
        }

        /**
         * 从已知的 token 边界开始, 使用常规词法状态。
         * Start at a known token boundary with normal lexical state.
         */
        public TokenCursor(String source, int offset) {
            this(source, offset, false);
        }

        /**
         * 编辑器恢复模式下, 畸形的行字面量不会遮蔽其后的 Java 代码。
         * In editor recovery mode, a malformed line literal does not hide later Java code.
         */
        public TokenCursor(String source, int offset, boolean recoverLiterals) {
            lexer = new JavaLexer(source == null ? "" : source, recoverLiterals);
            if (offset < 0 || offset > lexer.len) throw new IndexOutOfBoundsException();
            lexer.pos = offset;
        }

        public Token next() {
            return lexer.nextToken();
        }

        /**
         * 若下一个 token 从 offset 或更后开始, 返回 EOF。
         * Returns EOF if the next token would begin at or beyond offset.
         */
        public Token nextBefore(int offset) {
            return lexer.nextToken(offset);
        }
    }

    /** 词法诊断(绝对偏移 + 措辞) / Lexical diagnostics with absolute offsets and wording. */
    public static List<Diag> analyze(String src) {
        JavaLexer lx = new JavaLexer(src == null ? "" : src, false);
        lx.unicodeEscapes();
        while (lx.nextToken().kind != T_EOF) { }
        return lx.diags;
    }

    /**
     * 词法诊断 → 诊断条目(供诊断管线统一使用)
     * Lexical diagnostics to diagnostic entries, for the shared diagnostics pipeline.
     */
    public static List<EcjDiagnosticsCore.Entry> problems(String src) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        for (Diag d : analyze(src)) out.add(new EcjDiagnosticsCore.Entry(d.start, d.end, d.message));
        return out;
    }

    private Token nextToken() {
        return nextToken(len);
    }

    private Token nextToken(int startLimit) {
        int limit = Math.min(len, startLimit);
        while (pos < limit) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\u000B') {
                pos++;
                continue;
            }
            if (c == '/' && pos + 1 < len && src.charAt(pos + 1) == '/') {
                int s = pos;
                while (pos < len && src.charAt(pos) != '\n') pos++;
                return new Token(s, pos, T_COMMENT);
            }
            if (c == '/' && pos + 1 < len && src.charAt(pos + 1) == '*') {
                return comment();
            }
            if (c == '"') return string();
            if (c == '\'') return charLiteral();
            if (isDigit(c)) return number();
            if (isIdentStart(c)) return identifier();
            if (c == '.' && nextIsDigit(pos + 1)) {
                // .5 / .5f / .5e-3(合法 double 字面量; 1.2.3 会切成两个相邻字面量)
                // .5 / .5f / .5e-3 are valid double literals; 1.2.3 splits into two adjacent literals.
                return leadingDotFloat();
            }
            String op = matchOperator(pos);
            if (op != null) {
                int start = pos;
                pos += op.length();
                return new Token(start, pos, T_OP);
            }
            // 非法字符: # ` \ 等(单个字符报告, 与 ECJ 同区间)
            // Invalid character such as #, backtick or backslash; one character per report, same range as ECJ.
            diags.add(new Diag(pos, pos + 1, MSG_BAD_CHAR));
            int start = pos++;
            return new Token(start, pos, T_OP);
        }
        return new Token(pos, pos, T_EOF);
    }

    /**
     * JLS 3.3: 反斜杠 u 的 unicode 转义在词法之前处理, 形式不合法即报 Invalid unicode(注释里同样成立)
     * JLS 3.3: a backslash-u unicode escape is processed before lexing, and a malformed form
     * reports Invalid unicode, inside comments as well.
     */
    private void unicodeEscapes() {
        int i = 0;
        while (i < len) {
            if (src.charAt(i) != '\\') { i++; continue; }
            int j = i + 1;
            while (j < len && src.charAt(j) == 'u') j++;
            // 不是反斜杠 u 开头(词法转义)
            // Not a backslash u prefix; a lexical escape.
            if (j == i + 1) { i++; continue; }
            int hex = 0;
            int k = j;
            while (k < len && hex < 4 && isHex(src.charAt(k))) { k++; hex++; }
            if (hex < 4) {
                int end = Math.min(len, k + 1);
                diags.add(new Diag(i, end, MSG_UNICODE));
                i = end;
                continue;
            }
            i = k;
        }
    }

    private Token comment() {
        int s = pos;
        pos += 2;
        while (pos < len) {
            if (src.charAt(pos) == '*' && pos + 1 < len && src.charAt(pos + 1) == '/') {
                pos += 2;
                return new Token(s, pos, T_COMMENT);
            }
            pos++;
        }
        diags.add(new Diag(s, len, MSG_COMMENT_END));
        return new Token(s, len, T_COMMENT);
    }

    private Token string() {
        int s = pos;
        if (recoverLiterals && src.startsWith("\"\"\"", s)) {
            pos += 3;
            while (pos < len) {
                if (src.startsWith("\"\"\"", pos)) {
                    pos += 3;
                    break;
                }
                if (src.charAt(pos++) == '\\' && pos < len) pos++;
            }
            return new Token(s, pos, T_STRING);
        }
        pos++; // 开引号 / Opening quote.
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == '\\') {
                int esc = pos;
                pos++;
                if (!escape()) { /* 已在 escape() 内报错 / Already reported inside escape(). */ }
                // 保险: 非法转义也至少前进一格
                // Safety net: an invalid escape still advances at least one character.
                if (pos <= esc + 1 && pos < len) pos++;
                continue;
            }
            if (c == '"') {
                pos++;
                return new Token(s, pos, T_STRING);
            }
            if (c == '\n') {
                if (recoverLiterals) return new Token(s, pos, T_STRING);
                break;
            }
            pos++;
        }
        // 未闭合: 与 ECJ 一致, 划到文件末尾并停止扫描(其后内容都在这段"字符串"里)
        // Unclosed: as in ECJ, extend to the end of the file and stop scanning, so that the rest
        // stays inside this "string".
        diags.add(new Diag(s, len, MSG_STRING));
        pos = len;
        return new Token(s, len, T_STRING);
    }

    private Token charLiteral() {
        int s = pos;
        int contentStart = pos + 1;
        int i = contentStart;
        boolean closed = false;
        int contentChars = 0;
        while (i < len) {
            char c = src.charAt(i);
            if (c == '\n') break;
            if (c == '\\') {
                int before = i;
                // 指向反斜杠之后的字符(escape 以此为起点)
                // Points at the character after the backslash; escape() starts there.
                pos = before + 1;
                i = before + 1;
                escape();
                i = pos;
                // 非法转义也至少前进一格
                // An invalid escape still advances at least one character.
                if (i <= before + 1) i = before + 2;
                contentChars++;
                continue;
            }
            if (c == '\'') { closed = true; break; }
            contentChars++;
            i++;
        }
        if (!closed) {
            // 与 ECJ 同区间: 划「开引号 + 首个内容字符」(多于一个内容字符也只看首个)
            // Same range as ECJ: the opening quote plus the first content character, and only the
            // first one even when more content characters follow.
            int firstEnd = contentStart;
            if (firstEnd < len && src.charAt(firstEnd) == '\\') {
                firstEnd = Math.min(len, firstEnd + 2);
            } else if (firstEnd < len) {
                firstEnd++;
            }
            int end = Math.min(len, Math.max(firstEnd, s + 2));
            diags.add(new Diag(s, end, MSG_CHAR));
            pos = end;
            return new Token(s, end, T_CHAR);
        }
        int end = i + 1;
        if (contentChars != 1) diags.add(new Diag(s, end, MSG_CHAR));
        pos = end;
        return new Token(s, end, T_CHAR);
    }

    /**
     * 校验当前位置(指向反斜杠后的字符)开始的转义; 返回是否合法, 并把 pos 推到转义之后
     * Validate the escape that starts at the current position (the character after the backslash);
     * return whether it is valid and advance pos past the escape.
     */
    private boolean escape() {
        if (pos >= len) return false;
        char c = src.charAt(pos);
        if (c == 'b' || c == 't' || c == 'n' || c == 'f' || c == 'r' || c == '"' || c == '\''
                || c == '\\') {
            pos++;
            return true;
        }
        // unicode 转义(合法性已由 unicodeEscapes() 统一校验)
        // unicode escape; validity is checked centrally by unicodeEscapes().
        if (c == 'u') {
            pos++;
            for (int n = 0; n < 4 && pos < len && isHex(src.charAt(pos)); n++) pos++;
            return true;
        }
        if (c >= '0' && c <= '7') { // 八进制转义 \0 .. \377 / Octal escape \0 .. \377.
            int n = 0;
            while (pos < len && n < 3 && src.charAt(pos) >= '0' && src.charAt(pos) <= '7') {
                pos++;
                n++;
            }
            return true;
        }
        // 非法转义: 划「反斜杠 + 该字符」, 与 ECJ 的区间一致
        // Invalid escape: the range covers the backslash and that character, as in ECJ.
        diags.add(new Diag(pos - 1, Math.min(len, pos + 1), MSG_ESCAPE));
        pos++;
        return false;
    }

    /**
     * 前导点浮点字面量: .5 / .5f / .5e-3(合法写法, 必须识别为浮点, 否则后缀会被当成非法紧跟标识符)
     * Leading-dot float literal: .5 / .5f / .5e-3 are legal and must be read as floats, otherwise
     * the suffix is taken as an illegal adjacent identifier.
     */
    private Token leadingDotFloat() {
        int s = pos;
        pos++; // 点 / Dot.
        digits(10);
        if (badUnderscore) diags.add(new Diag(s, pos, MSG_UNDERSCORE));
        exponent();
        suffix(true);
        // 数字后紧跟标识符在语法层处理。
        // An identifier directly after a number is handled in the syntax layer.
        return new Token(s, pos, T_NUMBER);
    }

    /**
     * 指数部分(含符号校验), 无数字则报 Invalid float literal number
     * Exponent part, including the sign check; reports Invalid float literal number when no digit
     * follows.
     */
    private void exponent() {
        if (pos >= len) return;
        char e = src.charAt(pos);
        if (e != 'e' && e != 'E') return;
        pos++;
        if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
        int before = pos;
        digits(10);
        if (pos == before) diags.add(new Diag(before - 1, Math.min(len, pos + 1), MSG_FLOAT));
    }

    private Token identifier() {
        int s = pos;
        while (pos < len && isIdentPart(src.charAt(pos))) pos++;
        String name = src.substring(s, pos);
        if ("_".equals(name)) diags.add(new Diag(s, pos, MSG_UNDERSCORE_IDENT));
        return new Token(s, pos, KEYWORDS.contains(name) ? T_KEYWORD : T_IDENT);
    }

    private Token number() {
        int s = pos;
        boolean ok = true;
        boolean isFloat = false;
        if (src.charAt(pos) == '0' && pos + 1 < len
                && (src.charAt(pos + 1) == 'x' || src.charAt(pos + 1) == 'X')) {
            pos += 2;
            int before = pos;
            ok = digits(16) && pos > before;
            if (!ok) diags.add(new Diag(s, pos, MSG_HEX));
            else if (badUnderscore) diags.add(new Diag(s, pos, MSG_UNDERSCORE));
            suffix(false);
            return numberToken(s);
        }
        if (src.charAt(pos) == '0' && pos + 1 < len
                && (src.charAt(pos + 1) == 'b' || src.charAt(pos + 1) == 'B')) {
            pos += 2;
            int before = pos;
            ok = digits(2) && pos > before;
            if (!ok) diags.add(new Diag(s, pos, MSG_BIN));
            else if (badUnderscore) diags.add(new Diag(s, pos, MSG_UNDERSCORE));
            suffix(false);
            return numberToken(s);
        }
        // 十进制 / 八进制(前导 0) / 浮点
        // Decimal, octal (leading 0) or float.
        boolean leadingZero = src.charAt(pos) == '0';
        digits(10);
        if (badUnderscore) { diags.add(new Diag(s, pos, MSG_UNDERSCORE)); ok = false; }
        if (pos < len && src.charAt(pos) == '.') {
            isFloat = true;
            pos++;
            digits(10);
            if (badUnderscore) { diags.add(new Diag(s, pos, MSG_UNDERSCORE)); ok = false; }
        }
        if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            isFloat = true;
            int beforeDiag = diags.size();
            exponent();
            // 1e / 1.0e: 与 ECJ 同区间(从字面量开头起)
            // 1e / 1.0e: same range as ECJ, starting at the beginning of the literal.
            if (diags.size() > beforeDiag) {
                diags.remove(diags.size() - 1);
                diags.add(new Diag(s, Math.min(len, pos + 1), MSG_FLOAT));
                ok = false;
            }
        }
        if (isFloat) suffix(true);
        else {
            suffix(false);
            if (leadingZero && !isFloat) {
                // 八进制出现 8/9: ECJ 报 out of range, 这里给词法级措辞
                // Octal digits 8 and 9: ECJ reports out of range, so lexical wording is used here.
                for (int i = s + 1; i < pos; i++) {
                    char d = src.charAt(i);
                    if (d == '8' || d == '9') { diags.add(new Diag(s, pos, MSG_OCT)); ok = false; break; }
                }
            }
            if (ok) {
                String text = src.substring(s, pos).replace("_", "");
                if (overLong(text)) {
                    diags.add(new Diag(s, pos,
                            "The literal " + text + " is out of range"));
                    ok = false;
                } else if (!text.isEmpty() && Character.isDigit(text.charAt(text.length() - 1))
                        && text.length() > 1 && text.charAt(0) != '0') {
                    // 无后缀十进制字面量超出 int 范围(JLS 3.10.1)
                    // A decimal literal without a suffix exceeds the int range (JLS 3.10.1).
                    try {
                        if (Long.parseLong(text) > Integer.MAX_VALUE) {
                            diags.add(new Diag(s, pos,
                                    "The literal " + text + " is out of range"));
                            ok = false;
                        }
                    } catch (NumberFormatException ignore) { }
                }
            }
        }
        if (isFloat && badUnderscore) { /* 已报 / Already reported. */ }
        return numberToken(s);
    }

    private boolean badUnderscore;

    /**
     * 消费给定基数的数字与下划线; 返回是否见到数字; 记录下划线位置是否合法
     * Consume digits and underscores in the given radix; return whether any digit was seen and
     * record whether underscore placement is valid.
     */
    private boolean digits(int radix) {
        boolean saw = false;
        boolean prevDigit = false;
        badUnderscore = false;
        while (pos < len) {
            char c = src.charAt(pos);
            int v = digitValue(c);
            if (v >= 0 && v < radix) { saw = true; prevDigit = true; pos++; continue; }
            if (c == '_') {
                if (!prevDigit) badUnderscore = true;
                prevDigit = false;
                pos++;
                continue;
            }
            break;
        }
        if (!prevDigit && pos > 0 && src.charAt(pos - 1) == '_') badUnderscore = true;
        return saw;
    }

    /** 后缀: 整数 L/l; 浮点 f/F/d/D / Suffixes: L/l for integers, f/F/d/D for floats. */
    private void suffix(boolean floatForm) {
        if (pos >= len) return;
        char c = src.charAt(pos);
        if (floatForm) {
            if (c == 'f' || c == 'F' || c == 'd' || c == 'D') pos++;
        } else if (c == 'l' || c == 'L') {
            pos++;
        }
    }

    /**
     * 收尾: 数字 token 到此为止。数字后直接跟标识符(60x1FL / 4j5 / 6ArrayList)不是词法错误 ——
     * `60` 与 `x1FL` 都是合法 token, 出错的是"并置"这件事本身, 属语法层判定: 只有语法层知道
     * 此处期待的是类型名/表达式, 才能像 ECJ 那样按上下文定位(在 `new 6ArrayList<>()` 里划 `6`,
     * 在 `= 60x1FL` 里划 `x1FL`)。故此处只切 token, 不下结论。
     * The number token ends here. An identifier directly after a number (60x1FL / 4j5 /
     * 6ArrayList) is not a lexical error: `60` and `x1FL` are both valid tokens, and the error is
     * the juxtaposition itself, decided in the syntax layer; only that layer knows whether a type
     * name or an expression is expected here, so it can locate the error as ECJ does (`6` in
     * `new 6ArrayList<>()`, `x1FL` in `= 60x1FL`). This method only cuts the token.
     */
    private Token numberToken(int start) {
        return new Token(start, pos, T_NUMBER);
    }

    /** 十进制整数是否超出 long / Whether a decimal integer exceeds long. */
    private static boolean overLong(String text) {
        if (text.isEmpty()) return false;
        char last = text.charAt(text.length() - 1);
        if (last == 'l' || last == 'L') text = text.substring(0, text.length() - 1);
        if (text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) if (!isDigit(text.charAt(i))) return false;
        if (text.length() > 19) return true;
        try {
            Long.parseLong(text);
            return false;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }

    private boolean nextIsDigit(int at) { return at < len && isDigit(src.charAt(at)); }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static int digitValue(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'z') return c - 'a' + 10;
        if (c >= 'A' && c <= 'Z') return c - 'A' + 10;
        return -1;
    }

    private static boolean isIdentStart(char c) {
        return Character.isJavaIdentifierStart(c);
    }

    private static boolean isIdentPart(char c) {
        return Character.isJavaIdentifierPart(c);
    }

    /**
     * Java 运算符/分隔符表, 最长匹配(JLS 3.12)。必须按表切分而不是"连续的运算符字符合成一段":
     * 否则 `a=-b` 会被切成一个 token `=-`, 解析器无法使用。
     * Java operator and separator table, longest match (JLS 3.12). Splitting must follow the table
     * instead of joining a run of operator characters: otherwise `a=-b` becomes the single token
     * `=-`, which the parser cannot use.
     */
    private static final String[] OPERATORS = {
        ">>>=", ">>=", "<<=", ">>>", "...", "->", "::", "++", "--", "&&", "||", "==", "!=",
        "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>",
        "=", ">", "<", "!", "~", "?", ":", "+", "-", "*", "/", "%", "&", "|", "^",
        ".", ",", ";", "(", ")", "[", "]", "{", "}", "@"
    };

    private static final String[][] OPERATORS_BY_START = operatorBuckets();

    private static String[][] operatorBuckets() {
        String[][] buckets = new String[128][];
        for (String operator : OPERATORS) {
            char first = operator.charAt(0);
            String[] previous = buckets[first];
            int count = previous == null ? 0 : previous.length;
            String[] expanded = previous == null ? new String[1]
                    : java.util.Arrays.copyOf(previous, count + 1);
            expanded[count] = operator;
            buckets[first] = expanded;
        }
        return buckets;
    }

    /** 从 at 起的最长运算符匹配(无匹配返回 null) / Longest operator match at the given index (null when none). */
    private String matchOperator(int at) {
        return matchOperator(src, at);
    }

    /**
     * 从 at 起的最长运算符匹配(无匹配返回 null) —— 运算符表只有这一份(JLS 3.12, 长匹配优先)。
     * 其它需要切运算符的地方(如格式化)一律复用这里: 少一个运算符会让 `a ^= b` 被切成 `a ^ = b`。
     * Longest operator match at the given index (null when none); this is the only operator table
     * (JLS 3.12, longest match first). Every other place that splits operators, such as formatting,
     * reuses this: a missing operator would turn `a ^= b` into `a ^ = b`.
     */
    public static String matchOperator(CharSequence s, int at) {
        if (s == null || at < 0 || at >= s.length()) return null;
        char first = s.charAt(at);
        if (first >= OPERATORS_BY_START.length || OPERATORS_BY_START[first] == null) return null;
        for (String op : OPERATORS_BY_START[first]) {
            if (startsWith(s, op, at)) return op;
        }
        return null;
    }

    /**
     * 与 String.startsWith(prefix, at) 等价(CharSequence 版)
     * Equivalent to String.startsWith(prefix, at) for CharSequence.
     */
    private static boolean startsWith(CharSequence s, String op, int at) {
        if (at + op.length() > s.length()) return false;
        for (int i = 0; i < op.length(); i++) {
            if (s.charAt(at + i) != op.charAt(i)) return false;
        }
        return true;
    }

    private static final java.util.HashSet<String> KEYWORDS = new java.util.HashSet<String>(
            java.util.Arrays.asList("abstract", "assert", "boolean", "break", "byte", "case",
                    "catch", "char", "class", "const", "continue", "default", "do", "double",
                    "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
                    "implements", "import", "instanceof", "int", "interface", "long", "native",
                    "new", "package", "private", "protected", "public", "return", "short",
                    "static", "strictfp", "super", "switch", "synchronized", "this", "throw",
                    "throws", "transient", "try", "void", "volatile", "while", "true", "false",
                    "null"));
}
