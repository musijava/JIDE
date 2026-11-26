package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MethodUsage {
    public final int header, start, end, count;
    public final boolean complete, unused, field;

    public MethodUsage(int header, int start, int end, int count, boolean complete, boolean unused) {
        this(header, start, end, count, complete, unused, false);
    }

    public MethodUsage(int header, int start, int end, int count, boolean complete, boolean unused,
            boolean field) {
        this(header, start, end, count, complete, complete && count == 0 && unused, field, false);
    }

    private MethodUsage(int header, int start, int end, int count, boolean complete, boolean unused,
            boolean field, boolean retained) {
        this.header = header;
        this.start = start;
        this.end = end;
        this.count = count;
        this.complete = complete;
        // 保留的灰色只是绘制决定，从不作为待定计数仍然有效的证据。
        // Retained gray is a drawing decision, never evidence that a pending count is current.
        this.unused = count <= 0 && unused && (complete || retained);
        this.field = field;
    }

    public static final int UNUSED_STYLE = 8;

    /**
     * 只有被声明的标识符改变颜色；语义类别与其他字体标志都保留。
     * Only the declared identifier changes color; semantic categories and other font flags survive.
     */
    public static List<SyntaxHighlightModel.Run> style(List<SyntaxHighlightModel.Run> runs,
            List<MethodUsage> usages, int lineStart) {
        if (usages == null || usages.isEmpty()) return runs;
        List<SyntaxHighlightModel.Run> result = new ArrayList<SyntaxHighlightModel.Run>();
        for (SyntaxHighlightModel.Run run : runs) {
            int cursor = run.start;
            for (MethodUsage usage : usages) {
                int start = Math.max(cursor, usage.start - lineStart);
                int end = Math.min(run.end, usage.end - lineStart);
                if (!usage.unused || !usage.acceptsStyle(run.kind) || end <= start) continue;
                if (cursor < start) result.add(new SyntaxHighlightModel.Run(cursor, start, run.kind, run.flags));
                result.add(new SyntaxHighlightModel.Run(start, end, run.kind, run.flags | UNUSED_STYLE));
                cursor = end;
            }
            if (cursor < run.end) result.add(new SyntaxHighlightModel.Run(cursor, run.end, run.kind, run.flags));
        }
        return Collections.unmodifiableList(result);
    }

    public MethodUsage pending() {
        return count == -1 && !complete ? this
                : new MethodUsage(header, start, end, -1, false, unused, field, true);
    }

    private boolean acceptsStyle(EditorSyntaxStyle.Kind kind) {
        if (kind == EditorSyntaxStyle.Kind.TEXT) return true;
        return field ? kind == EditorSyntaxStyle.Kind.FIELD || kind == EditorSyntaxStyle.Kind.STATIC_FIELD
                || kind == EditorSyntaxStyle.Kind.CONSTANT || kind == EditorSyntaxStyle.Kind.ENUM_CONSTANT
                : kind == EditorSyntaxStyle.Kind.METHOD_DECLARATION || kind == EditorSyntaxStyle.Kind.CONSTRUCTOR;
    }

    public static List<MethodUsage> pending(List<MethodUsage> usages) {
        List<MethodUsage> result = null;
        for (int i = 0; i < usages.size(); i++) {
            MethodUsage usage = usages.get(i), next = usage.pending();
            if (usage == next && result == null) continue;
            if (result == null) result = new ArrayList<MethodUsage>(usages.subList(0, i));
            result.add(next);
        }
        return result == null ? usages : Collections.unmodifiableList(result);
    }

    /**
     * 未知结果不会撤销已确立的灰色；有正引用则恢复正常颜色。
     * Unknown results do not undo established gray. Positive references restore normal color.
     */
    public static List<MethodUsage> reconcile(List<MethodUsage> previous, List<MethodUsage> incoming) {
        if (previous.isEmpty() || incoming.isEmpty()) return incoming;
        Map<Integer, MethodUsage> old = new HashMap<Integer, MethodUsage>();
        for (MethodUsage usage : previous) old.put(usage.start, usage);
        List<MethodUsage> result = new ArrayList<MethodUsage>(incoming.size());
        for (MethodUsage usage : incoming) {
            MethodUsage retained = old.get(usage.start);
            if (!usage.complete && usage.count <= 0 && retained != null && retained.unused
                    && retained.end == usage.end && retained.field == usage.field) {
                usage = new MethodUsage(usage.header, usage.start, usage.end, usage.count,
                        usage.complete, true, usage.field, true);
            }
            result.add(usage);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 输入时保留未受影响的锚点；绝不把过期的计数当作当前值。
     * Preserve unaffected anchors while typing; never advertise a stale count as current.
     */
    public static List<MethodUsage> rebase(List<MethodUsage> previous, int start, int end, int length) {
        return rebase(previous, start, end, length, null, null, 0);
    }

    /**
     * 同一行内的标识符编辑保留灰色，同时重新检查改名后的成员。
     * Same-line identifier edits retain gray while the renamed member is rechecked.
     */
    public static List<MethodUsage> rebase(List<MethodUsage> previous, int start, int end,
            String insertion, CharSequence oldLine, int lineStart) {
        return rebase(previous, start, end, insertion.length(), insertion, oldLine, lineStart);
    }

    private static List<MethodUsage> rebase(List<MethodUsage> previous, int start, int end, int length,
            String insertion, CharSequence oldLine, int lineStart) {
        if (previous.isEmpty()) return previous;
        List<MethodUsage> result = new ArrayList<MethodUsage>();
        int delta = length - (end - start);
        String after = null;
        for (MethodUsage usage : previous) {
            if (oldLine != null && start >= usage.start && end <= usage.end) {
                if (after == null) after = oldLine.subSequence(0, start - lineStart).toString()
                        + insertion + oldLine.subSequence(end - lineStart, oldLine.length());
                if (SyntaxHighlightModel.completeIdentifier(after, usage.start - lineStart,
                        usage.end + delta - lineStart)) {
                    result.add(new MethodUsage(usage.header, usage.start, usage.end + delta,
                            -1, false, usage.unused, usage.field, true));
                    continue;
                }
                if (start == end && (start == usage.start || start == usage.end)) {
                    int name = start == usage.start ? usage.start + delta : usage.start;
                    int nameEnd = name + usage.end - usage.start;
                    if (SyntaxHighlightModel.completeIdentifier(after, name - lineStart, nameEnd - lineStart)) {
                        int header = usage.header >= end ? usage.header + delta : usage.header;
                        result.add(new MethodUsage(header, name, nameEnd,
                                -1, false, usage.unused, usage.field, true));
                    }
                }
                // 被拆开或删除的名字不得把自己的灰色借给无关的新文本。
                // A split/deleted name must not lend its gray to unrelated new text.
                continue;
            }
            if (start < usage.end && end > usage.start
                    || start == end && start > usage.start && start < usage.end
                    || start < usage.header && end > usage.header) continue;
            int header = usage.header >= end ? usage.header + delta : usage.header;
            int name = usage.start >= end ? usage.start + delta : usage.start;
            result.add(header == usage.header && name == usage.start ? usage.pending()
                    : new MethodUsage(header, name, name + usage.end - usage.start,
                            -1, false, usage.unused, usage.field, true));
        }
        return Collections.unmodifiableList(result);
    }
}
