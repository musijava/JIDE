package com.jide.app.lang.ecj;

import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectSourceModel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.ast.ExplicitConstructorCall;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.impl.ReferenceContext;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.ProblemReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TagBits;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;

public final class EcjInlineValidator {
    public enum Verdict { VALID, INVALID, UNKNOWN }

    public static final class Result {
        public final Verdict verdict;
        public final String reason;
        private Result(Verdict verdict, String reason) { this.verdict = verdict; this.reason = reason; }
    }

    private EcjInlineValidator() { }

    /**
     * 在流式输出前检查一段尚未并入的插入。返回 0 表示暂扣一个未完成的声明;
     * 返回 -1 表示拒绝新的声明冲突; 正数是可以预演的合法前缀长度。
     * 这比最终校验刻意更窄: 不完整的表达式此时还不算错误。
     * Checks a detached insertion before streaming it. Zero withholds an unfinished declaration;
     * -1 rejects a new declaration conflict; positive values are safe prefix lengths to preview.
     * This is deliberately narrower than final validation: partial expressions are not errors yet.
     */
    public static int preview(String source, int caret, String candidate, String[] roots,
            String filePath, ProjectSourceModel.Snapshot project, EcjCompletionCore.Cancel cancel) {
        if (source == null || candidate == null || candidate.isEmpty() || caret < 0
                || caret > source.length() || roots == null || roots.length == 0) return 0;
        final EcjCompletionCore.Cancel caller = cancel == null ? EcjCompletionCore.Cancel.NEVER : cancel;
        final long jdk = EcjOptions.projectJdkRevision(), warnings = EcjOptions.warningsRevision();
        final EcjCompletionCore.Cancel guarded = () -> Thread.currentThread().isInterrupted()
                || caller.isCancelled() || jdk != EcjOptions.projectJdkRevision()
                || warnings != EcjOptions.warningsRevision();
        if (guarded.isCancelled()) return 0;
        try {
            String[] classpath = roots.clone();
            String environment = ProjectClasspath.keyOf(classpath);
            String inserted = source.substring(0, caret) + candidate + source.substring(caret);
            int safe = EcjInlineConstraints.stablePrefix(EcjInlineConstraints.parse(inserted), inserted,
                    caret, candidate.length());
            if (safe <= 0 || guarded.isCancelled()) return 0;
            // 不要拒绝仍然留在缓冲区里的签名: 它可能成为合法的重载。
            // Do not reject a still-buffered signature: it may become a legal overload.
            inserted = source.substring(0, caret) + candidate.substring(0, safe) + source.substring(caret);
            EcjResolveCore.Result before = resolve(source, classpath, filePath, project, guarded);
            if (guarded.isCancelled() || !complete(before)) return 0;
            EcjResolveCore.Result after = resolve(inserted, classpath, filePath, project, guarded);
            if (guarded.isCancelled() || !complete(after)
                    || !environment.equals(ProjectClasspath.keyOf(classpath))) return 0;
            List<CategorizedProblem> original = errors(before);
            for (CategorizedProblem problem : errors(after)) {
                if (guarded.isCancelled()) return 0;
                // 重复声明可能报在既有的声明上, 包括报在后缀里。
                // A duplicate can be reported on the existing declaration, including in the suffix.
                if (declarationConflict(problem.getID()) && !unchanged(problem, original, caret, safe)) return -1;
            }
            return guarded.isCancelled() ? 0 : safe;
        } catch (RuntimeException unavailable) { return 0; }
    }

    /**
     * VALID 表示没有发现新的绑定错误; 文件中既有的错误可以继续存在。
     * VALID means no new binding errors were found; preexisting file errors may remain.
     */
    public static Result validate(String source, int caret, String candidate, String[] roots,
            String filePath, ProjectSourceModel.Snapshot project, EcjCompletionCore.Cancel cancel) {
        if (source == null || candidate == null || candidate.isEmpty() || caret < 0
                || caret > source.length() || roots == null || roots.length == 0)
            return result(Verdict.UNKNOWN, "Unavailable source or classpath");
        final EcjCompletionCore.Cancel caller = cancel == null ? EcjCompletionCore.Cancel.NEVER : cancel;
        final long jdk = EcjOptions.projectJdkRevision(), warnings = EcjOptions.warningsRevision();
        final EcjCompletionCore.Cancel guarded = () -> Thread.currentThread().isInterrupted()
                || caller.isCancelled() || jdk != EcjOptions.projectJdkRevision()
                || warnings != EcjOptions.warningsRevision();
        if (guarded.isCancelled()) return result(Verdict.UNKNOWN, "Cancelled");
        String[] classpath = roots.clone();
        try {
            String environment = ProjectClasspath.keyOf(classpath);
            String inserted = source.substring(0, caret) + candidate + source.substring(caret);
            EcjResolveCore.Result before = resolve(source, classpath, filePath, project, guarded);
            if (guarded.isCancelled() || !complete(before)) return result(Verdict.UNKNOWN, "Baseline unavailable");
            EcjResolveCore.Result after = resolve(inserted, classpath, filePath, project, guarded);
            if (guarded.isCancelled() || !complete(after)
                    || !environment.equals(ProjectClasspath.keyOf(classpath)))
                return result(Verdict.UNKNOWN, "Analysis environment changed or unavailable");
            List<CategorizedProblem> original = errors(before), changed = errors(after);
            Evidence evidence = new Evidence(changed);
            after.unit.traverse(evidence, after.unit.scope);
            // 只有插入后仍然缺失的依赖才会让这次校验变得不确定。
            // 候选内容可能已经补齐了基线的残缺类型或 import;
            // 保留该基线只用于比较既有的诊断信息。
            // Only dependencies still missing after insertion make the pass inconclusive.
            // The candidate may have completed the baseline's partial type or import;
            // retain that baseline solely for comparing preexisting diagnostics.
            boolean uncertain = dependenciesMissing(changed);
            for (CategorizedProblem problem : changed) {
                if (guarded.isCancelled()) return result(Verdict.UNKNOWN, "Cancelled");
                if (unchanged(problem, original, caret, candidate.length())) continue;
                uncertain = true;
                if (declarationConflict(problem.getID()))
                    return result(Verdict.INVALID, "New conflicting Java declaration");
                if (!bindingError(problem.getID())) continue;
                if (evidence.reliable(problem, caret, candidate.length())) {
                    if (guarded.isCancelled() || !environment.equals(ProjectClasspath.keyOf(classpath)))
                        return result(Verdict.UNKNOWN, "Analysis environment changed");
                    return result(Verdict.INVALID, "New invalid Java binding");
                }
            }
            if (guarded.isCancelled() || !environment.equals(ProjectClasspath.keyOf(classpath)))
                return result(Verdict.UNKNOWN, "Analysis environment changed");
            // 既有的语法恢复同样会让本来安静的校验变得不确定。
            // Existing syntax recovery also makes an otherwise quiet pass inconclusive.
            for (CategorizedProblem problem : changed)
                if (EcjDiagnosticsCore.isSyntax(problem) && syntaxInInsertionScope(after.unit.types, problem, caret))
                    uncertain = true;
            return result(uncertain ? Verdict.UNKNOWN : Verdict.VALID,
                    uncertain ? "Incomplete or uncertain Java binding" : "No new binding errors");
        } catch (RuntimeException failure) {
            return result(Verdict.UNKNOWN, "Java analysis unavailable");
        }
    }

    /**
     * 其他方法中未变化的解析器恢复不得抹掉一个有效的补全。
     * Unchanged parser recovery in a different method must not erase a valid completion.
     */
    private static boolean syntaxInInsertionScope(TypeDeclaration[] types, CategorizedProblem problem, int caret) {
        if (types != null) for (TypeDeclaration type : types) {
            if (type == null || caret < type.declarationSourceStart || caret > type.declarationSourceEnd) continue;
            if (type.memberTypes != null) for (TypeDeclaration member : type.memberTypes)
                if (member != null && caret >= member.declarationSourceStart && caret <= member.declarationSourceEnd)
                    return syntaxInInsertionScope(new TypeDeclaration[] {member}, problem, caret);
            if (type.methods != null) for (AbstractMethodDeclaration method : type.methods) {
                if (method != null && caret >= method.declarationSourceStart && caret <= method.declarationSourceEnd)
                    return problem.getSourceEnd() >= method.declarationSourceStart
                            && problem.getSourceStart() <= method.declarationSourceEnd;
            }
        }
        // 在可识别的可执行体之外, 保留保守的恢复处理。
        // Outside an identifiable executable, retain conservative recovery handling.
        return true;
    }

    private static EcjResolveCore.Result resolve(String text, String[] roots, String path,
            ProjectSourceModel.Snapshot project, EcjCompletionCore.Cancel cancel) {
        return EcjResolveCore.resolve(text, roots, path,
                project == null ? null : project.withCurrentSource(path, text), cancel);
    }

    private static boolean complete(EcjResolveCore.Result result) {
        return result != null && result.unit != null && result.unit.scope != null
                && result.compilationResult != null;
    }

    private static Result result(Verdict verdict, String reason) { return new Result(verdict, reason); }

    private static List<CategorizedProblem> errors(EcjResolveCore.Result result) {
        List<CategorizedProblem> out = new ArrayList<CategorizedProblem>();
        CategorizedProblem[] problems = result.compilationResult.getAllProblems();
        if (problems != null) for (CategorizedProblem problem : problems)
            if (problem != null && problem.isError()) out.add(problem);
        return out;
    }

    private static boolean fieldError(int id) {
        return id == IProblem.UndefinedField || id == IProblem.NotVisibleField
                || id == IProblem.AmbiguousField || id == IProblem.NonStaticFieldFromStaticInvocation;
    }

    private static boolean methodError(int id) {
        return id == IProblem.UndefinedMethod || id == IProblem.NotVisibleMethod
                || id == IProblem.AmbiguousMethod || id == IProblem.ParameterMismatch
                || id == IProblem.StaticMethodRequested || id == IProblem.GenericMethodTypeArgumentMismatch
                || id == IProblem.IncorrectArityForParameterizedMethod
                || id == IProblem.ParameterizedMethodArgumentTypeMismatch || id == IProblem.NonGenericMethod;
    }

    private static boolean constructorError(int id) {
        return id == IProblem.UndefinedConstructor || id == IProblem.NotVisibleConstructor
                || id == IProblem.AmbiguousConstructor || id == IProblem.GenericConstructorTypeArgumentMismatch
                || id == IProblem.IncorrectArityForParameterizedConstructor
                || id == IProblem.ParameterizedConstructorArgumentTypeMismatch || id == IProblem.NonGenericConstructor;
    }

    private static boolean typeError(int id) {
        return id == IProblem.UndefinedType || id == IProblem.NotVisibleType;
    }

    private static boolean bindingError(int id) {
        return id == IProblem.UndefinedName || id == IProblem.UnresolvedVariable
                || fieldError(id) || methodError(id) || constructorError(id) || typeError(id);
    }

    private static boolean declarationConflict(int id) {
        return id == IProblem.RedefinedLocal || id == IProblem.RedefinedArgument
                || id == IProblem.LambdaRedeclaresArgument || id == IProblem.LambdaRedeclaresLocal
                || id == IProblem.DuplicateField || id == IProblem.DuplicateMethod
                || id == IProblem.DuplicateMethodErasure || id == IProblem.DuplicateParameterizedMethods
                || id == IProblem.MethodNameClash || id == IProblem.MethodNameClashHidden
                || id == IProblem.DuplicateNestedType || id == IProblem.DuplicateTypes
                || id == IProblem.DuplicateTypeVariable || id == IProblem.DuplicateResource
                || id == IProblem.PatternVariableRedefined || id == IProblem.PatternVariableRedeclared
                || id == IProblem.RecordDuplicateComponent || id == IProblem.DuplicateLabel
                || id == IProblem.DuplicateCase || id == IProblem.DuplicateDefaultCase
                || id == IProblem.DuplicateTotalPattern;
    }

    private static boolean dependenciesMissing(List<CategorizedProblem> problems) {
        for (CategorizedProblem problem : problems) {
            int id = problem.getID();
            if (problem.getCategoryID() == CategorizedProblem.CAT_BUILDPATH
                    || id == IProblem.UndefinedType || id == IProblem.UndefinedTypeVariable || id == IProblem.ImportNotFound
                    || id == IProblem.IsClassPathCorrect || id == IProblem.IsClassPathCorrectWithReferencingType
                    || id == IProblem.HierarchyHasProblems || id == IProblem.SuperclassNotFound
                    || id == IProblem.InterfaceNotFound || id == IProblem.MissingTypeInMethod
                    || id == IProblem.MissingTypeInConstructor || id == IProblem.MissingTypeInLambda
                    || id == IProblem.FieldTypeNotFound || id == IProblem.ArgumentTypeNotFound
                    || id == IProblem.ExceptionTypeNotFound || id == IProblem.ReturnTypeNotFound) return true;
        }
        return false;
    }

    private static boolean unchanged(CategorizedProblem problem, List<CategorizedProblem> before,
            int caret, int length) {
        int start = problem.getSourceStart(), end = problem.getSourceEnd() + 1;
        if (end <= caret) { /* 原始前缀坐标 / Prefix coordinates. */ }
        else if (start >= caret + length) { start -= length; end -= length; }
        else if (start < caret && end > caret + length) end -= length;
        else return false;
        for (CategorizedProblem old : before)
            if (old.getID() == problem.getID() && old.getSourceStart() == start
                    && old.getSourceEnd() + 1 == end && Arrays.equals(old.getArguments(), problem.getArguments())) return true;
        return false;
    }

    private static boolean known(TypeBinding type) {
        return type != null && type.isValidBinding() && !type.isUnresolvedType()
                && (type.tagBits & (TagBits.HasMissingType | TagBits.HierarchyHasProblems)) == 0
                && (type.leafComponentType() == type || known(type.leafComponentType()));
    }

    private static final class Site {
        final int start, end, expressionStart, expressionEnd, invocationEnd;
        Site(int start, int end, ASTNode expression) {
            this.start = start; this.end = end;
            expressionStart = expression.sourceStart; expressionEnd = end;
            invocationEnd = expression.sourceEnd + 1;
        }
    }

    /**
     * 只记录接收者与局部解析都可信的表达式节点。
     * Only records expression nodes whose receiver and local parse are trustworthy.
     */
    private static final class Evidence extends ASTVisitor {
        final List<CategorizedProblem> problems;
        final List<Site> names = new ArrayList<Site>(), fields = new ArrayList<Site>(), methods = new ArrayList<Site>(),
                constructors = new ArrayList<Site>(), types = new ArrayList<Site>();
        Evidence(List<CategorizedProblem> problems) { this.problems = problems; }

        boolean reliable(CategorizedProblem problem, int caret, int length) {
            int id = problem.getID();
            List<Site> sites = methodError(id) ? methods : fieldError(id) ? fields
                    : constructorError(id) ? constructors : typeError(id) ? types : names;
            for (Site site : sites) if (site.start == problem.getSourceStart()
                    && site.end == problem.getSourceEnd() + 1
                    // FIM 插入可以提供接收者, 而缺失成员的选择器已经在后缀里。
                    // 计入已绑定的接收者, 但不计入追加到一个已无法解析方法后的实参。
                    // A FIM insertion can supply the receiver while the missing member's
                    // selector is already in the suffix. Include the bound receiver,
                    // but not arguments appended to an already unresolved method.
                    && site.expressionStart < caret + length
                    && (methodError(id) && id != IProblem.UndefinedMethod
                            ? site.invocationEnd : site.expressionEnd) > caret) return true;
            return false;
        }

        boolean localParse(ASTNode node, Scope scope) {
            if ((node.bits & ASTNode.IsRecovered) != 0 || scope == null || !known(scope.enclosingSourceType())) return false;
            ReferenceContext context = scope.referenceContext();
            // lambda 有自己的方法作用域, 但沿用外层声明的解析。
            // A lambda has its own method scope but uses the enclosing declaration's parse.
            for (Scope outer = scope.parent; !(context instanceof AbstractMethodDeclaration)
                    && !(context instanceof TypeDeclaration) && outer != null; outer = outer.parent)
                context = outer.referenceContext();
            int start, end;
            if (context instanceof AbstractMethodDeclaration) {
                AbstractMethodDeclaration method = (AbstractMethodDeclaration) context;
                if ((method.bits & ASTNode.HasSyntaxErrors) != 0) return false;
                start = method.declarationSourceStart; end = method.declarationSourceEnd + 1;
            } else if (context instanceof TypeDeclaration) {
                TypeDeclaration type = (TypeDeclaration) context;
                start = type.declarationSourceStart; end = type.declarationSourceEnd + 1;
            } else return false;
            for (CategorizedProblem problem : problems) if (EcjDiagnosticsCore.isSyntax(problem)
                    && problem.getSourceStart() < end && problem.getSourceEnd() + 1 > start) return false;
            return true;
        }

        void name(SingleNameReference node, Scope scope) {
            // TYPE|VARIABLE 是有歧义的(例如缺少静态类型接收者)。
            // TYPE|VARIABLE is ambiguous (for example a missing static type receiver).
            if ((node.bits & ASTNode.RestrictiveFlagMASK) == Binding.VARIABLE && localParse(node, scope))
                names.add(new Site(node.sourceStart, node.sourceEnd + 1, node));
        }

        void field(FieldReference node, Scope scope) {
            if (known(node.actualReceiverType) && known(node.receiver.resolvedType) && localParse(node, scope))
                add(fields, node.nameSourcePosition, node);
        }

        void method(MessageSend node, Scope scope) {
            if (!known(node.actualReceiverType) || !known(node.receiver.resolvedType) || !localParse(node, scope)) return;
            if (!argumentsKnown(node.arguments)) return;
            add(methods, node.nameSourcePosition, node);
            // ECJ 把某些调用错误(例如用静态方式调用实例方法)
            // 报在整个表达式上, 而不是报在选择器上。
            // ECJ reports some invocation errors (for example a static call to an
            // instance method) against the entire expression rather than its selector.
            methods.add(new Site(node.sourceStart, node.sourceEnd + 1, node));
        }

        boolean argumentsKnown(Expression[] arguments) {
            if (arguments != null) for (Expression argument : arguments)
                if (argument == null || !known(argument.resolvedType)) return false;
            return true;
        }

        void allocation(AllocationExpression node, Scope scope) {
            if (node.type != null && known(node.type.resolvedType) && argumentsKnown(node.arguments)
                    && localParse(node, scope))
                constructors.add(new Site(node.sourceStart, node.sourceEnd + 1, node));
        }

        void constructor(ExplicitConstructorCall node, Scope scope) {
            if (node.binding != null && known(node.binding.declaringClass) && argumentsKnown(node.arguments)
                    && localParse(node, scope))
                constructors.add(new Site(node.sourceStart, node.sourceEnd + 1, node));
        }

        void type(TypeReference node, Scope scope) {
            if (node.resolvedType == null || node.resolvedType.isValidBinding() || !localParse(node, scope)) return;
            boolean inaccessible = node.resolvedType instanceof ProblemReferenceBinding
                    && known(((ProblemReferenceBinding) node.resolvedType).closestMatch());
            boolean knownOwner = false;
            char[][] tokens = node.getTypeName();
            // 缺失的顶层类型可能属于一个缺失的依赖或 import。
            // 只有已知的外层类型才能证明它请求的成员类型有问题。
            // A missing top-level type may belong to an absent dependency or import.
            // Only a known enclosing type proves that its requested member type is bad.
            for (int count = tokens.length - 1; count > 0 && !knownOwner; count--)
                knownOwner = known(scope.getType(tokens, count));
            for (CategorizedProblem problem : problems) {
                int id = problem.getID();
                if (typeError(id) && (id == IProblem.NotVisibleType ? inaccessible : knownOwner)
                        && problem.getSourceStart() >= node.sourceStart && problem.getSourceEnd() <= node.sourceEnd)
                    types.add(new Site(problem.getSourceStart(), problem.getSourceEnd() + 1, node));
            }
        }

        void qualified(QualifiedNameReference node, Scope scope) {
            if (!localParse(node, scope) || node.sourcePositions == null || node.binding == null) return;
            Binding first = node.binding;
            int index = first instanceof LocalVariableBinding ? 0 : node.indexOfFirstFieldBinding - 1;
            if (index < 0 || index >= node.sourcePositions.length) return;
            if (first instanceof FieldBinding) {
                if (known(node.actualReceiverType)) {
                    add(fields, node.sourcePositions[index], node);
                    fields.add(new Site(node.sourceStart, node.sourceEnd + 1, node));
                }
                if (!first.isValidBinding()) return;
            }
            if (!(first instanceof VariableBinding) || !first.isValidBinding()) return;
            TypeBinding receiver = ((VariableBinding) first).type;
            if (node.otherBindings == null) return;
            for (int i = 0; i < node.otherBindings.length && index + i + 1 < node.sourcePositions.length; i++) {
                FieldBinding field = node.otherBindings[i];
                if (!known(receiver) || field == null) return;
                if (!field.isValidBinding()) { add(fields, node.sourcePositions[index + i + 1], node); return; }
                receiver = field.type;
            }
        }

        static void add(List<Site> sites, long position, ASTNode expression) {
            sites.add(new Site((int) (position >>> 32), (int) position + 1, expression));
        }
        @Override public boolean visit(SingleNameReference node, BlockScope scope) { name(node, scope); return true; }
        @Override public boolean visit(SingleNameReference node, ClassScope scope) { name(node, scope); return true; }
        @Override public boolean visit(FieldReference node, BlockScope scope) { field(node, scope); return true; }
        @Override public boolean visit(FieldReference node, ClassScope scope) { field(node, scope); return true; }
        @Override public boolean visit(MessageSend node, BlockScope scope) { method(node, scope); return true; }
        @Override public boolean visit(AllocationExpression node, BlockScope scope) { allocation(node, scope); return true; }
        @Override public boolean visit(QualifiedAllocationExpression node, BlockScope scope) { allocation(node, scope); return true; }
        @Override public boolean visit(ExplicitConstructorCall node, BlockScope scope) { constructor(node, scope); return true; }
        @Override public boolean visit(SingleTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(SingleTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(QualifiedTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(QualifiedTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ArrayTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ArrayTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ArrayQualifiedTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ArrayQualifiedTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ParameterizedSingleTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ParameterizedSingleTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ParameterizedQualifiedTypeReference node, BlockScope scope) { type(node, scope); return true; }
        @Override public boolean visit(ParameterizedQualifiedTypeReference node, ClassScope scope) { type(node, scope); return true; }
        @Override public boolean visit(QualifiedNameReference node, BlockScope scope) { qualified(node, scope); return true; }
        @Override public boolean visit(QualifiedNameReference node, ClassScope scope) { qualified(node, scope); return true; }
    }
}
