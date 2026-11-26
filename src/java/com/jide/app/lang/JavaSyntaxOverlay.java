package com.jide.app.lang;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class JavaSyntaxOverlay {
    private JavaSyntaxOverlay() { }

    public enum Kind {
        STRING, CHAR, COMMENT, JAVADOC, VALID_ESCAPE, INVALID_ESCAPE,
        JAVADOC_TAG, JAVADOC_MARKUP, JAVADOC_TAG_VALUE, ANNOTATION, METHOD_CALL
    }

    public static final class Span {
        public final int start;
        public final int end;
        public final Kind kind;

        public Span(int start, int end, Kind kind) {
            this.start = start;
            this.end = end;
            this.kind = kind;
        }
    }

    /**
     * 已排序且互不重叠的区域；普通代码与注释不产生 overlay。
     * Sorted, non-overlapping regions; ordinary code and comments have no overlay.
     */
    public static List<Span> collect(String source) {
        if (source == null || source.length() == 0) return Collections.emptyList();
        return new Scanner(Input.translate(source), false).scan();
    }

    /**
     * 首次绘制：不加载 ECJ 解析器，只处理可调用的拼写与字面量。
     * First paint: callable spellings and literals without loading the ECJ parser.
     */
    public static List<Span> collectInitial(String source) {
        if (source == null || source.length() == 0) return Collections.emptyList();
        return new Scanner(Input.translate(source), true).scan();
    }

    private static final class Scanner {
        final Input input;
        final String text;
        final int length;
        final ArrayList<Span> spans = new ArrayList<Span>();
        final boolean callableNames;
        final java.util.Set<String> keywords;
        int pos;

        Scanner(Input input, boolean callableNames) {
            this.input = input;
            this.callableNames = callableNames;
            this.keywords = callableNames ? LanguageSpec.java().keywords : null;
            text = input.text;
            length = text.length();
        }

        List<Span> scan() {
            while (pos < length) {
                char c = text.charAt(pos);
                if (c == '/' && has(pos + 1, '/')) {
                    pos += 2;
                    while (pos < length && !newline(text.charAt(pos))) pos++;
                } else if (c == '/' && has(pos + 1, '*')) {
                    pos += 2;
                    while (pos < length && !(has(pos, '*') && has(pos + 1, '/'))) pos++;
                    if (pos < length) pos += 2;
                } else if (c == '"') {
                    literal('"', has(pos + 1, '"') && has(pos + 2, '"'));
                } else if (c == '\'') {
                    literal('\'', false);
                } else if (c == '@') {
                    annotation();
                } else if (callableNames && Character.isJavaIdentifierStart(text.codePointAt(pos))) {
                    callableName();
                } else {
                    pos++;
                }
            }
            return spans;
        }

        void callableName() {
            int start = pos;
            pos = identifierEnd(pos);
            if (has(skipTrivia(pos), '(') && !keywords.contains(text.substring(start, pos))) {
                // 声明与调用角色由解析器提供；在等待解析器期间不要把所有
                // 可调用的拼写都标成蓝色。
                // The parser supplies declaration vs call roles; do not make all
                // callable spellings blue while waiting for it.
                add(start, pos, Kind.METHOD_CALL);
            }
        }

        int skipTrivia(int from) {
            while (from < length) {
                if (Character.isWhitespace(text.charAt(from))) from++;
                else if (has(from, '/') && has(from + 1, '/')) {
                    from += 2;
                    while (from < length && !newline(text.charAt(from))) from++;
                } else if (has(from, '/') && has(from + 1, '*')) {
                    from += 2;
                    while (from < length && !(has(from, '*') && has(from + 1, '/'))) from++;
                    if (from < length) from += 2;
                } else break;
            }
            return from;
        }

        void literal(char quote, boolean block) {
            Kind base = quote == '\'' ? Kind.CHAR : Kind.STRING;
            int segment = pos;
            pos += block ? 3 : 1;
            while (pos < length) {
                char c = text.charAt(pos);
                if (c == '\\') {
                    literalBase(segment, pos, base);
                    escape(block);
                    segment = pos;
                } else if (c == quote && (!block || (has(pos + 1, quote) && has(pos + 2, quote)))) {
                    pos += block ? 3 : 1;
                    literalBase(segment, pos, base);
                    return;
                } else if (!block && newline(c)) {
                    // 在下一行恢复，同时由诊断管线上报该错误。
                    // Recover at the next line while the diagnostic pipeline reports the error.
                    literalBase(segment, pos, base);
                    return;
                } else {
                    pos++;
                }
            }
            literalBase(segment, pos, base);
        }

        void escape(boolean block) {
            int start = pos++;
            if (pos >= length) {
                add(start, pos, Kind.INVALID_ESCAPE);
                return;
            }
            char c = text.charAt(pos);
            boolean valid = false;
            if (c == 'b' || c == 't' || c == 'n' || c == 'f' || c == 'r'
                    || c == 's' || c == '"' || c == '\'' || c == '\\') {
                pos++;
                valid = true;
            } else if (c >= '0' && c <= '7') {
                int remaining = c <= '3' ? 2 : 1;
                pos++;
                while (remaining-- > 0 && pos < length
                        && text.charAt(pos) >= '0' && text.charAt(pos) <= '7') pos++;
                valid = true;
            } else if (newline(c)) {
                if (block) {
                    pos++;
                    if (c == '\r' && has(pos, '\n')) pos++;
                    valid = true;
                }
            } else if (c == 'u') {
                // 符合条件且合法的 Unicode 转义已在扫描前转换。保留整个
                // 非法拼写，不要吞掉结束引号或另一行。
                // Valid eligible Unicode escapes were translated before scanning. Preserve the
                // whole malformed spelling, without swallowing a closing quote or another line.
                while (has(pos, 'u')) pos++;
                for (int n = 0; n < 4 && pos < length; n++) {
                    char digit = text.charAt(pos);
                    if (newline(digit) || digit == '"' || digit == '\'') break;
                    pos++;
                }
            } else {
                pos++;
            }
            add(start, pos, valid ? Kind.VALID_ESCAPE : Kind.INVALID_ESCAPE);
        }

        void literalBase(int from, int to, Kind kind) {
            int segment = from;
            if (input.unicode != null) {
                for (int i = from; i < to; i++) {
                    if (input.unicode[i]) {
                        add(segment, i, kind);
                        add(i, i + 1, Kind.VALID_ESCAPE);
                        segment = i + 1;
                    }
                }
            }
            add(segment, to, kind);
        }

        void annotation() {
            int start = pos++;
            int name = skipSpace(pos);
            int end = identifierEnd(name);
            if (end == name || end - name == 9
                    && text.regionMatches(name, "interface", 0, 9)) return;
            while (true) {
                int dot = skipSpace(end);
                if (!has(dot, '.')) break;
                int next = skipSpace(dot + 1);
                int nextEnd = identifierEnd(next);
                if (nextEnd == next) break;
                end = nextEnd;
            }
            pos = end;
            add(start, end, Kind.ANNOTATION);
        }

        int skipSpace(int from) {
            while (from < length && Character.isWhitespace(text.charAt(from))) from++;
            return from;
        }

        int identifierEnd(int from) {
            if (from >= length || !Character.isJavaIdentifierStart(text.codePointAt(from))) return from;
            int end = from + Character.charCount(text.codePointAt(from));
            while (end < length) {
                int cp = text.codePointAt(end);
                if (!Character.isJavaIdentifierPart(cp)) break;
                end += Character.charCount(cp);
            }
            return end;
        }

        boolean has(int at, char c) { return at < length && text.charAt(at) == c; }

        void add(int from, int to, Kind kind) {
            if (from >= to) return;
            int start = input.start(from);
            int end = input.end(to - 1);
            int last = spans.size() - 1;
            if (last >= 0) {
                Span previous = spans.get(last);
                if (previous.end == start && previous.kind == kind) {
                    spans.set(last, new Span(previous.start, end, kind));
                    return;
                }
            }
            spans.add(new Span(start, end, kind));
        }
    }

    static final class Input {
        final String text;
        final int[] starts;
        final int[] ends;
        final boolean[] unicode;

        Input(String text, int[] starts, int[] ends, boolean[] unicode) {
            this.text = text;
            this.starts = starts;
            this.ends = ends;
            this.unicode = unicode;
        }

        int start(int at) { return starts == null ? at : starts[at]; }
        int end(int at) { return ends == null ? at + 1 : ends[at]; }

        static Input translate(String raw) {
            if (raw.indexOf("\\u") < 0) return new Input(raw, null, null, null);
            int length = raw.length();
            StringBuilder translated = new StringBuilder(length);
            int[] starts = new int[length];
            int[] ends = new int[length];
            boolean[] unicode = new boolean[length];
            int slashRun = 0;
            boolean previousUnicode = false;
            for (int at = 0; at < length;) {
                int start = at;
                char c = raw.charAt(at++);
                boolean wasUnicode = false;
                if (c == '\\' && (previousUnicode || (slashRun & 1) == 0)
                        && at < length && raw.charAt(at) == 'u') {
                    int digits = at;
                    while (digits < length && raw.charAt(digits) == 'u') digits++;
                    int value = 0;
                    int count = 0;
                    while (count < 4 && digits + count < length) {
                        int hex = hex(raw.charAt(digits + count));
                        if (hex < 0) break;
                        value = (value << 4) | hex;
                        count++;
                    }
                    if (count == 4) {
                        c = (char) value;
                        at = digits + 4;
                        wasUnicode = true;
                    }
                }
                int index = translated.length();
                translated.append(c);
                starts[index] = start;
                ends[index] = at;
                unicode[index] = wasUnicode;
                slashRun = c == '\\' ? slashRun + 1 : 0;
                previousUnicode = wasUnicode;
            }
            return new Input(translated.toString(), starts, ends, unicode);
        }

        static int hex(char c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }
    }

    private static boolean newline(char c) { return c == '\n' || c == '\r'; }
}
