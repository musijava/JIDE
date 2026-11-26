package com.jide.app.lang.completion;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

import java.io.File;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.project.ProjectFiles;
import com.jide.app.project.ProjectSourceModel;
import com.jide.app.toolchain.JavaToolchain;

public final class ProjectClasspath implements INameEnvironment {

    private static final int MAX_CACHE_ENTRIES = 8;
    private static final Map<String, ProjectClasspath> CACHE =
            new LinkedHashMap<String, ProjectClasspath>(16, .75f, true);
    private static final Map<String, FutureTask<ProjectClasspath>> BUILDING =
            new HashMap<String, FutureTask<ProjectClasspath>>();
    private static volatile long environmentGeneration;

    /**
     * 类型在哪个根、根内什么路径。
     * The root that holds a type, and its path inside that root.
     */
    private static final class Location {
        final int root;
        final String path; // jar 条目名或目录内相对路径(以 '/' 分隔) / Jar entry name or relative path
        Location(int root, String path) {
            this.root = root;
            this.path = path;
        }
    }

    private final String[] roots;
    private final boolean[] archiveRoots;
    private volatile WorkingCopies workingCopies;
    private final Map<String, Location> classes = new HashMap<String, Location>();
    /**
     * 源码目录里的类型: 全名 -> 源文件(等价 sourcepath; 二进制找不到时才用)。
     * Types in the source directories, full name to source file, equivalent to sourcepath and
     * used only when no binary is found.
     */
    private final Map<String, Location> sources = new HashMap<String, Location>();
    private static final class SourceVisibility {
        final long stamp;
        final boolean declared;
        final boolean isPublic;
        SourceVisibility(long stamp, boolean declared, boolean isPublic) {
            this.stamp = stamp;
            this.declared = declared;
            this.isPublic = isPublic;
        }
    }
    private final Map<String, SourceVisibility> publicSourceTypes =
            new java.util.concurrent.ConcurrentHashMap<String, SourceVisibility>();
    /**
     * 已读过的二进制类型(全名 -> 答案)。`ClassFileReader` 完整初始化后可跨 Compiler 实例复用 ——
     * 每次按键都重新解压+解析 java.* 类文件是纯浪费(带源码根后引用面变大, 这笔开销被放大)。
     * 只缓存真正被引用到的类型, 不预读整包。
     * Binary types already read, full name to answer. A fully initialized `ClassFileReader` is
     * reused across Compiler instances, since unzipping and parsing java.* class files on every
     * keystroke is pure waste, and source roots enlarge the referenced surface. Only types
     * actually referenced are cached; whole packages are never preloaded.
     */
    private final Map<String, NameEnvironmentAnswer> binCache =
            new java.util.concurrent.ConcurrentHashMap<String, NameEnvironmentAnswer>();
    public static final class BinaryTypeInfo {
        public final int modifiers;
        public final boolean nested;
        private BinaryTypeInfo(int modifiers, boolean nested) {
            this.modifiers = modifiers;
            this.nested = nested;
        }
    }
    private static final BinaryTypeInfo MISSING_BINARY_INFO = new BinaryTypeInfo(0, false);
    private final Map<String, BinaryTypeInfo> binaryInfo =
            new java.util.concurrent.ConcurrentHashMap<String, BinaryTypeInfo>();
    private final Set<String> packages = new HashSet<String>();

    private ProjectClasspath(String[] rootPaths) throws Exception {
        roots = rootPaths.clone();
        archiveRoots = new boolean[roots.length];
        for (int i = 0; i < roots.length; i++) {
            abortIfInterrupted();
            File f = new File(roots[i]);
            if (f.isDirectory()) {
                indexDir(i, f, f);
            } else if (f.isFile()) {
                archiveRoots[i] = true;
                try (ZipFile z = new ZipFile(f)) {
                    indexZip(i, z);
                }
            }
        }
        abortIfInterrupted();
    }

    private static void abortIfInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException("classpath indexing interrupted");
        }
    }

    /**
     * 打开(或取缓存)多根类路径; 空列表返回 null。
     * Opens a multi-root classpath or takes the cached one; an empty list returns null.
     */
    public static ProjectClasspath open(String[] rootPaths) {
        if (rootPaths == null || rootPaths.length == 0) return null;
        final String[] requestedRoots = rootPaths.clone();
        while (!Thread.currentThread().isInterrupted()) {
            long generation = environmentGeneration;
            String key = keyOf(requestedRoots, generation);
            FutureTask<ProjectClasspath> build;
            synchronized (CACHE) {
                if (generation != environmentGeneration) continue;
                ProjectClasspath cached = CACHE.get(key);
                if (cached != null) return cached;
                build = BUILDING.get(key);
                if (build == null) {
                    build = new FutureTask<ProjectClasspath>(
                            new java.util.concurrent.Callable<ProjectClasspath>() {
                                @Override public ProjectClasspath call() throws Exception {
                                    return new ProjectClasspath(requestedRoots);
                                }
                            });
                    BUILDING.put(key, build);
                }
            }
            // FutureTask 共用一次冷构建，但磁盘 I/O 与等待都不持有 CACHE。
            // FutureTask shares one cold build, but neither disk I/O nor waiting owns CACHE.
            build.run();
            ProjectClasspath result;
            try {
                result = build.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException failed) {
                synchronized (CACHE) {
                    if (BUILDING.get(key) == build) BUILDING.remove(key);
                }
                // 被中断的构建者不得污染仍然健康的并发等待者。
                // An interrupted builder must not poison a healthy concurrent waiter.
                if (failed.getCause() instanceof java.util.concurrent.CancellationException
                        && !Thread.currentThread().isInterrupted()) continue;
                return null;
            }
            String currentKey = keyOf(requestedRoots);
            synchronized (CACHE) {
                if (BUILDING.get(key) == build) BUILDING.remove(key);
                // 并发的失效或根更新不能发布旧的编译环境。
                // A concurrent invalidation/root update cannot publish an old environment.
                if (generation != environmentGeneration || !key.equals(currentKey)) continue;
                ProjectClasspath cached = CACHE.get(key);
                if (cached != null) return cached;
                CACHE.put(key, result);
                while (CACHE.size() > MAX_CACHE_ENTRIES) {
                    CACHE.remove(CACHE.keySet().iterator().next());
                }
                return result;
            }
        }
        return null;
    }

    /**
     * 单根便捷入口。
     * Convenience entry for a single root.
     */
    public static ProjectClasspath open(String rootPath) {
        return (rootPath == null) ? null : open(new String[] { rootPath });
    }

    /**
     * 每次分析各自的工作副本。编辑器从不改动缓存下来的磁盘环境。
     * Per-analysis working copies. The cached disk environment is never modified by an editor.
     */
    public static INameEnvironment open(String[] rootPaths, ProjectSourceModel.Snapshot snapshot) {
        ProjectClasspath base = open(rootPaths);
        if (base == null || snapshot == null || snapshot.sources().isEmpty()) return base;
        return base.workingCopies(snapshot);
    }

    public static final class WorkingCopyTypes {
        public final Map<String, Boolean> types;
        public final Set<String> replacedTypes;

        private WorkingCopyTypes(Map<String, Boolean> types, Set<String> replacedTypes) {
            this.types = Collections.unmodifiableMap(new HashMap<String, Boolean>(types));
            this.replacedTypes = Collections.unmodifiableSet(new HashSet<String>(replacedTypes));
        }
    }

    public static WorkingCopyTypes workingCopyTypes(String[] rootPaths,
            ProjectSourceModel.Snapshot snapshot) {
        ProjectClasspath base = open(rootPaths);
        if (base == null) {
            return new WorkingCopyTypes(Collections.<String, Boolean>emptyMap(),
                    Collections.<String>emptySet());
        }
        return base.workingCopyTypes(snapshot);
    }

    /**
     * 复用已持有的环境，不打开也不重建类路径根。
     * Reuse an already-held environment without opening or rebuilding classpath roots.
     */
    public WorkingCopyTypes workingCopyTypes(ProjectSourceModel.Snapshot snapshot) {
        if (snapshot == null || snapshot.sources().isEmpty())
            return new WorkingCopyTypes(Collections.<String, Boolean>emptyMap(),
                    Collections.<String>emptySet());
        return workingCopies(snapshot).typeNames;
    }

    private WorkingCopies workingCopies(ProjectSourceModel.Snapshot snapshot) {
        WorkingCopies cached = workingCopies;
        if (cached != null && cached.snapshot == snapshot) return cached;
        WorkingCopies built = new WorkingCopies(this, snapshot);
        // 这份不可变叠加层可能被多个编译器实例共享；最多只保留一份。
        // The immutable overlay may be shared by compiler instances; retain at most one.
        workingCopies = built;
        return built;
    }

    private static final class WorkingCopies implements INameEnvironment {
        private final ProjectClasspath base;
        private final ProjectSourceModel.Snapshot snapshot;
        private final WorkingCopyTypes typeNames;
        private final Map<String, SourceUnit> types = new HashMap<String, SourceUnit>();
        private final Set<String> paths = new HashSet<String>();
        private final Set<String> packages = new HashSet<String>();

        WorkingCopies(ProjectClasspath base, ProjectSourceModel.Snapshot snapshot) {
            this.base = base;
            this.snapshot = snapshot;
            Map<String, Boolean> visibility = new HashMap<String, Boolean>();
            Set<String> replaced = new HashSet<String>();
            Set<String> directoryRoots = new HashSet<String>();
            for (int i = 0; i < base.roots.length; i++) {
                if (!base.archiveRoots[i] && new File(base.roots[i]).isDirectory()) {
                    directoryRoots.add(ProjectSourceModel.normalizePath(base.roots[i]));
                }
            }
            for (Map.Entry<String, String> entry : snapshot.sources().entrySet()) {
                abortIfInterrupted();
                String path = ProjectSourceModel.normalizePath(entry.getKey());
                if (!path.endsWith(".java") || !underRoot(path, directoryRoots)) continue;
                paths.add(path);
                CompilationUnitDeclaration parsed = EcjDiagnosticsCore.parseAst(entry.getValue());
                char[][] declaredPackage = parsed != null && parsed.currentPackage != null
                        && parsed.currentPackage.tokens != null ? parsed.currentPackage.tokens
                                : SourceUnit.packageNameOf(entry.getValue());
                SourceUnit source = new SourceUnit(path, 0, entry.getValue(), declaredPackage);
                String pkg = packageName(source.packageName);
                for (String ancestor = pkg; ancestor.length() > 0;) {
                    packages.add(ancestor);
                    int dot = ancestor.lastIndexOf('.');
                    ancestor = dot < 0 ? "" : ancestor.substring(0, dot);
                }
                if (parsed == null || parsed.types == null) continue;
                for (TypeDeclaration type : parsed.types) {
                    if (type == null || type.name == null || type.name.length == 0) continue;
                    String name = new String(type.name);
                    String qualified = pkg.length() == 0 ? name : pkg + "." + name;
                    if (!types.containsKey(qualified)) {
                        types.put(qualified, source);
                        visibility.put(qualified, (type.modifiers & ClassFileConstants.AccPublic) != 0
                                && new File(path).getName().equals(name + ".java"));
                    }
                }
            }
            for (Map.Entry<String, Location> entry : base.sources.entrySet()) {
                Location loc = entry.getValue();
                if (paths.contains(ProjectSourceModel.normalizePath(
                        new File(base.roots[loc.root], loc.path).getPath()))) replaced.add(entry.getKey());
            }
            typeNames = new WorkingCopyTypes(visibility, replaced);
        }

        private static boolean underRoot(String path, Set<String> directoryRoots) {
            for (String root : directoryRoots) {
                if (path.equals(root) || path.startsWith(root.endsWith(File.separator)
                        ? root : root + File.separator)) return true;
            }
            return false;
        }

        private NameEnvironmentAnswer find(String qualified) {
            abortIfInterrupted();
            SourceUnit source = types.get(qualified);
            if (source == null) {
                int dollar = qualified.indexOf('$');
                if (dollar > 0) source = types.get(qualified.substring(0, dollar));
            }
            if (source != null) return new NameEnvironmentAnswer(source, null);
            Location old = base.sources.get(qualified);
            if (old == null) {
                int dollar = qualified.indexOf('$');
                if (dollar > 0) old = base.sources.get(qualified.substring(0, dollar));
            }
            // 工作副本里被删除或改名的声明，绝不能从磁盘或输出目录复活。
            // Deleted/renamed declarations in a working copy must not resurrect from disk/output.
            if (old != null && paths.contains(ProjectSourceModel.normalizePath(
                    new File(base.roots[old.root], old.path).getPath()))) return null;
            return base.find(qualified);
        }

        @Override public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
            if (compoundTypeName == null || compoundTypeName.length == 0) return null;
            char[][] pkg = new char[compoundTypeName.length - 1][];
            System.arraycopy(compoundTypeName, 0, pkg, 0, pkg.length);
            return find(fqcn(compoundTypeName[compoundTypeName.length - 1], pkg));
        }
        @Override public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
            return find(fqcn(typeName, packageName));
        }
        @Override public boolean isPackage(char[][] parentPackageName, char[] packageName) {
            String qualified = fqcn(packageName, parentPackageName);
            return packages.contains(qualified) || base.isPackage(qualified);
        }
        @Override public void cleanup() { }
    }

    /**
     * 清空索引缓存。目录根的子目录内容变化不会改变根目录自身的戳, 故工程重建/编译输出更新后
     * 由调用方显式失效(对应 IDEA 的 VFS 变更事件); jar 根重建会因文件戳变化自动失效。
     * Clears the index cache. Changes inside a directory root do not alter the root's own stamp,
     * so a project rebuild or a refreshed output directory asks the caller to invalidate
     * explicitly, as IDEA's VFS change events do; a rebuilt jar root invalidates itself through
     * its changed file stamp.
     */
    public static void invalidate() {
        synchronized (CACHE) {
            environmentGeneration++;
            CACHE.clear();
            BUILDING.clear();
        }
        SourceUnit.invalidate();
    }

    /**
     * 类路径标识 = 根路径 + 修改时间 + 大小。
     * 既作索引缓存键, 也作补全复用快照的环境标识(根被重建时两者都会失效)。
     * Classpath identity: root paths with their modification times and sizes. It serves as the
     * index cache key and as the environment identity of a completion reuse snapshot, so both
     * invalidate when a root is rebuilt.
     */
    public static String keyOf(String[] rootPaths) {
        return keyOf(rootPaths, environmentGeneration);
    }

    private static String keyOf(String[] rootPaths, long generation) {
        StringBuilder sb = new StringBuilder().append(generation).append('\n');
        if (rootPaths == null || rootPaths.length == 0) return sb.toString();
        for (String r : rootPaths) {
            File f = new File(r);
            sb.append(r).append('|').append(f.lastModified()).append('|').append(f.length()).append('\n');
        }
        return sb.toString();
    }

    private void indexZip(int root, ZipFile z) {
        Enumeration<? extends ZipEntry> en = z.entries();
        while (en.hasMoreElements()) {
            abortIfInterrupted();
            ZipEntry e = en.nextElement();
            String n = e.getName();
            // 嵌套类也要索引: 类文件签名里会直接引用 java.lang.invoke.MethodHandles$Lookup 这类二进制名,
            // 只靠"经外部类绑定解析"会让 ECJ 报"indirectly referenced"并中止整单元分析
            // Nested classes are indexed too: class-file signatures reference binary names such as
            // java.lang.invoke.MethodHandles$Lookup directly, and resolving them only through the
            // outer class makes ECJ report them as indirectly referenced and abort the analysis.
            if (!n.endsWith(".class") || !indexable(n)) continue;
            putClass(root, n, n.substring(0, n.length() - 6).replace('/', '.'));
        }
    }

    private void indexDir(int root, File base, File dir) {
        abortIfInterrupted();
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            abortIfInterrupted();
            if (f.isDirectory()) {
                indexDir(root, base, f);
                continue;
            }
            String name = f.getName();
            String rel = relativePath(base, f);
            if (name.endsWith(".class")) {
                if (!indexable(rel)) continue;
                putClass(root, rel, rel.substring(0, rel.length() - 6).replace('/', '.'));
            } else if (name.endsWith(".java")) {
                if (!indexable(rel)) continue;
                indexSource(root, rel, f);
            }
        }
    }

    /**
     * 一个 .java 可声明多个顶层类型；按文件名索引会漏掉合法的同包辅助类型。
     * One .java file can declare several top-level types; indexing by file name would miss the
     * legal same-package helper types.
     */
    private void indexSource(int root, String path, File file) {
        String primary = path.substring(0, path.length() - 5).replace('/', '.');
        putSource(root, path, primary);
        SourceUnit source = SourceUnit.of(file);
        if (source == null) return;
        String pkg = packageName(source.packageName);
        if (!pkg.equals(com.jide.app.lang.TypeNames.packageOf(primary))) return;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(new String(source.contents));
        if (unit == null || unit.types == null) return;
        for (TypeDeclaration td : unit.types) {
            if (td == null || td.name == null || td.name.length == 0) continue;
            String simple = new String(td.name);
            putSource(root, path, pkg.length() == 0 ? simple : pkg + "." + simple);
        }
    }

    private static String relativePath(File base, File f) {
        String b = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.startsWith(b)) {
            p = p.substring(b.length());
            if (p.startsWith(File.separator)) p = p.substring(1);
        }
        return p.replace(File.separatorChar, '/');
    }

    /**
     * 该条目是否进索引(包与类型都从 class 条目路径推出来, 所以过滤必须在这里)。
     * Whether an entry enters the index; packages and types are both derived from the class-entry
     * path, so the filter belongs here.
     *
     * - `META-INF/`: JAR 规范里是元数据目录, 不是 Java 包 —— 包里根本没有同名的包
     * (名字含 `-`, 不是合法标识符)。多版本 JAR 的可选类就放在 `META-INF/versions/<N>/`,
     * 于是不过滤会让 `META-INF`、`META-INF.versions`… 变成"包"、`...module-info` 变成"类型",
     * 并且真的出现在 import 补全里
     * - `META-INF/` is a metadata directory in the JAR specification, not a Java package, and no
     *   package of that name exists because the name contains `-` and is not a valid identifier.
     *   Optional classes of a multi-release JAR live in `META-INF/versions/<N>/`, so without this
     *   filter `META-INF` and `META-INF.versions` become packages and `...module-info` becomes a
     *   type, and both reach import completion.
     * - `module-info` / `package-info`: JLS 7.4 的编译单元声明, 不是可引用的类型。
     * - `module-info` / `package-info` are compilation-unit declarations of JLS 7.4, not
     *   referenceable types.
     */
    private static boolean indexable(String path) {
        if (path == null) return false;
        if (path.equals("META-INF") || path.startsWith("META-INF/")) return false;
        int slash = path.lastIndexOf('/');
        String base = (slash < 0) ? path : path.substring(slash + 1);
        return !base.equals("module-info.class") && !base.equals("package-info.class")
                && !base.equals("module-info.java") && !base.equals("package-info.java");
    }

    private void putClass(int root, String path, String fqcn) {
        if (!classes.containsKey(fqcn)) {
            classes.put(fqcn, new Location(root, path)); // 先到先得 / First writer wins
        }
        // 所有祖先路径登记为包(如 java、java.lang), 否则 isPackage 误判
        // Every ancestor path is registered as a package, java and java.lang for instance, or
        // isPackage misjudges.
        int slash = path.lastIndexOf('/');
        while (slash > 0) {
            packages.add(path.substring(0, slash).replace('/', '.'));
            slash = path.lastIndexOf('/', slash - 1);
        }
        int first = path.indexOf('/');
        if (first > 0) packages.add(path.substring(0, first));
    }

    /**
     * 登记一个源码类型(与 putClass 同口径: 先到先得 + 登记祖先包)。
     * Registers a source type on the same terms as putClass: first writer wins and ancestor
     * packages are registered.
     */
    private void putSource(int root, String path, String fqcn) {
        if (!sources.containsKey(fqcn)) {
            sources.put(fqcn, new Location(root, path));
        }
        int slash = path.lastIndexOf('/');
        while (slash > 0) {
            packages.add(path.substring(0, slash).replace('/', '.'));
            slash = path.lastIndexOf('/', slash - 1);
        }
        int first = path.indexOf('/');
        if (first > 0) packages.add(path.substring(0, first));
    }

    private static String fqcn(char[] typeName, char[][] packageName) {
        StringBuilder sb = new StringBuilder();
        if (packageName != null) {
            for (char[] p : packageName) {
                if (sb.length() > 0) sb.append('.');
                sb.append(p);
            }
        }
        if (sb.length() > 0) sb.append('.');
        return sb.append(typeName).toString();
    }

    @Override
    public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
        StringBuilder sb = new StringBuilder();
        if (compoundTypeName != null) {
            for (char[] c : compoundTypeName) {
                if (sb.length() > 0) sb.append('.');
                sb.append(c);
            }
        }
        return find(sb.toString());
    }

    @Override
    public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
        return find(fqcn(typeName, packageName));
    }

    private NameEnvironmentAnswer find(String fqcn) {
        Location loc = classes.get(fqcn);
        if (loc == null) return sourceAnswer(fqcn);
        NameEnvironmentAnswer cached = binCache.get(fqcn);
        if (cached != null) return new NameEnvironmentAnswer(cached.getBinaryType(), null);
        try {
            ClassFileReader cfr;
            if (archiveRoots[loc.root]) {
                try (ZipFile zip = new ZipFile(roots[loc.root])) {
                    cfr = ClassFileReader.read(zip, loc.path, true);
                }
            } else {
                cfr = ClassFileReader.read(new File(roots[loc.root], loc.path), true);
            }
            if (cfr != null) {
                // 默认读取器会惰性解码可变的方法/字段元数据。
                // 先完成这项解码，并发编译器才不会通过 binCache 看到共享答案。
                // Default readers lazily decode mutable method/field metadata. Finish that work
                // before concurrent compilers can observe the shared answer through binCache.
                NameEnvironmentAnswer ans = new NameEnvironmentAnswer(cfr, null);
                binCache.put(fqcn, ans);
                // ECJ 会把编译器本地的 moduleBinding 写进答案。
                // 绝不暴露缓存的原型: 只有初始化后的二进制元数据可以共享。
                // ECJ writes a compiler-local moduleBinding into the answer. Never expose
                // the cached prototype: only the initialized binary metadata can be shared.
                return new NameEnvironmentAnswer(cfr, null);
            }
        } catch (Throwable ignore) { }
        return null;
    }

    /**
     * 源码目录里的类型 -> 编译单元答案(ECJ 会把它当成待编译的单元一起解析, 与 javac 的
     * sourcepath 一样按需加载)。嵌套类 `a.b.Outer$Inner` 回到外层源文件 `a/b/Outer.java`。
     * A type in a source directory becomes a compilation-unit answer, which ECJ parses as a unit
     * to compile and loads on demand as javac's sourcepath does. A nested class
     * `a.b.Outer$Inner` maps back to the outer source file `a/b/Outer.java`.
     */
    private NameEnvironmentAnswer sourceAnswer(String fqcn) {
        Location loc = sources.get(fqcn);
        if (loc == null) {
            int dollar = fqcn.indexOf('$');
            if (dollar > 0) loc = sources.get(fqcn.substring(0, dollar));
        }
        if (loc == null) return null;
        servedSources.add(loc.path);
        SourceUnit unit = SourceUnit.of(new File(roots[loc.root], loc.path));
        return (unit == null) ? null : new NameEnvironmentAnswer(unit, null);
    }

    @Override
    public boolean isPackage(char[][] parentPackageName, char[] packageName) {
        return isPackage(fqcn(packageName, parentPackageName));
    }

    /**
     * 是否为已索引的包(点分名); 供限定名定位"最外层失败段"。
     * Whether a dotted name is an indexed package; qualified-name lookup uses it to find the
     * outermost failing segment.
     */
    public boolean isPackage(String dottedPackageName) {
        return dottedPackageName != null && packages.contains(dottedPackageName);
    }

    /**
     * 按 findType 的顺序，第一个提供该二进制名的类路径根。
     * The first classpath root supplying this binary name, in the same order as findType.
     */
    public String binaryRoot(String dottedName) {
        Location location = classes.get(dottedName);
        return location == null ? null : roots[location.root];
    }

    @Override
    public void cleanup() {
        // 不保留 ZipFile 句柄；缓存的不可变元数据仍可服务其他分析。
        // No retained ZipFile handles; cached immutable metadata may still serve other analyses.
    }

    /**
     * 按点分名读类文件(供类型索引读取签名); 不存在/读取失败返回 null。
     * Reads a class file by dotted name for the type index to read its signature; a missing or
     * unreadable file returns null.
     */
    public ClassFileReader readClass(String dottedName) {
        if (dottedName == null) return null;
        Location loc = classes.get(dottedName);
        if (loc == null) return null;
        try {
            if (archiveRoots[loc.root]) {
                try (ZipFile zip = new ZipFile(roots[loc.root])) {
                    return ClassFileReader.read(zip, loc.path);
                }
            }
            return ClassFileReader.read(new File(roots[loc.root], loc.path));
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 按名字查询读取轻量元数据。每批查询中每个归档最多打开一次，并在返回前关闭；
     * 已缓存的条目无需访问归档。取消绝不会发布不完整的候选列表或缺失类型的条目。
     * Read lightweight metadata for one name query. Each archive is opened at most once
     * for the batch and closed before returning; cached entries need no archive access.
     * Cancellation never publishes an incomplete candidate list or a missing-type entry.
     */
    public Map<String, BinaryTypeInfo> binaryTypeInfo(java.util.Collection<String> names,
            EcjCompletionCore.Cancel cancel) {
        Map<String, BinaryTypeInfo> out = new HashMap<String, BinaryTypeInfo>();
        Map<Integer, java.util.List<String>> pending =
                new LinkedHashMap<Integer, java.util.List<String>>();
        for (String name : names) {
            abortTypeQuery(cancel);
            BinaryTypeInfo cached = binaryInfo.get(name);
            if (cached == null) {
                NameEnvironmentAnswer answer = binCache.get(name);
                if (answer != null && answer.getBinaryType() instanceof ClassFileReader) {
                    ClassFileReader reader = (ClassFileReader) answer.getBinaryType();
                    cached = new BinaryTypeInfo(reader.getModifiers(), reader.isNestedType());
                    binaryInfo.put(name, cached);
                }
            }
            if (cached != null) {
                if (cached != MISSING_BINARY_INFO) out.put(name, cached);
                continue;
            }
            Location loc = classes.get(name);
            if (loc == null) continue;
            java.util.List<String> rootNames = pending.get(loc.root);
            if (rootNames == null) {
                rootNames = new java.util.ArrayList<String>();
                pending.put(loc.root, rootNames);
            }
            rootNames.add(name);
        }
        for (Map.Entry<Integer, java.util.List<String>> batch : pending.entrySet()) {
            abortTypeQuery(cancel);
            int root = batch.getKey();
            if (archiveRoots[root]) {
                try (ZipFile zip = new ZipFile(roots[root])) {
                    for (String name : batch.getValue()) {
                        abortTypeQuery(cancel);
                        readBinaryTypeInfo(name, zip, cancel, out);
                    }
                } catch (java.io.IOException unavailable) {
                    // 不要把临时不可用的根变成缓存里的缺失类型。
                    // Do not turn a temporarily unavailable root into cached missing types.
                }
            } else {
                for (String name : batch.getValue()) {
                    abortTypeQuery(cancel);
                    readBinaryTypeInfo(name, null, cancel, out);
                }
            }
        }
        abortTypeQuery(cancel);
        return out;
    }

    private void readBinaryTypeInfo(String name, ZipFile zip, EcjCompletionCore.Cancel cancel,
            Map<String, BinaryTypeInfo> out) {
        BinaryTypeInfo info = binaryInfo.get(name);
        if (info == null) {
            Location loc = classes.get(name);
            try {
                ClassFileReader reader = zip != null ? ClassFileReader.read(zip, loc.path)
                        : ClassFileReader.read(new File(roots[loc.root], loc.path));
                info = reader == null ? MISSING_BINARY_INFO
                        : new BinaryTypeInfo(reader.getModifiers(), reader.isNestedType());
            } catch (java.io.IOException | org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException invalid) {
                info = MISSING_BINARY_INFO;
            }
            abortTypeQuery(cancel);
            binaryInfo.put(name, info);
        }
        if (info != MISSING_BINARY_INFO) out.put(name, info);
    }

    private static void abortTypeQuery(EcjCompletionCore.Cancel cancel) {
        abortIfInterrupted();
        if (cancel != null && cancel.isCancelled())
            throw new java.util.concurrent.CancellationException("type-name query cancelled");
    }

    /**
     * 已索引的包名快照(供 import 补全枚举; 返回只读副本, 避免调用方改动内部状态)。
     * 包集合在索引阶段由 jar 目录项/文件路径建立, 因此 import 补全不依赖任何解析结果 ——
     * 文件有语法错时同样可用。
     * A snapshot of the indexed package names, used to enumerate imports for completion; the set
     * is read-only so callers cannot change internal state. The index builds these names from jar
     * entries and file paths, so import completion depends on no analysis result and still works
     * while a file has syntax errors.
     */
    public java.util.Set<String> packageNames() {
        return new java.util.HashSet<String>(packages);
    }

    /**
     * 一个源文件当编译单元用(带按文件戳的文本缓存: 每次按键都要问类型, 不能每次都读盘)。
     * 包名以文件里声明的为准(不靠路径猜: 文件放错目录时路径是错的, 声明才是真值)。
     * A source file used as a compilation unit, with a text cache keyed by file stamp, because
     * every keystroke asks for types and must not read the disk each time. The package names are
     * the ones the file declares: a misplaced file has a wrong path, and the declaration is true.
     */
    private static final class SourceUnit implements ICompilationUnit {
        private static final Map<String, SourceUnit> CACHE = new HashMap<String, SourceUnit>();
        private static long generation;

        static void invalidate() {
            synchronized (CACHE) {
                generation++;
                CACHE.clear();
            }
        }

        private final String path;
        private final long stamp;
        private final char[] contents;
        private final char[] mainTypeName;
        private final char[][] packageName;

        private SourceUnit(String path, long stamp, String text) {
            this(path, stamp, text, packageNameOf(text));
        }

        private SourceUnit(String path, long stamp, String text, char[][] packageName) {
            this.path = path;
            this.stamp = stamp;
            this.contents = text.toCharArray();
            // ECJ 主类型身份属于文件；首个声明可能只是公开主类型前面的辅助类。
            // ECJ's primary type identity belongs to the file; the first declaration may only be a
            // helper class ahead of the public primary type.
            String fileName = new File(path).getName();
            this.mainTypeName = fileName.substring(0, fileName.length() - 5).toCharArray();
            this.packageName = packageName;
        }

        static SourceUnit of(File f) {
            try {
                long stamp = f.lastModified() * 31 + f.length();
                String key = f.getAbsolutePath();
                long readGeneration;
                synchronized (CACHE) {
                    readGeneration = generation;
                    SourceUnit cached = CACHE.get(key);
                    if (cached != null && cached.stamp == stamp) return cached;
                }
                String text = readTextPlain(f);
                SourceUnit unit = new SourceUnit(key, stamp, text);
                synchronized (CACHE) {
                    // 失效与读盘并发时，旧请求可以用本次结果，但不能把它写回新一代缓存。
                    // When invalidation races a disk read, the old request may use this result but
                    // must not write it back into the new generation's cache.
                    if (readGeneration == generation) {
                        // 简单上界: 只做缓存, 不占着内存。
                        // A simple bound: it is only a cache, not a memory owner.
                        if (CACHE.size() > 256) CACHE.clear();
                        CACHE.put(key, unit);
                    }
                }
                return unit;
            } catch (Throwable t) {
                return null;   // 读不了(权限/编码)就当这个类型不存在, 不打断整次解析 / Treat unreadable files as absent
            }
        }

        /**
         * 直接读文本(UTF-8)。不经 {@link ProjectFiles}/{@link JavaToolchain}: 那两个类里引用了
         * `dalvik.system.DexClassLoader`, 一加载就把整条解析链拖成"设备专属"—— 本类是主机可测的,
         * 读文件必须只用纯 java.io。
         * Reads text as UTF-8 directly. {@link ProjectFiles} and {@link JavaToolchain} reference
         * `dalvik.system.DexClassLoader`, whose loading makes the whole analysis chain
         * device-only, while this class stays host-testable, so file reads use plain java.io.
         */
        private static String readTextPlain(File f) throws java.io.IOException {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
                return new String(b.toByteArray(), "UTF-8");
            } finally {
                in.close();
            }
        }

        @Override public char[] getFileName() { return path.toCharArray(); }
        @Override public char[] getContents() { return contents; }
        @Override public char[] getMainTypeName() { return mainTypeName; }
        @Override public char[][] getPackageName() { return packageName; }
        @Override public boolean ignoreOptionalProblems() { return false; }

        /**
         * 文件里声明的包名(没有 package 声明 -> 空数组 = 默认包)。
         * The package names the file declares; without a package declaration an empty array,
         * which means the default package.
         */
        static char[][] packageNameOf(String text) {
            if (text == null) return new char[0][];
            int i = 0, n = text.length();
            while (i < n) {
                char c = text.charAt(i);
                // 行注释。
                // A line comment.
                if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                    while (i < n && text.charAt(i) != '\n') i++;
                    continue;
                }
                // 块注释。
                // A block comment.
                if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                    i += 2;
                    while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) i++;
                    i += 2;
                    continue;
                }
                // 字符串/字符字面量。
                // A string or character literal.
                if (c == '"' || c == '\'') {
                    char q = c;
                    i++;
                    while (i < n && text.charAt(i) != q) {
                        if (text.charAt(i) == '\\') i++;
                        i++;
                    }
                    i++;
                    continue;
                }
                if (Character.isJavaIdentifierStart(c)) {
                    int s0 = i;
                    while (i < n && Character.isJavaIdentifierPart(text.charAt(i))) i++;
                    String word = text.substring(s0, i);
                    // 只看第一个词。
                    // Only the first word counts.
                    if (!"package".equals(word)) continue;
                    while (i < n && Character.isWhitespace(text.charAt(i))) i++;
                    int s1 = i;
                    while (i < n && (Character.isJavaIdentifierPart(text.charAt(i)) || text.charAt(i) == '.')) i++;
                    String dotted = text.substring(s1, i).trim();
                    if (dotted.length() == 0) return new char[0][];
                    String[] parts = dotted.split("\\.");
                    char[][] out = new char[parts.length][];
                    for (int k = 0; k < parts.length; k++) out[k] = parts[k].toCharArray();
                    return out;
                }
                i++;
            }
            return new char[0][];
        }
    }

    /**
     * 已索引的类型全名快照（类文件和项目源码；供 import 与类型名补全枚举）。
     * A snapshot of the indexed type names, class files and project sources, for import and
     * type-name completion.
     */
    public java.util.Set<String> classNames() {
        java.util.Set<String> names = new java.util.HashSet<String>(classes.keySet());
        names.addAll(sources.keySet());
        return names;
    }

    /**
     * 项目源码根中可直接引用的顶层类型名。
     * Top-level type names in the project source roots that can be referenced directly.
     */
    public java.util.Set<String> sourceTypeNames() {
        return new java.util.HashSet<String>(sources.keySet());
    }

    public boolean isSourceType(String fqn) {
        return sources.containsKey(fqn);
    }

    /**
     * 同包类型可见；跨包仅公开顶层类型可见。声明包与目录不符时不提供候选。
     * Same-package types are visible; across packages only public top-level types are. A
     * declaration whose package does not match its directory offers no candidate.
     */
    public boolean isSourceTypeVisible(String fqn, String fromPackage) {
        Location loc = sources.get(fqn);
        if (loc == null) return false;
        SourceUnit src = SourceUnit.of(new File(roots[loc.root], loc.path));
        if (src == null) return false;
        String declaredPackage = packageName(src.packageName);
        String indexedPackage = com.jide.app.lang.TypeNames.packageOf(fqn);
        if (!indexedPackage.equals(declaredPackage)) return false;
        boolean samePackage = indexedPackage.equals(fromPackage == null ? "" : fromPackage);
        if (!samePackage && indexedPackage.length() == 0) return false;
        SourceVisibility cached = publicSourceTypes.get(fqn);
        if (cached != null && cached.stamp == src.stamp)
            return cached.declared && (samePackage || cached.isPublic);
        boolean declared = false;
        boolean isPublic = false;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(new String(src.contents));
        if (unit != null && unit.types != null) {
            String simple = com.jide.app.lang.TypeNames.simpleOf(fqn);
            for (TypeDeclaration td : unit.types) {
                if (td != null && td.name != null && simple.equals(new String(td.name))) {
                    declared = true;
                    // 跨包可导入的公开类型必须定义在同名文件中。
                    // A public type importable across packages must be defined in the file of that name.
                    String fileName = new File(loc.path).getName();
                    isPublic = (td.modifiers & ClassFileConstants.AccPublic) != 0
                            && fileName.equals(simple + ".java");
                    break;
                }
            }
        }
        publicSourceTypes.put(fqn, new SourceVisibility(src.stamp, declared, isPublic));
        return declared && (samePackage || isPublic);
    }

    private static String packageName(char[][] tokens) {
        if (tokens == null || tokens.length == 0) return "";
        StringBuilder out = new StringBuilder();
        for (char[] token : tokens) {
            if (out.length() > 0) out.append('.');
            out.append(token);
        }
        return out.toString();
    }

    /**
     * 已索引类型数(供诊断/测试)。
     * Number of indexed types, for diagnostics and tests.
     */
    public int typeCount() {
        return classes.size();
    }

    /**
     * 源码目录里索引到的类型数。
     * Number of types indexed from the source directories.
     */
    public int sourceCount() {
        return sources.size();
    }

    /**
     * 本次实例已按需读进的源文件数(闭包大小; 供诊断/性能取证)。
     * Number of source files this instance has read on demand, the closure size, for diagnostics
     * and performance work.
     */
    public int sourceAnswersServed() {
        return servedSources.size();
    }

    private final java.util.Set<String> servedSources = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
}
