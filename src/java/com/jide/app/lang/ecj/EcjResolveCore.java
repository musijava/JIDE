package com.jide.app.lang.ecj;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.IErrorHandlingPolicy;
import org.eclipse.jdt.internal.compiler.IProblemFactory;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.core.compiler.CompilationProgress;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectSourceModel;

public final class EcjResolveCore {

    public static final class Result {
        public final CompilationUnitDeclaration unit;
        public final CompilationResult compilationResult;
        /**
         * 现在没有地方用到，留着是为了不改公开签名。
         * Currently unused; it is kept so that the public signature does not change.
         */
        public final List<int[]> degradedParamUses;
        /**
         * 本次解析涉及的当前文件与工程源码类型；ECJ 清理 scope 后仍保留声明顺序。
         * Current-file and project source types involved in this resolve; the declaration order
         * survives ECJ scope cleanup.
         */
        public final Map<String, TypeDeclaration> sourceTypes;
        /**
         * 有真实文件身份时，保留公开类与文件名不匹配的错误。
         * With a real file identity, the public-class/filename mismatch error is kept.
         */
        public final boolean realFileName;
        Result(CompilationUnitDeclaration unit, CompilationResult compilationResult,
                List<int[]> degradedParamUses, Map<String, TypeDeclaration> sourceTypes) {
            this(unit, compilationResult, degradedParamUses, sourceTypes, false);
        }
        Result(CompilationUnitDeclaration unit, CompilationResult compilationResult,
                List<int[]> degradedParamUses, Map<String, TypeDeclaration> sourceTypes,
                boolean realFileName) {
            this.unit = unit;
            this.compilationResult = compilationResult;
            this.degradedParamUses = degradedParamUses;
            this.sourceTypes = sourceTypes;
            this.realFileName = realFileName;
        }
    }

    /**
     * 诊断显示策略(黑名单制, 同 IDEA 按类别完整展示):
     * resolve 产生的全部 ERROR 级问题都显示(新错误类别自动出现, 不会漏网),
     * 仅排除两类: 语法类(由语法诊断单独处理)与对缓冲区编辑器无意义的噪音
     * (如"public 类型必须与文件名一致"——编辑器里没有真实文件名)。
     * Diagnostic display policy, a blocklist that shows every category as IDEA does: all ERROR
     * problems from resolve are shown, so a new error category appears automatically, and only two
     * groups are excluded, syntax problems handled by the syntax diagnostics and noise that means
     * nothing to a buffer editor such as "public type must match the file name", since the editor
     * has no real file name.
     */
    private static final int[] NOISE_IDS = {
            // 16777541 public 类型与文件名不匹配
            // 16777541: the public type does not match the file name.
            IProblem.PublicClassMustMatchFileName,
    };

    public static boolean isShowableSemantic(CategorizedProblem p) {
        return isShowableSemantic(p, false, false);
    }

    public static boolean isShowableWarning(CategorizedProblem p) {
        if (p == null || !p.isWarning()) return false;
        int category = p.getCategoryID();
        return category == CategorizedProblem.CAT_DEPRECATION
                || category == CategorizedProblem.CAT_UNCHECKED_RAW;
    }

    private static boolean isShowableSemantic(CategorizedProblem p, boolean realFileName,
            boolean includeWarnings) {
        if (p == null || (!p.isError() && !(includeWarnings && isShowableWarning(p)))) return false;
        int id = p.getID();
        // 语法类走 syntaxProblems 通道
        // Syntax problems travel through the syntaxProblems channel.
        if (EcjDiagnosticsCore.isSyntax(p)) return false;
        for (int nid : NOISE_IDS) {
            if (nid == id && !realFileName) return false;
        }
        return true;
    }

    /**
     * 解析 + 类型绑定(单根类路径); 类路径缺失/失败返回 null
     * Parse and bind types with a single classpath root; return null when the classpath is
     * missing or fails.
     */
    public static Result resolve(String source, String classpathJar) {
        return resolve(source, classpathJar == null ? null : new String[] { classpathJar });
    }

    /**
     * 解析 + 类型绑定(工程级多根类路径: jar / class 目录, 按顺序); 缺失/失败返回 null
     * Parse and bind types with the project's multiple classpath roots, jar and class directories
     * in order; return null when they are missing or fail.
     */
    public static Result resolve(String source, String[] classpathRoots) {
        return resolve(source, classpathRoots, EcjCompletionCore.Cancel.NEVER);
    }

    /**
     * 解析 + 类型绑定的可取消重载。ECJ 的解析阶段可能远长于文件扫描，
     * 因此仅在线程外层检查 Future.cancel 并不能及时停止；将同一取消令牌
     * 接入 ECJ 的 CompilationProgress，使编译器在每个工作片段主动退出。
     * Cancellable overload of parse and bind. ECJ's parse phase can take far longer than the file
     * scan, so checking Future.cancel outside the thread stops it too late; the same cancellation
     * token is fed into ECJ's CompilationProgress, so the compiler exits on each work slice.
     */
    public static Result resolve(String source, String[] classpathRoots,
            EcjCompletionCore.Cancel cancel) {
        return resolve(source, classpathRoots, null, null, cancel);
    }

    /**
     * 分析统一项目快照；overlay 每次独立，不能污染共享的磁盘类路径。
     * Analyze a unified project snapshot; each overlay is independent and must not pollute the
     * shared on-disk classpath.
     */
    public static Result resolve(String source, String[] classpathRoots, String filePath,
            ProjectSourceModel.Snapshot snapshot, EcjCompletionCore.Cancel cancel) {
        return resolve(source, classpathRoots, filePath, snapshot, cancel, false);
    }

    /**
     * 包含内部未使用 import 检查，但不开启面向用户的警告。
     * Include internal unused-import inspection without enabling user-facing warnings.
     */
    public static Result resolve(String source, String[] classpathRoots, String filePath,
            ProjectSourceModel.Snapshot snapshot, EcjCompletionCore.Cancel cancel,
            boolean inspectUnusedImports) {
        if (cancel == null) cancel = EcjCompletionCore.Cancel.NEVER;
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return null;
        INameEnvironment env = snapshot == null ? ProjectClasspath.open(classpathRoots)
                : ProjectClasspath.open(classpathRoots, snapshot);
        if (env == null || cancel.isCancelled() || Thread.currentThread().isInterrupted()) return null;
        try {
            return resolveWith(source, env, filePath, cancel, inspectUnusedImports);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Result resolveWith(final String source, INameEnvironment env, final String filePath,
            final EcjCompletionCore.Cancel cancel, boolean inspectUnusedImports) {
        final boolean realFileName = filePath != null && filePath.length() > 0;
        final String fileName = realFileName ? new java.io.File(filePath).getName() : null;
        final char[] mainType = realFileName
                ? (fileName.endsWith(".java") ? fileName.substring(0, fileName.length() - 5)
                        : fileName).toCharArray()
                : EcjDiagnosticsCore.mainTypeName(source);
        ICompilationUnit icu = new ICompilationUnit() {
            @Override
            public char[] getFileName() { return realFileName ? filePath.toCharArray()
                    : EcjDiagnosticsCore.mainTypeFileName(source); }
            @Override
            public char[] getContents() { return source.toCharArray(); }
            @Override
            public char[] getMainTypeName() { return mainType; }
            @Override
            public char[][] getPackageName() { return null; }
            @Override
            public boolean ignoreOptionalProblems() { return false; }
        };
        CompilerOptions options = EcjOptions.create(inspectUnusedImports);
        options.generateClassFiles = false;        // 只解析+绑定, 不生成字节码 / Parse and bind; no bytecode.
        IErrorHandlingPolicy policy = DefaultErrorHandlingPolicies.proceedWithAllProblems();
        IProblemFactory factory = new DefaultProblemFactory(Locale.US);
        final CompilationResult[] holdResult = new CompilationResult[1];
        final CompilationUnitDeclaration[] holdUnit = new CompilationUnitDeclaration[1];
        final Map<String, TypeDeclaration> sourceTypes = new HashMap<String, TypeDeclaration>();
        ICompilerRequestor req = new ICompilerRequestor() {
            @Override
            public void acceptResult(CompilationResult r) {
                // 类路径里带源码根时, 被引用的兄弟源文件会作为额外编译单元一起解析 ——
                // 这里只要当前文件的结果(按编译单元身份认, 不按文件名: 同名文件可能多个包都有)
                // When the classpath contains source roots, referenced sibling source files are
                // parsed as extra compilation units.
                // Only the current file's result is kept here, identified by compilation unit
                // rather than by file name, since one name can exist in several packages.
                if (r != null && r.compilationUnit == icu) holdResult[0] = r;
            }
        };
        CompilationProgress progress = new CompilationProgress() {
            @Override public void begin(int remainingWork) { }
            @Override public void done() { }
            @Override public boolean isCanceled() {
                return cancel.isCancelled() || Thread.currentThread().isInterrupted();
            }
            @Override public void setTaskName(String name) { }
            @Override public void worked(int workIncrement, int remainingWork) { }
        };
        Compiler compiler = new Compiler(env, policy, options, req, factory,
                null, progress) {
            @Override
            public void reset() {
                if (holdUnit[0] == null || cancel.isCancelled() || Thread.currentThread().isInterrupted()) {
                    super.reset();
                    return;
                }
                // 返回的 AST 仍依赖此 environment 做惰性的泛型方法绑定。
                // 把其 TypeSystem 重置为 256 项会让已有的 TypeBinding id 失效。
                // environment 因此随 AST 一起保留；其余清理照搬本仓库 ECJ 的
                // Compiler.reset()。processCompiledUnits 已清理过每个源文件。
                // The returned AST still uses this environment for lazy generic-method binding.
                // Resetting its TypeSystem to 256 entries leaves existing TypeBinding ids stale.
                // Keep the environment with the AST; mirror the remaining cleanup in our ECJ's
                // Compiler.reset(). processCompiledUnits has already cleaned up each source unit.
                parser.scanner.source = null;
                unitsToProcess = null;
                if (DebugRequestor != null) DebugRequestor.reset();
                problemReporter.reset();
            }

            @Override
            public void process(CompilationUnitDeclaration u, int i) {
                // 内部完成 resolve, 绑定写回同一 AST 对象
                // The resolve happens inside and bindings are written back to the same AST.
                super.process(u, i);
                if (u != null) collectSourceTypes(u.types, sourceTypes);
                if (u != null && u.compilationResult != null
                        && u.compilationResult.compilationUnit == icu) {
                    // 同理: 只留当前文件的 AST(补全/期望类型都基于它)
                    // Likewise keep only the current file's AST, since completion and expected
                    // types are based on it.
                    holdUnit[0] = u;
                }
            }
        };
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return null;
        compiler.compile(new ICompilationUnit[] { icu });
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) return null;
        if (holdUnit[0] != null) {
            // ECJ 在恢复/间接引用失败时会把整单元标记为 ignoreFurtherInvestigation,
            // 而 ASTNode.traverse 见到该标志会跳过整棵子树(补全/期望类型/qualifier 全失效)。
            // 编辑器需要完整结构, 故解析完成后清零(只影响遍历与后续报错, 不改绑定结果)。
            // ECJ marks a whole unit ignoreFurtherInvestigation after recovery or a failed indirect
            // reference, and ASTNode.traverse skips the entire subtree when it sees that flag,
            // which disables completion, expected types and qualifiers.
            // The editor needs the complete structure, so the flag is cleared after parsing; this
            // affects traversal and later reports only, never the bindings.
            holdUnit[0].ignoreFurtherInvestigation = false;
        }
        List<int[]> degraded = new ArrayList<int[]>();
        return new Result(holdUnit[0], holdResult[0], degraded, sourceTypes, realFileName);
    }

    private static void collectSourceTypes(TypeDeclaration[] types,
            Map<String, TypeDeclaration> out) {
        if (types == null) return;
        for (TypeDeclaration td : types) {
            if (td == null) continue;
            try {
                if (td.binding != null && td.binding.constantPoolName() != null) {
                    out.put(new String(td.binding.constantPoolName()).replace('/', '.'), td);
                }
            // 残缺源码里的问题绑定不影响整次 resolve
            // A bad binding in incomplete source does not affect the whole resolve.
            } catch (Throwable ignore) { }
            collectSourceTypes(td.memberTypes, out);
        }
    }

    /**
     * 语义诊断(绝对偏移 + 消息)，与语法诊断互补；保留 ECJ 的真实类型错误。
     * Semantic diagnostics as absolute offset plus message, complementing the syntax diagnostics;
     * real ECJ type errors are preserved.
     */
    public static List<EcjDiagnosticsCore.Entry> semanticProblems(Result res, String source) {
        return semanticProblems(res, source, false);
    }

    /**
     * 编辑器显示错误与重要警告；纠错等旧语义入口继续只处理错误。
     * The editor shows errors and important warnings; legacy semantic entry points such as
     * correction keep processing errors only.
     */
    public static List<EcjDiagnosticsCore.Entry> diagnosticProblems(Result res, String source) {
        return semanticProblems(res, source, true);
    }

    private static List<EcjDiagnosticsCore.Entry> semanticProblems(Result res, String source,
            boolean includeWarnings) {
        return semanticProblems(res == null ? null : res.compilationResult, source,
                res != null && res.realFileName, includeWarnings);
    }

    public static List<EcjDiagnosticsCore.Entry> semanticProblems(
            CompilationResult r, String source) {
        return semanticProblems(r, source, false, false);
    }

    private static List<EcjDiagnosticsCore.Entry> semanticProblems(
            CompilationResult r, String source, boolean realFileName, boolean includeWarnings) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        if (r == null) return out;
        CategorizedProblem[] ps = r.getAllProblems();
        if (ps == null) return out;
        for (CategorizedProblem p : ps) {
            if (!isShowableSemantic(p, realFileName, includeWarnings)) continue;
            int s = Math.max(0, p.getSourceStart());
            int e = Math.min(source.length(), p.getSourceEnd() + 1);
            if (e <= s) e = Math.min(source.length(), s + 1);
            out.add(new EcjDiagnosticsCore.Entry(s, e, p.getMessage(), p.isWarning(), false, p.getID()));
        }
        return out;
    }

    /**
     * 语法诊断(与 EcjDiagnosticsCore.analyze 同白名单, 供共用一次 resolve)
     * Syntax diagnostics with the same whitelist as EcjDiagnosticsCore.analyze, so one resolve can
     * be shared.
     */
    public static List<EcjDiagnosticsCore.Entry> syntaxProblems(
            CompilationResult r, String source) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        if (r == null) return out;
        CategorizedProblem[] ps = r.getAllProblems();
        if (ps == null) return out;
        for (CategorizedProblem p : ps) {
            if (!EcjDiagnosticsCore.isSyntax(p)) continue;
            int s = Math.max(0, p.getSourceStart());
            int e = Math.min(source.length(), p.getSourceEnd() + 1);
            if (e <= s) e = Math.min(source.length(), s + 1);
            out.add(new EcjDiagnosticsCore.Entry(s, e, p.getMessage(), p.isWarning(), false, p.getID()));
        }
        return out;
    }
}
