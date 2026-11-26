package com.jide.app.lang.ecj;

import java.util.Arrays;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.ArrayReference;
import org.eclipse.jdt.internal.compiler.ast.CastExpression;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.ast.FieldReference;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.StringLiteral;
import org.eclipse.jdt.internal.compiler.ast.SuperReference;
import org.eclipse.jdt.internal.compiler.ast.ThisReference;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.PackageBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;

public final class EcjQualifierFinder extends ASTVisitor {

    public static final class Result {
        public final TypeBinding type;
        public final boolean typeContext; // 接收者是类型名(静态上下文) / Type receiver, a static context.
        final String packageName;
        final char[][] shadowedTypeName;
        final Scope shadowedScope;
        final int shadowedStart;
        private Result(TypeBinding type, boolean typeContext, String packageName,
                char[][] shadowedTypeName, Scope shadowedScope, int shadowedStart) {
            this.type = type;
            this.typeContext = typeContext;
            this.packageName = packageName;
            this.shadowedTypeName = shadowedTypeName;
            this.shadowedScope = shadowedScope;
            this.shadowedStart = shadowedStart;
        }
    }

    // 接收者最后一个字符的偏移(已跳过空白/注释)
    // Offset of the receiver's last character, with whitespace and comments skipped.
    private final int end;
    private int bestStart = Integer.MAX_VALUE;
    private TypeBinding type;
    private boolean typeContext;
    private final boolean lookupPackage;
    private String packageName;
    private char[][] shadowedTypeName;
    private Scope shadowedScope;
    private int shadowedStart;

    private EcjQualifierFinder(int end, boolean lookupPackage) {
        this.end = end;
        this.lookupPackage = lookupPackage;
    }

    /**
     * 找不到可用接收者节点时返回 null(调用方再走文本链解析)。
     * 点号前允许空白与注释(j .  /  x /*c*&#47; .), 故先向前跳过它们再匹配节点末尾。
     * Return null when no usable receiver node is found, so the caller falls back to the text
     * chain. Whitespace and comments may precede the dot, so they are skipped backwards before
     * the node end is matched.
     */
    public static Result find(CompilationUnitDeclaration unit, CharSequence source, int dotPos) {
        return find(unit, source, dotPos, false);
    }

    static Result find(CompilationUnitDeclaration unit, CharSequence source, int dotPos,
            boolean lookupPackage) {
        if (unit == null || unit.scope == null || dotPos <= 0 || source == null) return null;
        int end = skipBack(source, dotPos - 1);
        if (end < 0) return null;
        EcjQualifierFinder f = new EcjQualifierFinder(end, lookupPackage);
        try {
            unit.traverse(f, unit.scope);
        } catch (Throwable t) {
            return null;
        }
        if (f.type == null && f.packageName == null && f.shadowedTypeName == null) return null;
        return new Result(f.type, f.typeContext, f.packageName, f.shadowedTypeName, f.shadowedScope, f.shadowedStart);
    }

    /**
     * 点号前接收者的最后一个有效字符下标(跳过空白与注释); 无则 -1
     * Index of the last valid character of the receiver before the dot, skipping whitespace and
     * comments; -1 when there is none.
     */
    public static int receiverEnd(CharSequence src, int dotPos) {
        if (src == null || dotPos <= 0) return -1;
        return skipBack(src, dotPos - 1);
    }

    /**
     * 向前跳过空白与注释(块注释/行注释), 返回最后一个有效字符下标
     * Skip whitespace and comments (block and line) backwards and return the last valid
     * character index.
     */
    private static int skipBack(CharSequence src, int i) {
        while (i >= 0) {
            char c = src.charAt(i);
            if (Character.isWhitespace(c)) { i--; continue; }
            if (c == '/' && i - 1 >= 0 && src.charAt(i - 1) == '*') {
                int open = -1;
                for (int k = i - 2; k >= 1; k--) {
                    if (src.charAt(k) == '*' && src.charAt(k - 1) == '/') { open = k - 1; break; }
                }
                if (open < 0) return i;
                i = open - 1;
                continue;
            }
            break;
        }
        return i;
    }

    private void consider(Expression e) {
        if (e == null) return;
        if (e.resolvedType == null) return;
        if (e.sourceEnd != end) return;          // 必须正好结束在点号前 / It must end exactly before the dot.
        if (e.sourceStart >= bestStart) return;  // 取最深(起点最靠右)的节点 / Keep the deepest node.
        bestStart = e.sourceStart;
        type = e.resolvedType;
        typeContext = isTypeName(e);
    }

    private static boolean isTypeName(Expression e) {
        if (e instanceof SingleNameReference) {
            return ((SingleNameReference) e).binding instanceof ReferenceBinding;
        }
        if (e instanceof QualifiedNameReference) {
            return ((QualifiedNameReference) e).binding instanceof ReferenceBinding;
        }
        if (e instanceof FieldReference) {
            // FieldReference 的绑定必为字段(值接收者)
            // A FieldReference binds a field, so the receiver is a value.
            return false;
        }
        return false;
    }

    private void packagePrefix(char[][] tokens, long[] positions, int limit, Scope scope) {
        if (!lookupPackage || tokens == null || positions == null) return;
        limit = Math.min(limit, Math.min(tokens.length, positions.length));
        if (limit <= 0 || end < (int) positions[0] || end > (int) positions[limit - 1]) return;
        for (int i = 0; i < limit; i++) {
            if ((int) positions[i] == end) {
                resolvePackage(Arrays.copyOf(tokens, i + 1), scope);
                return;
            }
        }
    }

    private void resolvePackage(char[][] prefix, Scope scope) {
        if (scope == null) return;
        Binding binding = scope.getTypeOrPackage(prefix);
        if (binding instanceof PackageBinding && binding.isValidBinding())
            packageName = new String(binding.readableName());
    }

    private void name(SingleNameReference e, Scope scope) {
        consider(e);
        if (lookupPackage && e.sourceEnd == end && !(e.binding instanceof VariableBinding))
            resolvePackage(new char[][] { e.token }, scope);
    }

    private void name(QualifiedNameReference e, Scope scope) {
        consider(e);
        if (!lookupPackage) return;
        if (e.binding instanceof LocalVariableBinding
                || e.binding instanceof FieldBinding && e.indexOfFirstFieldBinding == 1) {
            if (e.binding.isValidBinding()) recordShadowedName(e, scope);
            return;
        }
        // 第一个字段可以跟在限定类型之后。只有该字段之前的 token 才可能是包名。
        // The first field can follow a qualified type. Only tokens before that field can be packages.
        int limit = e.binding instanceof VariableBinding ? Math.max(0, e.indexOfFirstFieldBinding - 1)
                : e.tokens.length;
        packagePrefix(e.tokens, e.sourcePositions, limit, scope);
    }

    private void recordShadowedName(QualifiedNameReference e, Scope scope) {
        long[] positions = e.sourcePositions;
        if (positions == null || positions.length < 2
                || end < (int) positions[1] || end > (int) positions[positions.length - 1]) return;
        for (int i = 1; i < positions.length; i++) {
            if ((int) positions[i] != end) continue;
            // 即使右侧的成员尚未写完，错误恢复也可能已绑定限定符。
            // Recovery may bind the qualifier even when the member to its right is unfinished.
            FieldBinding field = e.otherBindings != null && i - 1 < e.otherBindings.length
                    ? e.otherBindings[i - 1] : null;
            if (field == null || !field.isValidBinding()) {
                shadowedTypeName = Arrays.copyOf(e.tokens, i + 1);
                shadowedScope = scope;
                shadowedStart = (int) (positions[0] >>> 32);
            }
            return;
        }
    }

    @Override public void endVisit(SingleNameReference e, BlockScope s) { name(e, s); }
    @Override public void endVisit(SingleNameReference e, ClassScope s) { name(e, s); }
    @Override public void endVisit(QualifiedNameReference e, BlockScope s) { name(e, s); }
    @Override public void endVisit(QualifiedNameReference e, ClassScope s) { name(e, s); }

    private void typeName(QualifiedTypeReference e, Scope scope) {
        packagePrefix(e.tokens, e.sourcePositions, e.tokens.length, scope);
    }

    @Override public void endVisit(QualifiedTypeReference e, BlockScope s) { typeName(e, s); }
    @Override public void endVisit(QualifiedTypeReference e, ClassScope s) { typeName(e, s); }
    @Override public void endVisit(ArrayQualifiedTypeReference e, BlockScope s) { typeName(e, s); }
    @Override public void endVisit(ArrayQualifiedTypeReference e, ClassScope s) { typeName(e, s); }
    @Override public void endVisit(ParameterizedQualifiedTypeReference e, BlockScope s) { typeName(e, s); }
    @Override public void endVisit(ParameterizedQualifiedTypeReference e, ClassScope s) { typeName(e, s); }

    @Override
    public void endVisit(FieldReference e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(MessageSend e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(ArrayReference e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(StringLiteral e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(ThisReference e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(SuperReference e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(CastExpression e, BlockScope s) { consider(e); }

    @Override
    public void endVisit(AllocationExpression e, BlockScope s) { consider(e); }
}
