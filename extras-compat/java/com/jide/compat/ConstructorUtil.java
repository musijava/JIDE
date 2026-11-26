package com.jide.compat;

import java.lang.reflect.Constructor;

public final class ConstructorUtil {
    private ConstructorUtil() { }
    public static Constructor<?> getConstructor(Class<?> type, Class<?>[] arguments) throws NoSuchMethodException {
        ReflectUtil.checkPackageAccess(type); return type.getConstructor(arguments);
    }
}
