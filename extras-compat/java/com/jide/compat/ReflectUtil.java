package com.jide.compat;

public final class ReflectUtil {
    private ReflectUtil() { }
    public static Class<?> forName(String name) throws ClassNotFoundException { checkPackageAccess(name); return Class.forName(name); }
    public static void checkPackageAccess(Class<?> type) { checkPackageAccess(type.getName()); }
    public static void checkPackageAccess(String name) {
        SecurityManager manager = System.getSecurityManager();
        if (manager == null) return;
        while(name.startsWith("[")) name = name.substring(1);
        if(name.startsWith("L") && name.endsWith(";")) name = name.substring(1,name.length()-1);
        int dot = name.lastIndexOf('.'); if(dot >= 0) manager.checkPackageAccess(name.substring(0,dot));
    }
}
