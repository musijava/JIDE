package com.jide.app.editor;

import com.jide.app.lang.JavaLexer;
import java.util.ArrayList;

public final class SelectionCommentActions {
    public static final int NONE = 0, COMMENT = 1, UNCOMMENT = 2, MIXED = 3;
    private SelectionCommentActions() { }

    public static int mode(String source, int start, int end) {
        if (source == null || start < 0 || end <= start || end > source.length()) return NONE;
        boolean any = false;
        for (JavaLexer.Token token : JavaLexer.tokenize(source)) {
            if (token.kind != JavaLexer.T_COMMENT || token.end <= start || token.start >= end) continue;
            if (token.start < start || token.end > end) return MIXED;
            String raw = source.substring(token.start, token.end);
            if (raw.startsWith("/*") && !raw.endsWith("*/")) return MIXED;
            any = true;
        }
        return any ? UNCOMMENT : COMMENT;
    }

    public static String apply(String source, int start, int end, int mode) {
        if (source == null || start < 0 || end <= start || end > source.length()) return source;
        if (mode != mode(source, start, end)) return source;
        if (mode == COMMENT)
            return source.substring(0, start) + "/*" + source.substring(start, end) + "*/" + source.substring(end);
        if (mode != UNCOMMENT) return source;
        StringBuilder out = new StringBuilder(source);
        ArrayList<JavaLexer.Token> comments = new ArrayList<JavaLexer.Token>();
        for (JavaLexer.Token token : JavaLexer.tokenize(source))
            if (token.kind == JavaLexer.T_COMMENT && token.start >= start && token.end <= end) comments.add(token);
        for (int i = comments.size() - 1; i >= 0; i--) {
            JavaLexer.Token token = comments.get(i);
            String raw = source.substring(token.start, token.end);
            if (raw.startsWith("//")) out.delete(token.start, token.start + 2);
            else if (raw.startsWith("/*") && raw.endsWith("*/")) {
                out.delete(token.end - 2, token.end);
                out.delete(token.start, token.start + 2);
            }
        }
        return out.toString();
    }
}
