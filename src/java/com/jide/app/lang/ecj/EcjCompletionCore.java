package com.jide.app.lang.ecj;

import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.AbstractVariableDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.Block;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.DoStatement;
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ForeachStatement;
import org.eclipse.jdt.internal.compiler.ast.ForStatement;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression;
import org.eclipse.jdt.internal.compiler.ast.IfStatement;
import org.eclipse.jdt.internal.compiler.ast.LabeledStatement;
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference;
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Initializer;
import org.eclipse.jdt.internal.compiler.ast.Statement;
import org.eclipse.jdt.internal.compiler.ast.SwitchStatement;
import org.eclipse.jdt.internal.compiler.ast.SynchronizedStatement;
import org.eclipse.jdt.internal.compiler.ast.TryStatement;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.ast.WhileStatement;
import org.eclipse.jdt.internal.compiler.lookup.ArrayBinding;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.ClassScope;
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodScope;
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding;
import org.eclipse.jdt.internal.compiler.lookup.Binding;
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.PackageBinding;
import org.eclipse.jdt.internal.compiler.lookup.ParameterizedTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.SourceTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.Scope;
import org.eclipse.jdt.internal.compiler.lookup.TagBits;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeVariableBinding;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.core.compiler.CharOperation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import com.jide.app.editor.AutoPair;
import com.jide.app.lang.JType;
import com.jide.app.lang.JTypes;
import com.jide.app.lang.ReceiverTypes;
import com.jide.app.lang.SourceTypeParser;
import com.jide.app.lang.TypeNames;
import com.jide.app.lang.completion.Assignability;
import com.jide.app.lang.completion.ClasspathTypeIndex;
import com.jide.app.lang.completion.ClassSignatures;
import com.jide.app.lang.completion.CompletionMatching;
import com.jide.app.lang.completion.CompletionRank;
import com.jide.app.lang.completion.JavaCompletionContext;
import com.jide.app.lang.completion.ImportCompletion;
import com.jide.app.lang.completion.JdkMembers;
import com.jide.app.lang.completion.MemberTable;
import com.jide.app.lang.completion.ParameterInfo;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.project.ProjectSourceModel;
import com.jide.app.lang.quickfix.JavaQuickFix;

public final class EcjCompletionCore {

    public static final int K_VAR = 0;     // 局部变量/参数 / Local variable or parameter.
    public static final int K_FIELD = 1;   // 字段 / Field.
    public static final int K_METHOD = 2;  // 方法 / Method.
    public static final int K_TYPE = 3;    // 类型名 / Type name.
    // JDK 成员表命中（不区分方法/字段）。
    // JDK member table hit, whether a method or a field.
    public static final int K_MEMBER = 4;
    // 语言关键字（仅标识符上下文）。
    // Language keyword, in identifier context only.
    public static final int K_KEYWORD = 5;

    /**
     * 关键字候选里的“组合项”（`else` 存在时附带 `else if`，选中后展开成与 `if` 同形的骨架）。
     * The combined entry among keyword candidates: `else` also offers `else if`, which expands into an
     * `if`-shaped skeleton when accepted.
     */
    private static final String[] HEAD_KEYWORD_EXTRAS = { AutoPair.ELSE_IF };

    /**
     * 追加“组合关键字”候选（`else if`）；供两处关键字收集点共用，同一语义不写两遍。
     * Appends the combined keyword candidate (`else if`), shared by both keyword collection points so
     * the same semantics are written once.
     */
    private static void addKeywordExtras(Collection<String> keywords, String prefix, boolean cs,
            LinkedSet seen, List<Entry> out) {
        if (keywords == null || !keywords.contains("else")) return;
        for (String extra : HEAD_KEYWORD_EXTRAS) {
            if (match(extra, prefix, cs) && seen.add(extra)) {
                out.add(new Entry(extra, K_KEYWORD, "keyword"));
            }
        }
    }

    public static final class Entry {
        public final String text;
        public final int kind;
        // 右侧灰色注释：变量与字段为类型，方法为返回类型。
        // Right-hand grey note: the type for variables and fields, the return type for methods.
        public final String detail;
        // 方法参数类型列表（如 "String, int"，无参为 ""）；非方法为 null。
        // Method parameter type list ("String, int", empty without parameters); null for non-methods.
        public final String params;
        /**
         * 完整类型签名，仅用于显示上的区分；插入与排序使用 detail/params。
         * Full type signatures exclusively for display disambiguation; insertion/ranking use detail/params.
         */
        public final String presentationDetail, presentationParams;
        public final String owner;
        public final boolean staticMember;
        /**
         * 成员由实际接收者类型声明；继承来的成员保持非直接成员。
         * Member is declared by the effective receiver type; inherited members remain plain.
         */
        public final boolean directMember;
        final MethodBinding methodBinding;
        // 提供方来源元数据；相关度另行比较。
        // Provider source metadata; relevance is compared separately.
        public final int priority;
        /**
         * 不可变事实，弹窗过滤更长的前缀时保留。
         * Immutable facts, retained when the popup filters a longer prefix.
         */
        public final CompletionRank.Relevance relevance;
        public final String statisticsKey;
        public Entry(String text, int kind) {
            this(text, kind, null, null);
        }
        public Entry(String text, int kind, String detail) {
            this(text, kind, detail, null);
        }
        public Entry(String text, int kind, String detail, String params) {
            this(text, kind, detail, params, 0);
        }
        public Entry(String text, int kind, String detail, String params, int priority) {
            this(text, kind, detail, params, priority, null, false, null);
        }
        /**
         * 面向辅助补全提供方的公开构造函数，可携带元数据。
         * Public metadata-bearing constructor for auxiliary completion providers.
         */
        public Entry(String text, int kind, String detail, String params, int priority,
                String owner, boolean staticMember) {
            this(text, kind, detail, params, priority, owner, staticMember, null);
        }
        Entry(String text, int kind, String detail, String params, int priority,
                String owner, boolean staticMember, MethodBinding methodBinding) {
            this(text, kind, detail, params, priority, owner, staticMember, methodBinding,
                    CompletionRank.Relevance.NONE, false, detail, params);
        }
        private Entry(String text, int kind, String detail, String params, int priority,
                String owner, boolean staticMember, MethodBinding methodBinding,
                CompletionRank.Relevance relevance, boolean directMember,
                String presentationDetail, String presentationParams) {
            this.owner = owner;
            this.staticMember = staticMember;
            this.directMember = directMember && (kind == K_MEMBER || kind == K_METHOD || kind == K_FIELD);
            this.methodBinding = methodBinding;
            this.text = text;
            this.kind = kind;
            this.detail = detail;
            this.params = params;
            this.presentationDetail = presentationDetail;
            this.presentationParams = presentationParams;
            this.priority = priority;
            this.relevance = relevance;
            this.statisticsKey = CompletionRank.statisticsKey(this);
        }
        public Entry withRelevance(CompletionRank.Relevance facts) {
            return new Entry(text, kind, detail, params, priority, owner, staticMember,
                    methodBinding, facts, directMember, presentationDetail, presentationParams);
        }
        public Entry withDirectMember(boolean direct) {
            return new Entry(text, kind, detail, params, priority, owner, staticMember,
                    methodBinding, relevance, direct, presentationDetail, presentationParams);
        }
        public Entry withPresentationTypes(String fullDetail, String fullParams) {
            return new Entry(text, kind, detail, params, priority, owner, staticMember,
                    methodBinding, relevance, directMember, fullDetail, fullParams);
        }
    }

    private static final class TypeInfo {
        final String name;
        final ArrayList<String> instanceMethods = new ArrayList<String>();
        final ArrayList<String> staticMethods = new ArrayList<String>();
        final ArrayList<String> instanceFields = new ArrayList<String>();
        final ArrayList<String> staticFields = new ArrayList<String>();
        // 字段名 → 类型简单名。
        // Field name to simple type name.
        final Map<String, String> fieldTypes = new HashMap<String, String>();
        // 方法名 → 返回类型简单名。
        // Method name to simple return type name.
        final Map<String, String> methodRets = new HashMap<String, String>();
        // 方法名 → 参数类型列表。
        // Method name to parameter type list.
        final Map<String, String> methodParams = new HashMap<String, String>();
        TypeInfo(String name) { this.name = name; }
    }

    private static final class LocalInfo {
        final String name;
        final String typeName;
        // 声明处的类型，保留下泛型与维度用于索引。
        // Scoped declaration with generics/dimensions retained for the index.
        final String declaredType;
        // 绑定路径可用时为真实类型，否则为 null。
        // The real type when the binding path is available, null otherwise.
        final TypeBinding binding;
        final int declarationStart;
        LocalInfo(String name, String typeName) {
            this(name, typeName, null);
        }
        LocalInfo(String name, String typeName, TypeBinding binding) {
            this(name, typeName, binding, typeName);
        }
        LocalInfo(String name, String typeName, TypeBinding binding, String declaredType) {
            this(name, typeName, binding, declaredType, -1);
        }
        LocalInfo(String name, String typeName, TypeBinding binding, String declaredType, int declarationStart) {
            this.name = name;
            this.typeName = typeName;
            this.binding = binding;
            this.declaredType = declaredType;
            this.declarationStart = declarationStart;
        }
    }

    private EcjCompletionCore() { }

    /**
     * 每个请求各自固定名称匹配模式，与其他工作线程无关。
     * Each request fixes its name matching mode independently of other worker threads.
     */
    private static boolean match(String text, String prefix, boolean cs) {
        return CompletionMatching.matches(text, prefix, cs, currentMatchMode());
    }

    private static String currentMatchMode() {
        EngineContext context = ACTIVE_ENGINE.get();
        return context == null ? CompletionMatching.PREFIX : context.matchMode;
    }

    /**
     * 成员补全触发判定（视图与测试共用的单一事实源）。
     * 只依据语法事实：光标紧跟一个 '.' 且不是 '..'。
     * 不做“点号前必须是标识符/括号”之类的文本猜测——是不是合法成员位置、
     * 接收者是谁、该出哪些候选，一律由解析结果决定（解析不到即无候选，与 IDE 一致）。
     * Whether member completion is triggered; the single source of truth shared by the view and tests.
     * Only syntax facts count: the caret follows a '.' that is not '..'.
     * No text guessing such as "a dot must follow an identifier or a bracket": whether the position is
     * a legal member position, who the receiver is and which candidates apply all follow from the
     * parse result, and an unresolved receiver yields no candidates, as in the IDE.
     */
    public static boolean isMemberTrigger(CharSequence line, int col) {
        if (line == null || col < 1 || col > line.length()) return false;
        if (line.charAt(col - 1) != '.') return false;
        return col < 2 || line.charAt(col - 2) != '.';
    }

    public interface Cancel {
        Cancel NEVER = new Cancel() {
            @Override public boolean isCancelled() { return false; }
        };
        boolean isCancelled();
    }

    /**
     * 光标处的补全候选（绝对偏移 cursor、大小写不敏感、无关键字）；任何异常都回退到空表。
     * Completion candidates at the caret (absolute cursor offset, case-insensitive, no keywords);
     * any exception falls back to an empty list.
     */
    public static List<Entry> complete(String source, int cursor) {
        return complete(source, cursor, false, null, (String) null);
    }

    /**
     * 光标处的补全候选；caseSensitive 控制前缀匹配的大小写，keywords 只在标识符上下文追加。
     * Completion candidates at the caret; caseSensitive controls prefix case sensitivity, and keywords
     * are appended in identifier context only.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords) {
        return complete(source, cursor, caseSensitive, keywords, (String) null);
    }

    /**
     * 光标处的补全候选；classpathJar 非空时优先走真实类型绑定（resolve），
     * 失败或没有类路径时回退到名字匹配的旧路径。
     * Completion candidates at the caret; when classpathJar is set, real type binding (resolve) comes
     * first, and a failure or a missing classpath falls back to the old name-matching path.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String classpathJar) {
        return complete(source, cursor, caseSensitive, keywords,
                classpathJar == null ? null : new String[] { classpathJar },
                Cancel.NEVER, null);
    }

    /**
     * 带取消令牌的补全：在阶段边界检查，已取消则尽快返回（结果由调用方按代际丢弃）。
     * Completion with a cancel token: checked at stage boundaries, returning early once cancelled,
     * with the caller discarding results by generation.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String classpathJar, Cancel cancel) {
        return complete(source, cursor, caseSensitive, keywords,
                classpathJar == null ? null : new String[] { classpathJar }, cancel, null);
    }

    /**
     * 工程级多根类路径（对齐 IDEA library roots）：jar 与 class 目录按顺序解析。
     * Project-wide classpath with multiple roots (aligned with IDEA library roots): jar files and class
     * directories are resolved in order.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String[] classpathRoots) {
        return complete(source, cursor, caseSensitive, keywords, classpathRoots,
                Cancel.NEVER, null);
    }

    /**
     * 使用频率是独立的 CompletionStatistics 快照，按上下文符号标识索引。
     * Usage is a detached CompletionStatistics snapshot keyed by contextual symbol identity.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String classpathJar, Cancel cancel,
            Map<String, Integer> usage) {
        return complete(source, cursor, caseSensitive, keywords,
                classpathJar == null ? null : new String[] { classpathJar }, cancel, usage);
    }

    /**
     * 参数提示：光标在某次调用的实参表内时，给出该方法名在接收者上的候选方法（含参数表），
     * 按适用性排序（能容纳当前实参个数的在前）。
     *
     * 复用补全的成员收集路径（自研索引优先 / ECJ 绑定兜底），只是把“输入前缀”换成方法名 ——
     * 于是“接收者解析、继承链、可见性、泛型替换”这些口径与补全完全一致，不另建一套。
     * 上下文判定在纯类 {@link ParameterInfo} 里（词法级），这里只做解析与收集。
     * Parameter hints: when the caret is inside a call's argument list, the methods of this name on the
     * receiver are offered with their parameter lists, sorted by applicability so methods that can hold
     * the current argument count come first.
     *
     * The member collection path of completion is reused (own index first, ECJ bindings as a fallback)
     * with the typed prefix replaced by the method name, so receiver resolution, inheritance chains,
     * visibility and generic substitution behave exactly as in completion.
     * Context detection lives in the plain {@link ParameterInfo} class (lexical); this code only
     * resolves and collects.
     */
    public static List<Entry> parameterInfo(String source, int caret, String[] classpathRoots) {
        return parameterInfo(source, caret, classpathRoots, Cancel.NEVER);
    }

    /**
     * 参数提示的可取消入口；解析器正在执行时，会在解析结束后停止后续候选收集。
     * Cancellable entry point for parameter hints; while the parser runs, later candidate collection
     * stops after the parse finishes.
     */
    public static List<Entry> parameterInfo(String source, int caret, String[] classpathRoots,
            Cancel cancel) {
        return parameterInfo(source, caret, classpathRoots, cancel, null, null);
    }

    /**
     * 参数提示与诊断、补全使用同一份不可变工作副本。
     * Parameter hints use the same immutable working copies as diagnostics and completion.
     */
    public static List<Entry> parameterInfo(String source, int caret, String[] classpathRoots,
            Cancel cancel, String filePath, ProjectSourceModel.Snapshot snapshot) {
        if (source == null || Thread.currentThread().isInterrupted() || cancel != null && cancel.isCancelled())
            return new ArrayList<Entry>();
        return parameterInfo(source, ParameterInfo.contextAt(source, caret), classpathRoots, cancel, filePath, snapshot);
    }

    /**
     * 复用编辑器工作线程为本份源码算出的参数上下文。
     * Reuse the parameter context of this exact source, as computed by the editor worker.
     */
    public static List<Entry> parameterInfo(String source, ParameterInfo.Context ctx, String[] classpathRoots,
            Cancel cancel, String filePath, ProjectSourceModel.Snapshot snapshot) {
        List<Entry> out = new ArrayList<Entry>();
        if (cancel == null) cancel = Cancel.NEVER;
        if (source == null || ctx == null || cancel.isCancelled() || Thread.currentThread().isInterrupted()) return out;
        snapshot = snapshot == null ? null : snapshot.withCurrentSource(filePath, source);
        EngineContext previous = ACTIVE_ENGINE.get();
        try {
            enterEngineCall(classpathRoots, snapshot, cancel);
            if (cancel.isCancelled()) return out;
            EcjResolveCore.Result r = EcjResolveCore.resolve(source, classpathRoots,
                    filePath, snapshot, cancel);
            rememberSourceTypes(r);
            if (cancel.isCancelled()) return out;
            if (r == null || r.unit == null) return out;
            if (ctx.constructor) {
                List<Entry> constructors = constructorInfo(ctx, r.unit);
                return cancel.isCancelled() ? out : filterParameterTypes(constructors, ctx, r.unit);
            }
            List<Entry> raw = new ArrayList<Entry>();
            boolean member = ctx.dotBefore >= 0;
            try {
                EcjQualifierFinder.Result qualifier = member
                        ? EcjQualifierFinder.find(r.unit, source, ctx.dotBefore, true) : null;
                completeBound(source, ctx.openParen, member ? ctx.dotBefore : -1, ctx.methodName, member,
                        r.unit, raw, mParameterInfoCaseSensitive, null, null, false, qualifier);
            } catch (Throwable ignore) {
                return out;
            }
            if (cancel.isCancelled()) return out;
            for (Entry e : raw) {
                // 只要方法（有参数表）。
                // Methods only, that is, entries that have a parameter list.
                if (e == null || e.text == null || e.params == null) continue;
                // 只要同名重载。
                // Same-name overloads only.
                if (!e.text.equals(ctx.methodName)) continue;
                out.add(e);
            }
            if (cancel.isCancelled()) return new ArrayList<Entry>();
            // 先检查所有同名重载，再按实参个数与类型过滤：选中的无参重载
            // 在存在带参重载时也必须给出提示。
            // Inspect all same-name overloads before arity/type filtering: a selected
            // zero-argument overload must still have hints if parameterized overloads exist.
            boolean hasParameters = false;
            for (Entry e : out) if (e.params.trim().length() > 0) { hasParameters = true; break; }
            if (!hasParameters) return new ArrayList<Entry>();
            return filterParameterTypes(ParameterInfo.sortForContext(out, ctx), ctx, r.unit);
        } catch (java.util.concurrent.CancellationException cancelled) {
            return new ArrayList<Entry>();
        } finally {
            leaveEngineCall(previous);
        }
    }

    /**
     * 为每个实参使用已解析的实参类型，与光标位置无关。
     * Use resolved argument types for every argument, independent of caret position.
     */
    private static List<Entry> filterParameterTypes(List<Entry> entries,
            final ParameterInfo.Context ctx, CompilationUnitDeclaration unit) {
        final org.eclipse.jdt.internal.compiler.ast.Expression[][] arguments =
                new org.eclipse.jdt.internal.compiler.ast.Expression[1][];
        final MethodBinding[] selected = new MethodBinding[1];
        try {
            unit.traverse(new ASTVisitor() {
                @Override public boolean visit(MessageSend call, BlockScope scope) {
                    int end = (int) call.nameSourcePosition;
                    if (new String(call.selector).equals(ctx.methodName)
                            && end < ctx.openParen && ctx.openParen - end < 8) {
                        arguments[0] = call.arguments;
                        selected[0] = call.binding;
                    }
                    return true;
                }
                @Override public boolean visit(org.eclipse.jdt.internal.compiler.ast.AllocationExpression call, BlockScope scope) {
                    if (ctx.constructor && call.sourceStart <= ctx.openParen
                            && call.sourceEnd >= ctx.openParen) {
                        arguments[0] = call.arguments; selected[0] = call.binding;
                    }
                    return true;
                }
            }, unit.scope);
        } catch (Throwable ignored) { }
        List<Entry> compatible = new ArrayList<Entry>();
        boolean known = false;
        final java.util.Map<Entry,Integer> scores = new java.util.HashMap<Entry,Integer>();
        java.util.Map<Integer,Integer> best = new java.util.HashMap<Integer,Integer>();
        for (Entry e : entries) {
            MethodBinding m = e.methodBinding;
            if (m == null) { compatible.add(e); continue; }
            boolean ok = true;
            int score = 0;
            if (arguments[0] != null) for (int i = 0; i < arguments[0].length; i++) {
                org.eclipse.jdt.internal.compiler.ast.Expression arg = arguments[0][i];
                TypeBinding actual = arg == null ? null : arg.resolvedType;
                if (actual == null || !actual.isValidBinding()) continue;
                known = true;
                if (i >= m.parameters.length && !m.isVarargs()) { ok = false; break; }
                if (m.parameters.length == 0) { ok = false; break; }
                TypeBinding formal = m.parameters[Math.min(i, m.parameters.length - 1)];
                if (m.isVarargs() && i >= m.parameters.length - 1 && formal instanceof ArrayBinding)
                    formal = ((ArrayBinding) formal).elementsType();
                if (!readable(actual).equals(readable(formal))) score++;
                if (!actual.isCompatibleWith(formal) && !actual.isBoxingCompatibleWith(formal, unit.scope)) {
                    ok = false; break;
                }
            }
            if (ok) {
                compatible.add(e); scores.put(e, score);
                Integer previous = best.get(m.parameters.length);
                if (previous == null || score < previous) best.put(m.parameters.length, score);
            }
        }
        List<Entry> result = known && !compatible.isEmpty() ? compatible : entries;
        // 一个有效且已解析的完整调用具有权威性（包括最具体的子类重载与
        // 基本类型加宽/装箱判定）。
        // A valid resolved complete invocation is authoritative (including most
        // specific child overload and primitive widening/boxing decisions).
        if (ctx.completed && known && selected[0] != null && selected[0].isValidBinding()) {
            List<Entry> resolved = new ArrayList<Entry>();
            for (Entry e : result) if (e.methodBinding != null
                    && java.util.Arrays.equals(e.methodBinding.original().computeUniqueKey(),
                            selected[0].original().computeUniqueKey())) resolved.add(e);
            if (!resolved.isEmpty()) return resolved;
        }
        if (known && arguments[0] != null) {
            List<Entry> preferred = new ArrayList<Entry>();
            for (Entry e : result) {
                Integer score = scores.get(e);
                if (score == null || score.equals(best.get(e.methodBinding.parameters.length))) preferred.add(e);
            }
            if (!preferred.isEmpty()) result = preferred;
        }
        final boolean hasTypes = known;
        java.util.Collections.sort(result, new java.util.Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                int count = Integer.compare(ParameterInfo.countParams(a.params), ParameterInfo.countParams(b.params));
                if (count != 0) return count;
                MethodBinding ma = a.methodBinding, mb = b.methodBinding;
                if (ma == null || mb == null || ma.parameters.length != mb.parameters.length) return 0;
                boolean aSub = false, bSub = false;
                for (int i = 0; i < ma.parameters.length; i++) {
                    TypeBinding ta = ma.parameters[i], tb = mb.parameters[i];
                    if (ta == tb) continue;
                    aSub |= ta.isCompatibleWith(tb); bSub |= tb.isCompatibleWith(ta);
                }
                if (aSub == bSub) return 0;
                return aSub ? (hasTypes ? -1 : 1) : (hasTypes ? 1 : -1);
            }
        });
        return result;
    }

    /**
     * 构造器参数提示（`new Foo(`）：先按作用域解析类型名，再取该类型的构造器。
     * 解析不到就不给提示（拼错的类型名、同文件声明的源码类型等）—— 不猜。
     * Constructor parameter hints (`new Foo(`): resolve the type name in scope first, then read that
     * type's constructors.
     * Nothing is offered when the type cannot be resolved (a misspelled type name, a source type
     * declared in the same file), never a guess.
     */
    private static List<Entry> constructorInfo(ParameterInfo.Context ctx,
            CompilationUnitDeclaration unit) {
        List<Entry> out = new ArrayList<Entry>();
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null) return out;
        String typeText = (ctx.qualifier == null)
                ? ctx.methodName : (ctx.qualifier + "." + ctx.methodName);
        TypeNames.Context tctx = typeNamesContext(unit);
        JType t = TypeNames.qualify(idx, SourceTypeParser.parse(typeText), tctx);
        if (t == null || t.name == null || !idx.has(t.name)) return out;
        final ReferenceBinding[] owner = new ReferenceBinding[1];
        try {
            unit.traverse(new ASTVisitor() {
                public boolean visit(org.eclipse.jdt.internal.compiler.ast.AllocationExpression call, BlockScope scope) {
                    if (call.type != null && call.type.sourceEnd < ctx.openParen
                            && ctx.openParen - call.type.sourceEnd < 8)
                        owner[0] = toReference(call.resolvedType);
                    return true;
                }
            }, unit.scope);
        } catch (Throwable ignored) { }
        MethodBinding[] bindings = owner[0] == null ? null : owner[0].availableMethods();
        for (MemberTable.Member m : MemberTable.constructors(idx, t)) {
            if (m == null || m.parameters == null) continue;
            String display = engineParamsDisplay(m.parameters);
            MethodBinding bound = null;
            if (bindings != null) for (MethodBinding candidate : bindings)
                if (candidate.isConstructor() && paramsDisplay(candidate.parameters).equals(display)) {
                    bound = candidate; break;
                }
            if (bound != null) display = paramsDisplay(bound.parameters, bound.isVarargs());
            out.add(new Entry(ctx.methodName, K_TYPE, t.display(), display, 0, t.display(), false, bound)
                    .withPresentationTypes(t.full(), bound==null?engineParamsFull(m.parameters,m.varargs):presentationParams(bound.parameters,bound.isVarargs())));
        }
        return ParameterInfo.sortForContext(out, ctx);
    }

    /**
     * 参数提示按精确名匹配（不随补全的大小写设置漂移）。
     * Parameter hints match names exactly, independent of the completion case setting.
     */
    private static final boolean mParameterInfoCaseSensitive = true;

    /**
     * 工程级多根类路径 + 取消令牌 + 使用频率统计。
     * Project-wide classpath roots, a cancel token and usage statistics.
     */
    /**
     * dummy 标识符（IDEA 的 dummy identifier）：为让残缺源码能解析，光标处会补一个标识符。
     * 它必须满足两点：① 用户不可能真的敲出这个名字（故用不可能拼出的长 sentinel）；
     * ② 候选里必须把它整条滤掉 —— 否则光标处的 dummy 会与用户已输入的前缀拼成一个“已声明变量”。
     * The dummy identifier (IDEA's dummy identifier): an identifier is inserted at the caret so
     * incomplete source still parses.
     * It must satisfy two conditions: (1) the user could never type this name, hence the long sentinel
     * that cannot be spelled by accident; (2) it must be filtered out of the candidates as a whole,
     * because otherwise the dummy at the caret joins the already typed prefix into a "declared
     * variable".
     */
    private static final String DUMMY_IDENT = "dshDummyRulezzz";

    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String[] classpathRoots, Cancel cancel,
            Map<String, Integer> usage) {
        return complete(source, cursor, caseSensitive, keywords, classpathRoots,
                cancel, usage, null, null);
    }

    /**
     * 针对调用方捕获的那一份编辑器/工程工作副本代际做补全。
     * Complete against the exact editor/project working-copy generation captured by the caller.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String[] classpathRoots, Cancel cancel,
            Map<String, Integer> usage, String filePath, ProjectSourceModel.Snapshot snapshot) {
        return complete(source, cursor, caseSensitive, keywords, classpathRoots, cancel,
                usage, filePath, snapshot, CompletionMatching.PREFIX);
    }

    /**
     * 匹配偏好既影响收集，也影响最终弹窗过滤。
     * Matching preferences affect collection as well as the final popup filter.
     */
    public static List<Entry> complete(String source, int cursor, boolean caseSensitive,
            Collection<String> keywords, String[] classpathRoots, Cancel cancel,
            Map<String, Integer> usage, String filePath, ProjectSourceModel.Snapshot snapshot, String matchMode) {
        List<Entry> out = new ArrayList<Entry>();
        if (cancel == null) cancel = Cancel.NEVER;
        if (source==null||cancel.isCancelled() || Thread.currentThread().isInterrupted()) return out;
        cursor=Math.max(0,Math.min(cursor,source.length()));
        snapshot = snapshot == null ? null : snapshot.withCurrentSource(filePath, source);
        EngineContext previous = ACTIVE_ENGINE.get();
        try {
            JavaCompletionContext context=JavaCompletionContext.at(source,cursor);
            if(context.place==JavaCompletionContext.Place.NONE||context.place==JavaCompletionContext.Place.NAME)return out;
            enterEngineCall(classpathRoots, snapshot, cancel, matchMode);
            if (cancel.isCancelled()) return out;
            try {
                completeInner(source, cursor, out, caseSensitive, keywords, classpathRoots,
                        cancel, usage, filePath, snapshot);
            } catch (Throwable ignore) { }
            if (cancel.isCancelled()) return new ArrayList<Entry>();
            int start = Math.max(0, Math.min(cursor, source.length()));
            int end = start;
            while (start > 0 && Character.isJavaIdentifierPart(source.charAt(start - 1))) start--;
            if(keywords!=null&&context.place!=JavaCompletionContext.Place.IMPORT) {
                Set<String> existing=new HashSet<String>();for(Entry entry:out)existing.add(entry.text);
                for(String keyword:keywords)if(context.allowsKeyword(keyword)
                        &&match(keyword,source.substring(start,end),caseSensitive)&&existing.add(keyword))
                    out.add(new Entry(keyword,K_KEYWORD,"keyword"));
                if(context.allowsKeyword("else")&&match(AutoPair.ELSE_IF,source.substring(start,end),caseSensitive)
                        &&existing.add(AutoPair.ELSE_IF))out.add(new Entry(AutoPair.ELSE_IF,K_KEYWORD,"keyword"));
            }
            List<Entry> legal=new ArrayList<Entry>();
            for(Entry entry:withoutDummy(out))
                if(context.accepts(entry.kind,entry.text)&&contextTypeAllowed(context,entry))legal.add(entry);
            List<Entry> ranked = CompletionRank.rank(legal, source.substring(start, end), usage,
                    context.place == JavaCompletionContext.Place.MEMBER
                            && start > 0 && source.charAt(start - 1) == '.');
            return cancel.isCancelled() || Thread.currentThread().isInterrupted()
                    ? new ArrayList<Entry>() : ranked;
        } catch (java.util.concurrent.CancellationException cancelled) {
            return new ArrayList<Entry>();
        } finally {
            leaveEngineCall(previous);
        }
    }

    private static boolean contextTypeAllowed(JavaCompletionContext context,Entry entry) {
        try {return resolvedContextTypeAllowed(context,entry);}
        catch(Throwable unavailableMetadata){return true;}
    }

    private static boolean resolvedContextTypeAllowed(JavaCompletionContext context,Entry entry) {
        if(entry.kind!=K_TYPE||context.typeRole==JavaCompletionContext.TypeRole.ANY)return true;
        String fqn=entry.detail!=null&&entry.detail.indexOf('.')>=0?entry.detail:null;
        if(context.typeRole==JavaCompletionContext.TypeRole.CLASS_EXTENDS
                &&entry.text.equals(context.enclosingType))return false;
        EngineContext engine=ACTIVE_ENGINE.get();
        TypeDeclaration declared=engine==null||engine.sourceTypes==null?null:engine.sourceTypes.get(entry.text);
        ReferenceBinding binding=declared==null?null:declared.binding;
        if(binding!=null&&fqn!=null&&!fqn.equals(typeIdentity(binding)))binding=null;
        int modifiers;boolean known=false,throwable=false;
        if(binding!=null&&binding.isValidBinding()) {
            modifiers=binding.modifiers;known=true;
            if(context.typeRole==JavaCompletionContext.TypeRole.THROWABLE) {
                Set<String> seen=new HashSet<String>();ReferenceBinding next=binding;
                while(next!=null&&seen.add(typeIdentity(next))) {
                    if("java.lang.Throwable".equals(typeIdentity(next))){throwable=true;break;}
                    next=next.superclass();
                }
            }
            if(context.typeRole==JavaCompletionContext.TypeRole.PERMITS) {
                ReferenceBinding parent=binding.superclass();
                if(parent!=null&&new String(parent.sourceName()).equals(context.enclosingType))return true;
                for(ReferenceBinding parentInterface:binding.superInterfaces())
                    if(new String(parentInterface.sourceName()).equals(context.enclosingType))return true;
                return false;
            }
        }else {
            ClasspathTypeIndex index=currentEngineIndex();ClassSignatures.ClassInfo info=index==null||fqn==null?null:index.type(fqn);
            if(info==null)return true;
            if(context.typeRole==JavaCompletionContext.TypeRole.PERMITS) {
                if(info.superName!=null&&JType.simpleName(info.superName).equals(context.enclosingType))return true;
                for(String parent:info.interfaces)if(JType.simpleName(parent).equals(context.enclosingType))return true;
                return false;
            }
            modifiers=info.modifiers;known=true;
            if(context.typeRole==JavaCompletionContext.TypeRole.THROWABLE) {
                Set<String> seen=new HashSet<String>();ClassSignatures.ClassInfo next=info;
                while(next!=null&&seen.add(next.name)) {
                    if("java.lang.Throwable".equals(next.name)){throwable=true;break;}
                    next=next.superName==null?null:index.type(next.superName);
                }
            }
        }
        if(!known)return true;
        switch(context.typeRole) {
            case CLASS_EXTENDS:return (modifiers&(ClassFileConstants.AccInterface|ClassFileConstants.AccFinal|ClassFileConstants.AccEnum))==0;
            case INTERFACE:return (modifiers&ClassFileConstants.AccInterface)!=0;
            case ANNOTATION:return (modifiers&ClassFileConstants.AccAnnotation)!=0;
            case THROWABLE:return throwable;
            case CONSTRUCTOR:return (modifiers&(ClassFileConstants.AccAnnotation|ClassFileConstants.AccEnum))==0;
            default:return true;
        }
    }

    /**
     * 出口统一滤掉带 sentinel 的候选（唯一收口点：不靠在每个收集处记得过滤）。
     * Filters sentinel-bearing candidates at the single exit point instead of relying on every
     * collection site to remember it.
     */
    private static List<Entry> withoutDummy(List<Entry> in) {
        List<Entry> out = new ArrayList<Entry>(in.size());
        for (Entry e : in) {
            if (e == null || e.text == null) continue;
            if (e.text.indexOf(DUMMY_IDENT) >= 0) continue;
            out.add(e);
        }
        return out;
    }

    /**
     * import/package 语句内的候选（包名 + 类名，import static 时给静态成员）。
     * 命中即返回 true，不再走后面的解析路径。
     * Candidates inside an import/package statement (package and class names, plus static members
     * for import static).
     * Returns true on a hit, skipping the resolve paths below.
     */
    private static boolean importCandidates(String source, int cursor, String[] classpathRoots,
            List<Entry> out, boolean cs, Cancel cancel, String filePath,
            ProjectSourceModel.Snapshot snapshot) {
        int lineStart = source.lastIndexOf('\n', Math.max(0, cursor - 1)) + 1;
        int lineEnd = source.indexOf('\n', cursor);
        if (lineEnd < 0) lineEnd = source.length();
        String line = source.substring(lineStart, lineEnd);
        int col = cursor - lineStart;
        ImportCompletion.Context ctx = ImportCompletion.contextAt(line, col);
        if (ctx == null) return false;
        if (workingCopyStaticImports(ctx, source, classpathRoots, filePath, snapshot,
                cancel, out, cs)) return true;
        ProjectClasspath cp = ProjectClasspath.open(classpathRoots);
        ClasspathTypeIndex idx = ClasspathTypeIndex.of(cp);
        EngineContext engine = ACTIVE_ENGINE.get();
        out.addAll(ImportCompletion.candidates(ctx, cp, idx, cs,
                engine == null ? null : engine.workingCopies, currentMatchMode()));
        return true;
    }

    /**
     * 只有指向源码的 import 目标需要 resolve；普通库 import 仍走索引路径。
     * Only source import targets need a resolve; ordinary library imports keep their index path.
     */
    private static boolean workingCopyStaticImports(ImportCompletion.Context context, String source,
            String[] roots, String filePath, ProjectSourceModel.Snapshot snapshot,
            Cancel cancel, List<Entry> out, boolean cs) {
        ProjectClasspath.WorkingCopyTypes copies = workingCopyTypes();
        if (!context.isStatic || copies == null) return false;
        int dot = context.prefix.lastIndexOf('.');
        if (dot < 0) return false;
        String typeName = context.prefix.substring(0, dot);
        if (!copies.types.containsKey(typeName)) return copies.replacedTypes.contains(typeName);
        EcjResolveCore.Result resolved = EcjResolveCore.resolve(source, roots, filePath, snapshot, cancel);
        rememberSourceTypes(resolved);
        if (cancel.isCancelled() || resolved == null || resolved.unit == null) return true;
        TypeDeclaration declaration = resolved.sourceTypes == null ? null
                : resolved.sourceTypes.get(typeName);
        ReferenceBinding target = declaration == null ? null : declaration.binding;
        if (target == null) target = resolveTypeName(resolved.unit.scope, typeName);
        if (target == null || !target.isValidBinding()) return true;
        ReferenceBinding enclosing = resolved.unit.types == null || resolved.unit.types.length == 0
                ? null : resolved.unit.types[0].binding;
        List<Entry> members = new ArrayList<Entry>();
        addBoundMembers(target, MASK_STATIC, context.prefix.substring(dot + 1), new LinkedSet(),
                members, cs, enclosing, null, resolved.unit);
        for (Entry member : members) out.add(new Entry(member.text, K_MEMBER, member.detail,
                null, member.priority, member.owner, true).withRelevance(member.relevance)
                    .withDirectMember(member.directMember).withPresentationTypes(member.presentationDetail, null));
        return true;
    }

    private static void completeInner(String source, int cursor, List<Entry> out,
            boolean cs, Collection<String> keywords, String[] classpathRoots, Cancel cancel,
            Map<String, Integer> usage, String filePath, ProjectSourceModel.Snapshot snapshot) {
        if (cancel.isCancelled()) return;
        int len = source.length();
        if (cursor < 0) cursor = 0;
        if (cursor > len) cursor = len;
        // import / package 语句内的补全：候选来自类路径索引枚举，与解析结果无关
        // （文件有语法错时同样可用），也不掺文档词频。放在最前面，因为它不依赖 AST。
        // Completion inside an import / package statement: candidates come from classpath index
        // enumeration, independent of the resolve result and still available when the file has syntax
        // errors, with no documentation word frequencies. It runs first because it needs no AST.
        if (importCandidates(source, cursor, classpathRoots, out, cs, cancel, filePath, snapshot)) return;
        // 前缀与成员上下文判定。
        // Prefix and member context detection.
        int pStart = cursor;
        while (pStart > 0 && Character.isJavaIdentifierPart(source.charAt(pStart - 1))) pStart--;
        String prefix = source.substring(pStart, cursor);
        boolean importHeader = ImportCompletion.isImportKeywordContext(source, cursor);
        boolean member = pStart > 0 && source.charAt(pStart - 1) == '.';
        String receiver = member ? receiverOf(source, pStart - 1) : null;
        boolean indexed = pStart >= 2 && source.charAt(pStart - 2) == ']';

        // 绑定路径：类路径可用时 resolve，并走 binding 成员解析（继承链/真实签名）。
        // Binding path: with a classpath, resolve and take members from the bindings (inheritance
        // chain and real signatures).
        if (classpathRoots != null && classpathRoots.length > 0) {
            // 解析修复源（顶层杂散代码中和 + 整文件语句级修复 + 光标处 dummy），真实文本不变。
            // Repair source for the resolve (top-level stray code neutralized, file-level statement
            // repair, dummy at the caret); the real text is untouched.
            Repair rp = repairForResolve(source, cursor);
            EcjResolveCore.Result rr = EcjResolveCore.resolve(rp.text, classpathRoots,
                    filePath, snapshot, cancel);
            rememberSourceTypes(rr);
            // resolve 是重头，之后立刻检查。
            // The resolve dominates the cost, so check right after it.
            if (cancel.isCancelled()) return;
            if (rr != null && rr.unit != null) {
                int dotPos = -1;
                if (member) dotPos = (pStart - 1) + rp.deltaBeforeCursor;
                EcjQualifierFinder.Result qualifier = member
                        ? EcjQualifierFinder.find(rr.unit, rp.text, dotPos, true) : null;
                if (completeBound(rp.text, rp.cursor, dotPos, prefix, member,
                        rr.unit, out, cs, keywords, usage, importHeader, qualifier)) {
                    if (out.isEmpty() && qualifier != null && qualifier.shadowedTypeName != null
                            && (qualifier.type == null || !qualifier.type.isValidBinding())) {
                        addShadowedStaticMembers(rp, dotPos, prefix, cs, qualifier,
                                classpathRoots, filePath, snapshot, cancel, out);
                    }
                    return;
                }
            }
        }
        if (cancel.isCancelled()) return;
        // 同一处未完成的表达式同样会在纯解析恢复中丢掉匿名方法的声明；
        // 兜底作用域因此建立在修复后的快照上。
        // The same unfinished expression can discard an anonymous method's declarations
        // during parse-only recovery too; keep fallback scopes on the repaired snapshot.
        Repair repaired = repairForResolve(source, cursor, false);
        source = repaired.text;
        cursor = repaired.cursor;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source);
        if (unit == null || unit.types == null) return;

        // 文件符号模型：类型名 → 成员。
        // File symbol model: type name to members.
        Map<String, TypeInfo> types = new HashMap<String, TypeInfo>();
        collectTypes(unit.types, types, source, null);
        LexicalScope scope = lexicalScope(unit, cursor);

        // 作用域内可见的局部变量（含方法参数）。
        // Locals visible in scope, including method parameters.
        List<LocalInfo> locals = new ArrayList<LocalInfo>();
        collectTypeLocals(unit.types, source, cursor, locals);
        collectExpressionLocals(unit, source, cursor, locals);
        if (scope.owner() != null)
            collectTypeLocals(new TypeDeclaration[] { scope.owner() }, source, cursor, locals);
        locals = visibleLocals(locals, scope);

        // 光标所在的最内层类型。
        // The innermost type containing the caret.
        TypeInfo cur = scope.owner() == null ? null : typeInfo(scope.owner(), source);

        if (member) {
        // 下标访问 arr[0].：接收者类型取元素类型；arr. 取数组类型。
        // Indexed access arr[0].: the receiver type is the element type; arr. keeps the array type.
            addMembers(source, cursor, prefix, receiver, types, locals, cur, out, cs, indexed);
        } else {
            LinkedSet seen = new LinkedSet();
            for (LocalInfo v : locals) {
                if (match(v.name, prefix, cs) && seen.add(v.name)) {
                    out.add(new Entry(v.name, K_VAR, v.typeName, null, CompletionRank.P_LOCAL)
                            .withPresentationTypes(v.declaredType,null));
                }
            }
            addFallbackScopeMembers(scope, source, prefix, seen, out, cs);
            for (String t : types.keySet()) {
                if (match(t, prefix, cs) && seen.add(t)) out.add(new Entry(t, K_TYPE, "class", null, CompletionRank.P_PROJECT_TYPE));
            }
            TypeNames.Context nameContext = typeNamesContext(unit);
            addProjectTypeNames(nameContext, prefix, cs, out);
            addImportedTypeNames(nameContext, prefix, cs, seen, out);
            addCommonJdkTypes(prefix, cs, seen, out);
            addUnimportedBinaryTypeNames(nameContext, prefix, cs, out);
            // 关键字只出现在标识符上下文（成员位置非法，空前缀不会误弹关键字）。
            // Keywords appear in identifier context only; a member position is illegal and an empty
            // prefix never pops keywords.
            if (keywords != null) {
                // 语句头关键字要能“选中即展开”（AutoPair.skeleton），`else` 还要额外给出 `else if`。
                // A statement-head keyword expands when accepted (AutoPair.skeleton), and `else` also
                // offers `else if`.
                addKeywordExtras(keywords, prefix, cs, seen, out);
                for (String kw : keywords) {
                    if (match(kw, prefix, cs) && seen.add(kw)) {
                        out.add(new Entry(kw, K_KEYWORD, "keyword", null,
                                "import".equals(kw) && importHeader
                                        ? CompletionRank.P_IMPORT_HEADER : 0));
                    }
                }
            }
        }
    }

    /**
     * 成员上下文：解析接收者类型并补全成员。
     * Member context: resolve the receiver type and complete its members.
     */
    private static void addMembers(String source, int cursor, String prefix,
            String receiver, Map<String, TypeInfo> types, List<LocalInfo> locals,
            TypeInfo cur, List<Entry> out, boolean cs, boolean indexed) {
        if (receiver == null || receiver.length() == 0) return;
        LinkedSet seen = new LinkedSet();
        if ("this".equals(receiver) || "super".equals(receiver)) {
            if (cur != null) {
                int first=out.size();
                addTypeMembers(cur, true, prefix, seen, out, cs);
                // TypeInfo 没有父类关系，不能声明 cur 的成员属于 super。
                // TypeInfo has no superclass relation; do not claim cur's members belong to super.
                if("super".equals(receiver))for(int i=first;i<out.size();i++)out.set(i,out.get(i).withDirectMember(false));
            }
            return;
        }
        // 1) 可见局部变量/参数（ECJ 恢复可能给出空类型，空类型不算命中）。
        // 1) Visible locals and parameters; ECJ recovery may give an empty type, which is no match.
        String tName = null;
        for (int i = locals.size() - 1; i >= 0; i--) {
            if (locals.get(i).name.equals(receiver)) {
                String tn = locals.get(i).typeName;
                if (tn != null && tn.length() > 0) tName = tn;
                break;
            }
        }
        // 2) 所在类型的字段。
        // 2) Fields of the containing type.
        if (tName == null && cur != null) {
            tName = fieldTypeOf(cur, receiver);
        }
        // 3) 文本兜底：光标前的语法错误会破坏 ECJ 恢复（声明丢失或类型损坏），
        // AST 给出的类型查不到任何成员源时也按源文本重查，保证补全不被无关错误拖死。
        // 3) Text fallback: a syntax error before the caret breaks ECJ recovery (a lost declaration or a
        // damaged type), so when the AST type matches no member source the source text is searched
        // again, keeping completion from stalling on an unrelated error.
        if (tName == null || tName.length() == 0
                || (types.get(tName) == null && JdkMembers.indexOf(tName) < 0)) {
            String fb = scanDeclaredType(source, cursor, receiver);
            if (fb != null && fb.length() > 0) tName = fb;
        }
        if (tName != null && tName.length() > 0) {
            TypeInfo ti = types.get(tName);
            if (ti != null) {
                addTypeMembers(ti, true, prefix, seen, out, cs);
                return;
            }
            int idx = JdkMembers.indexOf(tName);
            if (idx >= 0) {
                addJdkMembers(tName, true, prefix, seen, out, cs);
                return;
            }
            // 死类型（兜底扫描误读修饰符等）：不提前返回，继续按类型名查静态成员。
            // A dead type (the fallback scan misread a modifier, for example): do not return early;
            // continue with type-name static members.
        }
        // 3) 类型名（静态成员）。
        // 3) Type names, for static members.
        TypeInfo ti = types.get(receiver);
        if (ti != null) {
            addTypeMembers(ti, false, prefix, seen, out, cs);
            return;
        }
        addJdkMembers(receiver, false, prefix, seen, out, cs);
    }

    /**
     * JDK 成员表补全：实例/静态，含重载（按 name+params 去重），detail 为返回或字段类型。
     * Completion from the JDK member table: instance and static members with overloads deduplicated by
     * name and params, with the return or field type as detail.
     */
    private static void addJdkMembers(String typeName, boolean instance,
            String prefix, LinkedSet seen, List<Entry> out, boolean cs) {
        // 存在工程 API 根时，只有真实绑定与索引决定可用的 JDK 成员。
        // With a project API root, only real bindings/indexes define available JDK members.
        if (currentEngineIndex() != null) return;
        int idx = JdkMembers.indexOf(typeName);
        if (idx < 0) return;
        String[][][] table = instance ? JdkMembers.INSTANCE : JdkMembers.STATIC;
        String[][] rows = table[idx];
        if (rows == null) return;
        for (String[] row : rows) {
            String name = row[0];
            String params = row[1];
            String type = row[2];
            String key = name + "|" + (params == null ? "F" : params);
            if (match(name, prefix, cs) && seen.add(key)) {
                // 该表也供无类路径时的兜底使用。这里同样保留声明类型与静态位，
                // 否则开启详细注解后，JDK/库成员会变成无归属的实例成员，
                // 而 ECJ 与索引路径却给出正确的元数据。
                // The table is also used by the no-classpath fallback.  Preserve the
                // declaring type/static bit there too; otherwise enabling detailed
                // annotations makes JDK/library members look like unowned instance
                // members while the ECJ/index paths show the correct metadata.
                out.add(fallbackMember(name, K_MEMBER, type, params, typeName, !instance));
            }
        }
    }

    /**
     * 补全某个类型的成员；instanceOnly=true 时只出实例成员。
     * Completes the members of one type; instanceOnly=true keeps instance members only.
     */
    private static void addTypeMembers(TypeInfo ti, boolean instanceOnly,
            String prefix, LinkedSet seen, List<Entry> out, boolean cs) {
        for (String f : ti.instanceFields) {
            if (match(f, prefix, cs) && seen.add(f)) out.add(fallbackMember(f, K_FIELD, ti.fieldTypes.get(f), null, ti.name, false).withDirectMember(true));
        }
        for (String m : ti.instanceMethods) {
            if (match(m, prefix, cs) && seen.add(m)) {
                out.add(fallbackMember(m, K_METHOD, ti.methodRets.get(m), ti.methodParams.get(m), ti.name, false).withDirectMember(true));
            }
        }
        if (!instanceOnly) {
            for (String f : ti.staticFields) {
                if (match(f, prefix, cs) && seen.add(f)) out.add(fallbackMember(f, K_FIELD, ti.fieldTypes.get(f), null, ti.name, true).withDirectMember(true));
            }
            for (String m : ti.staticMethods) {
                if (match(m, prefix, cs) && seen.add(m)) {
                    out.add(fallbackMember(m, K_METHOD, ti.methodRets.get(m), ti.methodParams.get(m), ti.name, true).withDirectMember(true));
                }
            }
        }
    }

    private static Entry fallbackMember(String name, int kind, String detail, String params,
            String owner, boolean isStatic) {
        return new Entry(name, kind, detail, params, CompletionRank.P_MEMBER, owner, isStatic)
                .withRelevance(new CompletionRank.Relevance(0, false, 1, false,
                    technicalObjectMember(owner, name), owner, owner, 0, 0));
    }

    private static String fieldTypeOf(TypeInfo ti, String name) {
        String t = ti.fieldTypes.get(name);
        return t == null ? "" : t;
    }

    /**
     * '.' 前的接收者：
     * 1) 标识符（链式 a.b. 取末段 b）；
     * 2) 数组下标 arr[i]. 回溯到 '[' 前的标识符 arr；
     * 3) 其余（字面量/另一个点/方法调用返回值）无法静态解析，返回空串。
     * The receiver before a '.':
     * 1) an identifier, taking the last segment b of a chain a.b.;
     * 2) an array index arr[i]., traced back to the identifier arr before '[';
     * 3) anything else (a literal, another dot, a call result) cannot be resolved statically and
     * yields an empty string.
     */
    private static String receiverOf(String source, int dotPos) {
        int i = dotPos - 1;
        while (i >= 0 && (source.charAt(i) == ' ' || source.charAt(i) == '\t')) i--;
        if (i < 0) return "";
        char c = source.charAt(i);
        if (Character.isJavaIdentifierPart(c)) {
            int s = i;
            while (s > 0 && Character.isJavaIdentifierPart(source.charAt(s - 1))) s--;
            return source.substring(s, i + 1);
        }
        if (c == ']') {
            int depth = 0;
            int j = i;
            while (j >= 0) {
                char cc = source.charAt(j);
                if (cc == ']') depth++;
                else if (cc == '[') {
                    depth--;
                    if (depth == 0) {
                        j--;
                        break;
                    }
                }
                j--;
            }
            while (j >= 0 && Character.isWhitespace(source.charAt(j))) j--;
            if (j >= 0 && Character.isJavaIdentifierPart(source.charAt(j))) {
                int s = j;
                while (s > 0 && Character.isJavaIdentifierPart(source.charAt(s - 1))) s--;
                return source.substring(s, j + 1);
            }
        }
        return "";
    }

    /**
     * 收集文件内的类型（含成员类型），填入 types。
     * Collects the types declared in the file, member types included, into types.
     */
    private static void collectTypes(TypeDeclaration[] tds, Map<String, TypeInfo> types,
            String source, TypeInfo parent) {
        if (tds == null) return;
        for (TypeDeclaration td : tds) {
            if (td == null || td.name == null) continue;
            TypeInfo ti = typeInfo(td, source);
            types.put(ti.name, ti);
            collectTypes(td.memberTypes, types, source, ti);
        }
    }

    private static TypeInfo typeInfo(TypeDeclaration td, String source) {
        TypeInfo ti = new TypeInfo(new String(td.name));
        if (td.fields != null) {
            for (FieldDeclaration f : td.fields) {
                if (f == null || f.name == null) continue;
                String fn = new String(f.name);
                if (isStaticField(f)) ti.staticFields.add(fn);
                else ti.instanceFields.add(fn);
                ti.fieldTypes.put(fn, simpleTypeName(f.type, source));
            }
        }
        if (td.methods != null) {
            for (AbstractMethodDeclaration m : td.methods) {
                if (m == null || m.selector == null || m.isConstructor()) continue;
                String mn = new String(m.selector);
                if (m.isStatic()) ti.staticMethods.add(mn);
                else ti.instanceMethods.add(mn);
                String ret = "void";
                if (m instanceof MethodDeclaration) {
                    ret = simpleTypeName(((MethodDeclaration) m).returnType, source);
                    if (ret.length() == 0) ret = "void";
                }
                ti.methodRets.put(mn, ret);
                StringBuilder pb = new StringBuilder();
                if (m.arguments != null) {
                    for (Argument a : m.arguments) {
                        if (a == null || a.name == null) continue;
                        if (pb.length() > 0) pb.append(", ");
                        pb.append(simpleTypeName(a.type, source));
                        if (a.name.length > 0) pb.append(' ').append(new String(a.name));
                    }
                }
                ti.methodParams.put(mn, pb.toString());
            }
        }
        return ti;
    }

    /**
     * FieldDeclaration 的静态判定（按 public 修饰符位判断有兼容风险，改用 isStatic()）。
     * Static test for a FieldDeclaration; checking the public modifier bit carries a compatibility
     * risk, so isStatic() is used.
     */
    private static boolean isStaticField(FieldDeclaration f) {
        try {
            return f.isStatic();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 收集各类型方法作用域内的局部变量与参数。
     * Collects the locals and parameters inside each type's method scopes.
     */
    private static void collectTypeLocals(TypeDeclaration[] tds, String source,
            int cursor, List<LocalInfo> vars) {
        if (tds == null) return;
        for (TypeDeclaration td : tds) {
            if (td == null) continue;
            if (td.methods != null) {
                for (AbstractMethodDeclaration m : td.methods) {
                    if (m == null) continue;
                    if (!(cursor >= m.declarationSourceStart
                            && cursor <= m.declarationSourceEnd)) continue;
                    if (m.arguments != null) {
                        for (Argument a : m.arguments) {
                            if (a != null && a.name != null && a.sourceStart < cursor) {
                                vars.add(new LocalInfo(new String(a.name),
                                        simpleTypeName(a.type, source),null,declaredTypeText(a.type),a.sourceStart));
                            }
                        }
                    }
                    if (m.statements != null) {
                        for (Statement st : m.statements) walkStatement(st, source, cursor, vars);
                    }
                }
            }
            if (td.fields != null) for (FieldDeclaration field : td.fields)
                if (field instanceof Initializer)
                    walkContained(((Initializer) field).block, cursor, source, vars);
            collectTypeLocals(td.memberTypes, source, cursor, vars);
        }
    }

    /**
     * 语句递归：局部声明（含参数）直接按“声明在光标前”收集；
     * 复合语句仅当光标落在其子块范围内才深入（兄弟分支的变量不泄漏）；
     * for 初始化/增强 for 变量/try 资源与 catch 参数按词法规则对后续体可见，无条件收集。
     * Statement recursion: a local declaration (parameters included) is collected by the rule that it
     * precedes the caret; a compound statement is entered only when the caret lies inside its child
     * block, so a sibling branch's variables never leak; for-init, enhanced-for variables, try
     * resources and catch parameters are visible to the following body by lexical rules and are
     * collected unconditionally.
     */
    private static void walkStatement(Statement st, String source, int cursor,
            List<LocalInfo> vars) {
        if (st == null) return;
        if (st instanceof LocalDeclaration) {
            AbstractVariableDeclaration d = (AbstractVariableDeclaration) st;
            if (d.name != null && d.sourceStart < cursor) {
                vars.add(new LocalInfo(new String(d.name), simpleTypeName(d.type, source),null,declaredTypeText(d.type),d.sourceStart));
            }
            return;
        }
        if (cursor < st.sourceStart || cursor > st.sourceEnd) return;
        if (st instanceof Block) {
            Statement[] ss = ((Block) st).statements;
            if (ss != null) for (Statement c : ss) walkStatement(c, source, cursor, vars);
        } else if (st instanceof IfStatement) {
            IfStatement f = (IfStatement) st;
            walkContained(f.thenStatement, cursor, source, vars);
            walkContained(f.elseStatement, cursor, source, vars);
        } else if (st instanceof ForStatement) {
            ForStatement f = (ForStatement) st;
            if (f.initializations != null) {
                for (Statement c : f.initializations) walkStatement(c, source, cursor, vars);
            }
            walkContained(f.action, cursor, source, vars);
        } else if (st instanceof ForeachStatement) {
            ForeachStatement f = (ForeachStatement) st;
            walkStatement(f.elementVariable, source, cursor, vars);
            walkContained(f.action, cursor, source, vars);
        } else if (st instanceof WhileStatement) {
            walkContained(((WhileStatement) st).action, cursor, source, vars);
        } else if (st instanceof DoStatement) {
            walkContained(((DoStatement) st).action, cursor, source, vars);
        } else if (st instanceof SwitchStatement) {
            Statement[] ss = ((SwitchStatement) st).statements;
            if (ss != null) for (Statement c : ss) walkStatement(c, source, cursor, vars);
        } else if (st instanceof TryStatement) {
            TryStatement t = (TryStatement) st;
            if (t.tryBlock != null && cursor <= t.tryBlock.sourceEnd && t.resources != null)
                for (Statement c : t.resources) walkStatement(c, source, cursor, vars);
            walkContained(t.tryBlock, cursor, source, vars);
            if (t.catchBlocks != null) for (int i = 0; i < t.catchBlocks.length; i++) {
                Block b = t.catchBlocks[i];
                if (b == null || cursor < b.sourceStart || cursor > b.sourceEnd) continue;
                if (t.catchArguments != null && i < t.catchArguments.length)
                    walkStatement(t.catchArguments[i], source, cursor, vars);
                walkContained(b, cursor, source, vars);
            }
            walkContained(t.finallyBlock, cursor, source, vars);
        } else if (st instanceof SynchronizedStatement) {
            walkContained(((SynchronizedStatement) st).block, cursor, source, vars);
        } else if (st instanceof LabeledStatement) {
            walkContained(((LabeledStatement) st).statement, cursor, source, vars);
        }
    }

    /**
     * 仅当光标位于子语句范围内才深入。
     * Enters only when the caret lies inside the child statement.
     */
    private static void walkContained(Statement child, int cursor, String source,
            List<LocalInfo> vars) {
        if (child == null) return;
        if (child.sourceStart <= cursor && cursor <= child.sourceEnd) {
            walkStatement(child, source, cursor, vars);
        }
    }

    /**
     * 光标所在的最内层类型名；没有则返回 ""。
     * The innermost type name containing the caret, or "" when there is none.
     */
    private static String enclosingTypeName(TypeDeclaration[] tds, int cursor) {
        if (tds == null) return "";
        String found = "";
        for (TypeDeclaration td : tds) {
            if (td == null || td.name == null) continue;
            if (cursor >= td.bodyStart && cursor <= td.bodyEnd) {
                String inner = enclosingTypeName(td.memberTypes, cursor);
                found = inner.length() > 0 ? inner : new String(td.name);
            }
        }
        return found;
    }

    private static final class LexicalScope {
        final List<TypeDeclaration> types = new ArrayList<TypeDeclaration>();
        final Set<String> methodNames = new HashSet<String>();
        int localBoundary = -1;
        TypeDeclaration owner() { return types.isEmpty() ? null : types.get(types.size() - 1); }
        boolean instanceAllowed(TypeDeclaration type) { return type.bodyStart >= localBoundary; }
    }

    /**
     * 新类型有自己的 this；静态可执行体或静态类型仍会阻止外层捕获。
     * A new type has its own this; a static executable/type still blocks outer capture.
     */
    private static LexicalScope lexicalScope(CompilationUnitDeclaration unit, final int cursor) {
        final LexicalScope result = new LexicalScope();
        if (unit == null) return result;
        unit.traverse(new ASTVisitor() {
            private boolean type(TypeDeclaration type) {
                if (cursor < type.declarationSourceStart || cursor > type.declarationSourceEnd)
                    return false;
                if (type.bodyStart <= cursor && cursor <= type.bodyEnd && !result.types.contains(type))
                    result.types.add(type);
                record(type.declarationSourceStart, type.declarationSourceEnd,
                        type.binding != null ? type.binding.isStatic()
                                : (type.modifiers & ClassFileConstants.AccStatic) != 0);
                return true;
            }
            private void record(int start, int end, boolean isStatic) {
                if (isStatic && start <= cursor && cursor <= end)
                    result.localBoundary = Math.max(result.localBoundary, start);
            }
            @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) {
                return type(type);
            }
            @Override public boolean visit(TypeDeclaration type, ClassScope scope) {
                return type(type);
            }
            @Override public boolean visit(TypeDeclaration type, BlockScope scope) {
                if (!type(type)) return false;
                // 否则 ECJ 会跳过局部类型里 Java 16+ 的非 final 静态字段与初始化块。
                // ECJ otherwise skips Java 16+ non-final static fields/initializers in local types.
                if (type.fields != null) for (FieldDeclaration field : type.fields)
                    if (field != null && field.isStatic() && !field.isFinal())
                        field.traverse(this, type.staticInitializerScope);
                return true;
            }
            @Override public boolean visit(MethodDeclaration method, ClassScope scope) {
                record(method.declarationSourceStart, method.declarationSourceEnd, method.isStatic());
                return true;
            }
            @Override public boolean visit(ConstructorDeclaration method, ClassScope scope) {
                record(method.declarationSourceStart, method.declarationSourceEnd, false);
                return true;
            }
            @Override public boolean visit(FieldDeclaration field, MethodScope scope) {
                record(field.declarationSourceStart, field.declarationSourceEnd, field.isStatic());
                return true;
            }
            @Override public boolean visit(Initializer block, MethodScope scope) {
                record(block.declarationSourceStart, block.declarationSourceEnd, block.isStatic());
                return true;
            }
        }, unit.scope);
        return result;
    }

    /**
     * 保留最内层声明，并遵守静态捕获与内层字段遮蔽。
     * Keep the innermost declaration and respect static capture and inner-field shadowing.
     */
    private static List<LocalInfo> visibleLocals(List<LocalInfo> locals, LexicalScope scope) {
        java.util.LinkedHashMap<String, LocalInfo> visible = new java.util.LinkedHashMap<String, LocalInfo>();
        for (LocalInfo local : locals)
            if (local.declarationStart >= scope.localBoundary) visible.put(local.name, local);
        for (TypeDeclaration type : scope.types) {
            boolean captured = false;
            for (LocalInfo local : visible.values())
                if (local.declarationStart < type.bodyStart) { captured = true; break; }
            if (!captured) continue;
            Set<String> fields = new HashSet<String>();
            if (type.fields != null) for (FieldDeclaration field : type.fields)
                if (field != null && field.name != null) fields.add(new String(field.name));
            if (type.binding != null) {
                ArrayDeque<ReferenceBinding> pending = new ArrayDeque<ReferenceBinding>();
                Set<String> visited = new HashSet<String>();
                pending.add(type.binding);
                while (!pending.isEmpty() && visited.size() < 64) {
                    ReferenceBinding next = pending.remove();
                    if (!visited.add(typeIdentity(next))) continue;
                    for (FieldBinding field : next.availableFields())
                        if (field != null && visible(field.isPublic(), field.isProtected(),
                                field.isPrivate(), field.isStatic(), field.declaringClass,
                                type.binding, type.binding)) fields.add(new String(field.name));
                    if (next.superclass() != null) pending.add(next.superclass());
                    for (ReferenceBinding parent : next.superInterfaces()) if (parent != null) pending.add(parent);
                }
            }
            for (String field : fields) {
                LocalInfo local = visible.get(field);
                if (local != null && local.declarationStart < type.bodyStart) visible.remove(field);
            }
        }
        return new ArrayList<LocalInfo>(visible.values());
    }

    private static void addFallbackScopeMembers(LexicalScope scope, String source, String prefix,
            LinkedSet seen, List<Entry> out, boolean cs) {
        for (int i = scope.types.size() - 1; i >= 0; i--) {
            TypeDeclaration type = scope.types.get(i);
            TypeInfo info = typeInfo(type, source);
            List<Entry> entries = new ArrayList<Entry>();
            for (String field : info.instanceFields)
                entries.add(fallbackMember(field, K_FIELD, info.fieldTypes.get(field), null, info.name, false));
            for (String field : info.staticFields)
                entries.add(fallbackMember(field, K_FIELD, info.fieldTypes.get(field), null, info.name, true));
            for (String method : info.instanceMethods)
                entries.add(fallbackMember(method, K_METHOD, info.methodRets.get(method), info.methodParams.get(method), info.name, false));
            for (String method : info.staticMethods)
                entries.add(fallbackMember(method, K_METHOD, info.methodRets.get(method), info.methodParams.get(method), info.name, true));
            for (Entry entry : entries) {
                if (!match(entry.text, prefix, cs)) continue;
                String key = entry.text + (entry.params == null ? "|F" : "|M");
                if (entry.params == null && seen.contains(entry.text)) continue;
                if (!seen.add(key)) continue;
                if (entry.params != null) scope.methodNames.add(entry.text);
                if (!entry.staticMember && !scope.instanceAllowed(type)) continue;
                out.add(entry.withDirectMember(i == scope.types.size() - 1));
            }
        }
    }

    private static void addBoundScopeMembers(LexicalScope scope, String prefix, LinkedSet seen,
            List<Entry> out, boolean cs, TypeBinding expected, CompilationUnitDeclaration unit) {
        TypeDeclaration owner = scope.owner();
        if (owner == null || owner.binding == null) return;
        Set<String> innerMethods = new HashSet<String>();
        for (int i = scope.types.size() - 1; i >= 0; i--) {
            TypeDeclaration type = scope.types.get(i);
            if (type.binding == null) continue;
            List<Entry> entries = new ArrayList<Entry>();
            addBoundMembers(type.binding, MASK_INSTANCE | MASK_STATIC, prefix, seen, entries,
                    cs, owner.binding, expected, unit);
            Set<String> methods = new HashSet<String>();
            for (Entry entry : entries) {
                if (entry.params != null) {
                    if (innerMethods.contains(entry.text)) continue;
                    methods.add(entry.text);
                }
                if (!entry.staticMember && !scope.instanceAllowed(type)) continue;
                if (i != scope.types.size() - 1) entry = entry.withDirectMember(false);
                out.add(entry);
            }
            innerMethods.addAll(methods);
        }
        scope.methodNames.addAll(innerMethods);
    }

    /**
     * 静态 import 贡献可调用的签名与字段，而不是臆造的类型名。
     * Static imports contribute callable signatures and fields, rather than invented type names.
     */
    private static void addStaticImportMembers(CompilationUnitDeclaration unit, TypeDeclaration owner,
            Set<String> scopeMethods, String prefix, LinkedSet seen, List<Entry> out,
            boolean cs, TypeBinding expected) {
        if (unit.imports == null || owner == null || owner.binding == null) return;
        for (ImportReference imported : unit.imports) {
            if (imported == null || !imported.isStatic() || imported.tokens == null) continue;
            boolean wildcard = imported.trailingStarPosition > 0;
            int count = imported.tokens.length - (wildcard ? 0 : 1);
            if (count <= 0) continue;
            StringBuilder typeName = new StringBuilder();
            for (int i = 0; i < count; i++) {
                if (i > 0) typeName.append('.');
                typeName.append(imported.tokens[i]);
            }
            ReferenceBinding target = resolveTypeName(unit.scope, typeName.toString());
            if (target == null || !target.isValidBinding()) continue;
            String name = wildcard ? null : new String(imported.tokens[count]);
            if (name != null && !match(name, prefix, cs)) continue;
            List<Entry> entries = new ArrayList<Entry>();
            addBoundMembers(target, MASK_STATIC, name == null ? prefix : name,
                    new LinkedSet(), entries, cs, owner.binding, expected, unit);
            for (Entry entry : entries) {
                if (name != null && !name.equals(entry.text)) continue;
                // 接口的静态方法只属于该接口，不属于实现类型。
                // Static interface methods belong only to that interface, not implementing types.
                if (entry.methodBinding != null && entry.methodBinding.declaringClass.isInterface()
                        && !target.erasure().equals(entry.methodBinding.declaringClass.erasure())) continue;
                if (entry.params != null && scopeMethods.contains(entry.text)) continue;
                String key = entry.text + (entry.params == null ? "|F"
                        : "|" + paramsKey(entry.methodBinding.parameters));
                if (entry.params == null && seen.contains(entry.text)) continue;
                if (seen.add(key)) out.add(entry.withDirectMember(false));
            }
            if (wildcard) for (ReferenceBinding member : target.memberTypes()) {
                String simple = new String(member.sourceName());
                if (member.isStatic() && member.canBeSeenBy(owner.scope)
                        && match(simple, prefix, cs) && seen.add(simple))
                    out.add(new Entry(simple, K_TYPE, typeIdentity(member), null,
                            CompletionRank.P_PROJECT_TYPE));
            }
        }
    }

    /**
     * 声明修饰符（兜底扫描时跳过，不会被误认为类型）。
     * Declaration modifiers, skipped by the fallback scan so they are never taken for a type.
     */
    private static final java.util.Set<String> DECL_MODIFIERS =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "public", "private", "protected", "static", "final", "abstract",
                    "native", "synchronized", "transient", "volatile", "strictfp",
                    "default"));

    private static boolean isTypeTokenChar(char c) {
        return Character.isJavaIdentifierPart(c) || c == '.'
                || c == '<' || c == '>' || c == '[' || c == ']';
    }

    /**
     * "raw 类型 token" 的简单名（去掉泛型/数组/包名）。
     * The simple name of a raw type token, with generics, dimensions and package stripped.
     */
    private static String simplifyTypeToken(String raw) {
        int lt = raw.indexOf('<');
        String simple = (lt >= 0 ? raw.substring(0, lt) : raw)
                .replace("[", "").replace("]", "").trim();
        int dot = simple.lastIndexOf('.');
        if (dot >= 0) simple = simple.substring(dot + 1);
        return simple;
    }

    /**
     * 文本兜底声明扫描：在光标前找“类型 名字”形态的声明（局部变量/字段/参数/for 循环），
     * 返回最后一处的类型简单名；找不到返回空串。仅用于 AST 恢复失效时，不是主解析路径。
     *
     * 判定规则（避免把“private String name”里的 String 当成变量）：
     * 名字前的 token 作为类型候选；候选本身是修饰符则跳过；
     * 候选前须（跳过修饰符列表后）落在语句起始符上，否则不算声明。
     * Text fallback declaration scan: before the caret, look for a "type name" declaration (local,
     * field, parameter, for loop) and return the type simple name of the last one, or an empty string
     * when there is none. It is used only when AST recovery fails, never as the main parse path.
     *
     * Deciding rules, so the String of "private String name" is not taken for a variable: the token
     * right before the name is the type candidate and is skipped when it is itself a modifier; before
     * the candidate, modifiers are skipped and the remainder must start a statement.
     */
    private static String scanDeclaredType(String source, int cursor, String receiver) {
        String body = source.substring(0, cursor);
        String best = "";
        int p = 0;
        while (p < body.length()) {
            int r = body.indexOf(receiver, p);
            if (r < 0) break;
            if (r > 0 && Character.isJavaIdentifierPart(body.charAt(r - 1))) {
                p = r + receiver.length();
                continue;
            }
            int e = r + receiver.length();
            if (e < body.length() && Character.isJavaIdentifierPart(body.charAt(e))) {
                p = e;
                continue;
            }
            // 名字前紧邻的 token 是类型候选（标识符/点/泛型/数组）。
            // The token right before the name is the type candidate (identifier, dot, generics, array).
            int s = r - 1;
            while (s >= 0 && Character.isWhitespace(body.charAt(s))) s--;
            if (s < 0 || !isTypeTokenChar(body.charAt(s))) {
                p = e;
                continue;
            }
            int ts = s;
            while (ts >= 0 && isTypeTokenChar(body.charAt(ts))) ts--;
            String simple = simplifyTypeToken(body.substring(ts + 1, s + 1));
            if (simple.length() == 0 || DECL_MODIFIERS.contains(simple)) {
                // 类型候选是修饰符：说明 receiver 本身是类型名而非变量名，跳过。
                // The type candidate is a modifier, so the receiver is a type name rather than a
                // variable name; skip it.
                p = e;
                continue;
            }
            // 类型候选之前：跳过修饰符列表，必须落在语句或参数的起始符（或文件头）上。
            // Before the type candidate, skip the modifier list; it must land on a statement or
            // parameter start, or on the start of the file.
            int b = ts;
            boolean ok = false;
            while (true) {
                while (b >= 0 && Character.isWhitespace(body.charAt(b))) b--;
                if (b >= 0 && Character.isJavaIdentifierPart(body.charAt(b))) {
                    int ws = b;
                    while (ws >= 0 && Character.isJavaIdentifierPart(body.charAt(ws))) ws--;
                    String mod = body.substring(ws + 1, b + 1);
                    if (DECL_MODIFIERS.contains(mod)) {
                        b = ws; // 继续向前跳过修饰符 / Continue past the modifier.
                        continue;
                    }
                    // 非修饰符标识符：不是声明起始。
                    // A non-modifier identifier does not start a declaration.
                    break;
                }
                if (b < 0) {
                    ok = true;
                    break;
                }
                char bc = body.charAt(b);
                if (bc == '{' || bc == ';' || bc == '}' || bc == '('
                        || bc == ',' || bc == ':' || bc == '/' || bc == '.') {
                    ok = true;
                }
                break;
            }
            if (ok && !DECL_MODIFIERS.contains(simple)) {
                best = simple;
            }
            p = e;
        }
        return best;
    }

    private static String simpleTypeName(TypeReference tr, String source) {
        if (tr == null) return "";
        int s = tr.sourceStart;
        int e = Math.min(source.length(), tr.sourceEnd + 1);
        if (s < 0 || e <= s) return "";
        String raw = source.substring(s, e);
        int lt = raw.indexOf('<');
        if (lt >= 0) raw = raw.substring(0, lt);
        raw = raw.replace("[", "").replace("]", "").trim();
        int dot = raw.lastIndexOf('.');
        return dot >= 0 ? raw.substring(dot + 1) : raw;
    }

    /**
     * 去重且保序的小工具。
     * A small de-duplicating container that keeps insertion order.
     */
    private static final class LinkedSet {
        private final HashSet<String> set = new HashSet<String>();
        boolean add(String s) { return set.add(s); }
        boolean contains(String s) { return set.contains(s); }
    }
    // 绑定路径（类路径 resolve 成功时）。
    // Binding path, used when the classpath resolve succeeds.

    /**
     * 绑定补全：返回 true 表示已完整处理（候选可能为空），false 表示异常需回退旧路径。
     * Binding completion: true means fully handled, possibly with no candidates; false means the
     * exception path must fall back to the old path.
     */
    private static boolean completeBound(String source, int cursor, int dotPos, String prefix,
            boolean member, CompilationUnitDeclaration unit,
            List<Entry> out, boolean cs, Collection<String> keywords,
            Map<String, Integer> usage, boolean importHeader, EcjQualifierFinder.Result qualifier) {
        try {
            Map<String, TypeDeclaration> typeDecls = new HashMap<String, TypeDeclaration>();
            collectBoundTypes(unit.types, typeDecls);
            List<LocalInfo> locals = new ArrayList<LocalInfo>();
            collectBoundLocals(unit.types, source, cursor, locals);
            collectExpressionLocals(unit, source, cursor, locals);
            LexicalScope scope = lexicalScope(unit, cursor);
            locals = visibleLocals(locals, scope);
            TypeDeclaration curTd = scope.owner();
            // 语义事实属于各个重载，不属于它们共用的名字。
            // Semantic facts belong to individual overloads, never to their shared name.
            TypeBinding expected = EcjExpectedType.find(unit, cursor);
            if (member) {
                boundMembers(source, dotPos, prefix, unit, locals, curTd, out, cs,
                        expected, qualifier);
            } else {
                LinkedSet seen = new LinkedSet();
                for (LocalInfo v : locals) {
                    if (match(v.name, prefix, cs) && seen.add(v.name)) {
                        out.add(new Entry(v.name, K_VAR,
                                v.binding != null ? readable(v.binding) : v.typeName,
                                null, CompletionRank.P_LOCAL).withRelevance(facts(expected, v.binding,
                                        0, false, null, null)).withPresentationTypes(v.binding==null?v.declaredType:presentationType(v.binding),null));
                    }
                }
                addBoundScopeMembers(scope, prefix, seen, out, cs, expected, unit);
                addStaticImportMembers(unit, curTd, scope.methodNames, prefix, seen, out, cs, expected);
                for (String t : typeDecls.keySet()) {
                    if (match(t, prefix, cs) && seen.add(t)) out.add(new Entry(t, K_TYPE, "class", null, CompletionRank.P_PROJECT_TYPE));
                }
                TypeNames.Context nameContext = typeNamesContext(unit);
                addProjectTypeNames(nameContext, prefix, cs, out);
                addImportedTypeNames(nameContext, prefix, cs, seen, out);
                addCommonJdkTypes(prefix, cs, seen, out);
                addUnimportedBinaryTypeNames(nameContext, prefix, cs, out);
                if (keywords != null) {
                    addKeywordExtras(keywords, prefix, cs, seen, out);
                    for (String kw : keywords) {
                        if (match(kw, prefix, cs) && seen.add(kw)) {
                            out.add(new Entry(kw, K_KEYWORD, "keyword", null,
                                    "import".equals(kw) && importHeader
                                            ? CompletionRank.P_IMPORT_HEADER : 0));
                        }
                    }
                }
            }
            TypeNames.Context names = typeNamesContext(unit);
            for (int i = 0; i < out.size(); i++) {
                Entry entry = out.get(i);
                if (entry.kind != K_TYPE) continue;
                String fqn = entry.detail != null && entry.detail.indexOf('.') >= 0
                        ? entry.detail : null;
                TypeDeclaration declared = typeDecls.get(entry.text);
                if (fqn == null && declared != null && declared.binding != null) fqn = typeIdentity(declared.binding);
                int near = typeProximity(fqn, names, entry.priority);
                out.set(i, entry.withRelevance(new CompletionRank.Relevance(0, expected != null,
                        near, false, false, fqn, "", 0, 0)));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 未经过滤的编译器事实，与弹窗的语法/前缀过滤刻意分离。
     * Unfiltered compiler facts, deliberately separate from popup grammar/prefix filtering.
     */
    static void collectInlineFacts(String source, int caret, String[] roots, String filePath,
            ProjectSourceModel.Snapshot project, Cancel cancel, EcjInlineContext.Facts facts) {
        project = project == null ? null : project.withCurrentSource(filePath, source);
        Repair repaired = repairForInline(source, caret);
        EcjResolveCore.Result resolved = EcjResolveCore.resolve(repaired.text, roots, filePath, project, cancel);
        if (cancel.isCancelled() || resolved == null || resolved.unit == null || resolved.unit.scope == null) return;
        CompilationUnitDeclaration unit = resolved.unit;
        final int cursor = repaired.cursor;
        final TypeDeclaration[] current = { null };
        final int[] localBoundary = { -1 };
        final int[] contextWidth = { Integer.MAX_VALUE };
        final boolean[] staticContext = { false };
        unit.traverse(new ASTVisitor() {
            private boolean containing(TypeDeclaration type) {
                if (cursor < type.bodyStart || cursor > type.bodyEnd) return false;
                if (current[0] == null || type.bodyEnd - type.bodyStart < current[0].bodyEnd - current[0].bodyStart)
                    current[0] = type;
                context(type.declarationSourceStart, type.declarationSourceEnd, false);
                if (type.binding != null && type.binding.isStatic())
                    boundary(type.declarationSourceStart, type.declarationSourceEnd, true);
                return true;
            }
            private void context(int start, int end, boolean statics) {
                if (start <= cursor && cursor <= end && end - start < contextWidth[0]) {
                    contextWidth[0] = end - start;
                    staticContext[0] = statics;
                }
                boundary(start, end, statics);
            }
            private void boundary(int start, int end, boolean statics) {
                if (statics && start <= cursor && cursor <= end)
                    localBoundary[0] = Math.max(localBoundary[0], start);
            }
            @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) { return containing(type); }
            @Override public boolean visit(TypeDeclaration type, ClassScope scope) { return containing(type); }
            @Override public boolean visit(TypeDeclaration type, BlockScope scope) {
                if (!containing(type)) return false;
                // ECJ 的局部类型遍历仍会跳过非 final 静态字段与初始化块，
                // 尽管 Java 17 允许它们；resolve 已经绑定过。
                // ECJ's local-type traversal still skips non-final static fields and
                // initializers, although Java 17 permits them. Resolve already bound them.
                if (type.fields != null) for (FieldDeclaration field : type.fields)
                    if (field != null && field.isStatic() && !field.isFinal())
                        field.traverse(this, type.staticInitializerScope);
                return true;
            }
            @Override public boolean visit(MethodDeclaration method, ClassScope scope) {
                context(method.declarationSourceStart, method.declarationSourceEnd, method.isStatic());
                return true;
            }
            @Override public boolean visit(ConstructorDeclaration method, ClassScope scope) {
                context(method.declarationSourceStart, method.declarationSourceEnd, false);
                return true;
            }
            @Override public boolean visit(FieldDeclaration field, MethodScope scope) {
                context(field.declarationSourceStart, field.declarationSourceEnd, field.isStatic());
                return true;
            }
            @Override public boolean visit(Initializer block, MethodScope scope) {
                context(block.declarationSourceStart, block.declarationSourceEnd, block.isStatic());
                return true;
            }
        }, unit.scope);
        TypeDeclaration owner = current[0];
        if (owner == null || !inlineTypeValid(owner.binding)) return;
        boolean statics = staticContext[0];
        AbstractMethodDeclaration enclosing = null;
        if (owner.methods != null) for (AbstractMethodDeclaration method : owner.methods)
            if (method != null && method.declarationSourceStart <= cursor && cursor <= method.declarationSourceEnd)
                enclosing = method;
        // 相关度必须使用真实编辑器文本，绝不能用编译器的合成标识符。
        // Relevance must use actual editor text, never the compiler's synthetic identifiers.
        int repairDelta = repaired.text.length() - source.length();
        EcjInlineContext.Focus focus = new EcjInlineContext.Focus(source, caret,
                Math.min(caret, enclosing == null ? owner.bodyStart : enclosing.bodyStart),
                Math.max(caret, (enclosing == null ? owner.bodyEnd : enclosing.declarationSourceEnd) - repairDelta));
        EcjInlineSourceContext sources = new EcjInlineSourceContext(resolved, focus, facts, cancel,
                source, cursor, repairDelta - repaired.deltaBeforeCursor, repairDelta);
        facts.add("scope: " + presentationType(owner.binding) + (statics ? " [static]" : " [instance]"));
        if (enclosing != null && inlineMethodValid(enclosing.binding))
            facts.add("enclosing method: " + new String(enclosing.selector) + "("
                    + sources.parameters(enclosing.binding) + ") : "
                    + presentationType(enclosing.binding.returnType) + sources.throwsTypes(enclosing.binding));
        TypeBinding expected = EcjExpectedType.find(unit, cursor);
        if (inlineTypeValid(expected)) facts.add("expected type: " + presentationType(expected));
        List<LocalInfo> locals = new ArrayList<LocalInfo>();
        collectBoundLocals(unit.types, repaired.text, cursor, locals);
        collectExpressionLocals(unit, repaired.text, cursor, locals);
        java.util.LinkedHashMap<String, LocalInfo> visibleLocals = new java.util.LinkedHashMap<String, LocalInfo>();
        // 中间隔着的静态可执行体或静态类型会阻止捕获，包括通过嵌套实例类的情况。
        // 它自己的参数与局部变量仍然可访问。
        // An intervening static executable/type prevents capture, including through a
        // nested instance class. Its own parameters and locals remain accessible.
        for (LocalInfo local : locals) if (local.declarationStart >= localBoundary[0])
            visibleLocals.put(local.name, local);
        if (cancel.isCancelled()) return;
        // 接收者缩小到最有用的 API，但不隐藏作用域内无关的局部变量。
        // A receiver narrows the most useful API, without hiding unrelated in-scope locals.
        String receiverLabel = null;
        List<Entry> receiverEntries = new ArrayList<Entry>();
        int start = cursor;
        while (start > 0 && Character.isJavaIdentifierPart(repaired.text.charAt(start - 1))) start--;
        if (start > 0 && repaired.text.charAt(start - 1) == '.') {
            EcjQualifierFinder.Result boundReceiver = EcjQualifierFinder.find(unit, repaired.text, start - 1);
            ReceiverInfo receiver = boundReceiver == null ? null
                    : new ReceiverInfo(boundReceiver.type, boundReceiver.typeContext);
            if (receiver != null && inlineTypeValid(receiver.type)) {
                receiverLabel = "receiver type: " + presentationType(receiver.type)
                        + (receiver.typeContext ? " [type/static access]" : " [value access]");
                ReferenceBinding receiverClass = toReference(receiver.type);
                if (receiverClass != null)
                    receiverEntries = inlineMembers(receiverClass, receiver.typeContext ? MASK_STATIC : MASK_INSTANCE | MASK_STATIC,
                            new LinkedSet(), owner.binding, unit, true);
            }
        }
        // 局部类或匿名类的字段遮蔽被捕获的外层局部变量，而该类内声明的局部变量
        // 仍会遮蔽它的字段。未知字段名也参与这项检查。
        // A local/anonymous class field shadows captured outer locals, while locals declared
        // inside this class still shadow its fields. Keep unknown field names in this check.
        List<Entry> scopeNames = inlineMembers(owner.binding, statics ? MASK_STATIC : MASK_INSTANCE | MASK_STATIC,
                new LinkedSet(), owner.binding, unit, false);
        Set<String> fieldNames = new HashSet<String>();
        for (Entry entry : scopeNames) if (entry.params == null) fieldNames.add(entry.text);
        if (owner.fields != null) for (FieldDeclaration field : owner.fields)
            if (field != null && field.name != null) fieldNames.add(new String(field.name));
        for (String field : fieldNames) {
            LocalInfo local = visibleLocals.get(field);
            if (local != null && local.declarationStart >= 0 && local.declarationStart < owner.bodyStart)
                visibleLocals.remove(field);
        }
        LinkedSet seen = new LinkedSet();
        Map<String, Integer> localStarts = new HashMap<String, Integer>();
        for (LocalInfo local : visibleLocals.values()) {
            // 未知的局部变量也会遮蔽同名字段。
            // Even an unknown local shadows the field with the same name.
            seen.add(local.name);
            if (local.name.indexOf(DUMMY_IDENT) < 0 && inlineTypeValid(local.binding)) {
                facts.add(EcjInlineContext.Facts.CORE, "locals", 120 + focus.score(local.name),
                        "local: " + presentationType(local.binding) + " " + local.name);
                localStarts.put(local.name, local.declarationStart);
            }
        }
        facts.add(receiverLabel);
        List<Entry> scopeEntries = inlineMembers(owner.binding,
                statics ? MASK_STATIC : MASK_INSTANCE | MASK_STATIC, seen, owner.binding, unit, true);
        inlineMemberFacts("receiver member: ", "receiver", receiverEntries, 180, focus, expected, sources, facts);
        if (cancel.isCancelled()) return;
        inlineMemberFacts("scope member: ", "scope-api", scopeEntries, 65, focus, expected, sources, facts);
        Set<String> accessibleFields = new HashSet<String>();
        for (Entry entry : scopeEntries) if (entry.params == null) accessibleFields.add(entry.text);
        sources.file(owner, cursor, localStarts, accessibleFields);
        if (cancel.isCancelled()) return;
        {
            java.util.LinkedHashMap<String, TypeBinding> objects = new java.util.LinkedHashMap<String, TypeBinding>();
            for (LocalInfo local : visibleLocals.values())
                if (local.name.indexOf(DUMMY_IDENT) < 0 && inlineTypeValid(local.binding))
                    objects.put(local.name, local.binding);
            if (owner.fields != null) for (FieldDeclaration field : owner.fields)
                if (field != null && field.binding != null && inlineTypeValid(field.binding.type)
                        && field.name != null && (!statics || field.isStatic())
                        && !visibleLocals.containsKey(new String(field.name)))
                    objects.put(new String(field.name), field.binding.type);
            inlineObjectFacts(objects, owner.binding, unit, cancel, focus, expected, sources, facts,
                    receiverLabel == null ? 110 : 55);
        }
        // 构造器与期望结果 API 在用户敲下点号之前就需要证据。
        // Constructors and expected-result APIs need evidence before the user types a dot.
        java.util.LinkedHashMap<String, ReferenceBinding> construction = new java.util.LinkedHashMap<String, ReferenceBinding>();
        if (inlineTypeValid(expected) && toReference(expected) != null)
            construction.put(typeIdentity(expected), toReference(expected));
        for (String name : focus.constructions) {
            if (cancel.isCancelled()) return;
            if (name.isEmpty()) continue;
            ReferenceBinding type = resolveTypeName(owner.scope, name);
            if (inlineTypeValid(type)) construction.put(typeIdentity(type), type);
        }
        int inspected = 0;
        for (ReferenceBinding type : construction.values()) {
            if (cancel.isCancelled() || inspected++ >= 6) break;
            inlineConstructors(type, owner.binding, focus, sources, facts);
            if (sources.projectType(type)) inlineMemberFacts("result member: ", "result:" + typeIdentity(type),
                    inlineMembers(type, MASK_INSTANCE | MASK_STATIC, new LinkedSet(), owner.binding, unit, true),
                    85 + focus.score(new String(type.sourceName())), focus, expected, sources, facts);
        }
        inlineChains(receiverEntries, owner.binding, unit, cancel, focus, expected, sources, facts);
        sources.finish();
    }

    /**
     * 保留已输入构造器的真实类型名可绑定，而不是给它追加 dummy。
     * Keep a typed constructor's real type name bindable instead of appending a dummy to it.
     */
    private static Repair repairForInline(String source, int caret) {
        Repair repaired = repairForResolve(source, caret);
        if (EcjInlineContext.constructionAtEnd(source, caret) == null
                || !repaired.text.startsWith(DUMMY_IDENT, repaired.cursor)) return repaired;
        String after = repaired.text.substring(repaired.cursor + DUMMY_IDENT.length());
        String arguments = after.startsWith("(") ? "" : "()";
        return new Repair(repaired.text.substring(0, repaired.cursor) + arguments + after,
                repaired.cursor, repaired.deltaBeforeCursor);
    }

    /**
     * 先给每个可见对象排序，再施加有界的编译器检查上限。
     * Rank every visible object before imposing the bounded compiler-inspection limit.
     */
    private static void inlineObjectFacts(java.util.LinkedHashMap<String, TypeBinding> objects,
            ReferenceBinding owner, CompilationUnitDeclaration unit, Cancel cancel, EcjInlineContext.Focus focus,
            TypeBinding expected, EcjInlineSourceContext sources, EcjInlineContext.Facts facts, int base) {
        List<Map.Entry<String, TypeBinding>> ranked = new ArrayList<Map.Entry<String, TypeBinding>>(objects.entrySet());
        ranked.sort((left, right) -> Integer.compare(focus.score(right.getKey()), focus.score(left.getKey())));
        int inspected = 0;
        List<Entry> chainCandidates = new ArrayList<Entry>();
        for (Map.Entry<String, TypeBinding> object : ranked) {
            if (cancel.isCancelled() || inspected >= 16) break;
            if (object.getKey().indexOf(DUMMY_IDENT) >= 0) continue;
            TypeBinding type = object.getValue();
            // 数组的元素 API 不是数组自身的 API。
            // An array's element API is not an API on the array itself.
            if (type.isBaseType() || type.isArrayType()) continue;
            ReferenceBinding receiver = toReference(type);
            if (receiver == null) continue;
            inspected++;
            List<Entry> members = inlineMembers(receiver, MASK_INSTANCE | MASK_STATIC,
                    new LinkedSet(), owner, unit, true);
            for (int i = members.size() - 1; i >= 0; i--) {
                MethodBinding method = members.get(i).methodBinding;
                if (method != null && "java.lang.Object".equals(typeIdentity(method.declaringClass))) members.remove(i);
            }
            if (members.isEmpty()) continue;
            int score = base + focus.score(object.getKey()) + (sources.projectType(type) ? 15 : 0);
            for (Entry entry : members) {
                if (entry.text.indexOf(DUMMY_IDENT) >= 0) continue;
                int priority = score + inlineMemberScore(entry, focus, expected);
                facts.add(EcjInlineContext.Facts.API, "object:" + object.getKey(), priority,
                        "object member: " + object.getKey() + "." + inlineSignature(entry, sources));
                if (entry.methodBinding != null && (focus.score(entry.text) > 0 || focus.score(object.getKey()) > 0)) {
                    sources.method(entry.methodBinding, priority);
                    chainCandidates.add(entry);
                }
            }
            if (focus.constructions.contains(new String(receiver.sourceName())))
                inlineConstructors(receiver, owner, focus, sources, facts);
        }
        inlineChains(chainCandidates, owner, unit, cancel, focus, expected, sources, facts);
    }

    private static List<Entry> inlineMembers(ReferenceBinding receiver, int mask, LinkedSet seen,
            ReferenceBinding owner, CompilationUnitDeclaration unit, boolean strict) {
        List<Entry> entries = new ArrayList<Entry>();
        try { addBoundMembers(receiver, mask, "", seen, entries, true, owner, null, unit, strict); }
        catch (RuntimeException | LinkageError unavailable) {
            // resolve 之后有些二进制绑定无法惰性替换每个签名。
            // 保留已分离的已知事实，而不是丢掉整个请求上下文。
            // Some post-resolve binary bindings cannot lazily substitute every signature.
            // Keep already detached, known facts instead of dropping the entire request context.
        }
        return entries;
    }

    private static void inlineMemberFacts(String label, String group, List<Entry> entries, int base,
            EcjInlineContext.Focus focus, TypeBinding expected, EcjInlineSourceContext sources, EcjInlineContext.Facts facts) {
        for (Entry entry : entries) {
            if (entry.text.indexOf(DUMMY_IDENT) >= 0) continue;
            int priority = base + inlineMemberScore(entry, focus, expected);
            facts.add(EcjInlineContext.Facts.API, group, priority,
                    label + (entry.staticMember ? "static " : "") + entry.owner + "." + inlineSignature(entry, sources));
            if (focus.score(entry.text) > 0 || "receiver".equals(group)) sources.method(entry.methodBinding, priority);
        }
    }

    private static String inlineSignature(Entry entry, EcjInlineSourceContext sources) {
        MethodBinding method = entry.methodBinding;
        return entry.text + (entry.params == null ? "" : "(" + (method == null
                ? entry.presentationParams : sources.parameters(method)) + ")") + " : " + entry.presentationDetail
                + (method == null ? "" : sources.throwsTypes(method));
    }

    private static int inlineMemberScore(Entry entry, EcjInlineContext.Focus focus, TypeBinding expected) {
        int rank = focus.score(entry.text) + (entry.directMember ? 12 : 0);
        if (entry.methodBinding != null && inlineTypeValid(expected)
                && inlineCompatible(entry.methodBinding.returnType, expected)) rank += 35;
        if (entry.methodBinding != null && "java.lang.Object".equals(typeIdentity(entry.methodBinding.declaringClass))) rank -= 80;
        return rank;
    }

    private static void inlineChains(List<Entry> entries, ReferenceBinding owner, CompilationUnitDeclaration unit,
            Cancel cancel, EcjInlineContext.Focus focus, TypeBinding expected,
            EcjInlineSourceContext sources, EcjInlineContext.Facts facts) {
        List<Entry> ranked = new ArrayList<Entry>(entries);
        ranked.sort((left, right) -> Integer.compare(inlineMemberScore(right, focus, expected),
                inlineMemberScore(left, focus, expected)));
        Set<String> types = new HashSet<String>();
        for (Entry entry : ranked) {
            if (cancel.isCancelled() || types.size() >= 3) return;
            MethodBinding method = entry.methodBinding;
            if (method == null || !inlineTypeValid(method.returnType) || method.returnType.isArrayType()
                    || !sources.projectType(method.returnType) || toReference(method.returnType) == null
                    || !types.add(typeIdentity(method.returnType))) continue;
            inlineMemberFacts("chain result of " + entry.text + "(" + sources.parameters(method) + ") -> ",
                    "chain:" + typeIdentity(method.returnType),
                    inlineMembers(toReference(method.returnType), MASK_INSTANCE | MASK_STATIC, new LinkedSet(), owner, unit, true),
                    100 + focus.score(entry.text), focus, expected, sources, facts);
        }
    }

    private static boolean inlineCompatible(TypeBinding actual, TypeBinding expected) {
        try { return actual != null && actual.isCompatibleWith(expected); }
        catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    private static void inlineConstructors(ReferenceBinding type, ReferenceBinding owner, EcjInlineContext.Focus focus,
            EcjInlineSourceContext sources, EcjInlineContext.Facts facts) {
        if (!inlineTypeValid(type) || type.isAbstract() || type.isInterface()) return;
        for (MethodBinding method : type.availableMethods()) {
            if (method == null || !method.isConstructor() || method.isSynthetic() || !inlineMethodValid(method)
                    || !visible(method.isPublic(), method.isProtected(), method.isPrivate(), false, type, type, owner)
                    || (method.isProtected() && type.fPackage != owner.fPackage && type != owner)) continue;
            facts.add(EcjInlineContext.Facts.API, "constructors:" + typeIdentity(type),
                    150 + focus.score(new String(type.sourceName())), "constructor: " + presentationType(type)
                    + "(" + sources.parameters(method) + ")" + sources.throwsTypes(method)
                    + (type.enclosingType() != null && !type.isStatic() ? " [requires enclosing instance]" : ""));
            sources.method(method, 135 + focus.score(new String(type.sourceName())));
        }
    }

    static boolean inlineTypeValid(TypeBinding type) {
        if (type == null || !type.isValidBinding() || type.isUnresolvedType()
                || (type.tagBits & TagBits.HasMissingType) != 0) return false;
        if (type instanceof ArrayBinding) return inlineTypeValid(((ArrayBinding) type).leafComponentType);
        if (type instanceof ParameterizedTypeBinding) {
            TypeBinding[] arguments = ((ParameterizedTypeBinding) type).arguments;
            if (arguments != null) for (TypeBinding argument : arguments) if (!inlineTypeValid(argument)) return false;
        }
        return true;
    }

    static boolean inlineMethodValid(MethodBinding method) {
        if (method == null || !method.isValidBinding() || !inlineTypeValid(method.returnType)) return false;
        if (method.parameters != null) for (TypeBinding parameter : method.parameters)
            if (!inlineTypeValid(parameter)) return false;
        return true;
    }

    // 自研类型引擎接入（档 1）。
    // Integration of the own type engine (tier 1).

    private static final Object ENGINE_LOCK = new Object();
    private static volatile EngineCache ENGINE_CACHE;
    private static long engineGeneration;
    /**
     * 同时运行的补全各自固定索引；包装对象让无类路径与无调用上下文可区分。
     * Concurrent completions each pin their index, and the wrapper keeps the no-classpath and
     * no-call-context cases distinguishable.
     */
    private static final ThreadLocal<EngineContext> ACTIVE_ENGINE = new ThreadLocal<EngineContext>();

    private static final class EngineContext {
        final ClasspathTypeIndex index;
        final String environmentKey;
        final ProjectSourceModel.Snapshot snapshot;
        final ProjectClasspath.WorkingCopyTypes workingCopies;
        final Cancel cancel;
        final String matchMode;
        Map<String, TypeDeclaration> sourceTypes;
        EngineContext(ClasspathTypeIndex index, String environmentKey,
                ProjectSourceModel.Snapshot snapshot, ProjectClasspath.WorkingCopyTypes workingCopies,
                Cancel cancel, String matchMode) {
            this.index = index;
            this.environmentKey = environmentKey;
            this.snapshot = snapshot;
            this.workingCopies = workingCopies;
            this.cancel = cancel;
            this.matchMode = CompletionMatching.normalize(matchMode);
        }
    }

    private static final class EngineCache {
        final String key;
        final ClasspathTypeIndex index;
        EngineCache(String key, ClasspathTypeIndex index) { this.key = key; this.index = index; }
    }

    private static void rememberSourceTypes(EcjResolveCore.Result result) {
        EngineContext context = ACTIVE_ENGINE.get();
        if (context != null && result != null) context.sourceTypes = result.sourceTypes;
    }

    private static ClasspathTypeIndex indexFor(String[] roots) {
        if (roots == null || roots.length == 0) return null;
        String key = ProjectClasspath.keyOf(roots);
        long generation;
        synchronized (ENGINE_LOCK) {
            EngineCache cached = ENGINE_CACHE;
            if (cached != null && key.equals(cached.key)) return cached.index;
            generation = engineGeneration;
        }
        // 建立源码/jar 索引可能很慢。UI 失效绝不能等它。
        // Building a source/jar index can be slow. UI invalidation must never wait for it.
        ClasspathTypeIndex built = ClasspathTypeIndex.of(roots);
        // 取消或失败的加载不能污染之后正常的调用。
        // A cancelled/failed load must not poison later healthy calls.
        if (built == null) return null;
        synchronized (ENGINE_LOCK) {
            if (generation == engineGeneration && key.equals(ProjectClasspath.keyOf(roots))) {
                EngineCache cached = ENGINE_CACHE;
                if (cached != null && key.equals(cached.key)) return cached.index;
                ENGINE_CACHE = new EngineCache(key, built);
            }
        }
        return built;
    }

    private static EngineContext enterEngineCall(String[] roots,
            ProjectSourceModel.Snapshot snapshot, Cancel cancel) {
        return enterEngineCall(roots, snapshot, cancel, CompletionMatching.PREFIX);
    }

    private static EngineContext enterEngineCall(String[] roots,
            ProjectSourceModel.Snapshot snapshot, Cancel cancel, String matchMode) {
        EngineContext previous = ACTIVE_ENGINE.get();
        String key = ProjectClasspath.keyOf(roots)
                + (snapshot == null ? "" : "\n" + snapshot.environmentKey());
        ClasspathTypeIndex index = indexFor(roots);
        ACTIVE_ENGINE.set(new EngineContext(index, key, snapshot,
                snapshot == null ? null : ProjectClasspath.workingCopyTypes(roots, snapshot), cancel, matchMode));
        return previous;
    }

    private static void leaveEngineCall(EngineContext previous) {
        if (previous == null) ACTIVE_ENGINE.remove();
        else ACTIVE_ENGINE.set(previous);
    }

    private static ClasspathTypeIndex currentEngineIndex() {
        EngineContext context = ACTIVE_ENGINE.get();
        EngineCache cached = ENGINE_CACHE;
        return context == null ? (cached == null ? null : cached.index) : context.index;
    }

    /**
     * 工程源码或依赖改变后，丢弃成员、类型名与不存在类型的旧索引。
     * After project source or dependencies change, drops the stale member, type-name and
     * missing-type indexes.
     */
    public static void invalidateTypeEngineClasspath() {
        synchronized (ENGINE_LOCK) {
            engineGeneration++;
            ENGINE_CACHE = null;
        }
    }

    /**
     * 设置或复用类型引擎的类路径（视图在 setClasspathRoots 之后调用；null 关闭引擎路径）。
     * Sets or reuses the type engine classpath; the view calls it after setClasspathRoots, and null
     * disables the engine path.
     */
    public static void setTypeEngineClasspath(String[] roots) {
        if (roots == null || roots.length == 0) {
            invalidateTypeEngineClasspath();
            return;
        }
        indexFor(roots);
    }

    static ClasspathTypeIndex engineIndex() {
        return currentEngineIndex();
    }

    /**
     * 用自研引擎收集成员；返回 true 表示已处理，调用方不再走 ECJ 路径。
     * Collects members with the own engine; true means handled, so the caller skips the ECJ path.
     */
    private static boolean engineMembers(String source, int dotPos, String prefix,
            CompilationUnitDeclaration unit, List<LocalInfo> locals, TypeDeclaration curTd,
            List<Entry> out, boolean cs, TypeBinding expected, EcjQualifierFinder.Result qualifier) {
        try {
            ClasspathTypeIndex idx = currentEngineIndex();
            if (idx == null || unit == null) return false;
            String chainText = qualifierChain(source, dotPos);
            if (chainText == null || chainText.length() == 0) return false;
            TypeNames.Context ctx = typeNamesContext(unit);
            ReceiverTypes.RootTypes roots = new AstRootTypes(source, unit, locals, dotPos);
            ReceiverTypes.Resolved rr = ReceiverTypes.resolve(idx, ctx, roots, chainText);
            JType receiverType = rr == null ? null : rr.type;
            boolean typeContext = rr != null && rr.typeContext;
            if (receiverType == null || receiverType.name == null || !idx.has(receiverType.name)) {
                // 源码方法可能返回索引里的库类型，尽管独立的签名索引无法解析
                // 这条链的源码部分。使用已解析出的表达式类型，避免在 ECJ 重置
                // 类型缓存之后再做惰性 BinaryTypeBinding 解析。
                // A source method can return an indexed library type, even though
                // the independent signature index cannot resolve the source part
                // of the chain. Use the already resolved expression type, avoiding
                // lazy BinaryTypeBinding resolution after ECJ reset its type caches.
                if (qualifier == null || qualifier.type == null
                        || !qualifier.type.isValidBinding()) return false;
                receiverType = expectedAsJType(qualifier.type);
                typeContext = qualifier.typeContext;
                if (receiverType == null || receiverType.name == null
                        || !idx.has(receiverType.name)) return false;
            }
            String selfName = enclosingTypeName(unit.types, dotPos);
            MemberTable.Enclosing enc = new MemberTable.Enclosing(selfName,
                    TypeNames.packageOf(selfName), selfAndSupersOf(curTd, selfName));
            JType expectedType = expectedAsJType(expected);
            LinkedSet seen = new LinkedSet();
            for (MemberTable.Member m : MemberTable.members(idx, receiverType, enc)) {
                if (m == null || m.name == null) continue;
                if (typeContext && !m.isStatic()) continue;
                if (!match(m.name, prefix, cs)) continue;
                String key = m.name + (m.isMethod() ? "|" + engineParamsKey(m.parameters) : "|F");
                if (!seen.add(key)) continue;
                int match = indexedAssignable(idx, expectedType, m.type, 0)
                        ? (m.type != null && expectedType != null
                            && expectedType.full().equals(m.type.full()) ? 2 : 1) : 0;
                String context = receiverType.full() + "|expected="
                        + (expectedType == null ? "" : expectedType.full());
                out.add(new Entry(m.name, K_MEMBER, m.type != null ? m.type.display() : null,
                        m.isMethod() ? engineParamsDisplay(m.parameters) : null,
                        CompletionRank.P_MEMBER - m.depth,
                        m.declaringType == null ? null : JType.simpleName(m.declaringType),
                        m.isStatic(), null).withRelevance(new CompletionRank.Relevance(match,
                            expected != null, m.depth + 1,
                            (m.modifiers & ClassFileConstants.AccDeprecated) != 0,
                            technicalObjectMember(m.declaringType, m.name),
                            m.declaringType + (m.isMethod() ? "|" + engineParamsKey(m.parameters) : "|F"),
                            context, 0, 0)).withDirectMember(m.depth==0&&!"java.lang.Object".equals(receiverType.name))
                                .withPresentationTypes(m.type==null?null:m.type.full(),m.isMethod()?engineParamsFull(m.parameters,m.varargs):null));

            }
            return true;
        } catch (Throwable t) {
            // 引擎异常：退回 ECJ 路径（不静默失败）。
            // Engine failure: fall back to the ECJ path rather than failing silently.
            return false;
        }
    }


    /**
     * 类型名候选：已导入包里的类型。只查局部变量、字段、方法、源码类型和 JDK 名会漏掉它们。
     * 于是 `import org.json.*;` 之后敲 `json` 什么也不提示。
     * 来源四路（与 Java 的作用域一致）：显式 import、按需 import 的包、当前包、java.lang。
     * 类名枚举按包缓存（见 {@link ClasspathTypeIndex#simpleNamesIn}）；只在标识符位置追加。
     * Type-name candidates: types in imported packages. Searching only locals, fields, methods, source
     * types and JDK names misses them, so `json` after `import org.json.*;` suggests nothing.
     * Four sources, matching Java scoping: explicit imports, on-demand imported packages, the current
     * package and java.lang.
     * Class-name enumeration is cached per package (see {@link ClasspathTypeIndex#simpleNamesIn}) and
     * is applied at identifier positions only.
     */
    private static void addImportedTypeNames(TypeNames.Context ctx, String prefix, boolean cs,
            LinkedSet seen, List<Entry> out) {
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null || ctx == null) return;
        if (ctx.singleImports != null) {
            for (String fqn : ctx.singleImports) {
                String simple = TypeNames.simpleOf(fqn);
                if (simple == null || !match(simple, prefix, cs)) continue;
                if (!sourceTypeVisible(idx, fqn, ctx.packageName)) continue;
                if (!seen.add(simple)) continue;
                out.add(new Entry(simple, K_TYPE, fqn, null, typePriority(idx, fqn)));
            }
        }
        java.util.List<String> pkgs = new java.util.ArrayList<String>();
        if (ctx.onDemandPackages != null) pkgs.addAll(ctx.onDemandPackages);
        if (ctx.packageName != null && ctx.packageName.length() > 0) pkgs.add(ctx.packageName);
        pkgs.add("java.lang");
        for (String pkg : pkgs) {
            java.util.List<String> names = simpleTypeNamesIn(idx, pkg);
            for (int i = 0; i < names.size(); i++) {
                String simple = names.get(i);
                if (!match(simple, prefix, cs)) continue;
                String fqn = pkg + "." + simple;
                if (!sourceTypeVisible(idx, fqn, ctx.packageName)) continue;
                if (!seen.add(simple)) continue;
                out.add(new Entry(simple, K_TYPE, fqn, null, typePriority(idx, fqn)));
            }
        }
    }

    private static int typePriority(ClasspathTypeIndex idx, String fqn) {
        ProjectClasspath.WorkingCopyTypes copies = workingCopyTypes();
        return (copies != null && copies.types.containsKey(fqn))
                || (idx != null && idx.isSourceType(fqn))
                ? CompletionRank.P_PROJECT_TYPE : CompletionRank.P_LIBRARY_TYPE;
    }

    private static ProjectClasspath.WorkingCopyTypes workingCopyTypes() {
        EngineContext context = ACTIVE_ENGINE.get();
        return context == null ? null : context.workingCopies;
    }

    private static boolean sourceTypeVisible(ClasspathTypeIndex idx, String fqn, String fromPackage) {
        ProjectClasspath.WorkingCopyTypes copies = workingCopyTypes();
        if (copies != null) {
            Boolean visible = copies.types.get(fqn);
            if (visible != null) return visible.booleanValue()
                    || TypeNames.packageOf(fqn).equals(fromPackage);
            if (copies.replacedTypes.contains(fqn)) return false;
        }
        return !idx.isSourceType(fqn) || idx.isSourceTypeVisible(fqn, fromPackage);
    }

    private static List<String> simpleTypeNamesIn(ClasspathTypeIndex idx, String pkg) {
        ProjectClasspath.WorkingCopyTypes copies = workingCopyTypes();
        if (copies == null) return idx.simpleNamesIn(pkg);
        Set<String> names = new HashSet<String>(idx.simpleNamesIn(pkg));
        for (String removed : copies.replacedTypes)
            if (pkg.equals(TypeNames.packageOf(removed))) names.remove(TypeNames.simpleOf(removed));
        for (String added : copies.types.keySet())
            if (pkg.equals(TypeNames.packageOf(added))) names.add(TypeNames.simpleOf(added));
        ArrayList<String> ordered = new ArrayList<String>(names);
        java.util.Collections.sort(ordered);
        return ordered;
    }

    private static String jdkTypeName(String simple) {
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null) return null;
        String lang = "java.lang." + simple;
        if (idx.has(lang)) return lang;
        String util = "java.util." + simple;
        return idx.has(util) ? util : null;
    }

    /**
     * 常用名表只是种子；真实类路径决定 API 是否存在与是否可见。
     * The common-name table is a seed only; a real classpath decides API presence and visibility.
     */
    private static void addCommonJdkTypes(String prefix, boolean cs, LinkedSet seen, List<Entry> out) {
        ClasspathTypeIndex idx = currentEngineIndex();
        for (String simple : JdkMembers.NAMES) {
            if (!match(simple, prefix, cs)) continue;
            String fqn = jdkTypeName(simple);
            if (idx != null) {
                ClassSignatures.ClassInfo type = fqn == null ? null : idx.type(fqn);
                if (type == null || (type.modifiers & ClassFileConstants.AccPublic) == 0) continue;
            }
            if (seen.add(simple)) out.add(new Entry(simple, K_TYPE,
                    fqn == null ? "class" : fqn, null, CompletionRank.P_LIBRARY_TYPE));
        }
    }

    /**
     * 公开的库/API 类型在 import 之前就可用；每个不同的全名都保留。
     * Public library/API types are available before import; retain each distinct full name.
     */
    private static void addUnimportedBinaryTypeNames(TypeNames.Context ctx, String prefix,
            boolean cs, List<Entry> out) {
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null || ctx == null || prefix == null || prefix.length() == 0) return;
        Set<String> existing = new HashSet<String>();
        for (Entry entry : out)
            if (entry.kind == K_TYPE && entry.detail != null) existing.add(entry.detail);
        EngineContext engine = ACTIVE_ENGINE.get();
        for (String fqn : idx.visibleBinaryNamesMatching(prefix, cs, ctx.packageName,
                currentMatchMode(), engine == null ? Cancel.NEVER : engine.cancel)) {
            if (Thread.currentThread().isInterrupted()
                    || (engine != null && engine.cancel.isCancelled()))
                throw new java.util.concurrent.CancellationException();
            if (existing.contains(fqn)) continue;
            existing.add(fqn);
            out.add(new Entry(TypeNames.simpleOf(fqn), K_TYPE, fqn, null,
                    CompletionRank.P_LIBRARY_TYPE));
        }
    }

    /**
     * 未导入的工程源码类也参与补全；跨包只列公开类，选择时由视图插入全限定名。
     * Project source classes that are not imported also take part; across packages only public
     * classes are listed, and the view inserts the fully qualified name on selection.
     */
    private static void addProjectTypeNames(TypeNames.Context ctx, String prefix, boolean cs,
            List<Entry> out) {
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null || ctx == null) return;
        Set<String> effective = idx.sourceTypeNames();
        ProjectClasspath.WorkingCopyTypes copies = workingCopyTypes();
        if (copies != null) {
            effective.removeAll(copies.replacedTypes);
            effective.addAll(copies.types.keySet());
        }
        ArrayList<String> names = new ArrayList<String>(effective);
        java.util.Collections.sort(names);
        for (String fqn : names) {
            if (Thread.currentThread().isInterrupted()) return;
            String simple = TypeNames.simpleOf(fqn);
            if (!match(simple, prefix, cs)) continue;
            // 本文件已先收集。
            // Already collected from this file.
            if (ctx.sourceTypes.contains(fqn)) continue;
            if (!sourceTypeVisible(idx, fqn, ctx.packageName)) continue;
            // 已由显式 import 收集。
            // Already collected by an explicit import.
            if (ctx.singleImports.contains(fqn)) continue;
            if (ctx.packageName.equals(TypeNames.packageOf(fqn))) continue;
            if (ctx.onDemandPackages.contains(TypeNames.packageOf(fqn))) continue;
            out.add(new Entry(simple, K_TYPE, fqn, null, CompletionRank.P_PROJECT_TYPE));
        }
    }

    /**
     * 成员权重按相对接收者的声明深度：0 = 接收者自己声明（最高），1 = 直接父类，
     * ≥2 = 更上层（含 java.lang.Object 的方法，永远排最后）。
     * Member weight follows declaration depth relative to the receiver: 0 for a member of the receiver
     * itself, the highest rank, 1 for the direct superclass, and 2 or more for higher levels, which
     * includes java.lang.Object's methods and always ranks last.
     */
    /**
     * 枚举光标处已绑定包的类型。
     * Enumerates the types of the package bound at the caret.
     */
    private static void addPackageTypes(String pkg, String prefix, boolean cs, List<Entry> out) {
        ClasspathTypeIndex idx = currentEngineIndex();
        if (idx == null) return;
        for (String simple : simpleTypeNamesIn(idx, pkg)) {
            if (!match(simple, prefix, cs)) continue;
            out.add(new Entry(simple, K_TYPE, pkg + "." + simple));
        }
    }

    private static java.util.Set<String> selfAndSupersOf(TypeDeclaration curTd, String selfName) {
        java.util.Set<String> set = new java.util.HashSet<String>();
        if (selfName != null && selfName.length() > 0) set.add(selfName);
        try {
            if (curTd != null && curTd.binding != null) {
                ReferenceBinding rb = curTd.binding;
                for (int guard = 0; rb != null && guard < 64; guard++) {
                    set.add(new String(rb.qualifiedSourceName()));
                    ReferenceBinding[] itfs = rb.superInterfaces();
                    if (itfs != null) {
                        for (ReferenceBinding itf : itfs) {
                            if (itf != null) set.add(new String(itf.qualifiedSourceName()));
                        }
                    }
                    rb = rb.superclass();
                }
            }
        } catch (Throwable ignore) { }
        return set;
    }

    /**
     * 期望类型（ECJ）→ JType（自研）；解析不出返回 null，此时不做类型匹配加权。
     * The expected type (ECJ) as a JType from the own engine; null when it cannot be resolved, which
     * skips the type-match weighting.
     */
    private static JType expectedAsJType(TypeBinding expected) {
        if (expected == null) return null;
        try {
            String name = new String(expected.readableName()).replace('/', '.');
            return SourceTypeParser.parse(name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 期望类型排序需要不变的类型实参，与原始成员查找不同。
     * Expected-type ranking needs invariant type arguments, unlike raw member lookup.
     */
    private static boolean indexedAssignable(ClasspathTypeIndex idx, JType target, JType value,
            int depth) {
        if (target == null || value == null || depth > 32
                || target.kind == JType.VOID || value.kind == JType.VOID) return false;
        if (target.kind == JType.ARRAY && value.kind == JType.ARRAY) {
            if (JTypes.isPrimitive(target.component) || JTypes.isPrimitive(value.component))
                return target.component.full().equals(value.component.full());
            return indexedAssignable(idx, target.component, value.component, depth + 1);
        }
        if (target.kind == JType.PRIMITIVE && "char".equals(target.name)) {
            return "char".equals(value.name) || "java.lang.Character".equals(value.name);
        }
        if (!Assignability.isAssignable(idx, target, value)) return false;
        if (target.kind != JType.CLASS || target.args == null || target.args.length == 0) return true;
        JType aligned = null;
        if (value.kind == JType.CLASS) {
            for (JType candidate : MemberTable.linearize(idx, value)) {
                if (target.name.equals(candidate.name)) { aligned = candidate; break; }
            }
        }
        if (aligned == null) return false;
        // Java 允许非受检的原始类型转换。
        // Java permits an unchecked raw conversion.
        if (aligned.args == null) return true;
        if (aligned.args.length != target.args.length) return false;
        for (int i = 0; i < target.args.length; i++) {
            JType wanted = target.args[i], supplied = aligned.args[i];
            if (wanted == null || supplied == null) return false;
            if (wanted.kind != JType.WILDCARD) {
                if (!wanted.full().equals(supplied.full())) return false;
                continue;
            }
            if (wanted.wildcard == JType.WC_UNBOUNDED || wanted.bound == null) continue;
            if (wanted.wildcard == JType.WC_EXTENDS) {
                JType upper = supplied;
                if (supplied.kind == JType.WILDCARD) {
                    upper = supplied.wildcard == JType.WC_EXTENDS && supplied.bound != null
                            ? supplied.bound : JType.classType("java.lang.Object");
                }
                if (!indexedAssignable(idx, wanted.bound, upper, depth + 1)) return false;
            } else {
                JType lower = supplied;
                if (supplied.kind == JType.WILDCARD) {
                    if (supplied.wildcard != JType.WC_SUPER || supplied.bound == null) return false;
                    lower = supplied.bound;
                }
                if (!indexedAssignable(idx, lower, wanted.bound, depth + 1)) return false;
            }
        }
        return true;
    }

    private static String engineParamsKey(JType[] params) {
        StringBuilder sb = new StringBuilder();
        for (JType p : params) sb.append(JTypes.erasure(p).full()).append(',');
        return sb.toString();
    }

    private static String engineParamsDisplay(JType[] params) {
        StringBuilder sb = new StringBuilder();
        for (JType p : params) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p == null ? "?" : p.display());
        }
        return sb.toString();
    }

    private static String engineParamsFull(JType[] params, boolean varargs) {
        StringBuilder out=new StringBuilder();
        if(params!=null)for(int i=0;i<params.length;i++){
            if(i>0)out.append(", ");String type=params[i]==null?"?":params[i].full();
            if(varargs&&i==params.length-1&&type.endsWith("[]"))type=type.substring(0,type.length()-2)+"...";
            out.append(type);
        }
        return out.toString();
    }

    /**
     * 名字根是当前光标处的词法事实，绝不是整文件的名称映射。
     * Name roots are lexical facts at this caret, never a whole-file name map.
     */
    private static final class AstRootTypes implements ReceiverTypes.RootTypes {
        private final Map<String, String> declTypes = new HashMap<String, String>();
        private final TypeNames.Context ctx;

        AstRootTypes(String source, CompilationUnitDeclaration unit, List<LocalInfo> locals,
                final int cursor) {
            ctx = typeNamesContext(unit);
            // 字段即使声明在使用之后也可见。只有外层类型会提供字段；
            // 兄弟类或另一个方法的声明不能替代这个接收者。
            // Fields are visible even when declared after use. Only enclosing types contribute;
            // a sibling class or another method's declarations cannot replace this receiver.
            if (unit != null) unit.traverse(new ASTVisitor() {
                private boolean containingType(TypeDeclaration td) {
                    if (td == null || cursor < td.declarationSourceStart
                            || cursor > td.declarationSourceEnd) return false;
                    if (td.fields != null) for (FieldDeclaration field : td.fields) {
                        if (field == null || field.name == null || field.type == null) continue;
                        String text = EcjCompletionCore.declaredTypeText(field.type);
                        if (text != null) declTypes.put(new String(field.name), text);
                    }
                    return true;
                }
                @Override public boolean visit(TypeDeclaration td, CompilationUnitScope scope) {
                    return containingType(td);
                }
                @Override public boolean visit(TypeDeclaration td, ClassScope scope) {
                    return containingType(td);
                }
                @Override public boolean visit(TypeDeclaration td, BlockScope scope) {
                    return containingType(td);
                }
            }, unit.scope);
            // 已有的“包含块/lambda”遍历已经选出可见声明。
            // 它由外到内的顺序让局部变量或参数遮蔽外层字段。
            // The existing containing-block/lambda walker already selects visible declarations.
            // Its outer-to-inner order makes a local/parameter shadow an enclosing field.
            for (LocalInfo local : locals) {
                String text = local.declaredType;
                if (text == null || text.length() == 0 || "?".equals(text) || "var".equals(text)) {
                    text = local.binding != null && local.binding.isValidBinding()
                            ? readable(local.binding) : null;
                }
                // 未解析出类型但可见的名字也要保留，使同名类型无法胜出。
                // Keep an unresolved visible name present so a type of that name cannot win.
                declTypes.put(local.name, text);
            }
            recordResolvedRoot(source, unit, cursor);
        }

        /**
         * 解析成功的用法能区分内层字段与捕获的局部变量、外层字段。
         * A resolved use distinguishes an inner field from captured locals and outer fields.
         */
        private void recordResolvedRoot(String source, CompilationUnitDeclaration unit, final int dotPos) {
            if (unit == null || unit.scope == null) return;
            String chain = qualifierChain(source, dotPos);
            if (chain.length() == 0 || !Character.isJavaIdentifierStart(chain.charAt(0))) return;
            int tokenEnd = 1;
            while (tokenEnd < chain.length() && Character.isJavaIdentifierPart(chain.charAt(tokenEnd))) tokenEnd++;
            final String rootName = chain.substring(0, tokenEnd);
            final int start = qualifierChainStart(source, dotPos);
            final int[] bestStart = { Integer.MAX_VALUE };
            unit.traverse(new ASTVisitor() {
                private void record(Binding binding, int position) {
                    if (!(binding instanceof VariableBinding) || !binding.isValidBinding()
                            || position < start || position >= dotPos || position >= bestStart[0]) return;
                    VariableBinding variable = (VariableBinding) binding;
                    if (!rootName.equals(new String(variable.name)) || variable.type == null
                            || !variable.type.isValidBinding()) return;
                    String text = readable(variable.type);
                    if (variable instanceof LocalVariableBinding) {
                        LocalDeclaration declaration = ((LocalVariableBinding) variable).declaration;
                        String written = declaration == null ? null : EcjCompletionCore.declaredTypeText(declaration.type);
                        // 显式写出的局部泛型可能比 ECJ 的恢复绑定更精确。
                        // Explicit local generics can remain more precise than ECJ's recovery binding.
                        if (written != null && !"var".equals(written)) text = written;
                    }
                    declTypes.put(rootName, text);
                    bestStart[0] = position;
                }
                @Override public boolean visit(SingleNameReference name, BlockScope scope) {
                    record(name.binding, name.sourceStart);
                    return true;
                }
                @Override public boolean visit(QualifiedNameReference name, BlockScope scope) {
                    if (name.tokens != null && name.tokens.length > 0
                            && rootName.equals(new String(name.tokens[0]))) record(name.binding, name.sourceStart);
                    return true;
                }
            }, unit.scope);
        }

        @Override public String declaredTypeText(String name) { return declTypes.get(name); }

        @Override public boolean isTypeName(String name) {
            return !declTypes.containsKey(name) && TypeNames.resolve(currentEngineIndex(), name, ctx) != null;
        }
    }

    /**
     * ECJ 会打印完整的类型实参与维度，List<T> 上不同于 TypeReference.sourceEnd。
     * ECJ prints full type arguments/dimensions, unlike TypeReference.sourceEnd for List<T>.
     */
    private static String declaredTypeText(TypeReference type) {
        return type == null ? null : type.toString();
    }

    /**
     * 由编译单元构造名称解析上下文（包/导入/外层类型/类型参数/本文件声明的类型）。
     * Builds the name resolution context from a compilation unit: package, imports, enclosing
     * types, type parameters and the types declared in this file.
     */
    private static TypeNames.Context typeNamesContext(CompilationUnitDeclaration unit) {
        String pkg = "";
        try {
            if (unit != null && unit.currentPackage != null && unit.currentPackage.tokens != null) {
                StringBuilder sb = new StringBuilder();
                for (char[] t : unit.currentPackage.tokens) {
                    if (sb.length() > 0) sb.append('.');
                    sb.append(new String(t));
                }
                pkg = sb.toString();
            }
        } catch (Throwable ignore) { }
        java.util.List<String> singles = new ArrayList<String>();
        java.util.List<String> onDemand = new ArrayList<String>();
        try {
            if (unit != null && unit.imports != null) {
                for (ImportReference imp : unit.imports) {
                    if (imp == null || imp.getImportName() == null) continue;
                    StringBuilder sb = new StringBuilder();
                    char[][] toks = imp.getImportName();
                    for (int i = 0; i < toks.length; i++) {
                        if (i > 0) sb.append('.');
                        sb.append(new String(toks[i]));
                    }
                    if (imp.isStatic() && imp.trailingStarPosition <= 0) {
                        // 只有真实导入的成员类型才进入类型名表。
                        // Only a real imported member type belongs in the type-name table.
                        ReferenceBinding type = resolveTypeName(unit.scope, sb.toString());
                        ClasspathTypeIndex index = currentEngineIndex();
                        if (type == null && (index == null || TypeNames.resolve(index, sb.toString(),
                                new TypeNames.Context(pkg, null, null, null, null)) == null)) continue;
                    }
                    if (imp.trailingStarPosition > 0) onDemand.add(sb.toString());
                    else singles.add(sb.toString());
                }
            }
        } catch (Throwable ignore) { }
        java.util.List<String> sources = new ArrayList<String>();
        collectSourceTypeNames(unit != null ? unit.types : null, pkg, sources);
        return new TypeNames.Context(pkg, singles, onDemand, null, null, sources);
    }

    /**
     * 未导入的工程类插入全限定名，避免选中后留下无法编译的简单名。
     * An unimported project class is inserted as its fully qualified name, so a selection never
     * leaves a simple name that cannot compile.
     */
    public static String typeInsertionText(String source, String simple, String fqn) {
        return typeInsertionText(source, simple, fqn, -1);
    }

    /**
     * replacementStart 是被替换标识符的绝对起点，不含它的限定前缀。
     * replacementStart is the absolute start of the identifier being replaced, not its qualifier.
     */
    public static String typeInsertionText(String source, String simple, String fqn,
            int replacementStart) {
        return typeInsertionText(source, simple, fqn, replacementStart, null, null);
    }

    /**
     * 检查隐式 import 时，选择使用编辑器真实的类路径与工作副本。
     * Selection uses the editor's exact classpath/working copies when checking implicit imports.
     */
    public static String typeInsertionText(String source, String simple, String fqn,
            int replacementStart, String[] roots, ProjectSourceModel.Snapshot snapshot) {
        if (source != null && replacementStart >= 0 && replacementStart <= source.length()) {
            int before = replacementStart - 1;
            while (before >= 0 && Character.isWhitespace(source.charAt(before))) before--;
            if (before >= 0 && source.charAt(before) == '.') return simple;
        }
        if (simple == null || fqn == null || !fqn.endsWith("." + simple)) return simple;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source == null ? "" : source);
        TypeNames.Context ctx = typeNamesContext(unit);
        for (String local : ctx.sourceTypes) {
            if (simple.equals(TypeNames.simpleOf(local)) && !fqn.equals(local)) return fqn;
        }
        for (String imported : ctx.singleImports) {
            if (simple.equals(TypeNames.simpleOf(imported)) && !fqn.equals(imported)) return fqn;
        }
        if (hasDeclaredTypeParameter(unit, simple)) return fqn;
        if (fqn.equals(ctx.packageName.length() == 0 ? simple : ctx.packageName + "." + simple)) {
            return simple;
        }
        if (ctx.singleImports.contains(fqn)) return simple;
        if ("java.lang".equals(TypeNames.packageOf(fqn))) {
            if (roots != null && roots.length > 0) {
                EngineCache cache = ENGINE_CACHE;
                if (cache == null || !cache.key.equals(ProjectClasspath.keyOf(roots))) return fqn;
                ClasspathTypeIndex idx = cache.index;
                ProjectClasspath.WorkingCopyTypes copies = snapshot == null ? null
                        : idx.workingCopyTypes(snapshot);
                String samePackage = ctx.packageName.length() == 0
                        ? simple : ctx.packageName + "." + simple;
                if (!fqn.equals(samePackage) && insertionTypeVisible(idx, copies,
                        samePackage, ctx.packageName)) return fqn;
                for (String pkg : ctx.onDemandPackages) {
                    String imported = pkg + "." + simple;
                    if (!fqn.equals(imported) && insertionTypeVisible(idx, copies,
                            imported, ctx.packageName)) return fqn;
                }
            }
            return simple;
        }
        return fqn;
    }

    public static final class TypeInsertionPlan {
        public final String referenceText;
        public final int importOffset;
        public final String importText;

        private TypeInsertionPlan(String referenceText, JavaQuickFix.ImportEdit edit) {
            this.referenceText = referenceText;
            this.importOffset = edit == null ? -1 : edit.offset;
            this.importText = edit == null ? null : edit.text;
        }
    }

    /**
     * 在不重新绑定现有可见类型的前提下，选择简单引用加 import。
     * Select a simple reference plus import when that does not rebind an existing visible type.
     */
    public static TypeInsertionPlan typeInsertionPlan(String source, String simple, String fqn,
            int replacementStart, String[] roots, ProjectSourceModel.Snapshot snapshot) {
        return typeInsertionPlan(source, simple, fqn, replacementStart, roots, snapshot, true);
    }

    public static TypeInsertionPlan typeInsertionPlan(String source, String simple, String fqn,
            int replacementStart, String[] roots, ProjectSourceModel.Snapshot snapshot, boolean autoImport) {
        if (source != null && replacementStart >= 0 && replacementStart <= source.length()) {
            int before = replacementStart - 1;
            while (before >= 0 && Character.isWhitespace(source.charAt(before))) before--;
            if (before >= 0 && source.charAt(before) == '.') return typeReference(simple);
        }
        if (simple == null || fqn == null || !fqn.endsWith("." + simple)) return typeReference(simple);
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source == null ? "" : source);
        if (unit == null) return typeReference(fqn);
        if (unit.imports != null && replacementStart >= 0) for (ImportReference imported : unit.imports)
            if (imported != null && replacementStart >= imported.declarationSourceStart
                    && replacementStart <= imported.declarationSourceEnd) return typeReference(fqn);
        TypeNames.Context ctx = typeNamesContext(unit);
        for (String local : ctx.sourceTypes) {
            if (simple.equals(TypeNames.simpleOf(local)) && !fqn.equals(local)) return typeReference(fqn);
        }
        if (hasLocalTypeName(unit, simple) || hasDeclaredTypeParameter(unit, simple)) return typeReference(fqn);
        if (hasInheritedTypeName(unit, replacementStart, simple, ctx, roots)) return typeReference(fqn);
        for (String imported : ctx.singleImports) {
            if (simple.equals(TypeNames.simpleOf(imported)) && !fqn.equals(imported)) return typeReference(fqn);
        }
        if (ctx.sourceTypes.contains(fqn) || ctx.singleImports.contains(fqn)
                || fqn.equals(ctx.packageName.length() == 0 ? simple : ctx.packageName + "." + simple))
            return typeReference(simple);

        EngineCache cache = ENGINE_CACHE;
        if (roots == null || roots.length == 0 || cache == null
                || !cache.key.equals(ProjectClasspath.keyOf(roots))) return typeReference(fqn);
        ClasspathTypeIndex idx = cache.index;
        ProjectClasspath.WorkingCopyTypes copies = snapshot == null ? null : idx.workingCopyTypes(snapshot);
        String samePackage = ctx.packageName.length() == 0 ? simple : ctx.packageName + "." + simple;
        if (!fqn.equals(samePackage) && insertionTypeVisible(idx, copies, samePackage, ctx.packageName))
            return typeReference(fqn);
        String implicit = "java.lang." + simple;
        if (!fqn.equals(implicit) && insertionTypeVisible(idx, copies, implicit, ctx.packageName))
            return typeReference(fqn);
        for (String pkg : ctx.onDemandPackages) {
            String imported = pkg + "." + simple;
            if (!fqn.equals(imported) && (insertionTypeVisible(idx, copies, imported, ctx.packageName)
                    || sourceMemberTypesUnknown(idx, copies, pkg)))
                return typeReference(fqn);
        }
        if ("java.lang".equals(TypeNames.packageOf(fqn))
                || ctx.onDemandPackages.contains(TypeNames.packageOf(fqn))) return typeReference(simple);
        if (!autoImport) return typeReference(fqn);
        JavaQuickFix.ImportEdit edit = JavaQuickFix.importEdit(source, fqn, replacementStart);
        return edit == null ? typeReference(fqn) : new TypeInsertionPlan(simple, edit);
    }

    private static TypeInsertionPlan typeReference(String text) {
        return new TypeInsertionPlan(text, null);
    }

    /**
     * 源码的按需 import 可能给出二进制名索引里没有的嵌套类型。
     * Source type-on-demand imports may expose nested types absent from the binary name index.
     */
    private static boolean sourceMemberTypesUnknown(ClasspathTypeIndex idx,
            ProjectClasspath.WorkingCopyTypes copies, String container) {
        String candidate = container;
        while (candidate.length() > 0) {
            if (copies != null && copies.types.containsKey(candidate)) return true;
            if ((copies == null || !copies.replacedTypes.contains(candidate)) && idx.isSourceType(candidate))
                return true;
            int dot = candidate.lastIndexOf('.');
            if (dot < 0) break;
            candidate = candidate.substring(0, dot);
        }
        return false;
    }

    /**
     * 局部类可以遮蔽已导入的类型，却不出现于顶层名字表。
     * A local class can shadow an imported type without appearing in the top-level name table.
     */
    private static boolean hasLocalTypeName(CompilationUnitDeclaration unit, final String name) {
        final boolean[] found = { false };
        unit.traverse(new ASTVisitor() {
            @Override public boolean visit(TypeDeclaration type, BlockScope scope) {
                found[0] |= type.name != null && name.equals(new String(type.name));
                return true;
            }
        }, unit.scope);
        return found[0];
    }

    /**
     * 继承来的成员类型会遮蔽 import；只检查包含被接受引用的那些类。
     * Inherited member types shadow imports. Inspect only classes enclosing the accepted reference.
     */
    private static boolean hasInheritedTypeName(CompilationUnitDeclaration unit, final int offset,
            String simple, TypeNames.Context ctx, String[] roots) {
        final List<TypeDeclaration> enclosing = new ArrayList<TypeDeclaration>();
        unit.traverse(new ASTVisitor() {
            private boolean record(TypeDeclaration type) {
                if (offset < 0 || (offset >= type.declarationSourceStart
                        && offset <= type.declarationSourceEnd)) enclosing.add(type);
                return true;
            }
            @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) { return record(type); }
            @Override public boolean visit(TypeDeclaration type, ClassScope scope) { return record(type); }
            @Override public boolean visit(TypeDeclaration type, BlockScope scope) { return record(type); }
        }, unit.scope);
        ArrayDeque<String> parents = new ArrayDeque<String>();
        for (TypeDeclaration type : enclosing) {
            if (type.superclass != null) parents.add(typeReferenceName(type.superclass));
            if (type.superInterfaces != null) for (TypeReference parent : type.superInterfaces)
                if (parent != null) parents.add(typeReferenceName(parent));
        }
        if (parents.isEmpty()) return false;
        EngineCache cache = ENGINE_CACHE;
        if (roots == null || roots.length == 0 || cache == null
                || !cache.key.equals(ProjectClasspath.keyOf(roots))) return true;
        ClasspathTypeIndex idx = cache.index;
        Set<String> visited = new HashSet<String>();
        while (!parents.isEmpty()) {
            String name = parents.removeFirst();
            String resolved = TypeNames.resolve(idx, name, ctx);
            // 只有源码或未解析的祖先，没有新的 resolve 就无法安全检查。
            // 只给这一个被接受的引用加限定，可保留继承来的名字并省掉 UI 工作。
            // Source-only/unresolved ancestors cannot be safely inspected without a new resolve.
            // Qualifying only this accepted reference preserves inherited names and avoids UI work.
            if (resolved == null) return true;
            if (!visited.add(resolved)) continue;
            if (idx.has(resolved + "$" + simple)) return true;
            ClassSignatures.ClassInfo info = idx.type(resolved);
            if (info == null) return true;
            if (info.superName != null) parents.add(info.superName);
            if (info.interfaces != null) for (String parent : info.interfaces)
                if (parent != null) parents.add(parent);
        }
        return false;
    }

    private static String typeReferenceName(TypeReference type) {
        StringBuilder name = new StringBuilder();
        for (char[] part : type.getTypeName()) {
            if (name.length() > 0) name.append('.');
            name.append(part);
        }
        return name.toString();
    }

    private static boolean insertionTypeVisible(ClasspathTypeIndex idx,
            ProjectClasspath.WorkingCopyTypes copies, String fqn, String fromPackage) {
        if (copies != null) {
            Boolean visible = copies.types.get(fqn);
            if (visible != null) return visible.booleanValue()
                    || TypeNames.packageOf(fqn).equals(fromPackage);
            if (copies.replacedTypes.contains(fqn)) return false;
        }
        if (idx == null) return false;
        if (idx.isSourceType(fqn)) return idx.isSourceTypeVisible(fqn, fromPackage);
        ClassSignatures.ClassInfo info = idx.type(TypeNames.fqnType(idx, fqn));
        return info != null && ((info.modifiers & ClassFileConstants.AccPublic) != 0
                || TypeNames.packageOf(fqn).equals(fromPackage));
    }

    /**
     * 类/方法/构造器可能遮蔽某个类时，保守地给它加限定。
     * Conservatively qualify a selected class when a class/method/constructor can shadow it.
     */
    private static boolean hasDeclaredTypeParameter(CompilationUnitDeclaration unit, final String name) {
        if (unit == null) return false;
        final boolean[] found = { false };
        unit.traverse(new ASTVisitor() {
            @Override public boolean visit(org.eclipse.jdt.internal.compiler.ast.TypeParameter parameter,
                    BlockScope scope) {
                found[0] |= name.equals(new String(parameter.name));
                return false;
            }
            @Override public boolean visit(org.eclipse.jdt.internal.compiler.ast.TypeParameter parameter,
                    org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
                found[0] |= name.equals(new String(parameter.name));
                return false;
            }
        }, unit.scope);
        return found[0];
    }

    private static void collectSourceTypeNames(TypeDeclaration[] types, String pkg,
            java.util.List<String> out) {
        if (types == null) return;
        for (TypeDeclaration td : types) {
            if (td == null || td.name == null) continue;
            String fqn = (pkg.length() > 0 ? pkg + "." : "") + new String(td.name);
            out.add(fqn);
            collectNestedTypeNames(td, fqn, out);
        }
    }

    private static void collectNestedTypeNames(TypeDeclaration td, String prefix,
            java.util.List<String> out) {
        if (td.memberTypes == null) return;
        for (TypeDeclaration mt : td.memberTypes) {
            if (mt == null || mt.name == null) continue;
            String fqn = prefix + "$" + new String(mt.name);
            out.add(fqn);
            out.add(fqn.replace('$', '.'));
            collectNestedTypeNames(mt, fqn, out);
        }
    }

    /**
     * 接收者解析结果：类型绑定 + 是否为类型名（静态上下文）。
     * Receiver resolution result: the type binding plus whether it is a type name (static context).
     */
    private static final class ReceiverInfo {
        final TypeBinding type;
        final boolean typeContext;
        ReceiverInfo(TypeBinding type, boolean typeContext) {
            this.type = type;
            this.typeContext = typeContext;
        }
    }

    private static final int MASK_INSTANCE = 1;
    private static final int MASK_STATIC = 2;

    /**
     * 接收者链的一段：名字 + 下标层数（a[0][1] → depth=2）。
     * One segment of a receiver chain: the name and its index depth (a[0][1] gives depth 2).
     */
    private static final class Seg {
        final String name;
        int depth;
        Seg(String name) { this.name = name; }
    }

    /**
     * 成员补全（绑定路径）：解析点号前接收者链的真实类型，再按类型种类取成员。
     * 链的首段 = 局部变量/参数 → 所在类字段 → 作用域类型名；后续段经 FieldBinding 逐段解析；
     * 任一段解析不到即无候选（不做“取最后一段猜”这类捷径）。
     * Member completion on the binding path: resolve the real type of the receiver chain before the
     * dot, then take members by kind of type.
     * The first segment comes from a local or parameter, then a field of the containing type, then a
     * type name in scope; later segments go through FieldBinding one by one, and any segment that
     * does not resolve yields no candidates, with no shortcut that guesses from the last segment.
     */
    private static void boundMembers(String source, int dotPos, String prefix,
            CompilationUnitDeclaration unit, List<LocalInfo> locals, TypeDeclaration curTd,
            List<Entry> out, boolean cs, TypeBinding expected, EcjQualifierFinder.Result qualifier) {
        if (dotPos < 0) return;
        if (qualifier != null && qualifier.packageName != null) {
            addPackageTypes(qualifier.packageName, prefix, cs, out);
            return;
        }
        ReceiverInfo ri = resolveReceiverChain(source, dotPos, unit, qualifier, locals, curTd);
        boolean sourceReceiver = ri != null && ri.type != null
                && ri.type.erasure() instanceof SourceTypeBinding;
        // 工作副本的源码绑定优先于过期的编译产物。
        // Working-copy source bindings take precedence over stale compiled project output.
        if (!sourceReceiver && currentEngineIndex() != null
                && engineMembers(source, dotPos, prefix, unit, locals, curTd, out, cs,
                        expected, qualifier)) {
            return;
        }
        if (ri == null || ri.type == null || !ri.type.isValidBinding()) return;
        LinkedSet seen = new LinkedSet();
        ReferenceBinding enclosing = (curTd != null && curTd.binding instanceof ReferenceBinding)
                ? (ReferenceBinding) curTd.binding : null;
        if (ri.typeContext) {
            // 类型名接收者：只取静态成员。
            // A type-name receiver takes static members only.
            ReferenceBinding rb = toReference(ri.type);
            if (rb != null) {
                addBoundMembers(rb, MASK_STATIC, prefix, seen, out, cs, enclosing,
                        expected, unit);
            }
            return;
        }
        if (ri.type instanceof ArrayBinding) {
            // 数组：length 加父类（Object）的成员。
            // An array: length plus the members of its superclass, Object.
            addBoundArrayMembers((ArrayBinding) ri.type,
                    unit.scope != null ? unit.scope.environment : null,
                    prefix, seen, out, cs, enclosing, expected, unit);
            return;
        }
        ReferenceBinding rb = toReference(ri.type);
        if (rb != null) {
            // 值接收者：实例成员加静态成员（Java 允许实例访问静态成员）。
            // A value receiver: instance and static members, since Java allows instance access to statics.
            addBoundMembers(rb, MASK_INSTANCE | MASK_STATIC, prefix, seen, out, cs, enclosing,
                    expected, unit);
        }
    }

    /**
     * 表面值链解析失败时，用精确的类名重取静态成员。
     * Recover static members from an exact class name when the apparent value chain fails.
     */
    private static void addShadowedStaticMembers(Repair repair, int dot, String prefix, boolean cs,
            EcjQualifierFinder.Result qualifier, String[] roots, String filePath,
            ProjectSourceModel.Snapshot snapshot, Cancel cancel, List<Entry> out) {
        if (cancel.isCancelled()) return;
        String qualified = new String(CharOperation.concatWith(qualifier.shadowedTypeName, '.'));
        ReferenceBinding type = resolveTypeName(qualifier.shadowedScope, qualified);
        if (type == null || !qualified.equals(typeIdentity(type.erasure()))) return;
        int start = qualifier.shadowedStart;
        if (start < 0 || start >= dot) return;

        // 在一次性的编译器输入里强制做类型查找，以载入源码成员。
        // 编辑器里的文本与它正常的 Java 绑定保持不动。
        // Force a type lookup in a disposable compiler input to load source members.
        // The text in the editor and its normal Java bindings are left alone.
        String cast = "((" + qualified + ") null)";
        String probe = repair.text.substring(0, start) + cast + repair.text.substring(dot);
        int probeDot = start + cast.length();
        int probeCursor = repair.cursor + probeDot - dot;
        EcjResolveCore.Result resolved = EcjResolveCore.resolve(probe, roots, filePath, snapshot, cancel);
        if (cancel.isCancelled() || resolved == null || resolved.unit == null) return;
        EcjQualifierFinder.Result checked = EcjQualifierFinder.find(resolved.unit, probe, probeDot);
        if (checked == null || !qualified.equals(typeIdentity(checked.type.erasure()))) return;
        ReferenceBinding target = toReference(checked.type);
        if (target == null) return;
        TypeDeclaration owner = lexicalScope(resolved.unit, probeCursor).owner();
        addBoundMembers(target, MASK_STATIC, prefix, new LinkedSet(), out, cs,
                owner == null ? null : owner.binding, EcjExpectedType.find(resolved.unit, probeCursor), resolved.unit);
        out.removeIf(entry -> entry.methodBinding != null && entry.methodBinding.declaringClass.isInterface()
                && !target.erasure().equals(entry.methodBinding.declaringClass.erasure()));
    }

    /**
     * 解析点号前的接收者链，得到类型绑定；解析不了返回 null（不猜）。
     * Resolves the receiver chain before the dot to a type binding, returning null rather than
     * guessing.
     */
    private static ReceiverInfo resolveReceiverChain(String source, int dotPos,
            CompilationUnitDeclaration unit, EcjQualifierFinder.Result q,
            List<LocalInfo> locals, TypeDeclaration curTd) {
        // 首选：在已解析的 AST 中按源码区间定位接收者表达式（方法链/字面量/下标/括号等统一处理）。
        // First choice: locate the receiver expression in the resolved AST by source range, which
        // covers method chains, literals, indexes and parentheses alike.
        if (q != null && q.type != null) {
            return new ReceiverInfo(q.type, q.typeContext);
        }
        // 次选：AST 中没有该节点（语法残缺）时，按文本链加绑定逐段解析。
        // Second choice: with no such node in the AST (incomplete syntax), resolve segment by segment
        // from the text chain and the bindings.
        String chain = qualifierChain(source, dotPos);
        if (chain == null || chain.length() == 0) return null;
        List<Seg> segs = splitChain(chain);
        if (segs.isEmpty()) return null;
        Scope accessScope = curTd != null && curTd.scope != null ? curTd.scope : unit.scope;
        TypeBinding cur = null;
        boolean typeCtx = false;
        for (int s = 0; s < segs.size(); s++) {
            Seg seg = segs.get(s);
            if (s == 0) {
                if ("this".equals(seg.name) || "super".equals(seg.name)) {
                    if (curTd == null || !(curTd.binding instanceof ReferenceBinding)) return null;
                    cur = (ReferenceBinding) curTd.binding;
                    if("super".equals(seg.name))cur=((ReferenceBinding)cur).superclass();
                    if(cur==null)return null;
                    typeCtx = false;
                } else {
                    LocalInfo li = null;
                    for (int i = locals.size() - 1; i >= 0; i--) {
                        if (locals.get(i).name.equals(seg.name)) { li = locals.get(i); break; }
                    }
                    if (li != null) {
                        // 有名字但无绑定：不猜。
                        // A name without a binding is never a guess.
                        if (li.binding == null) return null;
                        cur = li.binding;
                        typeCtx = false;
                    } else {
                        FieldBinding fb = findFieldOfEnclosing(curTd, seg.name);
                        if (fb != null) {
                            cur = fb.type;
                            typeCtx = false;
                        } else {
                            ReferenceBinding trb = resolveTypeName(accessScope, seg.name);
                            // 带限定的类型接收者（pkg.Helper./Outer.Nested.）是类型前缀，
                            // 而不是包字段链。上方的局部变量与字段仍优先于同名类型。
                            // A qualified type receiver (pkg.Helper./Outer.Nested.) is a
                            // type prefix, rather than a chain of package fields. Locals
                            // and fields above retain precedence over a type with that name.
                            int typeEnd = s;
                            if (trb == null) {
                                StringBuilder typeName = new StringBuilder(seg.name);
                                for (int next = s + 1; next < segs.size(); next++) {
                                    if (segs.get(next - 1).depth != 0) break;
                                    typeName.append('.').append(segs.get(next).name);
                                    ReferenceBinding qualified = resolveTypeName(
                                            accessScope, typeName.toString());
                                    if (qualified != null) {
                                        trb = qualified;
                                        typeEnd = next;
                                    }
                                }
                            }
                            if (trb == null) return null;
                            cur = trb;
                            typeCtx = true;
                            s = typeEnd;
                            seg = segs.get(s);
                        }
                    }
                }
            } else {
                ReferenceBinding rb = toReference(cur);
                if (rb == null) return null;
                FieldBinding fb = null;
                try {
                    fb = rb.getField(seg.name.toCharArray(), true);
                } catch (Throwable ignore) { }
                if (fb != null) {
                    cur = fb.type;
                    typeCtx = false;
                } else if (typeCtx) {
                    ReferenceBinding nested = rb.getMemberType(seg.name.toCharArray());
                    if (nested == null || !nested.isValidBinding()
                            || !nested.canBeSeenBy(accessScope)) return null;
                    cur = nested;
                } else {
                    return null;
                }
            }
            // 下标逐层剥维。
            // Strip one dimension per index level.
            for (int k = 0; k < seg.depth; k++) {
                if (!(cur instanceof ArrayBinding)) return null;
                ArrayBinding ab = (ArrayBinding) cur;
                if (ab.dimensions > 1 && unit.scope != null && unit.scope.environment != null) {
                    cur = unit.scope.environment.createArrayType(
                            ab.leafComponentType, ab.dimensions - 1);
                } else {
                    cur = ab.leafComponentType;
                }
            }
        }
        return new ReceiverInfo(cur, typeCtx);
    }

    /**
     * 取点号前的限定链文本（标识符/点/方括号/圆括号及其内容）；遇其它字符截断。
     * 括号按栈配对（区分 () 与 []），最外层成对括号会被剥掉（(j). → j）。
     * Reads the qualifier chain text before the dot (identifiers, dots, brackets, parentheses and
     * their contents), stopping at any other character.
     * Brackets pair through a stack that distinguishes () from [], and one enclosing pair of
     * parentheses is removed ((j). becomes j).
     */
    private static int qualifierChainStart(String source, int dotPos) {
        int i = dotPos - 1;
        java.util.ArrayDeque<Character> openers = new java.util.ArrayDeque<Character>();
        while (i >= 0) {
            char c = source.charAt(i);
            // 空白与注释对链是透明的（j . 与 j /*c*/ . 都应解析到 j）。
            // Whitespace and comments are transparent to the chain (both j . and j /*c*/ . reach j).
            if (Character.isWhitespace(c)) { i--; continue; }
            if (c == '/' && i - 1 >= 0 && source.charAt(i - 1) == '*') {
                int open = -1;
                for (int k = i - 2; k >= 1; k--) {
                    if (source.charAt(k) == '*' && source.charAt(k - 1) == '/') { open = k - 1; break; }
                }
                if (open < 0) break;
                i = open - 1;
                continue;
            }
            if (!openers.isEmpty()) {
                // 反向扫：遇到闭括号压栈（记录“正在括号里”），遇到与栈顶配对的开括号才出栈。
                // 栈因此始终与文本里的外层括号对齐。
                // Scans backwards: a closing bracket is pushed, recording that the scan is inside
                // brackets, and only an opening bracket matching the stack top pops it.
                // The stack therefore stays aligned with the enclosing brackets in the text.
                char want = openers.peek().charValue();
                char open = (want == ']') ? '[' : '(';
                if (c == open) { openers.pop(); i--; continue; }
                if (c == ')' || c == ']') { openers.push(Character.valueOf(c)); i--; continue; }
                // 括号不配对：视为边界，交给调用方回退。
                // Unpaired bracket: treat it as a boundary and let the caller fall back.
                if (c == '(' || c == '[') break;
                i--;
                continue;
            }
            if (c == ']') { openers.push(Character.valueOf(']')); i--; continue; }
            if (c == ')') { openers.push(Character.valueOf(')')); i--; continue; }
            if (Character.isJavaIdentifierPart(c) || c == '.') { i--; continue; }
            break;
        }
        return i + 1;
    }

    private static String qualifierChain(String source, int dotPos) {
        String chain = compactChain(source.substring(qualifierChainStart(source, dotPos), dotPos));
        // 剥掉最外层成对括号。
        // Remove one enclosing pair of parentheses.
        while (chain.length() >= 2 && chain.charAt(0) == '(' && chain.charAt(chain.length() - 1) == ')') {
            int d = 0;
            boolean wraps = true;
            for (int k = 0; k < chain.length(); k++) {
                char c = chain.charAt(k);
                if (c == '(') d++;
                else if (c == ')') { d--; if (d == 0 && k != chain.length() - 1) { wraps = false; break; } }
            }
            if (!wraps) break;
            chain = chain.substring(1, chain.length() - 1).trim();
        }
        return chain;
    }

    /**
     * 顶层杂散代码中和：大括号深度 0 处的非声明行（如类外的 int x = 1;）在 ECJ 单遍恢复下
     * 会破坏整个编译单元的绑定，这里把它们等长注释掉（偏移不变，光标映射无需调整）。
     * Neutralizes stray top-level code: a non-declaration line at brace depth 0, such as an int x = 1;
     * outside any class, breaks the bindings of the whole compilation unit under ECJ's single-pass
     * recovery, so these lines are commented out at equal length, keeping offsets and the caret
     * mapping unchanged.
     */
    private static String neutralizeTopLevel(String s, List<int[]> typeHeaders) {
        int n = s.length();
        char[] out = s.toCharArray();
        int depth = 0;
        int i = 0;
        int lineStart = 0;
        int lineStartDepth = 0;
        boolean blockComment = false;
        while (i <= n) {
            if (i == n || s.charAt(i) == '\n') {
                if (lineStartDepth == 0 && !intersectsTypeHeader(typeHeaders, lineStart, i)) {
                    String line = s.substring(lineStart, i);
                    if (isStrayTopLevel(line)) {
                        int c = firstContentIndex(line);
                        if (c >= 0) {
                            out[lineStart + c] = '/';
                            if (c + 1 < line.length()) out[lineStart + c + 1] = '/';
                        }
                    }
                }
                lineStart = i + 1;
                lineStartDepth = depth;
                i++;
                continue;
            }
            char c = s.charAt(i);
            if (blockComment) {
                if (c == '*' && i + 1 < n && s.charAt(i + 1) == '/') {
                    blockComment = false;
                    i += 2;
                    continue;
                }
                i++;
                continue;
            }
            if (c == '"' || c == '\'') { i = skipQuotedLocal(s, i); continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                blockComment = true;
                i += 2;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') { if (depth > 0) depth--; }
            i++;
        }
        return new String(out);
    }

    private static boolean isStrayTopLevel(String line) {
        String t = line.trim();
        if (t.length() == 0) return false;
        if (t.startsWith("//") || t.startsWith("/*") || t.startsWith("*")) return false;
        if (t.startsWith("package") || t.startsWith("import")) return false;
        if (t.startsWith("public") || t.startsWith("protected") || t.startsWith("private")
                || t.startsWith("class") || t.startsWith("interface") || t.startsWith("enum")
                || t.startsWith("record") || t.startsWith("@") || t.startsWith("module")
                || t.startsWith("abstract") || t.startsWith("final") || t.startsWith("static")
                || t.startsWith("strictfp") || t.startsWith("sealed")
                || t.startsWith("non-sealed")) {
            return false;
        }
        return true;
    }

    private static int firstContentIndex(String line) {
        for (int k = 0; k < line.length(); k++) {
            if (!Character.isWhitespace(line.charAt(k))) return k;
        }
        return -1;
    }

    private static int skipQuotedLocal(String s, int i) {
        char q = s.charAt(i);
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char c = s.charAt(j);
            if (c == '\\') { j += 2; continue; }
            if (c == q) return j + 1;
            j++;
        }
        return n;
    }

    /**
     * 解析修复结果：修复源 + 光标在修复源中的位置 + 光标前的累计插入量。
     * The repair result: the repaired source, the caret position inside it, and the cumulative
     * insertion amount before the caret.
     */
    private static final class Repair {
        final String text;
        final int cursor;
        final int deltaBeforeCursor;
        Repair(String text, int cursor, int deltaBeforeCursor) {
            this.text = text;
            this.cursor = cursor;
            this.deltaBeforeCursor = deltaBeforeCursor;
        }
    }

    /**
     * 声明边界由 ECJ 决定；合法的限定类型可以跨换行继续。
     * ECJ owns declaration boundaries; a legal qualified type may continue after a newline.
     */
    private static List<int[]> typeHeadersForRepair(final String source, int cursor) {
        boolean trailingDot = false;
        for (int start = 0; start < source.length();) {
            int end = source.indexOf('\n', start);
            if (end < 0) end = source.length();
            int effectiveEnd = effectiveLineEnd(source, start, end);
            if ((cursor < start || cursor > end) && effectiveEnd > start
                    && source.charAt(effectiveEnd - 1) == '.') {
                trailingDot = true;
                break;
            }
            start = end + 1;
        }
        if (!trailingDot) return null;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source);
        if (unit == null || unit.types == null) return null;
        final List<int[]> headers = new ArrayList<int[]>();
        unit.traverse(new ASTVisitor() {
            private boolean type(TypeDeclaration type) {
                int start = type.declarationSourceStart, end = type.bodyStart;
                if (start >= 0 && start < end && end <= source.length()
                        && source.charAt(end - 1) == '{') headers.add(new int[] { start, end });
                return true;
            }
            @Override public boolean visit(TypeDeclaration type, CompilationUnitScope scope) {
                return type(type);
            }
            @Override public boolean visit(TypeDeclaration type, ClassScope scope) {
                return type(type);
            }
            @Override public boolean visit(TypeDeclaration type, BlockScope scope) {
                return type(type);
            }
        }, (CompilationUnitScope) null);
        return headers;
    }

    private static boolean intersectsTypeHeader(List<int[]> headers, int start, int end) {
        if (headers != null) for (int[] header : headers)
            if (start < header[1] && header[0] < end) return true;
        return false;
    }

    /**
     * 为解析准备修复源（真实文本不变，只作用于解析输入）：
     * 1) 每行若以悬空 '.' 结尾（忽略行尾空白/注释），补 dummy 标识符 + ';' 收尾——否则 ECJ 的
     * 单遍恢复会把后续语句一起吞掉（光标之前的残缺语句同样会破坏整段解析）；
     * 2) 光标所在行在光标处补 dummy 标识符（IDEA dummy identifier），行尾仅剩空白/注释
     * 时补 ';' 收尾，并压掉接收者与点号之间的空白/注释。
     * Prepares the repair source for parsing; the real text is unchanged and only the parse input is
     * affected.
     * 1) A line ending in a dangling '.' gets a dummy identifier plus a trailing ';', with trailing
     * whitespace and comments ignored, because otherwise ECJ's single-pass recovery swallows the
     * following statements, and an incomplete statement before the caret breaks the parse just as well.
     * 2) The caret line gets a dummy identifier (IDEA's dummy identifier) at the caret, with ';' when
     * only whitespace or comments follow on that line, and the whitespace and comments between the
     * receiver and the dot are collapsed.
     */
    private static Repair repairForResolve(String source, int cursor) {
        List<int[]> typeHeaders = typeHeadersForRepair(source, cursor);
        return repairForResolve(neutralizeTopLevel(source, typeHeaders), cursor, true, typeHeaders);
    }

    private static Repair repairForResolve(String source, int cursor, boolean repairOtherLines) {
        return repairForResolve(source, cursor, repairOtherLines, null);
    }

    private static Repair repairForResolve(String source, int cursor, boolean repairOtherLines,
            List<int[]> typeHeaders) {
        StringBuilder sb = new StringBuilder(source.length() + 32);
        int i = 0;
        int deltaBefore = 0;
        int repairedCursor = -1;
        boolean cursorDone = false;
        while (i <= source.length()) {
            int lineEnd = source.indexOf('\n', i);
            boolean last = (lineEnd < 0);
            if (last) lineEnd = source.length();
            boolean cursorInLine = (cursor >= i && cursor <= lineEnd);
            if (cursorInLine) {
                String dummy = cursor < source.length() && Character.isJavaIdentifierPart(source.charAt(cursor))
                        ? "" : DUMMY_IDENT;
                int prefixStart = cursor;
                while (prefixStart > i && Character.isJavaIdentifierPart(source.charAt(prefixStart - 1)))
                    prefixStart--;
                boolean memberAccess = prefixStart > i && source.charAt(prefixStart - 1) == '.';
                boolean expressionStatement = memberAccess || JavaCompletionContext.atLexical(source, cursor).place
                        == JavaCompletionContext.Place.STATEMENT;
                boolean blankTail = restOfLineBlankOrComment(source, cursor);
                char following = followingCharacter(source, cursor);
                String tail = "";
                if (dummy.length() > 0) {
                    // 裸名字或字段访问不是 Java 语句。在 lambda 里，它的语法恢复
                    // 可能让整个方法体无法绑定（尤其是构造器实参或字段初始化处）。
                    // 补一个合成调用可让 AST 与局部类型保持可用。
                    // A bare name/field access is not a Java statement. Inside a lambda
                    // its syntax recovery can prevent the entire body from binding
                    // (especially a constructor argument or a field initializer).
                    // A synthetic invocation keeps the AST and local types usable.
                    if (expressionStatement && (blankTail || following == '}')) tail = "();";
                    else if (expressionStatement && following == ';') tail = "()";
                    else if (blankTail) tail = ";";
                }
                boolean memberCtx = cursor > i && source.charAt(cursor - 1) == '.';
                int recvEnd = memberCtx
                        ? EcjQualifierFinder.receiverEnd(source, cursor - 1) : -1;
                if (memberCtx && recvEnd >= i && recvEnd < cursor - 1) {
                    sb.append(source, i, recvEnd + 1).append('.').append(dummy).append(tail);
                } else {
                    sb.append(source, i, cursor).append(dummy).append(tail);
                }
                repairedCursor = sb.length() - tail.length() - dummy.length();
                deltaBefore = repairedCursor - cursor;
                cursorDone = true;
                sb.append(source, cursor, lineEnd);
                i = lineEnd;
            } else {
                int effEnd = effectiveLineEnd(source, i, lineEnd);
                if (repairOtherLines && effEnd > i && source.charAt(effEnd - 1) == '.'
                        && !intersectsTypeHeader(typeHeaders, effEnd - 1, effEnd)) {
                    // 非光标行的悬空点号：整行等长中和为 ";   "（空语句）。
                    // 补 dummy 标识符之类的合成语句仍会诱发 ECJ 恢复连带破坏后续行，故直接中和。
                    // A dangling dot on a line without the caret: neutralize the line at equal length as
                    // ";   ", an empty statement.
                    // A synthetic statement such as an appended dummy identifier still provokes ECJ
                    // recovery into damaging the following lines, so the line is neutralized instead.
                    int fc = i;
                    while (fc < lineEnd && Character.isWhitespace(source.charAt(fc))) fc++;
                    sb.append(source, i, fc).append(';');
                    for (int k = fc + 1; k < lineEnd; k++) sb.append(' ');
                } else {
                    sb.append(source, i, lineEnd);
                }
                i = lineEnd;
            }
            if (i < source.length()) {
                sb.append('\n');
                i++;
            } else {
                break;
            }
        }
        return new Repair(sb.toString(), repairedCursor, deltaBefore);
    }

    /**
     * 行内最后一个有效字符之后的位置（忽略行尾空白、行注释与块注释）。
     * The position after the last effective character of a line, ignoring trailing whitespace, line
     * comments and block comments.
     */
    private static int effectiveLineEnd(String s, int start, int end) {
        int e = end;
        int lc = s.indexOf("//", start);
        if (lc >= 0 && lc < e) e = lc;
        while (e > start) {
            char c = s.charAt(e - 1);
            if (Character.isWhitespace(c)) { e--; continue; }
            if (c == '/' && e - 2 >= start && s.charAt(e - 2) == '*') {
                int open = s.lastIndexOf("/*", e - 2);
                if (open < start) break;
                e = open;
                continue;
            }
            break;
        }
        return e;
    }

    /**
     * 光标后到行尾是否只剩空白或注释（用于判断可否补分号收尾）。
     * Whether only whitespace or comments remain from the caret to the end of the line, which decides
     * whether a closing ';' can be appended.
     */
    private static boolean restOfLineBlankOrComment(String s, int from) {
        int i = from;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\n') return true;
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') return true;
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int close = s.indexOf("*/", i + 2);
                if (close < 0) return true;
                i = close + 2;
                continue;
            }
            return false;
        }
        return true;
    }

    private static char followingCharacter(String source, int from) {
        int i = from;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int close = source.indexOf("*/", i + 2);
                if (close < 0) return 0;
                i = close + 2;
                continue;
            }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                int newline = source.indexOf('\n', i + 2);
                if (newline < 0) return 0;
                i = newline + 1;
                continue;
            }
            return c;
        }
        return 0;
    }

    /**
     * 去掉链文本里的空白与注释（扫描时已跳过，但截取区间内仍可能残留）。
     * Removes whitespace and comments from the chain text; the scan skips them already, but they can
     * remain inside the extracted range.
     */
    private static String compactChain(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int close = s.indexOf("*/", i + 2);
                i = (close < 0) ? s.length() : close + 2;
                continue;
            }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                int nl = s.indexOf('\n', i);
                i = (nl < 0) ? s.length() : nl + 1;
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    /**
     * "a.b[0].c" 切成段列表；含非法字符返回空表。
     * Splits "a.b[0].c" into a list of segments, returning an empty list on an illegal character.
     */
    private static List<Seg> splitChain(String chain) {
        List<Seg> out = new ArrayList<Seg>();
        int i = 0;
        int n = chain.length();
        while (i < n) {
            int s = i;
            while (i < n && Character.isJavaIdentifierPart(chain.charAt(i))) i++;
            if (i == s) return new ArrayList<Seg>();
            Seg seg = new Seg(chain.substring(s, i));
            while (i < n && chain.charAt(i) == '[') {
                int d = 0;
                boolean closed = false;
                while (i < n) {
                    char c = chain.charAt(i);
                    if (c == '[') { d++; i++; }
                    else if (c == ']') { d--; i++; if (d == 0) { closed = true; break; } }
                    else i++;
                }
                if (!closed) return new ArrayList<Seg>();
                seg.depth++;
            }
            out.add(seg);
            if (i < n) {
                if (chain.charAt(i) != '.') return new ArrayList<Seg>();
                i++;
            }
        }
        return out;
    }

    private static FieldBinding findFieldOfEnclosing(TypeDeclaration curTd, String name) {
        if (curTd == null || curTd.fields == null) return null;
        for (FieldDeclaration fd : curTd.fields) {
            if (fd == null || fd.name == null) continue;
            if (new String(fd.name).equals(name) && fd.binding != null) return fd.binding;
        }
        return null;
    }

    /**
     * 在编译单元作用域内按名称解析类型（imports + 隐式 java.lang + 同包）。
     * Resolves a type name within the compilation unit scope, using imports, the implicit java.lang
     * and the same package.
     */
    private static ReferenceBinding resolveTypeName(Scope scope, String name) {
        if (scope == null || name == null || name.length() == 0) return null;
        // Compiler.compile 完成时会重置它的 LookupEnvironment。此时 askForType
        // 会加载第二个只部分初始化的源码绑定：方法可能存在，而 availableFields()
        // 为空。改为通过原始作用域解析，复用 import 与当前文件的类型绑定。
        // Compiler.compile resets its LookupEnvironment on completion. askForType
        // would then load a second, only partially initialized source binding: its
        // methods may exist while availableFields() is empty. Resolve through the
        // original scope instead, reusing imports and current-file type bindings.
        String[] parts = name.split("\\.");
        char[][] tokens = new char[parts.length][];
        for (int i = 0; i < parts.length; i++) tokens[i] = parts[i].toCharArray();
        TypeBinding type = tokens.length == 1 ? scope.getType(tokens[0])
                : scope.getType(tokens, tokens.length);
        if (!(type instanceof ReferenceBinding) || !type.isValidBinding()) return null;
        ReferenceBinding result = (ReferenceBinding) type;
        return result.canBeSeenBy(scope) ? result : null;
    }

    /**
     * 数组类型的成员：父类（Object）的方法加数组的 length 字段（ECJ 中数组的 superclass 不惰性
     * 计算，故经环境取 Object 绑定）。
     * Members of an array type: the superclass (Object) methods plus the array's length field; ECJ
     * does not compute an array superclass lazily, so the Object binding is taken from the environment.
     */
    private static void addBoundArrayMembers(ArrayBinding ab,
            org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment env,
            String prefix, LinkedSet seen, List<Entry> out, boolean cs,
            ReferenceBinding enclosing, TypeBinding expected,
            CompilationUnitDeclaration unit) {
        if (env != null) {
            try {
                ReferenceBinding obj = env.askForType(new char[][] {
                        "java".toCharArray(), "lang".toCharArray(),
                        "Object".toCharArray() }, null);
                if (obj != null) {
                    int first=out.size();
                    addBoundMembers(obj, MASK_INSTANCE, prefix, seen, out, cs, enclosing,
                            expected, unit);
                    for(int i=first;i<out.size();i++)out.set(i,out.get(i).withDirectMember("clone".equals(out.get(i).text)));
                    // 数组的 clone 是 public(JLS 10.7)，ECJ 的绑定仍带 Object 的 protected 修饰，
                    // 故此处显式取数组 clone 绑定加入(返回类型即数组自身)。
                    // The array clone is public(JLS 10.7) while ECJ's binding still carries Object's
                    // protected modifier, so the array clone binding is added explicitly here, with the
                    // array itself as its return type.
                    MethodBinding objClone = null;
                    MethodBinding[] oms = obj.availableMethods();
                    if (oms != null) {
                        for (MethodBinding om : oms) {
                            if (om != null && "clone".equals(new String(om.selector))) {
                                objClone = om;
                                break;
                            }
                        }
                    }
                    if (objClone != null) {
                        MethodBinding cm = ab.getCloneMethod(objClone);
                        if (cm != null && match("clone", prefix, cs)
                                && seen.add("clone|" + paramsKey(cm.parameters))) {
                            out.add(new Entry("clone", K_MEMBER, readable(cm.returnType),
                                    paramsDisplay(cm.parameters, cm.isVarargs()), CompletionRank.P_MEMBER,
                                    "Object", false).withRelevance(facts(expected, ab,
                                            1, false, "array|clone", typeIdentity(ab))).withDirectMember(true)
                                                .withPresentationTypes(presentationType(ab),""));
                        }
                    }
                }
            } catch (Throwable ignore) { }
        }
        FieldBinding len = ab.ArrayLength;
        if (len != null) {
            String name = new String(len.name);
            if (match(name, prefix, cs) && seen.add(name + "|F")) {
                out.add(new Entry(name, K_MEMBER, readable(len.type), null,
                        CompletionRank.P_MEMBER, "array", false).withRelevance(
                            facts(expected, len.type, 1, false, "array|length", typeIdentity(ab))).withDirectMember(true)
                                .withPresentationTypes(presentationType(len.type),null));
            }
        }
    }

    /**
     * 收集类型可见成员（声明 + 继承链 + 接口，对齐 IDEA 的 PsiClass 超类型遍历）；
     * mask 控制实例/静态，enclosing 用于 protected 可见性。
     * ECJ 的 methods()/fields() 只含本类声明，availableMethods()/availableFields() 对
     * 源码类型同样只含本类声明，因此继承链必须自己走。
     * Collects the visible members of a type (declarations, inheritance chain and interfaces, matching
     * IDEA's PsiClass supertype walk); mask selects instance and static members, and enclosing decides
     * protected visibility.
     * ECJ's methods()/fields() hold declarations of this class only, and availableMethods()/
     * availableFields() do the same for source types, so the inheritance chain is walked here.
     */
    private static void addBoundMembers(ReferenceBinding rb, int mask,
            String prefix, LinkedSet seen, List<Entry> out, boolean cs,
            ReferenceBinding enclosing, TypeBinding expected, CompilationUnitDeclaration unit) {
        addBoundMembers(rb, mask, prefix, seen, out, cs, enclosing, expected, unit, false);
    }

    private static void addBoundMembers(ReferenceBinding rb, int mask,
            String prefix, LinkedSet seen, List<Entry> out, boolean cs,
            ReferenceBinding enclosing, TypeBinding expected, CompilationUnitDeclaration unit,
            boolean strictBindings) {
        if (rb == null) return;
        java.util.ArrayDeque<ReferenceBinding> queue = new java.util.ArrayDeque<ReferenceBinding>();
        java.util.ArrayDeque<Integer> distances = new java.util.ArrayDeque<Integer>();
        Map<String, Integer> minimum = new HashMap<String, Integer>();
        Map<String, ReferenceBinding> interfaces = new java.util.LinkedHashMap<String, ReferenceBinding>();
        List<ReferenceBinding> classes = new ArrayList<ReferenceBinding>();
        queue.add(rb);
        distances.add(0);
        while (!queue.isEmpty()) {
            ReferenceBinding type = queue.remove();
            int depth = distances.remove();
            String identity = typeIdentity(type);
            if (depth > 64 || minimum.containsKey(identity)) continue;
            minimum.put(identity, depth);
            if (type.isInterface()) interfaces.put(identity, type);
            else classes.add(type);
            ReferenceBinding parent = type.superclass();
            if (parent != null) { queue.add(parent); distances.add(depth + 1); }
            ReferenceBinding[] supers = type.superInterfaces();
            if (supers != null) for (ReferenceBinding itf : supers) {
                if (itf != null) { queue.add(itf); distances.add(depth + 1); }
            }
        }
        // JLS 规定类的实现优先于接口声明，即使离接收者更远。
        // 距离是排序事实，不是解析规则。
        // JLS class implementations win over interface declarations, even if farther
        // from the receiver. Distance is a ranking fact, not a resolution rule.
        if (!rb.isInterface()) for (ReferenceBinding type : classes) {
            collectDeclaredMembers(type, rb, mask, prefix, seen, out, cs, enclosing,
                    expected, unit, minimum.get(typeIdentity(type)), strictBindings);
        }
        // 更具体的接口优先于它们的祖先，与 implements 子句里的顺序无关。
        // 拓扑顺序避免了偏序比较器。
        // More specific interfaces win over their ancestors regardless of the order
        // in an implements clause. Topological order avoids a partial-order comparator.
        Map<String, Integer> incoming = new HashMap<String, Integer>();
        for (String name : interfaces.keySet()) incoming.put(name, 0);
        for (ReferenceBinding type : interfaces.values()) {
            ReferenceBinding[] supers = type.superInterfaces();
            if (supers != null) for (ReferenceBinding itf : supers) {
                String name = typeIdentity(itf);
                if (incoming.containsKey(name)) incoming.put(name, incoming.get(name) + 1);
            }
        }
        java.util.ArrayDeque<String> ready = new java.util.ArrayDeque<String>();
        for (String name : interfaces.keySet()) if (incoming.get(name) == 0) ready.add(name);
        HashSet<String> collected = new HashSet<String>();
        while (!ready.isEmpty()) {
            String name = ready.remove();
            if (!collected.add(name)) continue;
            ReferenceBinding type = interfaces.get(name);
            collectDeclaredMembers(type, rb, mask, prefix, seen, out, cs, enclosing,
                    expected, unit, minimum.get(name), strictBindings);
            ReferenceBinding[] supers = type.superInterfaces();
            if (supers != null) for (ReferenceBinding itf : supers) {
                String parent = typeIdentity(itf);
                Integer count = incoming.get(parent);
                if (count != null) {
                    incoming.put(parent, count - 1);
                    if (count == 1) ready.add(parent);
                }
            }
        }
        // 畸形或成环的编辑器源码仍必须交出可恢复的成员。
        // Malformed/cyclic editor source must still yield its recoverable members.
        for (String name : interfaces.keySet()) if (collected.add(name)) {
            collectDeclaredMembers(interfaces.get(name), rb, mask, prefix, seen, out, cs,
                    enclosing, expected, unit, minimum.get(name), strictBindings);
        }
        if (rb.isInterface()) for (ReferenceBinding type : classes) {
            collectDeclaredMembers(type, rb, mask, prefix, seen, out, cs, enclosing,
                    expected, unit, minimum.get(typeIdentity(type)), strictBindings);
        }
    }

    /**
     * 收集单个类型自身声明的成员。
     * Collects the members a single type declares itself.
     */
    private static void collectDeclaredMembers(ReferenceBinding rb, ReferenceBinding receiver,
            int mask, String prefix, LinkedSet seen, List<Entry> out, boolean cs,
            ReferenceBinding enclosing, TypeBinding expected,
            CompilationUnitDeclaration unit, int depth, boolean strictBindings) {
        MethodBinding[] ms = rb.availableMethods();
        if (ms != null) {
            for (MethodBinding m : ms) {
                if (m == null || m.isConstructor() || m.isSynthetic()) continue;
                if (strictBindings && !inlineMethodValid(m)) continue;
                if (m.isStatic()) {
                    if ((mask & MASK_STATIC) == 0) continue;
                } else {
                    if ((mask & MASK_INSTANCE) == 0) continue;
                }
                if (!visible(m.isPublic(), m.isProtected(), m.isPrivate(), m.isStatic(),
                        m.declaringClass, receiver, enclosing)) {
                    continue;
                }
                String name = new String(m.selector);
                if (!match(name, prefix, cs)) continue;
                String key = name + "|" + paramsKey(m.parameters);
                if (!seen.add(key)) continue;
                out.add(new Entry(name, K_MEMBER, readable(m.returnType),
                        paramsDisplay(m.parameters, m.isVarargs()), CompletionRank.P_MEMBER - depth,
                        readable(m.declaringClass), m.isStatic(), m).withRelevance(
                            facts(expected, m.returnType, depth + 1, m.isDeprecated(),
                                typeIdentity(m.declaringClass) + "|" + paramsKey(m.parameters),
                                typeIdentity(receiver), name)).withDirectMember(depth==0&&!"java.lang.Object".equals(typeIdentity(receiver.erasure())))
                                    .withPresentationTypes(presentationType(m.returnType),presentationParams(m.parameters,m.isVarargs())));
            }
        }
        FieldBinding[] fs = rb.availableFields();
        if (fs != null) {
            for (FieldBinding f : fs) {
                if (f == null || f.isSynthetic()) continue;
                if (strictBindings && (!f.isValidBinding() || !inlineTypeValid(f.type))) continue;
                if (f.isStatic()) {
                    if ((mask & MASK_STATIC) == 0) continue;
                } else {
                    if ((mask & MASK_INSTANCE) == 0) continue;
                }
                if (!visible(f.isPublic(), f.isProtected(), f.isPrivate(), f.isStatic(),
                        f.declaringClass, receiver, enclosing)) {
                    continue;
                }
                String name = new String(f.name);
                if (!match(name, prefix, cs)) continue;
                // 词法上的局部变量或参数会遮蔽这个字段。
                // A lexical local/parameter shadows this field.
                if (seen.contains(name)) continue;
                if (!seen.add(name + "|F")) continue;
                out.add(new Entry(name, K_MEMBER, readable(f.type), null,
                        CompletionRank.P_MEMBER - depth, readable(f.declaringClass), f.isStatic(), null)
                            .withRelevance(facts(expected, f.type, depth + 1, f.isDeprecated(),
                                typeIdentity(f.declaringClass) + "|F", typeIdentity(receiver))).withDirectMember(depth==0&&!"java.lang.Object".equals(typeIdentity(receiver.erasure())))
                                    .withPresentationTypes(presentationType(f.type),null));
            }
        }
    }

    private static String typeIdentity(TypeBinding binding) {
        return binding == null ? "" : new String(binding.readableName());
    }

    private static CompletionRank.Relevance facts(TypeBinding expected, TypeBinding actual,
            int proximity, boolean deprecated, String identity, String receiver) {
        return facts(expected, actual, proximity, deprecated, identity, receiver, null);
    }

    private static CompletionRank.Relevance facts(TypeBinding expected, TypeBinding actual,
            int proximity, boolean deprecated, String identity, String receiver, String name) {
        int match = EcjExpectedType.assignable(expected, actual)
                ? (typeIdentity(expected).equals(typeIdentity(actual)) ? 2 : 1) : 0;
        return new CompletionRank.Relevance(match, expected != null, proximity,
                deprecated, identity != null && identity.startsWith("java.lang.Object|")
                    && technicalObjectMember("java.lang.Object", name),
                identity, (receiver == null ? "" : receiver) + "|expected=" + typeIdentity(expected), 0, 0);
    }

    private static boolean technicalObjectMember(String owner, String name) {
        return "java.lang.Object".equals(owner) && name != null
                && ("getClass".equals(name) || "finalize".equals(name)
                    || "registerNatives".equals(name) || name.startsWith("wait")
                    || name.startsWith("notify"));
    }

    private static int typeProximity(String fqn, TypeNames.Context ctx, int priority) {
        if (fqn != null && ctx != null) {
            if (ctx.singleImports != null && ctx.singleImports.contains(fqn)) return 1;
            if (TypeNames.packageOf(fqn).equals(ctx.packageName)) return 2;
            if (fqn.startsWith("java.lang.")) return 3;
            if (ctx.onDemandPackages != null && ctx.onDemandPackages.contains(TypeNames.packageOf(fqn))) return 3;
        }
        return priority == CompletionRank.P_PROJECT_TYPE ? 4 : 5;
    }

    /**
     * 可见性（JLS 6.6.2，以访问类的 enclosing 判定，不看接收者所在包）：
     * public → 可见；private → 相同外层类型可见；同包 → package-private 与 protected 可见；
     * 跨包 protected → 访问类是声明类的子类；实例成员还要求接收者为访问类或其子类。
     * Visibility (JLS 6.6.2), decided by the enclosing type of the accessing class rather than the
     * receiver's package: public is visible; private only within the same enclosing type; in the same
     * package both package-private and protected are visible; a protected member from another package
     * needs the accessing class to be a subclass of the declaring class, and an instance member also
     * needs the receiver to be the accessing class or a subclass of it.
     */
    private static boolean visible(boolean pub, boolean prot, boolean priv, boolean stat,
            ReferenceBinding declared, ReferenceBinding receiver, ReferenceBinding enclosing) {
        if (pub) return true;
        if (declared == null) return false;
        if (declared == enclosing) return true;
        if (priv) {
            return enclosing != null && declared.outermostEnclosingType()
                    == enclosing.outermostEnclosingType();
        }
        PackageBinding dp = declared.getPackage();
        PackageBinding ep = (enclosing != null) ? enclosing.getPackage() : null;
        if (dp != null && ep != null && dp == ep) return true;
        if (prot && enclosing != null && isSubclassOf(enclosing, declared)) {
            if (stat) return true;
            if (receiver == enclosing) return true;
            if (receiver != null && isSubclassOf(receiver, enclosing)) return true;
        }
        return false;
    }

    private static boolean isSubclassOf(ReferenceBinding type, ReferenceBinding ancestor) {
        ReferenceBinding t = type;
        for (int guard = 0; t != null && guard < 64; guard++) {
            if (t == ancestor) return true;
            t = t.superclass();
        }
        return false;
    }

    /**
     * TypeBinding -> ReferenceBinding（用于取成员）。
     * 注意判定顺序：TypeVariableBinding/ParameterizedTypeBinding 都是 ReferenceBinding
     * 的子类，必须先处理，否则类型变量会返回自身（成员为空）而不是其上界。
     * TypeBinding to ReferenceBinding, for member lookup.
     * Mind the order of the checks: TypeVariableBinding/ParameterizedTypeBinding are themselves
     * ReferenceBinding subclasses and must be handled first, or a type variable returns itself with no
     * members instead of its upper bound.
     */
    private static ReferenceBinding toReference(TypeBinding t) {
        if (t == null) return null;
        // 类型变量取上界（否则成员为空）；参数化类型保留自身（成员签名带实参替换）。
        // A type variable maps to its upper bound, otherwise it has no members, while a parameterized
        // type stays itself so member signatures carry the type arguments.
        if (t instanceof TypeVariableBinding) {
            TypeVariableBinding tv = (TypeVariableBinding) t;
            ReferenceBinding ub = toReference(tv.upperBound());
            return (ub != null) ? ub : toReference(tv.erasure());
        }
        if (t instanceof ArrayBinding) {
            return toReference(t.leafComponentType());
        }
        if (t instanceof ReferenceBinding) return (ReferenceBinding) t;
        return null;
    }

    /**
     * 类型的可读名（去掉 java.lang/java.util 前缀，保留泛型实参）。
     * The readable name of a type, with the java.lang/java.util prefix removed and type arguments kept.
     */
    private static String readable(TypeBinding t) {
        if (t == null) return "";
        return new String(t.readableName())
                .replace("java.lang.", "").replace("java.util.", "");
    }

    static String presentationType(TypeBinding type) {
        return type==null?"":new String(type.readableName());
    }

    private static String presentationParams(TypeBinding[] params,boolean varargs) {
        StringBuilder out=new StringBuilder();
        if(params!=null)for(int i=0;i<params.length;i++){
            if(i>0)out.append(", ");String type=presentationType(params[i]);
            if(varargs&&i==params.length-1&&type.endsWith("[]"))type=type.substring(0,type.length()-2)+"...";
            out.append(type);
        }
        return out.toString();
    }

    private static String paramsKey(TypeBinding[] ps) {
        StringBuilder sb = new StringBuilder();
        if (ps != null) {
            for (TypeBinding p : ps) {
                if (sb.length() > 0) sb.append(',');
                sb.append(p == null ? "?" : new String(p.readableName()));
            }
        }
        return sb.toString();
    }

    private static String paramsDisplay(TypeBinding[] ps) { return paramsDisplay(ps, false); }

    private static String paramsDisplay(TypeBinding[] ps, boolean varargs) {
        StringBuilder sb = new StringBuilder();
        if (ps != null) {
            for (TypeBinding p : ps) {
                if (sb.length() > 0) sb.append(", ");
                String value = readable(p);
                if (varargs && ps != null && p == ps[ps.length - 1] && value.endsWith("[]")) value = value.substring(0, value.length() - 2) + "...";
                sb.append(value);
            }
        }
        return sb.toString();
    }

    private static void collectBoundTypes(TypeDeclaration[] tds,
            Map<String, TypeDeclaration> out) {
        if (tds == null) return;
        for (TypeDeclaration td : tds) {
            if (td == null || td.name == null) continue;
            out.put(new String(td.name), td);
            collectBoundTypes(td.memberTypes, out);
        }
    }

    /**
     * 作用域局部变量收集：绑定可用时携带绑定（真实类型）。
     * Collects the locals in scope, carrying their bindings (the real type) when available.
     */
    /**
     * 收集“包含光标”的 lambda 形参（对齐 IDEA：形参类型来自目标函数式接口）。
     * ECJ 对通配符形参会退化成 raw（如 forEach 的 Consumer&lt;? super T&gt;），此时用
     * 外层调用的声明类实参把泛型接口补回参数化形态后再取 SAM 形参类型。
     * Collects the lambda parameters whose body contains the caret, matching IDEA: the parameter types
     * come from the target functional interface.
     * ECJ degrades a wildcard parameter to raw (Consumer&lt;? super T&gt; in forEach), so the generic
     * interface is restored to its parameterized form from the enclosing call's declared type
     * arguments before the SAM parameter type is read.
     */
    private static void collectExpressionLocals(CompilationUnitDeclaration unit, String source, int cursor,
            List<LocalInfo> vars) {
        if (unit == null) return;
        try {
            final ArrayDeque<MessageSend> sends = new ArrayDeque<MessageSend>();
            unit.traverse(new ASTVisitor() {
                @Override public boolean visit(MessageSend ms, BlockScope scope) {
                    sends.push(ms);
                    return true;
                }
                @Override public void endVisit(MessageSend ms, BlockScope scope) {
                    if (!sends.isEmpty()) sends.pop();
                }
                @Override public boolean visit(LambdaExpression le, BlockScope scope) {
                    if (le == null) return true;
                    if (cursor < le.sourceStart || cursor > le.sourceEnd) return false;
                    MessageSend send = sends.peek();
                    MethodBinding enclosing = (send != null) ? send.binding : null;
                    int idx = -1;
                    if (send != null && send.arguments != null) {
                        for (int i = 0; i < send.arguments.length; i++) {
                            if (send.arguments[i] == le) { idx = i; break; }
                        }
                    }
                    TypeBinding[] derived = null;
                    try {
                        derived = EcjLambdaParams.parameterTypes(le, enclosing, idx,
                                unit.scope != null ? unit.scope.environment : null);
                    } catch (Throwable ignored) { }
                    for (int i = 0; le.arguments != null && i < le.arguments.length; i++) {
                        Argument arg = le.arguments[i];
                        if (arg == null || arg.name == null) continue;
                        TypeBinding type = (derived != null && i < derived.length && derived[i] != null)
                                ? derived[i]
                                : (arg.binding != null ? arg.binding.type : null);
                        if (type == null && arg.type != null) type = arg.type.resolvedType;
                        String pname = new String(arg.name);
                        // lambda 形参在内层作用域：遮蔽外层同名局部（遍历顺序保证内层后到）。
                        // A lambda parameter sits in an inner scope and shadows an outer local of the
                        // same name; the walk order guarantees the inner one arrives later.
                        for (java.util.Iterator<LocalInfo> it = vars.iterator(); it.hasNext(); ) {
                            if (pname.equals(it.next().name)) it.remove();
                        }
                        // 类型推导不出也要让形参可见（IDEA 同样显示形参），只是没有成员信息。
                        // The parameter stays visible even when its type cannot be inferred, as IDEA also
                        // shows it, but without member information.
                        vars.add(new LocalInfo(pname, type != null ? readable(type) : "?", type,
                                type != null ? readable(type) : "?", arg.sourceStart));
                    }
                    // lambda 可能出现在局部初始化、方法实参或字段初始化中。
                    // 方法语句遍历不会进入这些表达式，因此在这里收集所在的 lambda 体。
                    // Lambdas can occur in a local initializer, method argument or
                    // field initializer. The method statement walker does not enter
                    // those expressions, so collect the containing lambda body here.
                    walkBoundContained(le.body, cursor, source, vars);
                    return true;
                }
                @Override public boolean visit(TypeDeclaration td, BlockScope scope) {
                    if (td == null || cursor < td.declarationSourceStart
                            || cursor > td.declarationSourceEnd) return false;
                    // 匿名类与局部类是表达式的子节点，而不是 TypeDeclaration.memberTypes，
                    // 在未完成的成员访问丢失绑定时有同样的局部变量兜底。
                    // Anonymous/local classes are expression children, rather than
                    // TypeDeclaration.memberTypes, and have the same missing-local
                    // fallback when the unfinished member access loses its binding.
                    if (unit.scope == null) collectTypeLocals(new TypeDeclaration[] { td }, source, cursor, vars);
                    else collectBoundLocals(new TypeDeclaration[] { td }, source, cursor, vars);
                    return true;
                }
            }, unit.scope);
        } catch (Throwable ignore) { }
    }

    private static void collectBoundLocals(TypeDeclaration[] tds, String source,
            int cursor, List<LocalInfo> vars) {
        if (tds == null) return;
        for (TypeDeclaration td : tds) {
            if (td == null) continue;
            if (td.methods != null) {
                for (AbstractMethodDeclaration m : td.methods) {
                    if (m == null) continue;
                    if (!(cursor >= m.declarationSourceStart
                            && cursor <= m.declarationSourceEnd)) continue;
                    if (m.arguments != null) {
                        for (Argument a : m.arguments) {
                            if (a != null && a.name != null && a.sourceStart < cursor) {
                                vars.add(new LocalInfo(new String(a.name),
                                        simpleTypeName(a.type, source),
                                        a.binding != null ? a.binding.type : null, declaredTypeText(a.type), a.sourceStart));
                            }
                        }
                    }
                    if (m.statements != null) {
                        for (Statement st : m.statements) {
                            walkBoundStatement(st, source, cursor, vars);
                        }
                    }
                }
            }
            if (td.fields != null) for (FieldDeclaration field : td.fields)
                if (field instanceof Initializer)
                    walkBoundContained(((Initializer) field).block, cursor, source, vars);
            collectBoundLocals(td.memberTypes, source, cursor, vars);
        }
    }

    private static void walkBoundStatement(Statement st, String source, int cursor,
            List<LocalInfo> vars) {
        if (st == null) return;
        if (st instanceof LocalDeclaration) {
            AbstractVariableDeclaration d = (AbstractVariableDeclaration) st;
            if (d.name != null && d.sourceStart < cursor) {
                LocalDeclaration ld = (LocalDeclaration) d;
                vars.add(new LocalInfo(new String(d.name), simpleTypeName(d.type, source),
                        ld.binding != null ? ld.binding.type : null, declaredTypeText(d.type), d.sourceStart));
            }
            return;
        }
        if (cursor < st.sourceStart || cursor > st.sourceEnd) return;
        if (st instanceof Block) {
            if (cursor < st.sourceStart || cursor > st.sourceEnd) return;
            Statement[] ss = ((Block) st).statements;
            if (ss != null) for (Statement c : ss) walkBoundStatement(c, source, cursor, vars);
        } else if (st instanceof IfStatement) {
            IfStatement f = (IfStatement) st;
            walkBoundContained(f.thenStatement, cursor, source, vars);
            walkBoundContained(f.elseStatement, cursor, source, vars);
        } else if (st instanceof ForStatement) {
            ForStatement f = (ForStatement) st;
            if (f.initializations != null) {
                for (Statement c : f.initializations) walkBoundStatement(c, source, cursor, vars);
            }
            walkBoundContained(f.action, cursor, source, vars);
        } else if (st instanceof ForeachStatement) {
            ForeachStatement f = (ForeachStatement) st;
            walkBoundStatement(f.elementVariable, source, cursor, vars);
            walkBoundContained(f.action, cursor, source, vars);
        } else if (st instanceof WhileStatement) {
            walkBoundContained(((WhileStatement) st).action, cursor, source, vars);
        } else if (st instanceof DoStatement) {
            walkBoundContained(((DoStatement) st).action, cursor, source, vars);
        } else if (st instanceof SwitchStatement) {
            Statement[] ss = ((SwitchStatement) st).statements;
            if (ss != null) for (Statement c : ss) walkBoundStatement(c, source, cursor, vars);
        } else if (st instanceof TryStatement) {
            TryStatement t = (TryStatement) st;
            if (t.tryBlock != null && cursor <= t.tryBlock.sourceEnd && t.resources != null)
                for (Statement c : t.resources) walkBoundStatement(c, source, cursor, vars);
            walkBoundContained(t.tryBlock, cursor, source, vars);
            if (t.catchBlocks != null) for (int i = 0; i < t.catchBlocks.length; i++) {
                Block b = t.catchBlocks[i];
                if (b == null || cursor < b.sourceStart || cursor > b.sourceEnd) continue;
                if (t.catchArguments != null && i < t.catchArguments.length)
                    walkBoundStatement(t.catchArguments[i], source, cursor, vars);
                walkBoundContained(b, cursor, source, vars);
            }
            walkBoundContained(t.finallyBlock, cursor, source, vars);
        } else if (st instanceof SynchronizedStatement) {
            walkBoundContained(((SynchronizedStatement) st).block, cursor, source, vars);
        } else if (st instanceof LabeledStatement) {
            walkBoundContained(((LabeledStatement) st).statement, cursor, source, vars);
        }
    }

    private static void walkBoundContained(Statement child, int cursor, String source,
            List<LocalInfo> vars) {
        if (child == null) return;
        if (child.sourceStart <= cursor && cursor <= child.sourceEnd) {
            walkBoundStatement(child, source, cursor, vars);
        }
    }

}
