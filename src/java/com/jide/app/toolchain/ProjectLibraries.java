package com.jide.app.toolchain;

import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjOptions;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import org.eclipse.jdt.internal.compiler.ASTVisitor;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ast.ClassLiteralAccess;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.Expression;
import org.eclipse.jdt.internal.compiler.ast.MessageSend;
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression;
import org.eclipse.jdt.internal.compiler.ast.StringLiteral;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.impl.Constant;
import org.eclipse.jdt.internal.compiler.lookup.BlockScope;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding;
import org.eclipse.jdt.internal.compiler.lookup.TypeIds;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

public final class ProjectLibraries {
    private static final String SERVICES = "META-INF/services/";
    private static final String VERSIONS = "META-INF/versions/";
    private static final String MANIFEST = JarFile.MANIFEST_NAME;

    private ProjectLibraries() { }

    public static String[] required(File project, File source, String[] roots,
            ICompilationUnit[] units, String[] libraries) {
        if (libraries.length == 0) return libraries;
        ProjectClasspath classpath = ProjectClasspath.open(roots);
        if (classpath == null) return libraries.clone();
        Usage usage = new Usage(classpath);
        CompilerOptions options = EcjOptions.create();
        options.generateClassFiles = false;
        Compiler probe = new Compiler(usage, DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                options, usage::accept, new DefaultProblemFactory(java.util.Locale.US)) {
            @Override public void process(CompilationUnitDeclaration unit, int index) {
                super.process(unit, index);
                if (unit.scope != null && !unit.compilationResult.hasErrors())
                    unit.traverse(usage.dynamicReferences, unit.scope);
            }
        };
        // 探测编译器无法解析源码时，诊断仍归正常编译负责。
        // Normal compilation still owns the diagnostics when the probe cannot resolve the source.
        try {
            probe.compile(units);
            if (usage.keepAll || usage.error || usage.completed != units.length) return libraries.clone();
            Selection selection = new Selection(classpath, libraries);
            for (String type : usage.types) selection.useType(type);
            for (String value : usage.values) selection.useValue(value);
            if (usage.allServices) selection.useAllServices();
            if (usage.allResources) selection.useAllResources();
            for (Map.Entry<String, File> resource : ProjectResources.resourceFiles(
                    project, source, new File(project, "out/build/classes")).entrySet()) {
                if (resource.getKey().startsWith(SERVICES)) {
                    try (InputStream input = Files.newInputStream(resource.getValue().toPath())) {
                        selection.useProviders(input);
                    }
                }
            }
            selection.followDependencies();
            if (selection.keepAll) return libraries.clone();
            selection.coverPackages(roots, usage.packages);
            selection.followDependencies();
            if (selection.keepAll) return libraries.clone();
            List<String> result = new ArrayList<>();
            for (String library : libraries) if (selection.needed.contains(library)) result.add(library);
            return result.toArray(new String[0]);
        } catch (IOException | ClassFormatException | RuntimeException | LinkageError unreadable) {
            // 二进制或分析不完整时，无法证明某个库不需要。
            // An incomplete binary or analysis cannot prove a library is unnecessary.
            return libraries.clone();
        }
    }

    private enum Lookup { NONE, CLASS, RESOURCE, SERVICE }

    private static Lookup lookup(String owner, String name) {
        if (("java/lang/Class".equals(owner) && "forName".equals(name))
                || ("java/lang/invoke/MethodHandles$Lookup".equals(owner) && "findClass".equals(name))
                || (("java/lang/ClassLoader".equals(owner) || "java/net/URLClassLoader".equals(owner))
                        && ("loadClass".equals(name) || "findSystemClass".equals(name))))
            return Lookup.CLASS;
        if (("java/lang/Class".equals(owner) || "java/lang/ClassLoader".equals(owner)
                || "java/net/URLClassLoader".equals(owner) || "java/lang/Module".equals(owner))
                && (name.startsWith("getResource") || name.startsWith("getSystemResource")))
            return Lookup.RESOURCE;
        if ("java/util/ResourceBundle".equals(owner) && "getBundle".equals(name)) return Lookup.RESOURCE;
        if ("java/util/ServiceLoader".equals(owner) && name.startsWith("load")) return Lookup.SERVICE;
        return Lookup.NONE;
    }

    private static final class Usage implements INameEnvironment {
        final ProjectClasspath delegate;
        final Set<String> types = new LinkedHashSet<>();
        final Set<String> packages = new HashSet<>();
        final Set<String> values = new LinkedHashSet<>();
        boolean keepAll, allServices, allResources, error;
        int completed;

        Usage(ProjectClasspath delegate) { this.delegate = delegate; }

        void accept(CompilationResult result) {
            completed++;
            error |= result.hasErrors();
        }

        private NameEnvironmentAnswer remember(NameEnvironmentAnswer answer) {
            if (answer != null && answer.isBinaryType()) types.add(new String(answer.getBinaryType().getName()));
            return answer;
        }

        @Override public NameEnvironmentAnswer findType(char[][] name) {
            return remember(delegate.findType(name));
        }

        @Override public NameEnvironmentAnswer findType(char[] type, char[][] pkg) {
            return remember(delegate.findType(type, pkg));
        }

        @Override public boolean isPackage(char[][] parent, char[] name) {
            if (!delegate.isPackage(parent, name)) return false;
            StringBuilder full = new StringBuilder();
            if (parent != null) for (char[] part : parent) full.append(part).append('.');
            packages.add(full.append(name).toString());
            return true;
        }

        @Override public void cleanup() { delegate.cleanup(); }

        private Lookup lookup(MethodBinding method) {
            if (method == null) return Lookup.NONE;
            String name = new String(method.selector);
            for (ReferenceBinding owner = method.declaringClass; owner != null; owner = owner.superclass()) {
                Lookup lookup = ProjectLibraries.lookup(new String(owner.constantPoolName()), name);
                if (lookup != Lookup.NONE) return lookup;
            }
            return Lookup.NONE;
        }

        final ASTVisitor dynamicReferences = new ASTVisitor() {
            @Override public boolean visit(StringLiteral literal, BlockScope scope) {
                values.add(new String(literal.source()));
                return false;
            }

            @Override public boolean visit(ClassLiteralAccess literal, BlockScope scope) {
                if (literal.targetType != null && literal.targetType.isValidBinding())
                    types.add(new String(literal.targetType.erasure().constantPoolName()));
                return true;
            }

            @Override public boolean visit(MessageSend call, BlockScope scope) {
                Lookup kind = lookup(call.binding);
                if (kind == Lookup.SERVICE) {
                    boolean literal = false;
                    if (call.arguments != null) for (Expression argument : call.arguments)
                        literal |= argument instanceof ClassLiteralAccess;
                    allServices |= !literal;
                } else if (kind != Lookup.NONE) {
                    String name = null;
                    if (call.arguments != null && call.arguments.length > 0) {
                        Constant constant = call.arguments[0].constant;
                        if (constant != null && constant.typeID() == TypeIds.T_JavaLangString)
                            name = constant.stringValue();
                    }
                    if (name == null && kind == Lookup.CLASS) keepAll = true;
                    else if (name == null) allResources = true;
                    else values.add(name);
                }
                return true;
            }

            @Override public boolean visit(ReferenceExpression reference, BlockScope scope) {
                Lookup kind = lookup(reference.getMethodBinding());
                if (kind == Lookup.SERVICE) allServices = true;
                else if (kind == Lookup.CLASS) keepAll = true;
                else if (kind == Lookup.RESOURCE) allResources = true;
                return true;
            }
        };
    }

    private static final class Selection {
        final ProjectClasspath classpath;
        final Set<String> libraries;
        final Map<File, String> byFile = new HashMap<>();
        final Map<String, Set<String>> packages = new HashMap<>();
        final Map<String, Set<String>> resources = new HashMap<>();
        final Map<String, Set<String>> versionedTypes = new HashMap<>();
        final Set<String> needed = new HashSet<>();
        final Deque<String> pending = new ArrayDeque<>();
        boolean keepAll;

        Selection(ProjectClasspath classpath, String[] paths) throws IOException {
            this.classpath = classpath;
            libraries = new LinkedHashSet<>(Arrays.asList(paths));
            for (String path : libraries) {
                byFile.put(new File(path).getCanonicalFile(), path);
                try (JarFile jar = new JarFile(path, false)) {
                    java.util.Enumeration<? extends ZipEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory()) continue;
                        String name = entry.getName();
                        if (name.startsWith(VERSIONS)) {
                            int slash = name.indexOf('/', VERSIONS.length());
                            if (slash < 0) continue;
                            String base = name.substring(slash + 1);
                            if (base.endsWith(".class")) {
                                add(versionedTypes, base.substring(0, base.length() - 6), path);
                            } else indexResource(base, path);
                        } else if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            if (name.endsWith("package-info.class") || name.endsWith("module-info.class")) continue;
                            for (int slash = name.lastIndexOf('/'); slash > 0; slash = name.lastIndexOf('/', slash - 1))
                                add(packages, name.substring(0, slash).replace('/', '.'), path);
                        } else if (!name.endsWith(".class") && !MANIFEST.equalsIgnoreCase(name)) {
                            indexResource(name, path);
                        }
                    }
                }
            }
        }

        private void indexResource(String name, String path) {
            add(resources, name, path);
            String local = name.substring(name.lastIndexOf('/') + 1);
            // Class.getResource 也接受相对于所在包的名称。
            // Class.getResource also accepts names relative to the declaring package.
            add(resources, local, path);
            if (name.endsWith(".properties")) {
                String bundle = name.substring(0, name.length() - ".properties".length());
                add(resources, bundle, path);
                for (int locale = bundle.indexOf('_', bundle.lastIndexOf('/') + 1);
                        locale >= 0; locale = bundle.indexOf('_', locale + 1))
                    add(resources, bundle.substring(0, locale), path);
            }
        }

        private static void add(Map<String, Set<String>> map, String name, String path) {
            map.computeIfAbsent(name, ignored -> new LinkedHashSet<>()).add(path);
        }

        private void include(String path) {
            if (libraries.contains(path) && needed.add(path)) pending.addLast(path);
        }

        private void include(Set<String> paths) {
            if (paths != null) for (String path : paths) include(path);
        }

        void useType(String name) {
            if (name.startsWith("[")) {
                useDescriptors(name.replace('.', '/'));
                return;
            }
            String dotted = name.replace('/', '.');
            include(classpath.binaryRoot(dotted));
            include(versionedTypes.get(name.replace('.', '/')));
            include(resources.get(SERVICES + dotted));
            if ("java.sql.DriverManager".equals(dotted)) include(resources.get(SERVICES + "java.sql.Driver"));
        }

        void useValue(String value) {
            if (value.isEmpty()) return;
            String name = value.startsWith("/") ? value.substring(1) : value;
            if (MANIFEST.equalsIgnoreCase(name)) {
                for (String path : libraries) include(path);
                return;
            }
            include(resources.get(name));
            // ResourceBundle 基名。
            // ResourceBundle base name.
            include(resources.get(name.replace('.', '/')));
            useType(name.endsWith(".class") ? name.substring(0, name.length() - 6) : name);
        }

        void useAllServices() {
            for (Map.Entry<String, Set<String>> entry : resources.entrySet())
                if (entry.getKey().startsWith(SERVICES)) include(entry.getValue());
        }

        void useAllResources() {
            for (Set<String> owners : resources.values()) include(owners);
        }

        void useProviders(InputStream input) throws IOException {
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null;) {
                int comment = line.indexOf('#');
                String provider = (comment < 0 ? line : line.substring(0, comment)).trim();
                if (!provider.isEmpty()) useType(provider);
            }
        }

        void coverPackages(String[] roots, Set<String> queried) {
            List<String> names = new ArrayList<>();
            for (String name : queried) {
                Set<String> owners = packages.get(name);
                if (owners != null && Collections.disjoint(needed, owners)) names.add(name);
            }
            if (names.isEmpty()) return;
            List<String> platform = new ArrayList<>();
            for (String root : roots) if (!libraries.contains(root)) platform.add(root);
            ProjectClasspath fixed = ProjectClasspath.open(platform.toArray(new String[0]));
            // 对只查包的情况保留一个代表(如未使用的通配符导入)。
            // Keep a representative for a package-only lookup (e.g. an unused wildcard import).
            // 先解析具体名字，只有必要时才为父包选入第二个库。
            // Resolve specific names first so their parents rarely require a second library.
            Collections.sort(names, (left, right) -> Integer.compare(right.length(), left.length()));
            for (String name : names) {
                if (fixed != null && fixed.isPackage(name)) continue;
                Set<String> owners = packages.get(name);
                if (Collections.disjoint(needed, owners)) include(owners.iterator().next());
            }
        }

        void followDependencies() throws IOException, ClassFormatException {
            while (!keepAll && !pending.isEmpty()) {
                String path = pending.removeFirst();
                BinaryUsage usage = new BinaryUsage();
                try (JarFile jar = new JarFile(path, false)) {
                    Manifest manifest = jar.getManifest();
                    String classpath = manifest == null ? null
                            : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                    if (classpath != null) for (String entry : classpath.trim().split("\\s+")) {
                        java.net.URI relative = java.net.URI.create(entry);
                        java.net.URI resolved = new File(path).toURI().resolve(relative);
                        if ("file".equals(resolved.getScheme())) include(byFile.get(new File(resolved).getCanonicalFile()));
                    }
                    java.util.Enumeration<? extends ZipEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (entry.isDirectory()) continue;
                        if (name.endsWith(".class") && !name.endsWith("module-info.class")) {
                            try (InputStream input = jar.getInputStream(entry)) {
                                readReferences(ClassFileReader.read(input, name), usage);
                            }
                        } else if (name.startsWith(SERVICES)) {
                            try (InputStream input = jar.getInputStream(entry)) {
                                useProviders(input);
                            }
                        }
                    }
                }
                // 对已选中的归档，只看得到这些调用出现过。
                // For a selected archive we only see that these calls occur.
                // 具名候选已在上方收集；计算出的路径保留其提供者。
                // Named candidates were collected above; keep providers for computed paths.
                // 若归档能在运行时决定类名，则保留所有候选。
                // Keep all candidates if the archive can choose the class name at runtime.
                if (usage.resources) useAllResources();
                keepAll |= usage.classes;
            }
        }

        private static final class BinaryUsage {
            boolean resources, classes;
        }

        private static String utf8(ClassFileReader type, int index) {
            int at = type.getConstantPoolOffsets()[index];
            return new String(type.utf8At(at + 3, type.u2At(at + 1)));
        }

        private void readReferences(ClassFileReader type, BinaryUsage usage) {
            int[] pool = type.getConstantPoolOffsets();
            for (int offset : pool) {
                // 槽 0 空置，以及 long/double 项的后半槽。
                // Unused slot zero and second halves of long/double entries.
                if (offset == 0) continue;
                switch (type.u1At(offset)) {
                    // 描述符与泛型/注解签名都以 UTF-8 存储。
                    // Descriptors and generic/annotation signatures are stored as UTF-8.
                    case 1:
                        useDescriptors(new String(type.utf8At(offset + 3, type.u2At(offset + 1))));
                        break;
                    case 7: // CONSTANT_Class
                        useType(utf8(type, type.u2At(offset + 1)));
                        break;
                    // CONSTANT_String(反射用名与资源)。
                    // CONSTANT_String (reflective names and resources).
                    case 8:
                        useValue(utf8(type, type.u2At(offset + 1)));
                        break;
                    // 方法和接口引用包含经方法句柄到达的调用。
                    // Method and interface references include calls reached via method handles.
                    case 10:
                    case 11:
                        String owner = utf8(type, type.u2At(pool[type.u2At(offset + 1)] + 1));
                        String method = utf8(type, type.u2At(pool[type.u2At(offset + 3)] + 1));
                        Lookup kind = lookup(owner, method);
                        if (kind == Lookup.SERVICE) useAllServices();
                        else if (kind == Lookup.CLASS) usage.classes = true;
                        else if (kind == Lookup.RESOURCE) usage.resources = true;
                        break;
                    default:
                        break;
                }
            }
        }

        private void useDescriptors(String value) {
            for (int start = value.indexOf('L'); start >= 0; start = value.indexOf('L', start + 1)) {
                int end = start + 1;
                while (end < value.length()) {
                    char c = value.charAt(end);
                    if (c == '/' || Character.isJavaIdentifierPart(c)) end++;
                    else break;
                }
                if (end > start + 1 && end < value.length() && (value.charAt(end) == ';' || value.charAt(end) == '<')) {
                    useType(value.substring(start + 1, end));
                    start = end - 1;
                }
            }
        }
    }
}
