package com.jide.app.editor;

public final class EditorTextOps {

    public static final class Result {
        public final String text;
        public final int caretCol;
        public final int caretLineBack;
        Result(String text, int caretCol, int caretLineBack) {
            this.text = text;
            this.caretCol = caretCol;
            this.caretLineBack = caretLineBack;
        }
    }

    /**
     * 文本模型插入后的光标所在行（末行）加本结果，得到光标最终行号。
     * The caret line after the text-model insert (the last line) plus this result gives the final
     * caret line.
     */
    public static int caretLine(Result r, int lastLine) {
        return lastLine - r.caretLineBack;
    }

    /**
     * 提交计划：无换行 = 普通输入。
     * Commit plan: no newline means plain text input.
     */
    public static final int COMMIT_TEXT = 0;
    /**
     * 仅一个行尾换行 = 智能回车（软键盘回车键）。
     * Exactly one trailing newline means a smart enter from the soft keyboard.
     */
    public static final int COMMIT_SMART_ENTER = 1;
    /**
     * 含多个换行 = 整块插入（软键盘粘贴整段）：必须一次插入，逐行插会累积缩进且为 O(N²)。
     * Several newlines mean a block insert (soft-keyboard paste of a whole snippet): the text must
     * go in at once, because inserting line by line accumulates indentation and costs O(N²).
     */
    public static final int COMMIT_RAW = 2;

    private EditorTextOps() { }

    /**
     * 判定 IME 提交的文本应如何处理。
     * Decides how IME-committed text is handled.
     */
    public static int commitPlan(String text) {
        if (text == null || text.length() == 0) return COMMIT_TEXT;
        int nl = text.indexOf('\n');
        if (nl < 0) return COMMIT_TEXT;
        if (nl == text.length() - 1) return COMMIT_SMART_ENTER;
        return COMMIT_RAW;
    }

    /**
     * 补全插入：
     * 非方法（字段/变量/类型）→ 只插名字，光标在末尾；
     * 方法 → 插入 name(); 无参时光标在 ')' 之后，有参时在括号中间（便于直接填参）。
     * Completion insert:
     * a non-method (field, variable, type) gets the name only, with the caret at the end;
     * a method gets name(); with no parameters the caret goes after ')', with parameters it goes
     * between the parentheses so arguments can be typed directly.
     */
    public static Result completionInsert(String name, String params, int startCol) {
        return completionInsert(name, params, startCol, "");
    }

    /**
     * 同 completionInsert，但在调用之后追加后缀（例如 void 调用的 `;`）。
     * Same as completionInsert, with a suffix after the call (for example void-call `;`).
     */
    public static Result completionInsert(String name, String params, int startCol, String suffix) {
        if (suffix == null) suffix = "";
        if (params == null) {
            return new Result(name, startCol + name.length(), 0);
        }
        String text = name + "()" + suffix;
        int caret = startCol + name.length() + (params.length() > 0 ? 1 : 2)
                + (params.length() == 0 ? suffix.length() : 0);
        return new Result(text, caret, 0);
    }

    /**
     * 右侧已有调用时保留它，不再插入新的参数列表。
     * Preserve a call already present to the right instead of inserting another argument list.
     */
    public static Result completionInsert(String name, String params, int startCol, String suffix,
            CharSequence following) {
        if (params != null && following != null) {
            int open = callOpen(following);
            if (open >= 0) {
                int caret = startCol + name.length() + open + 1;
                if (params.length() == 0) {
                    int close = matchingCallClose(following, open);
                    if (close >= 0) caret = startCol + name.length() + close + 1;
                }
                return new Result(name, caret, 0);
            }
        }
        return completionInsert(name, params, startCol, suffix);
    }

    private static int callOpen(CharSequence text) {
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') { i++; continue; }
            if (c != '/' || i + 1 >= text.length() || text.charAt(i + 1) != '*')
                return c == '(' ? i : -1;
            i += 2;
            while (i + 1 < text.length() && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                if (text.charAt(i) == '\n' || text.charAt(i) == '\r') return -1;
                i++;
            }
            if (i + 1 >= text.length()) return -1;
            i += 2;
        }
        return -1;
    }

    private static int matchingCallClose(CharSequence text, int open) {
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == quote) quote = 0;
            } else if (c == '/' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '/') return -1;
                if (next == '*') {
                    i += 2;
                    while (i + 1 < text.length()
                            && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) i++;
                    if (i + 1 >= text.length()) return -1;
                    i++; // 同时跳过结尾斜杠 / Skip the closing slash as well.
                }
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    /**
     * 插入关键字，并补上惯用的分隔符。
     * Insert a keyword followed by the conventional separator.
     */
    public static Result keywordInsert(String keyword, int startCol, String suffix) {
        if (keyword == null) keyword = "";
        if (suffix == null) suffix = " ";
        String text = keyword + suffix;
        return new Result(text, startCol + text.length(), 0);
    }

    /**
     * 插入边界上已有分隔符时复用它，且不跨换行。
     * Reuse an existing separator at the insertion boundary. Do not cross a newline.
     */
    public static String missingSuffix(String suffix, CharSequence following) {
        if (suffix == null || suffix.length() == 0) return "";
        if (following == null || following.length() == 0) return suffix;
        int i = 0;
        if (" ".equals(suffix))
            return following.charAt(0) == ' ' || following.charAt(0) == '\t' ? "" : suffix;
        if (";".equals(suffix)) {
            while (i < following.length() && (following.charAt(i) == ' '
                    || following.charAt(i) == '\t')) i++;
            if (i < following.length() && following.charAt(i) == ';') return "";
        }
        return suffix;
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder(Math.max(0, n));
        for (int k = 0; k < n; k++) sb.append(' ');
        return sb.toString();
    }
}
