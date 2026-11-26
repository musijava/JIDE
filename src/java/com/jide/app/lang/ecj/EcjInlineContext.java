package com.jide.app.lang.ecj;

import com.jide.app.inline.InlineCompletionEvidence;
import com.jide.app.project.ProjectSourceModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class EcjInlineContext {
    public static final int MAX_CHARACTERS = 6000;
    public static final int MAX_APPROXIMATE_TOKENS = 1500;

    private EcjInlineContext() { }

    /**
     * 缺失绑定时不猜测 API；源码声明的约束仍然有效。
     * Missing bindings never become guessed APIs; source declaration restrictions remain useful.
     */
    public static String collect(String source, int caret, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, EcjCompletionCore.Cancel cancel) {
        return collect(source, caret, roots, filePath, project, cancel, null);
    }

    /**
     * 在可能耗时的绑定解析前先发布仅源码的约束。
     * Publishes source-only restrictions before potentially slow binding resolution.
     */
    public static String collect(String source, int caret, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, EcjCompletionCore.Cancel cancel,
            java.util.function.Consumer<String> sourceFacts) {
        if (source == null || caret < 0 || caret > source.length()) return "";
        if (cancel == null) cancel = EcjCompletionCore.Cancel.NEVER;
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return "";
        Facts facts = new Facts();
        try {
            EcjInlineConstraints.collect(source, caret, facts, cancel);
        // 独立收集绑定事实。
        // Binding facts are collected independently.
        } catch (RuntimeException unavailable) { }
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return "";
        if (sourceFacts != null) sourceFacts.accept(facts.render());
        try {
            if (roots != null && roots.length > 0)
                EcjCompletionCore.collectInlineFacts(source, caret, roots.clone(), filePath, project, cancel, facts);
        } catch (Throwable unavailable) {
            // 声明约束不要求每个被引用的类型都能解析。
            // Declaration constraints do not require every referenced type to resolve.
        }
        return cancel.isCancelled() || Thread.currentThread().isInterrupted() ? "" : facts.render();
    }

    static final class Facts {
        static final int CONSTRAINT = 0, CORE = 1, API = 2, SOURCE = 3;
        private static final int[] MAX_CANDIDATES = { 256, 128, 288, 96 };
        private final List<Fact> candidates = new ArrayList<Fact>();
        private final Set<String> seen = new HashSet<String>();
        private int omitted;

        void add(String line) { add(CORE, "scope", 100, line); }

        void add(int lane, String group, int priority, String line) {
            if (line == null || line.isEmpty()) return;
            // 过大的声明整体略过，绝不剪成虚构的签名。
            // Oversized declarations are omitted whole, never cut into fictitious signatures.
            if (line.length() > MAX_CHARACTERS) { omitted++; return; }
            StringBuilder safe = new StringBuilder();
            for (int offset = 0; offset < line.length();) {
                int point = line.codePointAt(offset);
                offset += Character.charCount(point);
                safe.appendCodePoint((Character.isISOControl(point) && point != '\n' && point != '\t')
                        || point == 0x2028 || point == 0x2029 ? ' ' : point);
            }
            String value = safe.toString().replace("*/", "* /").replace("/*", "/ *") + '\n';
            if (seen.contains(value)) return;
            Fact fact = new Fact(lane, group, priority, value);
            int count = 0;
            Map<String, Integer> retained = new HashMap<String, Integer>();
            for (Fact existing : candidates) if (existing.lane == lane) {
                count++;
                Integer size = retained.get(existing.group);
                retained.put(existing.group, size == null ? 1 : size + 1);
            }
            if (count == MAX_CANDIDATES[lane]) {
                int worst = -1;
                int worstRank = Integer.MAX_VALUE;
                for (int i = 0; i < candidates.size(); i++) {
                    Fact existing = candidates.get(i);
                    if (existing.lane != lane) continue;
                    // 在达到上限之前和渲染时都要应用分组公平。
                    // Apply group fairness before the cap as well as when rendering.
                    int rank = existing.priority - (retained.get(existing.group) - 1) * 24;
                    if (rank <= worstRank) { worst = i; worstRank = rank; }
                }
                omitted++;
                Integer groupSize = retained.get(group);
                if (worst < 0 || worstRank >= priority - (groupSize == null ? 0 : groupSize * 24)) return;
                seen.remove(candidates.remove(worst).value);
            }
            seen.add(value);
            candidates.add(fact);
        }

        String render() {
            if (candidates.isEmpty()) return "";
            for (Fact fact : candidates) fact.selected = false;
            StringBuilder text = new StringBuilder();
            Map<String, Integer> groups = new HashMap<String, Integer>();
            int[] used = { 0, 0 };
            // 为覆盖率记录留出空间；未用完的分道额度在下面共享。
            // Leave room for the coverage record; unused lane quotas are shared below.
            int maxChars = MAX_CHARACTERS - 256, maxTokens = MAX_APPROXIMATE_TOKENS - 96;
            int[] chars = { 2000, 1000, 1800, 800 }, tokens = { 500, 250, 450, 200 };
            for (int lane = 0; lane < 4; lane++)
                drain(text, groups, used, lane, Math.min(maxChars, used[0] + chars[lane]),
                        Math.min(maxTokens, used[1] + tokens[lane]));
            drain(text, groups, used, -1, maxChars, maxTokens);
            int selected = 0;
            for (Fact fact : candidates) if (fact.selected) selected++;
            String coverage = "context coverage: partial; selected=" + selected + "; omitted="
                    + (omitted + candidates.size() - selected) + " (relevance/budget).\n";
            // 先挑选约束项，再在提示里把它们放到可调用或源码示例之后。
            // Select constraints first, then put them after callable/source examples in the prompt.
            // 附近的参考实现不能成为插入位置之前的最后一条指令。
            // A nearby reference implementation must not be the last instruction before insertion.
            List<Fact> chosen = new ArrayList<Fact>();
            for (Fact fact : candidates) if (fact.selected) chosen.add(fact);
            java.util.Collections.sort(chosen, (a, b) -> Integer.compare(a.order, b.order));
            StringBuilder ordered = new StringBuilder();
            for (int lane : new int[] { CORE, API, SOURCE, CONSTRAINT }) {
                if (lane == CONSTRAINT) ordered.append(InlineCompletionEvidence.DECLARATIONS);
                for (Fact fact : chosen) if (fact.lane == lane && !fact.group.equals("cursor-conflict")) ordered.append(fact.value);
            }
            ordered.append(InlineCompletionEvidence.CONFLICTS);
            for (Fact fact : chosen) if (fact.group.equals("cursor-conflict")) ordered.append(fact.value);
            return coverage + ordered;
        }

        private void drain(StringBuilder text, Map<String, Integer> groups, int[] used,
                int lane, int maxChars, int maxTokens) {
            for (;;) {
                Fact best = null;
                int rank = Integer.MIN_VALUE;
                for (Fact fact : candidates) {
                    if (fact.selected || (lane >= 0 && fact.lane != lane)
                            || used[0] + fact.value.length() > maxChars || used[1] + fact.tokens > maxTokens) continue;
                    Integer count = groups.get(fact.group);
                    int score = fact.priority - (count == null ? 0 : count * 24);
                    if (best == null || score > rank) { best = fact; rank = score; }
                }
                if (best == null) return;
                best.selected = true;
                best.order = used[0];
                text.append(best.value);
                used[0] += best.value.length(); used[1] += best.tokens;
                Integer count = groups.get(best.group);
                groups.put(best.group, count == null ? 1 : count + 1);
            }
        }

        private static final class Fact {
            final int lane, priority, tokens;
            final String group, value;
            boolean selected;
            int order;
            Fact(int lane, String group, int priority, String value) {
                this.lane = lane; this.group = group; this.priority = priority; this.value = value;
                tokens = cost(value);
            }
        }

        private static int cost(String value) {
            int cost = 0, previousKind = 0, run = 0;
            for (int offset = 0; offset < value.length();) {
                int point = value.codePointAt(offset);
                offset += Character.charCount(point);
                int kind = point < 128 && (Character.isLetterOrDigit(point) || point == '_' || point == '$') ? 1
                        : point < 128 && Character.isWhitespace(point) ? 2 : 0;
                run = kind != 0 && kind == previousKind ? run + 1 : 1;
                if (kind == 0 || (run - 1) % 4 == 0) cost++;
                previousKind = kind;
            }
            return cost;
        }
    }

    static final class Focus {
        final Map<String, Integer> words = new HashMap<String, Integer>();
        final Set<String> constructions = new java.util.LinkedHashSet<String>();
        private final Map<String, Integer> scores = new HashMap<String, Integer>();
        final String fragment;
        Focus(String source, int caret) {
            this(source, caret, 0, source.length());
        }
        Focus(String source, int caret, int regionStart, int regionEnd) {
            int begin = caret;
            while (begin > 0 && Character.isJavaIdentifierPart(source.charAt(begin - 1))) begin--;
            fragment = source.substring(begin, caret);
            int start = Math.max(Math.max(0, regionStart), caret - 1200);
            int end = Math.min(Math.min(source.length(), regionEnd), caret + 240);
            for (int i = start; i < end;) {
                if (!Character.isJavaIdentifierStart(source.charAt(i))) { i++; continue; }
                int from = i++;
                while (i < end && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                String word = source.substring(from, i);
                int distance = from < caret ? caret - from : (from - caret) * 2;
                int score = Math.max(4, 90 - distance / 12);
                Integer old = words.get(word);
                if (old == null || old < score) words.put(word, score);
            }
            for (int i = start; i + 3 < end; i++) {
                if (!source.startsWith("new", i) || (i > 0 && Character.isJavaIdentifierPart(source.charAt(i - 1)))
                        || !Character.isWhitespace(source.charAt(i + 3))) continue;
                int name = i + 3;
                while (name < end && Character.isWhitespace(source.charAt(name))) name++;
                int finish = name;
                while (finish < end && (Character.isJavaIdentifierPart(source.charAt(finish))
                        || source.charAt(finish) == '.')) finish++;
                String constructed = constructionAtEnd(source, finish);
                if (constructed != null) constructions.add(constructed);
            }
        }
        int score(String name) {
            if (name == null) return 0;
            Integer cached = scores.get(name);
            if (cached != null) return cached;
            Integer exact = words.get(name);
            int score = exact == null ? 0 : exact;
            if (fragment.length() >= 2 && name.startsWith(fragment)) score += 100;
            // 在 camelCase 名称中匹配业务词，不假设存在对应的 API。
            // Match business words in camelCase names without assuming a matching API exists.
            for (String word : name.split("(?<=[a-z0-9])(?=[A-Z])|_"))
                if (word.length() >= 4) for (Map.Entry<String, Integer> known : words.entrySet())
                    if (known.getKey().toLowerCase(java.util.Locale.ROOT)
                            .contains(word.toLowerCase(java.util.Locale.ROOT))) score = Math.max(score, known.getValue() / 2);
            scores.put(name, score);
            return score;
        }
    }

    /**
     * Java 标识符使用 Character 规则，不依赖特定 VM 的正则表达式属性。
     * Java identifiers use Character rules, without VM-specific regular-expression properties.
     */
    static String constructionAtEnd(String source, int end) {
        int start = end, minimum = Math.max(0, end - 512);
        while (start > minimum && (Character.isJavaIdentifierPart(source.charAt(start - 1))
                || source.charAt(start - 1) == '.')) start--;
        if (start == end) return null;
        int keyword = start;
        while (keyword > minimum && Character.isWhitespace(source.charAt(keyword - 1))) keyword--;
        if (keyword == start || keyword - 3 < minimum || !source.regionMatches(keyword - 3, "new", 0, 3)
                || (keyword > 3 && Character.isJavaIdentifierPart(source.charAt(keyword - 4)))) return null;
        boolean first = true;
        for (int i = start; i < end; i++) {
            char current = source.charAt(i);
            if (current == '.') { if (first) return null; first = true; }
            else { if (first && !Character.isJavaIdentifierStart(current)) return null; first = false; }
        }
        return first ? null : source.substring(start, end);
    }
}
