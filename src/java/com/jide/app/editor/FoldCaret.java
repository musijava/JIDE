package com.jide.app.editor;

public final class FoldCaret {

    private FoldCaret() { }

    /**
     * 折叠起始行上光标列的合法上限：不得越过收尾 `{`。
     * （超过就回到 `{` 处，即“停在 `{` 之前”；折叠块内部的 `{...}` 占位区不是可停位置）
     * Highest legal caret column on a folded start line: it must not pass the closing `{`.
     * (beyond it the caret returns to `{`; the `{...}` placeholder of the folded block is not a stop
     * position)
     */
    public static int maxColOnFoldedLine(int col, int braceCol) {
        // 该行没有可收尾的 `{`：不限制。
        // No closable `{` on this line: no limit.
        if (braceCol < 0) return col;
        return (col > braceCol) ? braceCol : col;
    }

    /**
     * 右移时是否应按“跨过整个折叠块”处理：光标正好在收尾 `{` 处，且该行处于折叠状态。
     * 返回 true 表示应把光标直接放到 `}` 之后。
     * Whether a right move crosses the whole folded block: the caret is exactly at the closing `{`
     * and the line is folded. True means the caret goes directly after `}`.
     */
    public static boolean shouldJumpToFoldEnd(int dCol, boolean foldedLine, int col, int braceCol) {
        if (dCol <= 0) return false;
        if (!foldedLine) return false;
        if (braceCol < 0) return false;
        // `col == braceCol` 是“光标停在 { 之前”；`col == braceCol + 1` 是点击折叠块后的落点
        // （“移到 { 之后”）。两种情况右移都应跨到 `}` 之后，而不是往占位区里再走一格。
        // `col == braceCol` is a caret stopped before `{`; `col == braceCol + 1` is the landing position
        // after clicking the folded block ("move after `{`"). In both cases a right move crosses to
        // after `}` rather than stepping one further cell into the placeholder.
        return col >= braceCol;
    }

    /**
     * 左移时是否应“退出折叠块回到 `{` 处”：光标停在 `{` 之后（点击折叠块的落点）时，
     * 左移应回到 `{` 之前，而不是往占位区里走。返回 true 表示把光标设到 `{` 处。
     * Whether a left move leaves the folded block back to `{`: when the caret stops after `{` (the
     * landing position after clicking the folded block), a left move goes back before `{` instead of
     * into the placeholder. True means the caret is placed at `{`.
     */
    public static boolean shouldStepOutToBrace(int dCol, boolean foldedLine, int col, int braceCol) {
        if (dCol >= 0) return false;
        if (!foldedLine) return false;
        if (braceCol < 0) return false;
        return col > braceCol;
    }

    /**
     * 左移时是否应按“跨过整个折叠块”处理：光标当前在 `}` 之后（折叠末尾的虚拟光标）。
     * Whether a left move crosses the whole folded block: the caret sits after `}`, at the virtual
     * caret at the fold end.
     */
    public static boolean shouldJumpToFoldStart(int dCol, boolean atFoldEnd) {
        return dCol < 0 && atFoldEnd;
    }

    /**
     * 选区端点落在折叠块起始行上时该停在哪一侧：拖选区手柄穿过折叠块时，
     * 端点只能从 `{` 之前到 `}` 之后，或反过来 —— 不许停在 `{...}` 占位区中间。
     * Which side of a folded start line a selection endpoint takes: dragging a selection handle
     * across a folded block moves the endpoint only from before `{` to after `}` or the reverse,
     * never into the middle of the `{...}` placeholder.
     *
     * @param col 端点列 / Endpoint column.
     * @param braceCol 该行收尾 `{` 的列（-1 = 没有，规则不适用） / Column of the closing `{` (-1 = none, rule does not apply).
     * @return 0 = 停在 `{` 之前；1 = 应跨到块末尾 `}` 之后；-1 = 不适用 / 0 stops before `{`; 1 crosses to after `}`; -1 does not apply.
     */
    public static int selectionSide(int col, int braceCol) {
        if (braceCol < 0) return -1;
        return (col > braceCol) ? 1 : 0;
    }

    /**
     * 折叠一个块之后，光标是否落在被折起来的那一段里。
     * Whether the caret sits inside the range that a block fold hides.
     *
     * 落在块里的话，下次还原会话时“光标落到折叠区内”会把折叠自动展开，看起来就是
     * “折叠状态没恢复”。所以折叠时就把光标移到块末尾的 `}` 之后
     * （与右移跨过整块的落点同一个位置）。
     * A caret inside the block makes the next session restore expand the fold when it sees a caret
     * inside a folded region, which looks like the fold state was not restored. Folding therefore
     * moves the caret after the closing `}` of the block, the position a right move that crosses the
     * block lands on.
     *
     * 判定口径与 {@link FoldModel#expandContaining} 一致（含收尾行），外加起始行上“`{` 之后”的落点：
     * - 光标在收尾行及中间那些行：在块里；
     * - 光标在起始行：只有跑到 `{` 之后（`braceCol` 之后）才算进了块里，`{` 之前的代码不算。
     * The test matches {@link FoldModel#expandContaining} (closing line included), plus the
     * after-`{` landing position on the start line:
     * - caret on the closing line or on a line between: inside the block;
     * - caret on the start line: inside the block only after `{` (after `braceCol`); code before `{`
     * does not count.
     *
     * @param braceCol 起始行收尾 `{` 的列（-1 = 未找到则不算在块里） / Closing `{` column of the start line (-1 = not found, outside).
     */
    public static boolean caretInsideFold(int caretLine, int caretCol,
            int startLine, int endLine, int braceCol) {
        if (caretLine < startLine || caretLine > endLine) return false;
        if (caretLine == startLine) return braceCol >= 0 && caretCol > braceCol;
        return true;
    }
}
