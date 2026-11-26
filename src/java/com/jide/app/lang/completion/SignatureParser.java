package com.jide.app.lang.completion;

import java.util.ArrayList;
import com.jide.app.lang.JType;

public final class SignatureParser {

    private SignatureParser() { }

    public static final class ClassSignature {
        public final String[] typeParams;
        public final JType[] bounds;
        public final JType superClass;
        public final JType[] interfaces;
        ClassSignature(String[] typeParams, JType[] bounds, JType superClass, JType[] interfaces) {
            this.typeParams = typeParams;
            this.bounds = bounds;
            this.superClass = superClass;
            this.interfaces = interfaces;
        }
    }

    public static final class MethodSignature {
        public final String[] typeParams;
        public final JType[] bounds;
        public final JType[] parameters;
        public final JType returnType;
        MethodSignature(String[] typeParams, JType[] bounds, JType[] parameters, JType returnType) {
            this.typeParams = typeParams;
            this.bounds = bounds;
            this.parameters = parameters;
            this.returnType = returnType;
        }
    }

    // 类签名
    // Class signature.

    /**
     * 解析类签名; 无泛型签名时返回 null(调用方退化用描述符/反射名)
     * Parse a class signature; return null when it has no generic signature, so the caller falls
     * back to the descriptor or the reflection name.
     */
    public static ClassSignature parseClassSignature(String sig) {
        if (sig == null || sig.length() == 0) return null;
        int[] pos = new int[1];
        String[] names = null;
        JType[] bounds = null;
        if (peek(sig, pos) == '<') {
            pos[0]++;
            ArrayList<String> ns = new ArrayList<String>();
            ArrayList<JType> bs = new ArrayList<JType>();
            while (peek(sig, pos) != '>') {
                String n = readUntil(sig, pos, ':');
                pos[0]++; // ':'
                JType bound = null;
                if (peek(sig, pos) != ':') bound = parseType(sig, pos);
                // 接口上界(忽略, 只取第一个上界)
                // Interface bound, ignored: only the first bound is kept.
                while (peek(sig, pos) == ':') {
                    pos[0]++;
                    parseType(sig, pos);
                }
                ns.add(n);
                bs.add(bound != null ? bound : JType.classType("java.lang.Object"));
            }
            pos[0]++; // '>'
            names = ns.toArray(new String[0]);
            bounds = bs.toArray(new JType[0]);
        }
        JType sup = parseType(sig, pos);
        ArrayList<JType> itfs = new ArrayList<JType>();
        while (pos[0] < sig.length()) {
            JType t = parseType(sig, pos);
            if (t != null) itfs.add(t);
        }
        return new ClassSignature(names, bounds, sup, itfs.toArray(new JType[0]));
    }

    // 方法签名
    // Method signature.

    /**
     * 解析方法签名(泛型); 形如 &lt;T:...&gt;(T;Ljava/lang/String;)TT;
     * Parse a generic method signature of the form &lt;T:...&gt;(T;Ljava/lang/String;)TT;
     */
    public static MethodSignature parseMethodSignature(String sig) {
        if (sig == null || sig.length() == 0) return null;
        int[] pos = new int[1];
        String[] names = null;
        JType[] bounds = null;
        if (peek(sig, pos) == '<') {
            pos[0]++;
            ArrayList<String> ns = new ArrayList<String>();
            ArrayList<JType> bs = new ArrayList<JType>();
            while (peek(sig, pos) != '>') {
                String n = readUntil(sig, pos, ':');
                pos[0]++;
                JType bound = null;
                if (peek(sig, pos) != ':') bound = parseType(sig, pos);
                while (peek(sig, pos) == ':') {
                    pos[0]++;
                    parseType(sig, pos);
                }
                ns.add(n);
                bs.add(bound != null ? bound : JType.classType("java.lang.Object"));
            }
            pos[0]++;
            names = ns.toArray(new String[0]);
            bounds = bs.toArray(new JType[0]);
        }
        JType[] params = parseParameters(sig, pos);
        JType ret = parseType(sig, pos);
        return new MethodSignature(names, bounds, params, ret);
    }

    /**
     * 解析 '(' 开始的形参列表(签名或描述符通用)
     * Parse the parameter list that starts at '('; signatures and descriptors share this path.
     */
    public static JType[] parseParameters(String s, int[] pos) {
        if (peek(s, pos) != '(') return new JType[0];
        pos[0]++;
        ArrayList<JType> list = new ArrayList<JType>();
        while (pos[0] < s.length() && s.charAt(pos[0]) != ')') {
            JType t = parseType(s, pos);
            if (t == null) break;
            list.add(t);
        }
        if (peek(s, pos) == ')') pos[0]++;
        return list.toArray(new JType[0]);
    }

    /**
     * 描述符解析: (Ljava/lang/String;I)V -> 形参列表
     * Descriptor parsing: (Ljava/lang/String;I)V becomes a parameter list.
     */
    public static JType[] parseDescriptorParameters(String desc) {
        if (desc == null) return new JType[0];
        return parseParameters(desc, new int[1]);
    }

    /**
     * 描述符解析: (…)X -> 返回类型
     * Descriptor parsing: (…)X becomes the return type.
     */
    public static JType parseDescriptorReturn(String desc) {
        if (desc == null) return JType.voidType();
        int[] pos = new int[1];
        parseParameters(desc, pos);
        JType r = parseType(desc, pos);
        return r != null ? r : JType.voidType();
    }

    // 类型
    // Types.

    /**
     * 解析单个类型; 无法识别返回 null
     * Parse a single type; return null when it is not recognized.
     */
    public static JType parseType(String s, int[] pos) {
        if (s == null || pos[0] >= s.length()) return null;
        char c = s.charAt(pos[0]);
        switch (c) {
            case 'B': pos[0]++; return JType.primitive("byte");
            case 'C': pos[0]++; return JType.primitive("char");
            case 'D': pos[0]++; return JType.primitive("double");
            case 'F': pos[0]++; return JType.primitive("float");
            case 'I': pos[0]++; return JType.primitive("int");
            case 'J': pos[0]++; return JType.primitive("long");
            case 'S': pos[0]++; return JType.primitive("short");
            case 'Z': pos[0]++; return JType.primitive("boolean");
            case 'V': pos[0]++; return JType.voidType();
            case '[': {
                pos[0]++;
                JType comp = parseType(s, pos);
                return comp == null ? null : JType.array(comp);
            }
            case 'T': {
                pos[0]++;
                String n = readUntil(s, pos, ';');
                if (peek(s, pos) == ';') pos[0]++;
                return JType.variable(n);
            }
            case '*': pos[0]++; return JType.wildcard(JType.WC_UNBOUNDED, null);
            case '+': {
                pos[0]++;
                return JType.wildcard(JType.WC_EXTENDS, parseType(s, pos));
            }
            case '-': {
                pos[0]++;
                return JType.wildcard(JType.WC_SUPER, parseType(s, pos));
            }
            case 'L': return parseClassType(s, pos);
            default: return null;
        }
    }

    /**
     * L pkg/Outer<TT;>.Inner<TU;>; -> CLASS("pkg.Outer$Inner", [Inner 的实参])
     * L pkg/Outer<TT;>.Inner<TU;>; becomes CLASS("pkg.Outer$Inner") carrying the Inner arguments.
     */
    private static JType parseClassType(String s, int[] pos) {
        pos[0]++; // 'L'
        StringBuilder name = new StringBuilder();
        JType[] lastArgs = new JType[0];
        while (pos[0] < s.length()) {
            char c = s.charAt(pos[0]);
            if (c == ';') { pos[0]++; break; }
            if (c == '<') {
                pos[0]++;
                ArrayList<JType> args = new ArrayList<JType>();
                while (pos[0] < s.length() && s.charAt(pos[0]) != '>') {
                    JType a = parseType(s, pos);
                    if (a == null) break;
                    args.add(a);
                }
                if (peek(s, pos) == '>') pos[0]++;
                lastArgs = args.toArray(new JType[0]);
                continue;
            }
            if (c == '.') { // 嵌套类分隔 / Nested class separator.
                name.append('$');
                pos[0]++;
                continue;
            }
            if (c == '/') {
                name.append('.');
                pos[0]++;
                continue;
            }
            name.append(c);
            pos[0]++;
        }
        return JType.classType(name.toString(), lastArgs);
    }

    // 工具
    // Helpers.

    private static char peek(String s, int[] pos) {
        return (pos[0] < s.length()) ? s.charAt(pos[0]) : 0;
    }

    private static String readUntil(String s, int[] pos, char stop) {
        int start = pos[0];
        while (pos[0] < s.length() && s.charAt(pos[0]) != stop) pos[0]++;
        return s.substring(start, pos[0]);
    }
}
