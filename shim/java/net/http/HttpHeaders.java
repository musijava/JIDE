package java.net.http;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * `java.net.http.HttpHeaders` 的兼容实现(随 APK 发布)。
 * 签名照 JDK 对齐, 语义: 头名大小写不敏感, 值不可变。
 */
public final class HttpHeaders {

    private final Map<String, List<String>> map;

    HttpHeaders(Map<String, List<String>> headers) {
        Map<String, List<String>> m = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        if (headers != null) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                m.put(e.getKey(), Collections.unmodifiableList(new ArrayList<String>(e.getValue())));
            }
        }
        this.map = Collections.unmodifiableMap(m);
    }

    public Optional<String> firstValue(String name) {
        java.util.Objects.requireNonNull(name);
        List<String> vs = map.get(name);
        return (vs == null || vs.isEmpty()) ? Optional.<String>empty() : Optional.of(vs.get(0));
    }

    public List<String> allValues(String name) {
        java.util.Objects.requireNonNull(name);
        List<String> vs = map.get(name);
        return (vs == null) ? Collections.<String>emptyList() : vs;
    }

    public Map<String, List<String>> map() {
        return map;
    }

    /** 无值返回empty，非法数值按JDK抛NumberFormatException。 */
    public java.util.OptionalLong firstValueAsLong(String name) {
        java.util.Objects.requireNonNull(name);
        List<String> vs = map.get(name);
        if (vs == null || vs.isEmpty()) return java.util.OptionalLong.empty();
        return java.util.OptionalLong.of(Long.parseLong(vs.get(0)));
    }

    /** JDK 语义: trim后过滤，大小写重复头名拒绝，保存独立不可变副本。 */
    public static HttpHeaders of(Map<String, List<String>> headerMap,
            java.util.function.BiPredicate<String, String> filter) {
        java.util.Objects.requireNonNull(headerMap);
        java.util.Objects.requireNonNull(filter);
        Map<String, List<String>> out = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        java.util.Set<String> emptyNames = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, List<String>> e : headerMap.entrySet()) {
                String name = java.util.Objects.requireNonNull(e.getKey()).trim();
                if (name.isEmpty()) throw new IllegalArgumentException("empty header name");
                java.util.Objects.requireNonNull(e.getValue());
                List<String> keep = new ArrayList<String>();
                for (String v : e.getValue()) {
                    String value = java.util.Objects.requireNonNull(v).trim();
                    if (filter.test(name, value)) keep.add(value);
                }
                if (keep.isEmpty()) {
                    if (out.containsKey(name) || !emptyNames.add(name)) throw new IllegalArgumentException("duplicate header name: " + name);
                } else if (out.put(name, keep) != null) throw new IllegalArgumentException("duplicate header name: " + name);
        }
        return new HttpHeaders(out);
    }

    @Override public String toString() { return map.toString(); }

    @Override public final boolean equals(Object o) {
        return (o instanceof HttpHeaders) && map.equals(((HttpHeaders) o).map);
    }

    @Override public final int hashCode() {
        int hash = 0;
        for (Map.Entry<String, List<String>> entry : map.entrySet())
            hash += entry.getKey().toLowerCase(Locale.ROOT).hashCode() ^ entry.getValue().hashCode();
        return hash;
    }

    /** 便于内部构造(不做 public 的 JDK 没有的方法暴露) */
    static Map<String, List<String>> lower(Map<String, List<String>> in) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, List<String>> e : in.entrySet()) {
            out.put(e.getKey().toLowerCase(Locale.US), e.getValue());
        }
        return out;
    }
}
