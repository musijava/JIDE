package com.jide.app.toolchain;

import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Map;
import java.util.WeakHashMap;

public final class RuntimeCodeSource {
    private static final Map<Class<?>, URL> LOCATIONS = new WeakHashMap<Class<?>, URL>();
    private static final Map<ProtectionDomain, CodeSource> SOURCES = new WeakHashMap<ProtectionDomain, CodeSource>();
    private RuntimeCodeSource() { }
    public static synchronized void register(Class<?> type, URL location) { LOCATIONS.put(type, location); }
    public static ProtectionDomain getProtectionDomain(Class<?> type) {
        if (type == null) throw new NullPointerException("class");
        URL location;
        synchronized (RuntimeCodeSource.class) { location = LOCATIONS.get(type); }
        if (location == null) location = ProgramClassLoader.locationOf(type);
        if (location == null) return type.getProtectionDomain();
        CodeSource source = new CodeSource(location, (Certificate[]) null);
        ProtectionDomain domain = new ProtectionDomain(source, null, type.getClassLoader(), null);
        synchronized (RuntimeCodeSource.class) { SOURCES.put(domain, source); }
        return domain;
    }
    public static CodeSource getCodeSource(ProtectionDomain domain) {
        if (domain == null) throw new NullPointerException("protection domain");
        synchronized (RuntimeCodeSource.class) {
            CodeSource source = SOURCES.get(domain);
            if (source != null) return source;
        }
        return domain.getCodeSource();
    }
}
