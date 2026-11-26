package com.jide.app.editor;

public final class FoldTail {

    public interface Skip {
        boolean skip(int col);
    }

    private FoldTail() { }

    /**
     * 收尾行里那个收尾 `}` 的列(行内第一个不在字符串/注释中的 `}`); 没有返回 -1。
     * 与折叠区间怎么算出来的口径一致: 扫描时第一个闭合当前块的 `}` 就是它 ——
     * 它之前的内容属于被折起来的块内部, 之后的内容(如 `else {`)必须继续可见。
     * Column of the closing `}` on the closing line (the first `}` outside strings and
     * comments); -1 when there is none. This matches how the fold range is computed: the
     * first `}` that closes the current block during the scan is that brace — the text before
     * it belongs inside the folded block, and the text after it (e.g. `else {`) stays visible.
     */
    public static int closeBraceCol(CharSequence closingLine, Skip skip) {
        if (closingLine == null) return -1;
        for (int i = 0; i < closingLine.length(); i++) {
            if (closingLine.charAt(i) != '}') continue;
            if (skip != null && skip.skip(i)) continue;
            return i;
        }
        return -1;
    }

    /**
     * 尾段在收尾行上的起始列(= 收尾 `}` 的下一列)。
     * Start column of the tail on the closing line (= the column after the closing `}`).
     */
    public static int tailStart(int closeBraceCol) {
        return closeBraceCol + 1;
    }

    /**
     * 把想要的列夹进尾段区间 `[tailStart, tailStart + tailLen]`(两端都算在内: 起点=紧跟 `}`,
     * 终点=尾段末尾, 也就是展开后这一行的行尾)。区间外贴到最近的一端。
     * 光标在折叠行上"只能停在尾段里", 夹取口径就收在这里。
     * Clamps the wanted column into the tail range `[tailStart, tailStart + tailLen]` (both
     * ends included: the start follows `}` and the end is the tail's end, i.e. the line end
     * once unfolded). Columns outside the range snap to the nearest end. A caret on a folded
     * line can only rest inside the tail, so the clamping ends here.
     */
    public static int clampToTail(int col, int tailStart, int tailLen) {
        if (tailLen <= 0) return tailStart;
        if (col < tailStart) return tailStart;
        int end = tailStart + tailLen;
        return (col > end) ? end : col;
    }

    /**
     * 收尾行 `}` 之后要接着显示的内容(去掉行尾空白); 没有可显示的返回 ""。
     * 前导空白保留(`} else {` -> " else {"), 这样折起来看起来跟展开时一样。
     * What keeps showing after the `}` on the closing line (trailing whitespace removed);
     * `""` when there is nothing to show. Leading whitespace is kept (`} else {` ->
     * " else {"), so the folded text looks like the unfolded one.
     */
    public static String tailAfterClose(CharSequence closingLine, Skip skip) {
        int c = closeBraceCol(closingLine, skip);
        if (c < 0) return "";
        int end = closingLine.length();
        while (end > c + 1) {
            char ch = closingLine.charAt(end - 1);
            if (ch != ' ' && ch != '\t') break;
            end--;
        }
        if (end <= c + 1) return "";
        return closingLine.subSequence(c + 1, end).toString();
    }
}
