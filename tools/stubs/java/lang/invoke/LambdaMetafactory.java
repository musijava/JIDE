/*
 * 编译期桩: android.jar 不含 java.lang.invoke.LambdaMetafactory(运行时内部类),
 * 导致 ECJ 解析 lambda 时报"indirectly referenced"并放弃整单元分析。
 * 这里按 JDK 公开签名补齐, 仅用于编辑器内的类型解析/补全, 不参与运行。
 */
package java.lang.invoke;

public final class LambdaMetafactory {

    public static CallSite metafactory(MethodHandles.Lookup caller,
            String invokedName, MethodType invokedType, MethodType samMethodType,
            MethodHandle implMethod, MethodType instantiatedMethodType)
            throws LambdaConversionException {
        return null;
    }

    public static CallSite altMetafactory(MethodHandles.Lookup caller,
            String invokedName, MethodType invokedType, Object... args)
            throws LambdaConversionException {
        return null;
    }

    private LambdaMetafactory() { }
}
