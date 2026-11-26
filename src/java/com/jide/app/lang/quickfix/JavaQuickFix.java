package com.jide.app.lang.quickfix;

import com.jide.app.lang.JavaLexer;
import com.jide.app.lang.JavaParser;
import com.jide.app.lang.TypeNames;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import com.jide.app.lang.ecj.EcjResolveCore;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.project.ProjectSourceModel;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.HashMap;
import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JavaQuickFix {
    private JavaQuickFix() { }

    public enum Kind { IMPORT, DELETE, INSERT, REPLACE }

    public static final class Fix {
        public final String title;
        /**
         * 展示层直接使用动作、详情和种类，不解析本地化标题。
         * The presentation layer uses the action, details and kind directly and never parses a
         * localized title.
         */
        public final Kind kind;
        public final String actionLabel;
        public final String detail;
        public final String expectedSource;
        public final int cursorOffset;
        private final String replacement;

        private Fix(Kind kind, String actionLabel, String detail, String title,
                String source, int start, int end, String text, int caret) {
            this.title = title;
            this.kind = kind;
            this.actionLabel = actionLabel;
            this.detail = detail;
            this.expectedSource = source;
            this.replacement = source.substring(0, start) + text + source.substring(end);
            this.cursorOffset = Math.max(0, Math.min(caret, replacement.length()));
        }

        /**
         * 返回完整新源码，供编辑器以一次可撤销编辑应用；旧快照不可应用。
         * Returns the complete new source so the editor applies it as one undoable edit; a stale
         * snapshot cannot be applied.
         */
        public String apply(String currentSource) {
            return expectedSource.equals(currentSource) ? replacement : null;
        }
    }

    private static final Pattern INSERT = Pattern.compile(
            "^Syntax error, insert \"([^\"]+)\" to complete .+$");
    private static final Pattern EXPECTED_AFTER = Pattern.compile(
            "^Syntax error on token \"[^\"]*\", ([;\\)\\]}>:]) expected after this token$");
    private static final Pattern EXPECTED_REPLACE = Pattern.compile(
            "^Syntax error on token \"([^\"]*)\", ([;\\)\\]}>:=]) expected$");

    public static List<Fix> find(String source, int startOffset, int endOffset,
            String diagnosticMessage, String[] classpathRoots) {
        return find(source, startOffset, endOffset, diagnosticMessage, classpathRoots,
                null, null, EcjCompletionCore.Cancel.NEVER);
    }

    /**
     * 用诊断所用的同一份不可变工作副本校验修正结果。
     * Validate corrections against the same immutable working copies used by diagnostics.
     */
    public static List<Fix> find(String source, int startOffset, int endOffset,
            String diagnosticMessage, String[] classpathRoots, String filePath,
            ProjectSourceModel.Snapshot snapshot, EcjCompletionCore.Cancel cancel) {
        Context context = new Context(filePath, snapshot, cancel);
        if (source == null || startOffset < 0 || endOffset < startOffset
                || endOffset > source.length() || context.cancelled()) {
            return Collections.emptyList();
        }
        List<Fix> out = new ArrayList<Fix>();
        List<JavaLexer.Token> tokens = JavaLexer.tokenize(source);
        String message = diagnosticMessage == null ? "" : diagnosticMessage.trim();

        // 词法器确认的非法字符才能直接删除；绝不把普通语义错误转成删除选择区。
        // Only a character the lexer proves illegal may be deleted directly; an ordinary semantic
        // error never turns into deleting the selection.
        for (JavaLexer.Diag d : JavaLexer.analyze(source)) {
            if (context.cancelled()) return Collections.emptyList();
            if (JavaLexer.MSG_BAD_CHAR.equals(d.message)
                    && overlaps(startOffset, endOffset, d.start, d.end)
                    && !protectedRange(tokens, d.start, d.end)) {
                int first = d.start, last = d.end;
                // 不留下孤立 surrogate；补充平面的合法标识符也不因行式词法器局限被删除。
                // No orphan surrogate is left behind, and a legal supplementary-plane identifier is
                // not deleted because of the line lexer's limits.
                if (first > 0 && Character.isLowSurrogate(source.charAt(first))
                        && Character.isHighSurrogate(source.charAt(first - 1))) first--;
                if (last < source.length() && last > first
                        && Character.isHighSurrogate(source.charAt(last - 1))
                        && Character.isLowSurrogate(source.charAt(last))) last++;
                if (last - first == 2 && Character.isSurrogatePair(source.charAt(first),
                        source.charAt(first + 1))
                        && Character.isJavaIdentifierPart(source.codePointAt(first))) continue;
                String fragment = display(source.substring(first, last));
                addUnique(out, new Fix(Kind.DELETE, "删除非法字符", fragment,
                        "删除非法字符「" + fragment + "」", source, first, last, "", first));
            }
        }

        if (message.length() == 0) {
            // 选择菜单没有指定一条诊断时，仅枚举选区实际覆盖的语法错误。
            // When the selection menu names no diagnostic, only the syntax errors the selection
            // actually covers are enumerated.
            for (EcjDiagnosticsCore.Entry d : EcjDiagnosticsCore.analyze(source)) {
                if (context.cancelled()) return Collections.emptyList();
                if (overlaps(startOffset, endOffset, d.start, d.end)) {
                    syntaxFixes(source, tokens, d.start, d.end, d.message, out, context);
                }
            }
        } else {
            syntaxFixes(source, tokens, startOffset, endOffset, message, out, context);
            if (unresolvedName(message)) {
                importFixes(source, tokens, startOffset, endOffset, classpathRoots, out, context);
            }
        }
        return context.cancelled() ? Collections.<Fix>emptyList() : out;
    }

    private static final class Context {
        final String filePath;
        final ProjectSourceModel.Snapshot snapshot;
        final EcjCompletionCore.Cancel cancel;
        Context(String filePath, ProjectSourceModel.Snapshot snapshot, EcjCompletionCore.Cancel cancel) {
            this.filePath = ProjectSourceModel.normalizePath(filePath);
            this.snapshot = snapshot;
            this.cancel = cancel == null ? EcjCompletionCore.Cancel.NEVER : cancel;
        }
        boolean cancelled() { return Thread.currentThread().isInterrupted() || cancel.isCancelled(); }
        EcjResolveCore.Result resolve(String source, String[] roots) {
            if (cancelled()) return null;
            return EcjResolveCore.resolve(source, roots, filePath,
                    snapshot == null ? null : snapshot.withCurrentSource(filePath, source), cancel);
        }
    }

    private static void syntaxFixes(String source, List<JavaLexer.Token> tokens,
            int start, int end, String message, List<Fix> out, Context context) {
        if (context.cancelled() || message == null || splitsCodePoint(source, start) || splitsCodePoint(source, end)) return;
        List<EcjDiagnosticsCore.Entry> before = EcjDiagnosticsCore.analyze(source);
        // 重新检查当前快照，防止后台诊断位置已经过时或错误恢复的摘要被当作操作指令。
        // Recheck the current snapshot so a stale background diagnostic position or a summary
        // produced by recovery is never taken as an instruction.
        boolean present = false;
        for (EcjDiagnosticsCore.Entry d : before) {
            if (d.start == start && d.end == end && d.message.equals(message)) {
                present = true;
                break;
            }
        }
        // 显示层会将 ECJ 笼统恢复消息细化为自身语法器的精确消息。
        // The presentation layer refines ECJ's generic recovery message into its own syntax
        // parser's precise message.
        if (!present) for (EcjDiagnosticsCore.Entry d : JavaParser.problems(source)) {
            if (d.start == start && d.end == end && d.message.equals(message)) {
                present = true;
                break;
            }
        }
        if (!present) return;

        String selected = source.substring(start, end);
        if ((message.startsWith("Syntax error on token ")
                    || message.startsWith("Invalid token "))
                && message.endsWith(", delete this token") && end > start
                && selected.length() <= 64 && !hasNewline(selected)
                && !protectedRange(tokens, start, end)) {
            // 编译器明确指明一个 token；字符串、注释或整段语句均不作为删除操作。
            // The compiler points at a single token; a string, a comment or a whole statement is
            // never the target of a deletion.
            if (singleTokenOrFragment(tokens, start, end)) {
                offerSyntax(out, new Fix(Kind.DELETE, "删除错误字符", display(selected),
                        "删除错误字符「" + display(selected) + "」",
                        source, start, end, "", start), before.size(), context);
            }
        } else if (message.equals("Syntax error on tokens, delete these tokens")
                && selected.length() <= 12 && onlyPunctuation(selected)
                && !protectedRange(tokens, start, end)) {
            offerSyntax(out, new Fix(Kind.DELETE, "删除多余符号", display(selected),
                    "删除多余符号「" + display(selected) + "」",
                    source, start, end, "", start), before.size(), context);
        }

        Matcher insert = INSERT.matcher(message);
        Matcher after = EXPECTED_AFTER.matcher(message);
        String punctuation = insert.matches() ? insert.group(1)
                : after.matches() ? after.group(1) : null;
        if (punctuation != null && safeInsertion(punctuation) && tokenEnd(tokens, end)) {
            offerSyntax(out, new Fix(Kind.INSERT, "补全缺失符号", punctuation,
                    "补全「" + punctuation + "」", source, end, end,
                    punctuation, end + punctuation.length()), before.size(), context);
            // 未闭合的类/方法报错经常定位在左花括号；不能在它后面立即插入右括号。
            // An unclosed class or method is often reported on the opening brace, and a closing
            // brace must not be inserted right after it.
            if ("}".equals(punctuation) && unmatchedBrace(tokens, source)
                    && end < source.length()) {
                String nl = newline(source);
                String tail = source.endsWith("\n") || source.endsWith("\r") ? "}" : nl + "}";
                offerSyntax(out, new Fix(Kind.INSERT, "补全文件末尾括号", "}",
                        "补全文件末尾的「}」", source, source.length(),
                        source.length(), tail, source.length() + tail.length()), before.size(), context);
            }
        }
        Matcher replace = EXPECTED_REPLACE.matcher(message);
        if (replace.matches() && replace.group(1).equals(selected)
                && onlyPunctuation(selected) && !selected.equals(replace.group(2))
                && !protectedRange(tokens, start, end)) {
            String wanted = replace.group(2);
            offerSyntax(out, new Fix(Kind.REPLACE, "替换错误符号", display(selected) + " → " + wanted,
                    "将「" + display(selected) + "」改为「" + wanted + "」",
                    source, start, end, wanted, start + wanted.length()), before.size(), context);
        }
    }

    private static void offerSyntax(List<Fix> out, Fix fix, int previousCount, Context context) {
        if (context.cancelled()) return;
        // 只接受减少真实编译器语法错误的候选，避免恢复诊断导致的破坏性删改。
        // Only candidates that reduce real compiler syntax errors are accepted, so recovery
        // diagnostics never cause destructive edits.
        if (EcjDiagnosticsCore.analyze(fix.replacement).size() < previousCount && !context.cancelled()) {
            addUnique(out, fix);
        }
    }

    private static void importFixes(String source, List<JavaLexer.Token> tokens,
            int start, int end, String[] roots, List<Fix> out, Context context) {
        if (context.cancelled()) return;
        JavaLexer.Token nameToken = diagnosedIdentifier(tokens, start, end);
        if (nameToken == null) return;
        // foo.Missing 和 import foo.Missing 不应靠新增另一个 import 来掩盖包名错误。
        // A package name error in foo.Missing or import foo.Missing must not be masked by adding
        // another import.
        JavaLexer.Token previous = previousCodeToken(tokens, start);
        if (previous != null && ".".equals(text(source, previous))) return;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source);
        if (unit == null) return;
        Header header = headerOf(unit, tokens, source);
        if (header == null || start <= header.lastDeclarationEnd) return;
        String simple = text(source, nameToken);
        if (declaresType(unit.types, simple)) return;
        for (String imported : header.singles) {
            // 不新增与已显式导入类型重名的 import，也不重复导入。
            // Add no import whose simple name clashes with an explicitly imported type, and never
            // duplicate an existing import.
            if (simple.equals(TypeNames.simpleOf(imported))) return;
        }
        ProjectClasspath cp = ProjectClasspath.open(roots);
        if (cp == null) return;
        // 同包、通配符、类型参数可能已能解析；旧语义消息不应触发一个冲突的新 import。
        // Same-package, wildcard and type-parameter resolution may already succeed, so an old
        // semantic message must not trigger a clashing new import.
        EcjResolveCore.Result resolved = context.resolve(source, roots);
        if (resolved == null || resolved.compilationResult == null) return;
        boolean stillUnresolved = false;
        for (EcjDiagnosticsCore.Entry d : EcjResolveCore.semanticProblems(resolved, source)) {
            // ECJ 将静态类型接收者报为 variable/name 错误（Widget.COUNT、Widget.run()）。
            // 普通变量与方法名没有类型接收者结构，不因存在同名类而提供 import。
            // ECJ reports a static type receiver as a variable/name error (Widget.COUNT,
            // Widget.run()).
            // A plain variable or method name has no type-receiver structure, so no import is
            // offered merely because a class of that name exists.
            if (d.start == start && d.end == end && unresolvedName(d.message)
                    && (unresolvedType(d.message) || followedByDot(source, tokens, nameToken))) {
                stillUnresolved = true;
                break;
            }
        }
        if (!stillUnresolved) return;
        Set<String> names = new HashSet<String>(cp.classNames());
        names.addAll(cp.sourceTypeNames());
        Map<String, Boolean> workingTypes = workingTypes(context, source, header.packageName);
        if (context.cancelled()) return;
        names.addAll(workingTypes.keySet());
        List<String> candidates = new ArrayList<String>();
        for (String fqn : names) {
            if (context.cancelled()) return;
            if (!simple.equals(TypeNames.simpleOf(fqn)) || fqn.indexOf('$') >= 0) continue;
            String pkg = TypeNames.packageOf(fqn);
            if (pkg.length() == 0 || pkg.equals(header.packageName) || pkg.equals("java.lang")
                    || header.wildcards.contains(pkg)) continue;
            if (workingTypes.containsKey(fqn)) {
                if (!workingTypes.get(fqn).booleanValue()) continue;
            } else if (cp.isSourceType(fqn)) {
                if (!cp.isSourceTypeVisible(fqn, header.packageName)) continue;
            } else {
                ClassFileReader reader = cp.readClass(fqn);
                if (reader == null || (reader.getModifiers() & ClassFileConstants.AccPublic) == 0) continue;
            }
            candidates.add(fqn);
        }
        Collections.sort(candidates);
        // 项目源码候选优先，但歧义时每个操作都显示全名，由用户选定。
        // Project source candidates come first, yet in an ambiguous case every action shows the
        // full name and the user chooses.
        List<String> ordered = new ArrayList<String>();
        for (String name : candidates) if (cp.isSourceType(name) || workingTypes.containsKey(name)) ordered.add(name);
        for (String name : candidates) if (!cp.isSourceType(name) && !workingTypes.containsKey(name)) ordered.add(name);
        for (String fqn : ordered) {
            if (context.cancelled()) return;
            ImportEdit edit = importEdit(source, tokens, header, fqn);
            if (edit != null) {
                Fix fix = new Fix(Kind.IMPORT, "导入类", fqn, "导入 " + fqn,
                        source, edit.offset, edit.offset, edit.text,
                        nameToken.end + (edit.offset <= nameToken.end ? edit.text.length() : 0));
                int shift = edit.offset <= nameToken.start ? edit.text.length() : 0;
                if (resolvesImportTarget(fix, roots, nameToken.start + shift,
                        nameToken.end + shift, edit.offset, edit.offset + edit.text.length(),
                        resolved, context)) addUnique(out, fix);
            }
        }
    }

    /**
     * 验证新增 import 确实解决该名称，避免把缺失对象、类型参数或冲突当作类导入。
     * Verify that the new import really resolves the name, so a missing object, a type parameter
     * or a clash is never treated as a class import.
     */
    private static boolean resolvesImportTarget(Fix fix, String[] roots, int start, int end,
            int importStart, int importEnd, EcjResolveCore.Result before, Context context) {
        if (context.cancelled()) return false;
        EcjResolveCore.Result after = context.resolve(fix.replacement, roots);
        if (after == null || after.compilationResult == null) return false;
        if (EcjResolveCore.syntaxProblems(after.compilationResult, fix.replacement).size()
                > EcjResolveCore.syntaxProblems(before.compilationResult, fix.expectedSource).size()) {
            return false;
        }
        for (EcjDiagnosticsCore.Entry d : EcjResolveCore.semanticProblems(after, fix.replacement)) {
            if (d.message.startsWith("The import ")
                    && overlaps(importStart, importEnd, d.start, d.end)) return false;
            if (overlaps(start, end, d.start, d.end)
                    && (unresolvedName(d.message) || d.message.contains("ambiguous")
                    || d.message.contains("not visible")
                    || d.message.contains("Cannot make a static reference"))) return false;
        }
        return !context.cancelled();
    }

    /**
     * 包含未保存的同级文件中新引入或可见性发生变化的类型。
     * Include types introduced or whose visibility changed in an unsaved sibling.
     */
    private static Map<String, Boolean> workingTypes(Context context, String source, String fromPackage) {
        Map<String, Boolean> types = new HashMap<String, Boolean>();
        if (context.snapshot == null) return types;
        ProjectSourceModel.Snapshot snapshot = context.snapshot.withCurrentSource(context.filePath, source);
        for (Map.Entry<String, String> entry : snapshot.sources().entrySet()) {
            if (context.cancelled()) return types;
            if (!entry.getKey().endsWith(".java")) continue;
            CompilationUnitDeclaration parsed = EcjDiagnosticsCore.parseAst(entry.getValue());
            if (parsed == null || parsed.types == null) continue;
            String pkg = parsed.currentPackage == null ? "" : dotted(parsed.currentPackage.tokens);
            String fileName = new File(entry.getKey()).getName();
            for (TypeDeclaration declaration : parsed.types) {
                if (declaration == null || declaration.name == null || declaration.name.length == 0) continue;
                String simple = new String(declaration.name);
                boolean visible = pkg.equals(fromPackage) || ((declaration.modifiers & ClassFileConstants.AccPublic) != 0
                        && fileName.equals(simple + ".java") && pkg.length() != 0);
                types.put(pkg.length() == 0 ? simple : pkg + "." + simple, Boolean.valueOf(visible));
            }
        }
        return types;
    }

    private static boolean followedByDot(String source, List<JavaLexer.Token> tokens,
            JavaLexer.Token identifier) {
        for (JavaLexer.Token token : tokens) {
            if (token.start < identifier.end || token.kind == JavaLexer.T_COMMENT) continue;
            return ".".equals(text(source, token));
        }
        return false;
    }

    private static final class Header {
        String packageName = "";
        int packageEnd = -1;
        int importEnd = -1;
        int lastDeclarationEnd = -1;
        final Set<String> singles = new HashSet<String>();
        final Set<String> wildcards = new HashSet<String>();
    }

    private static Header headerOf(CompilationUnitDeclaration unit,
            List<JavaLexer.Token> tokens, String source) {
        Header h = new Header();
        if (unit.currentPackage != null) {
            h.packageName = dotted(unit.currentPackage.tokens);
            h.packageEnd = semicolonEnd(tokens, source, unit.currentPackage);
            if (h.packageEnd < 0) return null;
            h.lastDeclarationEnd = h.packageEnd - 1;
        }
        if (unit.imports != null) {
            for (ImportReference imp : unit.imports) {
                if (imp == null) continue;
                int end = semicolonEnd(tokens, source, imp);
                if (end < 0) return null;
                h.importEnd = Math.max(h.importEnd, end);
                h.lastDeclarationEnd = Math.max(h.lastDeclarationEnd, h.importEnd - 1);
                if ((imp.modifiers & ClassFileConstants.AccStatic) != 0) continue;
                String name = dotted(imp.tokens);
                if ((imp.bits & org.eclipse.jdt.internal.compiler.ast.ASTNode.OnDemand) != 0) {
                    h.wildcards.add(name);
                } else h.singles.add(name);
            }
        }
        return h;
    }

    private static int semicolonEnd(List<JavaLexer.Token> tokens, String source,
            ImportReference declaration) {
        // ECJ 的 declarationSourceEnd 包含行尾注释；词法 token 给出真实语句分号。
        // ECJ's declarationSourceEnd includes a trailing comment; the lexical token supplies the
        // real statement semicolon.
        for (JavaLexer.Token t : tokens) {
            if (t.start < declaration.declarationSourceStart) continue;
            if (t.start > declaration.declarationSourceEnd) break;
            if (t.kind == JavaLexer.T_OP && ";".equals(text(source, t))) return t.end;
        }
        return -1;
    }

    public static final class ImportEdit {
        public final int offset;
        public final String text;
        ImportEdit(int offset, String text) { this.offset = offset; this.text = text; }
    }

    /**
     * 规划一条 import，不改动源码、不重排 import，也不解析类路径。
     * Plan one import without changing source, reorganizing imports, or resolving a classpath.
     */
    public static ImportEdit importEdit(String source, String fqn, int referenceOffset) {
        if (source == null || fqn == null || fqn.indexOf('.') <= 0) return null;
        List<JavaLexer.Token> tokens = JavaLexer.tokenize(source);
        if (referenceOffset >= 0 && protectedRange(tokens, referenceOffset,
                Math.min(source.length(), referenceOffset + 1))) return null;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(source);
        if (unit == null) return null;
        Header header = headerOf(unit, tokens, source);
        if (header == null || (referenceOffset >= 0 && referenceOffset <= header.lastDeclarationEnd)
                || header.singles.contains(fqn)
                || header.wildcards.contains(TypeNames.packageOf(fqn))
                || header.packageName.equals(TypeNames.packageOf(fqn))
                || "java.lang".equals(TypeNames.packageOf(fqn))) return null;
        return importEdit(source, tokens, header, fqn);
    }

    private static ImportEdit importEdit(String source, List<JavaLexer.Token> tokens,
            Header h, String fqn) {
        String nl = newline(source);
        String statement = "import " + fqn + ";";
        int declarationEnd = h.importEnd >= 0 ? h.importEnd : h.packageEnd;
        if (declarationEnd >= 0) {
            // 错误恢复可能生成虚拟 import/package 节点；必须确认真实分号才插入。
            // Recovery can create virtual import or package nodes, so insertion requires a real
            // semicolon.
            if (declarationEnd > source.length() || declarationEnd == 0
                    || source.charAt(declarationEnd - 1) != ';') return null;
            int offset = afterDeclarationLine(source, tokens, declarationEnd);
            if (offset < 0) return null;
            boolean afterNewline = offset > 0 && (source.charAt(offset - 1) == '\n'
                    || source.charAt(offset - 1) == '\r');
            String prefix = afterNewline ? "" : nl;
            if (h.importEnd < 0 && afterNewline) prefix = nl;
            return new ImportEdit(offset, prefix + statement + nl);
        }
        int offset = source.startsWith("\uFEFF") ? 1 : 0;
        // 保留文件头普通注释；类的 Javadoc 留在其声明旁边。
        // Ordinary file-header comments are kept, while a class Javadoc stays next to its
        // declaration.
        for (JavaLexer.Token token : tokens) {
            if (token.end <= offset) continue;
            if (token.kind != JavaLexer.T_COMMENT || source.startsWith("/**", token.start)) break;
            offset = token.end;
        }
        while (offset < source.length() && Character.isWhitespace(source.charAt(offset))) offset++;
        String prefix = offset > 0 && source.charAt(offset - 1) != '\n'
                && source.charAt(offset - 1) != '\r' ? nl : "";
        return new ImportEdit(offset, prefix + statement + nl + nl);
    }

    /**
     * 仅跨过声明同一行的尾注释，不把下一行的类注释吞入 import 区。
     * Step over only a trailing comment on the same line as the declaration, never swallowing a
     * class comment from the next line into the import region.
     */
    private static int afterDeclarationLine(String source, List<JavaLexer.Token> tokens, int end) {
        int pos = end;
        while (pos < source.length()) {
            char c = source.charAt(pos);
            if (c == '\r') return pos + (pos + 1 < source.length() && source.charAt(pos + 1) == '\n' ? 2 : 1);
            if (c == '\n') return pos + 1;
            if (c == ' ' || c == '\t' || c == '\f') { pos++; continue; }
            JavaLexer.Token comment = null;
            for (JavaLexer.Token t : tokens) {
                if (t.start == pos && t.kind == JavaLexer.T_COMMENT) { comment = t; break; }
            }
            if (comment == null) return pos;
            if (source.startsWith("/*", comment.start) && !source.substring(comment.start,
                    comment.end).endsWith("*/")) return -1;
            pos = comment.end;
        }
        return pos;
    }

    private static boolean unresolvedType(String message) {
        return message.contains("cannot be resolved to a type")
                || (message.contains("cannot find symbol") && message.contains("class "));
    }

    private static boolean unresolvedName(String message) {
        return unresolvedType(message) || message.endsWith(" cannot be resolved")
                || message.endsWith(" cannot be resolved to a variable");
    }

    private static boolean declaresType(TypeDeclaration[] types, String simple) {
        if (types == null) return false;
        for (TypeDeclaration type : types) {
            if (type != null && (simple.equals(new String(type.name))
                    || declaresType(type.memberTypes, simple))) return true;
        }
        return false;
    }

    private static String dotted(char[][] tokens) {
        StringBuilder out = new StringBuilder();
        if (tokens != null) for (char[] token : tokens) {
            if (out.length() > 0) out.append('.');
            out.append(token);
        }
        return out.toString();
    }

    private static void addUnique(List<Fix> out, Fix candidate) {
        for (Fix f : out) if (f.replacement.equals(candidate.replacement)) return;
        out.add(candidate);
    }

    private static boolean overlaps(int a, int b, int c, int d) {
        return a == b ? c <= a && a <= d : a < d && c < b;
    }

    private static JavaLexer.Token diagnosedIdentifier(List<JavaLexer.Token> tokens, int start, int end) {
        for (JavaLexer.Token t : tokens) {
            // 诊断可能覆盖整个 qualified/array 类型；真正要导入的是起始标识符。
            // A diagnostic can cover a whole qualified or array type, while the leading identifier
            // is the one to import.
            if (t.start == start && t.end <= end && t.kind == JavaLexer.T_IDENT) return t;
        }
        return null;
    }

    private static JavaLexer.Token previousCodeToken(List<JavaLexer.Token> tokens, int start) {
        JavaLexer.Token last = null;
        for (JavaLexer.Token t : tokens) {
            if (t.start >= start) break;
            if (t.kind != JavaLexer.T_COMMENT) last = t;
        }
        return last;
    }

    private static boolean protectedRange(List<JavaLexer.Token> tokens, int start, int end) {
        for (JavaLexer.Token t : tokens) {
            if ((t.kind == JavaLexer.T_COMMENT || t.kind == JavaLexer.T_STRING || t.kind == JavaLexer.T_CHAR)
                    && overlaps(start, end, t.start, t.end)) return true;
        }
        return false;
    }

    private static boolean singleTokenOrFragment(List<JavaLexer.Token> tokens, int start, int end) {
        for (JavaLexer.Token t : tokens) {
            if (t.start <= start && end <= t.end && t.kind != JavaLexer.T_EOF) return true;
        }
        return false;
    }

    private static boolean tokenEnd(List<JavaLexer.Token> tokens, int end) {
        for (JavaLexer.Token t : tokens) if (t.end == end) return true;
        return false;
    }

    private static boolean unmatchedBrace(List<JavaLexer.Token> tokens, String source) {
        int depth = 0;
        for (JavaLexer.Token t : tokens) if (t.kind == JavaLexer.T_OP) {
            String op = text(source, t);
            if ("{".equals(op)) depth++;
            if ("}".equals(op)) depth--;
            if (depth < 0) return false;
        }
        return depth > 0;
    }

    private static boolean safeInsertion(String text) {
        return ";".equals(text) || ")".equals(text) || "]".equals(text) || "}".equals(text)
                || ">".equals(text) || ">>".equals(text) || ":".equals(text) || ") ;".equals(text);
    }

    private static boolean onlyPunctuation(String text) {
        if (text.length() == 0) return false;
        for (int i = 0; i < text.length(); i++) {
            if (";()[]{}<>:=,.".indexOf(text.charAt(i)) < 0) return false;
        }
        return true;
    }

    private static String text(String source, JavaLexer.Token token) {
        return source.substring(token.start, token.end);
    }

    private static boolean hasNewline(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
    }

    private static boolean splitsCodePoint(String source, int offset) {
        return offset > 0 && offset < source.length()
                && Character.isHighSurrogate(source.charAt(offset - 1))
                && Character.isLowSurrogate(source.charAt(offset));
    }

    private static String newline(String source) {
        int first = source.indexOf('\n');
        return first > 0 && source.charAt(first - 1) == '\r' ? "\r\n" : "\n";
    }

    private static String display(String text) {
        return text.length() > 24 ? text.substring(0, 24) + "…" : text;
    }
}
