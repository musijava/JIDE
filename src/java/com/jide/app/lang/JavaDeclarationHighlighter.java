package com.jide.app.lang;

import com.jide.app.editor.EditorSyntaxStyle;
import com.jide.app.editor.EditorSyntaxStyle.Kind;
import com.jide.app.editor.SyntaxHighlightModel.Span;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

public final class JavaDeclarationHighlighter {
    private JavaDeclarationHighlighter() { }

    /**
     * 由源码确证的声明名，使用原始 UTF-16 偏移。
     * Source-proven declaration names, in original UTF-16 offsets.
     */
    public static List<Span> collect(String source) {
        if (source == null || source.length() == 0) return Collections.emptyList();
        Scan scan = new Scan(JavaSyntaxOverlay.Input.translate(source));
        scan.types(0, scan.tokens.size());
        return new ArrayList<Span>(scan.spans.values());
    }

    private static final Set<String> RESERVED = new HashSet<String>(Arrays.asList(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null"));
    private static final Set<String> MODIFIERS = new HashSet<String>(Arrays.asList(
            "abstract", "default", "final", "native", "private", "protected", "public",
            "static", "strictfp", "synchronized", "transient", "volatile", "sealed"));
    private static final Set<String> PRIMITIVES = new HashSet<String>(Arrays.asList(
            "boolean", "byte", "char", "double", "float", "int", "long", "short"));

    private static final class Token {
        final String word;
        final int start, end;
        final boolean identifier;
        int pair = -1;
        Token(String word, int start, int end, boolean identifier) {
            this.word = word; this.start = start; this.end = end; this.identifier = identifier;
        }
    }

    private static final class Prefix {
        int at;
        boolean stat, fin;
        Prefix(int at) { this.at = at; }
    }

    private static final class Scan {
        final JavaSyntaxOverlay.Input input;
        final List<Token> tokens = new ArrayList<Token>();
        final TreeMap<Integer, Span> spans = new TreeMap<Integer, Span>();
        Scan(JavaSyntaxOverlay.Input input) { this.input = input; tokenize(); }

        boolean is(int at, String word) { return at >= 0 && at < tokens.size() && tokens.get(at).word.equals(word); }
        boolean name(int at) { return at >= 0 && at < tokens.size() && tokens.get(at).identifier
                && !RESERVED.contains(tokens.get(at).word); }
        int paired(int at, int end) { int close = at < tokens.size() ? tokens.get(at).pair : -1;
            return close > at && close < end ? close + 1 : -1; }
        void add(int at, Kind kind, int flags) {
            Token t = tokens.get(at);
            // 完整绑定(优先级 1)仍须补上已弃用/引用属性。
            // Full binding (priority 1) must still add deprecated/reference attributes.
            spans.put(t.start, new Span(input.start(t.start), input.end(t.end - 1), kind, flags, 0));
        }

        void tokenize() {
            String text = input.text;
            int n = text.length();
            ArrayDeque<Integer> stack = new ArrayDeque<Integer>();
            for (int at = 0; at < n;) {
                char c = text.charAt(at);
                if (Character.isWhitespace(c)) { at++; continue; }
                if (c == '/' && at + 1 < n && text.charAt(at + 1) == '/') {
                    at += 2; while (at < n && text.charAt(at) != '\n' && text.charAt(at) != '\r') at++;
                    continue;
                }
                if (c == '/' && at + 1 < n && text.charAt(at + 1) == '*') {
                    at += 2; while (at + 1 < n && !(text.charAt(at) == '*' && text.charAt(at + 1) == '/')) at++;
                    at = Math.min(n, at + 2); continue;
                }
                int start = at;
                boolean ident = Character.isJavaIdentifierStart(text.codePointAt(at));
                String word;
                if (ident) {
                    at += Character.charCount(text.codePointAt(at));
                    while (at < n && Character.isJavaIdentifierPart(text.codePointAt(at)))
                        at += Character.charCount(text.codePointAt(at));
                    word = text.substring(start, at);
                } else if (c == '\'' || c == '"') {
                    boolean block = c == '"' && at + 2 < n && text.charAt(at + 1) == '"' && text.charAt(at + 2) == '"';
                    at += block ? 3 : 1;
                    while (at < n) {
                        char value = text.charAt(at);
                        if (value == '\\') { at = Math.min(n, at + 2); continue; }
                        if (value == c && (!block || at + 2 < n && text.charAt(at + 1) == c && text.charAt(at + 2) == c)) {
                            at += block ? 3 : 1; break;
                        }
                        if (!block && (value == '\n' || value == '\r')) break;
                        at++;
                    }
                    word = "#literal";
                } else { at++; word = String.valueOf(c); }
                Token token = new Token(word, start, at, ident);
                int index = tokens.size();
                tokens.add(token);
                if (word.equals("(") || word.equals("[") || word.equals("{")) stack.push(index);
                else if (word.equals(")") || word.equals("]") || word.equals("}")) {
                    if (!stack.isEmpty()) {
                        Token open = tokens.get(stack.peek());
                        if (open.word.equals(word.equals(")") ? "(" : word.equals("]") ? "[" : "{")) {
                            token.pair = stack.pop(); open.pair = index;
                        }
                    }
                }
            }
        }

        int annotation(int at, int end) {
            if (!is(at, "@") || !name(at + 1)) return -1;
            at += 2;
            while (at + 1 < end && is(at, ".") && name(at + 1)) at += 2;
            if (is(at, "(")) return paired(at, end);
            return at;
        }

        Prefix prefix(int at, int end) {
            Prefix p = new Prefix(at);
            while (p.at < end) {
                if (is(p.at, "@") && !is(p.at + 1, "interface")) {
                    int next = annotation(p.at, end);
                    if (next < 0) { p.at = end; break; }
                    p.at = next;
                } else if (MODIFIERS.contains(tokens.get(p.at).word)) {
                    p.stat |= is(p.at, "static"); p.fin |= is(p.at, "final"); p.at++;
                } else if (is(p.at, "non") && is(p.at + 1, "-") && is(p.at + 2, "sealed")) p.at += 3;
                else break;
            }
            return p;
        }

        int generic(int at, int end) {
            if (!is(at, "<")) return at;
            int depth = 0;
            // 有歧义的比较表达式可能包含大量 '<' token。
            // 推测性泛型扫描设有上限；过长的罕见方法头留给 ECJ。
            // Ambiguous comparison expressions can contain many '<' tokens.
            // Bound speculative generic scanning; long unusual headers wait for ECJ.
            int limit = Math.min(end, at + 256);
            for (int i = at; i < limit; i++) {
                if (is(i, "<")) depth++;
                else if (is(i, ">")) { if (--depth == 0) return i + 1; }
                else if (is(i, "@")) {
                    int next = annotation(i, end); if (next < 0) return -1; i = next - 1;
                } else if (is(i, "(") || is(i, ")") || is(i, "{") || is(i, "}") || is(i, ";") || is(i, "=")) return -1;
            }
            return -1;
        }

        int arrays(int at, int end) {
            while (at < end) {
                int before = at;
                while (is(at, "@")) { at = annotation(at, end); if (at < 0) return -1; }
                if (is(at, "[") && is(at + 1, "]")) at += 2;
                else return before;
            }
            return at;
        }

        int type(int at, int end, boolean allowVoid) {
            while (is(at, "@")) { at = annotation(at, end); if (at < 0) return -1; }
            if (at >= end || !(name(at) || PRIMITIVES.contains(tokens.get(at).word) || allowVoid && is(at, "void"))) return -1;
            boolean simple = PRIMITIVES.contains(tokens.get(at).word) || is(at, "void");
            at++;
            if (!simple) {
                if (is(at, "<")) { at = generic(at, end); if (at < 0) return -1; }
                while (is(at, ".") && !is(at + 1, ".")) {
                    at++;
                    while (is(at, "@")) { at = annotation(at, end); if (at < 0) return -1; }
                    if (!name(at)) return -1;
                    at++;
                    if (is(at, "<")) { at = generic(at, end); if (at < 0) return -1; }
                }
            }
            return arrays(at, end);
        }

        boolean typeKeyword(int at) { return is(at, "class") || is(at, "interface") || is(at, "enum") || is(at, "record"); }

        // 同时遍历方法/初始化器表达式以发现局部类型与匿名类型。
        // 绝不把表达式本身当作成员声明。
        // Also walks method/initializer expressions to discover local and anonymous
        // types. It never treats the expressions themselves as member declarations.
        void types(int at, int end) {
            while (at < end) {
                if (typeKeyword(at) && !is(at - 1, ".") && name(at + 1)) {
                    int next = declaredType(at, end);
                    if (next > at) { at = next; continue; }
                } else if (is(at, "new")) {
                    int next = type(at + 1, end, false);
                    if (next >= 0 && is(next, "(")) {
                        next = paired(next, end);
                        if (next >= 0 && is(next, "{")) {
                            int close = tokens.get(next).pair;
                            if (close > next && close < end) {
                                members(next + 1, close, null, false, false, false);
                                at = close + 1; continue;
                            }
                        }
                    }
                }
                at++;
            }
        }

        int declaredType(int at, int end) {
            int keyword = at, nameAt = at + 1;
            at += 2;
            if (is(at, "<")) { at = generic(at, end); if (at < 0) return -1; }
            boolean record = is(keyword, "record");
            if (record) {
                if (!is(at, "(")) return -1;
                at = paired(at, end); if (at < 0) return -1;
            }
            while (is(at, "extends") || is(at, "implements") || is(at, "permits")) {
                do {
                    at = type(at + 1, end, false);
                    if (at < 0) return -1;
                } while (is(at, ","));
            }
            if (at >= end || !is(at, "{")) return -1;
            int close = tokens.get(at).pair;
            if (close < 0 || close >= end) close = end;
            members(at + 1, close, tokens.get(nameAt).word, is(keyword, "interface"), is(keyword, "enum"), record);
            return close < end ? close + 1 : end;
        }

        int enumConstants(int at, int end) {
            while (at < end && !is(at, ";")) {
                Prefix p = prefix(at, end);
                int constant = p.at;
                if (!name(constant)) return end;
                at = constant + 1;
                if (is(at, "(")) {
                    int next = paired(at, end); if (next < 0) return end;
                    types(at + 1, next - 1); at = next;
                }
                if (is(at, "{")) {
                    int close = tokens.get(at).pair;
                    if (close < 0 || close >= end) return end;
                    members(at + 1, close, null, false, false, false); at = close + 1;
                }
                if (at < end && !is(at, ",") && !is(at, ";")) return end;
                add(constant, Kind.ENUM_CONSTANT, EditorSyntaxStyle.ITALIC);
                if (is(at, ",")) at++;
                else break;
            }
            return is(at, ";") ? at + 1 : at;
        }

        void members(int at, int end, String owner, boolean iface, boolean enumeration, boolean record) {
            if (enumeration) at = enumConstants(at, end);
            while (at < end) {
                if (is(at, ";")) { at++; continue; }
                Prefix p = prefix(at, end);
                int head = p.at;
                if (is(head, "@") && is(head + 1, "interface")) head++;
                if (typeKeyword(head) && name(head + 1)) {
                    int next = declaredType(head, end);
                    if (next > head) { at = next; continue; }
                }
                if (is(head, "{")) {
                    int next = paired(head, end); if (next < 0) break;
                    types(head + 1, next - 1); at = next; continue;
                }
                int next = member(p, end, owner, iface, record);
                if (next > at) { at = next; continue; }
                // 成员语法不确定时跳过其方法体/初始化器，
                // 不把语句或实参名解读成声明。
                // Uncertain member syntax: skip its body/initializer instead of
                // interpreting statements or argument names as declarations.
                boolean bodyBoundary = false;
                for (; at < end && !is(at, ";"); at++) {
                    if (is(at, "{") || is(at, "(") || is(at, "[")) {
                        int skip = paired(at, end); if (skip < 0) { at = end; break; }
                        types(at + 1, skip - 1);
                        if (is(at, "{")) { at = skip; bodyBoundary = true; break; }
                        at = skip - 1;
                    }
                }
                if (!bodyBoundary && at < end) at++;
            }
        }

        boolean parameters(int at, int end) {
            while (at < end) {
                Prefix p = prefix(at, end);
                int next = type(p.at, end, false); if (next < 0) return false;
                if (is(next, ".") && is(next + 1, ".") && is(next + 2, ".")) next += 3;
                if (is(next, "this")) next++;
                else if (name(next)) {
                    next++;
                    if (is(next, ".") && is(next + 1, "this")) next += 2;
                    else { next = arrays(next, end); if (next < 0) return false; }
                } else return false;
                if (next == end) return true;
                if (!is(next, ",")) return false;
                at = next + 1;
                if (at == end) return false;
            }
            return true;
        }

        int member(Prefix p, int end, String owner, boolean iface, boolean record) {
            int at = p.at;
            if (is(at, "<")) { at = generic(at, end); if (at < 0) return -1; }
            boolean constructor = owner != null && is(at, owner);
            if (constructor && record && is(at + 1, "{")) {
                int next = paired(at + 1, end); if (next < 0) return -1;
                add(at, Kind.CONSTRUCTOR, 0); types(at + 2, next - 1); return next;
            }
            int nameAt;
            if (constructor && is(at + 1, "(")) nameAt = at;
            else {
                constructor = false;
                int next = type(at, end, true); if (next < 0 || !name(next)) return -1;
                nameAt = next;
            }
            int next = nameAt + 1;
            if (is(next, "(")) {
                int close = tokens.get(next).pair;
                if (close < next || close >= end || !parameters(next + 1, close)) return -1;
                next = arrays(close + 1, end); if (next < 0) return -1;
                if (is(next, "throws")) {
                    do { next = type(next + 1, end, false); if (next < 0) return -1; }
                    while (is(next, ","));
                }
                if (is(next, "default")) { next = expression(next + 1, end); if (next < 0 || !is(next, ";")) return -1; }
                if (is(next, "{")) {
                    int after = paired(next, end); if (after < 0) return -1;
                    add(nameAt, constructor ? Kind.CONSTRUCTOR : Kind.METHOD_DECLARATION, 0);
                    types(next + 1, after - 1); return after;
                }
                if (!constructor && is(next, ";")) {
                    add(nameAt, Kind.METHOD_DECLARATION, 0); return next + 1;
                }
                return -1;
            }
            if (constructor || is(at, "void") || is(p.at, "<")) return -1;
            List<Integer> names = new ArrayList<Integer>();
            while (true) {
                names.add(nameAt);
                next = arrays(nameAt + 1, end); if (next < 0) return -1;
                if (is(next, "=")) { next = expression(next + 1, end); if (next < 0) return -1; }
                if (is(next, ";")) {
                    boolean stat = p.stat || iface, fin = p.fin || iface;
                    Kind kind = stat ? fin ? Kind.CONSTANT : Kind.STATIC_FIELD : Kind.FIELD;
                    for (int field : names) add(field, kind, stat ? EditorSyntaxStyle.ITALIC : 0);
                    return next + 1;
                }
                if (!is(next, ",") || !name(next + 1)) return -1;
                nameAt = next + 1;
            }
        }

        int expression(int at, int end) {
            int start = at;
            while (at < end && !is(at, ",") && !is(at, ";")) {
                if (is(at, "(") || is(at, "[") || is(at, "{")) {
                    int next = paired(at, end); if (next < 0) return -1;
                    at = next;
                } else if (is(at, "<")) {
                    int next = generic(at, end);
                    boolean invocation = next > at && (is(next, "(") || is(next, ".") || is(next, "[")
                            || is(next, ":") || name(next) && is(next + 1, "("));
                    at = invocation ? next : at + 1;
                } else if (is(at, "}") || is(at, "void") || is(at, "class") || is(at, "interface")
                        || is(at, "enum") || is(at, "public") || is(at, "private") || is(at, "protected")
                        || is(at, "static")) return -1;
                else at++;
            }
            if (at == start || at >= end) return -1;
            types(start, at);
            return at;
        }
    }
}
