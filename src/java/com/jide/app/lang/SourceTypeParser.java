package com.jide.app.lang;

import java.util.ArrayList;
import com.jide.app.lang.completion.SignatureParser;

public final class SourceTypeParser {

    private SourceTypeParser() { }

    /**
     * 解析类型文本; 无法识别返回 null。
     * Parses type text; null when it cannot be recognized.
     */
    public static JType parse(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.length() == 0) return null;
        int[] pos = new int[1];
        JType t = parseType(s, pos);
        if (t == null) return null;
        // 尾随数组: int[] / List<String>[] ; 变长参数 T... 在 JLS 8.4.1 中等价于 T[]
        // Trailing array suffixes: int[], List<String>[]. A varargs T... equals T[] per JLS 8.4.1.
        while (skipWs(s, pos) && pos[0] < s.length()
                && (s.charAt(pos[0]) == '[' || s.startsWith("...", pos[0]))) {
            if (s.startsWith("...", pos[0])) {
                pos[0] += 3;
                t = JType.array(t);
                continue;
            }
            int save = pos[0];
            pos[0]++;
            if (skipWs(s, pos) && pos[0] < s.length() && s.charAt(pos[0]) == ']') {
                pos[0]++;
                t = JType.array(t);
            } else {
                pos[0] = save;
                break;
            }
        }
        return t;
    }

    private static JType parseType(String s, int[] pos) {
        if (!skipWs(s, pos) || pos[0] >= s.length()) return null;
        char c = s.charAt(pos[0]);
        if (c == '?') {
            pos[0]++;
            if (!skipWs(s, pos)) return JType.wildcard(JType.WC_UNBOUNDED, null);
            if (matchWord(s, pos, "extends")) {
                JType b = parseType(s, pos);
                return JType.wildcard(JType.WC_EXTENDS, b);
            }
            if (matchWord(s, pos, "super")) {
                JType b = parseType(s, pos);
                return JType.wildcard(JType.WC_SUPER, b);
            }
            return JType.wildcard(JType.WC_UNBOUNDED, null);
        }
        String name = readName(s, pos);
        if (name == null || name.length() == 0) return null;
        JType prim = primitive(name);
        if (prim != null) return prim;
        if ("void".equals(name)) return JType.voidType();
        JType[] args = null;
        if (skipWs(s, pos) && pos[0] < s.length() && s.charAt(pos[0]) == '<') {
            pos[0]++;
            ArrayList<JType> list = new ArrayList<JType>();
            while (true) {
                JType a = parseType(s, pos);
                if (a != null) list.add(a);
                if (!skipWs(s, pos) || pos[0] >= s.length()) break;
                char d = s.charAt(pos[0]);
                if (d == ',') { pos[0]++; continue; }
                if (d == '>') { pos[0]++; break; }
                break;
            }
            args = list.toArray(new JType[0]);
        }
        return JType.classType(name, args);
    }

    /**
     * 读一个限定名(允许点号、$、以及嵌套泛型后继续点号, 如 Outer<String>.Inner)。
     * Reads a qualified name, allowing dots, '$' and dots after nested generics such as
     * Outer<String>.Inner.
     */
    private static String readName(String s, int[] pos) {
        StringBuilder sb = new StringBuilder();
        while (pos[0] < s.length()) {
            char c = s.charAt(pos[0]);
            // 变长参数的省略号不属于限定名, 留给 parse() 的尾随后缀处理
            // The varargs ellipsis is not part of a qualified name; parse() handles it as a suffix.
            if (s.startsWith("...", pos[0])) break;
            if (Character.isJavaIdentifierPart(c) || c == '.' || c == '$') {
                sb.append(c);
                pos[0]++;
                continue;
            }
            break;
        }
        return sb.toString();
    }

    private static boolean matchWord(String s, int[] pos, String word) {
        if (s.regionMatches(pos[0], word, 0, word.length())) {
            int after = pos[0] + word.length();
            if (after >= s.length() || !Character.isJavaIdentifierPart(s.charAt(after))) {
                pos[0] = after;
                return true;
            }
        }
        return false;
    }

    private static boolean skipWs(String s, int[] pos) {
        while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
        return pos[0] < s.length();
    }

    private static JType primitive(String n) {
        if ("int".equals(n) || "long".equals(n) || "short".equals(n) || "byte".equals(n)
                || "char".equals(n) || "boolean".equals(n) || "float".equals(n)
                || "double".equals(n)) {
            return JType.primitive(n);
        }
        return null;
    }
}
