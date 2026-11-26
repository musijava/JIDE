package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.project.ProjectSourceModel;

public final class CompletionReuse {

    public static final class Snapshot {
        public final String text;
        public final int off;
        public final String classpathKey;
        public final boolean caseSensitive;
        public final String matchMode;
        public final List<EcjCompletionCore.Entry> entries;
        public final String filePath;
        public final ProjectSourceModel.Snapshot project;

        public Snapshot(String text, int off, String classpathKey, boolean caseSensitive,
                List<EcjCompletionCore.Entry> entries) {
            this(text, off, classpathKey, caseSensitive, entries, null, null);
        }

        public Snapshot(String text, int off, String classpathKey, boolean caseSensitive,
                List<EcjCompletionCore.Entry> entries, String filePath,
                ProjectSourceModel.Snapshot project) {
            this(text, off, classpathKey, caseSensitive, entries, filePath, project, CompletionMatching.PREFIX);
        }

        public Snapshot(String text, int off, String classpathKey, boolean caseSensitive,
                List<EcjCompletionCore.Entry> entries, String filePath,
                ProjectSourceModel.Snapshot project, String matchMode) {
            this.text = text;
            this.off = off;
            this.classpathKey = classpathKey;
            this.caseSensitive = caseSensitive;
            this.matchMode = CompletionMatching.normalize(matchMode);
            this.entries = entries;
            this.filePath = filePath;
            this.project = project;
        }
    }

    private CompletionReuse() { }

    /**
     * 纯前缀增长时返回按新前缀过滤后的候选; 不满足复用条件返回 null。
     * 条件: 类路径与大小写一致; 光标右移; 增长区间全为标识符字符;
     * 旧光标之前的文本一致; 新光标之后的文本一致(尾部未被改动)。
     * Return the candidates filtered by the new prefix when it grows as a plain prefix; return
     * null when reuse does not apply.
     * The conditions: the classpath and case sensitivity match, the caret moved right, the grown
     * range holds only identifier characters, the text before the old caret matches, and the text
     * after the new caret matches, so the tail is unchanged.
     */
    public static List<EcjCompletionCore.Entry> reuse(Snapshot prev, String text, int off,
            String classpathKey, boolean caseSensitive, String prefix) {
        return reuse(prev, text, off, classpathKey, caseSensitive, prefix, null, null);
    }

    public static List<EcjCompletionCore.Entry> reuse(Snapshot prev, String text, int off,
            String classpathKey, boolean caseSensitive, String prefix, String filePath,
            ProjectSourceModel.Snapshot project) {
        return reuse(prev, text, off, classpathKey, caseSensitive, prefix, filePath, project, CompletionMatching.PREFIX);
    }

    public static List<EcjCompletionCore.Entry> reuse(Snapshot prev, String text, int off,
            String classpathKey, boolean caseSensitive, String prefix, String filePath,
            ProjectSourceModel.Snapshot project, String matchMode) {
        if (prev == null || prev.entries == null || prev.text == null) return null;
        if (!prev.matchMode.equals(CompletionMatching.normalize(matchMode))) return null;
        if (!java.util.Objects.equals(prev.filePath, filePath)
                || !sameDependencies(prev.project, project, filePath)) return null;
        if (prev.caseSensitive != caseSensitive) return null;
        if (prev.classpathKey == null ? classpathKey != null
                : !prev.classpathKey.equals(classpathKey)) return null;
        if (off <= prev.off) return null;
        if (text.length() != prev.text.length() + (off - prev.off)) return null;
        // 旧光标左侧必须是标识符字符(确属"正在输入的词"), 否则上下文已变
        // The character left of the old caret must be an identifier part, so the caret really
        // sits inside the word being typed; otherwise the context has changed.
        if (prev.off <= 0 || !Character.isJavaIdentifierPart(text.charAt(prev.off - 1))) return null;
        if (!text.regionMatches(0, prev.text, 0, prev.off)) return null;
        if (!text.regionMatches(off, prev.text, prev.off, prev.text.length() - prev.off)) return null;
        for (int i = prev.off; i < off; i++) {
            if (!Character.isJavaIdentifierPart(text.charAt(i))) return null;
        }
        return filterByPrefix(prev.entries, prefix, caseSensitive, matchMode);
    }

    /**
     * 自身前缀增长已在上方检查；其余工作副本必须完全一致。
     * Own prefix growth is checked above; every other working copy must remain identical.
     */
    public static boolean sameDependencies(ProjectSourceModel.Snapshot previous,
            ProjectSourceModel.Snapshot current, String filePath) {
        if (previous == current) return true;
        if (previous == null || current == null) return false;
        java.util.Map<String, String> left = previous.sources(), right = current.sources();
        for (java.util.Map.Entry<String, String> entry : left.entrySet()) {
            if (entry.getKey().equals(filePath)) continue;
            if (!entry.getValue().equals(right.get(entry.getKey()))) return false;
        }
        for (String path : right.keySet())
            if (!path.equals(filePath) && !left.containsKey(path)) return false;
        return true;
    }

    /**
     * 按前缀过滤并去重，再按新的前缀重新排序。
     * Filter by the prefix, remove duplicates, then sort again by the new prefix.
     */
    public static List<EcjCompletionCore.Entry> filterByPrefix(
            List<EcjCompletionCore.Entry> src, String prefix, boolean caseSensitive) {
        return filterByPrefix(src, prefix, caseSensitive, CompletionMatching.PREFIX);
    }

    public static List<EcjCompletionCore.Entry> filterByPrefix(
            List<EcjCompletionCore.Entry> src, String prefix, boolean caseSensitive, String matchMode) {
        ArrayList<EcjCompletionCore.Entry> out = new ArrayList<EcjCompletionCore.Entry>();
        if (src == null) return out;
        // 去重键必须带参数表: 只按名字去重会把重载折成一条。
        // The deduplication key must include the parameter list; deduplicating by name alone
        // folds overloads into one entry.
        HashSet<String> seen = new HashSet<String>();
        for (EcjCompletionCore.Entry e : src) {
            if (e == null || e.text == null) continue;
            if (!CompletionMatching.matches(e.text, prefix == null ? "" : prefix, caseSensitive, matchMode)) continue;
            // 同名字段与零参数方法也必须分开：null 是字段，空字符串是 foo()。
            // A field and a no-argument method with the same name stay separate as well: null
            // means a field, and an empty string means foo().
            String key = e.text + "|" + (e.params == null ? "F" : "M|" + e.params);
            // 显示参数会省略包名：choose(a.Foo) 和 choose(b.Foo) 都可能显示 Foo。
            // 真实方法身份保留完整类型签名；字段仍沿用名字遮蔽规则。
            // Displayed parameters omit the package name, so choose(a.Foo) and choose(b.Foo) can
            // both display Foo.
            // A real method identity keeps its full type signature, while a field still follows
            // the name-shadowing rule.
            if (e.params != null && e.relevance.identity != null)
                key += "|I|" + e.relevance.identity;
            // 不同包中的同名工程类必须都可选；详情里保留全限定名以区分。
            // Same-named project classes from different packages must all stay selectable, and
            // the details keep the fully qualified name to tell them apart.
            if (e.kind == EcjCompletionCore.K_TYPE) key += "|" + e.detail;
            if (!seen.add(key)) continue;
            out.add(e);
        }
        return CompletionRank.rank(out, prefix);
    }

}
