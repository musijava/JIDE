package com.jide.app.lang;

import java.util.HashMap;
import java.util.Map;

public final class JTypes {

    private JTypes() { }

    /**
     * 用 vars[i] -&gt; args[i] 建立替换表; 长度不一致时按较短者。
     * Builds a substitution map from vars[i] to args[i]; with unequal lengths the shorter
     * one wins.
     */
    public static Map<String, JType> bind(String[] vars, JType[] args) {
        Map<String, JType> map = new HashMap<String, JType>();
        if (vars == null || args == null) return map;
        int n = Math.min(vars.length, args.length);
        for (int i = 0; i < n; i++) {
            if (vars[i] != null && args[i] != null) map.put(vars[i], args[i]);
        }
        return map;
    }

    /**
     * 递归替换类型变量; map 为空或 null 时原样返回。
     * Substitutes type variables recursively; an empty or null map returns the type unchanged.
     */
    public static JType substitute(JType t, Map<String, JType> map) {
        return substitute(t, map, 0);
    }

    private static JType substitute(JType t, Map<String, JType> map, int depth) {
        if (t == null || map == null || map.isEmpty()) return t;
        // 防自替换(E→E)导致的无限递归。
        // Stops infinite recursion through self-substitution (E to E).
        if (depth > 32) return t;
        switch (t.kind) {
            case JType.VAR: {
                JType r = map.get(t.name);
                if (r == null || r == t) return t;
                return substitute(r, map, depth + 1);
            }
            case JType.CLASS: {
                if (t.args == null || t.args.length == 0) return t;
                JType[] na = new JType[t.args.length];
                boolean changed = false;
                for (int i = 0; i < na.length; i++) {
                    na[i] = substitute(t.args[i], map, depth + 1);
                    if (na[i] != t.args[i]) changed = true;
                }
                return changed ? JType.classType(t.name, na) : t;
            }
            case JType.ARRAY: {
                JType c = substitute(t.component, map, depth + 1);
                return (c == t.component) ? t : JType.array(c);
            }
            case JType.WILDCARD: {
                JType b = substitute(t.bound, map, depth + 1);
                return (b == t.bound) ? t : JType.wildcard(t.wildcard, b);
            }
            default:
                return t;
        }
    }

    /**
     * 通配符/类型变量的"可用上界": ? extends X 与 ? super X → X; 无界 → Object;
     * 类型变量 → 其上界(未知按 Object)。用于 lambda 形参这类"需要一个具体类型"的场合。
     * Usable upper bound: ? extends X and ? super X give X, an unbounded wildcard gives
     * Object, and a type variable gives its bound, or Object when unknown. Used where a
     * concrete type is required, such as lambda parameters.
     */
    public static JType usableBound(JType t) {
        if (t == null) return null;
        if (t.kind == JType.WILDCARD) {
            if (t.bound == null) return JType.classType("java.lang.Object");
            return usableBound(t.bound);
        }
        return t;
    }

    /**
     * 擦除: 去掉类型实参(成员查找的最后回退)。
     * Erasure: drops type arguments; the last fallback in member lookup.
     */
    public static JType erasure(JType t) {
        if (t == null) return null;
        switch (t.kind) {
            case JType.CLASS: return JType.classType(t.name);
            case JType.ARRAY: return JType.array(erasure(t.component));
            case JType.VAR: return JType.classType("java.lang.Object");
            case JType.WILDCARD: return erasure(usableBound(t));
            default: return t;
        }
    }

    /**
     * 是否为基本类型(含 void)。
     * Whether this is a primitive type, void included.
     */
    public static boolean isPrimitive(JType t) {
        return t != null && (t.kind == JType.PRIMITIVE || t.kind == JType.VOID);
    }

    /**
     * 基本类型装箱名; 非基本类型返回 null。
     * Boxed name of a primitive type; null for anything else.
     */
    public static String boxedName(JType t) {
        if (t == null || t.kind != JType.PRIMITIVE) return null;
        String n = t.name;
        if ("int".equals(n)) return "java.lang.Integer";
        if ("long".equals(n)) return "java.lang.Long";
        if ("double".equals(n)) return "java.lang.Double";
        if ("float".equals(n)) return "java.lang.Float";
        if ("short".equals(n)) return "java.lang.Short";
        if ("byte".equals(n)) return "java.lang.Byte";
        if ("char".equals(n)) return "java.lang.Character";
        if ("boolean".equals(n)) return "java.lang.Boolean";
        return null;
    }
}
