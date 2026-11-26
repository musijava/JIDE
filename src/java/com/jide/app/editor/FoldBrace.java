package com.jide.app.editor;

public final class FoldBrace {

    private FoldBrace() { }

    /**
     * @param caretCol        光标列 / Caret column.
     * @param braceCol        该行最后一个不在字符串/注释中的 `{` 的列(没有则 -1) / Last `{` outside strings/comments, or -1.
     * @param lastNonSpaceCol 该行最后一个非空白字符的列 / Column of the last non-whitespace character.
     * @return 是否按"折叠虚拟 `}`"处理 / Whether to treat this as a folded virtual `}`.
     */
    public static boolean useVirtualClose(int caretCol, int braceCol, int lastNonSpaceCol) {
        if (braceCol < 0) return false;
        if (lastNonSpaceCol < 0) return false;
        // 行尾还有别的内容: 不是折叠块的收尾 `{`
        // Other content follows on the line, so this is not the closing `{` of a folded block.
        if (braceCol != lastNonSpaceCol) return false;
        // 光标在 `{` 处或其右侧(左侧属于 `{` 前的内容)
        // The caret sits at or right of the `{`; positions to its left precede the brace.
        return caretCol >= braceCol;
    }
}
