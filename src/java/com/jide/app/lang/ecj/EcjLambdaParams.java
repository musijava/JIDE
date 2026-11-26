package com.jide.app.lang.ecj;

import org.eclipse.jdt.internal.compiler.ast.LambdaExpression;
import org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ParameterizedTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.RawTypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeVariableBinding;
import org.eclipse.jdt.internal.compiler.lookup.WildcardBinding;

public final class EcjLambdaParams {

    private EcjLambdaParams() { }

    /**
     * @param le        lambda 表达式 / Lambda expression
     * @param enclosing 外层方法调用绑定(可为 null) / Enclosing method-invocation binding (may be null)
     * @param argIndex  lambda 在调用实参中的下标(无外层调用时忽略) / Index among call arguments (ignored without an enclosing call)
     * @return 与 lambda 形参一一对应的类型; 推导不出返回 null(调用方回退到 ECJ 绑定) / One type per lambda parameter; null when not inferable.
     */
    public static TypeBinding[] parameterTypes(LambdaExpression le, MethodBinding enclosing,
            int argIndex, LookupEnvironment env) {
        if (le == null) return null;
        TypeBinding[][] genericArgs = new TypeBinding[1][];
        ReferenceBinding target = functionalTarget(le, enclosing, argIndex, genericArgs);
        if (target == null) return null;
        MethodBinding sam = singleAbstractMethod(target);
        if (sam == null || sam.parameters == null) return null;
        TypeBinding[] vars = target.typeVariables();
        TypeBinding[] args = (genericArgs[0] != null) ? genericArgs[0] : declaringArguments(enclosing);
        TypeBinding[] out = new TypeBinding[sam.parameters.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = foldWildcard(substitute(sam.parameters[i], vars, args));
        }
        return out;
    }

    /**
     * 通配符形参按捕获近似折到它的界（JLS 5.1.10，IDEA 也这么显示）：
     * `Consumer&lt;? super String&gt;` 的 lambda 形参，显示和补全都该是 String，不是 `? super String`。
     * Wildcard parameters are folded to their bound as capture approximates them (JLS 5.1.10, which
     * is also how IDEA displays them): the lambda parameter of `Consumer&lt;? super String&gt;` shows
     * and completes as String, not as `? super String`.
     *
     * 不折会怎样：`forEach` 的目标类型解析成 `Consumer&lt;? super String&gt;` 之后形参就是通配符，
     * 成员查找拿不到 String 的方法（只剩 Object 的 9 个），补全直接失效。
     * Without the fold: once the target type of `forEach` resolves to `Consumer&lt;? super String&gt;`
     * the parameter is a wildcard, member lookup reaches no String method (only the 9 from Object)
     * and completion stops working.
     */
    private static TypeBinding foldWildcard(TypeBinding t) {
        int guard = 0;
        while (t instanceof WildcardBinding && guard++ < 8) {
            TypeBinding b = ((WildcardBinding) t).bound;
            if (b == null || b == t) break;
            t = b;
        }
        return t;
    }

    /**
     * 目标函数式接口: 已参数化的 resolvedType 直接用; raw 则取其泛型形态(Consumer&lt;T&gt;),
     * 之后靠类型变量替换把 T 换成实际类型。
     * Target functional interface: a parameterized `resolvedType` is used directly; a raw type
     * yields its generic form (`Consumer&lt;T&gt;`), whose `T` is then replaced by the actual type
     * through type-variable substitution.
     */
    private static ReferenceBinding functionalTarget(LambdaExpression le, MethodBinding enclosing,
            int argIndex, TypeBinding[][] outArgs) {
        TypeBinding t = le.resolvedType;
        // 注意顺序: RawTypeBinding 是 ParameterizedTypeBinding 的子类, 必须先判 raw
        // Order matters: RawTypeBinding extends ParameterizedTypeBinding, so raw is tested first.
        if (t instanceof RawTypeBinding) return ((RawTypeBinding) t).genericType();
        if (t instanceof ParameterizedTypeBinding) {
            // 只取泛型形态: 参数化绑定上调用 methods() 会让 ECJ 现造参数化方法,
            // 在已重置的 LookupEnvironment 中会触发类型 id 越界。此处只做展示需要的实参替换。
            // Generic form only: calling methods() on a parameterized binding makes ECJ build
            // parameterized methods, which overruns type ids in a reset LookupEnvironment. Only the
            // argument substitution needed for display is done here.
            ParameterizedTypeBinding ptb = (ParameterizedTypeBinding) t;
            outArgs[0] = ptb.arguments;
            // 泛型形态(非参数化)
            // Generic form (not parameterized).
            ReferenceBinding gen = ptb.genericType();
            return (gen != null) ? gen : ptb;
        }
        if (t instanceof ReferenceBinding) return (ReferenceBinding) t;
        // 未解析: 用外层调用形参的泛型形态兜底
        // Unresolved: fall back to the generic form of the enclosing call's parameter.
        if (enclosing != null && enclosing.parameters != null
                && argIndex >= 0 && argIndex < enclosing.parameters.length) {
            TypeBinding p = enclosing.parameters[argIndex];
            if (p instanceof RawTypeBinding) return ((RawTypeBinding) p).genericType();
            if (p instanceof ParameterizedTypeBinding) return (ReferenceBinding) p;
            if (p instanceof ReferenceBinding) return (ReferenceBinding) p;
        }
        return null;
    }

    /**
     * 声明类的类型实参(如 Iterable&lt;String&gt;.forEach 的 [String]); 非参数化返回 null
     * Type arguments of the declaring class (e.g. [String] for Iterable&lt;String&gt;.forEach);
     * null when it is not parameterized.
     */
    private static TypeBinding[] declaringArguments(MethodBinding enclosing) {
        if (enclosing == null) return null;
        ReferenceBinding dc = enclosing.declaringClass;
        if (dc instanceof ParameterizedTypeBinding) {
            return ((ParameterizedTypeBinding) dc).arguments;
        }
        return null;
    }

    /**
     * 单层类型变量替换: 形参恰为类类型变量时换成实际类型; 其它形态原样返回
     * Single-level type-variable substitution: a parameter that is a class type variable is
     * replaced by the actual type; any other shape is returned unchanged.
     */
    private static TypeBinding substitute(TypeBinding type, TypeBinding[] vars, TypeBinding[] args) {
        if (type == null || vars == null || args == null || vars.length != args.length) return type;
        if (type instanceof TypeVariableBinding) {
            for (int i = 0; i < vars.length; i++) {
                if (type == vars[i] && args[i] != null) return args[i];
            }
        }
        return type;
    }

    /**
     * 取唯一抽象方法(跳过 static/非抽象; ECJ 对二进制 default 方法的 isDefault() 可能为 false)
     * Takes the single abstract method (static and non-abstract ones are skipped; `isDefault()` may
     * be false for a binary default method in ECJ).
     */
    private static MethodBinding singleAbstractMethod(ReferenceBinding type) {
        MethodBinding[] ms = type.methods();
        if (ms == null) return null;
        MethodBinding found = null;
        for (MethodBinding m : ms) {
            if (m == null || m.isStatic() || m.isConstructor() || !m.isAbstract()) continue;
            if (m.declaringClass == null || m.selector == null) continue;
            String name = new String(m.selector);
            if ("equals".equals(name) || "hashCode".equals(name) || "toString".equals(name)) continue;
            // 多个抽象方法: 不是函数式接口
            // More than one abstract method: not a functional interface.
            if (found != null) return null;
            found = m;
        }
        return found;
    }
}
