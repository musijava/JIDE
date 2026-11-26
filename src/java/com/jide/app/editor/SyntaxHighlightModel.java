package com.jide.app.editor;

import com.jide.app.lang.JavaHighlighter;
import com.jide.app.lang.JavaSyntaxOverlay;
import com.jide.app.lang.RuleHighlighter;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeSet;

public final class SyntaxHighlightModel {
    public static final int STRIKE = 4;

    public static final class Span {
        public final int start, end, flags, priority;
        public final EditorSyntaxStyle.Kind kind;
        public Span(int start, int end, EditorSyntaxStyle.Kind kind, int flags, int priority) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.flags = flags;
            this.priority = priority;
        }
    }

    public static final class Run {
        public final int start, end, flags;
        public final EditorSyntaxStyle.Kind kind;
        Run(int start, int end, EditorSyntaxStyle.Kind kind, int flags) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.flags = flags;
        }
    }

    private static final class Event {
        final int position, id;
        final boolean start;
        final Span span;
        Event(int position, int id, boolean start, Span span) {
            this.position = position;
            this.id = id;
            this.start = start;
            this.span = span;
        }
    }

    private SyntaxHighlightModel() { }

    /**
     * 只重定位被编辑的行。未改动的行列表继续与旧的不可变快照共享；
     * 计算键既不需要拼接全文，也不需要再跑一遍词法分析。
     * Rebases only the edited rows. Unchanged row lists remain shared with the old
     * immutable snapshot; no full source join or lexer pass is needed for a key.
     */
    public static Map<Integer, List<Span>> rebaseLines(Map<Integer, List<Span>> previous,
            List<? extends CharSequence> oldLines, int sl, int sc, int el, int ec,
            String[] insertion) {
        return rebaseLines(previous, oldLines, sl, sc, el, ec, insertion,
                RuleHighlighter.STATE_NORMAL);
    }

    public static Map<Integer, List<Span>> rebaseLines(Map<Integer, List<Span>> previous,
            List<? extends CharSequence> oldLines, int sl, int sc, int el, int ec,
            String[] insertion, int initialLexicalState) {
        if (previous == null || previous.isEmpty() || oldLines == null || oldLines.isEmpty())
            return Collections.emptyMap();
        sl = Math.max(0, Math.min(oldLines.size() - 1, sl));
        el = Math.max(sl, Math.min(oldLines.size() - 1, el));
        sc = Math.max(0, Math.min(oldLines.get(sl).length(), sc));
        ec = Math.max(sl == el ? sc : 0, Math.min(oldLines.get(el).length(), ec));
        if (insertion == null || insertion.length == 0) insertion = new String[] { "" };
        StringBuilder oldBlockBuilder = new StringBuilder();
        List<Span> affected = new ArrayList<Span>();
        for (int row = sl; row <= el; row++) {
            if (row > sl) oldBlockBuilder.append('\n');
            int offset = oldBlockBuilder.length();
            oldBlockBuilder.append(oldLines.get(row));
            List<Span> rowSpans = previous.get(row);
            if (rowSpans != null) for (Span span : rowSpans) {
                if (span != null) affected.add(new Span(offset + span.start, offset + span.end,
                        span.kind, span.flags, span.priority));
            }
        }
        String before = oldBlockBuilder.toString();
        int end = before.length() - oldLines.get(el).length() + ec;
        StringBuilder replacementBuilder = new StringBuilder();
        for (int row = 0; row < insertion.length; row++) {
            if (row > 0) replacementBuilder.append('\n');
            if (insertion[row] != null) replacementBuilder.append(insertion[row]);
        }
        String replacement = replacementBuilder.toString();
        String after = before.substring(0, sc) + replacement + before.substring(end);
        List<Span> moved = rebaseEdit(before, after, affected, sc, end, replacement.length());
        // 字面量取决于词法上下文，因此只在被编辑的块内重算。
        // 这同时让转义保持最新，无需等待后台工作线程。
        // Literals depend on lexical context, so recompute them only in the edited
        // block. This also keeps escapes current without waiting for the worker.
        for (int i = moved.size() - 1; i >= 0; i--)
            if (isLiteralStyle(moved.get(i).kind)) moved.remove(i);
        String prefix = initialLexicalState == RuleHighlighter.STATE_TEXT_BLOCK ? "\"\"\"\n"
                : initialLexicalState == RuleHighlighter.STATE_BLOCK_COMMENT ? "/*" : "";
        for (JavaSyntaxOverlay.Span span : JavaSyntaxOverlay.collect(prefix + after)) {
            EditorSyntaxStyle.Kind kind = EditorSyntaxStyle.Kind.valueOf(span.kind.name());
            if (!isLiteralStyle(kind)) continue;
            int literalStart = Math.max(0, span.start - prefix.length());
            int literalEnd = Math.min(after.length(), span.end - prefix.length());
            if (literalEnd > literalStart)
                moved.add(new Span(literalStart, literalEnd, kind, 0, 2));
        }
        Map<Integer, List<Span>> edited = index(after, moved);
        int rowDelta = insertion.length - 1 - (el - sl);
        if (sl == el && rowDelta == 0) {
            Rows rows = previous instanceof Rows ? (Rows) previous : new Rows(previous);
            return rows.withLine(sl, edited.get(0));
        }
        Map<Integer, List<Span>> result = new HashMap<Integer, List<Span>>();
        for (Map.Entry<Integer, List<Span>> entry : previous.entrySet()) {
            int row = entry.getKey();
            if (row < sl) result.put(row, entry.getValue());
            else if (row > el) result.put(row + rowDelta, entry.getValue());
        }
        for (Map.Entry<Integer, List<Span>> entry : edited.entrySet())
            result.put(sl + entry.getKey(), entry.getValue());
        return new Rows(result);
    }

    private static boolean isLiteralStyle(EditorSyntaxStyle.Kind kind) {
        return kind == EditorSyntaxStyle.Kind.STRING || kind == EditorSyntaxStyle.Kind.CHAR
                || kind == EditorSyntaxStyle.Kind.VALID_ESCAPE
                || kind == EditorSyntaxStyle.Kind.INVALID_ESCAPE;
    }

    /**
     * 早期结果只填补空缺，不会降低已保留的语义样式。
     * Early results fill gaps without downgrading retained semantic styles.
     */
    public static Map<Integer, List<Span>> mergeLines(Map<Integer, List<Span>> previous,
            Map<Integer, List<Span>> incoming) {
        if (incoming == null || incoming.isEmpty())
            return previous == null ? Collections.<Integer, List<Span>>emptyMap() : previous;
        Map<Integer, List<Span>> result = new HashMap<Integer, List<Span>>();
        if (previous != null) result.putAll(previous);
        for (Map.Entry<Integer, List<Span>> entry : incoming.entrySet()) {
            List<Span> next = entry.getValue();
            if (next == null || next.isEmpty() || entry.getKey() < 0) continue;
            List<Span> old = previous == null ? null : previous.get(entry.getKey());
            List<Span> combined = new ArrayList<Span>();
            if (old != null) combined.addAll(old);
            int incomingStart = combined.size();
            combined.addAll(next);
            int limit = 0;
            for (Span span : combined) if (span != null) limit = Math.max(limit, span.end);
            List<Span> normalized = normalize(combined, limit, incomingStart);
            result.put(entry.getKey(), sameSpans(old, normalized) ? old
                    : Collections.unmodifiableList(normalized));
        }
        return new Rows(result);
    }

    /**
     * 完整分析的结果是权威的，相同的行样式会被共享。
     * Complete analysis is authoritative, with sharing for identical row styles.
     */
    public static Map<Integer, List<Span>> replaceLines(Map<Integer, List<Span>> previous,
            Map<Integer, List<Span>> incoming) {
        if (incoming == null || incoming.isEmpty()) return Collections.emptyMap();
        Map<Integer, List<Span>> result = new HashMap<Integer, List<Span>>();
        for (Map.Entry<Integer, List<Span>> entry : incoming.entrySet()) {
            List<Span> next = entry.getValue();
            List<Span> old = previous == null ? null : previous.get(entry.getKey());
            result.put(entry.getKey(), sameSpans(old, next) ? old : next);
        }
        return new Rows(result);
    }

    /**
     * 只有进入时的词法状态发生变化的行会丢掉临时快照。
     * Only rows whose entering lexical state changed lose the provisional snapshot.
     */
    public static Map<Integer, List<Span>> discardLines(Map<Integer, List<Span>> previous,
            int start, int end) {
        if (previous == null || previous.isEmpty() || end <= start) return previous;
        Map<Integer, List<Span>> result = null;
        for (Integer row : previous.keySet()) {
            if (row < start || row >= end) continue;
            if (result == null) result = new HashMap<Integer, List<Span>>(previous);
            result.remove(row);
        }
        return result == null ? previous : new Rows(result);
    }

    /**
     * 未改动的分组在活动编辑器与撤销快照之间共享。
     * Share untouched groups between the live editor and undo snapshots.
     */
    private static final class Rows extends AbstractMap<Integer, List<Span>> {
        private static final int GROUP_SHIFT = 7;
        private final Map<Integer, Map<Integer, List<Span>>> groups;
        private final int count;

        Rows(Map<Integer, List<Span>> source) {
            groups = new HashMap<>();
            count = source.size();
            for (Entry<Integer, List<Span>> entry : source.entrySet()) {
                int group = entry.getKey() >> GROUP_SHIFT;
                Map<Integer, List<Span>> lines = groups.get(group);
                if (lines == null) {
                    lines = new HashMap<>();
                    groups.put(group, lines);
                }
                lines.put(entry.getKey(), entry.getValue());
            }
        }

        private Rows(Map<Integer, Map<Integer, List<Span>>> groups, int count) {
            this.groups = groups;
            this.count = count;
        }

        Rows withLine(int line, List<Span> spans) {
            int key = line >> GROUP_SHIFT;
            Map<Integer, List<Span>> before = groups.get(key);
            List<Span> old = before == null ? null : before.get(line);
            if (sameSpans(old, spans)) return this;
            Map<Integer, Map<Integer, List<Span>>> copy = new HashMap<>(groups);
            Map<Integer, List<Span>> lines = before == null ? new HashMap<>() : new HashMap<>(before);
            if (spans == null) lines.remove(line);
            else lines.put(line, spans);
            if (lines.isEmpty()) copy.remove(key);
            else copy.put(key, lines);
            return new Rows(copy, count + (old == null ? 1 : 0) - (spans == null ? 1 : 0));
        }

        @Override public List<Span> get(Object key) {
            if (!(key instanceof Integer)) return null;
            Map<Integer, List<Span>> lines = groups.get((Integer) key >> GROUP_SHIFT);
            return lines == null ? null : lines.get(key);
        }

        @Override public int size() { return count; }

        @Override public Set<Entry<Integer, List<Span>>> entrySet() {
            return new AbstractSet<Entry<Integer, List<Span>>>() {
                @Override public int size() { return count; }
                @Override public Iterator<Entry<Integer, List<Span>>> iterator() {
                    return new Iterator<Entry<Integer, List<Span>>>() {
                        private final Iterator<Map<Integer, List<Span>>> pending = groups.values().iterator();
                        private Iterator<Entry<Integer, List<Span>>> lines =
                                Collections.<Entry<Integer, List<Span>>>emptySet().iterator();
                        @Override public boolean hasNext() {
                            while (!lines.hasNext() && pending.hasNext()) lines = pending.next().entrySet().iterator();
                            return lines.hasNext();
                        }
                        @Override public Entry<Integer, List<Span>> next() {
                            if (!hasNext()) throw new NoSuchElementException();
                            return new SimpleImmutableEntry<>(lines.next());
                        }
                    };
                }
            };
        }
    }

    private static boolean sameSpans(List<Span> a, List<Span> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Span x = a.get(i), y = b.get(i);
            if (x.start != y.start || x.end != y.end || x.kind != y.kind
                    || x.flags != y.flags || x.priority != y.priority) return false;
        }
        return true;
    }

    private static List<Span> rebaseEdit(String before, String after, List<Span> spans,
            int start, int end, int insertedLength) {
        int[] whitespaceMap = whitespaceMap(before, after);
        if (whitespaceMap != null) return rebaseWhitespace(before, after, spans, whitespaceMap);
        int delta = insertedLength - (end - start);
        boolean joinsLeft = identifierBefore(before, start) && identifierAfter(after, start);
        boolean joinsRight = identifierAfter(before, end)
                && identifierBefore(after, start + insertedLength);
        List<Span> result = new ArrayList<Span>(spans.size());
        for (Span span : spans) {
            if (!validSpan(span, before.length())) continue;
            // 在一个完整标识符改名期间保留其角色。
            // 之后成功绑定的结果才是权威的；标点、被拆开或合并的名字
            // 以及畸形的转义都不得继承这个角色。
            // Keep the role while one complete identifier is being renamed.
            // The next successful binding remains authoritative; punctuation,
            // split/joined names and malformed escapes must never inherit it.
            if (isNameStyle(span.kind) && start >= span.start && end <= span.end) {
                int nextEnd = span.end + delta;
                if (!identifierBefore(before, span.start) && !identifierAfter(before, span.end)
                        && completeIdentifier(after, span.start, nextEnd)) {
                    result.add(new Span(span.start, nextEnd, span.kind, span.flags, span.priority));
                    continue;
                }
            }
            if (span.end <= start) {
                if (span.end == start && joinsLeft && isNameStyle(span.kind)) continue;
                result.add(span);
            } else if (span.start >= end) {
                if (span.start == end && joinsRight && isNameStyle(span.kind)) continue;
                result.add(new Span(span.start + delta, span.end + delta,
                        span.kind, span.flags, span.priority));
            }
        }
        return result;
    }

    /**
     * 仅当非空白文本没有变化时才返回字符映射。
     * Returns a character mapping only when non-whitespace text is unchanged.
     */
    private static int[] whitespaceMap(String before, String after) {
        int old = 0, next = 0;
        while (true) {
            while (old < before.length() && javaWhitespace(before.charAt(old))) old++;
            while (next < after.length() && javaWhitespace(after.charAt(next))) next++;
            if (old == before.length() || next == after.length()) {
                if (old != before.length() || next != after.length()) return null;
                break;
            }
            if (before.charAt(old++) != after.charAt(next++)) return null;
        }
        int[] mapping = new int[before.length()];
        java.util.Arrays.fill(mapping, -1);
        old = 0;
        next = 0;
        while (old < before.length()) {
            if (javaWhitespace(before.charAt(old))) { old++; continue; }
            while (javaWhitespace(after.charAt(next))) next++;
            mapping[old++] = next++;
        }
        return mapping;
    }

    private static List<Span> rebaseWhitespace(String before, String after, List<Span> spans,
            int[] mapping) {
        List<Span> result = new ArrayList<Span>(spans.size());
        for (Span span : spans) {
            if (!validSpan(span, before.length())) continue;
            int newStart = mapping[span.start], newEnd = mapping[span.end - 1] + 1;
            if (newStart < 0 || newEnd <= newStart || newEnd - newStart != span.end - span.start)
                continue;
            if (!before.regionMatches(span.start, after, newStart, span.end - span.start)) continue;
            // 非空白文本相同，空白变化仍可能拆开或合并一个名字。
            // Whitespace changes may split or join a name, despite equal non-space text.
            if (isNameStyle(span.kind)
                    && (identifierBefore(after, newStart) || identifierAfter(after, newEnd)))
                continue;
            result.add(new Span(newStart, newEnd, span.kind, span.flags, span.priority));
        }
        return result;
    }

    private static boolean javaWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    private static boolean validSpan(Span span, int length) {
        return span != null && span.kind != null && span.start >= 0
                && span.end <= length && span.end > span.start;
    }

    private static boolean isNameStyle(EditorSyntaxStyle.Kind kind) {
        switch (kind) {
            case FIELD: case STATIC_FIELD: case CONSTANT: case LOCAL: case PARAMETER:
            case METHOD_DECLARATION: case METHOD_CALL: case STATIC_METHOD:
            case CONSTRUCTOR: case CONSTRUCTOR_CALL: case TYPE: case TYPE_PARAMETER:
            case ENUM_CONSTANT: case LABEL: case ANNOTATION_ATTRIBUTE:
                return true;
            default: return false;
        }
    }

    static boolean completeIdentifier(String source, int start, int end) {
        if (start < 0 || end <= start || end > source.length()
                || identifierBefore(source, start) || identifierAfter(source, end)) return false;
        boolean first = true;
        for (int at = start; at < end;) {
            long unit = unitAfter(source, at);
            int point = (int) unit, next = (int) (unit >>> 32);
            if (Character.isHighSurrogate((char) point) && next < end) {
                long low = unitAfter(source, next);
                if (!Character.isLowSurrogate((char) low)) return false;
                point = Character.toCodePoint((char) point, (char) low);
                next = (int) (low >>> 32);
            }
            if (next > end || !(first ? Character.isJavaIdentifierStart(point)
                    : Character.isJavaIdentifierPart(point))) return false;
            first = false;
            at = next;
        }
        return true;
    }

    private static boolean identifierBefore(String source, int position) {
        if (position <= 0 || position > source.length()) return false;
        long decoded = unitBefore(source, position);
        int point = (int) decoded;
        int begin = (int) (decoded >>> 32);
        if (Character.isLowSurrogate((char) point) && begin > 0) {
            int high = (int) unitBefore(source, begin);
            if (Character.isHighSurrogate((char) high))
                point = Character.toCodePoint((char) high, (char) point);
        }
        return Character.isJavaIdentifierPart(point) || point == '\\';
    }

    private static boolean identifierAfter(String source, int position) {
        if (position < 0 || position >= source.length()) return false;
        long decoded = unitAfter(source, position);
        int point = (int) decoded;
        int end = (int) (decoded >>> 32);
        if (Character.isHighSurrogate((char) point) && end < source.length()) {
            int low = (int) unitAfter(source, end);
            if (Character.isLowSurrogate((char) low))
                point = Character.toCodePoint((char) point, (char) low);
        }
        return Character.isJavaIdentifierPart(point) || point == '\\';
    }

    // 把原始的 next/previous 边界与一个转换后的 UTF-16 码元一起打包。
    // Pack the raw next/previous boundary and one translated UTF-16 code unit.
    private static long unitAfter(String source, int position) {
        if (source.charAt(position) == '\\' && eligibleEscape(source, position)) {
            int hex = position + 1;
            while (hex < source.length() && source.charAt(hex) == 'u') hex++;
            if (hex > position + 1 && hex + 4 <= source.length()) {
                int value = hexValue(source, hex);
                if (value >= 0) return ((long) (hex + 4) << 32) | value;
            }
        }
        return ((long) (position + 1) << 32) | source.charAt(position);
    }

    private static long unitBefore(String source, int position) {
        int hex = position - 4;
        if (hex > 1) {
            int slash = hex - 1;
            while (slash >= 0 && source.charAt(slash) == 'u') slash--;
            if (slash < hex - 1 && slash >= 0 && source.charAt(slash) == '\\'
                    && eligibleEscape(source, slash)) {
                int value = hexValue(source, hex);
                if (value >= 0) return ((long) slash << 32) | value;
            }
        }
        return ((long) (position - 1) << 32) | source.charAt(position - 1);
    }

    private static boolean eligibleEscape(String source, int slash) {
        int preceding = 0;
        while (slash > 0 && source.charAt(--slash) == '\\') preceding++;
        return (preceding & 1) == 0;
    }

    private static int hexValue(String source, int position) {
        if (position < 0 || position + 4 > source.length()) return -1;
        int value = 0;
        for (int i = position; i < position + 4; i++) {
            int digit = Character.digit(source.charAt(i), 16);
            if (digit < 0) return -1;
            value = (value << 4) | digit;
        }
        return value;
    }

    /**
     * 把规范化后的绝对 UTF-16 区段拆成不可变的行内相对区间。
     * Splits normalized absolute UTF-16 spans into immutable line-relative ranges.
     */
    public static Map<Integer, List<Span>> index(String source, List<Span> spans) {
        if (source == null || spans == null || spans.isEmpty()) return Collections.emptyMap();
        List<Span> normalized = normalize(spans, source.length(), -1);
        Map<Integer, List<Span>> lines = new HashMap<Integer, List<Span>>();
        int row = 0, lineStart = 0, lineEnd = source.indexOf('\n');
        if (lineEnd < 0) lineEnd = source.length();
        for (Span s : normalized) {
            while (s.start > lineEnd && lineEnd < source.length()) {
                lineStart = lineEnd + 1;
                row++;
                lineEnd = source.indexOf('\n', lineStart);
                if (lineEnd < 0) lineEnd = source.length();
            }
            int start = s.start;
            while (start < s.end) {
                int end = Math.min(s.end, lineEnd);
                if (end > start) {
                    List<Span> list = lines.get(row);
                    if (list == null) {
                        list = new ArrayList<Span>();
                        lines.put(row, list);
                    }
                    list.add(new Span(Math.max(start, lineStart) - lineStart, end - lineStart,
                            s.kind, s.flags, s.priority));
                }
                if (s.end <= lineEnd || lineEnd == source.length()) break;
                lineStart = lineEnd + 1;
                row++;
                lineEnd = source.indexOf('\n', lineStart);
                if (lineEnd < 0) lineEnd = source.length();
                start = lineStart;
            }
        }
        for (Map.Entry<Integer, List<Span>> e : lines.entrySet())
            e.setValue(Collections.unmodifiableList(e.getValue()));
        return Collections.unmodifiableMap(lines);
    }

    private static List<Span> normalize(List<Span> spans, int length, final int incomingStart) {
        List<Event> events = new ArrayList<Event>(spans.size() * 2);
        int id = 0;
        for (Span s : spans) {
            int spanId = id++;
            if (s == null || s.kind == null) continue;
            int start = Math.max(0, s.start), end = Math.min(length, s.end);
            if (end <= start) continue;
            Span clipped = new Span(start, end, s.kind, s.flags, s.priority);
            events.add(new Event(start, spanId, true, clipped));
            events.add(new Event(end, spanId, false, clipped));
        }
        Collections.sort(events, new Comparator<Event>() {
            @Override public int compare(Event a, Event b) {
                int c = Integer.compare(a.position, b.position);
                return c != 0 ? c : Boolean.compare(a.start, b.start);
            }
        });
        TreeSet<Event> active = new TreeSet<Event>(new Comparator<Event>() {
            @Override public int compare(Event a, Event b) {
                int c = Integer.compare(b.span.priority, a.span.priority);
                if (c == 0 && incomingStart >= 0)
                    c = Boolean.compare(b.id >= incomingStart, a.id >= incomingStart);
                if (c == 0) c = Integer.compare(a.span.end - a.span.start,
                        b.span.end - b.span.start);
                return c != 0 ? c : Integer.compare(a.id, b.id);
            }
        });
        List<Span> normalized = new ArrayList<Span>();
        int previous = 0;
        for (Event e : events) {
            if (e.position > previous && !active.isEmpty()) {
                Span winner = active.first().span;
                Span last = normalized.isEmpty() ? null : normalized.get(normalized.size() - 1);
                if (last != null && last.end == previous && last.kind == winner.kind
                        && last.flags == winner.flags && last.priority == winner.priority) {
                    normalized.set(normalized.size() - 1, new Span(last.start, e.position,
                            winner.kind, winner.flags, winner.priority));
                } else normalized.add(new Span(previous, e.position, winner.kind,
                        winner.flags, winner.priority));
            }
            if (e.start) active.add(e); else active.remove(e);
            previous = e.position;
        }
        return normalized;
    }

    /**
     * 只为绘制而合并。绝不改动折叠与补全所用的词法 token。
     * Merge only for drawing. Never changes lexical tokens used by folds and completion.
     */
    public static List<Run> merge(JavaHighlighter.Token[] tokens, int count, List<Span> overlays) {
        return merge(tokens, count, overlays, null, false);
    }

    public static List<Run> merge(JavaHighlighter.Token[] tokens, int count, List<Span> overlays,
            CharSequence source, boolean javaStyle) {
        List<Run> out = new ArrayList<Run>(count);
        List<Span> spans = overlays == null ? Collections.<Span>emptyList() : overlays;
        int next = 0;
        for (int i = 0; i < count; i++) {
            JavaHighlighter.Token t = tokens[i];
            int start = t.start;
            while (start < t.end) {
                while (next < spans.size() && spans.get(next).end <= start) next++;
                Span s = next < spans.size() ? spans.get(next) : null;
                if (s == null || s.start >= t.end) {
                    addLexical(out, start, t.end, t.type, source, javaStyle);
                    break;
                }
                if (s.start > start) {
                    int end = Math.min(s.start, t.end);
                    addLexical(out, start, end, t.type, source, javaStyle);
                    start = end;
                } else {
                    int end = Math.min(s.end, t.end);
                    if (protectLexical(t, s.kind, source))
                        addLexical(out, start, end, t.type, source, javaStyle);
                    else add(out, start, end, s.kind, s.flags);
                    start = end;
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 编辑开启字面量或注释时，新的词法状态会遮住已保留的名字。
     * New lexical state masks retained names when an edit starts a literal or comment.
     */
    private static boolean protectLexical(JavaHighlighter.Token token,
            EditorSyntaxStyle.Kind kind, CharSequence source) {
        if (kind == EditorSyntaxStyle.Kind.UNUSED_IMPORT)
            return token.type == JavaHighlighter.T_COMMENT || token.type == JavaHighlighter.T_JAVADOC
                    || token.type == JavaHighlighter.T_STRING || token.type == JavaHighlighter.T_CHAR;
        switch (token.type) {
            case JavaHighlighter.T_COMMENT:
                return kind != EditorSyntaxStyle.Kind.COMMENT;
            case JavaHighlighter.T_JAVADOC:
                return kind != EditorSyntaxStyle.Kind.JAVADOC
                        && kind != EditorSyntaxStyle.Kind.JAVADOC_TAG
                        && kind != EditorSyntaxStyle.Kind.JAVADOC_MARKUP
                        && kind != EditorSyntaxStyle.Kind.JAVADOC_TAG_VALUE;
            case JavaHighlighter.T_STRING:
                return kind != EditorSyntaxStyle.Kind.STRING
                        && kind != EditorSyntaxStyle.Kind.VALID_ESCAPE
                        && kind != EditorSyntaxStyle.Kind.INVALID_ESCAPE;
            case JavaHighlighter.T_CHAR:
                return kind != EditorSyntaxStyle.Kind.CHAR
                        && kind != EditorSyntaxStyle.Kind.VALID_ESCAPE
                        && kind != EditorSyntaxStyle.Kind.INVALID_ESCAPE;
            case JavaHighlighter.T_KEYWORD:
                // 词法分析器也会标出在成员位置作为合法名字使用的受限词。
                // 已绑定的 var/record 等仍是语义名字。
                // The lexer also marks restricted words that are legal names in
                // member positions. Bound var/record/etc. remain semantic names.
                return kind != EditorSyntaxStyle.Kind.KEYWORD
                        && !(isNameStyle(kind) && contextualName(source, token.start, token.end));
            case JavaHighlighter.T_NUMBER:
                return kind != EditorSyntaxStyle.Kind.NUMBER;
            case JavaHighlighter.T_ANNOTATION:
                return kind != EditorSyntaxStyle.Kind.ANNOTATION;
            default:
                return false;
        }
    }

    private static boolean contextualName(CharSequence text, int start, int end) {
        if (text == null) return false;
        return wordEquals(text, start, end, "var") || wordEquals(text, start, end, "record")
                || wordEquals(text, start, end, "sealed") || wordEquals(text, start, end, "permits")
                || wordEquals(text, start, end, "yield");
    }

    private static boolean wordEquals(CharSequence text, int start, int end, String word) {
        if (end - start != word.length()) return false;
        for (int i = 0; i < word.length(); i++)
            if (text.charAt(start + i) != word.charAt(i)) return false;
        return true;
    }

    private static void addLexical(List<Run> out, int start, int end, int type,
            CharSequence source, boolean javaStyle) {
        if (!javaStyle || type != JavaHighlighter.T_PLAIN || source == null) {
            add(out, start, end, lexicalKind(type), 0);
            return;
        }
        int segment = start;
        for (int i = start; i < end; i++) {
            char c = source.charAt(i);
            if (c != ',' && c != ';') continue;
            add(out, segment, i, EditorSyntaxStyle.Kind.TEXT, 0);
            add(out, i, i + 1, c == ',' ? EditorSyntaxStyle.Kind.COMMA
                    : EditorSyntaxStyle.Kind.SEMICOLON, 0);
            segment = i + 1;
        }
        add(out, segment, end, EditorSyntaxStyle.Kind.TEXT, 0);
    }

    private static void add(List<Run> out, int start, int end, EditorSyntaxStyle.Kind kind, int flags) {
        if (end <= start) return;
        if (!out.isEmpty()) {
            Run last = out.get(out.size() - 1);
            if (last.end == start && last.kind == kind && last.flags == flags) {
                out.set(out.size() - 1, new Run(last.start, end, kind, flags));
                return;
            }
        }
        out.add(new Run(start, end, kind, flags));
    }

    public static EditorSyntaxStyle.Kind lexicalKind(int type) {
        switch (type) {
            case JavaHighlighter.T_KEYWORD: return EditorSyntaxStyle.Kind.KEYWORD;
            case JavaHighlighter.T_NUMBER: return EditorSyntaxStyle.Kind.NUMBER;
            case JavaHighlighter.T_STRING: return EditorSyntaxStyle.Kind.STRING;
            case JavaHighlighter.T_CHAR: return EditorSyntaxStyle.Kind.CHAR;
            case JavaHighlighter.T_COMMENT: return EditorSyntaxStyle.Kind.COMMENT;
            case JavaHighlighter.T_JAVADOC: return EditorSyntaxStyle.Kind.JAVADOC;
            case JavaHighlighter.T_ANNOTATION: return EditorSyntaxStyle.Kind.ANNOTATION;
            default: return EditorSyntaxStyle.Kind.TEXT;
        }
    }
}
