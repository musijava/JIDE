package com.jide.app.lang.ecj;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.TypeConstants;
import static com.jide.app.lang.ecj.EcjSemanticHighlighter.*;

public final class EcjInitialHighlighter {
    private EcjInitialHighlighter() { }

    /**
     * 与解析后的高亮器兼容的绝对 UTF-16 区间。
     * Absolute UTF-16 spans compatible with the resolved highlighter.
     */
    public static List<Span> collect(String source) {
        if (source == null || source.length() == 0) return Collections.emptyList();
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source);
        if (unit == null) return Collections.emptyList();
        Collector collector = new Collector(source);
        try {
            unit.traverse(collector, unit.scope);
        } catch (RuntimeException ignored) {
            // 当不完整的 AST 存在需要解析阶段未创建的 scope 的遍历路径时，
            // 保留已经收集到的、有界的声明。
            // Keep already collected, bounded declarations when an incomplete AST
            // has a traversal path requiring a scope that parsing did not create.
        }
        return new ArrayList<Span>(collector.spans.values());
    }

    private static final class Collector extends ASTVisitor {
        final String source;
        final Map<Integer, Span> spans = new TreeMap<Integer, Span>();
        final ArrayDeque<Boolean> interfaceTypes = new ArrayDeque<Boolean>();
        Collector(String source) { this.source = source; }

        int identifierEnd(int start, char[] name) {
            if (name == null || name.length == 0 || start < 0 || start >= source.length()) return start;
            int cursor = start;
            for (char expected : name) {
                if (cursor >= source.length()) return start;
                char actual = source.charAt(cursor++);
                if (actual == '\\' && cursor < source.length() && source.charAt(cursor) == 'u') {
                    while (cursor < source.length() && source.charAt(cursor) == 'u') cursor++;
                    if (cursor + 4 > source.length()) return start;
                    int value = 0;
                    for (int i = 0; i < 4; i++) {
                        int digit = Character.digit(source.charAt(cursor++), 16);
                        if (digit < 0) return start;
                        value = (value << 4) | digit;
                    }
                    actual = (char) value;
                }
                if (actual != expected) return start;
            }
            return cursor;
        }

        void named(int start, char[] name, int kind, int flags) {
            int end = identifierEnd(start, name);
            if (end > start) spans.put(start, new Span(start, end, kind, flags));
        }

        void method(AbstractMethodDeclaration method) {
            // 访问器在 resolution 阶段才被合成，因此解析器在这里只有显式的 record 方法。
            // getRecordComponent 需要 binding。
            // Accessors are synthesized during resolution, so the parser has only
            // explicit record methods here. getRecordComponent requires a binding.
            if (method.isDefaultConstructor() || method.isClinit()
                    || method.sourceEnd < method.sourceStart) return;
            named(method.sourceStart, method.selector,
                    method.isConstructor() ? CONSTRUCTOR : METHOD_DECLARATION, 0);
        }

        void enterType(TypeDeclaration type) {
            named(type.sourceStart, type.name, TYPE, 0);
            int kind = TypeDeclaration.kind(type.modifiers);
            interfaceTypes.push(kind == TypeDeclaration.INTERFACE_DECL
                    || kind == TypeDeclaration.ANNOTATION_TYPE_DECL);
            // ECJ 的 BlockScope 遍历仍会漏掉局部类中的非 final 静态字段。
            // 这类成员自 Java 16 起就是合法的；这里直接收集显式声明，而不依赖那条遍历路径。
            // ECJ's BlockScope traversal still omits nonfinal static fields in
            // local classes. Such members are legal since Java 16; collect the
            // explicit declarations directly instead of depending on that path.
            if (type.fields != null) {
                for (FieldDeclaration declaration : type.fields) {
                    if (declaration != null) field(declaration);
                }
            }
        }

        void field(FieldDeclaration field) {
            if (field.getKind() == AbstractVariableDeclaration.INITIALIZER) return;
            // 编辑 "void tes.t()" 时，ECJ 会把 "void tes" 恢复成一个字段。
            // void 不能声明字段；不要把恢复残留变成字段颜色。
            // While editing "void tes.t()", ECJ recovers "void tes" as a field.
            // Void cannot declare a field; do not turn recovery debris into a field color.
            if (field.type != null && CharOperation.equals(field.type.getLastToken(), TypeConstants.VOID)) return;
            int modifiers = field.modifiers;
            if (!interfaceTypes.isEmpty() && interfaceTypes.peek()) {
                modifiers |= ClassFileConstants.AccStatic | ClassFileConstants.AccFinal;
            }
            boolean isStatic = (modifiers & ClassFileConstants.AccStatic) != 0;
            int kind;
            if (field.getKind() == AbstractVariableDeclaration.ENUM_CONSTANT) {
                kind = ENUM_CONSTANT;
                isStatic = true;
            } else if (isStatic && (modifiers & ClassFileConstants.AccFinal) != 0) kind = CONSTANT;
            else kind = isStatic ? STATIC_FIELD : FIELD;
            named(field.sourceStart, field.name, kind, isStatic ? ITALIC : 0);
        }

        void allocation(AllocationExpression allocation) {
            TypeReference type = allocation.type;
            if (type instanceof QualifiedTypeReference) {
                QualifiedTypeReference qualified = (QualifiedTypeReference) type;
                int last = qualified.tokens.length - 1;
                if (last >= 0 && last < qualified.sourcePositions.length) {
                    named((int) (qualified.sourcePositions[last] >>> 32),
                            qualified.tokens[last], CONSTRUCTOR_CALL, 0);
                }
            } else if (type instanceof SingleTypeReference) {
                named(type.sourceStart, ((SingleTypeReference) type).token, CONSTRUCTOR_CALL, 0);
            }
        }

        @Override public boolean visit(TypeDeclaration x, CompilationUnitScope s) { enterType(x); return true; }
        @Override public boolean visit(TypeDeclaration x, ClassScope s) { enterType(x); return true; }
        @Override public boolean visit(TypeDeclaration x, BlockScope s) { enterType(x); return true; }
        @Override public void endVisit(TypeDeclaration x, CompilationUnitScope s) { interfaceTypes.pop(); }
        @Override public void endVisit(TypeDeclaration x, ClassScope s) { interfaceTypes.pop(); }
        @Override public void endVisit(TypeDeclaration x, BlockScope s) { interfaceTypes.pop(); }
        @Override public boolean visit(FieldDeclaration x, MethodScope s) { field(x); return true; }
        @Override public boolean visit(RecordComponent x, BlockScope s) { named(x.sourceStart, x.name, FIELD, 0); return true; }
        @Override public boolean visit(TypeParameter x, BlockScope s) { named(x.sourceStart, x.name, TYPE_PARAMETER, 0); return true; }
        @Override public boolean visit(TypeParameter x, ClassScope s) { named(x.sourceStart, x.name, TYPE_PARAMETER, 0); return true; }
        @Override public boolean visit(MethodDeclaration x, ClassScope s) { method(x); return true; }
        @Override public boolean visit(ConstructorDeclaration x, ClassScope s) { method(x); return true; }
        @Override public boolean visit(CompactConstructorDeclaration x, ClassScope s) { method(x); return true; }
        @Override public boolean visit(AnnotationMethodDeclaration x, ClassScope s) { method(x); return true; }
        @Override public boolean visit(MessageSend x, BlockScope s) {
            named((int) (x.nameSourcePosition >>> 32), x.selector, METHOD_CALL, 0);
            return true;
        }
        @Override public boolean visit(ReferenceExpression x, BlockScope s) {
            if (!x.isConstructorReference()) named(x.nameSourceStart, x.selector, METHOD_CALL, 0);
            return true;
        }
        @Override public boolean visit(AllocationExpression x, BlockScope s) { allocation(x); return true; }
        @Override public boolean visit(QualifiedAllocationExpression x, BlockScope s) { allocation(x); return true; }
        @Override public boolean visit(LabeledStatement x, BlockScope s) { named(x.sourceStart, x.label, LABEL, 0); return true; }
        @Override public boolean visit(Javadoc x, BlockScope s) { return false; }
        @Override public boolean visit(Javadoc x, ClassScope s) { return false; }
    }
}
