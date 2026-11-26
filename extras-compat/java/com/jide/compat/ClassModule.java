package com.jide.compat;

/** Actual class loader ownership for the JMX provider classifier on a runtime without named modules. */
public final class ClassModule {
    private final ClassLoader loader;
    private ClassModule(Class<?> type){loader=type.getClassLoader();}
    public static ClassModule of(Class<?> type){return new ClassModule(type);}
    public ClassLoader getClassLoader(){return loader;}
    public String getName(){return null;}
    public boolean isNamed(){return false;}
}
