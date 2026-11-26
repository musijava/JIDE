package com.jide.app.lang.ecj;

import java.util.ArrayList;

import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.ArrayInitializer;
import org.eclipse.jdt.internal.compiler.ast.Assignment;
import org.eclipse.jdt.internal.compiler.ast.CastExpression;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConditionalExpression;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement;
import org.eclipse.jdt.internal.compiler.lookup.ArrayBinding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;

public final class EcjExpectedType {

    private EcjExpectedType() { }

    /**
     * 找不到期望上下文时返回 null。
     * Return null when the expected-type context is not found.
     */
    public static TypeBinding find(CompilationUnitDeclaration unit, int cursor) {
        if (unit == null || unit.scope == null) return null;
        Finder f = new Finder(cursor);
        try {
            unit.traverse(f, unit.scope);
        } catch (Throwable ignore) { }
        return f.expected;
    }

    /**
     * 值类型 candidate 是否可赋给 expected。
     * 方向: candidate.isCompatibleWith(expected) = "candidate 可赋给 expected"
     * (由 ExpectedTypeTest 的方向判据锁定)。
     * Whether the value type candidate is assignable to expected.
     * Direction: candidate.isCompatibleWith(expected) means "candidate is assignable to expected"
     * (locked by the direction criteria of ExpectedTypeTest).
     */
    public static boolean assignable(TypeBinding expected, TypeBinding candidate) {
        if (expected == null || candidate == null) return false;
        try {
            return candidate.isCompatibleWith(expected);
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static final class Finder extends ASTVisitor {
        private final int cursor;
        private final ArrayList<TypeBinding> returnStack = new ArrayList<TypeBinding>();
        TypeBinding expected;
        private int bestRange = Integer.MAX_VALUE;

        Finder(int cursor) { this.cursor = cursor; }

        /**
         * 只接受包含光标的上下文，取范围最小者（最内层）。
         * Accept only contexts containing the caret, keeping the smallest range, the innermost one.
         */
        void offer(ASTNode node, TypeBinding type) {
            if (node == null || type == null) return;
            if (cursor < node.sourceStart || cursor > node.sourceEnd + 1) return;
            int r = node.sourceEnd - node.sourceStart;
            if (r < bestRange) {
                bestRange = r;
                expected = type;
            }
        }

        void offerArgs(Expression[] args, MethodBinding binding) {
            if (args == null || binding == null || binding.parameters == null) return;
            for (int i = 0; i < args.length; i++) {
                TypeBinding t = null;
                if (i < binding.parameters.length) {
                    t = binding.parameters[i];
                } else if (binding.isVarargs() && binding.parameters.length > 0) {
                    TypeBinding last = binding.parameters[binding.parameters.length - 1];
                    t = (last instanceof ArrayBinding) ? ((ArrayBinding) last).elementsType() : last;
                }
                offer(args[i], t);
            }
        }

        @Override public boolean visit(MethodDeclaration m, ClassScope scope) {
            returnStack.add(m.binding != null ? m.binding.returnType : null);
            return true;
        }

        @Override public void endVisit(MethodDeclaration m, ClassScope scope) {
            if (!returnStack.isEmpty()) returnStack.remove(returnStack.size() - 1);
        }

        @Override public boolean visit(LocalDeclaration d, BlockScope scope) {
            offer(d.initialization, d.type != null ? d.type.resolvedType : null);
            return true;
        }

        @Override public boolean visit(FieldDeclaration f, MethodScope scope) {
            offer(f.initialization, f.type != null ? f.type.resolvedType : null);
            return true;
        }

        @Override public boolean visit(Assignment a, BlockScope scope) {
            offer(a.expression, a.lhs != null ? a.lhs.resolvedType : null);
            return true;
        }

        @Override public boolean visit(MessageSend m, BlockScope scope) {
            offerArgs(m.arguments, m.binding);
            return true;
        }

        @Override public boolean visit(AllocationExpression e, BlockScope scope) {
            offerArgs(e.arguments, e.binding);
            return true;
        }

        @Override public boolean visit(QualifiedAllocationExpression e, BlockScope scope) {
            offerArgs(e.arguments, e.binding);
            return true;
        }

        @Override public boolean visit(ReturnStatement r, BlockScope scope) {
            if (!returnStack.isEmpty()) {
                offer(r.expression, returnStack.get(returnStack.size() - 1));
            }
            return true;
        }

        @Override public boolean visit(ConditionalExpression c, BlockScope scope) {
            offer(c.valueIfTrue, c.resolvedType);
            offer(c.valueIfFalse, c.resolvedType);
            return true;
        }

        @Override public boolean visit(CastExpression c, BlockScope scope) {
            offer(c.expression, c.type != null ? c.type.resolvedType : null);
            return true;
        }

        @Override public boolean visit(ArrayInitializer a, BlockScope scope) {
            if (a.binding != null) {
                TypeBinding el = a.binding.elementsType();
                if (a.expressions != null) {
                    for (Expression e : a.expressions) offer(e, el);
                }
            }
            return true;
        }
    }
}
