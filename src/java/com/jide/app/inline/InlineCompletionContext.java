package com.jide.app.inline;

public final class InlineCompletionContext {
    /**
     * 固定的词法门限窗口；可配置的 FIM 上下文抽取另有独立预算。
     * Fixed lexical-gate window; configurable FIM extraction has a separate budget.
     */
    public static final int PREFIX_CHAR_LIMIT = 4096;
    public static final int SUFFIX_CHAR_LIMIT = 512;
    public static final int PREFIX_UNIT_LIMIT = 1000;
    public static final int SUFFIX_UNIT_LIMIT = 128;

    public final String prefix;
    public final String suffix;

    private InlineCompletionContext(String prefix, String suffix) {
        this.prefix = prefix;
        this.suffix = suffix;
    }

    /**
     * 使用默认的近似上下文预算：前缀 1000 单位，后缀 128 单位。
     * Uses the default approximate context budgets of 1000 prefix and 128 suffix units.
     */
    public static InlineCompletionContext extract(CharSequence text, int caret) {
        return extract(text, caret, PREFIX_UNIT_LIMIT, SUFFIX_UNIT_LIMIT);
    }

    /**
     * 只读取光标附近配置的邻域，绝不截取整篇文档的子串。
     * 没有模型分词器：最多四个连续的 ASCII 标识符/空白字符合计一个近似单位；
     * 标点与非 ASCII 码点各计一个。这是保守的请求体积预算，不是精确的 token 计数。
     * 每个预算接受 0 到 {@link InlineCompletionConfig#MAX_INPUT_TOKENS}；取 0 即省略该侧上下文。
     * 字符读取量以对应预算的四倍为上限，另加为避免切开 UTF-16 代理对而必需的边界检查。
     * 光标落在 UTF-16 代理对内部时直接拒绝，不会静默移位。
     * Reads only the configured neighborhood of the caret, never a whole-document substring.
     * There is no model tokenizer: up to four consecutive ASCII identifier/whitespace
     * characters cost one approximate unit; punctuation and non-ASCII code points cost
     * one each. This is a conservative request-size budget, not an exact token count.
     * Each budget accepts zero through {@link InlineCompletionConfig#MAX_INPUT_TOKENS};
     * zero omits that side of the context.
     * Character reads are bounded by four times the corresponding budget, plus the
     * immediate boundary checks needed to avoid splitting a UTF-16 surrogate pair.
     * A caret inside a UTF-16 surrogate pair is rejected rather than silently relocated.
     */
    public static InlineCompletionContext extract(CharSequence text, int caret, int prefixTokens, int suffixTokens) {
        if (prefixTokens < 0 || prefixTokens > InlineCompletionConfig.MAX_INPUT_TOKENS
                || suffixTokens < 0 || suffixTokens > InlineCompletionConfig.MAX_INPUT_TOKENS)
            throw new IllegalArgumentException("Inline completion context budget is out of range");
        if (!validCaret(text, caret)) throw new IllegalArgumentException("Invalid inline completion caret");
        int start = (int) Math.max(0L, (long) caret - 4L * prefixTokens);
        if (splitsPair(text, start)) start++;
        int end = (int) Math.min((long) text.length(), (long) caret + 4L * suffixTokens);
        if (splitsPair(text, end)) end--;
        start = budgetStart(text, start, caret, prefixTokens);
        end = budgetEnd(text, caret, end, suffixTokens);
        return new InlineCompletionContext(copy(text, start, caret), copy(text, caret, end));
    }

    /**
     * 对上下文缺失、字符字面量与明显非法字符的轻量本地门限。
     * 带前文的空行、注释、字符串与 token 间隙都是合法的 FIM 位置。
     * 扫描起点至多位于光标前 PREFIX_CHAR_LIMIT 个字符。在此之前开始的注释或文本块
     * 无法在此可靠识别：编辑器还须在实际光标处判定完整的词法状态。
     * Cheap local gate for missing context, character literals and plainly invalid characters.
     * Blank lines with earlier context, comments, strings and token gaps are valid FIM positions.
     * The scan starts at most PREFIX_CHAR_LIMIT characters before the caret. A comment or
     * text block that began before this window cannot be identified reliably here: the
     * editor must additionally identify the complete lexical state at the actual caret.
     */
    public static boolean eligible(CharSequence text, int caret) {
        if (!validCaret(text, caret) || caret == 0) return false;
        // FIM 可以在 token 内部补上一段间隙；合法性由未改动的后缀与 ECJ 判定。
        // FIM may fill a gap within a token; the unmodified suffix and ECJ decide validity.
        int start = Math.max(0, caret - PREFIX_CHAR_LIMIT);
        if (splitsPair(text, start)) start++;
        // 首行不完整时 token 状态未知，改从下一个完整行开始；
        // 若整个受限窗口只有一行，则保守地跳过该请求。
        // A partial first line has an unknown token state. Begin at the next full line;
        // if this entire bounded window is one line, conservatively skip the request.
        if (start > 0 && !isNewline(text.charAt(start - 1))) {
            while (start < caret && !isNewline(text.charAt(start))) start++;
            if (start == caret) return false;
        }
        final int NORMAL = 0, LINE = 1, BLOCK = 2, STRING = 3, CHARACTER = 4, TEXT_BLOCK = 5;
        int state = NORMAL, lineStart = start;
        boolean content = false, priorContent = false, invalid = false;
        for (int i = start; i < caret; i++) {
            char c = text.charAt(i);
            char next = i + 1 < caret ? text.charAt(i + 1) : 0;
            if (isNewline(c)) {
                lineStart = i + 1;
                priorContent |= content;
                content = false;
                invalid = false;
                if (state == LINE || state == STRING || state == CHARACTER) state = NORMAL;
                continue;
            }
            if (state == LINE) continue;
            if (state == BLOCK) {
                if (c == '*' && next == '/') { state = NORMAL; i++; }
                continue;
            }
            if (state == STRING || state == CHARACTER) {
                if (c == '\\') { if (i + 1 < caret) i++; }
                else if ((state == STRING && c == '"') || (state == CHARACTER && c == '\'')) state = NORMAL;
                continue;
            }
            if (state == TEXT_BLOCK) {
                if (c == '\\') { if (i + 1 < caret) i++; }
                else if (c == '"' && next == '"' && i + 2 < caret && text.charAt(i + 2) == '"') {
                    state = NORMAL; i += 2;
                }
                continue;
            }
            if (c == '/' && next == '/') { content = true; state = LINE; i++; continue; }
            if (c == '/' && next == '*') { content = true; state = BLOCK; i++; continue; }
            if (c == '"') {
                content = true;
                if (next == '"' && i + 2 < caret && text.charAt(i + 2) == '"') { state = TEXT_BLOCK; i += 2; }
                else state = STRING;
                continue;
            }
            if (c == '\'') { content = true; state = CHARACTER; continue; }
            if (!Character.isWhitespace(c)) content = true;
            if (c == '`' || c == '#' || c == '\\' || (Character.isISOControl(c) && c != '\t')) invalid = true;
            if (c == '?' && next == '?') invalid = true;
            if (c == '.' && next == '.') {
                boolean ellipsis = i + 2 < caret && text.charAt(i + 2) == '.'
                        && (i + 3 == caret || text.charAt(i + 3) != '.');
                if (ellipsis) i += 2;
                else invalid = true;
            }
        }
        if ((!content && !priorContent) || invalid || state == CHARACTER) return false;
        // 未写完的注解名可以接受；三个冒号永远不是 Java 运算符。
        // An unfinished annotation name is fine; three colons are never a Java operator.
        int last = caret - 1;
        while (last >= lineStart && Character.isWhitespace(text.charAt(last))) last--;
        return last < lineStart + 2 || text.charAt(last) != ':' || text.charAt(last - 1) != ':'
                || text.charAt(last - 2) != ':';
    }

    /**
     * 清洗累积的流，而不是单个网络增量。挂起的围栏前缀与挂起的高位代理可能暂时产出空串。
     * 真实的代码缩进与换行会保留，输出也从不按行数截断。FIM 返回的是插入文本，
     * 所以即使与现有后缀完全一致也必须保留：嵌套调用与代码块可以合法地以同样的定界符结尾。
     * Cleans the accumulated stream, not an individual network delta. Pending fence
     * prefixes and a pending high surrogate may temporarily produce an empty string.
     * Real code indentation/newlines are retained, and output is never truncated by line
     * count. FIM returns insertion text, so even an exact match with the existing suffix
     * must remain: nested calls and blocks can legitimately end with the same delimiters.
     */
    public static String clean(String candidate, String suffix) {
        if (candidate == null || candidate.length() == 0) return "";
        String code = stripFences(candidate);
        int length = code.length();
        return length > 0 && Character.isHighSurrogate(code.charAt(length - 1))
                ? code.substring(0, length - 1) : code;
    }

    /**
     * 在显式给定 token 上限时，只保留字面量、注释与新开定界符之外的语句/块边界。
     * 这是区间检查，不是合法性判定：源码 + 插入 + 后缀仍须通过常规 ECJ 检查。
     * For an explicit token limit, keep only a statement/block boundary outside literals,
     * comments and newly opened delimiters. This is a range check, not a validity verdict:
     * source + insertion + suffix must still pass the ordinary ECJ check.
     */
    public static String completeStatementPrefix(String prefix, String candidate) {
        if (candidate == null || candidate.isEmpty()) return "";
        String before = prefix == null ? "" : prefix;
        String text = before + candidate;
        int state = 0, parentheses = 0, brackets = 0, braces = 0;
        int baseParen = 0, baseBracket = 0, baseBrace = 0, boundary = -1;
        for (int i = 0; i < text.length(); i++) {
            if (i == before.length()) {
                if (state != 0) return "";
                baseParen = parentheses; baseBracket = brackets; baseBrace = braces;
            }
            char c = text.charAt(i), next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
            if (state == 1) { if (isNewline(c)) state = 0; continue; }
            if (state == 2) { if (c == '*' && next == '/') { state = 0; i++; } continue; }
            if (state == 3 || state == 4) {
                if (c == '\\') { i++; continue; }
                if ((state == 3 && c == '"') || (state == 4 && c == '\'')) state = 0;
                continue;
            }
            if (state == 5) {
                if (c == '\\') { i++; continue; }
                if (c == '"' && next == '"' && i + 2 < text.length() && text.charAt(i + 2) == '"') {
                    state = 0; i += 2;
                }
                continue;
            }
            if (c == '/' && next == '/') { state = 1; i++; continue; }
            if (c == '/' && next == '*') { state = 2; i++; continue; }
            if (c == '"') {
                if (next == '"' && i + 2 < text.length() && text.charAt(i + 2) == '"') { state = 5; i += 2; }
                else state = 3;
                continue;
            }
            if (c == '\'') { state = 4; continue; }
            if (c == '(') parentheses++;
            else if (c == ')') parentheses--;
            else if (c == '[') brackets++;
            else if (c == ']') brackets--;
            else if (c == '{') braces++;
            else if (c == '}') braces--;
            if (i >= before.length() && (c == ';' || (c == '}' && braces == baseBrace))
                    && parentheses <= baseParen && brackets <= baseBracket && braces <= baseBrace)
                boundary = i + 1;
        }
        return boundary <= before.length() ? "" : text.substring(before.length(), boundary);
    }

    /**
     * 仅作为重试候选：整段插入未通过语义校验后再使用。
     * A retry candidate only: use it after the full insertion fails semantic validation.
     */
    public static String withoutSuffixOverlap(String candidate, String suffix) {
        if (candidate == null || suffix == null || candidate.isEmpty() || suffix.isEmpty()) return candidate;
        int max = Math.min(256, Math.min(candidate.length(), suffix.length()));
        for (int length = max; length > 0; length--) {
            if (!candidate.regionMatches(candidate.length() - length, suffix, 0, length)) continue;
            boolean delimiters = true;
            for (int i = 0; i < length; i++) {
                char point = suffix.charAt(i);
                if (!Character.isWhitespace(point) && ")]};,\"'".indexOf(point) < 0) { delimiters = false; break; }
            }
            if (delimiters) return candidate.substring(0, candidate.length() - length);
        }
        return candidate;
    }

    /**
     * 逻辑显示行数；CRLF 算一次换行，末尾换行会多出一个空行。
     * Logical display lines; CRLF is one break and a trailing break creates an empty line.
     */
    public static int lineCount(String text) {
        if (text == null || text.length() == 0) return 0;
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                lines++;
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            } else if (c == '\n') lines++;
        }
        return lines;
    }

    private static boolean validCaret(CharSequence text, int caret) {
        return text != null && caret >= 0 && caret <= text.length() && !splitsPair(text, caret);
    }

    private static boolean splitsPair(CharSequence text, int position) {
        return position > 0 && position < text.length() && Character.isHighSurrogate(text.charAt(position - 1))
                && Character.isLowSurrogate(text.charAt(position));
    }

    /**
     * 对完整提示词共用的近似计量，不是模型分词器。
     * Shared approximate accounting for the complete prompt, not a model tokenizer.
     */
    public static int approximateTokens(String value) {
        int units = 0, previous = 0, run = 0;
        for (int i = 0; i < value.length();) {
            int point = value.codePointAt(i), type = kind(point);
            run = type != 0 && type == previous ? run + 1 : 1;
            if (type == 0 || (run - 1) % 4 == 0) units++;
            previous = type; i += Character.charCount(point);
        }
        return units;
    }

    /**
     * 精确的插入验证；不允许任何字符或空白归一化。
     * Exact insertion proof; no character or whitespace normalization is permitted.
     */
    public static boolean continues(String before, int oldCaret, String after, int newCaret, String typed) {
        return before != null && after != null && typed != null && !typed.isEmpty()
                && validCaret(before, oldCaret) && validCaret(after, newCaret)
                && newCaret == oldCaret + typed.length() && after.length() == before.length() + typed.length()
                && after.regionMatches(0, before, 0, oldCaret)
                && after.regionMatches(oldCaret, typed, 0, typed.length())
                && after.regionMatches(newCaret, before, oldCaret, before.length() - oldCaret);
    }

    private static int kind(int point) {
        if (point < 128 && (Character.isLetterOrDigit(point) || point == '_' || point == '$')) return 1;
        if (point < 128 && Character.isWhitespace(point)) return 2;
        return 0;
    }

    private static int budgetStart(CharSequence text, int start, int end, int limit) {
        int units = 0, previousKind = 0, run = 0, position = end;
        while (position > start) {
            int point = Character.codePointBefore(text, position);
            int type = kind(point);
            int nextRun = type != 0 && type == previousKind ? run + 1 : 1;
            int cost = type == 0 || (nextRun - 1) % 4 == 0 ? 1 : 0;
            if (units + cost > limit) break;
            units += cost; run = nextRun; previousKind = type;
            position -= Character.charCount(point);
        }
        return position;
    }

    private static int budgetEnd(CharSequence text, int start, int end, int limit) {
        int units = 0, previousKind = 0, run = 0, position = start;
        while (position < end) {
            int point = Character.codePointAt(text, position);
            int type = kind(point);
            int nextRun = type != 0 && type == previousKind ? run + 1 : 1;
            int cost = type == 0 || (nextRun - 1) % 4 == 0 ? 1 : 0;
            if (units + cost > limit) break;
            units += cost; run = nextRun; previousKind = type;
            position += Character.charCount(point);
        }
        return position;
    }

    private static String copy(CharSequence text, int start, int end) {
        char[] result = new char[end - start];
        for (int i = start; i < end; i++) result[i - start] = text.charAt(i);
        return new String(result);
    }

    private static String stripFences(String text) {
        int first = 0;
        while (first < text.length() && Character.isWhitespace(text.charAt(first))) first++;
        if (first == text.length()) return text;
        char marker = text.charAt(first);
        int count = 0;
        if (marker == '`' || marker == '~') {
            while (first + count < text.length() && text.charAt(first + count) == marker) count++;
        }
        if (marker == '`' && count < 3 && first + count == text.length()) return "";
        int start = 0;
        boolean fenced = count >= 3;
        // 单独的 '~' 行可能是续到下一行的 Java 一元运算符。
        // 后面匹配上的行也可能只是使用源码后缀的另一处表达式；
        // 缺少该解析上下文时，只有完整的 Java 语言标注行才算围栏。
        // Bare '~' lines can be Java unary operators continued on the next line.
        // Even a later matching line may be another expression using the source suffix;
        // without that parse context only a complete Java-labelled line is a fence.
        if (fenced && marker == '~') {
            int newline = lineEnd(text, first + count);
            String label = text.substring(first + count, newline).trim();
            fenced = newline < text.length() && "java".equalsIgnoreCase(label);
        }
        if (fenced) {
            int newline = lineEnd(text, first + count);
            // 开头的语言标注还在传输中。
            // Opening language label is still arriving.
            if (newline == text.length()) return "";
            start = afterNewline(text, newline);
        }
        // NORMAL；只有块注释与文本块会跨行。
        // NORMAL; only block comments and text blocks span lines.
        int lexicalState = 0;
        for (int line = start; line < text.length();) {
            int end = lineEnd(text, line), visible = line;
            while (visible < end && (text.charAt(visible) == ' ' || text.charAt(visible) == '\t')) visible++;
            if (lexicalState == 0 && visible < end
                    && (fenced ? text.charAt(visible) == marker : text.charAt(visible) == '`')) {
                char close = text.charAt(visible);
                int ticks = visible;
                while (ticks < end && text.charAt(ticks) == close) ticks++;
                int tail = ticks;
                while (tail < end && (text.charAt(tail) == ' ' || text.charAt(tail) == '\t')) tail++;
                int closingCount = ticks - visible;
                boolean complete = closingCount >= (fenced ? count : 3);
                boolean pending = end == text.length() && closingCount < (fenced ? count : 3);
                if (tail == end && (complete || pending)) return text.substring(start, line);
            }
            lexicalState = scanJavaLine(text, line, end, lexicalState);
            line = afterNewline(text, end);
        }
        return start == 0 ? text : text.substring(start);
    }

    /**
     * 保留属于生成 Java 注释或字面量的类 Markdown 行。
     * Keep Markdown-looking lines that belong to generated Java comments or literals.
     */
    private static int scanJavaLine(String text, int start, int end, int state) {
        final int NORMAL = 0, BLOCK = 1, TEXT_BLOCK = 2, STRING = 3, CHARACTER = 4;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i), next = i + 1 < end ? text.charAt(i + 1) : 0;
            if (state == BLOCK) {
                if (c == '*' && next == '/') { state = NORMAL; i++; }
            } else if (state == TEXT_BLOCK) {
                if (c == '\\') { if (i + 1 < end) i++; }
                else if (c == '"' && next == '"' && i + 2 < end && text.charAt(i + 2) == '"') {
                    state = NORMAL; i += 2;
                }
            } else if (state == STRING || state == CHARACTER) {
                if (c == '\\') { if (i + 1 < end) i++; }
                else if ((state == STRING && c == '"') || (state == CHARACTER && c == '\'')) state = NORMAL;
            } else if (c == '/' && next == '/') {
                break;
            } else if (c == '/' && next == '*') {
                state = BLOCK; i++;
            } else if (c == '"') {
                if (next == '"' && i + 2 < end && text.charAt(i + 2) == '"') { state = TEXT_BLOCK; i += 2; }
                else state = STRING;
            } else if (c == '\'') {
                state = CHARACTER;
            }
        }
        return state == STRING || state == CHARACTER ? NORMAL : state;
    }

    private static int lineEnd(String text, int start) {
        int end = start;
        while (end < text.length() && !isNewline(text.charAt(end))) end++;
        return end;
    }

    private static int afterNewline(String text, int index) {
        if (index >= text.length()) return text.length();
        return text.charAt(index) == '\r' && index + 1 < text.length() && text.charAt(index + 1) == '\n'
                ? index + 2 : index + 1;
    }

    private static boolean isNewline(char c) { return c == '\n' || c == '\r'; }
}
