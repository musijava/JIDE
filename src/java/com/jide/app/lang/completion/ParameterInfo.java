package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.RuleHighlighter;
import com.jide.app.lang.ecj.EcjCompletionCore;

public final class ParameterInfo {

    private ParameterInfo() { }

    public static final class Context {
        public final int openParen;     // '(' 的绝对偏移 / Absolute offset of '('.
        public final String methodName; // 方法名 / Method name.
        // 接收者文本(如 "map"/"System.out"); 隐式 this 时为 null
        // Receiver text (e.g. "map"/"System.out"); null for an implicit this.
        public final String qualifier;
        // 方法名前的 '.' 偏移; 无接收者为 -1
        // Offset of the '.' before the method name; -1 when there is no receiver.
        public final int dotBefore;
        // 正在输入的实参下标(0 基)
        // Zero-based index of the argument being typed.
        public final int argIndex;
        // 当前调用已写出的实参数量(逗号 + 1；空表为 0)
        // Number of arguments written in the current call (commas + 1; 0 for an empty list).
        public final int argCount;
        public final boolean completed; // 已找到匹配的顶层右括号 / Matching top-level closing paren found.
        /**
         * true = 构造器调用(`new Foo(`), 此时 methodName 是类型名
         * True for a constructor call (`new Foo(`); methodName is then the type name.
         */
        public final boolean constructor;
        /** 光标前正在编辑的实参文本 / Text of the currently edited argument before the caret. */
        public final String argumentText;

        Context(int openParen, String methodName, String qualifier, int dotBefore, int argIndex) {
            this(openParen, methodName, qualifier, dotBefore, argIndex, false);
        }

        Context(int openParen, String methodName, String qualifier, int dotBefore, int argIndex,
                boolean constructor) {
            this(openParen, methodName, qualifier, dotBefore, argIndex, argIndex + 1, false, constructor, null);
        }

        Context(int openParen, String methodName, String qualifier, int dotBefore, int argIndex,
                int argCount, boolean completed, boolean constructor) {
            this(openParen, methodName, qualifier, dotBefore, argIndex, argCount, completed,
                    constructor, null);
        }

        Context(int openParen, String methodName, String qualifier, int dotBefore, int argIndex,
                int argCount, boolean completed, boolean constructor, String argumentText) {
            this.openParen = openParen;
            this.methodName = methodName;
            this.qualifier = qualifier;
            this.dotBefore = dotBefore;
            this.argIndex = argIndex;
            this.argCount = Math.max(0, argCount);
            this.completed = completed;
            this.constructor = constructor;
            this.argumentText = argumentText == null ? "" : argumentText.trim();
        }
    }

    /**
     * 不构建文档快照就排除确定的语句或块边界。
     * 歧义的词法状态、超长行和未闭合圆括号都交给完整分析。
     * Rejects definite statement or block boundaries without building the document snapshot.
     * Ambiguous lexical state, long lines, and open parentheses go to the full analysis.
     */
    public static boolean mayHaveContext(List<? extends CharSequence> lines, byte[] lexicalStates,
            int line, int column) {
        if (line < 0 || line >= lines.size() || line >= lexicalStates.length) return true;
        int remaining = 512;
        int depth = 0;
        for (int row = line; row >= 0; row--) {
            CharSequence text = lines.get(row);
            int end = row == line ? column : text.length();
            if (end < 0 || end > text.length() || end >= remaining
                    || lexicalStates[row] != RuleHighlighter.STATE_NORMAL) return true;
            remaining -= end + 1;
            // 引号与注释定界符可能隐藏边界。这些情况仍由完整词法分析负责,
            // 包括在本行收尾的多行注释。
            // Quotes and comment delimiters may hide boundaries. Keep the complete lexer
            // responsible for those cases, including a multiline comment closing on this line.
            for (int i = 0; i < end; i++) {
                char c = text.charAt(i);
                if (c == '"' || c == '\'' || c == '\\') return true;
                if (c == '/' && ((i > 0 && text.charAt(i - 1) == '*')
                        || (i + 1 < text.length()
                            && (text.charAt(i + 1) == '/' || text.charAt(i + 1) == '*')))) return true;
            }
            for (int i = end - 1; i >= 0; i--) {
                char c = text.charAt(i);
                if (c == ')' || c == ']' || c == '}') depth++;
                else if (c == '(' || c == '[' || c == '{') {
                    if (depth == 0) return c == '(';
                    depth--;
                } else if (depth == 0 && (c == ';' || c == '=' && standaloneEquals(text, i))) return false;
            }
        }
        return false;
    }

    private static boolean standaloneEquals(CharSequence line, int index) {
        return (index == 0 || "!<>=+-*/%&|^".indexOf(line.charAt(index - 1)) < 0)
                && (index + 1 == line.length() || line.charAt(index + 1) != '=');
    }

    /**
     * 光标处是否位于某次调用的实参表内; 不在则返回 null(不猜)。
     * `new Foo(` 也支持: 此时 `constructor = true`、`methodName` 是类型名(构造器参数提示走类型)。
     * Whether the caret sits inside an invocation's argument list; null when it does not (no guessing).
     * `new Foo(` is supported too: `constructor = true`, `methodName` is the type name and
     * constructor parameter hints follow the type.
     */
    public static Context contextAt(String source, int caret) {
        if (source == null || caret < 0 || caret > source.length()) return null;
        List<JavaLexer.Token> toks = new ArrayList<JavaLexer.Token>();
        JavaLexer.TokenCursor tokens = new JavaLexer.TokenCursor(source, 0, true);
        while (!Thread.currentThread().isInterrupted()) {
            JavaLexer.Token token = tokens.nextBefore(caret);
            if (token.kind == JavaLexer.T_EOF || token.end > caret) break;
            if (token.kind != JavaLexer.T_COMMENT) toks.add(token);
        }
        if (Thread.currentThread().isInterrupted()) return null;
        int depth = 0;
        for (int i = toks.size() - 1; i >= 0; i--) {
            String s = text(source, toks.get(i));
            // 闭括号一律加深: 反向扫时它表示"从这里往左可能跨过一层括号"(含 `}`: 数组初始化/块)
            // Every closing bracket deepens the count: scanning backwards it marks a bracket level
            // that may be crossed to the left (including `}` for array initializers and blocks).
            if (")".equals(s) || "]".equals(s) || "}".equals(s)) { depth++; continue; }
            if ("[".equals(s) || "{".equals(s)) {
                // arr[|] / 块起始: 不是调用实参
                // arr[|] or a block start: not an invocation argument.
                if (depth == 0) return null;
                depth--;
                continue;
            }
            if ("(".equals(s)) {
                if (depth > 0) { depth--; continue; }
                return contextAtParen(source, toks, i, caret);
            }
            if (";".equals(s) || "=".equals(s)) {
                // 语句边界: 不在调用实参里
                // Statement boundary: not inside an invocation argument.
                if (depth == 0) return null;
            }
        }
        return null;
    }

    private static Context contextAtParen(String source, List<JavaLexer.Token> toks, int openIdx,
            int caret) {
        // `(` 前面可能是类型实参表的收尾(`new ArrayList<>(`、`new HashMap<String, List<Integer>>(`、
        // `this.<String>foo(`) —— 必须先跳过整对 `<...>`, 否则名字位置读到的是 `>` 而整条判定作废。
        // The `(` may follow the end of a type-argument list (`new ArrayList<>(`,
        // `new HashMap<String, List<Integer>>(`, `this.<String>foo(`), so the whole `<...>` pair
        // must be skipped first; otherwise the name position holds `>` and the whole check fails.
        int nameIdx = skipBackTypeArgs(source, toks, openIdx);
        if (nameIdx < 0) return null;
        JavaLexer.Token nameTok = toks.get(nameIdx);
        String name = text(source, nameTok);
        boolean explicitConstructor = "this".equals(name) || "super".equals(name);
        if (nameTok.kind != JavaLexer.T_IDENT && !explicitConstructor) return null;
        String qualifier = null;
        int dotBefore = -1;
        // 名字 token 的下标(限定名时会被往前推)
        // Index of the name token; moves back for qualified names.
        int chainStart = nameIdx;
        // 名字前面也可能有显式类型实参(`java.util.Collections.<String>sort(`): 同样先跳过
        // Explicit type arguments may precede the name as well
        // (`java.util.Collections.<String>sort(`): skip them too.
        int before = skipBackTypeArgs(source, toks, nameIdx);
        if (before >= 0 && ".".equals(text(source, toks.get(before)))) {
            int dotIdx = before;
            dotBefore = toks.get(dotIdx).start;
            StringBuilder q = new StringBuilder();
            for (int i = dotIdx - 1; i >= 0; i--) {
                String s = text(source, toks.get(i));
                if (toks.get(i).kind == JavaLexer.T_IDENT || ")".equals(s) || "]".equals(s)
                        || "this".equals(s) || "super".equals(s)) {
                    q.insert(0, s);
                    chainStart = i;
                    if (i >= 1 && ".".equals(text(source, toks.get(i - 1)))) {
                        q.insert(0, '.');
                        i--;                      // 连同点一起吃掉 / Consume the dot as well.
                        chainStart = i;
                        continue;
                    }
                }
                break;
            }
            if (q.length() > 0) qualifier = q.toString();
        }
        // `new Foo(` / `new a.b.Foo(`: 看整条链前面是不是 new -> 按构造器处理
        // (只回看两个 token 会在限定名处看到 `.`, 构造器提示永远不触发)
        // `new Foo(` / `new a.b.Foo(`: check whether the whole chain is preceded by `new` and treat
        // it as a constructor. A lookback of two tokens sees `.` for qualified names and never
        // triggers constructor hints, so the whole chain is scanned.
        boolean constructor = chainStart >= 1
                && "new".equals(text(source, toks.get(chainStart - 1)));
        // 注解也使用“名字 + 圆括号”，但其参数不是方法调用的参数。
        // An annotation also uses "name + parentheses", but its parameters are not invocation arguments.
        if (chainStart >= 1 && "@".equals(text(source, toks.get(chainStart - 1)))) return null;
        if (!constructor && !explicitConstructor && isDeclaration(source, toks, nameIdx)) return null;
        int argIndex = 0;
        int argStart = toks.get(openIdx).end;
        int d = 0;
        for (int i = openIdx + 1; i < toks.size(); i++) {
            JavaLexer.Token token = toks.get(i);
            String s = text(source, token);
            if ("(".equals(s) || "[".equals(s) || "{".equals(s)) d++;
            else if (")".equals(s) || "]".equals(s)) d--;
            else if ("}".equals(s)) { if (d == 0) return null; d--; }
            else if (",".equals(s) && d == 0) { argIndex++; argStart = token.end; }
            else if (d == 0 && ";".equals(s)) return null;
        }
        int[] stats = invocationStats(source, toks.get(openIdx).end);
        if (stats == null) return null;
        return new Context(toks.get(openIdx).start, name, qualifier, dotBefore, argIndex,
                stats[0], stats[1] != 0, constructor, source.substring(argStart, caret));
    }

    /**
     * 统计完整调用中的顶层实参数量, 光标靠前时也照此统计。
     * Counts top-level arguments in the complete invocation, even when caret is early.
     */
    private static int[] invocationStats(String source, int start) {
        JavaLexer.TokenCursor tokens = new JavaLexer.TokenCursor(source, start, true);
        int depth = 0, commas = 0; boolean content = false;
        while (!Thread.currentThread().isInterrupted()) {
            JavaLexer.Token token = tokens.next();
            if (token.kind == JavaLexer.T_EOF) return new int[] { (content || commas > 0) ? commas + 1 : 0, 0 };
            String t = text(source, token);
            if (depth == 0 && (";".equals(t) || "}".equals(t)))
                return new int[] { (content || commas > 0) ? commas + 1 : 0, 0 };
            if ("(".equals(t) || "[".equals(t) || "{".equals(t)) { depth++; content = true; }
            else if (")".equals(t)) {
                if (depth == 0) return new int[] { (content || commas > 0) ? commas + 1 : 0, 1 };
                depth--;
            } else if ("]".equals(t) || "}".equals(t)) { if (depth > 0) depth--; }
            else if (",".equals(t) && depth == 0) { commas++; content = true; }
            else if (depth == 0) content = true;
        }
        return null;
    }

    /**
     * 回看时跳过紧跟在前面的类型实参表(`<...>`, 以 `>` / `>>` / `>>>` 收尾), 返回该实参表之前那个 token
     * 的下标; 若前面不是类型实参表, 就返回紧邻的前一个 token 下标。配对不上(残缺输入)返回 -1,
     * 调用方据此放弃判定(不猜)。
     * Skips a type-argument list (`<...>`, closed by `>` / `>>` / `>>>`) that sits directly before
     * the looked-up token and returns the index of the token preceding that list; when there is no
     * such list, returns the immediately preceding token index. Unpaired (incomplete) input
     * returns -1, and the caller then gives up the decision (no guessing).
     *
     * 用途有两处: `(` 之前(`new ArrayList<>(`、`new HashMap<String, List<Integer>>(`)与
     * 名字之前(`java.util.Collections.<String>sort(`)。
     * Two call sites: before `(` (`new ArrayList<>(`, `new HashMap<String, List<Integer>>(`)
     * and before a name (`java.util.Collections.<String>sort(`).
     */
    private static int skipBackTypeArgs(String source, List<JavaLexer.Token> toks, int openIdx) {
        int i = openIdx - 1;
        if (i < 0) return -1;
        String s = text(source, toks.get(i));
        if (angleClosers(s) == 0) return i;
        int depth = angleClosers(s);
        i--;
        while (i >= 0 && depth > 0) {
            String t = text(source, toks.get(i));
            if (angleClosers(t) > 0) depth += angleClosers(t);
            else if ("<".equals(t)) depth--;
            i--;
        }
        return (depth == 0) ? i : -1;
    }

    /**
     * 从语句/成员边界解析声明头，不能只凭参数表后的 { / throws 来猜：编辑中的声明
     * 常常尚未闭合，而合法调用后也可能跟随匿名类或 lambda 的代码块。
     * Parses the declaration head from a statement/member boundary instead of guessing from the
     * `{` / `throws` after the parameter list: a declaration being edited is often not closed yet,
     * and a legal call may also be followed by the code block of an anonymous class or lambda.
     */
    private static boolean isDeclaration(String source, List<JavaLexer.Token> toks, int nameIdx) {
        int start = headStart(source, toks, nameIdx);
        HeadReader head = new HeadReader(source, toks, start, nameIdx);
        if (!head.modifiers()) return false;
        int afterHeadModifiers = head.pos;
        // record 的组件表也不是调用参数表；record 是上下文关键字，lexer 将其保留为标识符。
        // A record component list is not an invocation parameter list either; `record` is a
        // contextual keyword and the lexer keeps it as an identifier.
        if (head.take("record") && head.pos == nameIdx) return true;
        head.pos = afterHeadModifiers;
        if (head.at("<") && !head.typeArguments()) return false;
        int afterModifiers = head.pos;
        if (head.type() && head.pos == nameIdx) return true;
        // 无返回类型只能是当前类型体中的同名构造器；函数体里的同名调用仍然保留。
        // Without a return type the only match is a same-name constructor in the current type body;
        // a same-name call inside a function body is still kept.
        return afterModifiers == nameIdx
                && text(source, toks.get(nameIdx)).equals(enclosingTypeBody(source, toks, nameIdx));
    }

    /**
     * 前一个语句/成员边界；注解的参数及数组内容不会割断声明头。
     * The previous statement/member boundary; annotation arguments and array contents do not cut
     * the declaration head.
     */
    private static int headStart(String source, List<JavaLexer.Token> toks, int before) {
        int parens = 0, brackets = 0;
        for (int i = before - 1; i >= 0; i--) {
            String s = text(source, toks.get(i));
            if (")".equals(s)) parens++;
            else if ("(".equals(s)) {
                if (parens == 0) return i + 1;
                parens--;
            } else if ("]".equals(s)) brackets++;
            else if ("[".equals(s)) {
                if (brackets == 0) return i + 1;
                brackets--;
            } else if (parens == 0 && brackets == 0
                    && (";".equals(s) || "{".equals(s) || "}".equals(s))) return i + 1;
        }
        return 0;
    }

    /**
     * 只考察最内层未闭合代码块，防止把方法体中的 T(...) 当成外层 T 的构造器声明。
     * Only the innermost unclosed block is examined, so a T(...) inside a method body is not taken
     * as a constructor declaration of an outer T.
     */
    private static String enclosingTypeBody(String source, List<JavaLexer.Token> toks, int before) {
        int braces = 0;
        for (int i = before - 1; i >= 0; i--) {
            String s = text(source, toks.get(i));
            if ("}".equals(s)) braces++;
            else if ("{".equals(s)) {
                if (braces > 0) { braces--; continue; }
                HeadReader head = new HeadReader(source, toks, headStart(source, toks, i), i);
                if (!head.modifiers()) return null;
                if (!head.take("class") && !head.take("interface")
                        && !head.take("enum") && !head.take("record")) return null;
                return head.pos < i && toks.get(head.pos).kind == JavaLexer.T_IDENT
                        ? text(source, toks.get(head.pos)) : null;
            }
        }
        return null;
    }

    private static int angleClosers(String token) {
        if (">".equals(token)) return 1;
        if (">>".equals(token)) return 2;
        if (">>>".equals(token)) return 3;
        return 0;
    }

    /**
     * 声明头的最小 token 语法：修饰符、注解、泛型类型/数组和类型参数。
     * Minimal token grammar of a declaration head: modifiers, annotations, generic types/arrays
     * and type arguments.
     */
    private static final class HeadReader {
        final String source;
        final List<JavaLexer.Token> toks;
        final int end;
        int pos;

        HeadReader(String source, List<JavaLexer.Token> toks, int start, int end) {
            this.source = source; this.toks = toks; this.pos = start; this.end = end;
        }

        String token() { return pos < end ? text(source, toks.get(pos)) : ""; }
        boolean at(String value) { return value.equals(token()); }
        boolean take(String value) { if (!at(value)) return false; pos++; return true; }
        boolean ident() {
            if (pos >= end || toks.get(pos).kind != JavaLexer.T_IDENT) return false;
            pos++; return true;
        }

        boolean modifiers() {
            while (pos < end) {
                if (at("@")) {
                    // `@interface` 属于类型声明头, 不是注解的使用。
                    // @interface belongs to a type header, not to an annotation use.
                    if (pos + 1 < end && "interface".equals(text(source, toks.get(pos + 1)))) {
                        pos++; return true;
                    }
                    if (!annotation()) return false;
                    continue;
                }
                String s = token();
                if ("public".equals(s) || "protected".equals(s) || "private".equals(s)
                        || "abstract".equals(s) || "static".equals(s) || "final".equals(s)
                        || "synchronized".equals(s) || "native".equals(s) || "strictfp".equals(s)
                        || "default".equals(s) || "sealed".equals(s)) { pos++; continue; }
                if (at("non") && pos + 2 < end && "-".equals(text(source, toks.get(pos + 1)))
                        && "sealed".equals(text(source, toks.get(pos + 2)))) { pos += 3; continue; }
                break;
            }
            return true;
        }

        boolean annotation() {
            if (!take("@") || !ident()) return false;
            while (take(".")) if (!ident()) return false;
            if (!take("(")) return true;
            int depth = 1;
            while (pos < end && depth > 0) {
                String s = token(); pos++;
                if ("(".equals(s)) depth++;
                else if (")".equals(s)) depth--;
            }
            return depth == 0;
        }

        boolean annotations() {
            while (at("@")) if (!annotation()) return false;
            return true;
        }

        boolean typeArguments() {
            if (!take("<")) return false;
            int depth = 1;
            while (pos < end && depth > 0) {
                if (at("@")) { if (!annotation()) return false; continue; }
                String s = token(); pos++;
                if ("<".equals(s)) depth++;
                else if (angleClosers(s) > 0) depth -= angleClosers(s);
                else if (";".equals(s) || "=".equals(s) || "(".equals(s)
                        || ")".equals(s) || "{".equals(s) || "}".equals(s)) return false;
            }
            return depth == 0;
        }

        boolean type() {
            if (!annotations()) return false;
            String s = token();
            // `yield f(...)` 在 switch 体中是一个表达式。
            // yield f(...) is an expression in a switch body.
            if ("yield".equals(s)) return false;
            if ("void".equals(s) || "boolean".equals(s) || "byte".equals(s) || "short".equals(s)
                    || "int".equals(s) || "long".equals(s) || "char".equals(s)
                    || "float".equals(s) || "double".equals(s)) pos++;
            else {
                if (!ident()) return false;
                if (at("<") && !typeArguments()) return false;
                while (take(".")) {
                    if (!annotations() || !ident()) return false;
                    if (at("<") && !typeArguments()) return false;
                }
            }
            while (pos < end) {
                if (!annotations()) return false;
                if (!take("[")) break;
                if (!take("]")) return false;
            }
            return true;
        }
    }

    private static String text(String src, JavaLexer.Token t) {
        if (t.start < 0 || t.end > src.length() || t.end <= t.start) return "";
        return src.substring(t.start, t.end);
    }

    /**
     * 候选方法按适用性排序: 能容纳当前实参个数的在前, 其次形参个数升序(最具体的在前)。
     * Candidates are sorted by applicability: those that can hold the current argument count come
     * first, then by ascending parameter count (most specific first).
     */
    public static List<EcjCompletionCore.Entry> sortByApplicability(List<EcjCompletionCore.Entry> in,
            int argIndex) {
        List<EcjCompletionCore.Entry> out = new ArrayList<EcjCompletionCore.Entry>();
        if (in == null) return out;
        for (EcjCompletionCore.Entry e : in) {
            if (e != null && e.text != null && e.params != null) out.add(e);
        }
        final int need = argIndex + 1;
        Collections.sort(out, new Comparator<EcjCompletionCore.Entry>() {
            @Override public int compare(EcjCompletionCore.Entry a, EcjCompletionCore.Entry b) {
                int ca = countParams(a.params), cb = countParams(b.params);
                boolean oa = ca >= need, ob = cb >= need;
                if (oa != ob) return oa ? -1 : 1;
                return Integer.compare(ca, cb);
            }
        });
        return out;
    }

    /**
     * 完整的调用只保留形参个数完全一致的候选; 未完成的调用按形参个数从少到多排列。
     * Completed calls require an exact arity; incomplete calls show arities low to high.
     */
    public static List<EcjCompletionCore.Entry> sortForContext(List<EcjCompletionCore.Entry> in,
            Context ctx) {
        List<EcjCompletionCore.Entry> all = sortByApplicability(in, ctx == null ? 0 : ctx.argIndex);
        if (ctx == null) return all;
        if (!ctx.completed) {
            Collections.sort(all, new Comparator<EcjCompletionCore.Entry>() {
                @Override public int compare(EcjCompletionCore.Entry a, EcjCompletionCore.Entry b) {
                    return Integer.compare(countParams(a.params), countParams(b.params));
                }
            });
            return all;
        }
        List<EcjCompletionCore.Entry> exact = new ArrayList<EcjCompletionCore.Entry>();
        for (EcjCompletionCore.Entry e : all) if (countParams(e.params) == ctx.argCount) exact.add(e);
        if (!exact.isEmpty()) return exact;
        Collections.sort(all, new Comparator<EcjCompletionCore.Entry>() {
            @Override public int compare(EcjCompletionCore.Entry a, EcjCompletionCore.Entry b) {
                return Integer.compare(countParams(a.params), countParams(b.params));
            }
        });
        return all;
    }

    /**
     * 形参个数(按顶层逗号切分; 空参数表为 0)。
     * Number of parameters (split on top-level commas; 0 for an empty parameter list).
     */
    public static int countParams(String params) {
        if (params == null || params.trim().length() == 0) return 0;
        List<String> parts = splitTop(params);
        return parts.size();
    }

    /**
     * 按顶层逗号切分形参(尖括号/方括号/圆括号内不切: `Map<String, Integer> m` 算一个)。
     * Splits parameters on top-level commas (no split inside angle, square or round brackets:
     * `Map<String, Integer> m` counts as one).
     */
    public static List<String> splitTop(String params) {
        List<String> out = new ArrayList<String>();
        if (params == null) return out;
        StringBuilder cur = new StringBuilder();
        int angle = 0, paren = 0, bracket = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<') angle++;
            else if (c == '>') { if (angle > 0) angle--; }
            else if (c == '(') paren++;
            else if (c == ')') { if (paren > 0) paren--; }
            else if (c == '[') bracket++;
            else if (c == ']') { if (bracket > 0) bracket--; }
            else if (c == ',' && angle == 0 && paren == 0 && bracket == 0) {
                out.add(cur.toString().trim());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        String last = cur.toString().trim();
        if (last.length() > 0 || !out.isEmpty()) out.add(last);
        return out;
    }

    /**
     * 按当前实参把参数表切成 [前缀, 当前参数, 后缀] 三段, 供显示时只给当前参数加粗/高亮。
     * 不变量: 三段拼接恒等于入参(测试锁定)。当前实参超出参数表(如变长参数多给)时中间段为空。
     * Splits the parameter list into [prefix, current parameter, suffix] for the current argument,
     * so the display bolds/highlights only the current parameter.
     * Invariant: joining the three parts always reproduces the input (locked by tests). When the
     * current argument is beyond the list (extra varargs) the middle part is empty.
     */
    public static String[] splitHighlight(String params, int argIndex) {
        String p = (params == null) ? "" : params;
        List<String> parts = splitTop(p);
        if (argIndex < 0 || argIndex >= parts.size()) return new String[] { p, "", "" };
        StringBuilder pre = new StringBuilder(), post = new StringBuilder();
        for (int i = 0; i < argIndex; i++) {
            if (pre.length() > 0) pre.append(", ");
            pre.append(parts.get(i));
        }
        if (pre.length() > 0) pre.append(", ");
        for (int i = argIndex + 1; i < parts.size(); i++) {
            post.append(", ").append(parts.get(i));
        }
        return new String[] { pre.toString(), parts.get(argIndex), post.toString() };
    }

    /** 提示框整行文本: `方法名(参数表)` / Full tooltip line: `method(params)`. */
    public static String display(String methodName, String params) {
        return (params == null || params.length() == 0) ? (methodName + "()")
                : (methodName + "(" + params + ")");
    }
}
