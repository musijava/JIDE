package com.jide.app.ui;

public final class ConsoleGutter {

    private ConsoleGutter() { }

    /**
     * 输出 `1..count` 每个数一行(末尾也带换行); count <= 0 返回空串。
     * Emit one line per number in `1..count`, trailing newline included; `count <= 0` returns an empty string.
     */
    public static String numbers(int count) {
        if (count <= 0) return "";
        StringBuilder sb = new StringBuilder(count * 3);
        for (int i = 1; i <= count; i++) {
            sb.append(i).append('\n');
        }
        return sb.toString();
    }

    /**
     * 文本的行数: 以换行分行的口径 —— 空串 0 行; "a\n" 1 行; "a\nb" 2 行;
     * "a\n\n" 2 行(空行也算一行, 与输出逐行对齐)。
     * Line count of the text by newline separation: an empty string has 0 lines; "a\n" has 1 line;
     * "a\nb" has 2 lines; "a\n\n" has 2 lines (a blank line counts, keeping rows aligned with the output).
     */
    public static int count(String text) {
        if (text == null || text.length() == 0) return 0;
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') n++;
        }
        return (text.charAt(text.length() - 1) == '\n') ? n : n + 1;
    }

    /**
     * 末尾换行之后，终端还会显示可编辑的空行。
     * The terminal also displays the editable empty row after a trailing newline.
     */
    public static int visibleRows(String display) {
        if (display == null || display.isEmpty()) return 0;
        return count(display) + (display.charAt(display.length() - 1) == '\n' ? 1 : 0);
    }
}
