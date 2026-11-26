package com.jide.app.lang;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;

public final class JavaParser {

    // 语法树
    // Syntax tree.

    public static final int N_UNIT = 1;
    public static final int N_IMPORT = 2;
    public static final int N_TYPE = 3;
    public static final int N_MEMBER = 4;
    public static final int N_STATEMENT = 5;
    public static final int N_EXPRESSION = 6;
    public static final int N_BLOCK = 7;
    public static final int N_PARAM = 8;

    public static final class Node {
        public final int kind;
        public final int start;
        public int end;
        public String name;
        public final List<Node> children = new ArrayList<Node>();
        Node(int kind, int start) {
            this.kind = kind;
            this.start = start;
            this.end = start;
        }
        @Override public String toString() {
            return kindName(kind) + "[" + start + "-" + end + "]"
                    + (name == null ? "" : " '" + name + "'") + " x" + children.size();
        }
        static String kindName(int k) {
            switch (k) {
                case N_UNIT: return "Unit";
                case N_IMPORT: return "Import";
                case N_TYPE: return "Type";
                case N_MEMBER: return "Member";
                case N_STATEMENT: return "Stmt";
                case N_EXPRESSION: return "Expr";
                case N_BLOCK: return "Block";
                case N_PARAM: return "Param";
                default: return "Node" + k;
            }
        }
    }

    public static final class Diag {
        public final int start;
        public final int end;
        public final String message;
        public Diag(int start, int end, String message) {
            this.start = start;
            this.end = end;
            this.message = message;
        }
        @Override public String toString() {
            return "[" + start + "-" + end + "] " + message;
        }
    }

    public static final class Result {
        public final Node unit;
        public final List<Diag> diags;
        Result(Node unit, List<Diag> diags) {
            this.unit = unit;
            this.diags = diags;
        }

        /**
         * 两次解析的树结构是否等价(自洽性断言用)
         * Whether two parses build equivalent trees, used for self-consistency assertions.
         */
        public boolean childrenEqual(Result other) {
            return other != null && sameShape(unit, other.unit);
        }
    }

    private static boolean sameShape(Node a, Node b) {
        if (a == null || b == null) return a == b;
        if (a.kind != b.kind || a.start != b.start || a.end != b.end
                || a.children.size() != b.children.size()) {
            return false;
        }
        for (int i = 0; i < a.children.size(); i++) {
            if (!sameShape(a.children.get(i), b.children.get(i))) return false;
        }
        return true;
    }

    // token 流
    // Token stream.

    private static final int KW = 1, IDENT = 2, NUM = 3, STR = 4, CHR = 5, OP = 6, EOF = 7;

    private static final class Tok {
        final int start, end, kind;
        final String text;
        Tok(int start, int end, int kind, String text) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.text = text;
        }
        boolean is(String s) { return text.equals(s); }
        boolean isKw(String s) { return kind == KW && text.equals(s); }
        boolean isIdent() { return kind == IDENT; }
        boolean isEof() { return kind == EOF; }
        @Override public String toString() { return "'" + text + "'@" + start; }
    }

    private final String src;
    private final List<Tok> toks = new ArrayList<Tok>();
    private final List<Diag> diags = new ArrayList<Diag>();
    private int p;

    private JavaParser(String src) {
        this.src = src == null ? "" : src;
        int n = this.src.length();
        for (JavaLexer.Token t : JavaLexer.tokenize(this.src)) {
            if (t.kind == JavaLexer.T_COMMENT) continue;
            int kind;
            switch (t.kind) {
                case JavaLexer.T_KEYWORD: kind = KW; break;
                case JavaLexer.T_IDENT: kind = IDENT; break;
                case JavaLexer.T_NUMBER: kind = NUM; break;
                case JavaLexer.T_STRING: kind = STR; break;
                case JavaLexer.T_CHAR: kind = CHR; break;
                case JavaLexer.T_OP: kind = OP; break;
                default: kind = EOF; break;
            }
            String text = (t.end <= n) ? this.src.substring(t.start, t.end) : "";
            if (t.kind == JavaLexer.T_EOF) text = "<EOF>";
            toks.add(new Tok(t.start, t.end, kind, text));
        }
        if (toks.isEmpty() || !toks.get(toks.size() - 1).isEof()) {
            toks.add(new Tok(n, n, EOF, "<EOF>"));
        }
    }

    // 对外 API
    // Public API.

    /**
     * 语法诊断(供诊断管线使用, 与 SourceChecks.checkAll 组合)
     * Syntax diagnostics for the diagnostics pipeline, combined with SourceChecks.checkAll.
     */
    public static List<EcjDiagnosticsCore.Entry> problems(String source) {
        List<EcjDiagnosticsCore.Entry> out = new ArrayList<EcjDiagnosticsCore.Entry>();
        Set<String> seen = new HashSet<String>();
        for (Diag d : parse(source).diags) {
            // 容错恢复可能在同一位置重复报同一条(如形参表里遇到非法 token 后未前进);
            // ECJ 从不重复完全相同的条目, 这里按 (区间, 消息) 去重, 保证"一条错只报一次"。
            // Recovery can report the same entry twice at one position, for example after an
            // illegal token in a formal parameter list that does not advance.
            // ECJ never repeats an identical entry, so entries are deduplicated by range and
            // message: one error is reported once.
            if (!seen.add(d.start + ":" + d.end + ":" + d.message)) continue;
            out.add(new EcjDiagnosticsCore.Entry(d.start, d.end, d.message));
        }
        return out;
    }

    /**
     * 完整解析(语法树 + 诊断)
     * Full parse: syntax tree plus diagnostics.
     */
    public static Result parse(String source) {
        JavaParser ps = new JavaParser(source);
        Node unit = ps.compilationUnit();
        return new Result(unit, ps.diags);
    }

    // 基础操作
    // Basic operations.

    private Tok cur() { return toks.get(Math.min(p, toks.size() - 1)); }
    private Tok la(int k) { return toks.get(Math.min(p + k, toks.size() - 1)); }
    private boolean at(String s) { return cur().is(s); }
    private boolean atKw(String s) { return cur().kind == KW && cur().is(s); }
    private boolean atIdent() { return cur().isIdent(); }
    private boolean atEof() { return cur().isEof(); }

    private Tok next() {
        Tok t = cur();
        if (!t.isEof()) p++;
        return t;
    }

    private boolean eat(String s) {
        if (at(s)) { next(); return true; }
        return false;
    }

    /**
     * 语法位置名(用于 "insert X to complete Y" 的 Y)
     * Syntax position name, used as Y in "insert X to complete Y".
     */
    private String context = "Statement";

    /**
     * 期待一个 token。
     * - 命中: 消费, 无诊断;
     * - 未命中且该 token 属于"可补全的分隔符": 报 insert 句式, 不消费(相当于虚拟插入);
     * - 其余: 报 on token 句式并删掉当前 token(恢复), 保证一定前进。
     * Expect a token.
     * - Match: consume it, no diagnostic;
     * - Miss on a completable separator: report the insert form and do not consume, which
     *   inserts it virtually;
     * - Otherwise: report the on-token form and delete the current token for recovery, which
     *   always advances.
     */
    private boolean expect(String want, String what) {
        if (at(want)) { next(); return true; }
        if (insertable(want)) {
            // 同一构造内已报过错 -> 不再追加级联(ECJ 同样只报一次)
            // An error already reported in this construct stops the cascade; ECJ also reports once.
            if (errorInStatement) return false;
            insertDiag(want, what);
            return false;
        }
        reportUnexpected(want + " expected");
        return false;
    }

    /**
     * "补全"类诊断的定位与 ECJ 一致: 报在未被完成结构的最后一个 token上
     * Completion diagnostics anchor as ECJ does: on the last token of the unfinished structure.
     */
    private void insertDiag(String want, String what) {
        Tok prev = (p > 0) ? toks.get(p - 1) : cur();
        int s = prev.isEof() ? cur().start : prev.start;
        int e = prev.isEof() ? cur().start : prev.end;
        diags.add(new Diag(s, e, "Syntax error, insert \"" + want + "\" to complete " + what));
        errorInStatement = true;
    }

    private static boolean insertable(String want) {
        return ";".equals(want) || ")".equals(want) || "]".equals(want) || "}".equals(want)
                || ":".equals(want) || ">".equals(want) || "=".equals(want);
    }

    /**
     * "期待 X"类诊断: 锚在引入这个期待的那个 token上(ECJ 口径 —— `class {` 划 `class`、
     * `extends {` 划 `extends`、`if {` 划 `if`、`assert ;` 划 `assert`、`new ();` 划 `new`),
     * 且不消费当前 token: 等价于把缺失元素虚拟插入, 让调用方按"元素缺失"继续解析。
     * 同一位置连续第二次报错时强制前进一格, 防止死循环。
     * "X expected" diagnostics anchor on the token that introduced the expectation, as ECJ does
     * (`class {` marks `class`, `extends {` marks `extends`, `if {` marks `if`, `assert ;` marks
     * `assert`, `new ();` marks `new`), and the current token is not consumed, which inserts the
     * missing element virtually so the caller continues as if it were absent.
     * A second error at the same position forces one token of progress, preventing an endless loop.
     */
    private int lastReportPos = -1;

    /**
     * 正在解析类型形参表(类/接口/枚举/泛型方法的 `<...>`, 含其上界)。
     * 用途有二:
     * ① 缺右尖括号时的补全名不同 —— 类型形参表里是 `insert ">>" to complete ReferenceType2`,
     * 其余引用类型位置一律 `insert ">" to complete ReferenceType1`(14 个上下文一致);
     * ② `class T<X extends List<String>>` 里的 `>>` 是"实参的 > + 形参表的 >"(合法写法),
     * 不能按"多出来的 >"报错。
     * Parsing a type parameter list: the `<...>` of a class, interface, enum or generic method,
     * including its bounds. It has two uses:
     * (1) The completion name for a missing right angle bracket differs. Inside a type parameter
     * list it is `insert ">>" to complete ReferenceType2`, while every other reference type
     * position uses `insert ">" to complete ReferenceType1`, consistent across 14 contexts;
     * (2) The `>>` in `class T<X extends List<String>>` is the `>` of the argument plus the `>` of
     * the parameter list, a legal form that is not reported as an extra `>`.
     */
    private boolean inTypeParams;
    /**
     * 正在解析注解类型体: 只有那里 `default` 才是元素默认值(否则是残缺方法)
     * Parsing an annotation type body: only there does `default` start an element default;
     * elsewhere it belongs to an incomplete method.
     */
    private boolean inAnnotationType;
    /**
     * `>>` 的第二个 `>` 已被类型实参消费时, 形参表直接收尾
     * The second `>` of `>>` may already be consumed by the type arguments, so the parameter list
     * closes.
     */
    private boolean outerCloserTaken;

    private void reportUnexpected(String expectation) {
        errorInStatement = true;
        Tok t = cur();
        if (t.isEof()) {
            insertDiag(expectedCloser(), context);
            return;
        }
        Tok prev = (p > 0) ? toks.get(p - 1) : t;
        // 锚点分两种情形:
        // ① 前一个 token 是块/语句边界的分隔符(`{ } ( [ ; ,`) —— 说明这里本就该开始一个新构造,
        // 意外的是当前 token(`else`/`finally`/`case`/`->` 落在语句位置), 锚在当前 token;
        // 不能泛化成"只要前一个是运算符就锚当前": 那样 `)`/`>`/`=` 之后的位置 ECJ 仍锚在
        // 前一个 token 上。
        // ② 否则前一个 token 是标识符或构造关键字(`class`/`extends`/`if`/`assert`/`throw`/`new`…),
        // 锚在它上面(波浪线划在关键字上, 不是后面那个意外 token)。
        // Anchoring has two cases:
        // (1) The previous token is a block or statement boundary (`{ } ( [ ; ,`), so a new
        // construct starts here and the current token is the unexpected one (`else`/`finally`/
        // `case`/`->` in statement position); the anchor is the current token.
        // This does not generalize to any operator, because after `)`/`>`/`=` ECJ still anchors on
        // the previous token.
        // (2) The previous token is an identifier or construct keyword (`class`/`extends`/`if`/
        // `assert`/`throw`/`new`…), so the anchor is that token and the squiggle marks the keyword,
        // not the unexpected token after it.
        boolean freshPosition = prev.is("{") || prev.is("}") || prev.is("(") || prev.is("[")
                || prev.is(";") || prev.is(",");
        Tok anchor = freshPosition ? t : prev;
        diags.add(new Diag(anchor.start, anchor.end, "Syntax error on token \"" + anchor.text
                + "\", " + expectation + (freshPosition ? "" : " after this token")));
        if (p == lastReportPos) next();
        lastReportPos = p;
    }

    /**
     * 当前语句/成员内是否已报过错: 用于抑制"补分隔符"之类的级联诊断(ECJ 同样只报一次)
     * Whether the current statement or member already reported an error; this suppresses cascades
     * such as the missing-separator report, since ECJ also reports once.
     */
    private boolean errorInStatement;

    private String closerHint = "}";
    private String expectedCloser() { return closerHint; }

    /**
     * 报"当前 token 应被删除"(与 ECJ 的 delete this token 句式一致)
     * Report that the current token should be deleted, matching ECJ's "delete this token" form.
     */
    private void reportDelete() {
        errorInStatement = true;
        Tok t = cur();
        if (t.isEof()) return;
        diags.add(new Diag(t.start, t.end, "Syntax error on token \"" + t.text + "\", delete this token"));
        next();
    }

    /**
     * 同步到安全集合(成员/语句起点), 保证不吞掉后续结构
     * Synchronize to a safe set of positions, member or statement starts, without swallowing the
     * following structure.
     */
    private void syncTo(String... stops) {
        int guard = 0;
        while (!atEof() && guard++ < 4096) {
            for (String s : stops) if (at(s)) return;
            next();
        }
    }

    /**
     * 跳过一个无法解析的成员/语句(恢复用): 跟踪花括号深度。
     * - 深度 0 遇到 `;` → 消费并结束;
     * - 遇到会让深度变负的 `}` → 上一个 `{` 是上层(类体/方法体)的开头, 立即返回且不消费;
     * - 消费完一个平衡的 `{ ... }` → 结束。
     * 按 token 线性跳到最近的 `;` 会进入方法体停在内部语句上: "修饰符拼错一个字母"会连带报出后面四五条,
     * 比 ECJ 的 1 条多一个数量级。
     * Skip an unparsable member or statement for recovery, tracking brace depth.
     * - A `;` at depth 0 is consumed and skipping ends;
     * - A `}` that would make the depth negative means the previous `{` opens the enclosing body,
     * so skipping returns at once without consuming it;
     * - A balanced `{ ... }` is consumed and skipping ends.
     * A linear jump to the nearest `;` enters the method body and stops on an inner statement, so
     * one misspelled modifier adds four or five cascading errors, an order of magnitude above the
     * single error ECJ reports.
     */
    private void skipToMemberStart() {
        int depth = 0;
        boolean sawBrace = false;
        int guard = 0;
        while (!atEof() && guard++ < 100000) {
            if (at("{")) { depth++; sawBrace = true; next(); continue; }
            if (at("}")) {
                if (depth == 0) return;
                depth--;
                next();
                if (depth == 0 && sawBrace) return;
                continue;
            }
            if (at(";") && depth == 0) { next(); return; }
            next();
        }
    }

    /**
     * 静默同步到语句结束(`;` 或 `}`), 不再产生诊断。
     * 遇到 `{` 必须停下: 那是嵌套块的开头, 吞掉它会丢花括号配对, 进而把方法体/类体切错。
     * Synchronize silently to the end of the statement (`;` or `}`) without further diagnostics.
     * A `{` stops the scan, since it opens a nested block and swallowing it loses brace pairing,
     * which splits method and class bodies wrongly.
     */
    private void syncStatementEnd() {
        int guard = 0;
        while (!atEof() && guard++ < 4096) {
            if (at(";")) { next(); return; }
            if (at("}") || at("{")) return;
            next();
        }
    }

    /**
     * 该 token 能否作为表达式开头(不能则说明此处缺操作数)
     * Whether this token can start an expression; if not, an operand is missing here.
     */
    private boolean canStartExpression(Tok t) {
        if (t.isEof()) return false;
        if (t.kind == NUM || t.kind == STR || t.kind == CHR || t.kind == IDENT) return true;
        if (t.kind == KW) {
            String[] starts = { "true", "false", "null", "this", "super", "new", "void" };
            for (String x : starts) if (t.is(x)) return true;
            if (isPrimitive(t)) return true;
            return false;
        }
        return t.is("(") || t.is("!") || t.is("~") || t.is("+") || t.is("-") || t.is("++")
                || t.is("--") || t.is("{") || t.is("<");
    }

    /**
     * "缺少操作数"诊断: 与 ECJ 口径一致, 报在要求操作数的那个 token 上而不是后面的终结符
     * (示例: `int x = ;` 划在 `=`; `l.;` 划在 `.`; `if ()` 划在 `(`; `(1 + ;` 划在 `+`)。
     * Missing-operand diagnostics follow ECJ and anchor on the token that requires the operand
     * rather than the terminator after it (for example `int x = ;` marks `=`, `l.;` marks `.`,
     * `if ()` marks `(`, `(1 + ;` marks `+`).
     */
    private boolean needOperand(Tok opTok) {
        diags.add(new Diag(opTok.start, opTok.end, "Syntax error on token \"" + opTok.text
                + "\", Expression expected after this token"));
        errorInStatement = true;
        return false;
    }

    /**
     * 数组维度: `[]` 成对消费; `[` 后缺 `]` 时锚在该 `[` 上(ECJ: `] expected after this token`)
     * Array dimensions: `[]` is consumed as a pair, and a missing `]` after `[` anchors on that
     * `[` (ECJ: `] expected after this token`).
     */
    private void arrayDims() {
        int guard = 0;
        while (at("[") && guard++ < 64) {
            Tok br = cur();
            next();
            if (at("]")) { next(); continue; }
            diags.add(new Diag(br.start, br.end,
                    "Syntax error on token \"[\", ] expected after this token"));
            return;
        }
    }

    /**
     * 该 token 是否"只能出现在类型/声明开头"(类型关键字、void、class/interface/enum、@)
     * Whether this token only appears at the start of a type or declaration: a primitive type
     * keyword, void, class/interface/enum or `@`.
     */
    private boolean startsTypeOrDecl(Tok t) {
        if (t.kind != KW) return t.is("@");
        return isPrimitive(t) || t.is("void") || t.is("class") || t.is("interface")
                || t.is("enum");
    }

    /**
     * 当前 token 是否与上一个 token 词法相邻(中间没有任何分隔符/注释)
     * Whether the current token is lexically adjacent to the previous one, with no separator or
     * comment between them.
     */
    private boolean adjacentToPrev() {
        if (p == 0) return false;
        Tok prev = toks.get(p - 1);
        return !prev.isEof() && prev.end == cur().start;
    }

    /**
     * 上一个 token 是否可能是"类型实参的结尾"(标识符 / `>` / `>>` / `]`)
     * Whether the previous token can end type arguments: an identifier, `>`, `>>` or `]`.
     */
    private boolean endsTypeArgument() {
        if (p == 0) return false;
        Tok prev = toks.get(p - 1);
        if (prev.isIdent()) return true;
        return prev.is(">") || prev.is(">>") || prev.is("]");
    }

    /**
     * 是否可能是"表达式的开头"(用于判定并置错误)
     * Whether this token can start an expression; used to detect adjacent-expression errors.
     */
    private boolean startsPrimary(Tok t) {
        if (t.kind == NUM || t.kind == STR || t.kind == CHR) return true;
        if (t.isIdent()) return true;
        return t.is("true") || t.is("false") || t.is("null");
    }

    private void skipToStatementStart() {
        int guard = 0;
        while (!atEof() && guard++ < 4096) {
            if (at(";")) { next(); return; }
            if (at("}")) return;
            if (atKw("if") || atKw("for") || atKw("while") || atKw("do") || atKw("try")
                    || atKw("switch") || atKw("return") || atKw("throw") || atKw("break")
                    || atKw("continue") || atKw("synchronized") || atKw("assert") || at("{")) {
                return;
            }
            next();
        }
    }

    // 编译单元与声明
    // Compilation unit and declarations.

    private Node compilationUnit() {
        context = "CompilationUnit";
        Node unit = new Node(N_UNIT, 0);
        if (atKw("package")) {
            next();
            // 缺名时锚在 `package` 上(ECJ 同)
            // A missing name anchors on `package`, as in ECJ.
            dottedName();
            expect(";", "PackageDeclaration");
        }
        boolean progressed = true;
        while (!atEof() && progressed) {
            int before = p;
            if (atKw("import")) {
                unit.children.add(importDecl());
            } else if (at(";")) {
                next();
            } else if (at("}")) {
                reportDelete(); // 多余的右括号 / A surplus closing bracket.
            } else {
                Node t = typeDecl();
                if (t != null) {
                    unit.children.add(t);
                } else if (!unit.children.isEmpty()) {
                    // 类型声明之后出现的、无法构成声明的残留(junk): 报一次即可,
                    // 不再逐 token 级联(ECJ 在此同样只报一两条)
                    // Junk after a type declaration that cannot form a declaration is reported
                    // once, without per-token cascading; ECJ also reports only one or two entries
                    // here.
                    while (!atEof()) next();
                }
            }
            progressed = p > before;
        }
        unit.end = src.length();
        return unit;
    }

    private Node importDecl() {
        Node n = new Node(N_IMPORT, cur().start);
        next(); // import 语句 / An import declaration.
        // `import static` 后缺成员名时 ECJ 锚在 `static` 上, 因此这里紧跟 static 就调用 dottedName
        // A missing member name after `import static` anchors on `static` in ECJ, so dottedName
        // runs as soon as static is seen.
        if (atKw("static")) next();
        int nameStart = cur().start;
        dottedName();
        if (cur().start > nameStart) n.name = src.substring(nameStart, cur().start).trim();
        expect(";", "ImportDeclaration");
        n.end = cur().start;
        return n;
    }

    private static final String[] MODIFIERS = { "public", "protected", "private", "static",
        "final", "abstract", "synchronized", "native", "transient", "volatile", "strictfp",
        "default" };

    private boolean isModifier(Tok t) {
        if (t.kind != KW) return false;
        for (String m : MODIFIERS) if (t.is(m)) return true;
        return false;
    }

    private void modifiers() {
        while (!atEof() && (isModifier(cur()) || at("@"))) {
            if (at("@")) { annotation(); continue; }
            next();
        }
    }

    private void annotation() {
        next(); // @
        if (!atIdent() && !atKw("interface")) {
            reportUnexpected("Identifier expected");
            return;
        }
        if (atKw("interface")) return; // @interface 由 typeDecl 处理 / Handled by typeDecl.
        qualifiedName();
        if (at("(")) {
            int depth = 0;
            while (!atEof()) {
                if (at("(")) depth++;
                else if (at(")")) { depth--; next(); if (depth == 0) break; continue; }
                else if (at("}")) break;
                next();
            }
        }
    }

    /**
     * 点分名(package / import 用)。锚点与措辞取自 ECJ 语料:
     * - 缺名字 → `Name expected after this token`, 锚在上一个 token(`package`/`import`/`static`);
     * - 连续点号 → 删掉第二个点(`package a..b;` 划 [10-11]);
     * - 以点号结尾 → 该点上报 `* expected after this token`(`import java.util.;` 划 [16-17])。
     * A dotted name, used by package and import. Anchors and wording follow the ECJ corpus:
     * - Missing name: `Name expected after this token`, anchored on the previous token
     * (`package`/`import`/`static`);
     * - Consecutive dots: the second dot is deleted (`package a..b;` marks [10-11]);
     * - Trailing dot: that dot reports `* expected after this token` (`import java.util.;` marks
     * [16-17]).
     */
    private void dottedName() {
        if (!atIdent()) { reportUnexpected("Name expected"); return; }
        next();
        int guard = 0;
        while (guard++ < 4096) {
            if (atIdent()) { next(); continue; }
            if (at("*")) { next(); return; }          // 按需 import 的星号 / Wildcard import star.
            if (at(".")) {
                Tok dot = cur();
                next();
                if (at(".")) {
                    diags.add(new Diag(cur().start, cur().end,
                            "Syntax error on token \".\", delete this token"));
                    next();
                    continue;
                }
                if (atIdent() || at("*")) continue;
                if (at(";") || atEof()) {
                    diags.add(new Diag(dot.start, dot.end,
                            "Syntax error on token \".\", * expected after this token"));
                    return;
                }
                reportUnexpected("Name expected");
                return;
            }
            return;
        }
    }

    private void qualifiedName() {
        if (!atIdent()) { reportUnexpected("Identifier expected"); return; }
        next();
        while (at(".") && la(1).isIdent()) { next(); next(); }
        // 泛型实参(限定名后)
        // Generic type arguments after a qualified name.
        if (at("<")) typeArguments();
    }

    private void typeArguments() {
        if (!at("<")) return;
        Tok open = cur();
        next();
        Tok lastSep = open;
        // 菱形 `<>`(钻石)是合法写法, 只有"已解析过实参"才算缺参
        // A diamond `<>` is legal; missing arguments count only when arguments were parsed before.
        boolean sawArg = false;
        int depth = 1;
        int guard = 0;
        while (!atEof() && guard++ < 4096) {
            if (at("<")) { depth++; lastSep = cur(); next(); continue; }
            if (at(">") || at(">>")) {
                // 闭合符紧跟 `<` 或 `,` 说明实参缺失: ECJ 在该分隔符上报 "? expected after this token"
                // (注意排除菱形 `<>`: 那里 lastSep 是 `<` 但从来没解析过实参, 属合法写法)
                // A closer right after `<` or `,` means arguments are missing; ECJ reports
                // "? expected after this token" on that separator.
                // The diamond `<>` is excluded, since lastSep is `<` there but no argument was ever
                // parsed.
                if (lastSep != null && sawArg) {
                    diags.add(new Diag(lastSep.start, lastSep.end, "Syntax error on token \""
                            + lastSep.text + "\", ? expected after this token"));
                    lastSep = null;
                }
                if (at(">>")) {
                    if (depth - 2 < 0) {
                        if (inTypeParams && depth == 1) {
                            // `class T<X extends List<String>>`: 第一个 `>` 收实参, 第二个收形参表
                            // `class T<X extends List<String>>`: the first `>` closes the
                            // arguments,
                            // the second closes the parameter list.
                            next();
                            outerCloserTaken = true;
                            return;
                        }
                        extraCloser(cur());
                        return;
                    }
                    depth -= 2; next();
                } else {
                    if (depth - 1 < 0) { extraCloser(cur()); return; }
                    depth--; next();
                }
                if (depth <= 0) return;
                continue;
            }
            if (at(",")) { lastSep = cur(); next(); continue; }
            // 缺右尖括号: 补全名按上下文取(类型形参表里是 `>>`/ReferenceType2,
            // 其余引用类型位置一律 `>`/ReferenceType1)。
            // 触发面: 类型实参里不可能合法出现的 token(语句/成员边界、声明关键字),
            // 以及"前一个是类型实参、当前又是一个标识符"的形参名形态(`List<String x`)。
            // 注意 `]` 不能进触发面: `Map<String, String[]>` 的数组类型实参是合法写法
            // Missing right angle bracket: the completion name depends on context, `>>` and
            // ReferenceType2 inside a type parameter list and `>` plus ReferenceType1 in every
            // other reference type position.
            // The trigger set holds tokens that cannot legally appear in type arguments, such as
            // statement or member boundaries and declaration keywords, plus the parameter-name
            // shape where a type argument is followed by an identifier (`List<String x`).
            // A `]` is not part of that set: the array type argument in `Map<String, String[]>`
            // is legal and was misreported this way in a real 1827-line file.
            if (at(";") || at("{") || at("}") || at("=") || at(")")
                    || (cur().kind == KW && !cur().is("?") && !isPrimitive(cur()))
                    || (cur().isIdent() && endsTypeArgument())) {
                missingTypeArgCloser();
                return;
            }
            // 通配符实参: `?` / `? extends Bound` / `? super Bound` 按文法解析。
            // `?` 后面必须连 `extends` 一起判，否则合法写法会落进"缺 `>`"的触发面。
            // `Map<String, List<? extends Number>>` 的 `>>` 不能被判成缺右尖括号)
            // Wildcard arguments: `?`, `? extends Bound` and `? super Bound` follow the grammar.
            // `extends` must be judged together with `?`, or a legal form falls into the
            // missing-`>` trigger set.
            // The `>>` in `Map<String, List<? extends Number>>` is never a missing right angle
            // bracket.
            if (at("?")) {
                lastSep = null;
                sawArg = true;
                next();
                if (atKw("extends") || atKw("super")) {
                    next();
                    if (!at("&")) typeRef();
                }
                continue;
            }
            // 实参缺失: ECJ 在上一个分隔符(`<` 或 `,`)上报 "? expected after this token"
            // Missing arguments: ECJ reports "? expected after this token" on the previous
            // separator, `<` or `,`.
            if (atIdent() || isPrimitive(cur())) {
                lastSep = null;
                sawArg = true;
                next();
                continue;
            }
            if (lastSep != null) {
                diags.add(new Diag(lastSep.start, lastSep.end, "Syntax error on token \""
                        + lastSep.text + "\", ? expected after this token"));
                if (at(")") || at(";") || at("{") || at("}")) return;
            }
            next();
        }
        missingTypeArgCloser();
    }

    /**
     * 缺右尖括号: 措辞与补全名由"是否在类型形参表里"决定
     * Missing right angle bracket: whether the parser is inside a type parameter list decides the
     * wording and the completion name.
     */
    private void missingTypeArgCloser() {
        if (inTypeParams) insertDiag(">>", "ReferenceType2");
        else insertDiag(">", "ReferenceType1");
    }

    /**
     * 多出来的 `>` / `>>`(如 `List<String>>`): ECJ 划该 token 并报 "> expected"
     * A surplus `>` or `>>` such as `List<String>>`: ECJ marks that token and reports "> expected".
     */
    private void extraCloser(Tok t) {
        errorInStatement = true;
        diags.add(new Diag(t.start, t.end,
                "Syntax error on token \"" + t.text + "\", > expected"));
        next();
    }

    /**
     * 类型声明; 不是类型声明返回 null(调用方继续)
     * A type declaration; null when this is not one, so the caller continues.
     */
    private Node typeDecl() {
        Node n = new Node(N_TYPE, cur().start);
        modifiers();
        return typeDeclAfterModifiers(n);
    }

    /**
     * 修饰符已消费后的类型声明(供成员层复用, 避免重复吃修饰符)
     * A type declaration after its modifiers were consumed, reused by the member level so
     * modifiers are not eaten twice.
     */
    private Node typeDeclAfterModifiers(Node n) {
        if (atKw("class") || atKw("interface") || atKw("enum")) {
            boolean isEnum = atKw("enum");
            boolean isInterface = atKw("interface");
            // `@interface` 的 `@` 已被 modifiers() 里的 annotation() 消费, 这里按前一个 token
            // 判定是不是注解类型(只有注解体里 `default` 才是元素默认值)
            // The `@` of `@interface` was consumed by annotation() in modifiers(), so the previous
            // token decides whether this is an annotation type, where only inside an annotation
            // body is `default` an element default.
            boolean isAnnoType = isInterface && p > 0 && toks.get(p - 1).is("@");
            next();
            if (isModifier(cur())) {
                // `class public U` —— 修饰符错位: ECJ 划该修饰符并报 delete this token
                // `class public U` misplaces a modifier: ECJ marks that modifier and reports delete
                // this token.
                Tok mod = cur();
                diags.add(new Diag(mod.start, mod.end, "Syntax error on token \"" + mod.text
                        + "\", delete this token"));
                next();
            }
            if (atIdent()) {
                n.name = cur().text;
                next();
            } else if (cur().kind == NUM) {
                // 语法上下文: 此处期待类型名, 却读到数字字面量 -> 定位在数字上(与 ECJ 一致)
                // Syntax context: a type name is expected but a numeric literal is read, so the
                // anchor is that literal, as in ECJ.
                diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                        + "\", Identifier expected"));
                next();
            } else if (at("{")) {
                // 锚在 class/enum/interface 上, `{` 留给类型体
                // Anchored on class/enum/interface, while `{` is left to the type body.
                reportUnexpected("Identifier expected");
            } else {
                reportUnexpected("Identifier expected");
            }
            typeParametersForDecl(isAnnoType);
            if (atKw("extends")) {
                next();
                // `implements , X` 之类: 首元素缺失交给下面的列表逻辑
                // For `implements , X` and the like, a missing first element is left to the list
                // logic below.
                if (!at(",")) typeRef();
            }
            if (atKw("implements")) {
                if (isInterface) {
                    // 接口只能用 extends: ECJ 在 implements 上报 "extends expected"
                    // An interface accepts only extends; ECJ reports "extends expected" on
                    // implements.
                    diags.add(new Diag(cur().start, cur().end,
                            "Syntax error on token \"implements\", extends expected"));
                    next();
                } else {
                    next();
                }
                superTypeList();
            }
            boolean savedInAnno2 = inAnnotationType;
            inAnnotationType = isAnnoType;
            typeBody(n, isEnum);
            inAnnotationType = savedInAnno2;
            n.end = cur().start;
            return n;
        }
        if (at("@") && la(1).is("interface")) {
            next();
            next();
            if (atIdent()) { n.name = cur().text; next(); }
            else reportUnexpected("Identifier expected");
            boolean savedInAnno = inAnnotationType;
            inAnnotationType = true;
            typeParametersForDecl(true);
            typeBody(n, false);
            inAnnotationType = savedInAnno;
            n.end = cur().start;
            return n;
        }
        // 既不是类型声明: 报告并跳过(例如 `publjc void test(...)`)
        // Not a type declaration: report it and skip, as in `publjc void test(...)`.
        if (cur().kind == KW && (isModifier(cur()) || at("@") || atKw("package"))) {
            reportDelete();
            return null;
        }
        if (cur().kind == IDENT || cur().kind == KW) {
            // 期待的是类型/成员声明, 但读到标识符(如修饰符拼错 `publjc`)
            // A type or member declaration is expected but an identifier is read, as when a
            // modifier is misspelled `publjc`.
            diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                    + "\", delete this token"));
            next();
            return null;
        }
        reportDelete();
        return null;
    }

    /**
     * 类型参数列表 `<T extends X, U>`。出错锚点:
     * 缺参数名(`<,>`)锚在逗号上报 `Identifier expected`;
     * `extends`/`super` 后缺类型(`<E extends>`)锚在 `extends` 上报 `ReferenceType expected after this token`。
     * The type parameter list `<T extends X, U>`. Error anchors:
     * A missing parameter name (`<,>`) anchors on the comma and reports `Identifier expected`;
     * a missing type after `extends`/`super` (`<E extends>`) anchors on `extends` and reports
     * `ReferenceType expected after this token`.
     */
    private void typeParameters() {
        if (!at("<")) return;
        boolean savedInTypeParams = inTypeParams;
        inTypeParams = true;
        next();
        int guard = 0;
        while (!atEof() && guard++ < 256) {
            if (at(">")) { next(); inTypeParams = savedInTypeParams; return; }
            if (at(">>")) { extraCloser(cur()); inTypeParams = savedInTypeParams; return; }
            if (at(",")) {
                diags.add(new Diag(cur().start, cur().end,
                        "Syntax error on token \",\", Identifier expected"));
                next();
                continue;
            }
            if (at("@")) { annotation(); continue; }
            if (!atIdent()) {
                reportUnexpected("Identifier expected");
                inTypeParams = savedInTypeParams;
                return;
            }
            next();
            if (atKw("extends") || atKw("super")) {
                Tok kw = cur();
                next();
                if (at(">") || at(",") || at(">>")) {
                    diags.add(new Diag(kw.start, kw.end, "Syntax error on token \"" + kw.text
                            + "\", ReferenceType expected after this token"));
                    continue;
                }
                boolean errBefore = errorInStatement;
                typeRef();
                while (at("&")) { next(); typeRef(); }
                // `List<String>>`: 形参表的 `>` 已随 `>>` 消费
                // `List<String>>`: the `>` of the parameter list was consumed with the `>>`.
                if (outerCloserTaken) {
                    outerCloserTaken = false;
                    inTypeParams = savedInTypeParams;
                    return;
                }
                // 上界写完后形参表既没逗号也没 `>`: ECJ 报
                // `insert "AdditionalBoundList1" to complete TypeParameter1`, 锚在前一个 token
                // 上界自身已经报过错(如缺 `>`)时不再叠加 —— ECJ 同一处只报一条。
                // With the bound written and neither a comma nor `>` in the parameter list, ECJ
                // reports `insert "AdditionalBoundList1" to complete TypeParameter1` on the
                // previous token.
                // A bound that already reported an error, such as a missing `>`, does not stack
                // another one; ECJ reports once per position.
                if (!(errorInStatement && !errBefore) && !at(",") && !at(">") && !at(">>")) {
                    insertDiag("AdditionalBoundList1", "TypeParameter1");
                    inTypeParams = savedInTypeParams;
                    return;
                }
            }
            if (at(",")) { next(); continue; }
            if (at(">")) { next(); inTypeParams = savedInTypeParams; return; }
            if (at(">>")) { depth2(); inTypeParams = savedInTypeParams; return; }
            inTypeParams = savedInTypeParams;
            return;
        }
        inTypeParams = savedInTypeParams;
    }

    /**
     * `>>` 当成两个 `>` 收尾(深层嵌套泛型的常见写法)
     * Close `>>` as two `>`, the usual form for deeply nested generics.
     */
    private void depth2() {
        next();
    }

    /**
     * 类型声明的类型形参表。注解类型不允许有类型形参(ECJ:
     * `@interface A<T>` -> Syntax error, annotation declaration cannot have type parameters, 锚在 `<`)。
     * The type parameter list of a type declaration. An annotation type may not have type
     * parameters, and ECJ reports Syntax error, annotation declaration cannot have type parameters,
     * anchored on the `<`.
     */
    private void typeParametersForDecl(boolean isAnnoType) {
        if (!at("<")) return;
        if (isAnnoType) {
            // 锚在第一个类型形参上
            // Anchored on the first type parameter.
            Tok anchor = la(1).isIdent() ? la(1) : cur();
            diags.add(new Diag(anchor.start, anchor.end,
                    "Syntax error, annotation declaration cannot have type parameters"));
        }
        typeParameters();
    }

    /**
     * 继承列表: `Type (, Type)*`; 首元素缺失(直接是逗号)时删掉那个逗号(ECJ 口径)
     * An extends list of `Type (, Type)*`; when the first element is missing and a comma comes
     * first, that comma is deleted as ECJ does.
     */
    private void superTypeList() {
        if (at(",")) {
            Tok comma = cur();
            diags.add(new Diag(comma.start, comma.end,
                    "Syntax error on token \",\", delete this token"));
            next();
        }
        typeRef();
        while (at(",")) {
            next();
            if (at("{")) return;           // 列表意外结束: 交给类型体 / List ended; type body follows.
            typeRef();
        }
    }

    /**
     * 注解元素值: 表达式 / 注解 / 数组初始化列表(都合法)
     * An annotation element value: an expression, an annotation or an array initializer, all legal.
     */
    private void annotationValue() {
        if (at("{")) {
            next();
            int guard = 0;
            while (!atEof() && !at("}") && guard++ < 4096) {
                annotationValue();
                if (!eat(",")) break;
            }
            eat("}");
            return;
        }
        if (at("@")) { annotation(); return; }
        expression();
    }

    /**
     * 类型引用(含数组与泛型)
     * A type reference, including arrays and generics.
     */
    private void typeRef() {
        if (atKw("void")) { next(); return; }
        if (isPrimitive(cur())) {
            next();
            arrayDims();
            eat("...");   // 变长参数 int... values / Varargs: int... values.
            return;
        }
        if (!atIdent()) {
            if (cur().kind == NUM) {
                diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                        + "\", Identifier expected"));
                next();
                return;
            }
            if (atKw("class") || atKw("interface") || atKw("enum") || atKw("void")) {
                // 类型位置出现声明关键字(`interface I extends class`): 划该关键字并删掉
                // A declaration keyword in type position (`interface I extends class`): mark that
                // keyword and delete it.
                Tok kw = cur();
                diags.add(new Diag(kw.start, kw.end, "Syntax error on token \"" + kw.text
                        + "\", delete this token"));
                next();
                return;
            }
            reportUnexpected("Identifier expected");
            return;
        }
        qualifiedName();
        arrayDims();
        // 变长参数的省略号
        // The varargs ellipsis.
        eat("...");
    }

    private static boolean isPrimitive(Tok t) {
        if (t.kind != KW) return false;
        String[] ps = { "boolean", "byte", "short", "int", "long", "char", "float", "double" };
        for (String s : ps) if (t.is(s)) return true;
        return false;
    }

    // 类型体与成员
    // Type body and members.

    private void typeBody(Node owner, boolean isEnum) {
        if (!at("{")) {
            expect("{", "TypeDeclaration");
            if (!at("{")) return; // 无法恢复 / Unrecoverable.
        } else {
            next();
        }
        int guard = 0;
        while (!atEof() && !at("}") && guard++ < 100000) {
            int before = p;
            Node m = member(owner, isEnum);
            if (m != null) owner.children.add(m);
            if (p == before) next(); // 保底前进 / Guaranteed progress.
        }
        if (!eat("}")) insertDiag("}", "ClassBody");
        owner.end = cur().start;
    }

    /**
     * 成员: 字段 / 方法 / 构造器 / 初始化块 / 嵌套类型
     * A member: field, method, constructor, initializer block or nested type.
     */
    private Node member(Node owner, boolean isEnum) {
        Tok first = cur();
        Node n = new Node(N_MEMBER, first.start);
        n.end = first.end;
        errorInStatement = false;
        if (at(";")) { next(); n.end = cur().start; return n; }
        if (at(")") || at("]")) {
            // 成员位置出现孤立的闭合符: ECJ 划它并报 delete this token
            // A stray closer stands where a member belongs: ECJ marks it and reports delete this
            // token.
            reportDelete();
            n.end = cur().start;
            return n;
        }
        if (at("{")) { // 实例/静态初始化块 / Instance or static initializer block.
            block(n);
            n.name = "<init-block>";
            n.end = cur().start;
            return n;
        }
        int modStart = p;
        modifiers();
        boolean sawModifiers = p != modStart;
        if (atIdent() && startsTypeOrDecl(la(1))) {
            Tok junk = cur();
            diags.add(new Diag(junk.start, junk.end, "Syntax error on token \"" + junk.text
                    + "\", delete this token"));
            // 删掉多余标识符后, 成员本身可以正常解析
            // With the surplus identifier deleted, the member itself parses normally.
            next();
            return member(owner, isEnum); // 已前进, 不会死循环 / Progressed, so no endless loop.
        }
        if (at("<")) typeParameters();   // 泛型方法: `public <T extends X> T m()` / A generic method.
        // static { } / { } 初始化块(修饰符可能已被消费)
        // A static or instance initializer block; the modifiers may already be consumed.
        if (at("{")) {
            block(n);
            n.name = sawModifiers ? "<static-init>" : "<init-block>";
            n.end = cur().start;
            return n;
        }
        if (atKw("class") || atKw("interface") || atKw("enum")
                || (at("@") && la(1).is("interface"))) {
            Node t = new Node(N_TYPE, n.start);
            t.name = null;
            // 修饰符已消费, 这里直接按类型声明继续(锚点仍是整个成员起点)
            // The modifiers are consumed, so parsing continues as a type declaration; the anchor
            // stays at the start of the whole member.
            Node td = typeDeclAfterModifiers(t);
            if (td != null) { n.children.add(td); n.name = td.name; n.end = cur().start; return n; }
            n.end = cur().start;
            return n;
        }
        boolean isCtor = atIdent() && la(1).is("(") && owner != null && owner.name != null
                && owner.name.equals(cur().text);
        // 枚举常量: IDENT ( args )? , 或 ;
        // An enum constant: IDENT ( args )? followed by , or ;
        if (isEnum && atIdent() && owner != null && !isCtor) {
            Tok t = cur();
            int la1 = p + 1;
            boolean looksLikeConst = la(1).is("(") || la(1).is(",") || la(1).is(";")
                    // `A { ... }` 常量类体(合法写法)
                    // `A { ... }` is a constant class body, a legal form.
                    || la(1).is("}") || la(1).is("{");
            if (looksLikeConst) {
                n.name = t.text;
                next();
                if (at("(")) { arguments(n); }
                if (at("{")) { typeBody(n, false); } // 常量类体 / Constant class body.
                while (true) {
                    if (eat(",")) {
                        if (atIdent()) next();
                        if (at("(")) arguments(n);
                        if (at("{")) typeBody(n, false);
                        continue;
                    }
                    // 缺逗号(`A B`): ECJ 划上一个常量; 这里同位置报"补逗号"
                    // Missing comma (`A B`): ECJ marks the previous constant, and the same position
                    // reports the inserted comma here.
                    if (atIdent() && !at("}")) {
                        insertDiag(",", "EnumConstants");
                        if (atIdent()) next();
                        if (at("(")) arguments(n);
                        continue;
                    }
                    break;
                }
                // 枚举常量表末尾的 `;` 可省
                // The `;` at the end of the enum constant list is optional.
                if (!at("}")) expect(";", "EnumConstants");
                n.end = cur().start;
                return n;
            }
        }
        // 构造器: 名字 == 外层类型名, 后面直接跟参数表(必须在 typeRef() 之前分派,
        // 否则 typeRef() 会把类名当返回类型吃掉, 构造器整类走偏)
        // A constructor: its name equals the enclosing type name and the parameter list follows
        // directly. This must dispatch before typeRef(), which would otherwise eat the class name
        // as a return type and turn the constructor into a method.
        if (isCtor) {
            n.name = cur().text;
            next();
            parameters(n, "ConstructorDeclaration");
            // 构造器形参表后可直接跟 `[]`
            // A constructor parameter list may be followed by `[]`.
            while (at("[") && la(1).is("]")) { next(); next(); }
            if (atKw("throws")) {
                next();
                typeRef();
                while (eat(",")) typeRef();
            }
            if (at("{")) block(n);
            else expectBody("MethodDeclaration");
            n.end = cur().start;
            return n;
        }
        // 方法: 类型 名字 (
        // `U() { }` 写在类 T 里 = 方法缺返回类型(ECJ 记 CAT_TYPE "Return type for the method is missing"):
        // 报一条, 并把该标识符当作方法名继续解析 —— 否则它会被当成返回类型吃掉, 接着再级联出
        // "insert \"Identifier (\"" 的第二条。
        // A method: a type, a name and `(`.
        // `U() { }` inside class T is a method with no return type, which ECJ records as CAT_TYPE
        // "Return type for the method is missing".
        // One error is reported there and the identifier is kept as the method name; otherwise it
        // would be eaten as the return type and a second, cascading "insert \"Identifier (\""
        // would follow.
        if (atIdent() && !isCtor && la(1).is("(")) {
            Tok id = cur();
            diags.add(new Diag(id.start, id.end,
                    "Syntax error, insert \"return type\" to complete MethodDeclaration"));
            n.name = id.text;
            next();
            parameters(n, "MethodDeclaration");
            if (atKw("throws")) {
                next();
                typeRef();
                while (eat(",")) typeRef();
            }
            if (at("{")) block(n);
            else if (!at(";")) expectBody("MethodDeclaration");
            if (at(";")) next();
            n.end = cur().start;
            return n;
        }
        Tok typeTok = cur();
        typeRef();
        if (atIdent()) {
            n.name = cur().text;
            next();
        } else if (at("(")) {
            diags.add(new Diag(n.start, n.end,
                    "Syntax error, insert \"Identifier (\" to complete MethodHeaderName"));
            errorInStatement = true;
        } else if (cur().kind == NUM) {
            diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                    + "\", delete this token"));
            next();
            skipToMemberStart();
            n.end = cur().start;
            return n;
        } else if (at(".")) {
            // 成员名缺失: `l.;` —— 语法上下文给出定位(ECJ 同样划在点上)
            // Missing member name in `l.;`: the syntax context supplies the anchor, and ECJ marks
            // the dot as well.
            Tok dot = cur();
            diags.add(new Diag(dot.start, dot.end,
                    "Syntax error on token \".\", Identifier expected"));
            errorInStatement = true;
            next();
            if (atIdent()) next();
            skipToMemberStart();
            n.end = cur().start;
            return n;
        } else if (!at("=") && !at("[") && !at(";") && !at(".")) {
            // 语法上下文: 成员名缺失 —— ECJ 把这类补全诊断锚在成员起点
            // Syntax context: the member name is missing, and ECJ anchors this completion
            // diagnostic at the start of the member.
            diags.add(new Diag(n.start, n.end,
                    "Syntax error, insert \"Identifier (\" to complete MethodHeaderName"));
            errorInStatement = true;
            if (at("(")) { parameters(n, "MethodDeclaration");
                if (at("{")) block(n); else expectBody("MethodDeclaration"); }
            else skipToMemberStart();
            n.end = cur().start;
            return n;
        }
        while (at("[") && la(1).is("]")) { next(); next(); }
        if (at("==")) {
            // `int x == 1;` —— ECJ 在 `==` 上报 "= expected"
            // `int x == 1;`: ECJ reports "= expected" on the `==`.
            Tok eqeq = cur();
            diags.add(new Diag(eqeq.start, eqeq.end,
                    "Syntax error on token \"==\", = expected"));
            next();
            if (!canStartExpression(cur())) needOperand(eqeq);
            else expression();
        // 字段初始化器: 表达式按语法上下文解析(定位由此给出)
        // A field initializer: the expression parses by syntax context, which supplies the anchor.
        } else if (at("=")) {
            Tok eq = cur();
            next();
            if (!canStartExpression(cur())) needOperand(eq);
            else expression();
        }
        while (eat(",")) {
            if (atIdent()) next();
            while (at("[") && la(1).is("]")) { next(); next(); }
            if (at("=")) {
                Tok eq = cur();
                next();
                if (!canStartExpression(cur())) needOperand(eq);
                else expression();
            }
        }
        if (at("(")) {
            parameters(n, "MethodDeclaration");
            while (at("[") && la(1).is("]")) { next(); next(); }
            if (atKw("throws")) {
                next();
                typeRef();
                while (eat(",")) typeRef();
            }
            if (inAnnotationType && atKw("default")) {
                // 注解元素默认值: `String value() default "x";`(合法写法, 不能被当成缺方法体)
                // An annotation element default: `String value() default "x";` is legal and is
                // never treated as a missing method body.
                next();
                annotationValue();
                expect(";", "AnnotationTypeMemberDeclaration");
                n.end = cur().start;
                return n;
            }
            if (at("{")) {
                block(n);
            } else {
                expectBody("MethodDeclaration");
            }
            n.end = cur().start;
            return n;
        }
        if (!sawModifiers && n.name == null && !at(";") && !at("=")) {
            skipToMemberStart();
        }
        if (n.name == null && at(";")) {
            // `U;` —— 类体里只写了类型、没有声明符: ECJ 在此报
            // "insert \"Identifier (\" to complete MethodHeaderName"(锚在类型 token 上)
            // `U;` writes a type in a class body with no declarator, and ECJ reports
            // "insert \"Identifier (\" to complete MethodHeaderName" anchored on the type token.
            diags.add(new Diag(typeTok.start, typeTok.end,
                    "Syntax error, insert \"Identifier (\" to complete MethodHeaderName"));
        }
        expect(";", "FieldDeclaration");
        n.end = cur().start;
        return n;
    }

    /**
     * 形参表。措辞与锚点按 ECJ(方法版/构造器版并列取证):
     * - 缺右括号: `insert ")" to complete ConstructorDeclaration|MethodDeclaration`, 锚在前一个 token
     * (最后那个形参名; 空表则锚在 `(` 上); 报完即把参数表当结束, 不再级联;
     * - 形参名位置上是非法 token: `Syntax error on token "X", invalid VariableDeclaratorId`(锚在该 token);
     * - 缺形参名: `insert "... VariableDeclaratorId" to complete FormalParameterList`(锚在类型 token);
     * - 尾逗号: `Syntax error on token ",", FormalParameter expected after this token`;
     * - 缺逗号: `Syntax error on token "X", , expected after this token`(X = 前一个 token);
     * 每条分支都必须保证前进：在非法 token 上 `continue` 而不消费，会在同一位置重复报错。
     * The formal parameter list. Wording and anchors follow ECJ, checked against both the method
     * and constructor forms:
     * - Missing `)`: `insert ")" to complete ConstructorDeclaration|MethodDeclaration`, anchored on
     * the previous token, the last parameter name, or on `(` for an empty list; the list then ends
     * without cascading;
     * - An illegal token where a parameter name belongs: `Syntax error on token "X", invalid
     * VariableDeclaratorId`, anchored on that token;
     * - Missing parameter name: `insert "... VariableDeclaratorId" to complete
     * FormalParameterList`,
     * anchored on the type token;
     * - Trailing comma: `Syntax error on token ",", FormalParameter expected after this token`;
     * - Missing comma: `Syntax error on token "X", , expected after this token`, where X is the
     * previous token.
     * Every branch must guarantee progress: a `continue` on an illegal token without consuming it
     * reports the same error again at the same position.
     */
    private void parameters(Node owner, String declName) {
        expect("(", declName);
        // 空表却缺右括号(`T( { }`): ECJ 锚在 `(`, 措辞同缺右括号
        // An empty list missing `)` (`T( { }`): ECJ anchors on `(` with the same wording.
        if (!at(")") && (at("{") || at(";") || at("}") || atEof())) {
            insertDiag(")", declName);
            return;
        }
        int guard = 0;
        while (!atEof() && !at(")") && guard++ < 4096) {
            if (!(atIdent() || isPrimitive(cur()) || at("@") || atKw("final"))) {
                // ECJ: 这里读到 `(`/`)` 之类的 token -> delete this token
                // ECJ reports delete this token when a `(` or `)` is read here.
                reportDelete();
                continue;
            }
            Tok typeTok = cur();
            Node pn = new Node(N_PARAM, typeTok.start);
            modifiers();
            if (at("final")) next();
            typeRef();
            // C 风格数组维数写在形参名之前
            // C-style array dimensions written before the parameter name.
            while (at("[") && la(1).is("]")) { next(); next(); }
            if (atIdent()) {
                pn.name = cur().text;
                next();
            } else if (at(",") || at(")") || at("{") || at(";") || at("}")) {
                // 锚在类型 token 上
                // Anchored on the type token.
                insertDiag("... VariableDeclaratorId", "FormalParameterList");
            } else {
                // 名字位置上是非法 token(数字/`@`/符号): ECJ 口径是 invalid VariableDeclaratorId
                // An illegal token where the name belongs (a digit, `@` or a symbol) yields ECJ's
                // invalid VariableDeclaratorId.
                Tok bad = cur();
                diags.add(new Diag(bad.start, bad.end, "Syntax error on token \"" + bad.text
                        + "\", invalid VariableDeclaratorId"));
                next();                     // 必须前进 / Must advance.
            }
            // C 风格数组维数写在形参名之后
            // C-style array dimensions written after the parameter name.
            while (at("[") && la(1).is("]")) { next(); next(); }
            pn.end = cur().start;
            owner.children.add(pn);
            if (at(",")) {
                Tok comma = cur();
                next();
                if (at(")")) {
                    diags.add(new Diag(comma.start, comma.end,
                            "Syntax error on token \",\", FormalParameter expected after this token"));
                    break;
                }
                continue;
            }
            if (at(")")) break;
            if (at("{") || at(";") || at("}") || atEof()) {
                // 锚在前一个 token(最后一个形参)
                // Anchored on the previous token, the last parameter.
                insertDiag(")", declName);
                return;
            }
            // 有形参却没有逗号: ECJ 锚在前一个 token(上一个形参名)
            // Parameters without a comma: ECJ anchors on the previous token, the previous parameter
            // name.
            Tok prev = (p > 0) ? toks.get(p - 1) : cur();
            diags.add(new Diag(prev.start, prev.end, "Syntax error on token \"" + prev.text
                    + "\", , expected after this token"));
            if (!(atIdent() || isPrimitive(cur()) || at("@") || atKw("final"))) {
                insertDiag(")", declName);
                return;
            }
        }
        eat(")");
    }

    /**
     * 方法/构造器缺方法体: ECJ 口径是 `{ expected after this token`(不是 `insert ";"`)
     * A method or constructor with no body: ECJ's wording is `{ expected after this token`, not
     * `insert ";"`.
     */
    private void expectBody(String declName) {
        if (at(";")) { next(); return; }
        if (atEof()) { insertDiag("}", "MethodBody"); return; }
        // ECJ 把 `{ expected after this token` 划在方法头最后一个 token 上
        // ECJ marks `{ expected after this token` on the last token of the method header.
        Tok prev = (p > 0) ? toks.get(p - 1) : cur();
        diags.add(new Diag(prev.start, prev.end, "Syntax error on token \"" + prev.text
                + "\", { expected after this token"));
        errorInStatement = true;
        skipToMemberStart();
    }

    private void arguments(Node owner) {
        expect("(", "MethodInvocation");
        if (!at(")")) {
            expression();
            while (eat(",")) expression();
        }
        expect(")", "MethodInvocation");
    }

    // 语句
    // Statements.

    private void block(Node owner) {
        Node b = new Node(N_BLOCK, cur().start);
        expect("{", "Block");
        int guard = 0;
        while (!atEof() && !at("}") && guard++ < 100000) {
            int before = p;
            Node s = statement();
            if (s != null) b.children.add(s);
            if (p == before) next();
        }
        if (!eat("}")) insertDiag("}", "MethodBody");
        b.end = cur().start;
        if (owner != null) owner.children.add(b);
    }

    private Node statement() {
        Node n = new Node(N_STATEMENT, cur().start);
        context = "Statement";
        if (at("{")) { block(n); n.end = cur().start; return n; }
        if (at(";")) { next(); n.end = cur().start; return n; }
        if (at(")") || at("]")) {
            // 成员位置出现孤立的闭合符: ECJ 划它并报 delete this token
            // A stray closer stands where a member belongs: ECJ marks it and reports delete this
            // token.
            reportDelete();
            n.end = cur().start;
            return n;
        }
        if (localTypeDeclAhead()) {
            // 局部类型声明(合法写法): `void m() { class L { } new L(); }`
            // A local type declaration, a legal form: `void m() { class L { } new L(); }`.
            modifiers();
            Node t = new Node(N_TYPE, n.start);
            t.name = null;
            typeDeclAfterModifiers(t);
            n.children.add(t);
            n.end = cur().start;
            return n;
        }
        if (atKw("if")) {
            next();
            parenthesized(n, "IfStatement");
            statementInto(n);
            if (atKw("else")) { next(); statementInto(n); }
            n.end = cur().start;
            return n;
        }
        if (atKw("while")) {
            next();
            parenthesized(n, "WhileStatement");
            statementInto(n);
            n.end = cur().start;
            return n;
        }
        if (atKw("do")) {
            next();
            statementInto(n);
            if (atKw("while")) {
                next();
                parenthesized(n, "DoStatement");
                expect(";", "DoStatement");
            } else {
                diags.add(new Diag(cur().start, cur().start,
                        "Syntax error, insert \"while (Expression) ;\" to complete DoStatement"));
            }
            n.end = cur().start;
            return n;
        }
        if (atKw("for")) {
            next();
            expect("(", "ForStatement");
            boolean forEach = false;
            if (colonFollowsType()) {
                // for (String : xs) —— 缺变量名(ECJ: insert "Identifier" to complete
                // EnhancedForStatementHeaderInit, 锚在类型 token 上)
                // for (String : xs) has no variable name; ECJ reports insert "Identifier" to
                // complete EnhancedForStatementHeaderInit and anchors on the type token.
                Tok typeTok = cur();
                diags.add(new Diag(typeTok.start, typeTok.end, "Syntax error, insert \"Identifier\""
                        + " to complete EnhancedForStatementHeaderInit"));
                consumeTypeShape();
                forEach = true;
                eat(":");
                expression();
                expect(")", "ForStatement");
                statementInto(n);
                n.end = cur().start;
                return n;
            }
            if (!at(";") && !at(":")) {
                // 局部变量声明或表达式列表
                // A local variable declaration or an expression list.
                declarationOrExpression(n);
            }
            if (at(":")) {           // for-each 语法: for (T x : expr) / for-each: for (T x : expr).
                forEach = true;
                next();
                expression();
            }
            if (forEach) {
                expect(")", "ForStatement");
                statementInto(n);
                n.end = cur().start;
                return n;
            }
            expect(";", "ForStatement");
            if (!at(";")) expression();
            expect(";", "ForStatement");
            if (!at(")")) { expression(); while (eat(",")) expression(); }
            expect(")", "ForStatement");
            statementInto(n);
            n.end = cur().start;
            return n;
        }
        if (atKw("try")) {
            next();
            if (at("(")) { // try-with-resources 资源声明 / try-with-resources resource declarations.
                int depth = 0;
                int guard = 0;
                while (!atEof() && guard++ < 4096) {
                    if (at("(")) depth++;
                    if (at(")")) { depth--; next(); if (depth == 0) break; continue; }
                    next();
                }
            }
            block(n);
            boolean sawHandler = false;
            while (atKw("catch")) {
                if (!la(1).is("(")) {
                    // 语法上下文: `catch` 只有跟 `(` 才是 catch 子句; 否则按 ECJ 口径报在 catch 上,
                    // 并就地吃掉这个残缺子句(含其后块), 避免把 catch 丢给语句层产生级联
                    // Syntax context: `catch` is a catch clause only when followed by `(`.
                    // Otherwise ECJ's form is reported on the catch word, and the broken clause
                    // including its block is consumed here so the statement layer cannot cascade.
                    diags.add(new Diag(cur().start, cur().end,
                            "Syntax error on token \"catch\", finally expected"));
                    errorInStatement = true;
                    sawHandler = true;
                    next();
                    if (at("{")) block(n);
                    break;
                }
                sawHandler = true;
                next();
                catchParameter(n);
                block(n);
            }
            if (atKw("finally")) { sawHandler = true; next(); block(n); }
            if (!sawHandler) {
                diags.add(new Diag(cur().start, cur().start,
                        "Syntax error, insert \"catch or finally\" to complete TryStatement"));
            }
            n.end = cur().start;
            return n;
        }
        if (atKw("switch")) {
            next();
            parenthesized(n, "SwitchStatement");
            expect("{", "SwitchStatement");
            int guard = 0;
            while (!atEof() && !at("}") && guard++ < 100000) {
                if (atKw("case")) {
                    Tok caseTok = cur();
                    next();
                    if (at(":") || at("}")) {
                        diags.add(new Diag(caseTok.start, caseTok.end,
                                "Syntax error on token \"case\", delete this token"));
                        continue;
                    }
                    expression();
                    // 缺 `:`: 锚在该标签表达式最后一个 token 上
                    // Missing `:`: anchor on the last token of the label expression.
                    if (!eat(":")) insertDiag(":", "SwitchLabel");
                    continue;
                }
                if (atKw("default")) {
                    next();
                    // 锚在 `default` 上(ECJ 同)
                    // Anchored on `default`, as in ECJ.
                    if (!eat(":")) insertDiag(":", "SwitchLabel");
                    continue;
                }
                int before = p;
                statementInto(n);
                if (p == before) next();
            }
            expect("}", "SwitchStatement");
            n.end = cur().start;
            return n;
        }
        if (atKw("synchronized")) {
            next();
            parenthesized(n, "SynchronizedStatement");
            block(n);
            n.end = cur().start;
            return n;
        }
        if (atKw("return")) {
            next();
            if (!at(";")) expression();
            expect(";", "ReturnStatement");
            n.end = cur().start;
            return n;
        }
        if (atKw("throw")) {
            next();
            expression();
            expect(";", "ThrowStatement");
            n.end = cur().start;
            return n;
        }
        if (atKw("break") || atKw("continue")) {
            next();
            if (atIdent()) next();
            else if (cur().kind == NUM) reportDelete();
            expect(";", "BreakStatement");
            n.end = cur().start;
            return n;
        }
        if (atKw("assert")) {
            next();
            expression();
            if (eat(":")) expression();
            expect(";", "AssertStatement");
            n.end = cur().start;
            return n;
        }
        if (atIdent() && la(1).is(":")) { // 标签语句 / Label statement.
            next();
            next();
            statementInto(n);
            n.end = cur().start;
            return n;
        }
        // 局部变量声明 或 表达式语句
        // A local variable declaration or an expression statement.
        errorInStatement = false;
        declarationOrExpression(n);
        // 并置的两个"表达式开头"且词法相邻(中间无任何分隔符) -> 坏 token 序列, 删掉后一个。
        // 判据取自 ECJ: `long v = 60x1FL;` 划 `x1FL`(相邻); `int a = 1 b = 2;` 与
        // `int a = 1\n System.out.println(a);` 都在 `1` 上补 ";"(有分隔符) —— 即"缺语句分隔符"
        // 与"坏 token 序列"是两回事, 不能用同一条规则糊过去。
        // Two adjacent expression starts with no separator between them form a bad token
        // sequence, and the second one is deleted.
        // The criterion follows ECJ: `long v = 60x1FL;` marks `x1FL` (adjacent), while
        // `int a = 1 b = 2;` and `int a = 1\n System.out.println(a);` both insert ";" on `1` since
        // a separator exists. A missing statement separator and a bad token sequence are different
        // problems and cannot share one rule.
        while (startsPrimary(cur()) && !at(";") && !at("}") && !atEof() && adjacentToPrev()) {
            reportDelete();
        }
        if (at(";")) next();
        else if (at(")") || at("]")) {
            // 多余的闭合符号(`m());` / `new int[2]]`): ECJ 划该符号并报 delete this token,
            // 而不是在"上一个 token"上补分号(那会把波浪线划到前一个括号上)。
            // A surplus closer (`m());`, `new int[2]]`): ECJ marks that symbol and reports delete
            // this token instead of inserting a semicolon on the previous token, which would put
            // the squiggle on the previous bracket.
            reportDelete();
        } else if (errorInStatement) {
            syncStatementEnd();     // 已报过错: 静默收尾, 不再追加级联诊断 / Silent finish; no cascades.
        } else {
            // 缺 `;`: 报在"未完成结构的最后一个 token"上, 并把插入的 `;` 视为已消费 ——
            // 当前 token 就是下一条语句的开头, 不做任何吞并。
            // 同步不能吞并后续结构：`long sum = 0` 之后的 `for (...) {`、`if (...) {`、`continue;`
            // 一路吞到第一个 `;`, 会导致花括号错配、方法体提前结束。
            // Missing `;`: report on the last token of the unfinished structure and treat the
            // inserted `;` as consumed, so the current token starts the next statement and nothing
            // is swallowed.
            // Synchronization must not swallow later structure: swallowing from `long sum = 0`
            // through `for (...) {`, `if (...) {` and `continue;` to the first `;` mismatches
            // braces and ends the method body early.
            insertDiag(";", "BlockStatements");
        }
        n.end = cur().start;
        return n;
    }

    /**
     * 局部变量声明与表达式语句的区分: 依据是语法形态(类型+标识符+[=,;])
     * Distinguish a local variable declaration from an expression statement by syntactic shape:
     * a type, an identifier and then `=`, `,` or `;`.
     */
    private void declarationOrExpression(Node n) {
        if ((atIdent() || isPrimitive(cur()) || atKw("final") || at("@")) && looksLikeLocalDecl()) {
            modifiers();
            typeRef();
            if (atIdent()) { n.name = cur().text; next(); }
            else if (cur().kind == NUM) {
                diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                        + "\", delete this token"));
                next();
            }
            arrayDims();
            if (at("==")) {
                Tok eqeq = cur();
                diags.add(new Diag(eqeq.start, eqeq.end,
                        "Syntax error on token \"==\", = expected"));
                next();
                if (!canStartExpression(cur())) needOperand(eqeq);
                else expression();
            } else if (at("=")) {
                Tok eq = cur();
                next();
                if (!canStartExpression(cur())) needOperand(eq);
                else expression();
            }
            while (eat(",")) {
                if (atIdent()) next();
                if (at("==")) {
                    Tok eqeq = cur();
                    diags.add(new Diag(eqeq.start, eqeq.end,
                            "Syntax error on token \"==\", = expected"));
                    next();
                    if (!canStartExpression(cur())) needOperand(eqeq);
                    else expression();
                } else if (at("=")) {
                    Tok eq = cur();
                    next();
                    if (!canStartExpression(cur())) needOperand(eq);
                    else expression();
                }
            }
            return;
        }
        expression();
    }

    /**
     * 前瞻: 语句位置是否是局部类型声明(`[修饰符/注解] class|interface|enum`)。
     * `final int x = 1;` 这类局部变量声明不会被误判 —— 修饰符之后必须是类型声明关键字。
     * Look ahead for a local type declaration in statement position (`[modifiers/annotations]
     * class|interface|enum`).
     * A local variable declaration such as `final int x = 1;` is never misread, because a type
     * declaration keyword must follow the modifiers.
     */
    private boolean localTypeDeclAhead() {
        Tok t = toks.get(Math.min(skipLocalModifiers(p), toks.size() - 1));
        return t.kind == KW && (t.is("class") || t.is("interface") || t.is("enum"));
    }

    /**
     * 跳过局部声明前的修饰符与注解(可带实参), 返回其后的下标
     * Skip the modifiers and annotations before a local declaration, annotations with arguments
     * included, and return the index after them.
     */
    private int skipLocalModifiers(int i) {
        int guard = 0;
        while (i < toks.size() && guard++ < 64) {
            Tok t = toks.get(i);
            if (t.is("@")) {
                i++;
                if (i < toks.size() && toks.get(i).isIdent()) i++;
                if (i < toks.size() && toks.get(i).is("(")) {
                    int depth = 0;
                    while (i < toks.size()) {
                        if (toks.get(i).is("(")) depth++;
                        else if (toks.get(i).is(")")) { depth--; i++; if (depth == 0) break; continue; }
                        i++;
                    }
                }
                continue;
            }
            if (t.kind == KW && (t.is("final") || t.is("abstract") || t.is("strictfp")
                    || t.is("static"))) { i++; continue; }
            return i;
        }
        return i;
    }

    /**
     * 前瞻: `Type :` 形态(for-each 缺变量名)
     * Look ahead for the `Type :` shape of a for-each header that has no variable name.
     */
    private boolean colonFollowsType() {
        if (!(atIdent() || isPrimitive(cur()) || atKw("final"))) return false;
        int i = p;
        if (toks.get(i).is("final")) i++;
        if (i >= toks.size()) return false;
        Tok t = toks.get(i);
        if (!(t.isIdent() || isPrimitive(t))) return false;
        i++;
        int guard = 0;
        while (i < toks.size() && guard++ < 64) {
            Tok u = toks.get(i);
            if (u.is("<")) {
                // 实参表没闭合时(如 `List<String x = null;`), 退回表达式路径会把缺 `>` 的诊断变成
                // "insert ; to complete BlockStatements" —— 位置碰巧相同、措辞却是错的。这里仍按声明形态
                // 处理, 缺 `>` 由 typeRef/typeArguments 按 ECJ 口径报。
                // With an unclosed argument list (`List<String x = null;`) the expression path
                // reports "insert ; to complete BlockStatements", which lands in the same place but
                // with the wrong wording.
                // The declaration shape is kept here, and typeRef/typeArguments report the missing
                // `>` as ECJ does.
                int nameIdx = unclosedGenericName(i);
                if (nameIdx >= 0) { i = nameIdx; break; }
                i = skipGeneric(i);
                continue;
            }
            if (u.is("[")) {
                if (i + 1 < toks.size() && toks.get(i + 1).is("]")) { i += 2; continue; }
                return false;
            }
            if (u.is(".") && i + 1 < toks.size() && toks.get(i + 1).isIdent()) { i += 2; continue; }
            break;
        }
        return i < toks.size() && toks.get(i).is(":");
    }

    /**
     * 消费一个类型形态(含泛型/数组/限定名)
     * Consume one type shape, including generics, arrays and qualified names.
     */
    private void consumeTypeShape() {
        modifiers();
        typeRef();
        while (at("[") && la(1).is("]")) { next(); next(); }
    }

    /**
     * 前瞻判定: 形如 `Type name` 或 `Type name =` 或 `Type[] name` 或 `final Type name`
     * Look ahead for a shape such as `Type name`, `Type name =`, `Type[] name` or
     * `final Type name`.
     */
    private boolean looksLikeLocalDecl() {
        int i = skipLocalModifiers(p);
        Tok t = toks.get(Math.min(i, toks.size() - 1));
        if (!(t.isIdent() || isPrimitive(t))) return false;
        i++;
        // 泛型与数组
        // Generics and arrays.
        int guard = 0;
        while (i < toks.size() && guard++ < 64) {
            Tok u = toks.get(i);
            if (u.is("<")) {
                // 实参表没闭合时(如 `List<String x = null;`), 退回表达式路径会把缺 `>` 的诊断变成
                // "insert ; to complete BlockStatements" —— 位置碰巧相同、措辞却是错的。这里仍按声明形态
                // 处理, 缺 `>` 由 typeRef/typeArguments 按 ECJ 口径报。
                // With an unclosed argument list (`List<String x = null;`) the expression path
                // reports "insert ; to complete BlockStatements", which lands in the same place but
                // with the wrong wording.
                // The declaration shape is kept here, and typeRef/typeArguments report the missing
                // `>` as ECJ does.
                int nameIdx = unclosedGenericName(i);
                if (nameIdx >= 0) { i = nameIdx; break; }
                i = skipGeneric(i);
                continue;
            }
            if (u.is("[")) {
                // `int[` 缺 `]` 仍然是声明形态(缺的 `]` 交给 arrayDims 报, 与 ECJ 同锚点)
                // A missing `]` after `int[` still counts as the declaration shape; arrayDims
                // reports the missing `]` with the same anchor as ECJ.
                if (i + 1 < toks.size() && toks.get(i + 1).is("]")) { i += 2; continue; }
                i++;
                while (i < toks.size() && toks.get(i).is("[")) i++;
                break;
            }
            if (u.is(".") && i + 1 < toks.size() && toks.get(i + 1).isIdent()) { i += 2; continue; }
            break;
        }
        if (i >= toks.size()) return false;
        Tok name = toks.get(i);
        if (!name.isIdent()) return false;
        Tok after = toks.get(Math.min(i + 1, toks.size() - 1));
        // for-each 语法: for (T x : xs)
        // for-each syntax: for (T x : xs).
        return after.is("=") || after.is("==") || after.is(";") || after.is(",") || after.is("[")
                || after.is(")") || after.is(":");
    }

    /**
     * `<` 打开的类型实参没有闭合时, 找出声明名下标(否则 -1):
     * 扫到声明边界(`;` `=` `)` `,` `{` `}`)或文件中止时若深度仍 > 0, 则认定它是
     * "缺 `>` 的声明形态", 返回最后出现的标识符(即声明名)。合法代码里语句位置不会出现
     * `标识符 < ...` 且不闭合的写法, 因此不会与表达式混淆。
     * Find the declaration name index when type arguments opened by `<` are never closed, or -1.
     * If the depth is still positive at a declaration boundary (`;` `=` `)` `,` `{` `}`) or at the
     * end of the file, the shape is a declaration missing its `>`, and the last identifier seen,
     * the declaration name, is returned. Legal code never leaves `identifier < ...` unclosed in
     * statement position, so expressions cannot be confused with it.
     */
    private int unclosedGenericName(int i) {
        int depth = 0, guard = 0, lastIdent = -1;
        while (i < toks.size() && guard++ < 256) {
            Tok t = toks.get(i);
            if (t.is("<")) depth++;
            else if (t.is(">")) { depth--; if (depth <= 0) return -1; }
            else if (t.is(">>")) { depth -= 2; if (depth <= 0) return -1; }
            else if (t.is(";") || t.is("=") || t.is(")") || t.is(",") || t.is("{") || t.is("}")
                    || t.isEof()) return lastIdent;
            else if (t.isIdent()) lastIdent = i;
            i++;
        }
        return -1;
    }

    private int skipGeneric(int i) {
        int depth = 0;
        int guard = 0;
        while (i < toks.size() && guard++ < 256) {
            Tok t = toks.get(i);
            if (t.is("<")) depth++;
            else if (t.is(">")) { depth--; i++; if (depth <= 0) return i; continue; }
            else if (t.is(">>")) { depth -= 2; i++; if (depth <= 0) return i; continue; }
            i++;
        }
        return i;
    }

    /**
     * catch (Type name): 按形式参数解析(表达式语法在这里必错)
     * catch (Type name): parsed as a formal parameter, since expression grammar always fails here.
     */
    private void catchParameter(Node owner) {
        expect("(", "CatchClause");
        Node pn = new Node(N_PARAM, cur().start);
        modifiers();
        typeRef();
        while (at("|")) { next(); typeRef(); }   // 多 catch A | B / Multi-catch: A | B.
        if (atIdent()) { pn.name = cur().text; next(); }
        else if (!at(")")) reportUnexpected("Identifier expected");
        pn.end = cur().start;
        owner.children.add(pn);
        expect(")", "CatchClause");
    }

    private void parenthesized(Node owner, String what) {
        if (!at("(")) { reportUnexpected("( expected"); return; }
        Tok open = cur();
        next();
        if (at(")")) {
            needOperand(open);   // 空括号: ECJ 划在 `(` / Empty parentheses: ECJ marks `(`.
            next();
            return;
        }
        expression();
        expect(")", what);
    }

    private void statementInto(Node owner) {
        Node s = statement();
        if (s != null) owner.children.add(s);
    }

    // 表达式
    // Expressions.

    private void expression() { assignment(); }

    private static final String[] ASSIGN_OPS = { "=", "+=", "-=", "*=", "/=", "%=", "&=", "|=",
        "^=", "<<=", ">>=", ">>>=" };

    private void assignment() {
        int start = cur().start;
        conditional();
        for (String op : ASSIGN_OPS) {
            if (at(op)) {
                Tok opTok = cur();
                next();
                if (!canStartExpression(cur())) { needOperand(opTok); return; }
                assignment();
                return;
            }
        }
    }

    private void conditional() {
        binary(0);
        if (at("?")) {
            next();
            if (at(":")) {
                diags.add(new Diag(cur().start, cur().start,
                        "Syntax error, insert \"Expression\" to complete ConditionalExpression"));
            } else {
                expression();
            }
            if (at(":")) next();
            else {
                diags.add(new Diag(cur().start, cur().start,
                        "Syntax error, insert \":\" to complete ConditionalExpression"));
                return;
            }
            expression();
        }
    }

    /**
     * 二元运算优先级(从低到高)
     * Binary operator precedence, from lowest to highest.
     */
    private static final String[][] BINARY = {
        { "||" }, { "&&" }, { "|" }, { "^" }, { "&" }, { "==", "!=" },
        { "<", ">", "<=", ">=", "instanceof" }, { "<<", ">>", ">>>" },
        { "+", "-" }, { "*", "/", "%" }
    };

    private void binary(int level) {
        if (level >= BINARY.length) { unary(); return; }
        binary(level + 1);
        int guard = 0;
        while (!atEof() && guard++ < 100000) {
            String matched = null;
            for (String op : BINARY[level]) {
                if ("instanceof".equals(op)) {
                    if (atKw("instanceof")) matched = op;
                } else if (at(op)) {
                    matched = op;
                }
                if (matched != null) break;
            }
            if (matched == null) return;
            Tok opTok = cur();
            next();
            if ("instanceof".equals(matched)) {
                if (cur().kind == NUM) { needOperand(opTok); return; }
                typeRef();
            } else {
                if (!canStartExpression(cur())) { needOperand(opTok); return; }
                binary(level + 1);
            }
        }
    }

    private void unary() {
        int guard = 0;
        while (!atEof() && guard++ < 64) {
            if (at("+") || at("-") || at("!") || at("~")) {
                // 语法上下文: `* *` 之类并置 -> 首个运算符后必须是表达式
                // Syntax context: two adjacent operators such as `* *` require an expression after
                // the first one.
                next();
                if (isBinopStart(cur())) {
                    // `a * * b` / `a + + ;`: 真正多余的是后一个运算符(ECJ 锚它也在此)
                    // In `a * * b` and `a + + ;` the surplus operator is the second one, where ECJ
                    // anchors too.
                    diags.add(new Diag(cur().start, cur().end, "Syntax error on token \""
                            + cur().text + "\", delete this token"));
                }
                continue;
            }
            if (at("++") || at("--")) { next(); continue; }
            break;
        }
        postfix();
    }

    private boolean isBinopStart(Tok t) {
        if (t.kind != OP) return false;
        String[] ops = { "*", "/", "%", "+", "-", "&", "|", "^", "<", ">", "=", "==", "&&", "||" };
        for (String s : ops) if (t.is(s)) return true;
        return false;
    }

    private void postfix() {
        primary();
        int guard = 0;
        while (!atEof() && guard++ < 100000) {
            if (at(".")) {
                Tok dot = cur();
                next();
                // 显式类型实参: Collections.<String>emptyList()
                // Explicit type arguments: Collections.<String>emptyList().
                if (at("<")) typeArguments();
                if (atIdent()) { next(); continue; }
                if (atKw("class") || atKw("this") || atKw("super") || atKw("new")) { next(); continue; }
                // `.` 后必须有名字(ECJ: 划在点上)
                // A name must follow the dot; ECJ marks the dot.
                needOperand(dot);
                return;
            }
            if (at("::")) {
                // 方法引用 `Type::name` / `expr::name`(合法写法, 之前整类没实现 ->
                // 字段初始化器与语句位置的 `T::m` 都被当成两个表达式并置而误报)
                // A method reference `Type::name` or `expr::name` is a legal form.
                // Without this branch, `T::m` in field initializers and statements is read as two
                // adjacent expressions and reported.
                Tok cc = cur();
                next();
                // 显式类型实参: `T::<String>m`
                // Explicit type arguments: `T::<String>m`.
                if (at("<")) typeArguments();
                if (atIdent() || atKw("new") || atKw("super") || atKw("this")) { next(); continue; }
                diags.add(new Diag(cc.start, cc.end,
                        "Syntax error, insert \"IdentifierOrNew\" to complete Expression"));
                errorInStatement = true;
                return;
            }
            if (at("[") ) {
                next();
                if (!at("]")) {
                    expression();
                } else {
                    // `a[]`: ECJ 划在 `]` 上(不是零宽), 消息同 ECJ 的补全句式
                    // `a[]`: ECJ marks the `]` rather than a zero-width point, using ECJ's insert
                    // wording.
                    diags.add(new Diag(cur().start, cur().end,
                            "Syntax error, insert \"Expression\" to complete ArrayAccess"));
                }
                expect("]", "ArrayAccess");
                continue;
            }
            if (at("(")) { arguments(null); continue; }
            if (at("++") || at("--")) { next(); continue; }
            break;
        }
    }

    private void primary() {
        Tok t = cur();
        if (t.isEof()) {
            diags.add(new Diag(t.start, t.start,
                    "Syntax error, insert \"Expression\" to complete " + context));
            return;
        }
        if (t.kind == NUM || t.kind == STR || t.kind == CHR || t.is("true") || t.is("false")
                || t.is("null")) {
            next();
            return;
        }
        if (t.is("(")) {
            if (looksLikeLambda()) { lambdaExpression(); return; }
            next();
            if (at(")")) {
                diags.add(new Diag(cur().start, cur().start,
                        "Syntax error, insert \"Expression\" to complete ParenthesizedExpression"));
                next();
                return;
            }
            // 强制转型: `( Type ) unary` —— 由语法上下文判定, 并据此定位
            // A cast `( Type ) unary` is decided by syntax context, which also supplies the anchor.
            if (looksLikeCast()) {
                typeRef();
                expect(")", "CastExpression");
                unary();
                return;
            }
            expression();
            expect(")", "ParenthesizedExpression");
            return;
        }
        if (t.is("{")) { // 数组初始化器 / Array initializer.
            next();
            if (!at("}")) {
                expression();
                while (eat(",")) { if (at("}")) break; expression(); }
            }
            expect("}", "ArrayInitializer");
            return;
        }
        if (t.isKw("new")) {
            newExpression();
            return;
        }
        if (t.isKw("this") || t.isKw("super")) {
            next();
            if (at("(")) arguments(null);
            return;
        }
        if (t.isKw("switch")) {
            // switch 表达式(Java 14) 在 1.8 下非法: 语法上下文明确报在 switch 上
            // A switch expression (Java 14) is illegal under 1.8, and the syntax context reports it
            // on switch.
            diags.add(new Diag(t.start, t.end, "Syntax error on token \"" + t.text
                    + "\", delete this token"));
            next();
            return;
        }
        if (t.isIdent()) {
            next();
            // lambda 表达式: ident -> ...
            // lambda: ident -> ...
            if (at("->")) {
                next();
                lambdaBody();
                return;
            }
            return;
        }
        if (t.isKw("void") || isPrimitive(t)) {
            // 表达式位置出现类型关键字(如 `int;`)
            // A type keyword appears in expression position, as in `int;`.
            diags.add(new Diag(t.start, t.end, "Syntax error on token \"" + t.text
                    + "\", delete this token"));
            next();
            return;
        }
        reportUnexpected("Expression expected");
    }

    /**
     * 前瞻: `( params ) ->` 形态(括号形参 lambda)
     * Look ahead for the `( params ) ->` shape of a lambda with parenthesized parameters.
     */
    private boolean looksLikeLambda() {
        int i = p;
        int depth = 0;
        int guard = 0;
        while (i < toks.size() && guard++ < 256) {
            Tok t = toks.get(i);
            if (t.is("(")) depth++;
            else if (t.is(")")) {
                depth--;
                if (depth == 0) {
                    Tok after = toks.get(Math.min(i + 1, toks.size() - 1));
                    return after.is("->");
                }
            } else if (t.is(";") || t.is("{") || t.is("}")) {
                return false;
            }
            i++;
        }
        return false;
    }

    /**
     * lambda: ( params ) -> body ; 形参按形式参数解析(可带类型, 也可只写名字)
     * lambda: ( params ) -> body; the parameters parse as formal parameters, with or without types.
     */
    private void lambdaExpression() {
        expect("(", "LambdaExpression");
        int guard = 0;
        while (!atEof() && !at(")") && guard++ < 4096) {
            if (atIdent() || isPrimitive(cur()) || atKw("final") || at("@")) {
                // 可能是 `name` 或 `Type name`
                // Either `name` or `Type name`.
                int save = p;
                modifiers();
                if ((atIdent() || isPrimitive(cur())) && (la(1).isIdent() || la(1).is("<")
                        || la(1).is("[") || la(1).is("."))) {
                    typeRef();
                } else {
                    p = save;
                }
                if (atIdent()) next();
                else if (at("...")) { next(); if (atIdent()) next(); }
            } else if (at("...")) {
                next();
                if (atIdent()) next();
            } else {
                reportUnexpected("Identifier expected");
            }
            if (!eat(",")) break;
        }
        expect(")", "LambdaExpression");
        if (at("->")) next();
        else insertDiag("->", "LambdaExpression");
        if (at("{")) { block(null); return; }
        expression();
    }

    /**
     * 前瞻: `( Type )` 形态 —— 用于区分强制转型与括号表达式
     * Look ahead for the `( Type )` shape, which separates a cast from a parenthesized expression.
     */
    private boolean looksLikeCast() {
        int i = p;
        int guard = 0;
        while (i < toks.size() && guard++ < 64) {
            Tok t = toks.get(i);
            if (t.is(")")) {
                Tok after = toks.get(Math.min(i + 1, toks.size() - 1));
                return after.kind == IDENT || after.kind == NUM || after.kind == STR
                        || after.kind == CHR || after.is("(") || after.is("this")
                        || after.is("super") || after.is("new") || after.is("!")
                        || after.is("~") || after.is("++") || after.is("--");
            }
            if (t.is("<")) { i = skipGeneric(i); continue; }
            if (t.is("[") && i + 1 < toks.size() && toks.get(i + 1).is("]")) { i += 2; continue; }
            if (t.is(".")) { i++; continue; }
            if (!(t.isIdent() || isPrimitive(t) || t.is("void"))) return false;
            i++;
        }
        return false;
    }

    private void newExpression() {
        next(); // new 表达式 / A new expression.
        if (at("<")) typeArguments();
        // 语法上下文: new 之后必须是类型名 —— 读到数字则定位在该数字(与 ECJ 一致)
        // Syntax context: a type name must follow new, so a digit there anchors on that digit as
        // ECJ does.
        if (cur().kind == NUM) {
            diags.add(new Diag(cur().start, cur().end, "Syntax error on token \"" + cur().text
                    + "\", delete this token"));
            errorInStatement = true;
            // 删掉数字后继续解析类型名(ECJ 的 delete 恢复与此一致)
            // The digit is deleted and the type name is parsed on, matching ECJ's delete recovery.
            next();
        }
        if (!atIdent() && !isPrimitive(cur())) {
            reportUnexpected("Identifier expected");
            return;
        }
        boolean isArray = false;
        if (isPrimitive(cur())) {
            next();
        } else {
            qualifiedName();
        }
        while (at("[") && la(1).is("]")) { next(); next(); isArray = true; }
        // new int[3] / new int[1][] (首维之后允许空维: 合法写法)
        // new int[3] and new int[1][], where empty dimensions after the first are legal.
        if (at("[")) {
            while (at("[")) {
                next();
                if (!at("]")) expression();
                expect("]", "ArrayAllocation");
            }
            while (at("[") && la(1).is("]")) { next(); next(); }
            if (at("{")) arrayInitializer();
            return;
        }
        // new String[] { ... } —— 数组初始化器, 不是类体
        // new String[] { ... } is an array initializer, not a class body.
        if (isArray) {
            if (at("{")) arrayInitializer();
            return;
        }
        if (at("(")) arguments(null);
        // 匿名类体
        // An anonymous class body.
        if (at("{")) typeBody(new Node(N_TYPE, cur().start), false);
    }

    /**
     * 数组初始化器 { a, b, { c } }
     * Array initializer { a, b, { c } }.
     */
    private void arrayInitializer() {
        expect("{", "ArrayInitializer");
        if (!at("}")) {
            initializerElement();
            while (eat(",")) { if (at("}")) break; initializerElement(); }
        }
        expect("}", "ArrayInitializer");
    }

    private void initializerElement() {
        if (at("{")) { arrayInitializer(); return; }
        expression();
    }

    private void lambdaBody() {
        if (at("{")) { block(null); return; }
        expression();
    }
}
