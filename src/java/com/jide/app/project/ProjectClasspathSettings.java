package com.jide.app.project;

import java.util.LinkedHashSet;
import java.util.List;

public final class ProjectClasspathSettings {

    private ProjectClasspathSettings() { }




    /**
     * 拼装诊断/补全用的类路径: JDK 桩在前(它们是 bootclasspath 语义), 项目依赖(jide.json 的
     * lib 目录下的 jar)其后, 项目源码目录放最后(源码根 = javac 的 sourcepath, 二进制优先)。
     * Classpath for diagnostics and completion: JDK stubs first (they carry bootclasspath semantics),
     * then the project dependencies (jars under the jide.json lib directory), and the project source
     * directory last (source root = javac sourcepath, binaries first).
     *
     * 源码根是"工程内跨文件引用"能解析的前提: `import server.MainServer;` 里的 `MainServer`
     * 在工程自己的 `.java` 里, 既不在 jar 也不是 `.class` —— 不给源码根, 编辑器永远报"无法解析"
     * 跳过空项与不存在的路径(卸载/清理后不该让整条链路失效), 并去重。
     * The source root is the precondition for resolving cross-file references inside the project: the
     * `MainServer` in `import server.MainServer;` lives in the project's own `.java` files, not in a jar
     * and not in a `.class`; without the source root the editor always reports it as unresolvable.
     * Empty items and non-existent paths are skipped (an uninstall or cleanup must not break the whole
     * chain) and duplicates are removed.
     */
    public static String[] roots(String javaCore, String javaStubs, List<String> projectJars,
            String projectSrc) {
        LinkedHashSet<String> out = new LinkedHashSet<String>();
        addIfPresent(out, javaCore);
        addIfPresent(out, javaStubs);
        if (projectJars != null) {
            for (String j : projectJars) addIfPresent(out, j);
        }
        addIfPresent(out, projectSrc);
        return out.toArray(new String[0]);
    }

    /**
     * 补全也需要项目源码根，否则兄弟 Java 文件里的类型和成员永远不会出现在候选中。
     * 补全解析在后台执行并可取消；调用方应丢弃过期结果。
     * Completion also needs the project source root, otherwise types and members in sibling Java files
     * never appear as candidates.
     * Completion resolution runs in the background and is cancellable; callers should discard stale results.
     */
    public static String[] completionRoots(String javaCore, String javaStubs,
            List<String> projectJars, String projectSrc) {
        return roots(javaCore, javaStubs, projectJars, projectSrc);
    }

    /**
     * 存在的路径就收(jar 是文件, 源码根是目录, 两者都要收)。
     * Accept any path that exists (a jar is a file and a source root is a directory; both are accepted).
     */
    private static void addIfPresent(LinkedHashSet<String> out, String path) {
        if (path == null) return;
        String s = path.trim();
        if (s.length() == 0) return;
        if (!new java.io.File(s).exists()) return;
        out.add(s);
    }
}
