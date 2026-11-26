package com.jide.compat;

import java.lang.reflect.*;

public final class MethodUtil {
    private MethodUtil() { }
    public static Object invoke(Method method, Object target, Object[] arguments)
            throws IllegalAccessException, InvocationTargetException {
        ReflectUtil.checkPackageAccess(method.getDeclaringClass());
        String owner=method.getDeclaringClass().getName();
        if(owner.equals("java.security.AccessController") || owner.equals("java.lang.reflect.Method") || owner.startsWith("java.lang.invoke."))
            throw new InvocationTargetException(new UnsupportedOperationException("invocation not supported"));
        return method.invoke(target, arguments);
    }
}
