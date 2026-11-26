package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;

public final class FoldModel {

    private final ArrayList<int[]> ranges = new ArrayList<int[]>();
    private final HashMap<Integer, int[]> rangesByStart = new HashMap<Integer, int[]>();
    private final TreeSet<Integer> foldedStarts = new TreeSet<Integer>();
    private boolean rowsDirty = true;
    private int[] rowOfLine = new int[0];
    private int[] lineOfRow = new int[0];
    private int visibleRows = 0;
    private final TreeSet<Integer> inlayLines = new TreeSet<Integer>();
    private int[] inlayLineOfRow = new int[0];

    /**
     * 每个可见锚点之前有一个不编号的显示行，隐藏的声明不占行。
     * One unnumbered display row before each visible anchor. Hidden declarations get no row.
     */
    public void setInlayLines(int[] lines) {
        if (lines != null && lines.length == inlayLines.size()) {
            int i = 0;
            for (int line : inlayLines) {
                if (line != lines[i]) break;
                i++;
            }
            if (i == lines.length) return;
        }
        if (lines == null && inlayLines.isEmpty()) return;
        inlayLines.clear();
        if (lines != null) for (int line : lines) if (line >= 0) inlayLines.add(line);
        rowsDirty = true;
    }

    public int inlayLineOfRow(int row) {
        return row >= 0 && row < visibleRows ? inlayLineOfRow[row] : -1;
    }

    /**
     * 非文本行映射到其后的源码行，仅用于指针/粘性行几何。
     * Non-text rows map to their following source line for pointer and sticky geometry only.
     */
    public int sourceLineNearRow(int row) {
        int line = lineOfRow(row);
        return line >= 0 ? line : inlayLineOfRow(row);
    }


    /**
     * 重建折叠区间; 仍然有效的折叠状态保留(区间消失/变化则丢弃)
     * Rebuild the fold ranges and keep still-valid fold states; a state whose range disappeared
     * or changed is dropped.
     */
    public void setRanges(List<int[]> newRanges) {
        rowsDirty |= !foldedStarts.isEmpty();
        ranges.clear();
        rangesByStart.clear();
        if (newRanges != null) {
            for (int[] r : newRanges) {
                if (r != null && r.length >= 2 && r[1] > r[0]) {
                    int[] copy = { r[0], r[1] };
                    ranges.add(copy);
                    if (!rangesByStart.containsKey(copy[0])) rangesByStart.put(copy[0], copy);
                }
            }
        }
        TreeSet<Integer> keep = new TreeSet<Integer>();
        for (int[] r : ranges) {
            Integer key = Integer.valueOf(r[0]);
            if (foldedStarts.contains(key)) keep.add(key);
        }
        foldedStarts.clear();
        foldedStarts.addAll(keep);
    }

    public boolean isFoldable(int line) {
        return rangeAt(line) != null;
    }

    /**
     * 行首在这一行的折叠区间(不含则 null)
     * Fold range that begins at the given line, or null when none does.
     */
    public int[] rangeAt(int startLine) {
        return rangesByStart.get(startLine);
    }

    /**
     * 包含该行的折叠区间(含起始行, 不含则 null)
     * Fold range that contains the given line, including its first line, or null when none does.
     */
    public int[] rangeContaining(int line) {
        for (int i = 0; i < ranges.size(); i++) {
            int[] r = ranges.get(i);
            if (line >= r[0] && line <= r[1]) return r;
        }
        return null;
    }

    public boolean isFolded(int line) {
        return foldedStarts.contains(Integer.valueOf(line));
    }

    public boolean isEmpty() {
        return foldedStarts.isEmpty();
    }

    /**
     * 是否存在可折叠区域(与"是否有已折叠行"不同: 用于决定折叠列要不要占位)
     * Whether any foldable region exists, which differs from whether a line is folded and
     * decides whether the fold column reserves space.
     */
    public boolean hasRegions() {
        return !ranges.isEmpty();
    }

    /**
     * 已折叠的起始行(升序)
     * Folded start lines, in ascending order.
     */
    public int[] foldedStarts() {
        int[] out = new int[foldedStarts.size()];
        int i = 0;
        for (Integer s : foldedStarts) out[i++] = s.intValue();
        return out;
    }

    /**
     * 折叠/展开该行开头的块。
     * 返回折叠前是否已折叠; 该行不可折叠时返回 false 且不变更。
     * Fold or unfold the block that starts on the given line.
     * Returns whether the line was folded before; a line that cannot fold returns false and
     * nothing changes.
     */
    public boolean toggle(int line) {
        if (rangeAt(line) == null) return false;
        Integer key = Integer.valueOf(line);
        boolean wasFolded = foldedStarts.remove(key);
        if (!wasFolded) foldedStarts.add(key);
        rowsDirty = true;
        return wasFolded;
    }

    public void clearFolds() {
        rowsDirty |= !foldedStarts.isEmpty();
        foldedStarts.clear();
    }

    /**
     * 一次性设入折叠状态(会话还原用): 只保留当前仍可折叠的起始行 ——
     * 文件改过、块没了或挪了位置, 那一条折叠自然丢弃(与 {@link #setRanges} 的容错口径一致)。
     * Set the whole folded state at once for session restore: only start lines that can still
     * fold are kept, so a fold whose block vanished or moved after the file changed is dropped,
     * matching the tolerance of {@link #setRanges}.
     */
    public void setFoldedStarts(int[] lines) {
        clearFolds();
        if (lines == null) return;
        for (int i = 0; i < lines.length; i++) {
            if (rangeAt(lines[i]) != null) foldedStarts.add(Integer.valueOf(lines[i]));
        }
        rowsDirty |= !foldedStarts.isEmpty();
    }

    /**
     * 展开包含该行的所有折叠(不含其起始行); 返回是否有变化
     * Unfold every fold that contains the given line without starting on it, and return whether
     * anything changed.
     */
    public boolean expandContaining(int line) {
        boolean changed = false;
        Iterator<Integer> it = foldedStarts.iterator();
        while (it.hasNext()) {
            int s = it.next().intValue();
            int[] r = rangeAt(s);
            if (r != null && line > r[0] && line <= r[1]) {
                it.remove();
                changed = true;
            }
        }
        rowsDirty |= changed;
        return changed;
    }

    /**
     * 重建逻辑行 ↔ 可见行映射
     * Rebuild the mapping between logical lines and visible lines.
     */
    public void rebuild(int lineCount) {
        if (lineCount < 0) lineCount = 0;
        if (!rowsDirty && rowOfLine.length == lineCount) return;
        rowsDirty = false;
        if (rowOfLine.length != lineCount) rowOfLine = new int[lineCount];
        Arrays.fill(rowOfLine, -1);
        int capacity = Math.max(1, lineCount + inlayLines.size());
        if (lineOfRow.length != capacity) {
            lineOfRow = new int[capacity];
            inlayLineOfRow = new int[capacity];
        }
        Arrays.fill(lineOfRow, -1);
        Arrays.fill(inlayLineOfRow, -1);
        Iterator<Integer> inlays = inlayLines.iterator();
        Iterator<Integer> folds = foldedStarts.iterator();
        int nextInlay = inlays.hasNext() ? inlays.next() : Integer.MAX_VALUE;
        int nextFold = folds.hasNext() ? folds.next() : Integer.MAX_VALUE;
        int row = 0;
        for (int i = 0; i < lineCount; i++) {
            while (nextInlay < i) nextInlay = inlays.hasNext() ? inlays.next() : Integer.MAX_VALUE;
            while (nextFold < i) nextFold = folds.hasNext() ? folds.next() : Integer.MAX_VALUE;
            if (nextInlay == i) inlayLineOfRow[row++] = i;
            rowOfLine[i] = row;
            lineOfRow[row] = i;
            row++;
            if (nextFold == i) {
                int[] r = rangeAt(i);
                if (r != null) i = Math.min(r[1], lineCount - 1);
            }
        }
        visibleRows = row;
    }

    /**
     * 逻辑行 -> 可见行号, 折叠隐藏返回 -1
     * Logical line to visible row, or -1 when a fold hides it.
     */
    public int rowOf(int line) {
        return (line >= 0 && line < rowOfLine.length) ? rowOfLine[line] : -1;
    }

    /**
     * 可见行号 -> 逻辑行, 越界返回 -1
     * Visible row to logical line, or -1 when it is out of range.
     */
    public int lineOfRow(int row) {
        return (row >= 0 && row < visibleRows) ? lineOfRow[row] : -1;
    }

    public int visibleRowCount() {
        return visibleRows;
    }

    public int rangeCount() {
        return ranges.size();
    }
}
