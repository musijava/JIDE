package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class StickyLinesGeometry {
    private StickyLinesGeometry() { }
    public static final int MAX_LINES = 5;

    public interface Rows {
        int count();
        int rowOf(int sourceLine);
        int offsetAt(int displayRow);
        boolean folded(int sourceLine);
    }

    public static final class Line {
        public final int sourceLine, declarationLine;
        public final float top;
        /**
         * 精确的源码行交接点，以及完整候选的作用域尾部边界。
         * Exact source-row handoff and complete-candidate scope-tail boundaries.
         */
        public final float headScrollY, tailScrollY;
        private Line(int sourceLine, int declarationLine, float top, float headScrollY, float tailScrollY) {
            this.sourceLine = sourceLine;
            this.declarationLine = declarationLine;
            this.top = top;
            this.headScrollY = headScrollY;
            this.tailScrollY = tailScrollY;
        }
    }

    public static final class Layout {
        public final List<Line> lines;
        public final float top, bottom, scrollY, lineHeight;
        private Layout(List<Line> lines, float top, float lineHeight, float scrollY) {
            this.lines = Collections.unmodifiableList(lines);
            this.top = top;
            this.bottom = top + lines.size() * lineHeight;
            this.scrollY = scrollY;
            this.lineHeight = lineHeight;
        }
        public float height() { return bottom - top; }
        public int indexAt(float y) {
            if (lines.isEmpty() || y < top || y >= bottom) return -1;
            return Math.min(lines.size() - 1, (int) Math.floor((y - top) / lineHeight));
        }
    }

    /**
     * 小视口或被键盘裁掉时，至少保留三分之二的高度供编辑。
     * Keep at least two thirds of a small/keyboard-clipped viewport available for editing.
     */
    public static Layout layout(StickyLinesModel model, Rows rows, float scrollY,
            float paddingTop, float viewportBottom, float lineHeight) {
        return layout(model, rows, scrollY, paddingTop, paddingTop, viewportBottom, lineHeight);
    }

    /**
     * 固定行从视口边缘开始；源码坐标保留各自独立的留白。
     * Sticky rows start at the viewport edge; source coordinates retain their independent
     * padding.
     */
    public static Layout layout(StickyLinesModel model, Rows rows, float scrollY,
            float paddingTop, float viewportTop, float viewportBottom, float lineHeight) {
        float top = Math.max(0, viewportTop);
        ArrayList<Line> result = new ArrayList<Line>();
        if (model == null || rows == null || (double) scrollY + top - paddingTop <= 0
                || lineHeight <= 0 || rows.count() <= 0)
            return new Layout(result, top, 0, scrollY);
        int limit = Math.min(MAX_LINES, Math.max(0, (int) Math.floor((viewportBottom - top) / lineHeight / 3)));
        ArrayList<StickyLinesModel.Scope> owners = new ArrayList<StickyLinesModel.Scope>();
        ArrayList<StickyLinesModel.Scope> seen = new ArrayList<StickyLinesModel.Scope>();
        int firstRow = (int) Math.floor((scrollY + top - paddingTop) / lineHeight);
        if (firstRow < 0 || firstRow >= rows.count()) return new Layout(result, top, lineHeight, scrollY);
        List<StickyLinesModel.Scope> topScopes = model.activeAt(rows.offsetAt(firstRow));
        while (result.size() < limit) {
            float slotTop = top + result.size() * lineHeight;
            int probeRow = (int) Math.floor((scrollY + slotTop - paddingTop) / lineHeight);
            if (probeRow < 0 || probeRow >= rows.count()) break;
            List<StickyLinesModel.Scope> active = model.activeAt(rows.offsetAt(probeRow));
            StickyLinesModel.Scope next = null;
            StickyLinesModel.Scope parent = owners.isEmpty() ? null : owners.get(owners.size() - 1);
            for (StickyLinesModel.Scope scope : active) {
                if (!seen.contains(scope) && descendantOf(scope, parent)) { next = scope; break; }
            }
            // 尾部声明只要其最后一行源码仍触及视口顶部，就保留在完整候选预算里。
            // 提前过滤会缩短浮层，使同一声明（或其父级）在滚动不变时再次进入。
            // Keep a tail declaration in the full candidate budget while its last source row
            // still reaches the viewport top. Filtering it early would shorten the overlay and
            // make the same declaration (or its parent) enter again at the unchanged scroll.
            if (next == null) {
                for (StickyLinesModel.Scope scope : topScopes) {
                    if (!seen.contains(scope) && descendantOf(scope, parent)) { next = scope; break; }
                }
            }
            if (next == null) break;
            seen.add(next);
            int startRow = rows.rowOf(next.startLine), endRow = rows.rowOf(next.endLine);
            if (startRow < 0 || endRow < 0 || rows.folded(next.bodyLine)) continue;
            // 先构建完整候选，再执行作用域结束处的移除。
            // Build the entire candidate before applying any end-of-scope removal.
            if (paddingTop + startRow * lineHeight - scrollY >= slotTop) break;
            // 冗长的类或注解头不得吃掉当前方法的全部预算。
            // A long class/annotation header must not consume the current method's entire budget.
            int remaining = limit - result.size();
            int previewRow = Math.min(rows.count() - 1, probeRow + remaining - 1);
            ArrayList<StickyLinesModel.Scope> descendantScopes = new ArrayList<StickyLinesModel.Scope>();
            for (List<StickyLinesModel.Scope> chain : java.util.Arrays.asList(
                    model.activeAt(rows.offsetAt(previewRow)), topScopes)) {
                for (StickyLinesModel.Scope scope : chain) {
                    if (descendantOf(scope, next) && rows.rowOf(scope.nameLine) >= 0
                            && !rows.folded(scope.bodyLine) && !descendantScopes.contains(scope))
                        descendantScopes.add(scope);
                }
            }
            int descendants = descendantScopes.size();
            // 嵌套作用域多于槽位时，保留最外层与当前最内层。
            // With more nested scopes than slots, retain the outermost and the current innermost.
            if (!result.isEmpty() && descendants >= remaining) continue;
            int budget = Math.max(1, remaining - Math.min(remaining - 1, descendants));
            // 内层声明临近时，祖先只保留标识行。
            // 多余的 extends 或注解行不得把简短的当前方法挤出方法体末尾。
            // Once an inner declaration approaches, keep an ancestor's identifying line only.
            // Extra extends/annotation rows must not push a short current method past its body end.
            if (descendants > 0) budget = 1;
            List<Integer> headers = next.headerLines;
            if (headers.size() > budget) {
                ArrayList<Integer> compact = new ArrayList<Integer>();
                for (int line = next.nameLine; line <= next.bodyLine && compact.size() < budget; line++)
                    compact.add(Integer.valueOf(line));
                headers = compact;
            }
            int added = 0;
            for (Integer header : headers) {
                if (added >= budget) break;
                if (result.size() >= limit) break;
                int line = header.intValue(), row = rows.rowOf(line);
                if (row < 0) continue;
                boolean duplicate = false;
                for (Line previous : result) if (previous.sourceLine == line) duplicate = true;
                if (duplicate) continue;
                slotTop = top + result.size() * lineHeight;
                if (paddingTop + row * lineHeight - scrollY >= slotTop) break;
                result.add(new Line(line, next.startLine, slotTop,
                        paddingTop + row * lineHeight - slotTop, Float.POSITIVE_INFINITY));
                owners.add(next);
                added++;
            }
        }
        // 此时只有最后一行源码会落在完整浮层之下。每个作用域都用它的原始高度，
        // 且在移除或压缩行之后不再重复判断。
        // Only the final source row would remain below this complete overlay. Use its original
        // height for every scope and never repeat the test after removing or compacting rows.
        float candidateBottom = top + result.size() * lineHeight;
        ArrayList<Line> retained = new ArrayList<Line>();
        for (int i = 0; i < result.size(); i++) {
            StickyLinesModel.Scope scope = owners.get(i);
            int endRow = rows.rowOf(scope.endLine);
            if (paddingTop + endRow * lineHeight - scrollY <= candidateBottom) continue;
            Line line = result.get(i);
            retained.add(new Line(line.sourceLine, line.declarationLine, top + retained.size() * lineHeight,
                    line.headScrollY, paddingTop + endRow * lineHeight - candidateBottom));
        }
        return new Layout(retained, top, lineHeight, scrollY);
    }

    private static boolean descendantOf(StickyLinesModel.Scope scope, StickyLinesModel.Scope parent) {
        return parent == null || (scope != parent && scope.start >= parent.bodyStart && scope.end <= parent.end);
    }

    /**
     * 每次向上调整后重新评估浮层；滚动可能改变活跃作用域。
     * Re-evaluate the overlay after each upward adjustment; scrolling can change the active
     * scope.
     */
    public static int reveal(StickyLinesModel model, Rows rows, int displayRow, float currentY,
            int maxY, float paddingTop, float viewportBottom, float lineHeight) {
        return reveal(model, rows, displayRow, currentY, 0, maxY, paddingTop,
                paddingTop, viewportBottom, lineHeight);
    }

    public static int reveal(StickyLinesModel model, Rows rows, int displayRow, float currentY,
            int minY, int maxY, float paddingTop, float viewportTop, float viewportBottom, float lineHeight) {
        int maximum = Math.max(minY, maxY);
        float y = paddingTop + displayRow * lineHeight;
        // 本操作返回原生 View 的滚动位置。先取整再判断分数行边界，
        // 以免最终换算把目标的一小条藏起来。
        // This operation returns a native View scroll position. Round before checking the
        // fractional row bounds so the final conversion cannot hide a sliver of the target.
        float scroll = Math.max(minY, Math.min(maximum, Math.round(currentY)));
        if (y + lineHeight > scroll + viewportBottom)
            scroll = Math.max(minY, Math.min(maximum, (float) Math.ceil(y + lineHeight - viewportBottom)));
        for (int i = 0; i <= MAX_LINES; i++) {
            float top = Math.max(Math.max(0, paddingTop),
                    layout(model, rows, scroll, paddingTop, viewportTop, viewportBottom, lineHeight).bottom);
            if (y >= scroll + top) break;
            float next = Math.max(minY, (float) Math.floor(y - top));
            if (next >= scroll) break;
            scroll = next;
        }
        return Math.max(minY, Math.min(maximum, Math.round(scroll)));
    }

    /**
     * 让声明滚动到其祖先之下可见；它自身的固定副本不得影响目标位置。
     * Reveal a declaration below its ancestors; its own sticky copy must not affect the target.
     */
    public static int declarationScroll(StickyLinesModel model, Rows rows, int sourceLine,
            int maxY, float paddingTop, float viewportBottom, float lineHeight) {
        return declarationScroll(model, rows, sourceLine, 0, maxY, paddingTop,
                paddingTop, viewportBottom, lineHeight);
    }

    public static int declarationScroll(StickyLinesModel model, Rows rows, int sourceLine,
            int minY, int maxY, float paddingTop, float viewportTop, float viewportBottom, float lineHeight) {
        int maximum = Math.max(minY, maxY);
        int row = rows.rowOf(sourceLine);
        if (row < 0 || lineHeight <= 0) return Math.max(minY, Math.min(maximum, 0));
        float top = Math.max(0, viewportTop);
        int scroll = Math.max(minY, Math.min(maximum, (int) Math.floor(
                paddingTop + row * lineHeight - Math.max(paddingTop, top))));
        for (int i = 0; i <= MAX_LINES; i++) {
            int ancestors = 0;
            for (Line line : layout(model, rows, scroll, paddingTop, viewportTop, viewportBottom, lineHeight).lines)
                if (line.declarationLine < sourceLine) ancestors++;
            float targetTop = Math.max(paddingTop, top + ancestors * lineHeight);
            int next = Math.max(minY, Math.min(maximum, (int) Math.floor(paddingTop + row * lineHeight - targetTop)));
            // 祖先副本可能在候选位置消失。只向上移动；
            // 回到旧位置会让它们重新出现，并在目标上反复振荡。
            // Ancestor copies can disappear at the candidate position. Keep moving upward only;
            // returning to the old position would recreate them and oscillate over the target.
            if (next >= scroll) break;
            scroll = next;
        }
        return scroll;
    }
}
