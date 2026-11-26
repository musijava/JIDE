package com.jide.app.lang.ecj;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.parser.Parser;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import static org.eclipse.jdt.internal.compiler.parser.TerminalTokens.*;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

final class EcjInlineConstraints {
    private EcjInlineConstraints() { }

    static CompilationUnitDeclaration parse(String source) {
        CompilationUnit input = new CompilationUnit(source.toCharArray(), "Inline.java", "UTF-8");
        Parser parser = new Parser(new ProblemReporter(DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                EcjOptions.create(), new DefaultProblemFactory(Locale.ROOT)), true);
        CompilationUnitDeclaration unit = parser.parse(input, new CompilationResult(input, 0, 1, 1000));
        if (unit != null) {
            parser.getMethodBodies(unit);
            unit.ignoreFurtherInvestigation = false;
        }
        return unit;
    }

    static void collect(String source, int caret, EcjInlineContext.Facts facts, EcjCompletionCore.Cancel cancel) {
        CompilationUnitDeclaration unit = parse(source);
        if (unit == null || unit.types == null || unit.types.length == 0 || cancel.isCancelled()) return;
        final Deque<Region> regions = new ArrayDeque<Region>();
        final List<Region> all = new ArrayList<Region>();
        final List<Name> names = new ArrayList<Name>();
        final Map<LocalDeclaration, Boolean> patterns = new IdentityHashMap<LocalDeclaration, Boolean>();
        final Map<LocalDeclaration, Region> special = new IdentityHashMap<LocalDeclaration, Region>();
        final TypeDeclaration[] owner = { null };
        final AbstractMethodDeclaration[] enclosing = { null };
        unit.traverse(new ASTVisitor() {
            Region enter(ASTNode node, int start, int end, String kind) {
                Region parent = regions.peek();
                Region region = new Region(node, start, end, kind, parent);
                regions.push(region); all.add(region); return region;
            }
            void leave() { regions.pop(); }
            boolean type(TypeDeclaration type) {
                type.ignoreFurtherInvestigation = false;
                enter(type, type.declarationSourceStart, type.declarationSourceEnd, "type");
                if (contains(type.bodyStart, type.bodyEnd, caret)
                        && (owner[0] == null || type.bodyEnd - type.bodyStart < owner[0].bodyEnd - owner[0].bodyStart))
                    owner[0] = type;
                return !cancel.isCancelled();
            }
            boolean method(AbstractMethodDeclaration method) {
                Region r = enter(method, method.declarationSourceStart, method.declarationSourceEnd,
                        method.isConstructor() ? "constructor" : "method");
                if (contains(r.start, r.end, caret)) enclosing[0] = method;
                if (method.arguments != null) for (Argument a : method.arguments) special.put(a, r);
                return !cancel.isCancelled();
            }
            @Override public boolean visit(TypeDeclaration n, CompilationUnitScope s) { return type(n); }
            @Override public boolean visit(TypeDeclaration n, ClassScope s) { return type(n); }
            @Override public boolean visit(TypeDeclaration n, BlockScope s) { return type(n); }
            @Override public void endVisit(TypeDeclaration n, CompilationUnitScope s) { leave(); }
            @Override public void endVisit(TypeDeclaration n, ClassScope s) { leave(); }
            @Override public void endVisit(TypeDeclaration n, BlockScope s) { leave(); }
            @Override public boolean visit(MethodDeclaration n, ClassScope s) { return method(n); }
            @Override public boolean visit(ConstructorDeclaration n, ClassScope s) { return method(n); }
            @Override public void endVisit(MethodDeclaration n, ClassScope s) { leave(); }
            @Override public void endVisit(ConstructorDeclaration n, ClassScope s) { leave(); }
            @Override public boolean visit(Initializer n, MethodScope s) {
                enter(n, n.declarationSourceStart, n.declarationSourceEnd, "initializer"); return true;
            }
            @Override public void endVisit(Initializer n, MethodScope s) { leave(); }
            @Override public boolean visit(Block n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "block"); return true; }
            @Override public void endVisit(Block n, BlockScope s) { leave(); }
            @Override public boolean visit(ForStatement n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "loop"); return true; }
            @Override public void endVisit(ForStatement n, BlockScope s) { leave(); }
            @Override public boolean visit(ForeachStatement n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "loop"); return true; }
            @Override public void endVisit(ForeachStatement n, BlockScope s) { leave(); }
            @Override public boolean visit(WhileStatement n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "loop"); return true; }
            @Override public void endVisit(WhileStatement n, BlockScope s) { leave(); }
            @Override public boolean visit(DoStatement n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "loop"); return true; }
            @Override public void endVisit(DoStatement n, BlockScope s) { leave(); }
            @Override public boolean visit(SwitchStatement n, BlockScope s) { enter(n, n.sourceStart, n.sourceEnd, "switch"); return true; }
            @Override public void endVisit(SwitchStatement n, BlockScope s) { leave(); }
            @Override public boolean visit(LambdaExpression n, BlockScope s) {
                Region r = enter(n, n.sourceStart, n.sourceEnd, "lambda");
                if (n.arguments != null) for (Argument a : n.arguments) special.put(a, r);
                return true;
            }
            @Override public void endVisit(LambdaExpression n, BlockScope s) { leave(); }
            @Override public boolean visit(TryStatement n, BlockScope s) {
                // 资源名的作用域是资源列表与 try 体，不含 catch/finally。
                // Resource names are scoped to the resource list and try body, not catch/finally.
                if (n.resources != null && n.tryBlock != null) for (Statement resource : n.resources)
                    if (resource instanceof LocalDeclaration) special.put((LocalDeclaration) resource,
                            new Region(n, n.sourceStart, n.tryBlock.sourceEnd, "resource", regions.peek()));
                if (n.catchArguments != null && n.catchBlocks != null)
                    for (int i = 0; i < n.catchArguments.length && i < n.catchBlocks.length; i++)
                        if (n.catchBlocks[i] != null) special.put(n.catchArguments[i],
                                new Region(n.catchBlocks[i], n.catchArguments[i].sourceStart,
                                        n.catchBlocks[i].sourceEnd, "catch", regions.peek()));
                return true;
            }
            void local(LocalDeclaration n) {
                Region r = special.containsKey(n) ? special.get(n) : regions.peek();
                if (r != null && n.name != null) names.add(new Name(n, r));
            }
            @Override public boolean visit(LocalDeclaration n, BlockScope s) { local(n); return true; }
            @Override public boolean visit(Argument n, BlockScope s) { local(n); return true; }
            @Override public boolean visit(Argument n, ClassScope s) { local(n); return true; }
            @Override public boolean visit(TypePattern n, BlockScope s) { patterns.put(n.local, true); return true; }
        }, (CompilationUnitScope) null);
        if (cancel.isCancelled()) return;
        Region current = null;
        for (Region r : all) if (contains(r.start, r.end, caret)
                && (current == null || r.end - r.start <= current.end - current.start)) current = r;
        String role = owner[0] == null ? "file/type/import boundary" : "member declaration";
        if (current != null && current.executable() != null) role = "statement/expression in " + current.executable().kind;
        if (enclosing[0] != null && caret <= enclosing[0].bodyStart) role = "unfinished method/constructor declaration";
        boolean localHead = false;
        for (Name name : names) if (!(name.node instanceof Argument)
                && contains(name.node.declarationSourceStart, name.node.sourceEnd + 1, caret)) localHead = true;
        if (localHead) role = "unfinished local variable declaration";
        add(facts, "position", 1000, "generation position: " + role + "; Java " + EcjOptions.sourceLevel()
                + "; insertion only, existing suffix is retained");
        add(facts, "position", 990, "declaration constraints use source spelling, not proof of callable APIs. "
                + "Listed own declarations already exist; do not redeclare. Complete the current partial declaration once.");
        if (enclosing[0] != null) {
            AbstractMethodDeclaration m = enclosing[0];
            add(facts, "position", 980, "enclosing executable: " + signature(m) + (m.isStatic() ? " [static]" : " [instance]")
                    + "; return/throws must match this executable");
        }
        boolean loop = false, sw = false;
        if (current != null) for (Region r = current; r != null && r.node != current.type(); r = r.parent) {
            loop |= r.kind.equals("loop"); sw |= r.kind.equals("switch");
        }
        add(facts, "position", 970, "control context: loop=" + loop + ", switch=" + sw
                + "; obey labels, constructor order and reachability; no extra class/import/member wrappers in an expression/body");
        EcjInlineContext.Focus focus = new EcjInlineContext.Focus(source, caret);
        if (owner[0] != null) {
            TypeDeclaration type = owner[0];
            if (type.methods != null) for (AbstractMethodDeclaration m : type.methods) {
                if (m == null || m.isClinit() || m.isDefaultConstructor() || m.selector == null
                        || contains(m.declarationSourceStart, m.bodyStart, caret)) continue;
                String signature = signature(m);
                add(facts, "own-method", 700 + relevance(focus, m.selector), "already declared "
                        + (m.isConstructor() ? "constructor: " : "method: ") + new String(type.name) + "." + signature);
                if (!localHead && (current == null || current.executable() == null)
                        && !focus.fragment.isEmpty() && new String(m.selector).startsWith(focus.fragment))
                    add(facts, "cursor-conflict", 1300, "cursor declaration fragment '" + focus.fragment
                            + "': DO NOT complete it as " + signature + "; this signature already exists in "
                            + new String(type.name) + ". Use a genuinely different signature/name, or emit nothing.");
            }
            if (type.fields != null) for (FieldDeclaration f : type.fields) {
                if (f == null || f.name == null || f instanceof Initializer
                        || contains(f.declarationSourceStart, f.sourceEnd + 1, caret)) continue;
                add(facts, "own-field", 700 + relevance(focus, f.name), "already declared field/enum constant: "
                        + new String(f.name) + " : " + (f.type == null ? "enum constant" : f.type.toString()));
            }
            if (type.memberTypes != null) for (TypeDeclaration t : type.memberTypes)
                if (!contains(t.declarationSourceStart, t.declarationSourceEnd, caret))
                    add(facts, "own-type", 700 + relevance(focus, t.name), "already declared member type: " + new String(t.name));
        }
        if (current != null && current.executable() != null) for (Name name : names) {
            if (cancel.isCancelled()) return;
            LocalDeclaration n = name.node;
            if (name.region.type() != current.type() || name.region.executable() != current.executable()
                    || name.region.end < caret || n.sourceStart > current.end
                    || contains(n.declarationSourceStart, n.sourceEnd + 1, caret)) continue;
            if (patterns.containsKey(n)) {
                add(facts, "pattern", 800 + relevance(focus, n.name), "pattern declaration (flow-dependent scope): "
                        + new String(n.name) + " : " + n.type
                        + "; do not redeclare where Java flow keeps this binding in scope");
                continue;
            }
            add(facts, "reserved-local", 850 + relevance(focus, n.name), "reserved local/parameter name: "
                    + new String(n.name) + " : " + (n.type == null ? "inferred/unknown" : n.type.toString())
                    + (n.sourceStart >= caret ? " [later overlapping declaration]" : " [already declared]")
                    + ((n.modifiers & 0x10) != 0 ? " [final]" : ""));
            if (localHead && !focus.fragment.isEmpty() && new String(n.name).startsWith(focus.fragment))
                add(facts, "cursor-conflict", 1300, "cursor local declaration fragment '" + focus.fragment
                        + "': DO NOT complete it as '" + new String(n.name)
                        + "'; that name is reserved in overlapping scope. Choose a fresh name or emit nothing.");
        }
        add(facts, "position", 960, "name rules: reuse suitable variables; no overlapping local/parameter declarations, "
                + "including later suffix and candidate's own declarations. Distinct blocks, field shadowing, overloads and inherited overrides can be legal.");
    }

    private static void add(EcjInlineContext.Facts facts, String group, int priority, String text) {
        facts.add(EcjInlineContext.Facts.CONSTRAINT, group, priority, text);
    }

    private static int relevance(EcjInlineContext.Focus focus, char[] name) {
        String text = new String(name);
        return focus.score(text) + (!focus.fragment.isEmpty() && text.startsWith(focus.fragment) ? 300 : 0);
    }

    private static String signature(AbstractMethodDeclaration method) {
        StringBuilder text = new StringBuilder();
        if (method.typeParameters() != null) {
            text.append('<');
            for (int i = 0; i < method.typeParameters().length; i++) {
                if (i > 0) text.append(", ");
                text.append(method.typeParameters()[i]);
            }
            text.append("> ");
        }
        text.append(method.selector).append('(');
        if (method.arguments != null) for (int i = 0; i < method.arguments.length; i++) {
            if (i > 0) text.append(", ");
            Argument a = method.arguments[i];
            text.append(a.type == null ? "?" : a.type.toString()).append(' ').append(a.name);
        }
        text.append(')');
        if (method instanceof MethodDeclaration) text.append(" : ").append(((MethodDeclaration) method).returnType);
        if (method.thrownExceptions != null) for (int i = 0; i < method.thrownExceptions.length; i++)
            text.append(i == 0 ? " throws " : ", ").append(method.thrownExceptions[i]);
        return text.toString();
    }

    private static boolean contains(int start, int end, int caret) { return start <= caret && caret <= end; }

    private static final class Region {
        final ASTNode node;
        final int start, end;
        final String kind;
        final Region parent;
        Region(ASTNode node, int start, int end, String kind, Region parent) {
            this.node = node; this.start = start; this.end = end; this.kind = kind; this.parent = parent;
        }
        ASTNode type() { for (Region r = this; r != null; r = r.parent) if (r.kind.equals("type")) return r.node; return null; }
        Region executable() {
            for (Region r = this; r != null && !r.kind.equals("type"); r = r.parent)
                if (r.kind.equals("method") || r.kind.equals("constructor") || r.kind.equals("initializer")) return r;
            return null;
        }
    }
    private static final class Name {
        final LocalDeclaration node; final Region region;
        Name(LocalDeclaration node, Region region) { this.node = node; this.region = region; }
    }

    /**
     * 声明头必须完整，之后才能把它作为流式预览暴露出去。
     * A declaration head must be complete before any of it is exposed as a streamed preview.
     */
    static int stablePrefix(CompilationUnitDeclaration unit, final String combined, final int caret, final int length) {
        if (unit == null) return 0;
        final int end = caret + length;
        final int[] safe = { lexicalPrefix(combined, caret, length) };
        final Map<LocalDeclaration, Integer> resourceBodies = new IdentityHashMap<LocalDeclaration, Integer>();
        final Map<LocalDeclaration, Boolean> patterns = new IdentityHashMap<LocalDeclaration, Boolean>();
        unit.traverse(new ASTVisitor() {
            void hold(int start) { safe[0] = Math.min(safe[0], Math.max(0, start - caret)); }
            boolean method(AbstractMethodDeclaration n) {
                if (n.isClinit() || n.isDefaultConstructor() || n.declarationSourceStart >= end || n.bodyStart < caret) return true;
                // bodyStart 指向左花括号或结束分号之后。
                // bodyStart points after the opening brace or terminating semicolon.
                int boundary = Math.min(combined.length() - 1, n.bodyStart - 1);
                if (boundary >= end || boundary < 0 || (combined.charAt(boundary) != '{' && combined.charAt(boundary) != ';'))
                    hold(n.declarationSourceStart);
                return true;
            }
            void variable(AbstractVariableDeclaration n) {
                if (n.name == null || n.sourceStart >= end || n.sourceEnd < caret) return;
                int after = n.sourceEnd + 1;
                if (after >= end || (after < combined.length() && Character.isJavaIdentifierPart(combined.charAt(after))))
                    hold(n.declarationSourceStart);
                if (!(n instanceof Argument)) {
                    // 恢复过程中缺失初始化式可能吞掉后面的后缀声明。
                    // 等声明结束符出现后，才相信重复的诊断。
                    // A missing initializer can swallow a later suffix declaration during recovery.
                    // Wait for the declaration terminator before trusting duplicate diagnostics.
                    Integer body = resourceBodies.get(n);
                    if (body != null ? body >= end : !patterns.containsKey(n)
                            && !terminated(combined, n.declarationSourceEnd, end))
                        hold(n.declarationSourceStart);
                }
            }
            boolean type(TypeDeclaration n) {
                n.ignoreFurtherInvestigation = false;
                if (n.name != null && n.name.length > 0 && n.declarationSourceStart < end && n.bodyStart >= caret) {
                    int boundary = Math.min(combined.length() - 1, n.bodyStart - 1);
                    if (boundary >= end || boundary < 0 || combined.charAt(boundary) != '{') hold(n.declarationSourceStart);
                }
                return true;
            }
            @Override public boolean visit(MethodDeclaration n, ClassScope s) { return method(n); }
            @Override public boolean visit(ConstructorDeclaration n, ClassScope s) { return method(n); }
            @Override public boolean visit(LocalDeclaration n, BlockScope s) { variable(n); return true; }
            @Override public boolean visit(Argument n, BlockScope s) { variable(n); return true; }
            @Override public boolean visit(Argument n, ClassScope s) { variable(n); return true; }
            @Override public boolean visit(FieldDeclaration n, MethodScope s) { variable(n); return true; }
            @Override public boolean visit(TypePattern n, BlockScope s) { patterns.put(n.local, true); return true; }
            @Override public boolean visit(TryStatement n, BlockScope s) {
                if (n.resources != null && n.tryBlock != null) for (Statement resource : n.resources)
                    if (resource instanceof LocalDeclaration) resourceBodies.put((LocalDeclaration) resource, n.tryBlock.sourceStart);
                return true;
            }
            @Override public boolean visit(TypeDeclaration n, CompilationUnitScope s) { return type(n); }
            @Override public boolean visit(TypeDeclaration n, ClassScope s) { return type(n); }
            @Override public boolean visit(TypeDeclaration n, BlockScope s) { return type(n); }
        }, unit.scope);
        return safe[0];
    }

    private static boolean terminated(String text, int position, int end) {
        if (position < 0 || position >= end) return false;
        char c = text.charAt(position);
        if (c == ';' || c == ',' || c == ':') return true;
        // for 循环局部变量在初始化式处结束，而不是在其后的分隔符处。
        // For-loop locals end at the initializer rather than at its following separator.
        Scanner scanner = new Scanner();
        scanner.setSource(text.toCharArray());
        scanner.resetTo(position + 1, end - 1);
        try {
            int token = scanner.getNextToken();
            return token == TokenNameSEMICOLON || token == TokenNameCOMMA || token == TokenNameCOLON;
        } catch (org.eclipse.jdt.core.compiler.InvalidInputException incomplete) { return false; }
    }

    private static int lexicalPrefix(String combined, int caret, int length) {
        // 恢复过程可能整体漏掉声明，直到它的第一个名字出现。
        // 类型/修饰符/名字这类有歧义的起始部分保持不公开；真正的表达式运算符与调用仍可流式输出。
        // Recovery can omit a declaration entirely until its first name arrives. Keep ambiguous
        // type/modifier/name starts private; real expression operators/calls can still stream.
        Scanner scanner = new Scanner();
        scanner.setSource(combined.toCharArray());
        scanner.resetTo(0, caret + length - 1);
        int start = 0, first = TokenNameNotAToken;
        int parens = 0, headerStart = -1, headerDepth = 0;
        boolean expression = false, incompleteLiteral = false;
        try {
            for (int token; (token = scanner.getNextToken()) != TokenNameEOF;) {
                if (headerStart < 0 && (token == TokenNametry || token == TokenNamecatch || token == TokenNamefor
                        || token == TokenNameif || token == TokenNamewhile || token == TokenNameswitch)) {
                    headerStart = scanner.startPosition; headerDepth = parens;
                }
                if (token == TokenNameLPAREN) parens++;
                else if (token == TokenNameRPAREN) parens--;
                if ((token == TokenNameLBRACE || token == TokenNameSEMICOLON) && parens == headerDepth)
                    headerStart = -1;
                if (token == TokenNameSEMICOLON || token == TokenNameLBRACE || token == TokenNameRBRACE
                        || token == TokenNameARROW) {
                    start = scanner.currentPosition; first = TokenNameNotAToken; expression = false;
                    continue;
                }
                if (first == TokenNameNotAToken) { first = token; start = scanner.startPosition; }
                if (first != TokenNamecatch && (token == TokenNameEQUAL || token == TokenNameLPAREN || token == TokenNamePLUS
                        || token == TokenNameMINUS || token == TokenNamePLUS_PLUS || token == TokenNameMINUS_MINUS
                        || token == TokenNamePLUS_EQUAL || token == TokenNameMINUS_EQUAL
                        || token == TokenNameAND_AND || token == TokenNameOR_OR || token == TokenNameCOLON))
                    expression = true;
            }
        } catch (org.eclipse.jdt.core.compiler.InvalidInputException incomplete) {
            // 即使字符串或注释只写了一半，也要保留外层声明与头部的暂缓。
            // Preserve the outer declaration/header hold even while a string/comment is partial.
            incompleteLiteral = scanner.startPosition >= caret;
        }
        boolean possibleDeclaration = first == TokenNameIdentifier || first == TokenNameAT
                || first == TokenNamepublic || first == TokenNameprotected || first == TokenNameprivate
                || first == TokenNamestatic || first == TokenNamefinal || first == TokenNameabstract
                || first == TokenNamenative || first == TokenNamesynchronized || first == TokenNamestrictfp
                || first == TokenNametransient || first == TokenNamevolatile || first == TokenNamevoid
                || first == TokenNameint || first == TokenNameboolean || first == TokenNamebyte
                || first == TokenNamechar || first == TokenNamedouble || first == TokenNamefloat
                || first == TokenNamelong || first == TokenNameshort || first == TokenNameclass
                || first == TokenNameinterface || first == TokenNameenum || first == TokenNamecase
                || first == TokenNamedefault || first == TokenNamecatch || first == TokenNameRestrictedIdentifierrecord;
        int safe = possibleDeclaration && (!expression || incompleteLiteral) ? Math.max(0, start - caret) : length;
        return headerStart < 0 ? safe : Math.min(safe, Math.max(0, headerStart - caret));
    }
}
