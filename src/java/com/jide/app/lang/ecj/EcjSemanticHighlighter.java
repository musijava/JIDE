package com.jide.app.lang.ecj;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.lookup.*;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;

public final class EcjSemanticHighlighter {
    public static final int FIELD = 1, STATIC_FIELD = 2, CONSTANT = 3,
            LOCAL = 4, PARAMETER = 5, METHOD_DECLARATION = 6, METHOD_CALL = 7,
            STATIC_METHOD = 8, CONSTRUCTOR = 9, TYPE = 10, TYPE_PARAMETER = 11,
            ANNOTATION = 12, ENUM_CONSTANT = 13, LABEL = 14, CONSTRUCTOR_CALL = 15;
    public static final int BOLD = 1, ITALIC = 2, STRIKE = 4;

    public static final class Span {
        public final int start, end, kind, styleFlags;
        public Span(int start, int end, int kind, int styleFlags) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.styleFlags = styleFlags;
        }
    }

    private EcjSemanticHighlighter() { }

    /**
     * 复用诊断所用的已解析快照；未解析或有问题的 binding 仍保持词法着色。
     * Reuses diagnostics' resolved snapshot; unresolved/problem bindings stay lexical.
     */
    public static List<Span> collect(EcjResolveCore.Result result, String source) {
        if (result == null || result.unit == null || source == null) {
            return Collections.emptyList();
        }
        try {
            Collector collector = new Collector(source);
            collector.imports(result.unit);
            result.unit.traverse(collector, result.unit.scope);
            return collector.result();
        } catch (Throwable ignored) {
            // 损坏的 AST 不得阻断诊断或词法着色的进行。
            // A damaged AST must not prevent diagnostics or lexical highlighting.
            return Collections.emptyList();
        }
    }

    private static final class Collector extends ASTVisitor {
        final String source;
        final Map<Integer, Span> spans = new TreeMap<Integer, Span>();
        Scanner labelScanner;
        Collector(String source) { this.source = source; }

        List<Span> result() {
            return new ArrayList<Span>(spans.values());
        }

        void add(int start, int end, int kind, int flags) {
            if (start < 0 || end <= start || end > source.length()) return;
            Span previous = spans.get(start);
            // 生成的 record 成员与其组件共用同一源码位置。
            // 保留显式的名字类别，只合并正交的属性。
            // Generated record members share source positions with their components.
            // Keep the explicit name category and only merge orthogonal attributes.
            if (previous != null && previous.end == end) {
                if (previous.kind == FIELD || previous.kind == ENUM_CONSTANT) kind = previous.kind;
                if (previous.kind == CONSTRUCTOR_CALL && kind == TYPE) kind = CONSTRUCTOR_CALL;
                flags |= previous.styleFlags;
            }
            spans.put(start, new Span(start, end, kind, flags));
        }

        void add(long position, Binding binding) {
            binding((int) (position >>> 32), (int) position + 1, binding);
        }

        /**
         * 标识符范围的末尾不含方法实参、数组方括号和泛型实参。
         * Identifier extent excludes method arguments, array brackets and generic arguments.
         */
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

        void named(int start, char[] name, Binding binding) {
            binding(start, identifierEnd(start, name), binding);
        }

        void binding(int start, int end, Binding binding) {
            if (binding == null || !binding.isValidBinding()) return;
            int kind, flags = 0;
            if (binding instanceof FieldBinding) {
                FieldBinding field = (FieldBinding) binding;
                if ((field.modifiers & ClassFileConstants.AccEnum) != 0) kind = ENUM_CONSTANT;
                else if (field.isStatic() && field.isFinal()) kind = CONSTANT;
                else kind = field.isStatic() ? STATIC_FIELD : FIELD;
                if (field.isStatic()) flags |= ITALIC;
                if (field.isViewedAsDeprecated()) flags |= STRIKE;
            } else if (binding instanceof LocalVariableBinding) {
                LocalVariableBinding local = (LocalVariableBinding) binding;
                if (local.isSecret()) return;
                kind = local.isParameter() || local.isCatchParameter() ? PARAMETER : LOCAL;
            } else if (binding instanceof RecordComponentBinding) {
                RecordComponentBinding component = (RecordComponentBinding) binding;
                kind = FIELD;
                if (component.isDeprecated()) flags |= STRIKE;
            } else if (binding instanceof MethodBinding) {
                MethodBinding method = (MethodBinding) binding;
                kind = method.isConstructor() ? CONSTRUCTOR : method.isStatic() ? STATIC_METHOD : METHOD_CALL;
                if (method.isStatic()) flags |= ITALIC;
                if (method.isViewedAsDeprecated()) flags |= STRIKE;
            } else if (binding instanceof TypeBinding) {
                TypeBinding type = ((TypeBinding) binding).leafComponentType();
                if (type.isBaseType() || !type.isValidBinding()) return;
                kind = type.isTypeVariable() ? TYPE_PARAMETER : type.isAnnotationType() ? ANNOTATION : TYPE;
                if (type instanceof ReferenceBinding && ((ReferenceBinding) type).isViewedAsDeprecated()) flags |= STRIKE;
            } else return;
            add(start, end, kind, flags);
        }

        void declaration(AbstractMethodDeclaration method) {
            if (method.isDefaultConstructor() || method.isClinit() || method.binding == null
                    || !method.binding.isValidBinding() || method.binding.isImplicit()
                    || method.sourceEnd < method.sourceStart) return;
            // ECJ 会在 record 组件的位置为组件生成访问器方法。
            // ECJ creates accessor methods for record components at the component's location.
            if (method.getRecordComponent() != null) return;
            // IDEA 先单独处理声明，再判断静态成员关系。
            // IDEA treats declarations separately before checking static membership.
            int flags = method.binding.isViewedAsDeprecated() ? STRIKE : 0;
            add(method.sourceStart, identifierEnd(method.sourceStart, method.selector),
                    method.isConstructor() ? CONSTRUCTOR : METHOD_DECLARATION, flags);
        }

        void type(TypeReference reference, Scope scope) {
            if (reference.isTypeNameVar(scope)) return;
            if (reference instanceof QualifiedTypeReference) {
                QualifiedTypeReference qualified = (QualifiedTypeReference) reference;
                typeParts(qualified.tokens, qualified.sourcePositions, qualified.tokens.length,
                        reference.resolvedType, scope);
            } else if (reference instanceof SingleTypeReference) {
                SingleTypeReference single = (SingleTypeReference) reference;
                named(single.sourceStart, single.token, single.resolvedType);
            }
        }

        /**
         * 按实际的外围类型 binding 反向回退；包限定符不参与匹配。
         * Walk actual enclosing type bindings backwards; package qualifiers are untouched.
         */
        void typeParts(char[][] tokens, long[] positions, int count, TypeBinding binding, Scope scope) {
            if (tokens == null || positions == null || binding == null || !binding.isValidBinding()) return;
            TypeBinding current = binding.leafComponentType();
            for (int i = Math.min(count, Math.min(tokens.length, positions.length)) - 1;
                    i >= 0 && current != null && current.isValidBinding(); i--) {
                if (!java.util.Arrays.equals(tokens[i], current.sourceName())) {
                    // 被继承的成员类型写作 Child.Nested，而它的 binding 归属于 Parent。
                    // 因此要在原作用域中解析源码里写出的限定符。
                    // An inherited member type is spelled Child.Nested, while its binding
                    // encloses Parent. Resolve the written qualifier in the original scope.
                    try {
                        current = scope == null ? null
                                : scope.getType(java.util.Arrays.copyOf(tokens, i + 1), i + 1);
                    } catch (Throwable ignored) { current = null; }
                    if (current == null || !current.isValidBinding()
                            || !java.util.Arrays.equals(tokens[i], current.sourceName())) break;
                }
                add(positions[i], current);
                current = current.enclosingType();
            }
        }

        void qualified(QualifiedNameReference name, Scope scope) {
            Binding first = name.binding;
            if (first == null) return;
            if (first instanceof TypeBinding) {
                typeParts(name.tokens, name.sourcePositions, name.tokens.length, (TypeBinding) first, scope);
                return;
            }
            int firstIndex = first instanceof LocalVariableBinding ? 0 : name.indexOfFirstFieldBinding - 1;
            if (firstIndex < 0 || firstIndex >= name.sourcePositions.length) return;
            add(name.sourcePositions[firstIndex], first);
            if (firstIndex > 0) {
                typeParts(name.tokens, name.sourcePositions, firstIndex, name.actualReceiverType, scope);
            }
            if (name.otherBindings != null) {
                for (int i = 0; i < name.otherBindings.length; i++) {
                    int index = firstIndex + i + 1;
                    if (index >= name.sourcePositions.length) break;
                    add(name.sourcePositions[index], name.otherBindings[i]);
                }
            }
        }

        void imports(CompilationUnitDeclaration unit) {
            if (unit.scope == null || unit.scope.imports == null) return;
            for (ImportBinding imported : unit.scope.imports) {
                ImportReference reference = imported.reference;
                Binding target = imported.resolvedImport;
                if (reference == null || target == null || !target.isValidBinding()) continue;
                if (target instanceof TypeBinding) {
                    typeParts(reference.tokens, reference.sourcePositions, reference.tokens.length, (TypeBinding) target, unit.scope);
                } else if (!imported.onDemand && reference.tokens.length > 1
                        && (target instanceof FieldBinding || target instanceof MethodBinding)) {
                    int last = reference.tokens.length - 1;
                    add(reference.sourcePositions[last], target);
                    // import 的限定符可能是该成员声明类的子类。
                    // Import's qualifier may be a subclass of the member's declaring class.
                    try {
                        char[][] prefix = java.util.Arrays.copyOf(reference.tokens, last);
                        typeParts(reference.tokens, reference.sourcePositions, last, unit.scope.getType(prefix, last), unit.scope);
                    } catch (Throwable ignored) { }
                }
            }
        }

        void allocation(AllocationExpression allocation, Scope scope) {
            TypeReference reference = allocation.type;
            if (reference == null || allocation.binding == null
                    || !allocation.binding.isValidBinding()) return;
            type(reference, scope);
            int start;
            if (reference instanceof QualifiedTypeReference) {
                long[] positions = ((QualifiedTypeReference) reference).sourcePositions;
                if (positions.length == 0) return;
                start = (int) (positions[positions.length - 1] >>> 32);
            } else start = reference.sourceStart;
            Span span = spans.get(start);
            if (span != null) add(span.start, span.end, CONSTRUCTOR_CALL, span.styleFlags
                    | (allocation.binding.isViewedAsDeprecated() ? STRIKE : 0));
        }

        void constructorReference(ReferenceExpression reference, Scope scope) {
            MethodBinding constructor = reference.getMethodBinding();
            if (constructor == null || !constructor.isValidBinding()
                    || !constructor.isViewedAsDeprecated()) return;
            Expression lhs = reference.lhs;
            int start;
            if (lhs instanceof TypeReference) {
                type((TypeReference) lhs, scope);
                if (lhs instanceof QualifiedTypeReference) {
                    long[] positions = ((QualifiedTypeReference) lhs).sourcePositions;
                    if (positions.length == 0) return;
                    start = (int) (positions[positions.length - 1] >>> 32);
                } else start = lhs.sourceStart;
            } else if (lhs instanceof SingleNameReference) {
                SingleNameReference name = (SingleNameReference) lhs;
                named(name.sourceStart, name.token, name.binding);
                start = name.sourceStart;
            } else if (lhs instanceof QualifiedNameReference) {
                QualifiedNameReference name = (QualifiedNameReference) lhs;
                qualified(name, scope);
                if (name.sourcePositions.length == 0) return;
                start = (int) (name.sourcePositions[name.sourcePositions.length - 1] >>> 32);
            } else return;
            Span span = spans.get(start);
            if (span != null) add(span.start, span.end, span.kind, span.styleFlags | STRIKE);
        }

        void branch(BranchStatement branch) {
            if (branch.label == null || branch.targetLabel == null) return;
            try {
                if (labelScanner == null) {
                    labelScanner = new Scanner(false, false, false, ClassFileConstants.JDK17,
                            ClassFileConstants.JDK17, null, null, true, false);
                    labelScanner.setSource(source.toCharArray());
                }
                labelScanner.resetTo(branch.sourceStart, branch.sourceEnd);
                int token;
                while ((token = labelScanner.getNextToken()) != TerminalTokens.TokenNameEOF) {
                    if (token == TerminalTokens.TokenNameIdentifier
                            && java.util.Arrays.equals(labelScanner.getCurrentTokenSource(), branch.label)) {
                        add(labelScanner.getCurrentTokenStartPosition(),
                                labelScanner.getCurrentTokenEndPosition() + 1, LABEL, 0);
                        return;
                    }
                }
            } catch (Throwable ignored) { }
        }

        @Override public boolean visit(FieldDeclaration x, MethodScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(LocalDeclaration x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(Argument x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(Argument x, ClassScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(RecordComponent x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(TypeParameter x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(TypeParameter x, ClassScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(TypeDeclaration x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(TypeDeclaration x, ClassScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(TypeDeclaration x, CompilationUnitScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(MethodDeclaration x, ClassScope s) { declaration(x); return true; }
        @Override public boolean visit(ConstructorDeclaration x, ClassScope s) { declaration(x); return true; }
        @Override public boolean visit(CompactConstructorDeclaration x, ClassScope s) { declaration(x); return true; }
        @Override public boolean visit(AnnotationMethodDeclaration x, ClassScope s) { declaration(x); return true; }
        @Override public boolean visit(SingleNameReference x, BlockScope s) { named(x.sourceStart, x.token, x.binding); return true; }
        @Override public boolean visit(SingleNameReference x, ClassScope s) { named(x.sourceStart, x.token, x.binding); return true; }
        @Override public boolean visit(QualifiedNameReference x, BlockScope s) { qualified(x, s); return true; }
        @Override public boolean visit(QualifiedNameReference x, ClassScope s) { qualified(x, s); return true; }
        @Override public boolean visit(FieldReference x, BlockScope s) { add(x.nameSourcePosition, x.binding); return true; }
        @Override public boolean visit(FieldReference x, ClassScope s) { add(x.nameSourcePosition, x.binding); return true; }
        @Override public boolean visit(MessageSend x, BlockScope s) { add(x.nameSourcePosition, x.binding); return true; }
        @Override public boolean visit(ReferenceExpression x, BlockScope s) {
            if (!x.isConstructorReference()) named(x.nameSourceStart, x.selector, x.getMethodBinding());
            else constructorReference(x, s);
            return true;
        }
        @Override public boolean visit(LabeledStatement x, BlockScope s) { add(x.sourceStart, x.labelEnd + 1, LABEL, 0); return true; }
        @Override public boolean visit(BreakStatement x, BlockScope s) { branch(x); return true; }
        @Override public boolean visit(ContinueStatement x, BlockScope s) { branch(x); return true; }
        @Override public boolean visit(AllocationExpression x, BlockScope s) { allocation(x, s); return true; }
        @Override public boolean visit(QualifiedAllocationExpression x, BlockScope s) { allocation(x, s); return true; }
        @Override public boolean visit(MemberValuePair x, BlockScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(MemberValuePair x, ClassScope s) { named(x.sourceStart, x.name, x.binding); return true; }
        @Override public boolean visit(SingleTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(SingleTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(ArrayTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(ArrayTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(ParameterizedSingleTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(ParameterizedSingleTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(QualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(QualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(ArrayQualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(ArrayQualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(ParameterizedQualifiedTypeReference x, BlockScope s) { type(x, s); return true; }
        @Override public boolean visit(ParameterizedQualifiedTypeReference x, ClassScope s) { type(x, s); return true; }
        @Override public boolean visit(Javadoc x, BlockScope s) { return false; }
        @Override public boolean visit(Javadoc x, ClassScope s) { return false; }
    }
}
