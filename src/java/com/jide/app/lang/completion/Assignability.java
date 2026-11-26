package com.jide.app.lang.completion;

import java.util.List;
import com.jide.app.lang.JType;
import com.jide.app.lang.JTypes;

public final class Assignability {

    private Assignability() { }

    /**
     * value 能否赋给 target。
     * Whether value can be assigned to target.
     */
    public static boolean isAssignable(ClasspathTypeIndex idx, JType target, JType value) {
        if (target == null || value == null) return false;
        JType t = JTypes.usableBound(target);
        JType v = JTypes.usableBound(value);
        if (t == null || v == null) return false;

        // 数组
        // Arrays.
        if (t.kind == JType.ARRAY) {
            if (v.kind != JType.ARRAY) return false;
            if (JTypes.isPrimitive(t.component) || JTypes.isPrimitive(v.component)) {
                return t.component.full().equals(v.component.full());
            }
            // 数组协变：A[] -> Object[]。
            // Array covariance: A[] -> Object[].
            if (isObject(t.component)) return true;
            return isAssignable(idx, t.component, v.component);
        }

        // 基本类型：宽化。
        // Primitives: widening.
        if (t.kind == JType.PRIMITIVE) {
            if (v.kind == JType.PRIMITIVE) return widening(t.name, v.name);
            // 拆箱：Integer -> int。
            // Unboxing: Integer -> int.
            if (v.kind == JType.CLASS) return unboxingAssignable(idx, t, v);
            return false;
        }

        // 引用类型
        // Reference types.
        if (v.kind == JType.PRIMITIVE) {
            String boxed = JTypes.boxedName(v);
            if (boxed == null) return false;
            return isAssignable(idx, t, JType.classType(boxed)); // 装箱。 / Boxing.
        }
        // 数组是引用类型：可赋给 Object/Cloneable/Serializable。
        // An array is a reference type, so it can be assigned to Object, Cloneable and Serializable.
        if (v.kind == JType.ARRAY) {
            if (t.kind != JType.CLASS) return false;
            return isObject(t) || "java.lang.Cloneable".equals(t.name)
                    || "java.io.Serializable".equals(t.name);
        }
        if (v.kind == JType.CLASS && t.kind == JType.CLASS) {
            if (t.name.equals(v.name)) return true;
            // 任何引用 -> Object。
            // Any reference -> Object.
            if (isObject(t)) return true;
            // 沿真实超类型链查找。
            // Watches the real supertype chain.
            return isSubtype(idx, v.name, t.name);
        }
        return false;
    }

    /**
     * to 是否为 from 的超类型（含自身）；找不到类型即 false。
     * Whether to is a supertype of from, from itself included; a missing type gives false.
     */
    public static boolean isSubtype(ClasspathTypeIndex idx, String fromName, String toName) {
        if (fromName == null || toName == null) return false;
        if (fromName.equals(toName)) return true;
        List<JType> chain = MemberTable.linearize(idx, JType.classType(fromName));
        for (JType t : chain) {
            if (toName.equals(t.name)) return true;
        }
        return false;
    }

    private static boolean isObject(JType t) {
        return t.kind == JType.CLASS && "java.lang.Object".equals(t.name);
    }

    /**
     * 拆箱后能否赋给基本类型：Integer -> int / Integer -> long（宽化）。
     * Whether the unboxed value fits a primitive: Integer -> int, and Integer -> long by widening.
     */
    private static boolean unboxingAssignable(ClasspathTypeIndex idx, JType target, JType boxed) {
        String prim = unboxedName(boxed.name);
        return prim != null && widening(target.name, prim);
    }

    /**
     * 包装类型 → 基本类型名。
     * Wrapper type to primitive type name.
     */
    public static String unboxedName(String className) {
        if (className == null) return null;
        if ("java.lang.Integer".equals(className)) return "int";
        if ("java.lang.Long".equals(className)) return "long";
        if ("java.lang.Double".equals(className)) return "double";
        if ("java.lang.Float".equals(className)) return "float";
        if ("java.lang.Short".equals(className)) return "short";
        if ("java.lang.Byte".equals(className)) return "byte";
        if ("java.lang.Character".equals(className)) return "char";
        if ("java.lang.Boolean".equals(className)) return "boolean";
        return null;
    }

    /**
     * 基本类型宽化：to 是否能容纳 from。
     * Primitive widening: whether to can hold from.
     */
    public static boolean widening(String to, String from) {
        if (to == null || from == null) return false;
        if (to.equals(from)) return true;
        int ti = rank(to), fi = rank(from);
        if (to.equals("boolean") || from.equals("boolean")) return false;
        if (to.equals("char")) return from.equals("char") || from.equals("byte") || from.equals("short");
        if (from.equals("char")) return ti >= rank("int");
        return ti >= 0 && fi >= 0 && ti > fi;
    }

    /**
     * 宽化序：byte < short < int < long < float < double。
     * Widening order: byte < short < int < long < float < double.
     */
    private static int rank(String prim) {
        if ("byte".equals(prim)) return 1;
        if ("short".equals(prim)) return 2;
        if ("int".equals(prim)) return 3;
        if ("long".equals(prim)) return 4;
        if ("float".equals(prim)) return 5;
        if ("double".equals(prim)) return 6;
        return -1;
    }
}
