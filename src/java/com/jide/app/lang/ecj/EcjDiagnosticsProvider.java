package com.jide.app.lang.ecj;

import com.jide.app.editor.DiagnosticColors;
import java.util.List;
import com.jide.app.editor.CodeEditorView;
import com.jide.app.editor.EditorSyntaxStyle;
import com.jide.app.editor.SyntaxHighlightModel;
import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.JavaParser;
import com.jide.app.lang.JavaSyntaxOverlay;
import com.jide.app.lang.JavaDeclarationHighlighter;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectSourceModel;
import java.util.concurrent.CancellationException;
import com.jide.app.editor.LatestAnalysisWorker;
import com.jide.app.lang.quickfix.JavaImportCleanup;

public final class EcjDiagnosticsProvider implements CodeEditorView.DiagnosticsProvider {

    private final int mErrorColor;
    // 可空：没有类路径时只做语法诊断。
    // Null when there is no classpath, leaving syntax diagnostics only.
    private final String[] mClasspathRoots;
    private final String mFilePath;
    private final ProjectSourceModel mProjectSources;
    private final EcjMethodUsages.Manager mMemberUsages;
    private static final int WARNING_COLOR = DiagnosticColors.WARNING;

    public EcjDiagnosticsProvider() {
        this(DiagnosticColors.ERROR, (String[]) null);
    }

    public EcjDiagnosticsProvider(int errorColor) {
        this(errorColor, (String[]) null);
    }

    public EcjDiagnosticsProvider(int errorColor, String classpathJar) {
        this(errorColor, classpathJar == null ? null : new String[] { classpathJar });
    }

    /**
     * 工程级多根类路径（jar / class 目录）。
     * Project-wide classpath with multiple roots (jar files and class directories).
     */
    public EcjDiagnosticsProvider(int errorColor, String[] classpathRoots) {
        this(errorColor, classpathRoots, null, null);
    }

    /**
     * 把一个编辑器绑定到工程的工作副本，并绑定它真实的编译单元标识。
     * Bind one editor to the project working copies and its real compilation-unit identity.
     */
    public EcjDiagnosticsProvider(int errorColor, String[] classpathRoots,
            String filePath, ProjectSourceModel projectSources) {
        mErrorColor = errorColor;
        mClasspathRoots = (classpathRoots == null || classpathRoots.length == 0)
                ? null : classpathRoots.clone();
        mFilePath = ProjectSourceModel.normalizePath(filePath);
        mProjectSources = projectSources;
        mMemberUsages = new EcjMethodUsages.Manager(projectSources);
    }

    /**
     * 上次分析的输入与结果；同一份文本被重复调度时直接复用，不重复跑一轮工程级解析。
     * The inputs and results of the last analysis, reused when the same text is scheduled again
     * so a project-wide resolve is not repeated.
     */
    private static final class Analysis {
        final String text;
        final List<EcjDiagnosticsCore.Entry> entries;
        final List<SyntaxHighlightModel.Span> syntax;
        final String environment;
        final JavaImportCleanup.Plan imports;
        final EcjMethodUsages.Seed methodUsages;
        // 快照本身已限定文本、环境与缓存寿命的范围。
        // 这里只发布不可变的计数；编译器 AST 与绑定不进入该缓存。
        // The owning diagnostic snapshot already bounds text, environment and cache lifetime.
        // Publish only plain immutable counts; compiler AST/bindings never enter this cache.
        volatile List<com.jide.app.editor.MethodUsage> methodUsageCounts;
        volatile List<com.jide.app.editor.MethodUsage> unusedMembers;
        Analysis(String text, List<EcjDiagnosticsCore.Entry> entries,
                List<SyntaxHighlightModel.Span> syntax, String environment,
                JavaImportCleanup.Plan imports, EcjMethodUsages.Seed methodUsages) {
            this.text = text;
            this.entries = java.util.Collections.unmodifiableList(entries);
            this.syntax = java.util.Collections.unmodifiableList(syntax);
            this.environment = environment;
            this.imports = imports;
            this.methodUsages = methodUsages;
        }
    }
    // 一个 provider 可被多个标签同时调用；快照必须原子发布，不能混用文本和旧范围。
    // One provider serves several tabs at once; snapshots are published atomically so text and
    // stale ranges are never mixed.
    private volatile Analysis mLastAnalysis;
    private volatile String mUncachedAnalysisEnvironment;
    private static final int MAX_CACHED_ANALYSES = 8;
    private static final int MAX_CACHED_TEXT = 1000000;
    private final java.util.LinkedHashMap<String, Analysis> mAnalyses =
            new java.util.LinkedHashMap<>(8, 0.75f, true);
    private int mCachedTextLength;

    private ProjectSourceModel.Snapshot projectSnapshot(String text) {
        return mProjectSources == null ? null
                : mProjectSources.snapshot().withCurrentSource(mFilePath, text);
    }

    private String environmentKey(ProjectSourceModel.Snapshot snapshot) {
        return EcjOptions.projectJdk() + ":" + EcjOptions.projectJdkRevision()
                + "\n" + EcjOptions.warningsRevision() + "\n" + mFilePath + "\n"
                + ProjectClasspath.keyOf(mClasspathRoots) + "\n"
                + (snapshot == null ? "" : snapshot.environmentKey());
    }

    private Analysis cachedAnalysis(String text) {
        if (text == null) return null;
        synchronized (mAnalyses) {
            // 第一个声明快照不依赖 ECJ 与类路径的加载。
            // Keep the first declaration snapshot independent of ECJ/classpath loading.
            if (mAnalyses.isEmpty()) return null;
        }
        return cachedAnalysis(text, environmentKey(projectSnapshot(text)));
    }

    private Analysis cachedAnalysis(String text, String environment) {
        synchronized (mAnalyses) {
            Analysis cached = mLastAnalysis;
            if (cached != null && text.equals(cached.text) && environment.equals(cached.environment)) {
                // 即使命中末次快照的快速路径，也更新访问顺序。
                // Update access order even for the fast last-snapshot path.
                mAnalyses.get(text);
                return cached;
            }
            cached = mAnalyses.get(text);
            if (cached != null && environment.equals(cached.environment)) return cached;
            if (cached != null) {
                mAnalyses.remove(text);
                mCachedTextLength -= cached.text.length();
                if (cached == mLastAnalysis) mLastAnalysis = null;
            }
            return null;
        }
    }

    private void cacheAnalysis(Analysis result, LatestAnalysisWorker.Cancel cancelled,
            long warningsRevision) {
        if (result.text == null) return;
        if (!environmentKey(projectSnapshot(result.text)).equals(result.environment))
            throw new CancellationException("Java analysis environment changed");
        if (result.text.length() > MAX_CACHED_TEXT) {
            checkCancelled(cancelled);
            checkWarningsRevision(warningsRevision);
            mUncachedAnalysisEnvironment = result.environment;
            return;
        }
        synchronized (mAnalyses) {
            checkCancelled(cancelled);
            checkWarningsRevision(warningsRevision);
            Analysis previous = mAnalyses.put(result.text, result);
            if (previous != null) mCachedTextLength -= previous.text.length();
            mCachedTextLength += result.text.length();
            while (mAnalyses.size() > MAX_CACHED_ANALYSES || mCachedTextLength > MAX_CACHED_TEXT) {
                java.util.Iterator<Analysis> oldest = mAnalyses.values().iterator();
                mCachedTextLength -= oldest.next().text.length();
                oldest.remove();
            }
            mLastAnalysis = result;
        }
    }

    /**
     * 缺失的快照表示工作不可用，不能当作零引用。
     * A missing snapshot means the work is unavailable, never that there are zero references.
     */
    private Analysis memberAnalysis(String text) {
        Analysis analysis = cachedAnalysis(text);
        if (analysis != null) return analysis;
        if (text != null && text.length() > MAX_CACHED_TEXT
                && environmentKey(projectSnapshot(text)).equals(mUncachedAnalysisEnvironment))
            throw new IllegalStateException("Member analysis exceeds the diagnostic snapshot cache budget");
        throw new CancellationException("Member diagnostic snapshot changed");
    }
    private static final class InitialSyntax {
        final String text;
        final List<SyntaxHighlightModel.Span> spans;
        final int jdk;
        InitialSyntax(String text, List<SyntaxHighlightModel.Span> spans, int jdk) {
            this.text = text;
            this.spans = java.util.Collections.unmodifiableList(spans);
            this.jdk = jdk;
        }
    }
    private volatile InitialSyntax mLastInitialSyntax;
    private volatile InitialSyntax mLastLexicalSyntax;

    @Override
    public void analyzeLexicalSyntax(String text, List<SyntaxHighlightModel.Span> sink) {
        Analysis complete = cachedAnalysis(text);
        if (complete != null) {
            sink.addAll(complete.syntax);
            return;
        }
        sink.addAll(lexicalSyntax(text));
    }

    @Override
    public void analyzeInitialSyntax(String text, List<SyntaxHighlightModel.Span> sink) {
        Analysis complete = cachedAnalysis(text);
        if (complete != null) {
            sink.addAll(complete.syntax);
            return;
        }
        sink.addAll(initialSyntax(text));
    }

    private List<SyntaxHighlightModel.Span> initialSyntax(String text) {
        InitialSyntax cached = mLastInitialSyntax;
        if (cached != null && text != null && text.equals(cached.text)
                && cached.jdk == EcjOptions.projectJdk()) return cached.spans;
        final int jdk = EcjOptions.projectJdk();
        List<SyntaxHighlightModel.Span> syntax = new java.util.ArrayList<>(lexicalSyntax(text));
        for (EcjSemanticHighlighter.Span span : EcjInitialHighlighter.collect(text)) {
            EditorSyntaxStyle.Kind kind = semanticKind(span.kind);
            if (kind != null) syntax.add(new SyntaxHighlightModel.Span(
                    span.start, span.end, kind, span.styleFlags, 0));
        }
        InitialSyntax snapshot = new InitialSyntax(text, syntax, jdk);
        mLastInitialSyntax = snapshot;
        return snapshot.spans;
    }

    private List<SyntaxHighlightModel.Span> lexicalSyntax(String text) {
        InitialSyntax cached = mLastLexicalSyntax;
        if (cached != null && text != null && text.equals(cached.text)) return cached.spans;
        List<SyntaxHighlightModel.Span> syntax = new java.util.ArrayList<>();
        for (JavaSyntaxOverlay.Span span : JavaSyntaxOverlay.collectInitial(text)) {
            EditorSyntaxStyle.Kind kind = EditorSyntaxStyle.Kind.valueOf(span.kind.name());
            // 所有注释属性保持不变。
            // Keep all comment attributes unchanged.
            if (kind == EditorSyntaxStyle.Kind.STRING || kind == EditorSyntaxStyle.Kind.CHAR
                    || kind == EditorSyntaxStyle.Kind.VALID_ESCAPE
                    || kind == EditorSyntaxStyle.Kind.INVALID_ESCAPE
                    || kind == EditorSyntaxStyle.Kind.ANNOTATION || kind == EditorSyntaxStyle.Kind.METHOD_CALL)
                syntax.add(new SyntaxHighlightModel.Span(span.start, span.end, kind, 0,
                        kind == EditorSyntaxStyle.Kind.METHOD_CALL ? -1
                                : kind == EditorSyntaxStyle.Kind.ANNOTATION ? 0 : 2));
        }
        syntax.addAll(JavaDeclarationHighlighter.collect(text));
        InitialSyntax snapshot = new InitialSyntax(text, syntax, 0);
        mLastLexicalSyntax = snapshot;
        return snapshot.spans;
    }

    @Override
    public void analyze(String text, List<CodeEditorView.Decoration> sink) {
        analyzeWithSyntax(text, sink, null);
    }

    @Override
    public void analyzeWithSyntax(String text, List<CodeEditorView.Decoration> sink,
            List<SyntaxHighlightModel.Span> syntaxSink) {
        analyzeWithSyntaxCancelable(text, sink, syntaxSink, null);
    }

    @Override
    public void analyzeCancelable(String text, List<CodeEditorView.Decoration> sink,
            LatestAnalysisWorker.Cancel cancelled) {
        analyzeWithSyntaxCancelable(text, sink, null, cancelled);
    }

    @Override
    public void analyzeWithSyntaxCancelable(String text, List<CodeEditorView.Decoration> sink,
            List<SyntaxHighlightModel.Span> syntaxSink, final LatestAnalysisWorker.Cancel cancelled) {
        checkCancelled(cancelled);
        final long warningsRevision = EcjOptions.warningsRevision();
        final ProjectSourceModel.Snapshot snapshot = projectSnapshot(text);
        final String environment = environmentKey(snapshot);
        checkWarningsRevision(warningsRevision);
        Analysis cached = cachedAnalysis(text, environment);
        if (cached != null) {
            checkCancelled(cancelled);
            checkWarningsRevision(warningsRevision);
            emit(text, cached.entries, sink);
            if (syntaxSink != null) syntaxSink.addAll(cached.syntax);
            return;
        }
        java.util.List<EcjDiagnosticsCore.Entry> entries =
                new java.util.ArrayList<EcjDiagnosticsCore.Entry>();
        List<SyntaxHighlightModel.Span> syntax =
                new java.util.ArrayList<SyntaxHighlightModel.Span>(initialSyntax(text));
        JavaImportCleanup.Plan imports = null;
        EcjMethodUsages.Seed methodUsages = null;
        checkCancelled(cancelled);
        try {
            // 唯一的诊断来源是 ECJ（现成的完整编译器）。自研语义层已移出产物（lab/），只作主机对照。
            // ECJ, a complete compiler, is the only diagnostic source. The own semantic layer is out
            // of the artifact (lab/) and serves as a host-side reference only.
            if (mClasspathRoots != null) {
                EcjResolveCore.Result r = EcjResolveCore.resolve(text, mClasspathRoots,
                        mFilePath, snapshot, new EcjCompletionCore.Cancel() {
                            @Override public boolean isCancelled() {
                                return isCancelledRequest(cancelled)
                                        || EcjOptions.warningsRevision() != warningsRevision;
                            }
                        }, true);
                checkCancelled(cancelled);
                checkWarningsRevision(warningsRevision);
                if (r == null || r.compilationResult == null) {
                    throw new IllegalStateException("Java binding did not complete");
                } else {
                    imports = JavaImportCleanup.fromResolved(text, r);
                    methodUsages = EcjMethodUsages.fromResolved(mFilePath, text, r,
                            new EcjCompletionCore.Cancel() {
                                @Override public boolean isCancelled() { return isCancelledRequest(cancelled); }
                            });
                    for (EcjSemanticHighlighter.Span span : EcjSemanticHighlighter.collect(r, text)) {
                        EditorSyntaxStyle.Kind kind = semanticKind(span.kind);
                        if (kind != null) syntax.add(new SyntaxHighlightModel.Span(
                                span.start, span.end, kind, span.styleFlags, 1));
                    }
                    for (JavaImportCleanup.Range range : imports.unusedRanges)
                        syntax.add(new SyntaxHighlightModel.Span(range.start, range.end,
                                EditorSyntaxStyle.Kind.UNUSED_IMPORT, 0, 10));
                    // 显示出口的两层加工（真值通道保持 ECJ 原样，供对拍与断言）：
                    // ① 恢复级联抑制：ECJ 出错后“虚拟插入/删除”的回声不显示（一处一条）；
                    // ② 笼统消息细化：`misplaced construct(s)` 换成同区间里真正的错。
                    // Two passes shape the display output (the ground-truth channel stays as ECJ
                    // produces it, for cross-checks and assertions):
                    // 1. Cascade suppression: the echo of the "virtual insert/delete" after an ECJ
                    // error is hidden, once per site;
                    // 2. Vague-message refinement: `misplaced construct(s)` becomes the real error in
                    // the same range.
                    entries.addAll(EcjCascadeFilter.suppress(
                            EcjResolveCore.syntaxProblems(r.compilationResult, text), text));
                    entries.addAll(EcjCascadeFilter.suppress(
                            EcjResolveCore.diagnosticProblems(r, text), text));
                    if (EcjMessageRefine.needsOwnSyntax(entries)) {
                        java.util.List<EcjDiagnosticsCore.Entry> ownSyntax =
                                new java.util.ArrayList<EcjDiagnosticsCore.Entry>();
                        ownSyntax.addAll(JavaLexer.problems(text));
                        ownSyntax.addAll(JavaParser.problems(text));
                        entries = EcjMessageRefine.refine(entries, ownSyntax);
                    }
                }
            } else {
                entries.addAll(EcjDiagnosticsCore.analyze(text));
            }
        } catch (Throwable t) {
            checkCancelled(cancelled);
            checkWarningsRevision(warningsRevision);
            if (t instanceof CancellationException) throw (CancellationException) t;
            trace("EX " + t.toString());
            // 绑定阶段失败时，不能把保留的完整样式快照换成只有声明的快照，
            // 也不能把空列表当作成功的检查缓存下来。
            // A failed binding pass must not replace a retained complete style snapshot
            // with only declarations, or cache an empty list as a successful check.
            throw new IllegalStateException("Java analysis failed", t);
        }
        checkCancelled(cancelled);
        checkWarningsRevision(warningsRevision);
        List<EcjDiagnosticsCore.Entry> finalEntries = dedupeExact(entries);
        cacheAnalysis(new Analysis(text, finalEntries, syntax, environment, imports, methodUsages), cancelled, warningsRevision);
        checkCancelled(cancelled);
        checkWarningsRevision(warningsRevision);
        emit(text, finalEntries, sink);
        if (syntaxSink != null) syntaxSink.addAll(syntax);
    }

    /**
     * 在诊断快照发布之后运行；不额外解析当前文件。
     * Runs after the diagnostic snapshot is published; no extra resolve of the active file.
     */
    @Override public List<com.jide.app.editor.MethodUsage> analyzeMethodUsagesCancelable(String text,
            final LatestAnalysisWorker.Cancel cancelled) {
        return analyzeMethodUsagesCancelable(text, cancelled, null);
    }

    /**
     * 进度属于当前请求；只有最终校验通过的结果进入缓存。
     * Progress belongs to this live request; only the final validated result enters the cache.
     */
    @Override public List<com.jide.app.editor.MethodUsage> analyzeMethodUsagesCancelable(final String text,
            final LatestAnalysisWorker.Cancel cancelled,
            final java.util.function.Consumer<List<com.jide.app.editor.MethodUsage>> progress) {
        checkCancelled(cancelled);
        final Analysis analysis = memberAnalysis(text);
        ProjectSourceModel.Snapshot snapshot = projectSnapshot(text);
        if (!analysis.environment.equals(environmentKey(snapshot)))
            throw new CancellationException("Method usage environment changed");
        List<com.jide.app.editor.MethodUsage> usages = analysis.methodUsageCounts;
        boolean computed = usages == null;
        if (computed) usages = java.util.Collections.unmodifiableList(
                new java.util.ArrayList<com.jide.app.editor.MethodUsage>(mMemberUsages.count(
                        analysis.methodUsages, text, mFilePath, mClasspathRoots, snapshot,
                        new EcjCompletionCore.Cancel() {
                            @Override public boolean isCancelled() { return isCancelledRequest(cancelled); }
                        }, progress == null ? null : new java.util.function.Consumer<List<com.jide.app.editor.MethodUsage>>() {
                            @Override public void accept(List<com.jide.app.editor.MethodUsage> partial) {
                                checkCancelled(cancelled);
                                if (!analysis.environment.equals(environmentKey(projectSnapshot(text))))
                                    throw new CancellationException("Method usage environment changed");
                                progress.accept(java.util.Collections.unmodifiableList(
                                        new java.util.ArrayList<com.jide.app.editor.MethodUsage>(partial)));
                                checkCancelled(cancelled);
                                if (!analysis.environment.equals(environmentKey(projectSnapshot(text))))
                                    throw new CancellationException("Method usage environment changed");
                            }
                        })));
        checkCancelled(cancelled);
        if (!analysis.environment.equals(environmentKey(projectSnapshot(text))))
            throw new CancellationException("Method usage environment changed");
        // 并发调用方可以各自独立算出同一份快照，不需要编译器锁。
        // Concurrent callers may compute the same snapshot independently, without a compiler lock.
        if (computed) analysis.methodUsageCounts = usages;
        return usages;
    }

    /**
     * 即使关闭可选的精确计数显示，存在性检查仍然生效。
     * Existence inspection stays active when the optional exact-count display is disabled.
     */
    @Override public List<com.jide.app.editor.MethodUsage> analyzeUnusedMembersCancelable(String text,
            final LatestAnalysisWorker.Cancel cancelled) {
        checkCancelled(cancelled);
        Analysis analysis = memberAnalysis(text);
        ProjectSourceModel.Snapshot snapshot = projectSnapshot(text);
        if (!analysis.environment.equals(environmentKey(snapshot)))
            throw new CancellationException("Unused member environment changed");
        List<com.jide.app.editor.MethodUsage> usages = analysis.unusedMembers;
        boolean computed = usages == null;
        if (computed) usages = java.util.Collections.unmodifiableList(
                new java.util.ArrayList<com.jide.app.editor.MethodUsage>(mMemberUsages.inspectUnused(
                        analysis.methodUsages, text, mFilePath, mClasspathRoots, snapshot,
                        new EcjCompletionCore.Cancel() {
                            @Override public boolean isCancelled() { return isCancelledRequest(cancelled); }
                        })));
        checkCancelled(cancelled);
        if (!analysis.environment.equals(environmentKey(projectSnapshot(text))))
            throw new CancellationException("Unused member environment changed");
        if (computed) analysis.unusedMembers = usages;
        return usages;
    }

    /**
     * 已分析过时，工具栏清理复用同一份源码与环境下的 import 检查结果。
     * Toolbar cleanup reuses the exact-source/environment import inspection when already analyzed.
     */
    public JavaImportCleanup.Plan planImportCleanup(String text, EcjCompletionCore.Cancel cancel) {
        if (Thread.currentThread().isInterrupted() || (cancel != null && cancel.isCancelled()))
            throw new CancellationException("Import cleanup cancelled");
        Analysis cached = cachedAnalysis(text);
        if (Thread.currentThread().isInterrupted() || (cancel != null && cancel.isCancelled()))
            throw new CancellationException("Import cleanup cancelled");
        if (cached != null && cached.imports != null) return cached.imports;
        return JavaImportCleanup.plan(text, mClasspathRoots, mFilePath, projectSnapshot(text), cancel);
    }

    private static boolean isCancelledRequest(LatestAnalysisWorker.Cancel cancelled) {
        return Thread.currentThread().isInterrupted()
                || (cancelled != null && cancelled.isCancelled());
    }

    private static void checkCancelled(LatestAnalysisWorker.Cancel cancelled) {
        if (isCancelledRequest(cancelled)) throw new CancellationException("Java analysis cancelled");
    }

    private static void checkWarningsRevision(long expected) {
        if (EcjOptions.warningsRevision() != expected) {
            throw new CancellationException("Java warning settings changed");
        }
    }

    private static EditorSyntaxStyle.Kind semanticKind(int kind) {
        switch (kind) {
            case EcjSemanticHighlighter.FIELD: return EditorSyntaxStyle.Kind.FIELD;
            case EcjSemanticHighlighter.STATIC_FIELD: return EditorSyntaxStyle.Kind.STATIC_FIELD;
            case EcjSemanticHighlighter.CONSTANT: return EditorSyntaxStyle.Kind.CONSTANT;
            case EcjSemanticHighlighter.LOCAL: return EditorSyntaxStyle.Kind.LOCAL;
            case EcjSemanticHighlighter.PARAMETER: return EditorSyntaxStyle.Kind.PARAMETER;
            case EcjSemanticHighlighter.METHOD_DECLARATION: return EditorSyntaxStyle.Kind.METHOD_DECLARATION;
            case EcjSemanticHighlighter.METHOD_CALL: return EditorSyntaxStyle.Kind.METHOD_CALL;
            case EcjSemanticHighlighter.STATIC_METHOD: return EditorSyntaxStyle.Kind.STATIC_METHOD;
            case EcjSemanticHighlighter.CONSTRUCTOR: return EditorSyntaxStyle.Kind.CONSTRUCTOR;
            case EcjSemanticHighlighter.CONSTRUCTOR_CALL: return EditorSyntaxStyle.Kind.CONSTRUCTOR_CALL;
            case EcjSemanticHighlighter.TYPE: return EditorSyntaxStyle.Kind.TYPE;
            case EcjSemanticHighlighter.TYPE_PARAMETER: return EditorSyntaxStyle.Kind.TYPE_PARAMETER;
            case EcjSemanticHighlighter.ANNOTATION: return EditorSyntaxStyle.Kind.ANNOTATION;
            case EcjSemanticHighlighter.ENUM_CONSTANT: return EditorSyntaxStyle.Kind.ENUM_CONSTANT;
            case EcjSemanticHighlighter.LABEL: return EditorSyntaxStyle.Kind.LABEL;
            default: return null;
        }
    }

    /**
     * 把条目落到装饰（波浪线）：行/列按 UTF-16 偏移换算，跨行诊断收束到起始行。
     * Turns entries into decorations (squiggles): line and column come from UTF-16 offsets, and a
     * multi-line diagnostic collapses onto its start line.
     */
    private void emit(String text, List<EcjDiagnosticsCore.Entry> entries,
            List<CodeEditorView.Decoration> sink) {
        int[] lineStarts = lineStarts(text);
        for (EcjDiagnosticsCore.Entry en : entries) {
            int[] a = lineCol(text, lineStarts, en.start);
            int[] b = lineCol(text, lineStarts, en.end);
            int endCol = (a[0] == b[0]) ? b[1] : Integer.MAX_VALUE;
            sink.add(new CodeEditorView.Decoration(a[0], a[1],
                    Math.max(a[1] + 1, endCol), CodeEditorView.DECO_SQUIGGLE,
                    en.warning ? WARNING_COLOR : mErrorColor, en.message,
                    en.warning ? CodeEditorView.Decoration.SEVERITY_WARNING
                            : CodeEditorView.Decoration.SEVERITY_ERROR));
        }
    }


    /**
     * 同（起点、终点、消息）只留一条：ECJ 对某些词法问题会重复上报同一条。
     * Keeps one entry per (start, end, message): ECJ reports the same lexical problem repeatedly.
     */
    private static List<EcjDiagnosticsCore.Entry> dedupeExact(List<EcjDiagnosticsCore.Entry> in) {
        java.util.Set<String> seen = new java.util.HashSet<String>();
        List<EcjDiagnosticsCore.Entry> out = new java.util.ArrayList<EcjDiagnosticsCore.Entry>();
        for (EcjDiagnosticsCore.Entry e : in) {
            if (seen.add(e.start + ":" + e.end + ":" + e.warning + ":"
                    + e.problemId + ":" + e.message)) out.add(e);
        }
        return out;
    }


    /**
     * 诊断落盘（Download/jide-diag.txt），便于在没有 logcat 时排查。
     * Writes diagnostics to Download/jide-diag.txt so they can be inspected without logcat.
     */
    private static void trace(String msg) {
        try {
            java.io.File f = new java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS),
                    "jide-diag.txt");
            java.io.FileWriter fw = new java.io.FileWriter(f, true);
            fw.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                    .format(new java.util.Date()) + " | " + msg + "\n");
            fw.close();
        } catch (Throwable ignore) { }
    }

    /**
     * 绝对偏移到 [行, 行内列]（UTF-16）。
     * Maps absolute offsets to [line, column] pairs in UTF-16 units.
     */
    private static int[] lineStarts(String text) {
        int count = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        int[] starts = new int[count];
        for (int i = 0, line = 1; i < text.length(); i++)
            if (text.charAt(i) == '\n') starts[line++] = i + 1;
        return starts;
    }

    private static int[] lineCol(String text, int[] starts, int offset) {
        int o = Math.max(0, Math.min(offset, text.length()));
        int line = java.util.Arrays.binarySearch(starts, o);
        if (line < 0) line = -line - 2;
        return new int[] { line, o - starts[line] };
    }
}
