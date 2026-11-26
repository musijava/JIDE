package com.jide.app.ui;

public final class ConsoleInput {

    private ConsoleInput() { }

    /** 屏幕文本 = 程序输出 + 在途输入 / Screen text = program output + pending input. */
    public static String display(String output, String pending) {
        String o = (output == null) ? "" : output;
        String p = (pending == null) ? "" : pending;
        return o + p;
    }

    /**
     * 从屏幕文本里取回在途输入(去掉已落定的输出前缀)。
     * 屏幕文本比输出短、或前缀对不上 —— 说明用户动了已落定的输出, 返回 null 表示非法编辑(调用方还原)。
     * Recovers the pending input from the screen text (dropping the committed output prefix).
     * The screen text is shorter than the output or the prefix does not match — the user edited
     * committed output; return null for an illegal edit (the caller restores).
     */
    public static String pendingOf(String display, String output) {
        String o = (output == null) ? "" : output;
        String d = (display == null) ? "" : display;
        if (d.length() < o.length() || !d.startsWith(o)) return null;
        return d.substring(o.length());
    }

    /**
     * 这次编辑是否动了已落定的程序输出(编辑起点落在输出区里就是)。
     * Whether this edit touched the committed program output (true when the edit
     * start falls inside the output region).
     */
    public static boolean touchesOutput(int editStart, String output) {
        int len = (output == null) ? 0 : output.length();
        return editStart < len;
    }

    /**
     * 在途输入里若有换行(软键盘回车会插换行): 取第一行去发送。
     * If the pending input holds a newline (the soft keyboard's Enter inserts one),
     * take its first line for sending.
     */
    public static String firstLine(String pending) {
        String p = (pending == null) ? "" : pending;
        int i = p.indexOf('\n');
        return (i < 0) ? p : p.substring(0, i);
    }

    /**
     * 同上, 返回第一行之后剩下的部分(从下一行接着打)。
     * Same as above, but returns what remains after the first line (typing
     * continues on the next line).
     */
    public static String restAfterFirstLine(String pending) {
        String p = (pending == null) ? "" : pending;
        int i = p.indexOf('\n');
        return (i < 0) ? "" : p.substring(i + 1);
    }

    /**
     * 在途输入里有换行 = 用户按了回车(该发送了)。
     * A newline in the pending input = the user pressed Enter (it is time to send).
     */
    public static boolean hasNewline(String pending) {
        return pending != null && pending.indexOf('\n') >= 0;
    }

    /**
     * 粘贴进来的 CRLF 和 CR 与键盘的 LF 遵循相同的按行提交规则。
     * Pasted CRLF and CR use the same line submission rule as the keyboard's LF.
     */
    public static String normalizeNewlines(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * 输出前缀更新会让选区跟着位移, 但不会改变它在在途输入里的位置。
     * An output-prefix update shifts the selection without moving it within pending input.
     */
    public static int shiftedSelection(int selection, int oldOutputLength,
            int newOutputLength, int pendingLength) {
        return newOutputLength + Math.max(0, Math.min(pendingLength, selection - oldOutputLength));
    }

    /**
     * 只有当已接受的字节仍与受保护的输入前缀匹配时才移除它们。
     * Accepted bytes are removed only if they still match the protected input prefix.
     */
    public static String afterAccepted(String pending, String submitted) {
        String p = pending == null ? "" : pending;
        return submitted != null && p.startsWith(submitted) ? p.substring(submitted.length()) : p;
    }

    /**
     * 超长行按有界的请求分块送出; 只有最后一个请求包含该行的 LF。
     * Long lines are streamed in bounded requests; only the final request includes their LF.
     */
    public static String requestPrefix(String pending, boolean eof, int maximumChars) {
        String p = pending == null ? "" : pending;
        int newline = p.indexOf('\n');
        if (newline < 0 && !eof) return "";
        int length = Math.min(newline < 0 ? p.length() : newline + 1, Math.max(2, maximumChars));
        if (length < p.length() && length > 0 && Character.isHighSurrogate(p.charAt(length - 1))
                && Character.isLowSurrogate(p.charAt(length))) length--;
        return p.substring(0, length);
    }
}
