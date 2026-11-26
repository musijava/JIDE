package com.jide.app.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MiniJson {

    private final String s;
    private int i;

    private MiniJson(String s) { this.s = s; }

    /**
     * 解析: 成功返回 Map/List/String/Double/Boolean/null, 失败返回 null。
     * Parses into Map/List/String/Double/Boolean/null; returns null on failure.
     */
    public static Object parse(String text) {
        if (text == null) return null;
        MiniJson p = new MiniJson(text);
        try {
            p.ws();
            Object v = p.value();
            p.ws();
            // 尾部还有内容 -> 不是合法 JSON。
            // Trailing content means invalid JSON.
            if (p.i != p.s.length()) return null;
            return v;
        } catch (Throwable t) {
            return null;
        }
    }

    // 读取便捷方法
    // Read helpers

    /**
     * text 解析成对象; 不是对象返回 null。
     * Parses text into a map; anything else returns null.
     */
    public static Map<String, Object> parseObject(String text) {
        Object o = parse(text);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (o instanceof Map) ? (Map<String, Object>) o : null;
        return m;
    }

    /**
     * 取字符串字段; 缺失/类型不符返回 def。
     * Reads a string field; a missing field or a wrong type returns def.
     */
    public static String str(Map<String, Object> m, String key, String def) {
        if (m == null) return def;
        Object v = m.get(key);
        return (v instanceof String) ? (String) v : def;
    }

    /**
     * 取字符串数组字段; 缺失/类型不符返回空表(元素必须是字符串)。
     * Reads a string-list field; a missing field or a wrong type returns an empty list, and
     * every element must be a string.
     */
    public static List<String> strList(Map<String, Object> m, String key) {
        List<String> out = new ArrayList<String>();
        if (m == null) return out;
        Object v = m.get(key);
        if (!(v instanceof List)) return out;
        List<?> l = (List<?>) v;
        for (int k = 0; k < l.size(); k++) {
            if (l.get(k) instanceof String) out.add((String) l.get(k));
        }
        return out;
    }

    /**
     * 取对象字段。
     * Reads a nested object field.
     */
    public static Map<String, Object> obj(Map<String, Object> m, String key) {
        if (m == null) return null;
        Object v = m.get(key);
        @SuppressWarnings("unchecked")
        Map<String, Object> r = (v instanceof Map) ? (Map<String, Object>) v : null;
        return r;
    }

    /**
     * 取整数字段; 缺失/类型不符返回 def。
     * Reads an int field; a missing field or a wrong type returns def.
     */
    public static int num(Map<String, Object> m, String key, int def) {
        if (m == null) return def;
        Object v = m.get(key);
        if (v instanceof Double) return (int) Math.round((Double) v);
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Throwable ignore) { }
        }
        return def;
    }

    // 写出
    // Writing out

    /**
     * 序列化(Map/List/String/Number/Boolean/null); 缩进 2 空格便于人读。
     * Serializes Map/List/String/Number/Boolean/null with two-space indentation for readers.
     */
    public static String write(Object v) {
        StringBuilder sb = new StringBuilder();
        writeTo(sb, v, 0);
        sb.append('\n');
        return sb.toString();
    }

    private static void writeTo(StringBuilder sb, Object v, int depth) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof String) { writeString(sb, (String) v); return; }
        if (v instanceof Boolean) { sb.append(v.toString()); return; }
        if (v instanceof Number) { sb.append(v.toString()); return; }
        if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append("{\n");
            int n = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                indent(sb, depth + 1);
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(": ");
                writeTo(sb, e.getValue(), depth + 1);
                if (++n < m.size()) sb.append(',');
                sb.append('\n');
            }
            indent(sb, depth);
            sb.append('}');
            return;
        }
        if (v instanceof List) {
            List<?> l = (List<?>) v;
            if (l.isEmpty()) { sb.append("[]"); return; }
            sb.append("[\n");
            for (int k = 0; k < l.size(); k++) {
                indent(sb, depth + 1);
                writeTo(sb, l.get(k), depth + 1);
                if (k + 1 < l.size()) sb.append(',');
                sb.append('\n');
            }
            indent(sb, depth);
            sb.append(']');
            return;
        }
        writeString(sb, String.valueOf(v));
    }

    private static void indent(StringBuilder sb, int depth) {
        for (int k = 0; k < depth; k++) sb.append("  ");
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", Integer.valueOf(c)));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    // 递归下降
    // Recursive descent

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
            else break;
        }
    }

    private Object value() {
        if (i >= s.length()) throw new IllegalStateException("eof");
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (c == 't' || c == 'f') return bool();
        if (c == 'n') { expect("null"); return null; }
        return number();
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        i++;   // {
        ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            String key = string();
            ws();
            if (i >= s.length() || s.charAt(i) != ':') throw new IllegalStateException("colon");
            i++;
            ws();
            m.put(key, value());
            ws();
            if (i >= s.length()) throw new IllegalStateException("eof");
            char c = s.charAt(i++);
            if (c == '}') return m;
            if (c != ',') throw new IllegalStateException("comma");
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<Object>();
        i++;   // [
        ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
        while (true) {
            ws();
            l.add(value());
            ws();
            if (i >= s.length()) throw new IllegalStateException("eof");
            char c = s.charAt(i++);
            if (c == ']') return l;
            if (c != ',') throw new IllegalStateException("comma");
        }
    }

    private String string() {
        if (i >= s.length() || s.charAt(i) != '"') throw new IllegalStateException("quote");
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return sb.toString();
            if (c != '\\') { sb.append(c); continue; }
            if (i >= s.length()) throw new IllegalStateException("escape");
            char e = s.charAt(i++);
            switch (e) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    if (i + 4 > s.length()) throw new IllegalStateException("unicode");
                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: throw new IllegalStateException("escape " + e);
            }
        }
        throw new IllegalStateException("eof string");
    }

    private Boolean bool() {
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        throw new IllegalStateException("bool");
    }

    private Double number() {
        int start = i;
        if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        while (i < s.length()) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') i++;
            else break;
        }
        if (start == i) throw new IllegalStateException("number");
        return Double.valueOf(Double.parseDouble(s.substring(start, i)));
    }

    private void expect(String lit) {
        if (!s.startsWith(lit, i)) throw new IllegalStateException(lit);
        i += lit.length();
    }
}
