package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import com.jide.app.lang.JType;
import com.jide.app.lang.TypeNames;
import com.jide.app.lang.ecj.EcjCompletionCore;

public final class ImportCompletion {

    /** 补全条目: 复用核心的 Entry(文本 + 类别 + 详情) / Items reuse the core Entry (text, kind, details). */
    /**
     * 前缀匹配: caseSensitive=false 时忽略大小写(与代码区同一设置)
     * Prefix match: caseSensitive=false ignores case (the same setting as the code area).
     */
    static boolean startsWith(String s, String prefix, boolean caseSensitive) {
        if (s == null) return false;
        if (prefix == null || prefix.length() == 0) return true;
        if (caseSensitive) return s.startsWith(prefix);
        return s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private ImportCompletion() { }

    public static final class Context {
        // 光标前的点分前缀(不含 import/static 与空白), 例如 "java.ut"
        // Dotted prefix before the cursor, excluding import/static and whitespace, e.g. "java.ut".
        public final String prefix;
        // import static(此时末段是成员名, 需要到类型里找)
        // `import static`: the last segment is a member name, so look inside the type.
        public final boolean isStatic;
        // package 语句(只出包名)
        // `package` statement: package names only.
        public final boolean isPackage;
        Context(String prefix, boolean isStatic, boolean isPackage) {
            this.prefix = prefix;
            this.isStatic = isStatic;
            this.isPackage = isPackage;
        }
    }

    /**
     * 解析光标前的文本, 判断是否在 import/package 语句里; 不是返回 null。
     * Parses the text before the cursor and decides whether it sits in an import/package
     * statement; returns null otherwise.
     *
     * 实现要点: 先取行首那个标识符单词, 只有它完整等于 `import`/`package` 时才按
     * 语句解析; 只是"前缀"(用户正敲到 `i`/`im`/`imp`/…)时直接返回 null。
     * `substring` 在行内容只有 `im` 时会越界抛异常, 而调用方(视图的自动补全触发)没有保护, 直接崩溃。
     * Implementation notes: take the leading identifier word and parse the statement only
     * when it equals `import`/`package` exactly; a plain prefix (the user is still typing
     * `i`/`im`/`imp`/...) returns null immediately. `substring` throws on a line holding
     * only `im`, and the caller (the view's completion trigger) has no guard, so it crashes.
     */
    public static Context contextAt(String lineText, int col) {
        if (lineText == null) return null;
        int c = Math.max(0, Math.min(col, lineText.length()));
        String before = lineText.substring(0, c);
        int w = 0;
        while (w < before.length() && (before.charAt(w) == ' ' || before.charAt(w) == '\t')) w++;
        int wordEnd = w;
        while (wordEnd < before.length()
                && Character.isJavaIdentifierPart(before.charAt(wordEnd))) {
            wordEnd++;
        }
        String word = before.substring(w, wordEnd);
        boolean isImport = "import".equals(word);
        boolean isPackage = "package".equals(word);
        // 含"敲到一半"(im/imp/…)与无关内容
        // Half-typed prefixes (im/imp/...) and unrelated content.
        if (!isImport && !isPackage) return null;
        String rest = before.substring(wordEnd).trim();
        if (isImport) {
            boolean isStatic = rest.startsWith("static") && (rest.length() == 6
                    || !Character.isJavaIdentifierPart(rest.charAt(6)));
            if (isStatic) rest = rest.substring("static".length()).trim();
            for (int i = 0; i < rest.length(); i++) {
                char ch = rest.charAt(i);
                if (!Character.isJavaIdentifierPart(ch) && ch != '.' && ch != '*') return null;
            }
            // 已写通配符: 不再补
            // A wildcard is already written, so nothing is completed.
            if (rest.indexOf('*') >= 0) return null;
            return new Context(rest, isStatic, false);
        }
        for (int i = 0; i < rest.length(); i++) {
            char ch = rest.charAt(i);
            if (!Character.isJavaIdentifierPart(ch) && ch != '.') return null;
        }
        return new Context(rest, false, true);
    }

    /**
     * 正在文件头输入 import 的前缀；已进入类型声明后不提升 import。
     * An import prefix at the head of the file; imports are not promoted once a
     * type declaration begins.
     */
    public static boolean isImportKeywordContext(String source, int cursor) {
        if (source == null || cursor < 1 || cursor > source.length()) return false;
        int start = cursor;
        while (start > 0 && Character.isJavaIdentifierPart(source.charAt(start - 1))) start--;
        String prefix = source.substring(start, cursor);
        if (prefix.length() == 0 || !"import".startsWith(prefix)) return false;
        int line = source.lastIndexOf('\n', start - 1) + 1;
        for (int i = line; i < start; i++) {
            if (!Character.isWhitespace(source.charAt(i))) return false;
        }
        int depth = 0;
        boolean seenType = false;
        for (int i = 0; i < start;) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < start && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < start && source.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < start && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < start && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) i++;
                i = Math.min(start, i + 2);
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < start) {
                    if (source.charAt(i) == '\\') { i = Math.min(start, i + 2); continue; }
                    if (source.charAt(i++) == quote) break;
                }
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int end = i + 1;
                while (end < start && Character.isJavaIdentifierPart(source.charAt(end))) end++;
                if (depth == 0) {
                    String word = source.substring(i, end);
                    if ("class".equals(word) || "interface".equals(word)
                            || "enum".equals(word) || "record".equals(word)) seenType = true;
                }
                i = end;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') depth = Math.max(0, depth - 1);
            i++;
        }
        return depth == 0 && !seenType;
    }

    /**
     * 生成候选。idx 为类路径索引; 返回值按"下一段"去重, 包优先于类(与 IDEA 排布一致),
     * 段内按字母序。
     * Builds the candidates. idx is the classpath index; the result is deduplicated by the
     * next segment, packages before classes (matching IDEA's order), alphabetically inside
     * a segment.
     */
    public static List<EcjCompletionCore.Entry> candidates(Context ctx, ProjectClasspath cp,
            ClasspathTypeIndex idx) {
        return candidates(ctx, cp, idx, false);
    }

    /**
     * @param caseSensitive 与代码区的「补全大小写」设置一致: 关(默认)时 `j` 也能匹配 `JSONObject` / Same as the code area; off ignores case.
     */
    public static List<EcjCompletionCore.Entry> candidates(Context ctx, ProjectClasspath cp,
            ClasspathTypeIndex idx, boolean caseSensitive) {
        return candidates(ctx, cp, idx, caseSensitive, null);
    }

    /**
     * 覆盖层声明替换磁盘上保存的名字，包括重命名与移除。
     * Overlay declarations replace the names saved on disk, including renames and removals.
     */
    public static List<EcjCompletionCore.Entry> candidates(Context ctx, ProjectClasspath cp,
            ClasspathTypeIndex idx, boolean caseSensitive,
            ProjectClasspath.WorkingCopyTypes workingCopies) {
        return candidates(ctx, cp, idx, caseSensitive, workingCopies, CompletionMatching.PREFIX);
    }

    public static List<EcjCompletionCore.Entry> candidates(Context ctx, ProjectClasspath cp,
            ClasspathTypeIndex idx, boolean caseSensitive,
            ProjectClasspath.WorkingCopyTypes workingCopies, String matchMode) {
        List<EcjCompletionCore.Entry> out = new ArrayList<EcjCompletionCore.Entry>();
        if (ctx == null || cp == null) return out;
        String prefix = ctx.prefix;
        int lastDot = prefix.lastIndexOf('.');
        String pkgPart = (lastDot >= 0) ? prefix.substring(0, lastDot + 1) : "";
        String partial = (lastDot >= 0) ? prefix.substring(lastDot + 1) : prefix;

        // import static a.b.C.xxx: 末段是成员名, 到类型 a.b.C 的成员里找
        // import static a.b.C.xxx: last segment is a member name, so search a.b.C's members.
        if (ctx.isStatic && pkgPart.length() > 0) {
            String typeName = pkgPart.substring(0, pkgPart.length() - 1);
            String fqn = TypeNames.fqnType(idx, typeName);
            if (fqn != null && idx != null) {
                for (MemberTable.Member m : MemberTable.members(idx, JType.classType(fqn), null)) {
                    if (m.name == null || m.constructor) continue;
                    if (!m.isStatic()) continue;
                    if (!CompletionMatching.matches(m.name, partial, caseSensitive, matchMode)) continue;
                    // 导入选中的是成员名(含全部重载)，而不是调用方法。Entry.params 在
                    // CodeEditorView 中控制调用插入: 这里保持为 null，同时仍保留返回/字段类型、
                    // 所属类型与静态标记，供补全项的注解使用。
                    // An import selects a member name, including all overloads,
                    // rather than invoking a method. Entry.params controls call
                    // insertion in CodeEditorView: keep it null here while the
                    // return/field type, owner and static flag remain available
                    // for the completion item's annotation.
                    out.add(new EcjCompletionCore.Entry(m.name, EcjCompletionCore.K_MEMBER,
                            m.type == null ? null : m.type.display(),
                            null,
                            0, JType.simpleName(m.declaringType), true)
                                .withPresentationTypes(m.type==null?null:m.type.full(),null));
                }
                return out;
            }
        }

        Set<String> classes = cp.classNames();
        Set<String> packages = cp.packageNames();
        if (workingCopies != null) {
            classes.removeAll(workingCopies.replacedTypes);
            classes.addAll(workingCopies.types.keySet());
            for (String name : workingCopies.types.keySet()) {
                for (int dot = name.lastIndexOf('.'); dot > 0;
                        dot = name.lastIndexOf('.', dot - 1)) packages.add(name.substring(0, dot));
            }
        }
        Set<String> segments = new LinkedHashSet<String>();
        if (!ctx.isStatic) {
            for (String pkg : packages) {
                if (!startsWith(pkg, pkgPart, caseSensitive)) continue;
                String rest = pkg.substring(pkgPart.length());
                int dot = rest.indexOf('.');
                String seg = (dot >= 0) ? rest.substring(0, dot) : rest;
                if (seg.length() == 0 || !CompletionMatching.matches(seg, partial, caseSensitive, matchMode)) continue;
                segments.add(seg);
            }
        }
        for (String cls : classes) {
            if (!startsWith(cls, pkgPart, caseSensitive)) continue;
            String rest = cls.substring(pkgPart.length());
            if (rest.length() == 0) continue;
            // package 语句只出包名
            // A package statement lists package names only.
            if (ctx.isPackage) continue;
            // 类名(嵌套类用 `$`, 补全给外层名)
            // Class name; a nested class uses `$`, so the outer name is completed.
            String seg = rest;
            int dot = seg.indexOf('.');
            if (dot >= 0) seg = seg.substring(0, dot);
            int dollar = seg.indexOf('$');
            if (dollar >= 0) seg = seg.substring(0, dollar);
            if (seg.length() == 0 || !CompletionMatching.matches(seg, partial, caseSensitive, matchMode)) continue;
            if (ctx.isStatic && rest.indexOf('.') < 0 && rest.indexOf('$') < 0
                    && partial.length() > 0) {
                // import static a.b.C|: 还要能补类型名本身
                // import static a.b.C|: the type name itself is also completed.
                segments.add(seg);
                continue;
            }
            // 类型名之后交给成员分支
            // After the type name the member branch handles it.
            if (ctx.isStatic && partial.length() == 0) continue;
            segments.add(seg);
        }
        for (String seg : segments) {
            out.add(new EcjCompletionCore.Entry(seg, EcjCompletionCore.K_TYPE,
                    ctx.isPackage ? "package" : "class"));
        }
        return out;
    }
}
