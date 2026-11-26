package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import com.jide.app.lang.JavaHighlighter;

public final class CodeCompleter {

    public static final class Item {
        public final String text;
        public final int count;
        public final boolean keyword;
        public Item(String text, int count, boolean keyword) {
            this.text = text;
            this.count = count;
            this.keyword = keyword;
        }
    }

    private final Map<String, Integer> mCounts = new HashMap<String, Integer>();
    private final List<String> mKeywords;

    public CodeCompleter(List<String> keywords) {
        mKeywords = (keywords != null) ? keywords : new ArrayList<String>();
    }

    /**
     * 喂入一行的 token 化结果, 收集标识符词频(跳过字符串/注释)。
     * Feeds one line of tokens and counts identifier frequencies, skipping strings and comments.
     */
    public void addLine(JavaHighlighter.Token[] tokens, int count, CharSequence line) {
        addLine(tokens, count, line, -1);
    }

    /**
     * 喂入一行; skipEnd>=0 时跳过"结束列恰好等于 skipEnd"的标识符
     * (用于排除光标处正在输入的半个词, 避免它成为自己的候选)
     * Feeds one line; when skipEnd is at least 0, identifiers ending exactly at skipEnd are
     * skipped, which drops the half-typed word at the caret so it cannot become its own
     * candidate.
     */
    public void addLine(JavaHighlighter.Token[] tokens, int count, CharSequence line, int skipEnd) {
        for (int k = 0; k < count; k++) {
            JavaHighlighter.Token t = tokens[k];
            if (skipEnd >= 0 && t.end == skipEnd) continue;
            if (t.type != JavaHighlighter.T_PLAIN) continue;
            if (t.end <= t.start) continue;
            if (!Character.isJavaIdentifierStart(line.charAt(t.start))) continue;
            boolean ok = true;
            for (int i = t.start + 1; i < t.end; i++) {
                if (!Character.isJavaIdentifierPart(line.charAt(i))) { ok = false; break; }
            }
            if (!ok) continue;
            String w = line.subSequence(t.start, t.end).toString();
            Integer c = mCounts.get(w);
            mCounts.put(w, c == null ? 1 : c.intValue() + 1);
        }
    }

    /**
     * 按前缀查询, 最多 limit 条。
     * Queries by prefix, returning at most limit entries.
     */
    public List<Item> query(String prefix, int limit) {
        return query(prefix, limit, true);
    }

    /**
     * 查询候选; caseSensitive=false 时前缀匹配忽略大小写(同 IDEA 默认)。
     * Queries candidates; with caseSensitive false the prefix match ignores case, as IDEA does
     * by default.
     */
    public List<Item> query(String prefix, int limit, boolean caseSensitive) {
        return query(prefix, limit, caseSensitive, CompletionMatching.PREFIX);
    }

    public List<Item> query(String prefix, int limit, boolean caseSensitive, String matchMode) {
        List<Item> out = new ArrayList<Item>();
        HashSet<String> seen = new HashSet<String>();
        for (String kw : mKeywords) {
            if (CompletionMatching.matches(kw, prefix, caseSensitive, matchMode) && seen.add(kw)) {
                Integer c = mCounts.get(kw);
                out.add(new Item(kw, c == null ? 0 : c.intValue(), true));
            }
        }
        for (Map.Entry<String, Integer> en : mCounts.entrySet()) {
            String w = en.getKey();
            if (CompletionMatching.matches(w, prefix, caseSensitive, matchMode) && seen.add(w)) {
                out.add(new Item(w, en.getValue().intValue(), false));
            }
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                if (a.count != b.count) return b.count - a.count;
                if (a.text.length() != b.text.length()) return a.text.length() - b.text.length();
                return a.text.compareTo(b.text);
            }
        });
        if (out.size() > limit) return new ArrayList<Item>(out.subList(0, limit));
        return out;
    }

    public void clear() {
        mCounts.clear();
    }

}
