package com.jide.app.lang.completion;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.jide.app.lang.JType;
import com.jide.app.lang.JTypes;
import com.jide.app.lang.ecj.EcjLambdaParams;

public final class MemberTable {

    public static final class Member {
        public final String name;
        public final JType type;            // 字段类型 / 方法返回类型 / Field type or method return type
        public final JType[] parameters;    // 方法形参; 字段为 null / Method parameters; null for a field
        public final int modifiers;
        public final String declaringType;  // 声明类(点分) / Declaring class, dotted
        // 与接收者的距离(0 = 自身)。
        // Distance from the receiver; 0 is itself.
        public final int depth;
        public final boolean constructor;
        /**
         * 变长参数(`X... xs`)。来自类文件的 {@code ACC_VARARGS}(0x0080)或源码里的 `...`。
         * 之前完全没有这个概念, 于是 `Utils.println("x")`(声明是 `println(Object, boolean...)`)
         * 被按"形参个数不等"判成"not applicable for the arguments" —— 真项目里满屏假错误。
         * Varargs parameter (`X... xs`), from the class-file {@code ACC_VARARGS} flag (0x0080) or a
         * `...` in source. A call such as `Utils.println("x")` against
         * `println(Object, boolean...)` then matches on arity instead of being rejected.
         */
        public final boolean varargs;

        Member(String name, JType type, JType[] parameters, int modifiers,
                String declaringType, int depth, boolean constructor) {
            this(name, type, parameters, modifiers, declaringType, depth, constructor, false);
        }

        Member(String name, JType type, JType[] parameters, int modifiers,
                String declaringType, int depth, boolean constructor, boolean varargs) {
            this.name = name;
            this.type = type;
            this.parameters = parameters;
            this.modifiers = modifiers;
            this.declaringType = declaringType;
            this.depth = depth;
            this.constructor = constructor;
            this.varargs = varargs;
        }

        public boolean isMethod() { return parameters != null; }

        public boolean isStatic() { return (modifiers & ClassFileConstants.AccStatic) != 0; }

        public boolean isAbstract() { return (modifiers & ClassFileConstants.AccAbstract) != 0; }

        public boolean isPublic() { return (modifiers & ClassFileConstants.AccPublic) != 0; }

        public boolean isProtected() { return (modifiers & ClassFileConstants.AccProtected) != 0; }

        public boolean isPrivate() { return (modifiers & ClassFileConstants.AccPrivate) != 0; }

        public boolean isPackagePrivate() {
            return (modifiers & (ClassFileConstants.AccPublic | ClassFileConstants.AccProtected
                    | ClassFileConstants.AccPrivate)) == 0;
        }

        public String display() {
            return (type != null) ? type.display() : "?";
        }
    }

    public static final class Enclosing {
        // 当前类型全名(可空)。
        // Full name of the current type; nullable.
        public final String typeName;
        // 当前包(默认包为 "")。
        // Current package; empty for the default package.
        public final String packageName;
        /**
         * 当前类型的超类型链(含自身), 用于 protected/子类判定。
         * The current type and its supertypes, used for protected and subclass checks.
         */
        public final Set<String> selfAndSupers;

        public Enclosing(String typeName, String packageName, Set<String> selfAndSupers) {
            this.typeName = typeName;
            this.packageName = packageName == null ? "" : packageName;
            this.selfAndSupers = (selfAndSupers == null) ? new HashSet<String>() : selfAndSupers;
        }

        public static Enclosing none() {
            return new Enclosing(null, "", null);
        }
    }

    private MemberTable() { }

    // 链线性化
    // Linearizing the chain

    private static final class Supertype {
        final JType type;
        final int depth;

        Supertype(JType type, int depth) {
            this.type = type;
            this.depth = depth;
        }
    }

    /**
     * 接收者及其超类型(实参已按链替换), 首次出现优先。
     * 例: ArrayList&lt;String&gt; → AbstractList&lt;String&gt; → List&lt;String&gt; → Collection&lt;String&gt; → Iterable&lt;String&gt; → Object
     * The receiver and its supertypes with type arguments substituted along the chain; the
     * first appearance wins.
     */
    public static List<JType> linearize(ClasspathTypeIndex idx, JType receiver) {
        List<JType> out = new ArrayList<JType>();
        for (Supertype node : hierarchy(idx, receiver)) out.add(node.type);
        return out;
    }

    /**
     * 队列顺序保持既有的线性化结果；首次访问的距离最短。
     * Queue order preserves the existing linearization; first visit has the shortest distance.
     */
    private static List<Supertype> hierarchy(ClasspathTypeIndex idx, JType receiver) {
        List<Supertype> out = new ArrayList<Supertype>();
        if (idx == null || receiver == null) return out;
        ArrayDeque<Supertype> queue = new ArrayDeque<Supertype>();
        Set<String> seen = new HashSet<String>();
        queue.add(new Supertype(receiver, 0));
        while (!queue.isEmpty()) {
            Supertype node = queue.poll();
            JType cur = node.type;
            if (cur == null || cur.kind != JType.CLASS || node.depth > 64) continue;
            if (!seen.add(cur.name)) continue;
            out.add(node);
            ClassSignatures.ClassInfo ci = idx.type(cur.name);
            if (ci == null) continue;
            Map<String, JType> bind = JTypes.bind(ci.typeParams(), cur.args);
            SignatureParser.ClassSignature cs = ci.classSignature();
            // 父类
            // The superclass
            JType sup = (cs != null && cs.superClass != null)
                    ? cs.superClass
                    : (ci.superName != null ? JType.classType(ci.superName) : null);
            if (sup != null) queue.add(new Supertype(JTypes.substitute(sup, bind), node.depth + 1));
            // 接口
            // The interfaces
            if (cs != null && cs.interfaces != null && cs.interfaces.length > 0) {
                for (JType itf : cs.interfaces) {
                    if (itf != null) queue.add(new Supertype(
                            JTypes.substitute(itf, bind), node.depth + 1));
                }
            } else if (ci.interfaces != null) {
                for (String itf : ci.interfaces) {
                    if (itf != null) queue.add(new Supertype(JType.classType(itf), node.depth + 1));
                }
            }
        }
        return out;
    }

    /**
     * 选择顺序与距离无关: 继承来的类实现优先于接口。
     * Selection order is independent of distance: inherited class implementations win
     * interfaces.
     */
    private static List<Supertype> declarationHierarchy(ClasspathTypeIndex idx, JType receiver) {
        List<Supertype> breadth = hierarchy(idx, receiver);
        List<Supertype> out = new ArrayList<Supertype>();
        List<Supertype> classes = new ArrayList<Supertype>();
        ClassSignatures.ClassInfo receiverInfo = idx == null || receiver == null
                ? null : idx.type(receiver.name);
        boolean interfaceReceiver = receiverInfo != null
                && (receiverInfo.modifiers & ClassFileConstants.AccInterface) != 0;
        Map<String, Supertype> interfaces = new LinkedHashMap<String, Supertype>();
        for (Supertype node : breadth) {
            ClassSignatures.ClassInfo type = idx.type(node.type.name);
            if (type != null && (type.modifiers & ClassFileConstants.AccInterface) != 0)
                interfaces.put(node.type.name, node);
            else classes.add(node);
        }
        if (!interfaceReceiver) out.addAll(classes);
        Map<String, Integer> incoming = new LinkedHashMap<String, Integer>();
        Map<String, Set<String>> parents = new LinkedHashMap<String, Set<String>>();
        for (String name : interfaces.keySet()) incoming.put(name, Integer.valueOf(0));
        for (String name : interfaces.keySet()) {
            Set<String> edges = new java.util.LinkedHashSet<String>();
            ClassSignatures.ClassInfo type = idx.type(name);
            if (type != null && type.interfaces != null) for (String parent : type.interfaces) {
                if (interfaces.containsKey(parent) && edges.add(parent))
                    incoming.put(parent, Integer.valueOf(incoming.get(parent).intValue() + 1));
            }
            parents.put(name, edges);
        }
        ArrayDeque<String> ready = new ArrayDeque<String>();
        for (Map.Entry<String, Integer> entry : incoming.entrySet())
            if (entry.getValue().intValue() == 0) ready.add(entry.getKey());
        Set<String> emitted = new HashSet<String>();
        while (!ready.isEmpty()) {
            String name = ready.remove();
            if (!emitted.add(name)) continue;
            out.add(interfaces.get(name));
            for (String parent : parents.get(name)) {
                int count = incoming.get(parent).intValue() - 1;
                incoming.put(parent, Integer.valueOf(count));
                if (count == 0) ready.add(parent);
            }
        }
        // 损坏且成环的类文件不得妨碍检查其余候选。
        // Broken cyclic classfiles cannot prevent the remaining candidates from being inspected.
        for (Map.Entry<String, Supertype> entry : interfaces.entrySet())
            if (emitted.add(entry.getKey())) out.add(entry.getValue());
        // 接口接收者以 Object 兜底。
        // Object is fallback for an interface receiver.
        if (interfaceReceiver) out.addAll(classes);
        return out;
    }

    // 成员收集
    // Collecting members

    /**
     * 全部可见成员(字段+方法), 子类覆盖父类, 带可见性过滤; 结果按(接收者,访问上下文)缓存。
     * All visible members, fields and methods, with subclass entries overriding superclass
     * ones and visibility filtering applied; results are cached per receiver and access
     * context.
     */
    public static List<Member> members(ClasspathTypeIndex idx, JType receiver, Enclosing enc) {
        receiver = unfoldWildcard(receiver);
        return members(idx, receiver, enc, true);
    }

    /**
     * ECJ 对后者报 "The field/method … is not visible", 而不是 "cannot be resolved"/"is undefined"。
     * ECJ reports the latter as "The field/method … is not visible" rather than "cannot be
     * resolved" or "is undefined".
     *
     * @param checkVisibility false = 不做可见性过滤, 用于诊断区分"成员不存在"与"成员存在但不可见" / false skips visibility filtering for diagnostics
     */
    public static List<Member> members(ClasspathTypeIndex idx, JType receiver, Enclosing enc,
            boolean checkVisibility) {
        Object key = (idx == null || receiver == null) ? null
                : cacheKey(receiver, enc) + (checkVisibility ? "|v" : "|any");
        if (key != null) {
            List<Member> hit = idx.membersGet(key);
            if (hit != null) return hit;
        }
        List<Member> computed = membersUncached(idx, receiver, enc, checkVisibility);
        if (key != null) idx.membersPut(key, computed);
        return computed;
    }

    /**
     * 缓存键: 接收者全名(含泛型实参, 因为成员类型要按实参替换) + 访问上下文。
     * 上下文只影响 protected/包私有可见性, 用 类型名 + 包名 + 超类型链指纹表示。
     * Cache key: the receiver's full name, type arguments included because member types are
     * substituted by them, plus the access context. The context affects only protected and
     * package-private visibility, so it is the type name, the package name and a fingerprint
     * of the supertype chain.
     */
    private static Object cacheKey(JType receiver, Enclosing enc) {
        StringBuilder sb = new StringBuilder(receiver.full());
        if (enc != null) {
            sb.append('|').append(enc.typeName).append('|').append(enc.packageName);
            if (enc.selfAndSupers != null && !enc.selfAndSupers.isEmpty()) {
                java.util.List<String> sup = new java.util.ArrayList<String>(enc.selfAndSupers);
                java.util.Collections.sort(sup);
                sb.append('|').append(sup);
            }
        }
        return sb.toString();
    }

    private static List<Member> membersUncached(ClasspathTypeIndex idx, JType receiver,
            Enclosing enc, boolean checkVisibility) {
        List<Supertype> chain = declarationHierarchy(idx, receiver);
        List<Member> out = new ArrayList<Member>();
        Set<String> methodKeys = new HashSet<String>();
        Set<String> fieldNames = new HashSet<String>();
        for (Supertype node : chain) {
            JType cur = node.type;
            int depth = node.depth;
            ClassSignatures.ClassInfo ci = idx.type(cur.name);
            if (ci == null) continue;
            Map<String, JType> bind = JTypes.bind(ci.typeParams(), cur.args);
            String[] typeParameters = ci.typeParams();
            boolean rawReceiver = cur.args == null && typeParameters != null
                    && typeParameters.length > 0;
            if (ci.fields != null) {
                for (ClassSignatures.FieldInfo f : ci.fields) {
                    if (f == null || f.name == null) continue;
                    if ((f.modifiers & ClassFileConstants.AccSynthetic) != 0) continue;
                    if (!fieldNames.add(f.name)) continue; // 子类字段遮蔽 / A subclass field shadows it
                    if (checkVisibility && !visible(f.modifiers, ci.name, receiver, enc)) continue;
                    JType ftype = JTypes.substitute(f.type(), bind);
                    if (rawReceiver) ftype = JTypes.erasure(ftype);
                    out.add(new Member(f.name, ftype, null, f.modifiers, ci.name, depth, false));
                }
            }
            if (ci.methods != null) {
                for (ClassSignatures.MethodInfo m : ci.methods) {
                    if (m == null || m.name == null || m.constructor) continue;
                    if ((m.modifiers & (ClassFileConstants.AccSynthetic
                            | ClassFileConstants.AccBridge)) != 0) continue;
                    JType[] params = m.parameterTypes();
                    for (int i = 0; i < params.length; i++) params[i] = JTypes.substitute(params[i], bind);
                    String key = m.name + "/" + params.length + "/" + erasureKey(params);
                    // 子类同名同参遮蔽。
                    // A subclass member with the same name and parameters shadows it.
                    if (!methodKeys.add(key)) continue;
                    if (checkVisibility && !visible(m.modifiers, ci.name, receiver, enc)) continue;
                    JType ret = JTypes.substitute(m.returnType(), bind);
                    if (rawReceiver) {
                        ret = JTypes.erasure(ret);
                        for (int i = 0; i < params.length; i++) params[i] = JTypes.erasure(params[i]);
                    }
                    out.add(new Member(m.name, ret, params, m.modifiers, ci.name, depth,
                            m.constructor, isVarargs(m.modifiers)));
                }
            }
        }
        return out;
    }

    /**
     * 通配符接收者按界取(与 EcjLambdaParams.foldWildcard 同一口径)。
     * A wildcard receiver resolves to its bound, the same rule EcjLambdaParams.foldWildcard
     * uses.
     */
    public static JType unfoldWildcard(JType t) {
        int guard = 0;
        while (t != null && t.kind == JType.WILDCARD && t.bound != null && guard++ < 8) {
            t = t.bound;
        }
        return t;
    }

    /**
     * 类文件里的变长参数标志(Java 5 起为 ACC_VARARGS = 0x0080)。
     * The varargs flag in a class file: ACC_VARARGS = 0x0080 since Java 5.
     */
    public static boolean isVarargs(int modifiers) {
        return (modifiers & ClassFileConstants.AccVarargs) != 0;
    }

    /**
     * 实参个数与形参表是否相容(精确, 或变长参数允许的 `固定形参 + n 个可变实参`)。
     * Whether an argument count fits the parameter list: exact, or fixed parameters plus n
     * variable arguments for a varargs member.
     */
    public static boolean arityMatches(Member m, int arity) {
        if (m == null || m.parameters == null) return false;
        if (m.parameters.length == arity) return true;
        return m.varargs && arity >= m.parameters.length - 1;
    }

    /**
     * 按名+实参个数查方法(取最具体的一个); 精确匹配优先, 其次变长参数匹配。
     * Finds a method by name and argument count, the most specific one; an exact match wins
     * over a varargs match.
     */
    public static Member findMethod(ClasspathTypeIndex idx, JType receiver, String name, int arity,
            Enclosing enc) {
        Member varargsHit = null;
        for (Member m : members(idx, receiver, enc)) {
            if (m.constructor || !m.isMethod()) continue;
            if (!m.name.equals(name)) continue;
            if (m.parameters.length == arity) return m;
            if (m.varargs && arity >= m.parameters.length - 1 && varargsHit == null) varargsHit = m;
        }
        return varargsHit;
    }

    /**
     * 某类型的构造器列表(供参数提示 `new Foo(` 用)。
     * 与 {@link #members} 分开: 成员补全不该出现构造器, 而构造器参数提示又必须要它,
     * 所以从类签名里单独取一份(名字归一到类型的简名, 详情里显示完整类型)。
     * 父类的构造器不继承, 因此只看该类型自身。
     * The constructors of a type, for parameter hints after `new Foo(`. Separate from
     * {@link #members}, because member completion must not offer constructors while parameter
     * hints need them; the list is read from the class signature, with names normalized to the
     * type's simple name and the full type in the details. Constructors are not inherited, so
     * only the type itself is read.
     */
    public static List<Member> constructors(ClasspathTypeIndex idx, JType type) {
        List<Member> out = new ArrayList<Member>();
        if (idx == null || type == null || type.name == null) return out;
        ClassSignatures.ClassInfo ci = idx.type(type.name);
        if (ci == null || ci.constructors == null) return out;
        String simple = type.display();
        if (simple == null || simple.length() == 0) simple = type.name;
        for (ClassSignatures.MethodInfo m : ci.constructors) {
            if (m == null) continue;
            JType[] params = m.parameterTypes();
            out.add(new Member(simple, null, params, m.modifiers, ci.name, 0, true));
        }
        return out;
    }

    /**
     * 按名查字段。
     * Finds a field by name.
     */
    public static Member findField(ClasspathTypeIndex idx, JType receiver, String name, Enclosing enc) {
        for (Member m : members(idx, receiver, enc)) {
            if (!m.isMethod() && m.name.equals(name)) return m;
        }
        return null;
    }

    /**
     * 函数式接口的唯一抽象方法(形参类型已替换); 非函数式接口返回 null。
     * 用于 lambda 形参类型推导(对齐 IDEA 的 getFunctionalInterfaceMethod)。
     * The single abstract method of a functional interface, with parameter types substituted;
     * a non-functional interface returns null. Used to infer lambda parameter types, matching
     * IDEA's getFunctionalInterfaceMethod.
     */
    public static Member sam(ClasspathTypeIndex idx, JType functionalInterface) {
        List<Supertype> chain = declarationHierarchy(idx, functionalInterface);
        List<Member> abstracts = new ArrayList<Member>();
        Set<String> keys = new HashSet<String>();
        for (Supertype node : chain) {
            JType cur = node.type;
            ClassSignatures.ClassInfo ci = idx.type(cur.name);
            if (ci == null) continue;
            Map<String, JType> bind = JTypes.bind(ci.typeParams(), cur.args);
            if (ci.methods == null) continue;
            for (ClassSignatures.MethodInfo m : ci.methods) {
                if (m == null || m.name == null || m.constructor) continue;
                if ((m.modifiers & (ClassFileConstants.AccSynthetic
                        | ClassFileConstants.AccBridge)) != 0) continue;
                if ((m.modifiers & ClassFileConstants.AccAbstract) == 0) continue;
                if ((m.modifiers & ClassFileConstants.AccStatic) != 0) continue;
                if (isObjectMethod(m.name, m.parameterTypes())) continue;
                JType[] params = m.parameterTypes();
                for (int i = 0; i < params.length; i++) params[i] = JTypes.substitute(params[i], bind);
                String key = m.name + "/" + params.length + "/" + erasureKey(params);
                if (!keys.add(key)) continue;
                abstracts.add(new Member(m.name, JTypes.substitute(m.returnType(), bind), params,
                        m.modifiers, ci.name, node.depth, false, isVarargs(m.modifiers)));
            }
        }
        return (abstracts.size() == 1) ? abstracts.get(0) : null;
    }

    // 可见性(JLS 6.6.2)
    // Visibility per JLS 6.6.2

    /**
     * 以访问类 enc 的视角判断声明于 declaringType 的成员是否可见。
     * Whether a member declared in declaringType is visible from the access class enc.
     */
    public static boolean visible(int modifiers, String declaringType, JType receiver,
            Enclosing enc) {
        if ((modifiers & ClassFileConstants.AccPublic) != 0) return true;
        if (enc == null) return false;
        // 同类(含 private)。
        // The same class, private included.
        if (declaringType != null && declaringType.equals(enc.typeName)) return true;
        // 同包(package-private/protected)。
        // The same package: package-private or protected.
        if (samePackage(declaringType, enc.packageName)) return true;
        if ((modifiers & ClassFileConstants.AccProtected) == 0) return false;
        // protected: 访问类须是声明类的子类, 且接收者类型须是访问类或其子类
        // protected: the access class must be a subclass of the declaring class, and the
        // receiver type must be the access class or a subclass.
        if (!enc.selfAndSupers.contains(declaringType)) return false;
        if (receiver == null) return false;
        if (receiver.name != null && receiver.name.equals(enc.typeName)) return true;
        return enc.selfAndSupers.contains(receiver.name);
    }

    private static boolean samePackage(String declaringType, String enclosingPackage) {
        if (declaringType == null) return false;
        int dot = declaringType.lastIndexOf('.');
        String pkg = (dot >= 0) ? declaringType.substring(0, dot) : "";
        return pkg.equals(enclosingPackage);
    }

    /**
     * 重声明的 Object 方法(equals/hashCode/toString)不参与 SAM 判定。
     * Redeclared Object methods (equals/hashCode/toString) do not take part in the SAM check.
     */
    private static boolean isObjectMethod(String name, JType[] params) {
        if ("hashCode".equals(name) || "toString".equals(name)) return params.length == 0;
        if ("equals".equals(name)) {
            return params.length == 1 && "java.lang.Object".equals(JTypes.erasure(params[0]).full());
        }
        return false;
    }

    /**
     * 形参擦除签名(用于覆盖/重载去重)。
     * Erased parameter signature, used to deduplicate overrides and overloads.
     */
    private static String erasureKey(JType[] params) {
        StringBuilder sb = new StringBuilder();
        for (JType p : params) {
            sb.append(JTypes.erasure(p).full()).append(';');
        }
        return sb.toString();
    }
}
