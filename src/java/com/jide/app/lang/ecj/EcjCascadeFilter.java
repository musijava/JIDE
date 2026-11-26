package com.jide.app.lang.ecj;

import com.jide.app.lang.JavaLexer;
import java.util.ArrayList;
import java.util.List;

public final class EcjCascadeFilter {
    private EcjCascadeFilter() { }

    /**
     * 抑制恢复级联；不修改入参或诊断对象。
     * Suppresses recovery cascades; neither the input nor the diagnostic entries change.
     */
    public static List<EcjDiagnosticsCore.Entry> suppress(List<EcjDiagnosticsCore.Entry> in,
            String source) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        if (in == null) return out;
        List<JavaLexer.Token> tokens = null;
        boolean hasCandidate = false;
        if (source != null) for (EcjDiagnosticsCore.Entry e : in) {
            if (isClosingRecovery(e, source)) { hasCandidate = true; break; }
        }
        // Unicode 转义在 Java 词法分析前生效，原始字符位置不能用来证明括号关系。
        // Unicode escapes apply before Java lexing, so raw character positions cannot prove
        // bracket relationships.
        if (hasCandidate && source.indexOf("\\u") < 0 && JavaLexer.analyze(source).isEmpty()) {
            tokens = new ArrayList<JavaLexer.Token>();
            for (JavaLexer.Token token : JavaLexer.tokenize(source)) {
                if (token.kind != JavaLexer.T_COMMENT) tokens.add(token);
            }
        }
        for (EcjDiagnosticsCore.Entry e : in) {
            if (e == null) continue;
            if (tokens != null && isLocalRecoveryEcho(e, in, source, tokens)) continue;
            out.add(e);
        }
        return out;
    }

    private static boolean isLocalRecoveryEcho(EcjDiagnosticsCore.Entry echo,
            List<EcjDiagnosticsCore.Entry> entries, String source, List<JavaLexer.Token> tokens) {
        if (!isClosingRecovery(echo, source)) return false;
        int close = -1;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).start == echo.start) { close = i; break; }
        }
        if (close < 2 || !is(tokens.get(close), source, '}')
                || !is(tokens.get(close - 1), source, '{')) return false;
        int open = close - 1;
        int headerStart = open - 1;
        boolean hasParameters = false;
        while (headerStart >= 0) {
            JavaLexer.Token token = tokens.get(headerStart);
            if (is(token, source, '{') || is(token, source, '}') || is(token, source, ';')) break;
            if (is(token, source, '(')) hasParameters = true;
            headerStart--;
        }
        if (!hasParameters) return false;
        int start = tokens.get(headerStart + 1).start;
        int end = tokens.get(open).start;
        for (EcjDiagnosticsCore.Entry primary : entries) {
            if (primary == null || primary == echo || primary.message == null
                    || primary.start < start || primary.end <= primary.start || primary.end > end) continue;
            if (primary.message.contains("misplaced construct")
                    || primary.message.endsWith("to complete FormalParameterList")) return true;
        }
        return false;
    }

    private static boolean isClosingRecovery(EcjDiagnosticsCore.Entry e, String source) {
        if (e == null || e.message == null || e.start < 0 || e.start >= source.length()
                || e.end != e.start + 1 || source.charAt(e.start) != '}') return false;
        return e.message.equals("Syntax error, insert \"}\" to complete ClassBody")
                || e.message.equals("Syntax error on token \"}\", delete this token");
    }

    private static boolean is(JavaLexer.Token token, String source, char value) {
        return token.kind == JavaLexer.T_OP && token.end == token.start + 1
                && source.charAt(token.start) == value;
    }
}
