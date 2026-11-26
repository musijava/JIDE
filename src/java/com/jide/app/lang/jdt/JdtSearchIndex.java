package com.jide.app.lang.jdt;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.internal.codeassist.ISearchRequestor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ExtraFlags;
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Argument;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.RecordComponent;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.IBinaryType;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.ExtraCompilerModifiers;
import org.eclipse.jdt.internal.compiler.parser.Parser;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

public final class JdtSearchIndex {
    public static final class Cache {
        private static final int MAX_CATALOGUES = 4, MAX_CATALOGUE_ENTRIES = 80000, MAX_SOURCES = 192;
        private static final long MAX_SOURCE_CHARS = 4L * 1024 * 1024;
        private final Map<String, Catalogue> catalogues = new LinkedHashMap<String, Catalogue>(8, .75f, true);
        private final Map<SourceKey, SourceFragment> sources = new LinkedHashMap<SourceKey, SourceFragment>(32, .75f, true);
        private long generation, chars, catalogueBuilds, sourceParses;
        public Cache() { }
        public synchronized void clear() { generation++; catalogues.clear(); sources.clear(); chars = 0; }
        public synchronized long catalogueBuilds() { return catalogueBuilds; }
        public synchronized long sourceParses() { return sourceParses; }

        private Catalogue catalogue(List<File> roots, IProgressMonitor monitor) throws IOException {
            StringBuilder key = new StringBuilder();
            for (File root : roots) {
                checkCancelled(monitor);
                File file = root.getCanonicalFile();
                key.append(file.getPath().length()).append(':').append(file.getPath()).append(':')
                        .append(file.lastModified()).append(':').append(file.length()).append('\n');
            }
            long epoch;
            synchronized (this) {
                Catalogue cached = catalogues.get(key.toString());
                if (cached != null) return cached;
                epoch = generation;
            }
            Catalogue built = scanCatalogue(roots, monitor);
            checkCancelled(monitor);
            synchronized (this) {
                if (epoch != generation) return built;
                Catalogue winner = catalogues.get(key.toString());
                if (winner != null) return winner;
                catalogueBuilds++;
                if (built.entries.size() > MAX_CATALOGUE_ENTRIES) return built;
                catalogues.put(key.toString(), built);
                int entries = 0;
                for (Catalogue value : catalogues.values()) entries += value.entries.size();
                while (catalogues.size() > MAX_CATALOGUES || entries > MAX_CATALOGUE_ENTRIES) {
                    String oldest = catalogues.keySet().iterator().next();
                    entries -= catalogues.remove(oldest).entries.size();
                }
                return built;
            }
        }

        private SourceFragment source(Source source, IProgressMonitor monitor) throws IOException {
            SourceKey key = new SourceKey(new File(source.filePath).getCanonicalPath(), source.source);
            long epoch;
            synchronized (this) {
                SourceFragment cached = sources.get(key);
                if (cached != null) return cached;
                epoch = generation;
            }
            SourceFragment built = sourceFragment(new Source(source.qualifiedName, key.path, source.source), monitor);
            checkCancelled(monitor);
            synchronized (this) {
                if (epoch != generation) return built;
                SourceFragment winner = sources.get(key);
                if (winner != null) return winner;
                sourceParses++;
                if (key.text.length() > MAX_SOURCE_CHARS) return built;
                sources.put(key, built);
                chars += key.text.length();
                while (sources.size() > MAX_SOURCES || chars > MAX_SOURCE_CHARS) {
                    SourceKey oldest = sources.keySet().iterator().next();
                    sources.remove(oldest);
                    chars -= oldest.text.length();
                }
                return built;
            }
        }
    }

    private static final class SourceKey {
        final String path, text;
        final int hash;
        SourceKey(String path, String text) { this.path = path; this.text = text; hash = 31 * path.hashCode() + text.hashCode(); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return other instanceof SourceKey && path.equals(((SourceKey) other).path) && text.equals(((SourceKey) other).text);
        }
    }

    private static final class Catalogue {
        final Map<String, Entry> entries;
        final Set<String> packages;
        Catalogue(Map<String, Entry> entries, Set<String> packages) {
            this.entries = Collections.unmodifiableMap(entries);
            this.packages = Collections.unmodifiableSet(packages);
        }
    }

    private static final class SourceFragment {
        final Map<String, Entry> entries;
        final Map<String, Source> names;
        final String pkg, primary;
        SourceFragment(Map<String, Entry> entries, Map<String, Source> names, String pkg, String primary) {
            this.entries = Collections.unmodifiableMap(entries);
            this.names = Collections.unmodifiableMap(names);
            this.pkg = pkg;
            this.primary = primary;
        }
    }

    /**
     * 一次操作独占它的归档句柄；元数据条目不保留这些句柄。
     * One operation owns its archive handles; metadata entries never retain them.
     */
    private static final class ArchiveReads implements AutoCloseable {
        private final Map<File, ZipFile> archives = new LinkedHashMap<File, ZipFile>(8, .75f, true);
        ZipFile open(File file) throws IOException {
            ZipFile zip = archives.get(file);
            if (zip == null) {
                if (archives.size() >= 32) {
                    File oldest = archives.keySet().iterator().next();
                    ZipFile evicted = archives.remove(oldest);
                    evicted.close();
                }
                zip = new ZipFile(file);
                archives.put(file, zip);
            }
            return zip;
        }
        @Override public void close() {
            IOException failure = null;
            for (ZipFile zip : archives.values()) try { zip.close(); }
            catch (IOException problem) { if (failure == null) failure = problem; else failure.addSuppressed(problem); }
            archives.clear();
            if (failure != null) throw new IllegalStateException("Cannot close classpath archive", failure);
        }
    }

    public static final class Source {
        /**
         * 调用方可选提示；以解析出的声明为准。
         * Optional caller hint; parsed declarations are authoritative.
         */
        public final String qualifiedName;
        public final String filePath;
        public final String source;

        public Source(String qualifiedName, String filePath, String source) {
            if (filePath == null || source == null) throw new NullPointerException();
            this.qualifiedName = qualifiedName == null ? "" : qualifiedName;
            this.filePath = filePath;
            this.source = source;
        }
    }

    private static final class Constructor {
        final int modifiers;
        final char[] signature;
        final char[][] parameterTypes;
        final char[][] parameterNames;

        Constructor(int modifiers, char[] signature, char[][] types, char[][] names) {
            this.modifiers = modifiers;
            this.signature = signature;
            this.parameterTypes = types;
            this.parameterNames = names;
        }
    }

    private static final class Type {
        final String packageName;
        final String simpleName;
        final String[] enclosing;
        final int modifiers;
        final int extraFlags;
        final String document;
        final List<Constructor> constructors;

        Type(String pkg, String name, String[] enclosing, int modifiers, int extraFlags,
                String document, List<Constructor> constructors) {
            this.packageName = pkg;
            this.simpleName = name;
            this.enclosing = enclosing;
            this.modifiers = modifiers;
            this.extraFlags = extraFlags;
            this.document = document;
            this.constructors = constructors;
        }

        String qualifier() {
            StringBuilder result = new StringBuilder(packageName);
            for (String name : enclosing) {
                if (result.length() != 0) result.append('.');
                result.append(name);
            }
            return result.toString();
        }
    }

    private static final class Entry {
        final String binaryName;
        final File root;
        final String path;
        final boolean archive;
        volatile Type metadata;
        volatile boolean loaded;

        Entry(String name, Type type) {
            binaryName = name;
            root = null;
            path = null;
            archive = false;
            metadata = type;
            loaded = true;
        }

        Entry(String name, File root, String path, boolean archive) {
            binaryName = name;
            this.root = root;
            this.path = path;
            this.archive = archive;
        }

        Type type(ArchiveReads reads) {
            if (loaded) return metadata;
            synchronized (this) {
                if (loaded) return metadata;
                try {
                    ClassFileReader reader = readBinary(reads);
                    if (reader == null || reader.isAnonymous() || reader.isLocal()
                            || binaryName.endsWith(".package-info") || binaryName.equals("package-info")
                            || (reader.getModifiers() & ClassFileConstants.AccSynthetic) != 0) {
                        loaded = true;
                        return null;
                    }
                    String actual = new String(reader.getName()).replace('/', '.');
                    int dot = actual.lastIndexOf('.');
                    String pkg = dot < 0 ? "" : actual.substring(0, dot);
                    String simple = actual.substring(dot + 1);
                    String[] enclosing = new String[0];
                    if (reader.isMember()) {
                        char[] innerName = reader.getInnerSourceName();
                        char[] outerName = reader.getEnclosingTypeName();
                        if (innerName == null || outerName == null) {
                            loaded = true;
                            return null;
                        }
                        simple = new String(innerName);
                        String outer = new String(outerName).replace('/', '.');
                        enclosing = outer.substring(pkg.length() == 0 ? 0 : pkg.length() + 1).split("\\$");
                    }
                    List<Constructor> constructors = new ArrayList<Constructor>();
                    IBinaryMethod[] methods = reader.getMethods();
                    if (methods != null) for (IBinaryMethod method : methods) {
                        if (!method.isConstructor()
                                || (method.getModifiers() & ClassFileConstants.AccSynthetic) != 0) continue;
                        char[][] parameters = Signature.getParameterTypes(method.getMethodDescriptor());
                        boolean outerParameter = reader.isMember()
                                && (reader.getModifiers() & ClassFileConstants.AccStatic) == 0;
                        int offset = outerParameter && parameters.length != 0 ? 1 : 0;
                        char[][] types = new char[parameters.length - offset][];
                        char[][] signatures = new char[types.length][];
                        for (int i = 0; i < types.length; i++) {
                            signatures[i] = parameters[i + offset];
                            types[i] = Signature.toCharArray(signatures[i]);
                        }
                        char[] signature = method.getGenericSignature();
                        if (signature == null) signature = Signature.createMethodSignature(signatures, new char[] {'V'});
                        char[][] names = method.getArgumentNames();
                        if (names != null && offset != 0 && names.length == parameters.length)
                            names = Arrays.copyOfRange(names, offset, names.length);
                        if (names != null && names.length != types.length) names = null;
                        constructors.add(new Constructor(method.getModifiers(), signature, types, names));
                    }
                    metadata = new Type(pkg, simple, enclosing, reader.getModifiers(),
                            ExtraFlags.getExtraFlags(reader), archive ? root.getPath() + "|" + path
                            : new File(root, path).getPath(), Collections.unmodifiableList(constructors));
                    loaded = true;
                    return metadata;
                } catch (IOException failure) {
                    throw new IllegalStateException("Cannot read classpath declaration " + binaryName, failure);
                } catch (ClassFormatException failure) {
                    throw new IllegalStateException("Invalid classpath declaration " + binaryName, failure);
                }
            }
        }

        /**
         * 新建且完成初始化的 reader 没有打开的归档，也没有编译器绑定。
         * A fresh, fully initialized reader has no open archive and no compiler bindings.
         */
        ClassFileReader readBinary() throws IOException, ClassFormatException {
            return readBinary(null);
        }
        ClassFileReader readBinary(ArchiveReads reads) throws IOException, ClassFormatException {
            ClassFileReader reader;
            if (archive) {
                if (reads != null) reader = ClassFileReader.read(reads.open(root), path, true);
                else try (ZipFile zip = new ZipFile(root)) { reader = ClassFileReader.read(zip, path, true); }
            } else {
                reader = ClassFileReader.read(new File(root, path), true);
            }
            if (reader == null || !binaryName.equals(new String(reader.getName()).replace('/', '.')))
                throw new IOException("Class name does not match its classpath entry: " + path);
            return reader;
        }
    }

    private final Map<String, Entry> entries;
    private final Map<String, Entry> binaryEntries;
    private final Map<String, Source> sourcesByType;
    private final Set<String> sourceRoots;
    private final Set<String> packages;

    public JdtSearchIndex(List<Source> sources, List<File> classpathRoots) throws IOException {
        this(sources, classpathRoots, null);
    }

    public JdtSearchIndex(List<Source> sources, List<File> classpathRoots, IProgressMonitor monitor)
            throws IOException {
        this(sources, classpathRoots, monitor, null);
    }

    JdtSearchIndex(List<Source> sources, List<File> classpathRoots, IProgressMonitor monitor, Cache cache)
            throws IOException {
        if (sources == null || classpathRoots == null) throw new NullPointerException();
        Catalogue catalogue = cache == null ? scanCatalogue(classpathRoots, monitor) : cache.catalogue(classpathRoots, monitor);
        Map<String, Entry> indexed = new TreeMap<String, Entry>(catalogue.entries);
        Set<String> packageNames = new TreeSet<String>(catalogue.packages);
        Map<String, Source> files = new LinkedHashMap<String, Source>();
        for (Source source : sources) {
            checkCancelled(monitor);
            if (source == null) throw new NullPointerException("source");
            // 覆盖层的身份是源文件，不是可变的编译单元。
            // Overlay identity is the source file, not a mutable compilation unit.
            files.put(source.filePath, source);
        }
        Map<String, Source> sourceNames = new LinkedHashMap<String, Source>();
        Set<String> sourceRootNames = new TreeSet<String>();
        // 解析保留每个类，包括声明搜索中隐藏的类。
        // Resolution keeps every class, even classes hidden from declaration searches.
        Map<String, Entry> binaries = catalogue.entries;
        for (Source source : files.values()) {
            checkCancelled(monitor);
            SourceFragment fragment = cache == null ? sourceFragment(source, monitor) : cache.source(source, monitor);
            addPackage(fragment.pkg, packageNames);
            if (fragment.primary != null) sourceRootNames.add(fragment.primary);
            for (Map.Entry<String, Entry> entry : fragment.entries.entrySet()) {
                Source existing = sourceNames.get(entry.getKey());
                Source incoming = fragment.names.get(entry.getKey());
                if (existing != null && !existing.filePath.equals(incoming.filePath))
                    throw new IllegalArgumentException("Duplicate source declaration " + entry.getKey() + " in "
                            + existing.filePath + " and " + incoming.filePath);
                indexed.put(entry.getKey(), entry.getValue());
            }
            sourceNames.putAll(fragment.names);
        }
        // 源覆盖层还会隐藏该源中已删除的过时编译成员。
        // A source overlay also hides stale compiled members removed from that source.
        java.util.Iterator<Map.Entry<String, Entry>> candidates = indexed.entrySet().iterator();
        while (candidates.hasNext()) {
            checkCancelled(monitor);
            Map.Entry<String, Entry> candidate = candidates.next();
            if (candidate.getValue().root != null
                    && sourceShadows(candidate.getKey(), sourceNames, sourceRootNames, binaries, monitor)) candidates.remove();
        }
        this.entries = Collections.unmodifiableMap(indexed);
        this.binaryEntries = Collections.unmodifiableMap(binaries);
        this.sourcesByType = Collections.unmodifiableMap(sourceNames);
        this.sourceRoots = Collections.unmodifiableSet(sourceRootNames);
        this.packages = Collections.unmodifiableSet(packageNames);
    }

    private static Catalogue scanCatalogue(List<File> roots, IProgressMonitor monitor) throws IOException {
        Map<String, Entry> indexed = new TreeMap<String, Entry>();
        Set<String> packages = new TreeSet<String>();
        for (File input : roots) {
            checkCancelled(monitor);
            if (input == null) throw new NullPointerException("classpath root");
            File root = input.getCanonicalFile();
            if (!root.exists()) throw new IOException("Missing classpath root: " + root);
            if (root.getName().endsWith(".jmod"))
                throw new IllegalArgumentException("JMOD/module paths are unsupported; use an unnamed classpath");
            if (root.isDirectory()) scanDirectory(root, root, indexed, packages, monitor);
            else try (ZipFile zip = new ZipFile(root)) {
                Enumeration<? extends ZipEntry> files = zip.entries();
                while (files.hasMoreElements()) {
                    checkCancelled(monitor);
                    ZipEntry entry = files.nextElement();
                    if (!entry.isDirectory()) addBinary(root, entry.getName(), true, indexed, packages);
                }
            }
        }
        checkCancelled(monitor);
        return new Catalogue(indexed, packages);
    }

    private static SourceFragment sourceFragment(Source source, IProgressMonitor monitor) {
        checkCancelled(monitor);
        CompilationUnitDeclaration parsed = parse(source);
        checkCancelled(monitor);
        if (parsed.moduleDeclaration != null)
            throw new IllegalArgumentException("Named module sources are unsupported: " + source.filePath);
        String pkg = parsed.currentPackage == null ? ""
                : new String(CharOperation.concatWith(parsed.currentPackage.tokens, '.'));
        Map<String, Entry> entries = new LinkedHashMap<String, Entry>();
        Map<String, Source> names = new LinkedHashMap<String, Source>();
        String fileName = new File(source.filePath).getName();
        String primary = fileName.endsWith(".java") ? (pkg.length() == 0 ? "" : pkg + ".")
                + fileName.substring(0, fileName.length() - 5) : null;
        if (fileName.equals("package-info.java")) names.put(primary, source);
        if (parsed.types != null) for (TypeDeclaration type : parsed.types)
            addSource(source, pkg, new String[0], 0, type, entries, names, monitor);
        checkCancelled(monitor);
        return new SourceFragment(entries, names, pkg, primary);
    }

    /**
     * 二进制名加上规范成员名别名，都指向不可变的源文本。
     * Binary names plus canonical member-name aliases, all pointing to immutable source text.
     */
    public Map<String, Source> sourcesByType() { return sourcesByType; }

    public boolean hasPackage(String packageName) { return packages.contains(packageName); }

    public Set<String> packages() { return packages; }

    /**
     * 二进制解析与候选的可见性、嵌套和合成标志无关。
     * Binary resolution is independent of candidate visibility, nesting and synthetic flags.
     */
    public IBinaryType binaryType(String name, IProgressMonitor monitor) {
        checkCancelled(monitor);
        Entry entry = binaryEntries.get(name);
        // 编译器查找通常用 '$'，这里也接受规范的嵌套类型名。
        // Compiler lookups normally use '$'; also accept canonical nested type names.
        if (entry == null) {
            String nested = name;
            for (int dot = nested.lastIndexOf('.'); dot >= 0; dot = nested.lastIndexOf('.', dot - 1)) {
                checkCancelled(monitor);
                nested = nested.substring(0, dot) + '$' + nested.substring(dot + 1);
                Entry candidate = binaryEntries.get(nested);
                if (candidate == null || sourceShadows(candidate.binaryName, sourcesByType, sourceRoots,
                        binaryEntries, monitor)) continue;
                try {
                    ClassFileReader binary = candidate.readBinary();
                    if (canonicalMemberName(name, binary, monitor)) return binary;
                } catch (IOException failure) {
                    throw new IllegalStateException("Cannot read classpath declaration " + candidate.binaryName, failure);
                } catch (ClassFormatException failure) {
                    throw new IllegalStateException("Invalid classpath declaration " + candidate.binaryName, failure);
                }
            }
            return null;
        }
        if (entry == null || sourceShadows(entry.binaryName, sourcesByType, sourceRoots, binaryEntries, monitor)) return null;
        try {
            IBinaryType binary = entry.readBinary();
            checkCancelled(monitor);
            return binary;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read classpath declaration " + entry.binaryName, failure);
        } catch (ClassFormatException failure) {
            throw new IllegalStateException("Invalid classpath declaration " + entry.binaryName, failure);
        }
    }

    /**
     * '$' 在顶层名里合法；只有真实的成员元数据才能证明点号别名。
     * '$' is legal in a top-level name; only actual member metadata proves a dotted alias.
     */
    private boolean canonicalMemberName(String name, ClassFileReader binary, IProgressMonitor monitor)
            throws IOException, ClassFormatException {
        checkCancelled(monitor);
        char[] inner = binary.getInnerSourceName(), enclosing = binary.getEnclosingTypeName();
        if (!binary.isMember() || inner == null || enclosing == null) return false;
        String suffix = "." + new String(inner);
        if (!name.endsWith(suffix)) return false;
        String outer = name.substring(0, name.length() - suffix.length());
        String enclosingName = new String(enclosing).replace('/', '.');
        if (outer.equals(enclosingName)) return true;
        Entry parent = binaryEntries.get(enclosingName);
        return parent != null && !sourceShadows(enclosingName, sourcesByType, sourceRoots, binaryEntries, monitor)
                && canonicalMemberName(outer, parent.readBinary(), monitor);
    }

    private static boolean sourceShadows(String binaryName, Map<String, Source> sources, Set<String> roots,
            Map<String, Entry> binaries, IProgressMonitor monitor) {
        if (sources.containsKey(binaryName) || roots.contains(binaryName)) return true;
        boolean potential = false;
        for (int dollar = binaryName.lastIndexOf('$'); dollar >= 0; dollar = binaryName.lastIndexOf('$', dollar - 1)) {
            String enclosing = binaryName.substring(0, dollar);
            if (sources.containsKey(enclosing) || roots.contains(enclosing)) { potential = true; break; }
        }
        if (!potential) return false;
        // '$' 可能属于顶层标识符。
        // A '$' may belong to a top-level identifier.
        // 先跟踪真实的外层元数据(含局部与匿名类)，再隐藏该二进制。
        // Follow real enclosing metadata, local/anonymous classes included, before hiding it.
        Set<String> seen = new TreeSet<String>();
        Entry entry = binaries.get(binaryName);
        while (entry != null && seen.add(entry.binaryName)) {
            checkCancelled(monitor);
            try {
                char[] enclosing = entry.readBinary().getEnclosingTypeName();
                if (enclosing == null) return false;
                String name = new String(enclosing).replace('/', '.');
                if (sources.containsKey(name) || roots.contains(name)) return true;
                entry = binaries.get(name);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot read classpath declaration " + entry.binaryName, failure);
            } catch (ClassFormatException failure) {
                throw new IllegalStateException("Invalid classpath declaration " + entry.binaryName, failure);
            }
        }
        return false;
    }

    public void findPackages(char[] prefix, ISearchRequestor requestor) {
        findPackages(prefix, requestor, null);
    }

    public void findPackages(char[] prefix, ISearchRequestor requestor, IProgressMonitor monitor) {
        checkCancelled(monitor);
        String query = prefix == null ? "" : new String(prefix);
        for (String pkg : packages) {
            checkCancelled(monitor);
            if (pkg.length() != 0 && pkg.startsWith(query)) requestor.acceptPackage(pkg.toCharArray());
        }
    }

    public void findTypes(char[] prefix, boolean findMembers, int matchRule, int searchFor,
            boolean resolveDocumentName, ISearchRequestor requestor, IProgressMonitor monitor) {
        searchTypes(prefix, findMembers, matchRule, searchFor, requestor, monitor);
    }

    public void findTypes(char[] prefix, boolean findMembers, int matchRule, int searchFor,
            ISearchRequestor requestor, IProgressMonitor monitor) {
        searchTypes(prefix, findMembers, matchRule, searchFor, requestor, monitor);
    }

    public void findTypes(char[] prefix, boolean findMembers, boolean camelCaseMatch, int searchFor,
            ISearchRequestor requestor) {
        int rule = SearchPattern.R_PREFIX_MATCH;
        if (camelCaseMatch) rule |= SearchPattern.R_CAMELCASE_MATCH;
        searchTypes(prefix, findMembers, rule, searchFor, requestor, null);
    }

    public void findExactTypes(char[] name, boolean findMembers, int searchFor, ISearchRequestor requestor) {
        findExactTypes(name, findMembers, searchFor, requestor, null);
    }

    public void findExactTypes(char[] name, boolean findMembers, int searchFor,
            ISearchRequestor requestor, IProgressMonitor monitor) {
        searchTypes(name, findMembers, SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
                searchFor, requestor, monitor);
    }

    private void searchTypes(char[] prefix, boolean findMembers, int rule, int searchFor,
            ISearchRequestor requestor, IProgressMonitor monitor) {
        checkCancelled(monitor);
        String query = prefix == null ? "" : new String(prefix);
        try (ArchiveReads reads = new ArchiveReads()) {
            for (Entry entry : entries.values()) {
                checkCancelled(monitor);
                if (!mightMatch(query, entry.binaryName, rule)) continue;
                Type type = entry.type(reads);
                checkCancelled(monitor);
                if (type == null || (!findMembers && type.enclosing.length != 0)
                        || !matchesQuery(query, type, rule) || !acceptKind(type.modifiers, searchFor)) continue;
                requestor.acceptType(type.packageName.toCharArray(), type.simpleName.toCharArray(),
                        characters(type.enclosing), type.modifiers, null);
            }
        }
    }

    public void findConstructorDeclarations(char[] prefix, int matchRule, boolean resolveDocumentName,
            ISearchRequestor requestor, IProgressMonitor monitor) {
        checkCancelled(monitor);
        String query = prefix == null ? "" : new String(prefix);
        try (ArchiveReads reads = new ArchiveReads()) {
            for (Entry entry : entries.values()) {
                checkCancelled(monitor);
                if (!mightMatch(query, entry.binaryName, matchRule)) continue;
                Type type = entry.type(reads);
                checkCancelled(monitor);
                if (type == null || !matchesQuery(query, type, matchRule)) continue;
                for (Constructor constructor : type.constructors) {
                    checkCancelled(monitor);
                    requestor.acceptConstructor(constructor.modifiers, type.simpleName.toCharArray(),
                            constructor.parameterTypes.length, copy(constructor.signature), copy(constructor.parameterTypes),
                            copy(constructor.parameterNames), type.modifiers, type.packageName.toCharArray(),
                            type.extraFlags, resolveDocumentName ? type.document : null, null);
                }
            }
        }
    }

    private static CompilationUnitDeclaration parse(Source source) {
        String normalized = source.filePath.replace('\\', '/');
        if (normalized.equals("module-info.java") || normalized.endsWith("/module-info.java"))
            throw new IllegalArgumentException("Named module sources are unsupported: " + source.filePath);
        Map<String, String> settings = new CompilerOptions().getMap();
        settings.put(CompilerOptions.OPTION_Source, CompilerOptions.VERSION_21);
        settings.put(CompilerOptions.OPTION_Compliance, CompilerOptions.VERSION_21);
        settings.put(CompilerOptions.OPTION_TargetPlatform, CompilerOptions.VERSION_21);
        CompilerOptions options = new CompilerOptions(settings);
        Parser parser = new Parser(new ProblemReporter(DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                options, new DefaultProblemFactory(Locale.ROOT)), false);
        CompilationUnit unit = new CompilationUnit(source.source.toCharArray(), source.filePath, "UTF-8");
        return parser.dietParse(unit, new CompilationResult(unit, 0, 1, 100));
    }

    private static void addSource(Source source, String pkg, String[] enclosing, int parentModifiers,
            TypeDeclaration declaration, Map<String, Entry> entries, Map<String, Source> sources,
            IProgressMonitor monitor) {
        checkCancelled(monitor);
        if (declaration.name == null || declaration.name.length == 0) return;
        String simple = new String(declaration.name);
        int modifiers = declaration.modifiers;
        if (enclosing.length != 0 && (parentModifiers & ClassFileConstants.AccInterface) != 0)
            modifiers |= ClassFileConstants.AccPublic | ClassFileConstants.AccStatic;
        if (enclosing.length != 0 && (modifiers & (ClassFileConstants.AccInterface
                | ClassFileConstants.AccEnum | ExtraCompilerModifiers.AccRecord)) != 0)
            modifiers |= ClassFileConstants.AccStatic;
        if ((modifiers & ClassFileConstants.AccInterface) != 0) modifiers |= ClassFileConstants.AccAbstract;
        if (declaration.isRecord()) modifiers |= ClassFileConstants.AccFinal;
        List<Constructor> constructors = new ArrayList<Constructor>();
        if (declaration.methods != null) for (AbstractMethodDeclaration method : declaration.methods) {
            if (!method.isConstructor()) continue;
            Argument[] args = method.arguments;
            boolean components = declaration.isRecord() && (method.isDefaultConstructor()
                    || (method.modifiers & ExtraCompilerModifiers.AccCompactConstructor) != 0);
            RecordComponent[] record = components ? declaration.recordComponents : null;
            int count = record == null ? (args == null ? 0 : args.length) : record.length;
            char[][] types = new char[count][];
            char[][] names = new char[count][];
            int constructorModifiers = method.modifiers;
            if (method.isDefaultConstructor()) constructorModifiers = modifiers & ExtraCompilerModifiers.AccVisibilityMASK;
            if ((modifiers & ClassFileConstants.AccEnum) != 0)
                constructorModifiers = (constructorModifiers & ~ExtraCompilerModifiers.AccVisibilityMASK)
                        | ClassFileConstants.AccPrivate;
            for (int i = 0; i < count; i++) {
                TypeReference type = record == null ? args[i].type : record[i].type;
                types[i] = sourceTypeName(type);
                names[i] = (record == null ? args[i].name : record[i].name).clone();
                if (type != null && type.isVarargs()) constructorModifiers |= ClassFileConstants.AccVarargs;
            }
            constructors.add(new Constructor(constructorModifiers, null, types, names));
        }
        StringBuilder canonical = new StringBuilder(pkg);
        StringBuilder binary = new StringBuilder(pkg);
        if (pkg.length() != 0) { canonical.append('.'); binary.append('.'); }
        for (String outer : enclosing) { canonical.append(outer).append('.'); binary.append(outer).append('$'); }
        canonical.append(simple);
        binary.append(simple);
        Type type = new Type(pkg, simple, enclosing, modifiers, ExtraFlags.getExtraFlags(declaration),
                source.filePath, Collections.unmodifiableList(constructors));
        Source existing = sources.get(binary.toString());
        if (existing != null && !existing.filePath.equals(source.filePath))
            throw new IllegalArgumentException("Duplicate source declaration " + binary + " in "
                    + existing.filePath + " and " + source.filePath);
        entries.put(binary.toString(), new Entry(binary.toString(), type));
        sources.put(binary.toString(), source);
        sources.put(canonical.toString(), source);
        if (declaration.memberTypes != null) {
            String[] nested = Arrays.copyOf(enclosing, enclosing.length + 1);
            nested[enclosing.length] = simple;
            for (TypeDeclaration member : declaration.memberTypes)
                addSource(source, pkg, nested, modifiers, member, entries, sources, monitor);
        }
    }

    private static char[] sourceTypeName(TypeReference reference) {
        if (reference == null) return new char[0];
        StringBuilder type = new StringBuilder(new String(CharOperation.concatWith(reference.getTypeName(), '.')));
        for (int i = 0; i < reference.dimensions(); i++) type.append("[]");
        return type.toString().toCharArray();
    }

    private static void scanDirectory(File root, File directory, Map<String, Entry> entries,
            Set<String> packages, IProgressMonitor monitor) throws IOException {
        checkCancelled(monitor);
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("Cannot list classpath directory: " + directory);
        Arrays.sort(files);
        for (File file : files) {
            checkCancelled(monitor);
            if (file.isDirectory()) {
                if (file.getName().equals("META-INF")) continue;
                if (!file.getCanonicalPath().equals(file.getAbsolutePath())) continue;
                scanDirectory(root, file, entries, packages, monitor);
            } else {
                String path = root.toURI().relativize(file.toURI()).getPath();
                addBinary(root, path, false, entries, packages);
            }
        }
    }

    private static void addBinary(File root, String path, boolean archive, Map<String, Entry> entries,
            Set<String> packages) {
        if (!path.endsWith(".class") || path.startsWith("META-INF/")
                || path.startsWith("/") || path.indexOf("../") >= 0) return;
        String name = path.substring(0, path.length() - 6).replace('/', '.');
        int dot = name.lastIndexOf('.');
        String simple = name.substring(dot + 1);
        if (simple.equals("module-info")) return;
        if (!entries.containsKey(name)) entries.put(name, new Entry(name, root, path, archive));
        addPackage(dot < 0 ? "" : name.substring(0, dot), packages);
    }

    private static void addPackage(String name, Set<String> packages) {
        packages.add(name);
        for (int dot = name.lastIndexOf('.'); dot >= 0; dot = name.lastIndexOf('.', dot - 1))
            packages.add(name.substring(0, dot));
    }

    private static boolean mightMatch(String query, String binaryName, int rule) {
        int queryDot = query.lastIndexOf('.');
        String pattern = query.substring(queryDot + 1);
        String name = binaryName.substring(binaryName.lastIndexOf('.') + 1);
        if (matches(pattern, name, rule)) return true;
        // 元数据决定 '$' 是否真的表示成员类型。
        // Metadata decides whether '$' really denotes a member type.
        for (int dollar = name.indexOf('$'); dollar >= 0; dollar = name.indexOf('$', dollar + 1))
            if (matches(pattern, name.substring(dollar + 1), rule)) return true;
        return false;
    }

    private static boolean matchesQuery(String query, Type type, int rule) {
        int dot = query.lastIndexOf('.');
        if (dot >= 0) {
            boolean sensitive = (rule & SearchPattern.R_CASE_SENSITIVE) != 0;
            String qualifier = query.substring(0, dot);
            String actual = type.qualifier();
            if (sensitive ? !actual.equals(qualifier) : !actual.equalsIgnoreCase(qualifier)) return false;
        }
        return matches(query.substring(dot + 1), type.simpleName, rule);
    }

    private static boolean matches(String pattern, String name, int rule) {
        if (pattern.length() == 0) return true;
        // CompletionEngine 会组合多个模式(例如 1665)。
        // CompletionEngine combines modes (for example 1665).
        // JDT 对外公开的 getMatchingRegions 只按单一模式分支，遇到该掩码返回 null。
        // JDT's public getMatchingRegions switches on one mode and returns null for that mask.
        // 与代码辅助一致，把已启用的 JDT 名字匹配器当作备选逐一尝试。
        // Apply the enabled JDT name matchers as alternatives, as code assist does.
        char[] query = pattern.toCharArray();
        char[] candidate = name.toCharArray();
        boolean sensitive = (rule & SearchPattern.R_CASE_SENSITIVE) != 0;
        int modes = rule & (SearchPattern.R_PREFIX_MATCH | SearchPattern.R_PATTERN_MATCH
                | SearchPattern.R_REGEXP_MATCH | SearchPattern.R_CAMELCASE_MATCH
                | SearchPattern.R_CAMELCASE_SAME_PART_COUNT_MATCH
                | SearchPattern.R_SUBSTRING_MATCH | SearchPattern.R_SUBWORD_MATCH);
        if (modes == 0) return CharOperation.equals(query, candidate, sensitive);
        if ((modes & SearchPattern.R_PREFIX_MATCH) != 0
                && CharOperation.prefixEquals(query, candidate, sensitive)) return true;
        if ((modes & SearchPattern.R_CAMELCASE_MATCH) != 0
                && (CharOperation.camelCaseMatch(query, candidate)
                    || !sensitive && CharOperation.prefixEquals(query, candidate, false))) return true;
        if ((modes & SearchPattern.R_CAMELCASE_SAME_PART_COUNT_MATCH) != 0
                && CharOperation.camelCaseMatch(query, candidate, true)) return true;
        if ((modes & SearchPattern.R_SUBSTRING_MATCH) != 0
                && CharOperation.substringMatch(query, candidate)) return true;
        if ((modes & SearchPattern.R_SUBWORD_MATCH) != 0
                && CharOperation.subWordMatch(query, candidate)) return true;
        if ((modes & SearchPattern.R_PATTERN_MATCH) != 0
                && CharOperation.match(query, candidate, sensitive)) return true;
        return false;
    }

    private static boolean acceptKind(int modifiers, int searchFor) {
        boolean annotation = (modifiers & ClassFileConstants.AccAnnotation) != 0;
        boolean anInterface = !annotation && (modifiers & ClassFileConstants.AccInterface) != 0;
        boolean anEnum = (modifiers & ClassFileConstants.AccEnum) != 0;
        boolean aClass = !annotation && !anInterface && !anEnum;
        switch (searchFor) {
            case IJavaSearchConstants.CLASS: return aClass;
            case IJavaSearchConstants.INTERFACE: return anInterface;
            case IJavaSearchConstants.ENUM: return anEnum;
            case IJavaSearchConstants.ANNOTATION_TYPE: return annotation;
            case IJavaSearchConstants.CLASS_AND_ENUM: return aClass || anEnum;
            case IJavaSearchConstants.CLASS_AND_INTERFACE: return aClass || anInterface;
            case IJavaSearchConstants.INTERFACE_AND_ANNOTATION: return anInterface || annotation;
            default: return true;
        }
    }

    private static char[][] characters(String[] strings) {
        char[][] result = new char[strings.length][];
        for (int i = 0; i < strings.length; i++) result[i] = strings[i].toCharArray();
        return result;
    }

    private static char[] copy(char[] value) { return value == null ? null : value.clone(); }

    private static char[][] copy(char[][] value) {
        if (value == null) return null;
        char[][] result = new char[value.length][];
        for (int i = 0; i < value.length; i++) result[i] = copy(value[i]);
        return result;
    }

    private static void checkCancelled(IProgressMonitor monitor) {
        if (Thread.currentThread().isInterrupted() || (monitor != null && monitor.isCanceled()))
            throw new OperationCanceledException();
    }
}
