package com.jide.app.lang;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.lang.completion.ClasspathTypeIndex;
import com.jide.app.lang.completion.MemberTable;

public final class ReceiverTypes {

    public interface RootTypes {
        /**
         * 局部变量/字段/参数的声明类型文本(源码写法); 无则 null
         * Declared type text of a local variable, field or parameter as written in source,
         * or null when unknown.
         */
        String declaredTypeText(String name);

        /** 该名字是否是类型名(用于静态接收者) / Whether the name is a type name (used for static receivers). */
        boolean isTypeName(String name);
    }

    public static final class Resolved {
        public final JType type;
        // 接收者是类型名(只应取静态成员)
        // The receiver is a type name (static members only).
        public final boolean typeContext;
        // 链上最后一段名字(可为 null)
        // Last segment name on the chain (may be null).
        public final String lastName;

        Resolved(JType type, boolean typeContext, String lastName) {
            this.type = type;
            this.typeContext = typeContext;
            this.lastName = lastName;
        }
    }

    private ReceiverTypes() { }

    /**
     * 解析链文本(如 {@code list.get(0)}、{@code a.b().c}、{@code Math}、{@code arr[0]});
     * 任何一段解析不到即返回 null(不猜)。
     * Resolves the chain text (such as {@code list.get(0)}, {@code a.b().c}, {@code Math} or
     * {@code arr[0]}); returns null when any segment does not resolve (no guessing).
     */
    public static Resolved resolve(ClasspathTypeIndex idx, TypeNames.Context ctx,
            RootTypes roots, String chainText) {
        if (idx == null || chainText == null) return null;
        List<String> segs = splitChain(chainText);
        if (segs.isEmpty()) return null;
        String rootSeg = segs.get(0);
        // 隐式 this 调用等: 交给调用方回退
        // Implicit this call and similar: the caller handles the fallback.
        if (rootSeg.length() == 0 || rootSeg.endsWith(")")) return null;
        // 去掉下标后的名字: arr[0] -> arr
        // Name after stripping the subscript: arr[0] -> arr.
        String root = bareName(rootSeg);
        JType type = null;
        boolean typeContext = false;
        if (roots == null || roots.isTypeName(root)) {
            String fqn = TypeNames.resolve(idx, root, ctx);
            if (fqn != null) {
                type = JType.classType(fqn);
                typeContext = true;
            }
        }
        if (type == null && roots != null) {
            String declared = roots.declaredTypeText(root);
            if (declared != null) {
                JType t = SourceTypeParser.parse(declared);
                type = TypeNames.qualify(idx, t, ctx);
                // 声明类型里的类型变量(如 E)保留为变量, 由成员表按链替换
                // Type variables such as E in the declared type stay variables; the member
                // table substitutes them along the chain.
            }
        }
        // 从第几段开始"逐段求值"(限定名接收者会把前面几段当作类型名吃掉)
        // Segment where step-by-step evaluation starts (a qualified receiver consumes the
        // leading segments as a type name).
        int startSeg = 1;
        if (type == null && idx != null) {
            // 根段既不是类型也不是变量: 试最长前缀是已索引类型。合法 Java 里限定名很常见, 例如
            // `java.util.Collections.sort(...)` —— `java` 只是包名, 但 `java.util.Collections` 是类型;
            // 要求根段本身就是类型的话, 这类调用整体解析失败(补全与参数提示都拿不到候选)。
            // The root segment may be neither a type nor a variable: try the longest prefix that
            // is an indexed type. Qualified names are common in valid Java, for example
            // `java.util.Collections.sort(...)`, where `java` is only a package name but
            // `java.util.Collections` is a type. Requiring the root segment itself to be a type
            // makes such calls fail to resolve entirely (completion and parameter hints both get
            // no candidates).
            StringBuilder prefix = new StringBuilder();
            // 注意上界是 segs.size(): 整条链本身就可能是一个类型名(如 `java.util.Collections` 后面
            // 没有成员段, 链到点号为止), 用 i + 1 < size 会漏掉"最后一段也属于类型名"的情形。
            // Note the upper bound is segs.size(): the whole chain may itself be a type name
            // (such as `java.util.Collections` with no member segment after it, the chain ending
            // at the dot), so i + 1 < size misses the case where the last segment also belongs to
            // the type name.
            for (int i = 0; i < segs.size(); i++) {
                String seg = bareName(segs.get(i));
                if (seg.length() == 0) break;
                if (prefix.length() > 0) prefix.append('.');
                prefix.append(seg);
                String fqn = idx.has(prefix.toString()) ? prefix.toString()
                        : TypeNames.resolve(idx, prefix.toString(), ctx);
                if (fqn != null && idx.has(fqn)) {
                    type = JType.classType(fqn);
                    typeContext = true;
                    startSeg = i + 1;
                }
            }
            if (type == null) return null;
        } else if (type == null) {
            return null;
        }
        if (startSeg == 1) type = applyIndexes(type, rootSeg);
        String lastName = (startSeg == 1) ? root : bareName(segs.get(startSeg - 1));
        for (int i = startSeg; i < segs.size(); i++) {
            String seg = segs.get(i);
            if (seg.length() == 0) return null;
            if (seg.endsWith(")")) {
                int p = seg.indexOf('(');
                String name = seg.substring(0, p);
                int argc = countArgs(seg.substring(p + 1, seg.length() - 1));
                MemberTable.Member m = MemberTable.findMethod(idx, type, name, argc, null);
                if (m == null) return null;
                type = m.type;
                lastName = name;
            } else {
                MemberTable.Member f = MemberTable.findField(idx, type, seg, null);
                if (f == null) return null;
                type = f.type;
                lastName = seg;
            }
            type = applyIndexes(type, seg);
            typeContext = false;
        }
        return new Resolved(type, typeContext, lastName);
    }

    /**
     * 取标识符部分(去掉下标/泛型实参/调用括号)
     * Extracts the identifier part (drops subscripts, generic arguments and call parentheses).
     */
    static String bareName(String seg) {
        int cut = seg.length();
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            if (c == '[' || c == '(' || c == '<') { cut = i; break; }
        }
        return seg.substring(0, cut).trim();
    }

    /** 元素/字段链上的下标: T[] → T / Subscripts on the element/field chain: T[] → T */
    private static JType applyIndexes(JType type, String seg) {
        int idx = seg.indexOf('[');
        if (idx < 0 || type == null) return type;
        JType t = type;
        for (int i = idx; i < seg.length(); i++) {
            if (seg.charAt(i) == '[') t = t.elementType();
        }
        return t;
    }

    /**
     * 按顶层 '.' 切分(括号/尖括号内不切)
     * Splits on the top-level '.' (no split inside parentheses or angle brackets).
     */
    public static List<String> splitChain(String chain) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        int paren = 0, bracket = 0, angle = 0;
        for (int i = 0; i < chain.length(); i++) {
            char c = chain.charAt(i);
            if (c == '(') paren++;
            else if (c == ')') paren--;
            else if (c == '[') bracket++;
            else if (c == ']') bracket--;
            else if (c == '<') angle++;
            else if (c == '>') angle--;
            else if (c == '.' && paren == 0 && bracket == 0 && angle == 0) {
                out.add(cur.toString().trim());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        out.add(cur.toString().trim());
        return out;
    }

    /** 顶层逗号计数(空串为 0 个实参) / Counts top-level commas (an empty string means 0 arguments). */
    public static int countArgs(String args) {
        String s = args.trim();
        if (s.length() == 0) return 0;
        int paren = 0, bracket = 0, angle = 0, n = 1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') paren++;
            else if (c == ')') paren--;
            else if (c == '[') bracket++;
            else if (c == ']') bracket--;
            else if (c == '<') angle++;
            else if (c == '>') angle--;
            else if (c == ',' && paren == 0 && bracket == 0 && angle == 0) n++;
        }
        return n;
    }
}
