package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjCompletionCore.Entry;

public final class CompletionRank {
    // Provider 元数据在排序之外仍然有用；它不是硬性的来源屏障。
    // Provider metadata remains useful outside sorting; it is not a hard source barrier.
    public static final int P_IMPORT_HEADER = 7000;
    public static final int P_LOCAL = 6000;
    public static final int P_MEMBER = 5000;
    public static final int P_PROJECT_TYPE = 4000;
    public static final int P_LIBRARY_TYPE = 3000;

    public static final class Relevance {
        public static final Relevance NONE = new Relevance(0, false, 100, false, false, null, "", 0, 0);
        /**
         * 0：不匹配/未知，1：可赋值，2：与期望类型完全一致。
         * 0: no match/unknown, 1: assignable, 2: exact expected type.
         */
        public final int expected;
        public final boolean valueContext, deprecated, objectMember;
        /**
         * 数值越小越近；成员的距离值里为局部变量留了一个档位。
         * Smaller is closer; member distances include a slot for locals.
         */
        public final int proximity;
        public final String identity, context;
        public final int useCount, lastUse;
        private final boolean qualifiedMember;

        public Relevance(int expected, boolean valueContext, int proximity,
                boolean deprecated, boolean objectMember, String identity, String context,
                int useCount, int lastUse) {
            this(expected, valueContext, proximity, deprecated, objectMember, identity, context,
                    useCount, lastUse, false);
        }

        private Relevance(int expected, boolean valueContext, int proximity,
                boolean deprecated, boolean objectMember, String identity, String context,
                int useCount, int lastUse, boolean qualifiedMember) {
            this.expected = expected;
            this.valueContext = valueContext;
            this.proximity = proximity;
            this.deprecated = deprecated;
            this.objectMember = objectMember;
            this.identity = identity;
            this.context = context == null ? "" : context;
            this.useCount = Math.max(0, useCount);
            this.lastUse = Math.max(0, lastUse);
            this.qualifiedMember = qualifiedMember;
        }

        Relevance ranked(int count, int recent, boolean qualifiedMember) {
            return new Relevance(expected, valueContext, proximity, deprecated, objectMember,
                    identity, context, count, recent, qualifiedMember || this.qualifiedMember);
        }
    }

    private CompletionRank() { }

    /**
     * 完整的符号/签名加位置上下文；局部变量与关键字没有统计数据。
     * Full symbol/signature plus location context; locals and keywords have no statistics.
     */
    public static String statisticsKey(Entry entry) {
        Relevance r = entry.relevance;
        if (r.identity == null || entry.kind == EcjCompletionCore.K_VAR
                || entry.kind == EcjCompletionCore.K_KEYWORD) return null;
        return part(r.context) + part(r.identity) + part(entry.text)
                + (entry.kind == EcjCompletionCore.K_TYPE ? "T"
                    : entry.params == null ? "F" : "M" + part(entry.params));
    }

    private static String part(String value) {
        String s = value == null ? "" : value;
        return s.length() + ":" + s;
    }

    /**
     * 初次排序把使用统计固化进每个不可变条目，供之后的前缀复用。
     * Initial ranking freezes usage into each immutable entry for later prefix reuse.
     */
    public static List<Entry> rank(List<Entry> source, String prefix, Map<String, Integer> usage) {
        return rank(source, prefix, usage, false);
    }

    /**
     * 在初次排序与后续的前缀过滤中都纳入声明的归属。
     * Include declaration ownership in both the initial order and subsequent prefix filtering.
     */
    public static List<Entry> rank(List<Entry> source, String prefix, Map<String, Integer> usage,
            boolean qualifiedMember) {
        if (source == null) return null;
        ArrayList<Entry> prepared = new ArrayList<Entry>(source.size());
        for (Entry e : source) {
            if (e == null || e.text == null) continue;
            if (e.relevance == Relevance.NONE && e.kind == EcjCompletionCore.K_TYPE) {
                String fqn = e.detail != null && e.detail.indexOf('.') >= 0 ? e.detail : null;
                e = e.withRelevance(new Relevance(0, false,
                        e.priority == P_PROJECT_TYPE ? 4 : 5, false, false, fqn, "", 0, 0));
            }
            Relevance facts = e.relevance;
            e = e.withRelevance(facts.ranked(CompletionStatistics.count(usage, e.statisticsKey),
                    CompletionStatistics.recent(usage, e.statisticsKey), qualifiedMember));
            prepared.add(e);
        }
        return rank(prepared, prefix);
    }

    /**
     * 重新计算前缀相关的权重，同时保留本次请求的语义与统计事实。
     * Re-evaluate prefix weighers, preserving the request's semantic and statistical facts.
     */
    public static List<Entry> rank(List<Entry> source, final String prefix) {
        if (source == null || source.size() < 2) return source;
        ArrayList<Entry> out = new ArrayList<Entry>(source);
        final Comparator<Entry> semantic = new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                int c = earlyCompare(a, b, prefix);
                if (c != 0) return c;
                c = Integer.compare(kind(a), kind(b));
                if (c != 0) return c;
                c = Integer.compare(b.relevance.expected, a.relevance.expected);
                if (c != 0) return c;
                c = Boolean.compare(a.relevance.deprecated, b.relevance.deprecated);
                if (c != 0) return c;
                c = Boolean.compare(a.relevance.objectMember, b.relevance.objectMember);
                if (c != 0) return c;
                c = Integer.compare(proximity(a), proximity(b));
                if (c != 0) return c;
                c = Integer.compare(b.relevance.useCount, a.relevance.useCount);
                if (c != 0) return c;
                c = naturalCompare(a.text, b.text);
                if (c != 0) return c;
                c = a.text.compareTo(b.text);
                if (c != 0) return c;
                c = Integer.compare(parameterCount(a.params), parameterCount(b.params));
                if (c != 0) return c;
                c = safe(a.params).compareTo(safe(b.params));
                if (c != 0) return c;
                c = safe(a.relevance.identity).compareTo(safe(b.relevance.identity));
                if (c != 0) return c;
                c = safe(a.detail).compareTo(safe(b.detail));
                return c != 0 ? c : Integer.compare(a.kind, b.kind);
            }
        };
        Collections.sort(out, semantic);
        // IDEA 的 StatisticsWeigher 会保留下游排序中最前面的那批统计为 EMPTY 的条目。
        // 在那个受保护的前缀之后，只在早期权重分组内应用新鲜度；
        // 把它做成分组器，可以避免 local 与已用条目之间不具传递性的比较器。
        // IDEA StatisticsWeigher keeps the downstream leading EMPTY-statistics entries.
        // Apply recency within early-weigher groups after that protected prefix. Doing
        // this as a classifier avoids a non-transitive local-vs-used-item comparator.
        int begin = 0;
        while (begin < out.size()) {
            int end = begin + 1;
            while (end < out.size() && earlyCompare(out.get(begin), out.get(end), prefix) == 0) end++;
            int first = begin;
            while (first < end && statisticsEmpty(out.get(first))) first++;
            Collections.sort(out.subList(first, end), new Comparator<Entry>() {
                @Override public int compare(Entry a, Entry b) {
                    int c = Integer.compare(b.relevance.lastUse, a.relevance.lastUse);
                    return c != 0 ? c : semantic.compare(a, b);
                }
            });
            begin = end;
        }
        return out;
    }

    private static boolean statisticsEmpty(Entry e) {
        return e.kind == EcjCompletionCore.K_VAR || e.kind == EcjCompletionCore.K_KEYWORD;
    }

    private static int earlyCompare(Entry a, Entry b, String prefix) {
        int c = Integer.compare(nameMatch(a.text, prefix), nameMatch(b.text, prefix));
        if (c != 0) return c;
        c = Boolean.compare(b.priority == P_IMPORT_HEADER, a.priority == P_IMPORT_HEADER);
        if (c != 0) return c;
        c = Boolean.compare(voidInValue(a), voidInValue(b));
        if (c != 0) return c;
        // 新鲜度只在上述分组之内应用：它不能把父成员抬到显式接收者同等级声明之上。
        // Recency is applied only within these groups. It cannot lift a parent
        // member over an equally matched declaration of the explicit receiver.
        return Boolean.compare(b.relevance.qualifiedMember && b.directMember,
                a.relevance.qualifiedMember && a.directMember);
    }

    public static int nameMatch(String name, String prefix) {
        if (prefix == null || prefix.length() == 0) return 0;
        if (name.equals(prefix)) return 0;
        if (name.equalsIgnoreCase(prefix)) return 1;
        return name.startsWith(prefix) ? 2 : 3;
    }

    private static boolean voidInValue(Entry e) {
        return e.relevance.valueContext && e.params != null && "void".equals(e.detail);
    }

    private static int kind(Entry e) {
        boolean variable = e.kind == EcjCompletionCore.K_VAR
                || ((e.kind == EcjCompletionCore.K_FIELD || e.kind == EcjCompletionCore.K_MEMBER)
                    && e.params == null && !e.staticMember);
        if (variable) return e.relevance.expected > 0 ? 0 : 1;
        if (e.kind == EcjCompletionCore.K_TYPE) return 3;
        if (e.kind == EcjCompletionCore.K_KEYWORD) return 4;
        return 2;
    }

    private static int proximity(Entry e) {
        if (e.kind == EcjCompletionCore.K_VAR) return 0;
        if (e.relevance.proximity != 100) return e.relevance.proximity;
        if (e.priority <= P_MEMBER && e.priority > P_PROJECT_TYPE) return P_MEMBER - e.priority + 1;
        return e.kind == EcjCompletionCore.K_TYPE ? 5 : 1;
    }

    private static int parameterCount(String params) {
        if (params == null) return -1;
        if (params.length() == 0) return 0;
        int count = 1, depth = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) count++;
        }
        return count;
    }

    private static String safe(String s) { return s == null ? "" : s; }

    /**
     * 名称的自然顺序：item2 排在 item10 之前，且不解析无界数字。
     * Natural name order: item2 before item10, without parsing unbounded numbers.
     */
    private static int naturalCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char left = a.charAt(i), right = b.charAt(j);
            if (left >= '0' && left <= '9' && right >= '0' && right <= '9') {
                int ae = i, be = j, az = i, bz = j;
                while (ae < a.length() && a.charAt(ae) >= '0' && a.charAt(ae) <= '9') ae++;
                while (be < b.length() && b.charAt(be) >= '0' && b.charAt(be) <= '9') be++;
                while (az < ae && a.charAt(az) == '0') az++;
                while (bz < be && b.charAt(bz) == '0') bz++;
                int c = Integer.compare(ae - az, be - bz);
                if (c != 0) return c;
                for (int n = 0; n < ae - az; n++) {
                    c = a.charAt(az + n) - b.charAt(bz + n);
                    if (c != 0) return c;
                }
                c = Integer.compare(ae - i, be - j);
                if (c != 0) return c;
                i = ae;
                j = be;
            } else {
                int c = Character.toLowerCase(left) - Character.toLowerCase(right);
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
