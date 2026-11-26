package com.jide.app.lang.completion;

import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.TypeNames;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ClasspathTypeIndex {

    private final ProjectClasspath classpath;
    private final Map<String, ClassSignatures.ClassInfo> cache =
            new java.util.concurrent.ConcurrentHashMap<String, ClassSignatures.ClassInfo>();
    private static final ClassSignatures.ClassInfo MISSING = missing();

    private static ClassSignatures.ClassInfo missing() {
        return new ClassSignatures.ClassInfo("<missing>", null, new String[0], null, 0,
                new ClassSignatures.MethodInfo[0], new ClassSignatures.FieldInfo[0]);
    }

    private ClasspathTypeIndex(ProjectClasspath classpath) {
        this.classpath = classpath;
    }

    /**
     * classpath 为 null 时返回 null（调用方回退）。
     * Returns null when classpath is null, so the caller can fall back.
     */
    public static ClasspathTypeIndex of(ProjectClasspath classpath) {
        return (classpath == null) ? null : new ClasspathTypeIndex(classpath);
    }

    public static ClasspathTypeIndex of(String[] roots) {
        return of(ProjectClasspath.open(roots));
    }

    /**
     * 类型签名（点分名）；不存在返回 null。
     * Type signature for a dotted name; null when the type does not exist.
     */
    public ClassSignatures.ClassInfo type(String dottedName) {
        if (dottedName == null || classpath == null) return null;
        ClassSignatures.ClassInfo cached = cache.get(dottedName);
        if (cached != null) return (cached == MISSING) ? null : cached;
        ClassSignatures.ClassInfo info = load(dottedName);
        cache.put(dottedName, (info == null) ? MISSING : info);
        return info;
    }

    /**
     * 是否为已索引的类型（含负缓存查询）。
     * Whether the type is indexed (including negative-cache lookups).
     */
    public boolean has(String dottedName) {
        return type(dottedName) != null;
    }

    /**
     * 是否为已索引的包（点分名）。
     * Whether the dotted name is an indexed package.
     */
    public boolean isPackage(String dottedName) {
        return classpath != null && classpath.isPackage(dottedName);
    }

    /**
     * 工程源码类型，供标识符补全优先展示。
     * Project source types, shown first by identifier completion.
     */
    public java.util.Set<String> sourceTypeNames() {
        return classpath == null ? java.util.Collections.<String>emptySet()
                : classpath.sourceTypeNames();
    }

    public boolean isSourceType(String fqn) {
        return classpath != null && classpath.isSourceType(fqn);
    }

    public boolean isSourceTypeVisible(String fqn, String fromPackage) {
        return classpath != null && classpath.isSourceTypeVisible(fqn, fromPackage);
    }

    /**
     * 来自这份已打开的 classpath 的工作副本类型名；从不做冷启动的根扫描。
     * Working-copy names from this exact, already-open classpath; never performs a cold root scan.
     */
    public ProjectClasspath.WorkingCopyTypes workingCopyTypes(
            com.jide.app.project.ProjectSourceModel.Snapshot snapshot) {
        return classpath == null ? null : classpath.workingCopyTypes(snapshot);
    }

    // 按包枚举类型名（类型名补全）。
    // “已导入包里的类型”：否则 `import org.json.*;` 之后敲 `json` 什么也不提示。
    // 这里把包 -> 直接子类型简名建一次索引并缓存（类名快照很大，不能每次按键都遍历）。
    // Type names enumerated per package (type-name completion).
    // Types in imported packages: after `import org.json.*;`, typing `json` otherwise suggests
    // nothing.
    // The package-to-direct-subtype simple-name index is built once and cached, because the
    // class-name snapshot is large and cannot be walked on every keystroke.

    private volatile Map<String, List<String>> packageTypes;
    private volatile java.util.SortedMap<String, List<String>> binarySimpleNames;

    /**
     * 与非空简名前缀匹配的二进制类型名。有序名称快照由已索引的 classpath 一次建成，
     * 不打开 jar，也不读取类签名。只有匹配到的类才需要可见性检查。
     * Binary type names matching a nonempty simple-name prefix. The sorted
     * name snapshot is built once from the already indexed classpath, without opening
     * jars or reading class signatures. Only matching classes need visibility checks.
     */
    public List<String> binaryNamesMatching(String prefix, boolean caseSensitive) {
        return binaryNamesMatching(prefix, caseSensitive, CompletionMatching.PREFIX, EcjCompletionCore.Cancel.NEVER);
    }

    private List<String> binaryNamesMatching(String prefix, boolean caseSensitive, String mode,
            EcjCompletionCore.Cancel cancel) {
        if (classpath == null || prefix == null || prefix.length() == 0)
            return java.util.Collections.emptyList();
        java.util.SortedMap<String, List<String>> names = binarySimpleNames;
        if (names == null) {
            java.util.SortedMap<String, List<String>> built = buildBinarySimpleNames();
            synchronized (this) {
                names = binarySimpleNames;
                if (names == null) binarySimpleNames = names = built;
            }
        }
        List<String> out = new java.util.ArrayList<String>();
        String selected = CompletionMatching.normalize(mode);
        boolean literal = CompletionMatching.PREFIX.equals(selected);
        for (Map.Entry<String, List<String>> item : (literal ? names.tailMap(prefix) : names).entrySet()) {
            abortIfInterrupted();
            if (cancel != null && cancel.isCancelled()) throw new java.util.concurrent.CancellationException();
            if (literal && !item.getKey().regionMatches(true, 0, prefix, 0, prefix.length())) break;
            for (String fqn : item.getValue()) {
                String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
                if (CompletionMatching.matches(simple, prefix, caseSensitive, selected)) out.add(fqn);
            }
        }
        return out;
    }

    /**
     * 用批量可见性元数据补全类型名，不加载成员签名。
     * Complete type names using batched visibility metadata, without loading member signatures.
     */
    public List<String> visibleBinaryNamesMatching(String prefix, boolean caseSensitive,
            String fromPackage, EcjCompletionCore.Cancel cancel) {
        return visibleBinaryNamesMatching(prefix, caseSensitive, fromPackage, CompletionMatching.PREFIX, cancel);
    }

    public List<String> visibleBinaryNamesMatching(String prefix, boolean caseSensitive,
            String fromPackage, String mode, EcjCompletionCore.Cancel cancel) {
        if (cancel != null && cancel.isCancelled())
            throw new java.util.concurrent.CancellationException();
        List<String> names = binaryNamesMatching(prefix, caseSensitive, mode, cancel);
        Map<String, ProjectClasspath.BinaryTypeInfo> metadata = classpath == null
                ? java.util.Collections.<String, ProjectClasspath.BinaryTypeInfo>emptyMap()
                : classpath.binaryTypeInfo(names, cancel);
        List<String> out = new java.util.ArrayList<String>();
        String pkg = fromPackage == null ? "" : fromPackage;
        for (String name : names) {
            abortIfInterrupted();
            if (cancel != null && cancel.isCancelled())
                throw new java.util.concurrent.CancellationException();
            ProjectClasspath.BinaryTypeInfo info = metadata.get(name);
            if (info == null || info.nested
                    || (info.modifiers & ClassFileConstants.AccSynthetic) != 0) continue;
            String declaredPackage = TypeNames.packageOf(name);
            if (declaredPackage.length() == 0 && pkg.length() != 0) continue;
            if ((info.modifiers & ClassFileConstants.AccPublic) == 0
                    && !declaredPackage.equals(pkg)) continue;
            out.add(name);
        }
        return out;
    }

    private java.util.SortedMap<String, List<String>> buildBinarySimpleNames() {
        java.util.SortedMap<String, List<String>> out =
                new java.util.TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        for (String fqn : classpath.classNames()) {
            abortIfInterrupted();
            // 源码可见性与工作副本走自己的路径。
            // Source visibility/working copies have their own path.
            if (classpath.isSourceType(fqn)) continue;
            String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
            if (!javaIdentifier(simple)) continue;
            List<String> sameName = out.get(simple);
            if (sameName == null) {
                sameName = new java.util.ArrayList<String>();
                out.put(simple, sameName);
            }
            sameName.add(fqn);
        }
        for (Map.Entry<String, List<String>> item : out.entrySet()) {
            java.util.Collections.sort(item.getValue());
            item.setValue(java.util.Collections.unmodifiableList(item.getValue()));
        }
        return java.util.Collections.unmodifiableSortedMap(out);
    }

    private static void abortIfInterrupted() {
        if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException();
    }

    private static boolean javaIdentifier(String name) {
        if (name.length() == 0 || !Character.isJavaIdentifierStart(name.charAt(0))) return false;
        for (int i = 1; i < name.length(); i++)
            if (!Character.isJavaIdentifierPart(name.charAt(i))) return false;
        return true;
    }

    /**
     * 该包直接包含的类型简名（不含子包、不含嵌套类；按名排序，结果只读）。
     * 包不存在或索引为空时返回空表。
     * Simple names of the types directly in the package (no sub-packages, no nested classes;
     * sorted by name; the result is read-only). An absent package or an empty index gives an empty
     * list.
     */
    public List<String> simpleNamesIn(String packageName) {
        if (classpath == null || packageName == null || packageName.length() == 0) {
            return java.util.Collections.emptyList();
        }
        Map<String, List<String>> indexed = packageTypes;
        if (indexed == null) {
            synchronized (this) {
                indexed = packageTypes;
                if (indexed == null) {
                    indexed = buildPackageTypes();
                    // 完整建好后才发布给其他后台线程。
                    // Published to other background threads only when complete.
                    packageTypes = indexed;
                }
            }
        }
        List<String> hit = indexed.get(packageName);
        return (hit == null) ? java.util.Collections.<String>emptyList() : hit;
    }

    private Map<String, List<String>> buildPackageTypes() {
        Map<String, List<String>> out = new HashMap<String, List<String>>();
        java.util.Set<String> all = classpath.classNames();
        for (String fqn : all) {
            if (fqn == null) continue;
            int dot = fqn.lastIndexOf('.');
            // 默认包不参与按包枚举。
            // The default package takes no part in per-package enumeration.
            if (dot <= 0) continue;
            String simple = fqn.substring(dot + 1);
            // 嵌套类由 `Outer.` 路径给出。
            // Nested classes come from the `Outer.` path.
            if (simple.indexOf('$') >= 0) continue;
            String pkg = fqn.substring(0, dot);
            List<String> list = out.get(pkg);
            if (list == null) { list = new java.util.ArrayList<String>(); out.put(pkg, list); }
            list.add(simple);
        }
        for (List<String> list : out.values()) java.util.Collections.sort(list);
        return out;
    }

    // 成员表缓存。
    // 线性化 + 泛型替换 + 可见性过滤的结果只取决于（接收者类型, 访问上下文），与调用时机无关，
    // 因此按此键缓存 —— 补全路径同样受益。
    // Member table cache.
    // The result of linearization, generic substitution and visibility filtering depends only on
    // the receiver type and the access context, not on when the call happens,
    // so it is cached under that key, which the completion path also benefits from.

    private final Map<String, List<MemberTable.Member>> memberCache =
            new java.util.concurrent.ConcurrentHashMap<String, List<MemberTable.Member>>();

    /**
     * 缓存查询（未命中返回 null）。
     * Cache lookup; returns null on a miss.
     */
    public List<MemberTable.Member> membersGet(Object key) {
        return (key == null) ? null : memberCache.get(key.toString());
    }

    public void membersPut(Object key, List<MemberTable.Member> members) {
        if (key != null) memberCache.put(key.toString(), members);
    }

    public int memberCacheSize() {
        return memberCache.size();
    }

    private ClassSignatures.ClassInfo load(String dottedName) {
        try {
            return ClassSignatures.read(classpath.readClass(dottedName));
        } catch (Throwable t) {
            return null;
        }
    }

    public int cacheSize() {
        return cache.size();
    }
}
