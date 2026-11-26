package com.jide.app.lang.ecj;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.IErrorHandlingPolicy;
import org.eclipse.jdt.internal.compiler.IProblemFactory;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.parser.Parser;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import com.jide.app.lang.JavaLexer;

public final class EcjDiagnosticsCore {

    public static final class Entry {
        public final int start;
        public final int end;
        public final String message;
        public final boolean warning;
        public final boolean suspiciousComment;
        /**
         * ECJ 的稳定问题标识；自研消息或旧调用为 0。
         * Stable ECJ problem identifier; 0 for messages produced here or for legacy callers.
         */
        public final int problemId;
        public Entry(int start, int end, String message) {
            this(start, end, message, false, false);
        }
        public Entry(int start, int end, String message, boolean warning) {
            this(start, end, message, warning, false);
        }
        public Entry(int start, int end, String message, boolean warning,
                boolean suspiciousComment) {
            this(start, end, message, warning, suspiciousComment, 0);
        }
        public Entry(int start, int end, String message, boolean warning,
                boolean suspiciousComment, int problemId) {
            this.start = start;
            this.end = end;
            this.message = message;
            this.warning = warning;
            this.suspiciousComment = suspiciousComment;
            this.problemId = problemId;
        }
    }

    /**
     * 语法/词法类问题的判据：ECJ 的问题类别 {@code CAT_SYNTAX}（值 20），覆盖整部语法。
     * 不用 ID 白名单: 它会漏掉 `Invalid hex literal number` 等词法问题, 每遇到一种新写法都要再补一条(逐条试错)。
     * 类别由 ECJ 在报告问题时按语法/词法节点统一给出，因此“显示全部语法问题”是结构上成立的。
     * Criterion for syntax/lexical problems: ECJ's problem category {@code CAT_SYNTAX} (value 20), which
     * covers the entire grammar.
     * An ID whitelist is deliberately no longer maintained (it misses lexical problems such as
     * `Invalid hex literal number`, and every new spelling would need one more entry, a "trial-and-error"
     * anti-pattern);
     * ECJ assigns the category uniformly per syntax/lexical node when reporting, so showing every syntax
     * problem is structurally sound.
     */
    public static boolean isSyntax(CategorizedProblem p) {
        return p != null && p.getCategoryID() == CategorizedProblem.CAT_SYNTAX;
    }


    private static final class ParseCtx {
        final CompilationResult result;
        final CompilationUnitDeclaration unit;
        ParseCtx(CompilationResult result, CompilationUnitDeclaration unit) {
            this.result = result;
            this.unit = unit;
        }
    }

    /**
     * 解析单文件（只解析不编译），失败返回 null。
     * Parse a single file (parse only, never compile); return null on failure.
     */
    public static CompilationUnitDeclaration parseAst(String source) {
        ParseCtx ctx = parse(source);
        return ctx == null ? null : ctx.unit;
    }

    private static ParseCtx parse(final String source) {
        ICompilationUnit unit = new ICompilationUnit() {
            @Override
            public char[] getFileName() { return mainTypeFileName(source); }
            @Override
            public char[] getContents() { return source.toCharArray(); }
            @Override
            public char[] getMainTypeName() { return mainTypeName(source); }
            @Override
            public char[][] getPackageName() { return null; }
            @Override
            public boolean ignoreOptionalProblems() { return false; }
        };
        IErrorHandlingPolicy policy = DefaultErrorHandlingPolicies.proceedWithAllProblems();
        IProblemFactory factory = new DefaultProblemFactory(Locale.getDefault());
        CompilerOptions options = EcjOptions.create();
        ProblemReporter reporter = new ProblemReporter(policy, options, factory);
        Parser parser = new Parser(reporter, true);
        CompilationResult result = new CompilationResult(unit, 0, 0, 0);
        try {
            CompilationUnitDeclaration decl = parser.parse(unit, result);
            if (decl != null) {
                // 首次 parse 为 diet 模式（方法体不解析），需补解析才能拿到语句级 AST。
                // The first parse runs in diet mode (method bodies are skipped);
                // parse the bodies as well to get a statement-level AST.
                parser.getMethodBodies(decl);
                // 只解析不绑定：遇到参数化类型（如 List<String>）ECJ 会在内部标记
                // ignoreFurtherInvestigation，而 ASTNode.traverse 见到该标志会跳过整棵树；
                // 编辑器需要完整结构，故统一在此清零 —— 只影响遍历，不改任何解析结论。
                // Parse without binding: on a parameterized type (such as List<String>) ECJ marks
                // ignoreFurtherInvestigation internally, and ASTNode.traverse then skips the whole
                // tree when it sees that flag. The editor needs the complete structure, so it is cleared
                // here uniformly: this affects traversal only and changes no parse conclusion.
                decl.ignoreFurtherInvestigation = false;
            }
            return new ParseCtx(result, decl);
        } catch (Throwable t) {
            return null;
        }
    }

    // 注释和字面量层的判定统一交给 JavaLexer（整文件、结构化），这里不写启发式。
    // 按“注释正文里出现 { } ; 就报疑似吞掉代码”去判会必然误报: javadoc 里贴代码示例是极常见写法。
    // 未闭合注释本身由词法器按“开注释符 → 文件末尾”结构化报出，与 ECJ 的 Unexpected end of comment 同区间。
    // Judging the comment and literal layers is delegated to JavaLexer (whole file, structural); no
    // heuristics are written here. (Reporting "suspected swallowed code" when { } ; appear in a comment
    // body would necessarily misfire, because pasting code examples in javadoc is extremely common.)
    // An unterminated comment is reported structurally by the lexer as "opening marker to end of file",
    // in the same range as ECJ's Unexpected end of comment.

    /**
     * 编译单元的文件名与主类型名：ECJ 要求“公开类型的名字与文件名一致”，否则每个文件都会多报一条
     * `The public type X must be defined in its own file`。
     * 这里按源码里第一个类型声明取名 —— 与 javac/IDEA 的“文件名 = 公开类型名”约定一致，
     * 从源头消除该噪声（而不是过滤它）。
     * The compilation unit's file name and main type name: ECJ requires a public type's name to match the
     * file name, or every file reports one extra `The public type X must be defined in its own file`: the
     * file name must match the public type, or this problem misfires. The name is taken from the first type
     * declaration in the source, matching the javac/IDEA "file name = public type name" convention, which
     * removes that noise at its source instead of filtering it.
     */
    public static char[] mainTypeName(String source) {
        String n = mainTypeOf(source);
        return (n == null) ? new char[0] : n.toCharArray();
    }

    public static char[] mainTypeFileName(String source) {
        String n = mainTypeOf(source);
        return ((n == null ? "Editor" : n) + ".java").toCharArray();
    }

    /**
     * 第一个类型声明的名字（跳过 package/import/注解/修饰符/注释/字符串）。
     * Name of the first type declaration (skipping package/import/annotations/modifiers/comments/strings).
     */
    public static String mainTypeOf(String source) {
        if (source == null) return null;
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int e = source.indexOf("*/", i + 2);
                i = (e < 0) ? n : e + 2;
                continue;
            }
            if (c == '"' || c == '\'') {
                char q = c;
                i++;
                while (i < n && source.charAt(i) != q) {
                    if (source.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int st = i;
                while (i < n && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                String w = source.substring(st, i);
                if ("class".equals(w) || "interface".equals(w) || "enum".equals(w)) {
                    // `@interface Ann` 也是类型声明（前置的 `@` 不影响取名）。
                    // `@interface Ann` is a type declaration too; a leading `@` does not change the name.
                    int j = i;
                    while (j < n && Character.isWhitespace(source.charAt(j))) j++;
                    int k = j;
                    while (k < n && Character.isJavaIdentifierPart(source.charAt(k))) k++;
                    return (k > j) ? source.substring(j, k) : null;
                }
                continue;
            }
            i++;
        }
        return null;
    }

    public static List<Entry> analyze(final String source) {
        final List<Entry> out = new ArrayList<Entry>();
        ParseCtx ctx = parse(source);
        if (ctx == null) return out;
        CompilationResult result = ctx.result;
        CategorizedProblem[] problems = result.getAllProblems();
        if (problems != null) {
            for (CategorizedProblem p : problems) {
                if (isSyntax(p)) {
                    int s = Math.max(0, p.getSourceStart());
                    int e = Math.min(source.length(), p.getSourceEnd() + 1);
                    if (e <= s) e = Math.min(source.length(), s + 1);
                    out.add(new Entry(s, e, p.getMessage(), p.isWarning(), false, p.getID()));
                }
            }
        }
        return out;
    }
}
