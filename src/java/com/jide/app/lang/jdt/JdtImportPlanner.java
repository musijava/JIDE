package com.jide.app.lang.jdt;

import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.quickfix.JavaQuickFix;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jdt.core.CompletionProposal;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.IModule;
import org.eclipse.jdt.internal.compiler.env.IModuleAwareNameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.parser.Parser;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

public final class JdtImportPlanner {
    public static final class Plan {
        public final String completion, importText, signature;
        public final int importOffset;
        private Plan(String completion, int importOffset, String importText, String signature) {
            this.completion = completion;
            this.importOffset = importOffset;
            this.importText = importText;
            this.signature = signature;
        }
    }

    private final JdtSearchIndex index;
    private final String filePath;
    private final Map<String, String> options;

    public JdtImportPlanner(JdtSearchIndex index, String filePath, Map<String, String> options) {
        if (index == null || filePath == null || options == null) throw new NullPointerException();
        this.index = index;
        this.filePath = filePath;
        this.options = new HashMap<String, String>(options);
    }

    /**
     * 此布局方案是临时的：调用者必须先合并所有原始范围的编辑，
     * 并在应用前调用 resolves。null 表示保留官方文本。
     * This layout proposal is provisional: callers must merge all original-range
     * edits and call resolves before applying it. Null preserves official text.
     */
    public Plan plan(String source, JdtCompletionAdapter.Proposal type) {
        if (source == null || type == null || type.kind != CompletionProposal.TYPE_REF
                || type.signature == null || type.completion == null
                || type.replaceStart < 0 || type.replaceEnd < type.replaceStart
                || type.replaceEnd > source.length() || !unqualified(source, type.replaceStart, type.replaceEnd))
            return null;
        try {
            String signature = Signature.getTypeErasure(type.signature);
            String qualified = Signature.toString(signature).replace('$', '.');
            int dot = qualified.lastIndexOf('.');
            if (dot <= 0 || !type.completion.equals(qualified)) return null;
            String simple = qualified.substring(dot + 1);
            if (!identifier(simple)) return null;
            CompilationUnitDeclaration unit = parse(source);
            if (unit == null) return null;
            String qualifier = qualified.substring(0, dot);
            boolean inScope = false;
            if (unit.imports != null) for (ImportReference imp : unit.imports) {
                String name = dotted(imp.tokens);
                boolean wildcard = (imp.bits & ASTNode.OnDemand) != 0;
                if (!wildcard && simple.equals(last(imp.tokens)) && !qualified.equals(name)) return null;
                if (!imp.isStatic() && ((!wildcard && qualified.equals(name))
                        || (wildcard && qualifier.equals(name)))) inScope = true;
            }
            // 包导入或 java.lang 只会使顶层类型可见。
            // Only top-level types are made visible by a package or java.lang.
            String pkg = type.declarationSignature == null ? "" : type.declarationSignature;
            if (qualifier.equals(pkg) && ("java.lang".equals(pkg)
                    || pkg.equals(unit.currentPackage == null ? "" : dotted(unit.currentPackage.tokens)))) inScope = true;
            if (inScope) return new Plan(simple, 0, "", signature);
            // 新增的单类型导入也可能改变较早的 java.lang、通配符、
            // 同包或未解析的引用。应保守地保留这些引用，
            // 而不是在 UI 操作中重新绑定整个文件。
            // A new single import can also change an older java.lang, wildcard,
            // same-package or unresolved occurrence. Preserve those references
            // conservatively instead of rebinding the whole file on a UI action.
            if (hasExistingName(source, simple, type.replaceStart, type.replaceEnd)) return null;
            JavaQuickFix.ImportEdit edit = JavaQuickFix.importEdit(source, qualified, type.replaceStart);
            return edit == null ? null : new Plan(simple, edit.offset, edit.text, signature);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * 用精确的官方类型签名校验所选的简短引用。
     * Verify the chosen short reference against its exact official type signature.
     */
    public boolean resolves(String source, final int start, final int end, final String signature) {
        if (source == null || start < 0 || end <= start || end > source.length() || signature == null
                || Thread.currentThread().isInterrupted()) return false;
        // 光标处的孤立类型还不是完整的 Java 声明，ECJ 在恢复过程中会丢弃它。
        // 只在一份私有校验副本中补全该声明，保留其真实的词法作用域和原始偏移量。
        // A lone type at the caret is not yet a complete Java declaration. ECJ
        // drops it during recovery. Complete only that declaration in a private
        // verification copy, preserving its real lexical scopes and raw offset.
        String verification = declarationProbe(source, start, end);
        Environment environment = new Environment(verification);
        Compiler compiler = null;
        try {
            CompilerOptions compilerOptions = new CompilerOptions(options);
            compilerOptions.generateClassFiles = false;
            compiler = new Compiler(environment, DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                    compilerOptions, new ICompilerRequestor() {
                        @Override public void acceptResult(CompilationResult result) { }
                    }, new DefaultProblemFactory(Locale.US));
            CompilationUnitDeclaration unit = compiler.resolve(environment.current, false, false, false);
            if (unit == null || unit.scope == null || Thread.currentThread().isInterrupted()) return false;
            CategorizedProblem[] problems = unit.compilationResult.getProblems();
            if (problems != null) for (CategorizedProblem problem : problems)
                if (problem.isError() && problem.getSourceStart() < end && problem.getSourceEnd() >= start
                        // 构造参数由用户在接受后填写。
                        // 参数个数错误不会使精确的类型绑定失效；
                        // 可见性、歧义和名称错误仍然会拒绝它。
                        // The user fills constructor arguments after accepting.
                        // Arity errors do not invalidate an exact type binding;
                        // visibility, ambiguity and name errors still reject it.
                        && problem.getID() != IProblem.UndefinedConstructor) return false;
            unit.ignoreFurtherInvestigation = false;
            final boolean[] matched = {false};
            unit.traverse(new ASTVisitor() {
                private void type(TypeReference reference) {
                    if (reference.sourceStart == start) check(reference.resolvedType);
                }
                private void check(TypeBinding binding) {
                    if (binding != null && binding.isValidBinding()) {
                        TypeBinding leaf = binding.leafComponentType().erasure();
                        if (leaf != null && signature.equals(new String(leaf.signature()).replace('/', '.'))) matched[0] = true;
                    }
                }
                @Override public boolean visit(SingleTypeReference n, BlockScope s) { type(n); return true; }
                @Override public boolean visit(SingleTypeReference n, ClassScope s) { type(n); return true; }
                @Override public boolean visit(ArrayTypeReference n, BlockScope s) { type(n); return true; }
                @Override public boolean visit(ArrayTypeReference n, ClassScope s) { type(n); return true; }
                @Override public boolean visit(ParameterizedSingleTypeReference n, BlockScope s) { type(n); return true; }
                @Override public boolean visit(ParameterizedSingleTypeReference n, ClassScope s) { type(n); return true; }
                @Override public boolean visit(QualifiedTypeReference n, BlockScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(QualifiedTypeReference n, ClassScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(ArrayQualifiedTypeReference n, BlockScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(ArrayQualifiedTypeReference n, ClassScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(ParameterizedQualifiedTypeReference n, BlockScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(ParameterizedQualifiedTypeReference n, ClassScope s) { qualified(n, n.tokens, n.sourcePositions, s); return true; }
                @Override public boolean visit(SingleNameReference n, BlockScope s) { name(n); return true; }
                @Override public boolean visit(SingleNameReference n, ClassScope s) { name(n); return true; }
                @Override public boolean visit(QualifiedNameReference n, BlockScope s) { receiver(n, s); return true; }
                @Override public boolean visit(QualifiedNameReference n, ClassScope s) { receiver(n, s); return true; }
                private void qualified(TypeReference reference, char[][] tokens, long[] positions, Scope scope) {
                    if (reference.resolvedType != null && reference.resolvedType.isValidBinding()
                            && firstToken(positions)) check(scope.getType(tokens[0]));
                }
                private void receiver(QualifiedNameReference reference, Scope scope) {
                    // ECJ 用索引 1 表示变量接收者，用 2 及以上表示
                    // 类型限定的字段。即使继承来的变量恰好具有目标类型，
                    // 也要保留这一区别。
                    // ECJ uses index 1 for a variable receiver and 2+ for a
                    // type-qualified field. Preserve that distinction even when
                    // an inherited variable happens to have the target type.
                    if (reference.indexOfFirstFieldBinding > 1 && reference.binding != null
                            && reference.binding.isValidBinding() && firstToken(reference.sourcePositions))
                        check(scope.getType(reference.tokens[0]));
                }
                private boolean firstToken(long[] positions) {
                    return positions != null && positions.length > 0 && (int) (positions[0] >>> 32) == start
                            && (int) positions[0] + 1 == end;
                }
                private void name(SingleNameReference reference) {
                    if (reference.sourceStart == start && reference.sourceEnd + 1 == end
                            && reference.binding instanceof TypeBinding) check((TypeBinding) reference.binding);
                }
            }, unit.scope);
            return matched[0];
        } catch (RuntimeException failure) {
            return false;
        } catch (LinkageError unsupportedRuntime) {
            return false;
        } finally {
            if (compiler != null) compiler.reset();
            environment.cleanup();
        }
    }

    private CompilationUnitDeclaration parse(String source) {
        CompilerOptions compilerOptions = new CompilerOptions(options);
        Parser parser = new Parser(new ProblemReporter(DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                compilerOptions, new DefaultProblemFactory(Locale.US)), true);
        CompilationUnit unit = new CompilationUnit(source.toCharArray(), filePath, "UTF-8");
        return parser.parse(unit, new CompilationResult(unit, 0, 1, compilerOptions.maxProblemsPerUnit));
    }

    private String declarationProbe(String source, int start, int end) {
        CompilerOptions compilerOptions = new CompilerOptions(options);
        Scanner scanner = new Scanner(false, false, false, compilerOptions.sourceLevel,
                compilerOptions.complianceLevel, null, null, true, compilerOptions.enablePreviewFeatures);
        scanner.setSource(source.toCharArray());
        List<Integer> prefix = new ArrayList<Integer>();
        try {
            for (int token; (token = scanner.getNextToken()) != TerminalTokens.TokenNameEOF;) {
                if (scanner.getCurrentTokenStartPosition() < start) { prefix.add(token); continue; }
                if (token != TerminalTokens.TokenNameIdentifier || scanner.getCurrentTokenStartPosition() != start
                        || scanner.getCurrentTokenEndPosition() + 1 != end) return source;
                int context = declarationPrefix(prefix);
                if (context == 0) return source;
                int insertion = end, diamond = -1;
                int next = scanner.getNextToken();
                if (next == TerminalTokens.TokenNameLESS) {
                    int depth = 1, opening = scanner.getCurrentTokenEndPosition() + 1;
                    boolean empty = true;
                    while (depth > 0) {
                        next = scanner.getNextToken();
                        if (next == TerminalTokens.TokenNameEOF || next == TerminalTokens.TokenNameERROR) return source;
                        if (next == TerminalTokens.TokenNameLESS) depth++;
                        else if (next == TerminalTokens.TokenNameGREATER) depth--;
                        else if (next == TerminalTokens.TokenNameRIGHT_SHIFT) depth -= 2;
                        else if (next == TerminalTokens.TokenNameUNSIGNED_RIGHT_SHIFT) depth -= 3;
                        if (depth < 0) return source;
                        if (depth > 0) empty = false;
                    }
                    insertion = scanner.getCurrentTokenEndPosition() + 1;
                    if (empty) diamond = opening;
                    next = scanner.getNextToken();
                }
                while (next == TerminalTokens.TokenNameLBRACKET) {
                    if (scanner.getNextToken() != TerminalTokens.TokenNameRBRACKET) return source;
                    insertion = scanner.getCurrentTokenEndPosition() + 1;
                    next = scanner.getNextToken();
                }
                boolean ordinaryEnd = next == TerminalTokens.TokenNameSEMICOLON || next == TerminalTokens.TokenNameRBRACE
                        || next == TerminalTokens.TokenNameEOF;
                if (!ordinaryEnd && (context != 2 || next != TerminalTokens.TokenNameCOLON && next != TerminalTokens.TokenNameRPAREN)
                        && (context != 3 || next != TerminalTokens.TokenNameRPAREN)) return source;
                String name = "__jideImportProbe";
                while (source.contains(name)) name += "$";
                String suffix = " " + name;
                if (context == 3) suffix += "=null";
                else if (context == 2 && next == TerminalTokens.TokenNameRPAREN) suffix += ";;";
                else if (context == 1 && next != TerminalTokens.TokenNameSEMICOLON) suffix += ";";
                String probe = source.substring(0, insertion) + suffix + source.substring(insertion);
                // Diamond 只在分配表达式中合法。通配符为校验声明
                // 提供等效的已擦除目标绑定。
                // Diamond is only legal in an allocation. A wildcard gives the
                // verification declaration an equivalent erased target binding.
                return diamond < 0 ? probe : probe.substring(0, diamond) + "?" + probe.substring(diamond);
            }
        } catch (InvalidInputException malformedSource) {
            // 其他情况下仍以常规绑定器为准。
            // The normal binder remains the authority for any other context.
        }
        return source;
    }

    /**
     * 只识别带可选修饰符/注解的声明边界。
     * Recognize only a declaration boundary with optional modifiers/annotations.
     */
    private static int declarationPrefix(List<Integer> tokens) {
        int i = tokens.size() - 1;
        while (i >= 0) {
            int token = tokens.get(i);
            if (token == TerminalTokens.TokenNameLBRACE || token == TerminalTokens.TokenNameRBRACE
                    || token == TerminalTokens.TokenNameSEMICOLON) return 1;
            if (token == TerminalTokens.TokenNameLPAREN && i > 0) {
                if (tokens.get(i - 1) == TerminalTokens.TokenNamefor) return 2;
                if (tokens.get(i - 1) == TerminalTokens.TokenNametry) return 3;
                return 0;
            }
            if (token == TerminalTokens.TokenNamepublic || token == TerminalTokens.TokenNameprotected
                    || token == TerminalTokens.TokenNameprivate || token == TerminalTokens.TokenNamestatic
                    || token == TerminalTokens.TokenNamefinal || token == TerminalTokens.TokenNametransient
                    || token == TerminalTokens.TokenNamevolatile) { i--; continue; }
            if (token == TerminalTokens.TokenNameRPAREN) {
                int depth = 1;
                while (depth > 0 && --i >= 0) {
                    int nested = tokens.get(i);
                    if (nested == TerminalTokens.TokenNameRPAREN) depth++;
                    else if (nested == TerminalTokens.TokenNameLPAREN) depth--;
                }
                if (depth != 0) return 0;
                i--;
            }
            if (i < 0 || tokens.get(i) != TerminalTokens.TokenNameIdentifier) return 0;
            i--;
            while (i >= 1 && tokens.get(i) == TerminalTokens.TokenNameDOT
                    && tokens.get(i - 1) == TerminalTokens.TokenNameIdentifier) i -= 2;
            if (i < 0 || tokens.get(i) != TerminalTokens.TokenNameAT) return 0;
            i--;
        }
        return 0;
    }

    private boolean hasExistingName(String source, String simple, int start, int end) {
        CompilerOptions compilerOptions = new CompilerOptions(options);
        Scanner scanner = new Scanner(false, false, false, compilerOptions.sourceLevel,
                compilerOptions.complianceLevel, null, null, true, compilerOptions.enablePreviewFeatures);
        scanner.setSource(source.toCharArray());
        try {
            for (int token; (token = scanner.getNextToken()) != TerminalTokens.TokenNameEOF;) {
                if (token == TerminalTokens.TokenNameERROR) return true;
                if (token == TerminalTokens.TokenNameIdentifier
                        && (scanner.getCurrentTokenStartPosition() < start || scanner.getCurrentTokenEndPosition() >= end)
                        && simple.equals(new String(scanner.getCurrentIdentifierSource()))) return true;
            }
            return false;
        } catch (InvalidInputException malformedSource) {
            return true;
        }
    }

    private static boolean unqualified(String source, int start, int end) {
        if (start != end && !identifier(source.substring(start, end))) return false;
        JavaLexer.Token previous = null;
        for (JavaLexer.Token token : JavaLexer.tokenize(source)) {
            if (token.start >= start) break;
            if (token.end > start) return false;
            if (token.kind != JavaLexer.T_COMMENT) previous = token;
        }
        return previous == null || !".".equals(source.substring(previous.start, previous.end));
    }

    private static boolean identifier(String name) {
        if (name.length() == 0 || !Character.isJavaIdentifierStart(name.codePointAt(0))) return false;
        for (int i = Character.charCount(name.codePointAt(0)); i < name.length();) {
            int c = name.codePointAt(i);
            if (!Character.isJavaIdentifierPart(c)) return false;
            i += Character.charCount(c);
        }
        return true;
    }

    private static String dotted(char[][] tokens) { return new String(CharOperation.concatWith(tokens, '.')); }
    private static String last(char[][] tokens) { return tokens.length == 0 ? "" : new String(tokens[tokens.length - 1]); }

    /**
     * 精确查找复用已构建的声明索引，绝不遍历整个类型目录。
     * Exact lookups reuse the already built declaration index, never a catalogue scan.
     */
    private final class Environment implements IModuleAwareNameEnvironment {
        final CompilationUnit current;
        final Map<String, CompilationUnit> sources = new HashMap<String, CompilationUnit>();
        final Map<String, IBinaryType> binaries = new HashMap<String, IBinaryType>();
        Environment(String text) { current = new CompilationUnit(text.toCharArray(), filePath, "UTF-8"); }
        @Override public NameEnvironmentAnswer findType(char[][] name, char[] module) {
            if (!unnamed(module) || Thread.currentThread().isInterrupted()) return null;
            String qualified = dotted(name);
            JdtSearchIndex.Source source = index.sourcesByType().get(qualified);
            if (source != null) {
                CompilationUnit unit;
                if (filePath.equals(source.filePath)) unit = current;
                else {
                    unit = sources.get(source.filePath);
                    if (unit == null) {
                        unit = new CompilationUnit(source.source.toCharArray(), source.filePath, "UTF-8");
                        sources.put(source.filePath, unit);
                    }
                }
                return new NameEnvironmentAnswer(unit, null);
            }
            if (!binaries.containsKey(qualified)) binaries.put(qualified, index.binaryType(qualified, null));
            IBinaryType binary = binaries.get(qualified);
            return binary == null ? null : new NameEnvironmentAnswer(binary, null);
        }
        @Override public NameEnvironmentAnswer findType(char[] name, char[][] pkg, char[] module) {
            return findType(CharOperation.arrayConcat(pkg, name), module);
        }
        @Override public char[][] getModulesDeclaringPackage(char[][] pkg, char[] module) {
            return unnamed(module) && index.hasPackage(dotted(pkg)) ? new char[][] {ModuleBinding.UNNAMED} : null;
        }
        @Override public boolean hasCompilationUnit(char[][] pkg, char[] module, boolean check) {
            return unnamed(module) && index.hasPackage(dotted(pkg));
        }
        @Override public IModule getModule(char[] name) { return null; }
        @Override public char[][] getAllAutomaticModules() { return CharOperation.NO_CHAR_CHAR; }
        @Override public char[][] listPackages(char[] module) {
            if (!unnamed(module)) return CharOperation.NO_CHAR_CHAR;
            char[][] result = new char[index.packages().size()][];
            int i = 0;
            for (String pkg : index.packages()) result[i++] = pkg.toCharArray();
            return result;
        }
        @Override public void cleanup() { sources.clear(); binaries.clear(); }
        private boolean unnamed(char[] module) {
            return module == null || CharOperation.equals(module, ModuleBinding.UNNAMED)
                    || CharOperation.equals(module, ModuleBinding.ANY)
                    || CharOperation.equals(module, ModuleBinding.ALL_UNNAMED);
        }
    }
}
