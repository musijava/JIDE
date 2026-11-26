package com.jide.app.editor;

public final class QuickFixEdit {
    private QuickFixEdit() { }

    public static final class Change {
        public final int start;
        public final int end;
        public final String text;

        private Change(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    public static Change minimal(String source, String replacement) {
        if (source == null || replacement == null) throw new IllegalArgumentException("source");
        int start = 0;
        int limit = Math.min(source.length(), replacement.length());
        while (start < limit && source.charAt(start) == replacement.charAt(start)) start++;
        // 被改动的增补字符可能只有高位代理相同。
        // A changed supplementary character can share only its high surrogate.
        // 让编辑保留完整码点，令牌与样式区间才可靠。
        // Keep complete code points inside the edit so token/style ranges are sound.
        if (splitsPair(source, start) || splitsPair(replacement, start)) start--;
        int end = source.length(), newEnd = replacement.length();
        while (end > start && newEnd > start
                && source.charAt(end - 1) == replacement.charAt(newEnd - 1)) {
            end--;
            newEnd--;
        }
        if (splitsPair(source, end) || splitsPair(replacement, newEnd)) {
            end++;
            newEnd++;
        }
        return new Change(start, end, replacement.substring(start, newEnd));
    }

    private static boolean splitsPair(String source, int offset) {
        return offset > 0 && offset < source.length()
                && Character.isHighSurrogate(source.charAt(offset - 1))
                && Character.isLowSurrogate(source.charAt(offset));
    }
}
