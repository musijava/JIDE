package com.jide.app.toolchain;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public final class ProgramClassLoader extends ClassLoader {
    private final List<Root> roots = new ArrayList<Root>();
    private final Map<String, Class<?>> classes = new HashMap<String, Class<?>>();
    public ProgramClassLoader(String path, String opt, ClassLoader parent) throws Exception {
        super(parent);
        for (String item : path.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (item.length() > 0) roots.add(new Root(item, opt, this));
        }
    }
    @Override protected synchronized Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
        Class<?> type = classes.get(name);
        if (type == null) {
            if (requiresParent(name)) {
                type = parentClass(name);
            } else {
                try { type = findClass(name); }
                catch (ClassNotFoundException missing) { type = parentClass(name); }
            }
            classes.put(name, type);
        }
        if (resolve) resolveClass(type);
        return type;
    }
    private Class<?> parentClass(String name) throws ClassNotFoundException {
        return getParent() == null ? findSystemClass(name) : getParent().loadClass(name);
    }
    private static boolean requiresParent(String name) {
        // 核心/平台类的身份必须与 VM 和 APK 运行时一致。具体的 CodeSource
        // 桥接类由 CodeSourceCalls 注入到项目字节码中。
        // Core/platform identities must match the VM and APK's runtime. The exact
        // CodeSource bridge is injected into project bytecode by CodeSourceCalls.
        return name.startsWith("java.") || name.startsWith("android.")
                || name.startsWith("dalvik.") || name.startsWith("libcore.")
                || name.equals("com.jide.app.toolchain.RuntimeCodeSource")
                || name.startsWith("com.jide.app.toolchain.RuntimeCodeSource$");
    }
    @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        for (Root root : roots) {
            try { return root.findOwn(name); } catch (ClassNotFoundException missing) { }
        }
        throw new ClassNotFoundException(name);
    }
    @Override public URL getResource(String name) {
        URL resource = findResource(name);
        return resource != null ? resource : super.getResource(name);
    }
    @Override public Enumeration<URL> getResources(String name) throws java.io.IOException {
        LinkedHashSet<URL> resources = new LinkedHashSet<URL>();
        Enumeration<URL> own = findResources(name);
        while (own.hasMoreElements()) resources.add(own.nextElement());
        Enumeration<URL> inherited = super.getResources(name);
        while (inherited.hasMoreElements()) resources.add(inherited.nextElement());
        return Collections.enumeration(resources);
    }
    @Override protected URL findResource(String name) {
        for (Root root : roots) {
            URL resource = root.ownResource(name);
            if (resource != null) return resource;
        }
        return null;
    }
    @Override protected Enumeration<URL> findResources(String name) throws java.io.IOException {
        LinkedHashSet<URL> resources = new LinkedHashSet<URL>();
        for (Root root : roots) {
            Enumeration<URL> found = root.ownResources(name);
            while (found.hasMoreElements()) resources.add(found.nextElement());
        }
        return Collections.enumeration(resources);
    }
    static URL locationOf(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return loader instanceof Root ? ((Root) loader).location : null;
    }
    private static final class Root extends dalvik.system.DexClassLoader {
        final URL location;
        private final ProgramClassLoader owner;
        Root(String path, String opt, ProgramClassLoader owner) throws Exception {
            super(path, opt, null, owner);
            this.owner = owner;
            location = new File(path).toURI().toURL();
        }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // 所有 root 都直接进入 owner 的监视器。若先取 root 锁,
            // 相反方向的跨依赖查找就可能互相死锁。
            // All roots enter the owner's monitor directly. Taking a root lock
            // first would allow opposite cross-dependency lookups to deadlock.
            return owner.loadClass(name, resolve);
        }
        @Override public URL getResource(String name) { return owner.getResource(name); }
        @Override public Enumeration<URL> getResources(String name) throws java.io.IOException {
            return owner.getResources(name);
        }
        URL ownResource(String name) { return super.findResource(name); }
        Enumeration<URL> ownResources(String name) throws java.io.IOException { return super.findResources(name); }
        Class<?> findOwn(String name) throws ClassNotFoundException {
            Class<?> type = findLoadedClass(name);
            // 发起加载器的记录可能指向定义在另一个 root 中的类。
            // 绝不要用本 root 的 URL 注册那个类。
            // An initiating-loader record can refer to a class defined in a
            // different root. Never register that class with this root's URL.
            if (type == null || type.getClassLoader() != this) type = findClass(name);
            RuntimeCodeSource.register(type, location);
            return type;
        }
    }
}
