package com.jide.app.lang.ecj;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.Statement;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;

final class EcjInlineSourceContext {
    private final EcjResolveCore.Result resolved;
    private final EcjInlineContext.Focus focus;
    private final EcjInlineContext.Facts facts;
    private final EcjCompletionCore.Cancel cancel;
    private final String original;
    private final int repairCursor, repairEnd, repairDelta;
    private final Map<ICompilationUnit, String> texts = new IdentityHashMap<ICompilationUnit, String>();
    private final Map<MethodBinding, Integer> relevant = new HashMap<MethodBinding, Integer>();
    private final Set<MethodBinding> described = new HashSet<MethodBinding>();
    private MethodBinding enclosing;

    EcjInlineSourceContext(EcjResolveCore.Result resolved, EcjInlineContext.Focus focus,
            EcjInlineContext.Facts facts, EcjCompletionCore.Cancel cancel, String original,
            int repairCursor, int insertedCharacters, int repairDelta) {
        this.resolved = resolved; this.focus = focus; this.facts = facts; this.cancel = cancel;
        this.original = original; this.repairCursor = repairCursor;
        this.repairEnd = repairCursor + insertedCharacters; this.repairDelta = repairDelta;
    }

    void file(TypeDeclaration owner, int caret, Map<String, Integer> locals, Set<String> fields) {
        CompilationUnitDeclaration unit = resolved.unit;
        if (unit.currentPackage != null)
            facts.add(EcjInlineContext.Facts.CORE, "file", 230, "package: " + join(unit.currentPackage.tokens));
        if (unit.imports != null) for (ImportReference imported : unit.imports) {
            String name = join(imported.tokens);
            facts.add(EcjInlineContext.Facts.CORE, "imports", 35 + focus.score(last(imported.tokens)),
                    "import " + (imported.isStatic() ? "static " : "") + name
                    + ((imported.bits & org.eclipse.jdt.internal.compiler.ast.ASTNode.OnDemand) != 0 ? ".*" : "") + ";");
        }
        if (owner.methods != null) for (AbstractMethodDeclaration method : owner.methods) {
            if (method == null || method.declarationSourceStart > caret || caret > method.declarationSourceEnd) continue;
            enclosing = method.binding == null ? null : method.binding.original();
            // 原始摘录明确属于源码证据，绝不会被提升为已知 API。
            // A raw excerpt is explicitly source evidence; it is never promoted to a known API.
            if (EcjCompletionCore.inlineMethodValid(method.binding)) {
                doc(method, 210, "enclosing documentation");
                excerpt("enclosing declaration", method.compilationResult, method.declarationSourceStart,
                        method.bodyStart, 420, 200, "enclosing");
            }
        }
        if (owner.fields != null) for (FieldDeclaration field : owner.fields) {
            if (field == null || field.name == null || field.initialization == null || field.binding == null
                    || !EcjCompletionCore.inlineTypeValid(field.binding.type)) continue;
            String name = new String(field.name);
            if (!locals.containsKey(name) && fields.contains(name) && focus.score(name) > 0)
                excerpt("field initializer", owner.compilationResult, field.declarationSourceStart,
                        field.declarationSourceEnd + 1, 420, 105 + focus.score(name), "initializers");
        }
        unit.traverse(new ASTVisitor() {
            @Override public boolean visit(LocalDeclaration local, BlockScope scope) {
                if (cancel.isCancelled()) return false;
                if (local.name != null && local.binding != null && local.initialization != null
                        && local.initialization.sourceEnd < caret
                        && Integer.valueOf(local.sourceStart).equals(locals.get(new String(local.name)))
                        && EcjCompletionCore.inlineTypeValid(local.binding.type))
                    excerpt("local initializer", unit.compilationResult, local.declarationSourceStart,
                            local.declarationSourceEnd + 1, 420, 90 + focus.score(new String(local.name)), "initializers");
                return true;
            }
        }, unit.scope);
    }

    String parameters(MethodBinding method) {
        AbstractMethodDeclaration declared = declaration(method);
        Argument[] arguments = declared == null ? null : declared.arguments;
        TypeBinding[] types = method.parameters;
        StringBuilder result = new StringBuilder();
        if (types != null) for (int i = 0; i < types.length; i++) {
            if (i > 0) result.append(", ");
            String type = EcjCompletionCore.presentationType(types[i]);
            if (method.isVarargs() && i == types.length - 1 && type.endsWith("[]"))
                type = type.substring(0, type.length() - 2) + "...";
            result.append(type);
            char[] name = arguments != null && i < arguments.length ? arguments[i].name
                    : method.parameterNames != null && i < method.parameterNames.length ? method.parameterNames[i] : null;
            if (name != null && name.length > 0) result.append(' ').append(name);
        }
        return result.toString();
    }

    String throwsTypes(MethodBinding method) {
        StringBuilder result = new StringBuilder();
        if (method.thrownExceptions != null) for (TypeBinding thrown : method.thrownExceptions) {
            if (!EcjCompletionCore.inlineTypeValid(thrown)) continue;
            result.append(result.length() == 0 ? " throws " : ", ").append(EcjCompletionCore.presentationType(thrown));
        }
        return result.toString();
    }

    void method(MethodBinding method, int priority) {
        if (method == null || declaration(method) == null) return;
        MethodBinding original = method.original();
        Integer old = relevant.get(original);
        if (old == null || old < priority) relevant.put(original, priority);
    }

    boolean projectType(TypeBinding binding) {
        return type(binding) != null;
    }

    private TypeDeclaration type(TypeBinding binding) {
        if (binding == null || resolved.sourceTypes == null) return null;
        char[] key = binding.erasure().constantPoolName();
        return key == null ? null : resolved.sourceTypes.get(new String(key).replace('/', '.'));
    }

    private AbstractMethodDeclaration declaration(MethodBinding method) {
        if (method == null) return null;
        TypeDeclaration type = type(method.declaringClass);
        if (type != null && type.methods != null) for (AbstractMethodDeclaration candidate : type.methods)
            if (candidate != null && candidate.binding != null
                    && candidate.binding.original() == method.original()) return candidate;
        return null;
    }

    void finish() {
        List<Map.Entry<MethodBinding, Integer>> ordered = new ArrayList<Map.Entry<MethodBinding, Integer>>(relevant.entrySet());
        ordered.sort((left, right) -> {
            int rank = Integer.compare(right.getValue(), left.getValue());
            if (rank != 0) return rank;
            return new String(left.getKey().readableName()).compareTo(new String(right.getKey().readableName()));
        });
        // 源码通道规模很小：只检查最优的少数几个绑定，绝不扫描整个仓库。
        // The source lane is small: inspect the best few bindings, never scan the repository.
        for (int i = 0; i < ordered.size() && i < 6 && !cancel.isCancelled(); i++) {
            MethodBinding binding = ordered.get(i).getKey();
            AbstractMethodDeclaration method = declaration(binding);
            if (method == null || method.isDefaultConstructor() || binding == enclosing || !described.add(binding)) continue;
            int priority = ordered.get(i).getValue();
            doc(method, priority + 10, "API documentation");
            if (!excerpt("related implementation", method.compilationResult, method.declarationSourceStart,
                    method.declarationSourceEnd + 1, 820, priority, "implementation:" + new String(binding.selector))) {
                if (method.statements != null) for (int j = 0; j < method.statements.length && j < 2; j++) {
                    Statement statement = method.statements[j];
                    int start = statement instanceof LocalDeclaration
                            ? ((LocalDeclaration) statement).declarationSourceStart : statement.sourceStart;
                    int end = statement instanceof LocalDeclaration
                            ? ((LocalDeclaration) statement).declarationSourceEnd + 1 : statement.sourceEnd + 1;
                    excerpt("related implementation statement (excerpt)", method.compilationResult,
                            start, end, 480, priority - 10,
                            "implementation:" + new String(binding.selector));
                }
            }
        }
        // 用绑定身份而不是单纯的名字拼写，才能把重载与被遮蔽的 API 区分开。
        // Binding identity, rather than the spelling alone, keeps overloads and shadowed APIs apart.
        resolved.unit.traverse(new ASTVisitor() {
            @Override public boolean visit(MessageSend call, BlockScope scope) {
                if (cancel.isCancelled()) return false;
                if (call.binding == null) return true;
                Integer priority = relevant.get(call.binding.original());
                if (priority != null) excerpt("call example", resolved.unit.compilationResult,
                        call.sourceStart, call.sourceEnd + 1, 340, priority + 20,
                        "calls:" + new String(call.selector));
                return true;
            }
        }, resolved.unit.scope);
    }

    private void doc(AbstractMethodDeclaration method, int priority, String label) {
        String text = text(method.compilationResult);
        if (text == null) return;
        int[] range = range(method.compilationResult, method.declarationSourceStart, method.bodyStart);
        if (range == null) return;
        int start = range[0], end = Math.min(text.length(), range[1]);
        // 某些编译选项会省略 Javadoc 节点；只读取声明前面那段注释。
        // Some compiler options omit Javadoc nodes. Read only the declaration's leading comment.
        int comment = text.indexOf("/**", Math.max(0, start));
        if (comment < 0 || comment >= end) return;
        int close = text.indexOf("*/", comment + 3);
        if (close >= end) return;
        sourceExcerpt(label, method.compilationResult, comment, close + 2, 500, priority, "documentation");
    }

    private boolean excerpt(String label, CompilationResult result, int start, int end,
            int limit, int priority, String group) {
        int[] range = range(result, start, end);
        return range != null && sourceExcerpt(label, result, range[0], range[1], limit, priority, group);
    }

    private int[] range(CompilationResult result, int start, int end) {
        if (result != null && result.compilationUnit == resolved.unit.compilationResult.compilationUnit) {
            // 绝不把纯粹为编译器恢复而插入的内容当作源码证据呈现。
            // Never present an insertion made solely for compiler recovery as source evidence.
            if (start < repairEnd && end > repairCursor) return null;
            if (start >= repairEnd) { start -= repairDelta; end -= repairDelta; }
        }
        return new int[] { start, end };
    }

    private boolean sourceExcerpt(String label, CompilationResult result, int start, int end,
            int limit, int priority, String group) {
        String text = text(result);
        if (text == null || start < 0 || end > text.length() || end <= start || end - start > limit) return false;
        String value = text.substring(start, end);
        if (value.contains("dshDummyRulezzz")) return false;
        int line = 1;
        for (int i = 0; i < start; i++) if (text.charAt(i) == '\n') line++;
        String filename = result == null || result.getFileName() == null ? "current.java"
                : new java.io.File(new String(result.getFileName())).getName();
        facts.add(EcjInlineContext.Facts.SOURCE, group, priority,
                label + " [" + filename + ":" + line + "]:\n" + value);
        return true;
    }

    private String text(CompilationResult result) {
        if (result == null || result.compilationUnit == null || cancel.isCancelled()) return null;
        ICompilationUnit unit = result.compilationUnit;
        if (unit == resolved.unit.compilationResult.compilationUnit) return original;
        if (!texts.containsKey(unit)) {
            char[] contents = unit.getContents();
            texts.put(unit, contents == null ? null : new String(contents));
        }
        return texts.get(unit);
    }

    private static String join(char[][] tokens) {
        StringBuilder result = new StringBuilder();
        if (tokens != null) for (char[] token : tokens) {
            if (result.length() > 0) result.append('.');
            result.append(token);
        }
        return result.toString();
    }

    private static String last(char[][] tokens) {
        return tokens == null || tokens.length == 0 ? "" : new String(tokens[tokens.length - 1]);
    }
}
