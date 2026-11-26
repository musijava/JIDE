package com.jide.app.lang.ecj;

import java.util.ArrayList;
import java.util.List;

public final class EcjMessageRefine {

    private EcjMessageRefine() { }

    /**
     * 这类消息过于笼统，值得细化。
     * This kind of message is too vague and worth refining.
     */
    public static boolean isVague(String message) {
        return message != null && message.indexOf("misplaced construct") >= 0;
    }

    /**
     * 候选条目里是否含笼统消息；供调用方决定是否运行自研语法层。
     * Whether the candidates contain a vague message, so the caller can decide about the own
     * syntax layer.
     */
    public static boolean needsOwnSyntax(List<EcjDiagnosticsCore.Entry> entries) {
        if (entries == null) return false;
        for (EcjDiagnosticsCore.Entry e : entries) {
            if (e != null && isVague(e.message)) return true;
        }
        return false;
    }

    /**
     * @param ecj  ECJ 通道条目(已做级联抑制) / ECJ channel entries, already cascade-suppressed.
     * @param own  自研语法层条目(词法+语法), 可为空 / Own syntax-layer entries (lexer + parser); may be null.
     */
    public static List<EcjDiagnosticsCore.Entry> refine(List<EcjDiagnosticsCore.Entry> ecj,
            List<EcjDiagnosticsCore.Entry> own) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        if (ecj == null) return out;
        for (EcjDiagnosticsCore.Entry e : ecj) {
            if (e == null) continue;
            EcjDiagnosticsCore.Entry pick = isVague(e.message) ? innermost(own, e) : null;
            out.add(pick == null ? e : pick);
        }
        return out;
    }

    /**
     * 落在 ECJ 区间内、且最具体（区间最小）的自研诊断；没有则返回 null。
     * The most specific own diagnostic inside the ECJ range; null when there is none.
     */
    private static EcjDiagnosticsCore.Entry innermost(List<EcjDiagnosticsCore.Entry> own,
            EcjDiagnosticsCore.Entry ecj) {
        if (own == null) return null;
        EcjDiagnosticsCore.Entry best = null;
        for (EcjDiagnosticsCore.Entry o : own) {
            if (o == null || o.message == null) continue;
            // 完整区间必须落在 ECJ 区间内。
            // The full range must lie inside the ECJ range.
            if (o.start < ecj.start || o.start >= ecj.end
                    || o.end <= o.start || o.end > ecj.end) continue;
            if (best == null || (o.end - o.start) < (best.end - best.start)) best = o;
        }
        return best;
    }
}
