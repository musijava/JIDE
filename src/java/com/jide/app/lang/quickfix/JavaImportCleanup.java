package com.jide.app.lang.quickfix;

import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjResolveCore;
import com.jide.app.project.ProjectSourceModel;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;

public final class JavaImportCleanup {
    private JavaImportCleanup() {}

    public static final class Range {
        public final int start, end;
        private Range(int start, int end) { this.start = start; this.end = end; }
    }

    private static final class Edit {
        final int start, end;
        final String text;
        Edit(int start, int end, String text) { this.start = start; this.end = end; this.text = text; }
    }

    public static final class Plan {
        public final String expectedSource, replacement;
        public final int removedCount;
        /**
         * 精确的语句区间，不含随附注释与 import 之外的空白。
         * Exact statement ranges, excluding attached comments and whitespace outside the import.
         */
        public final List<Range> unusedRanges;
        private final List<Edit> edits;

        private Plan(String source, List<Range> ranges, List<Edit> edits) {
            this.expectedSource = source;
            this.unusedRanges = Collections.unmodifiableList(new ArrayList<Range>(ranges));
            this.edits = Collections.unmodifiableList(new ArrayList<Edit>(edits));
            this.removedCount = edits.size();
            if (edits.isEmpty()) {
                this.replacement = source;
                return;
            }
            StringBuilder out = new StringBuilder(source);
            for (int i = edits.size() - 1; i >= 0; i--) {
                Edit edit = edits.get(i);
                out.replace(edit.start, edit.end, edit.text);
            }
            this.replacement = out.toString();
        }

        public String apply(String currentSource) {
            return expectedSource.equals(currentSource) ? replacement : null;
        }

        /**
         * 将每个原始光标/选区端点映射穿过逐条 import 删除操作。
         * Maps each original caret/selection endpoint through the individual import removals.
         */
        public int mapOffset(int offset) {
            offset = Math.max(0, Math.min(offset, expectedSource.length()));
            int delta = 0;
            for (Edit edit : edits) {
                if (offset <= edit.start) break;
                if (offset < edit.end) return edit.start + delta + Math.min(offset - edit.start, edit.text.length());
                delta += edit.text.length() - (edit.end - edit.start);
            }
            return offset + delta;
        }
    }

    public static Plan plan(String source, String[] roots, String filePath,
            ProjectSourceModel.Snapshot snapshot, EcjCompletionCore.Cancel cancel) {
        checkCancelled(cancel);
        if (source == null) throw new IllegalArgumentException("source");
        ProjectSourceModel.Snapshot project = snapshot == null ? null : snapshot.withCurrentSource(filePath, source);
        EcjResolveCore.Result result = EcjResolveCore.resolve(source, roots, filePath, project, cancel, true);
        checkCancelled(cancel);
        Plan plan = fromResolved(source, result);
        checkCancelled(cancel);
        return plan;
    }

    /**
     * 这里不做解析/绑定：诊断可以复用已完成的编译器结果。
     * No parsing or resolving here: diagnostics can reuse their already completed compiler result.
     */
    public static Plan fromResolved(String source, EcjResolveCore.Result result) {
        if (source == null) throw new IllegalArgumentException("source");
        checkCancelled(null);
        List<Range> ranges = new ArrayList<Range>();
        List<Edit> edits = new ArrayList<Edit>();
        if (result == null || result.unit == null || result.compilationResult == null
                || result.compilationResult.hasErrors() || result.unit.imports == null)
            return new Plan(source, ranges, edits);
        CategorizedProblem[] problems = result.compilationResult.getAllProblems();
        if (problems == null) return new Plan(source, ranges, edits);
        List<CategorizedProblem> unusedProblems = new ArrayList<CategorizedProblem>();
        for (CategorizedProblem problem : problems) {
            if (problem != null && problem.getID() == IProblem.UnusedImport) unusedProblems.add(problem);
        }
        if (unusedProblems.isEmpty()) return new Plan(source, ranges, edits);
        List<JavaLexer.Token> tokens = JavaLexer.tokenize(source);
        for (ImportReference imported : result.unit.imports) {
            checkCancelled(null);
            boolean unused = false;
            for (CategorizedProblem problem : unusedProblems) {
                if (problem.getSourceStart() >= imported.declarationSourceStart
                        && problem.getSourceEnd() <= imported.declarationSourceEnd) { unused = true; break; }
            }
            if (!unused) continue;
            int start = imported.declarationSourceStart, end = -1;
            for (JavaLexer.Token token : tokens) {
                if (token.start < start) continue;
                if (token.start > imported.declarationSourceEnd) break;
                if (token.kind == JavaLexer.T_OP && ";".equals(source.substring(token.start, token.end))) {
                    end = token.end; break;
                }
            }
            if (start < 0 || end <= start || end > source.length()
                    || !source.startsWith("import", start)) continue;
            ranges.add(new Range(start, end));
            edits.add(removal(source, tokens, start, end));
        }
        Collections.sort(edits, new Comparator<Edit>() {
            @Override public int compare(Edit a, Edit b) { return Integer.compare(a.start, b.start); }
        });
        return new Plan(source, ranges, edits);
    }

    private static Edit removal(String source, List<JavaLexer.Token> tokens, int start, int end) {
        StringBuilder comments = new StringBuilder();
        int previous = start;
        for (JavaLexer.Token token : tokens) {
            if (token.end <= start) continue;
            if (token.start >= end) break;
            if (token.kind != JavaLexer.T_COMMENT) continue;
            for (int at = previous; at < token.start; at++) {
                char c = source.charAt(at);
                if (c == '\r' || c == '\n') comments.append(c);
            }
            comments.append(source, token.start, token.end);
            // 词法器在 CRLF 行注释 token 中只包含 CR，不包含 LF。
            // The lexer includes CR but not LF in a CRLF line comment token.
            if (source.startsWith("//", token.start)) comments.append('\n');
            else comments.append(' ');
            previous = token.end;
        }
        if (comments.length() > 0) return new Edit(start, end, comments.toString());
        int lineStart = start;
        while (lineStart > 0 && source.charAt(lineStart - 1) != '\n' && source.charAt(lineStart - 1) != '\r') lineStart--;
        int lineEnd = end;
        while (lineEnd < source.length() && source.charAt(lineEnd) != '\n' && source.charAt(lineEnd) != '\r') lineEnd++;
        if (whitespace(source, lineStart, start) && whitespace(source, end, lineEnd)) {
            if (lineEnd < source.length() && source.charAt(lineEnd) == '\r') lineEnd++;
            if (lineEnd < source.length() && source.charAt(lineEnd) == '\n') lineEnd++;
            return new Edit(lineStart, lineEnd, "");
        }
        return new Edit(start, end, "");
    }

    private static boolean whitespace(String source, int start, int end) {
        for (int at = start; at < end; at++) if (!Character.isWhitespace(source.charAt(at))) return false;
        return true;
    }

    private static void checkCancelled(EcjCompletionCore.Cancel cancel) {
        if (Thread.currentThread().isInterrupted() || (cancel != null && cancel.isCancelled()))
            throw new CancellationException("Import cleanup cancelled");
    }
}
