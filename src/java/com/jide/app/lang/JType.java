package com.jide.app.lang;

import com.jide.app.lang.completion.SignatureParser;

public final class JType {

    public static final int CLASS = 0;
    public static final int VAR = 1;
    public static final int ARRAY = 2;
    public static final int WILDCARD = 3;
    public static final int PRIMITIVE = 4;
    public static final int VOID = 5;

    /**
     * 通配符形态。
     * Wildcard kinds.
     */
    public static final int WC_EXTENDS = 0;
    public static final int WC_SUPER = 1;
    public static final int WC_UNBOUNDED = 2;

    public final int kind;
    /**
     * CLASS: 点分全限定名(嵌套类用 '$'); VAR: 变量名; PRIMITIVE: int/long…
     * CLASS: dotted fully qualified name with '$' for nested classes; VAR: variable name;
     * PRIMITIVE: int/long and the like.
     */
    public final String name;
    /**
     * CLASS: 类型实参; null 表示 raw(无实参), 空数组表示非泛型类。
     * CLASS: type arguments; null means raw (no arguments), an empty array means a
     * non-generic class.
     */
    public final JType[] args;
    /**
     * ARRAY: 元素类型。
     * ARRAY: element type.
     */
    public final JType component;
    /**
     * WILDCARD: 上/下界(无界为 null)。
     * WILDCARD: upper or lower bound; null when unbounded.
     */
    public final JType bound;
    /** WILDCARD: WC_* */
    public final int wildcard;

    private JType(int kind, String name, JType[] args, JType component, JType bound, int wildcard) {
        this.kind = kind;
        this.name = name;
        this.args = args;
        this.component = component;
        this.bound = bound;
        this.wildcard = wildcard;
    }

    public static JType classType(String name) {
        return new JType(CLASS, name, null, null, null, 0);
    }

    public static JType classType(String name, JType[] args) {
        return new JType(CLASS, name, args, null, null, 0);
    }

    public static JType variable(String name) {
        return new JType(VAR, name, null, null, null, 0);
    }

    public static JType array(JType component) {
        return new JType(ARRAY, null, null, component, null, 0);
    }

    public static JType wildcard(int wildcard, JType bound) {
        return new JType(WILDCARD, null, null, null, bound, wildcard);
    }

    public static JType primitive(String name) {
        return new JType(PRIMITIVE, name, null, null, null, 0);
    }

    public static JType voidType() {
        return new JType(VOID, "void", null, null, null, 0);
    }

    public boolean isClass() { return kind == CLASS; }

    public boolean isArray() { return kind == ARRAY; }

    /**
     * 数组元素类型(非数组返回自身)。
     * Element type of an array; a non-array returns itself.
     */
    public JType elementType() {
        return kind == ARRAY ? component : this;
    }

    /**
     * 数组维度。
     * Array dimensions.
     */
    public int dimensions() {
        int d = 0;
        JType t = this;
        while (t != null && t.kind == ARRAY) { d++; t = t.component; }
        return d;
    }

    /**
     * 是否为 raw(类类型但无类型实参)。
     * Whether this is raw: a class type without type arguments.
     */
    public boolean isRaw() {
        return kind == CLASS && args == null;
    }

    /**
     * 类型实参个数(非类类型为 0)。
     * Number of type arguments; 0 for non-class types.
     */
    public int argCount() {
        return (kind == CLASS && args != null) ? args.length : 0;
    }

    /**
     * 显示名: 用于候选详情等(去掉包前缀, 保留泛型实参)。
     * Display name for completion details and the like: package prefix removed, type
     * arguments kept.
     */
    public String display() {
        switch (kind) {
            case CLASS: {
                String simple = simpleName(name);
                if (args == null || args.length == 0) return simple;
                StringBuilder sb = new StringBuilder(simple).append('<');
                for (int i = 0; i < args.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(args[i] == null ? "?" : args[i].display());
                }
                return sb.append('>').toString();
            }
            case ARRAY:
                return component.display() + "[]";
            case VAR:
                return name;
            case WILDCARD:
                if (wildcard == WC_UNBOUNDED || bound == null) return "?";
                return (wildcard == WC_SUPER ? "? super " : "? extends ") + bound.display();
            default:
                return name;
        }
    }

    /**
     * 去掉包前缀(嵌套类保留 Outer.Inner 形式)。
     * Drops the package prefix and keeps nested classes as Outer.Inner.
     */
    public static String simpleName(String fqn) {
        if (fqn == null) return "?";
        int dot = fqn.lastIndexOf('.');
        String s = (dot >= 0) ? fqn.substring(dot + 1) : fqn;
        return s.replace('$', '.');
    }

    @Override public String toString() {
        return full();
    }

    /**
     * 完整形态(点分名 + 实参), 便于断言与调试。
     * Full form with dotted name and type arguments; handy for assertions and debugging.
     */
    public String full() {
        switch (kind) {
            case CLASS: {
                if (args == null) return name;
                if (args.length == 0) return name;
                StringBuilder sb = new StringBuilder(name).append('<');
                for (int i = 0; i < args.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(args[i] == null ? "?" : args[i].full());
                }
                return sb.append('>').toString();
            }
            case ARRAY: return component.full() + "[]";
            case VAR: return name;
            case WILDCARD:
                if (wildcard == WC_UNBOUNDED || bound == null) return "?";
                return (wildcard == WC_SUPER ? "? super " : "? extends ") + bound.full();
            default: return name;
        }
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof JType)) return false;
        return full().equals(((JType) o).full());
    }

    @Override public int hashCode() {
        return full().hashCode();
    }
}
