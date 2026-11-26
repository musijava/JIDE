package com.jide.app.lang.completion;

import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import java.util.ArrayDeque;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Initializer;
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;

public final class JavaReturnContext {
    private JavaReturnContext() { }

    public static boolean allowsBareReturn(String source, int caret) {
        if (source == null || caret < 0 || caret > source.length()) return false;
        int start = caret, end = caret;
        while (start > 0 && Character.isJavaIdentifierPart(source.charAt(start - 1))) start--;
        while (end < source.length() && Character.isJavaIdentifierPart(source.charAt(end))) end++;
        // 解析已接受的关键字，而不是 ret 这类未写完的标识符。
        // Parse the accepted keyword, rather than a half-written identifier such as ret.
        String probe = source.substring(0, start) + "return;" + source.substring(end);
        try {
            CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(probe);
            if (unit == null || unit.compilationResult.hasSyntaxError) return false;
            final int target = start;
            final boolean[] allowed = { false };
            unit.traverse(new ASTVisitor() {
                private final ArrayDeque<Boolean> boundaries = new ArrayDeque<Boolean>();
                private boolean enter(boolean bareReturn) { boundaries.push(bareReturn); return true; }
                private void leave() { boundaries.pop(); }
                @Override public boolean visit(MethodDeclaration method, ClassScope scope) {
                    return enter(method.returnType != null && method.returnType.dimensions() == 0
                            && "void".equals(new String(method.returnType.getLastToken())));
                }
                @Override public void endVisit(MethodDeclaration method, ClassScope scope) { leave(); }
                @Override public boolean visit(ConstructorDeclaration method, ClassScope scope) { return enter(true); }
                @Override public void endVisit(ConstructorDeclaration method, ClassScope scope) { leave(); }
                // lambda 的返回属于其函数式方法，该方法类型在此尚未绑定。
                // A lambda's return belongs to its functional method, whose type is not bound here.
                @Override public boolean visit(LambdaExpression lambda, BlockScope scope) { return enter(false); }
                @Override public void endVisit(LambdaExpression lambda, BlockScope scope) { leave(); }
                @Override public boolean visit(Initializer initializer, MethodScope scope) { return enter(false); }
                @Override public void endVisit(Initializer initializer, MethodScope scope) { leave(); }
                @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) { return enter(false); }
                @Override public void endVisit(TypeDeclaration type, CompilationUnitScope scope) { leave(); }
                @Override public boolean visit(TypeDeclaration type, ClassScope scope) { return enter(false); }
                @Override public void endVisit(TypeDeclaration type, ClassScope scope) { leave(); }
                @Override public boolean visit(TypeDeclaration type, BlockScope scope) { return enter(false); }
                @Override public void endVisit(TypeDeclaration type, BlockScope scope) { leave(); }
                @Override public boolean visit(ReturnStatement statement, BlockScope scope) {
                    if (statement.sourceStart == target && statement.expression == null)
                        allowed[0] = !boundaries.isEmpty() && boundaries.peek();
                    return true;
                }
            }, unit.scope);
            return allowed[0];
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
