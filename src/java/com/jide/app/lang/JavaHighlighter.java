package com.jide.app.lang;

public final class JavaHighlighter {

    /** token 类型 / token type. */
    public static final int T_PLAIN = 0;
    public static final int T_KEYWORD = 1;
    public static final int T_NUMBER = 2;
    public static final int T_STRING = 3;
    public static final int T_CHAR = 4;
    public static final int T_COMMENT = 5;
    public static final int T_JAVADOC = 6;
    public static final int T_ANNOTATION = 7;

    public static class Token {
        public final int start;
        public final int end;
        public final int type;
        public Token(int start, int end, int type) {
            this.start = start;
            this.end = end;
            this.type = type;
        }

        public static Token nonCode(int start, int end, int type, boolean includesStart, boolean includesEnd) {
            return new NonCodeToken(start, end, type, includesStart, includesEnd);
        }

        boolean containsNonCodeCaret(int column) { return false; }
    }

    /**
     * 只有非代码 token 携带插入边界标记; 普通的着色 token 保持紧凑。
     * Only non-code tokens carry insertion boundary flags; ordinary paint tokens stay compact.
     */
    private static final class NonCodeToken extends Token {
        private final boolean includesStart, includesEnd;

        NonCodeToken(int start, int end, int type, boolean includesStart, boolean includesEnd) {
            super(start, end, type);
            this.includesStart = includesStart;
            this.includesEnd = includesEnd;
        }

        @Override boolean containsNonCodeCaret(int column) {
            return (column > start || includesStart && column == start)
                    && (column < end || includesEnd && column == end);
        }
    }

    public static final class LineTokens {
        public final Token[] tokens;
        public final int count;
        public final boolean endsInBlockComment;
        /**
         * 行尾状态 / End-of-line state:
         * RuleHighlighter.STATE_NORMAL / STATE_BLOCK_COMMENT / STATE_TEXT_BLOCK.
         */
        public final int endState;
        public LineTokens(Token[] tokens, int count, boolean endsInBlockComment) {
            this(tokens, count, endsInBlockComment ? RuleHighlighter.STATE_BLOCK_COMMENT
                    : RuleHighlighter.STATE_NORMAL);
        }
        public LineTokens(Token[] tokens, int count, int endState) {
            this.tokens = tokens;
            this.count = count;
            this.endState = endState;
            this.endsInBlockComment = endState == RuleHighlighter.STATE_BLOCK_COMMENT;
        }
    }

    private JavaHighlighter() { }

    public static LineTokens highlight(CharSequence line, boolean startsInBlockComment, Token[] reuse) {
        return RuleHighlighter.highlight(line, startsInBlockComment, reuse, LanguageSpec.java());
    }

    public static LineTokens highlightState(CharSequence line, int startState, Token[] reuse) {
        return RuleHighlighter.highlightState(line, startState, reuse, LanguageSpec.java());
    }
}
