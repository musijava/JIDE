package com.jide.app.lang;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.lang.completion.ClasspathTypeIndex;

public final class TypeNames {

    public static final class Context {
        // 当前包(默认包为 "")。
        // Current package; empty for the default package.
        public final String packageName;
        // 显式导入的全限定名。
        // Fully qualified names of explicit imports.
        public final List<String> singleImports;
        // 按需导入的包名。
        // Package names of on-demand imports.
        public final List<String> onDemandPackages;
        // 外层类型全名(由内到外)。
        // Enclosing type names, innermost first.
        public final List<String> enclosingTypes;
        // 当前类/方法的类型参数名。
        // Type parameter names of this context.
        public final List<String> typeParams;
        /**
         * 当前文件里声明的类型全名(它们不在类路径上, 但同样有效)。
         * Fully qualified names of types declared in this file; they are not on the classpath
         * but are equally valid.
         */
        public final List<String> sourceTypes;

        public Context(String packageName, List<String> singleImports,
                List<String> onDemandPackages, List<String> enclosingTypes,
                List<String> typeParams) {
            this(packageName, singleImports, onDemandPackages, enclosingTypes, typeParams, null);
        }

        public Context(String packageName, List<String> singleImports,
                List<String> onDemandPackages, List<String> enclosingTypes,
                List<String> typeParams, List<String> sourceTypes) {
            this.packageName = (packageName == null) ? "" : packageName;
            this.singleImports = (singleImports == null) ? new ArrayList<String>() : singleImports;
            this.onDemandPackages = (onDemandPackages == null) ? new ArrayList<String>() : onDemandPackages;
            this.enclosingTypes = (enclosingTypes == null) ? new ArrayList<String>() : enclosingTypes;
            this.typeParams = (typeParams == null) ? new ArrayList<String>() : typeParams;
            this.sourceTypes = (sourceTypes == null) ? new ArrayList<String>() : sourceTypes;
        }
    }

    private TypeNames() { }

    /**
     * 解析简单名/限定名 → 全限定名; 解析不到返回 null(不猜)。
     * Resolves a simple or qualified name to a fully qualified name; an unresolvable name
     * returns null and nothing is guessed.
     */
    public static String resolve(ClasspathTypeIndex idx, String name, Context ctx) {
        if (name == null || name.length() == 0) return null;
        String n = name.replace('$', '.');
        // 0) 本文件声明的类型(不在类路径上也算有效; 嵌套类名 $ 与 . 等价)
        // 0) Types declared in this file, valid even off the classpath; in nested class names
        // $ and . are equivalent.
        String src = matchSource(ctx, n);
        if (src != null) return src;
        if (idx == null) return null;
        // 1) 已是全限定名
        // 1) Already a fully qualified name
        if (idx.has(n)) return n;
        // 1b) 全限定名里含嵌套类型: java.util.Map.Entry → java.util.Map$Entry(源码可写在 import
        // 与声明类型里, 此时首段是包名而非类型名, 不能走下面的"首段当类型"分支)
        // 1b) A fully qualified name that contains a nested type: java.util.Map.Entry becomes
        // java.util.Map$Entry. Source may write this in imports and declared types, where the
        // first segment is a package name rather than a type name, so the
        // first-segment-as-type branch below must not run.
        if (n.indexOf('.') > 0) {
            String nested = fqnType(idx, n);
            if (nested != null) return nested;
        }
        if (n.indexOf('.') < 0) {
            // 2) 显式 import(可能是嵌套类 Outer.Inner —— 索引里存的是 Outer$Inner, 必须走 fqnType)
            // 2) Explicit imports, which may be nested classes such as Outer.Inner; the index
            // stores Outer$Inner, so fqnType is required.
            for (String imp : ctx.singleImports) {
                if (!simpleOf(imp).equals(n)) continue;
                String hit = fqnType(idx, imp);
                if (hit != null) return hit;
            }
            // 3) 同包
            // 3) The same package
            if (ctx.packageName.length() > 0 && idx.has(ctx.packageName + "." + n)) {
                return ctx.packageName + "." + n;
            }
            // 4) 按需 import
            // 4) On-demand imports
            for (String pkg : ctx.onDemandPackages) {
                if (idx.has(pkg + "." + n)) return pkg + "." + n;
            }
            // 5) java.lang
            if (idx.has("java.lang." + n)) return "java.lang." + n;
            // 6) 外层类型嵌套(含本文件声明的类型)
            // 6) Nesting in enclosing types, including types declared in this file
            for (String outer : ctx.enclosingTypes) {
                if (hasType(idx, ctx, outer + "." + n)) return outer + "." + n;
                if (hasType(idx, ctx, outer + "$" + n)) return outer + "$" + n;
            }
        } else {
            // 限定名的首段做同样解析(如 List.Entry → java.util.List$Entry)
            // The first segment of a qualified name resolves the same way, as List.Entry
            // becomes java.util.List$Entry.
            int dot = n.indexOf('.');
            String head = n.substring(0, dot);
            String tail = n.substring(dot + 1);
            String rh = resolve(idx, head, ctx);
            if (rh != null) {
                if (hasType(idx, ctx, rh + "." + tail)) return rh + "." + tail;
                String nested = rh + "$" + tail.replace('.', '$');
                if (hasType(idx, ctx, nested)) return nested;
            }
        }
        return null;
    }

    /**
     * 把 {@link JType} 里的简单名解析成全限定名(递归); 解析不到的类名保持原样。
     * Resolves simple names inside {@link JType} to fully qualified names recursively; a class
     * name that does not resolve stays as it is.
     */
    public static JType qualify(ClasspathTypeIndex idx, JType t, Context ctx) {
        if (t == null) return null;
        switch (t.kind) {
            case JType.CLASS: {
                String fqn = resolve(idx, t.name, ctx);
                JType[] args = t.args;
                if (args != null && args.length > 0) {
                    JType[] na = new JType[args.length];
                    for (int i = 0; i < args.length; i++) na[i] = qualify(idx, args[i], ctx);
                    args = na;
                }
                return JType.classType(fqn != null ? fqn : t.name, args);
            }
            case JType.ARRAY:
                return JType.array(qualify(idx, t.component, ctx));
            case JType.WILDCARD:
                return JType.wildcard(t.wildcard, qualify(idx, t.bound, ctx));
            case JType.VAR:
                return t;
            default:
                return t;
        }
    }

    /**
     * 本文件声明的类型匹配: 全名或简单名(嵌套层级按 '.' 归一)。
     * Matches a type declared in this file by full or simple name, normalizing nesting
     * separators to '.'.
     */
    private static String matchSource(Context ctx, String n) {
        if (ctx == null) return null;
        for (String st : ctx.sourceTypes) {
            String norm = st.replace('$', '.');
            if (norm.equals(n)) return st;
            int dot = norm.lastIndexOf('.');
            if (dot >= 0 && norm.substring(dot + 1).equals(n)) return st;
        }
        return null;
    }

    private static boolean hasType(ClasspathTypeIndex idx, Context ctx, String fqn) {
        if (ctx != null && ctx.sourceTypes.contains(fqn)) return true;
        return idx != null && idx.has(fqn);
    }

    /**
     * 是否为上下文里的类型参数名(应视作类型变量而不是类名)。
     * Whether the name is a type parameter of this context, which makes it a type variable
     * rather than a class.
     */
    public static boolean isTypeParam(String name, Context ctx) {
        if (name == null || name.indexOf('.') >= 0) return false;
        return ctx.typeParams.contains(name);
    }

    /**
     * 取限定名的简单名部分。
     * Returns the simple-name part of a qualified name.
     */
    public static String simpleOf(String fqn) {
        if (fqn == null) return "";
        int dot = fqn.lastIndexOf('.');
        return (dot >= 0) ? fqn.substring(dot + 1) : fqn;
    }

    /**
     * 包名部分(默认包为 "")。
     * The package part; empty for the default package.
     */
    public static String packageOf(String fqn) {
        if (fqn == null) return "";
        int dot = fqn.lastIndexOf('.');
        return (dot >= 0) ? fqn.substring(0, dot) : "";
    }

    /**
     * 全限定名(可含嵌套类型)直接命中类路径: 从右向左把点号换成 {@code $} 试。
     * {@code java.util.Map.Entry} → {@code java.util.Map$Entry};
     * {@code a.b.Outer.Inner.Deep} → {@code a.b.Outer$Inner$Deep}。
     * 只做"类路径上有没有"的判定, 不掺任何作用域猜测。
     * A fully qualified name, nested types included, that hits the classpath directly:
     * replace dots with {@code $} from right to left and try each split. The check answers
     * only whether the class is on the classpath, with no scope guessing.
     */
    public static String fqnType(ClasspathTypeIndex idx, String dotted) {
        if (idx == null || dotted == null || dotted.length() == 0) return null;
        if (idx.has(dotted)) return dotted;
        int dot = dotted.length();
        while ((dot = dotted.lastIndexOf('.', dot - 1)) > 0) {
            String candidate = dotted.substring(0, dot) + "$"
                    + dotted.substring(dot + 1).replace('.', '$');
            if (idx.has(candidate)) return candidate;
        }
        return null;
    }
}
