package com.jide.app.project;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.UUID;
import java.net.URI;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import com.jide.app.toolchain.JavaToolchain;
import com.jide.app.toolchain.ProjectLibraries;
import com.jide.app.toolchain.ProjectResources;
import com.jide.app.lang.ecj.EcjDiagnosticsCore;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.lang.completion.ProjectClasspath;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

public final class ProjectRunner {

    public interface Progress {
        /** 正在原样复制独立的依赖 jar。 / Copying standalone dependency jars verbatim. */
        int STAGE_COPY = 1;
        /** @deprecated 普通 jar 已不再合并依赖，使用 STAGE_COPY。 / No dependency merging; use STAGE_COPY. */
        @Deprecated int STAGE_MERGE = STAGE_COPY;
        /** jar 条目已写完, 正在收尾落盘 / Jar entries written; finishing the write. */
        int STAGE_WRITE = 2;
        void stage(int which);
    }

    private ProjectRunner() { }

    public static final class SourceMains {
        public final List<String> mains;
        public final String preferred;
        private final SourceInputs inputs;
        private SourceMains(List<String> mains, String preferred, SourceInputs inputs) {
            this.mains = Collections.unmodifiableList(new ArrayList<String>(mains));
            this.preferred = preferred;
            this.inputs = inputs;
        }
        public boolean isCurrent() throws IOException {
            return inputs.fingerprint.equals(inputs.readAgain().fingerprint);
        }
        public String[] requiredLibraries(String[] libraries) {
            if (libraries.length == 0) return libraries;
            return ProjectLibraries.required(inputs.project, inputs.source, inputs.roots, inputs.units(), libraries);
        }
    }

    /**
     * 运行/构建开始前扫描源码声明。只解析声明并解析其签名; 不处理方法体、class 文件、输出目录或用户代码。
     * 字节码扫描仍在编译成功后核对选中的入口。
     * Discover source declarations before a run/build starts. This only parses declarations and
     * resolves their signatures; no method bodies, class files, output directories or user code.
     * The bytecode scan still verifies the chosen entry after a successful compilation.
     */
    public static SourceMains findSourceMainClasses(File project, File srcDir, String bootJar,
            String[] dependencies, File currentFile) throws IOException {
        SourceInputs inputs = new SourceInputs(project, srcDir, bootJar, dependencies);
        ProjectClasspath environment = ProjectClasspath.open(inputs.roots);
        if (environment == null) throw new IOException("入口扫描: 类路径不可用");
        DeclarationCompiler compiler = new DeclarationCompiler(environment);
        List<String> mains = new ArrayList<String>();
        List<String> owned = new ArrayList<String>();
        String primary = MainPick.NONE;
        String current = currentFile == null || !currentFile.isFile()
                || !currentFile.getName().endsWith(".java") ? null : currentFile.getCanonicalPath();
        try {
            compiler.declarations(inputs.units());
            for (int i = 0; i < compiler.totalUnits; i++) {
                CompilationUnitDeclaration unit = compiler.unitsToProcess[i];
                if (unit == null || unit.types == null) continue;
                String path = new String(unit.compilationResult.getFileName());
                boolean isCurrent = current != null && current.equals(
                        new File(inputs.source, path).getCanonicalPath());
                List<String> entries = new ArrayList<String>();
                for (TypeDeclaration type : unit.types) collectSourceMains(type, entries);
                mains.addAll(entries);
                if (isCurrent) {
                    owned.addAll(entries);
                    String filename = currentFile.getName();
                    String simple = filename.substring(0, filename.length() - 5);
                    for (TypeDeclaration type : unit.types)
                        if (type.binding != null && simple.equals(new String(type.name)))
                            primary = new String(type.binding.constantPoolName()).replace('/', '.');
                }
            }
        } catch (RuntimeException failure) {
            throw new IOException("入口扫描失败", failure);
        } finally {
            compiler.reset();
            environment.cleanup();
        }
        Collections.sort(mains);
        String preferred = owned.contains(primary) ? primary
                : owned.size() == 1 ? owned.get(0) : MainPick.NONE;
        SourceMains result = new SourceMains(mains, preferred, inputs);
        if (!result.isCurrent()) throw new IOException("项目输入已变化，请重试");
        return result;
    }

    private static void collectSourceMains(TypeDeclaration type, List<String> out) {
        if (type == null || type.binding == null || !type.binding.isValidBinding()) return;
        for (MethodBinding method : type.binding.methods()) {
            if (method.isValidBinding() && method.isPublic() && method.isStatic()
                    && "main".equals(new String(method.selector))
                    && method.parameters.length == 1 && method.parameters[0].isValidBinding()
                    && method.parameters[0].leafComponentType().isValidBinding()
                    && "([Ljava/lang/String;)V".equals(new String(method.signature()))) {
                out.add(new String(type.binding.constantPoolName()).replace('/', '.'));
                break;
            }
        }
        if (type.memberTypes != null)
            for (TypeDeclaration member : type.memberTypes) collectSourceMains(member, out);
    }

    /**
     * beginToCompile 只建立声明绑定, 不调用 compile/process/codegen。
     * beginToCompile builds declaration bindings without invoking compile/process/codegen.
     */
    private static final class DeclarationCompiler extends org.eclipse.jdt.internal.compiler.Compiler {
        DeclarationCompiler(ProjectClasspath environment) {
            super(environment, DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                    declarationOptions(), new ICompilerRequestor() {
                        @Override public void acceptResult(CompilationResult result) { }
                    }, new DefaultProblemFactory(java.util.Locale.US));
            // Diet 解析每个单元: 不解析也不处理方法体。
            // Diet parse every unit: never parse or resolve method bodies.
            parseThreshold = 0;
        }
        void declarations(ICompilationUnit[] units) { beginToCompile(units); }
    }

    private static CompilerOptions declarationOptions() {
        CompilerOptions options = EcjOptions.create();
        options.generateClassFiles = false;
        return options;
    }

    private static final class SourceInputs {
        final File project, source;
        final String boot;
        final String[] dependencies, roots;
        final List<File> files;
        final List<String> text = new ArrayList<String>();
        final String fingerprint;
        SourceInputs(File project, File source, String boot, String[] dependencies) throws IOException {
            if (project == null || source == null) throw new IOException("没有项目源码目录");
            this.project = project.getCanonicalFile();
            this.source = source.getCanonicalFile();
            this.boot = boot;
            this.dependencies = dependencies == null ? new String[0] : dependencies.clone();
            List<String> classpath = new ArrayList<String>();
            if (boot != null && boot.length() > 0) classpath.add(boot);
            for (String dependency : this.dependencies)
                if (dependency != null && dependency.length() > 0) classpath.add(dependency);
            roots = classpath.toArray(new String[0]);
            // 两个产物目录都在 out/ 下, ProjectResources 整体排除该目录。
            // Both production outputs are inside out/, which ProjectResources excludes as a whole.
            files = ProjectResources.javaFiles(project, source,
                    new File(this.project, "out/build/classes"));
            try {
                java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
                digestText(digest, this.project.getPath());
                digestText(digest, this.source.getPath());
                digestText(digest, Long.toString(EcjOptions.projectJdkRevision()));
                digestText(digest, Integer.toString(EcjOptions.projectJdk()));
                for (File file : files) {
                    String value = JavaToolchain.readText(file);
                    text.add(value);
                    digestText(digest, file.getCanonicalPath());
                    digestText(digest, value);
                }
                digestFile(digest, new File(this.project, ProjectConfig.FILE_NAME));
                ProjectConfig config = ProjectConfig.read(this.project);
                if (config == null) config = ProjectConfig.defaults();
                // 除固定类路径外也纳入依赖集合, 可发现新增的 jar。
                // Include the dependency set as well as the fixed classpath, detecting added jars.
                for (String library : config.libJars(this.project)) digestText(digest, library);
                for (String root : roots) digestFile(digest, new File(root));
                fingerprint = Arrays.toString(digest.digest());
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new IOException(failure);
            }
        }
        SourceInputs readAgain() throws IOException {
            return new SourceInputs(project, source, boot, dependencies);
        }
        ICompilationUnit[] units() {
            ICompilationUnit[] result = new ICompilationUnit[files.size()];
            for (int i = 0; i < files.size(); i++) {
                final char[] contents = text.get(i).toCharArray();
                final char[] filename = source.toPath().relativize(files.get(i).toPath())
                        .toString().replace(File.separatorChar, '/').toCharArray();
                String name = files.get(i).getName();
                final char[] mainType = name.substring(0, name.length() - 5).toCharArray();
                result[i] = new ICompilationUnit() {
                    @Override public char[] getContents() { return contents; }
                    @Override public char[] getFileName() { return filename; }
                    @Override public char[] getMainTypeName() { return mainType; }
                    @Override public char[][] getPackageName() { return null; }
                    @Override public boolean ignoreOptionalProblems() { return false; }
                };
            }
            return result;
        }
    }

    private static void digestText(java.security.MessageDigest digest, String text) throws IOException {
        byte[] bytes = text.getBytes("UTF-8");
        digest.update(Integer.toString(bytes.length).getBytes("UTF-8"));
        digest.update((byte) 0); digest.update(bytes); digest.update((byte) 0);
    }

    private static void digestFile(java.security.MessageDigest digest, File file) throws IOException {
        digestFile(digest, file, new HashSet<String>());
    }

    private static void digestFile(java.security.MessageDigest digest, File file,
            Set<String> ancestors) throws IOException {
        String canonical = file.getCanonicalPath();
        digestText(digest, canonical);
        if (file.isDirectory()) {
            // 类路径上的 jar/目录可能是别名。沿用加载器既有策略,
            // 但要拦住指回本次指纹遍历的目录链接。
            // Classpath jars/directories may be aliases. Follow the existing loader policy,
            // but stop a directory link that points back into this fingerprint traversal.
            if (!ancestors.add(canonical)) { digestText(digest, "cycle"); return; }
            digestText(digest, "directory");
            File[] children = file.listFiles();
            if (children == null) throw new IOException("无法读取项目输入: " + file);
            Arrays.sort(children);
            for (File child : children) digestFile(digest, child, ancestors);
            ancestors.remove(canonical);
        } else if (file.isFile()) {
            digestText(digest, Long.toString(file.length()));
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] bytes = new byte[16384]; int count;
                while ((count = input.read(bytes)) != -1) digest.update(bytes, 0, count);
            }
            digest.update((byte) 0);
        } else digestText(digest, "missing");
    }

    /**
     * 运行只认本次编译产物中的标准入口；无需加载项目类或执行静态初始化。
     * A run only accepts the standard entry of this compilation output; no project class loading
     * and no static initialization.
     */
    public static List<String> findRunMainClasses(File classesDir) throws IOException {
        List<String> out = new ArrayList<String>();
        List<File> files = new ArrayList<File>();
        collectClasses(classesDir, files);
        for (File file : files) {
            ClassFileReader type = readClass(file);
            if (type.isAnonymous() || type.isLocal()) continue;
            IBinaryMethod[] methods = type.getMethods();
            if (methods == null) continue;
            for (IBinaryMethod method : methods) {
                int required = ClassFileConstants.AccPublic | ClassFileConstants.AccStatic;
                if ((method.getModifiers() & required) == required
                        && "main".equals(new String(method.getSelector()))
                        && "([Ljava/lang/String;)V".equals(new String(method.getMethodDescriptor()))) {
                    out.add(new String(type.getName()).replace('/', '.'));
                    break;
                }
            }
        }
        Collections.sort(out);
        return out;
    }

    /**
     * 当前文件同名的顶层入口优先，否则仅当该文件具有一个入口时直接运行。
     * 源码 AST 负责类型归属，class 的 SourceFile 与候选列表负责核对实际编译产物。
     * 同文件存在多个其它入口时返回空串，由运行界面让用户选择。
     * The top-level entry named like the current file wins; otherwise run directly only when that
     * file has exactly one entry.
     * The source AST decides type ownership; the class SourceFile and the candidate list verify
     * the actual compilation output.
     * Return an empty string when the same file has multiple other entries, so the run UI chooses.
     */
    public static String preferredRunMain(File srcDir, File currentFile, File classesDir,
            List<String> mains) throws IOException {
        if (srcDir == null || currentFile == null || classesDir == null || mains == null
                || mains.isEmpty() || !currentFile.isFile() || !currentFile.getName().endsWith(".java"))
            return MainPick.NONE;
        String root = srcDir.getCanonicalPath();
        String path = currentFile.getCanonicalPath();
        if (!TabModel.isAtOrBelow(path, root)) return MainPick.NONE;
        CompilationUnitDeclaration unit = EcjDiagnosticsCore.parseAst(JavaToolchain.readText(currentFile));
        if (unit == null || unit.types == null) return MainPick.NONE;
        StringBuilder pkg = new StringBuilder();
        if (unit.currentPackage != null && unit.currentPackage.tokens != null)
            for (char[] part : unit.currentPackage.tokens) {
                if (pkg.length() > 0) pkg.append('.');
                pkg.append(part);
            }
        String prefix = pkg.length() == 0 ? "" : pkg.toString() + ".";
        Set<String> declared = new HashSet<String>();
        for (TypeDeclaration type : unit.types) collectDeclaredTypes(type, prefix, declared);
        List<String> owned = new ArrayList<String>();
        for (String main : mains) {
            if (!declared.contains(main)) continue;
            File file = new File(classesDir, main.replace('.', File.separatorChar) + ".class");
            if (!file.isFile()) continue;
            char[] source = readClass(file).sourceFileName();
            if (source != null && currentFile.getName().equals(new String(source))) owned.add(main);
        }
        String name = currentFile.getName();
        String primary = prefix + name.substring(0, name.length() - 5);
        if (owned.contains(primary)) return primary;
        return owned.size() == 1 ? owned.get(0) : MainPick.NONE;
    }

    private static void collectDeclaredTypes(TypeDeclaration type, String prefix, Set<String> out) {
        if (type == null || type.name == null || type.name.length == 0) return;
        String name = prefix + new String(type.name);
        out.add(name);
        if (type.memberTypes != null)
            for (TypeDeclaration member : type.memberTypes) collectDeclaredTypes(member, name + "$", out);
    }

    private static ClassFileReader readClass(File file) throws IOException {
        try {
            return ClassFileReader.read(file);
        } catch (ClassFormatException invalid) {
            throw new IOException("读取运行入口 class 失败: " + file, invalid);
        }
    }

    private static void collectClasses(File dir, List<File> out) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) collectClasses(file, out);
            else if (file.getName().endsWith(".class")) out.add(file);
        }
    }

    /**
     * 打包项目产物；mainClass 可空（库 jar），返回 null 表示成功。
     * Package the project output; mainClass may be null (library jar) and null means success.
     */
    public static String writeJar(File classesDir, File outJar, String mainClass) {
        return writeJar(classesDir, outJar, mainClass, null);
    }

    /**
     * 项目 jar 与原样依赖独立保存，Class-Path 以项目、依赖输入顺序查找。
     * The project jar and the verbatim dependencies are stored separately; Class-Path is resolved
     * in project-then-dependency input order.
     */
    public static String writeJar(File classesDir, File outJar, String mainClass, String[] depJars) {
        return writeJar(classesDir, outJar, mainClass, depJars, null);
    }

    public static String writeJar(File classesDir, File outJar, String mainClass, String[] depJars,
            StringBuilder log) {
        return writeJar(classesDir, outJar, mainClass, depJars, log, null);
    }

    private static final String DEPENDENCY_DIRECTORY = "JIDE-Dependency-Directory";
    private static final String DEPENDENCY_MANAGEMENT = "JIDE-Dependency-Management";
    private static final String MANAGED_DIRECTORY = "JIDE-Managed-Dependency-Directory";

    /**
     * 对外使用固定“项目名.lib”；依赖与 jar 在内部暂存后依次发布。
     * 两个路径的切换不是文件系统原子事务；普通失败会回滚依赖目录，
     * 回滚本身失败则保留备份并报告恢复位置，不删除上次成功产物。
     * A fixed "project name.lib" is used externally; dependencies and the jar are staged inside
     * and then published in order.
     * Switching the two paths is not an atomic filesystem transaction; an ordinary failure rolls
     * the dependency directory back, and a failed rollback keeps the backup and reports the
     * recovery location without deleting the last successful output.
     */
    public static synchronized String writeJar(File classesDir, File outJar, String mainClass,
            String[] depJars, StringBuilder log, Progress progress) {
        if (classesDir == null || !classesDir.isDirectory()) return "没有编译产物";
        if (outJar == null) return "没有输出文件";
        File temporary = null, staged = null, backup = null, dependencies = null;
        boolean originalMoved = false, installed = false, published = false, recoveryFailed = false;
        try {
            outJar = outJar.getAbsoluteFile();
            File parent = outJar.getParentFile().getCanonicalFile();
            outJar = new File(parent, outJar.getName());
            String sourceRoot = classesDir.getCanonicalPath();
            String outputPath = outJar.getCanonicalPath();
            if (outputPath.equals(sourceRoot) || outputPath.startsWith(sourceRoot + File.separator))
                return "输出文件不能位于编译产物目录内";
            if (!parent.isDirectory() && !parent.mkdirs()) return "无法创建输出目录";
            if (java.nio.file.Files.isSymbolicLink(outJar.toPath()) || !outJar.equals(outJar.getCanonicalFile())) return "输出文件不能是符号链接: " + outJar;
            if (outJar.exists() && !outJar.isFile()) return "输出位置不是文件: " + outJar;
            List<File> inputs = new ArrayList<File>();
            Set<String> seen = new HashSet<String>();
            if (depJars != null) for (String path : depJars) {
                if (path == null) continue;
                File dependency = new File(path);
                if (!dependency.isFile()) throw new IOException("依赖不存在: " + dependency);
                try (java.util.jar.JarFile ignored = new java.util.jar.JarFile(dependency)) {
                    // 验证为可读 jar，发布时仍复制原字节以保留签名与所有资源。
                    // Verified as a readable jar; publishing still copies the original bytes to keep
                    // signatures and every resource.
                }
                if (seen.add(dependency.getCanonicalPath())) inputs.add(dependency);
            }
            dependencies = new File(parent, dependencyName(outJar));
            String dependencyPath = dependencies.getCanonicalPath();
            if (sourceRoot.equals(dependencyPath) || sourceRoot.startsWith(dependencyPath + File.separator))
                throw new IOException("依赖目录不能包含编译产物目录: " + dependencies);
            List<String> oldNames = null;
            if (dependencies.exists() || java.nio.file.Files.isSymbolicLink(dependencies.toPath())
                    || !dependencies.equals(dependencies.getCanonicalFile())) {
                requirePlainDirectory(dependencies);
                try { oldNames = manifestDependencies(dependencies, outJar); }
                catch (IOException invalid) {
                    if (!inputs.isEmpty()) throw new IOException("依赖目录不属于当前项目，不能覆盖: " + dependencies, invalid);
                }
            }
            List<String> names = new ArrayList<String>();
            for (int i = 0; i < inputs.size(); i++)
                names.add(String.valueOf(i + 1) + "-" + inputs.get(i).getName().replace('\\', '_'));
            boolean extras = oldNames != null && hasExtras(dependencies, oldNames);
            if (!inputs.isEmpty() || extras) {
                staged = new File(parent, ".jide-lib-stage-" + UUID.randomUUID());
                if (!staged.mkdir()) throw new IOException("无法创建依赖暂存目录: " + staged);
                if (oldNames != null) copyExtras(dependencies, staged, oldNames, names);
                if (!inputs.isEmpty() && progress != null) progress.stage(Progress.STAGE_COPY);
                for (int i = 0; i < inputs.size(); i++)
                    copyFile(inputs.get(i), new File(staged, names.get(i)));
            }
            Manifest manifest = new Manifest();
            Attributes attributes = manifest.getMainAttributes();
            attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            attributes.putValue("Created-By", "JIDE");
            if (staged != null) {
                attributes.putValue(DEPENDENCY_MANAGEMENT, "1");
                attributes.putValue(MANAGED_DIRECTORY, dependencies.getName());
            }
            if (mainClass != null && mainClass.length() > 0)
                attributes.put(Attributes.Name.MAIN_CLASS, mainClass);
            if (!inputs.isEmpty()) {
                StringBuilder classpath = new StringBuilder();
                for (String name : names) {
                    if (classpath.length() > 0) classpath.append(' ');
                    classpath.append(new URI(null, null,
                            dependencies.getName() + "/" + name, null).toASCIIString());
                }
                attributes.put(Attributes.Name.CLASS_PATH, classpath.toString());
                attributes.putValue(DEPENDENCY_DIRECTORY, dependencies.getName());
            }
            temporary = File.createTempFile(".jide-jar-", ".tmp", parent);
            try (JarOutputStream output = new JarOutputStream(new FileOutputStream(temporary), manifest)) {
                Set<String> written = new HashSet<String>();
                written.add("META-INF/MANIFEST.MF");
                addEntries(classesDir, "", output, written);
            }
            if (oldNames != null) {
                backup = new File(parent, ".jide-lib-backup-" + UUID.randomUUID());
                if (!dependencies.renameTo(backup)) throw new IOException("无法备份依赖目录: " + dependencies);
                originalMoved = true;
            }
            if (staged != null) {
                if (!staged.renameTo(dependencies)) throw new IOException("无法发布依赖目录: " + dependencies);
                installed = true;
            }
            // 此时新依赖已安装；如最后写入失败，catch 会恢复原依赖目录。
            // The new dependencies are installed at this point; if the final write fails, catch
            // restores the original dependency directory.
            if (progress != null) progress.stage(Progress.STAGE_WRITE);
            if (!temporary.renameTo(outJar)) throw new IOException("无法替换输出文件: " + outJar);
            published = true;
            if (backup != null && !deleteCreatedTree(backup) && log != null)
                log.append("  旧依赖备份清理失败，保留于 ").append(backup).append('\n');
            if (log != null) {
                log.append("  打包: 项目 jar，独立依赖 ").append(inputs.size()).append(" 个");
                if (!inputs.isEmpty()) log.append("，目录 ").append(dependencies.getName());
                log.append('\n');
            }
            return null;
        } catch (Throwable failure) {
            String result = String.valueOf(failure);
            if (!published && (installed || originalMoved)) {
                if (installed && !dependencies.renameTo(staged)) {
                    recoveryFailed = true;
                    result += "；无法移开新依赖目录: " + dependencies;
                }
                if (!recoveryFailed && originalMoved && !backup.renameTo(dependencies)) {
                    recoveryFailed = true;
                    result += "；无法恢复旧依赖目录";
                }
                if (recoveryFailed) {
                    if (backup != null) result += "；旧依赖备份保留于 " + backup;
                    result += "；新依赖目录/暂存位置: " + dependencies + " / " + staged;
                }
            }
            return result;
        } finally {
            if (!published) {
                if (temporary != null) temporary.delete();
                if (staged != null && !recoveryFailed) deleteCreatedTree(staged);
            }
        }
    }

    private static String dependencyName(File outJar) {
        String name = outJar.getName();
        if (name.toLowerCase(java.util.Locale.US).endsWith(".jar"))
            name = name.substring(0, name.length() - 4);
        return name + ".lib";
    }

    /**
     * 当前固定目录及旧版本 UUID 目录均可读取；没有依赖返回 null。
     * Both the current fixed directory and legacy UUID directories are readable; null when the
     * jar has no dependencies.
     */
    public static File dependencyDirectory(File outJar) throws IOException {
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(outJar)) {
            Manifest manifest = jar.getManifest();
            String name = manifest == null ? null
                    : manifest.getMainAttributes().getValue(DEPENDENCY_DIRECTORY);
            if (name == null) return null;
            if ((!name.equals(dependencyName(outJar)) && !name.startsWith(outJar.getName() + ".lib-"))
                    || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0)
                throw new IOException("无效依赖目录");
            File parent = outJar.getAbsoluteFile().getParentFile().getCanonicalFile();
            File directory = new File(parent, name);
            requirePlainDirectory(directory);
            return directory;
        }
    }

    private static void requirePlainDirectory(File directory) throws IOException {
        if (java.nio.file.Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory()
                || !directory.equals(directory.getCanonicalFile()))
            throw new IOException("依赖目录不存在或不是普通目录: " + directory);
    }

    /**
     * 产物清单是唯一的归属/受管文件记录; 不读写任何外部标记。
     * The artifact manifest is the only ownership/managed-file record; no external marker is
     * read or written.
     */
    private static List<String> manifestDependencies(File directory, File outJar) throws IOException {
        requirePlainDirectory(directory);
        if (java.nio.file.Files.isSymbolicLink(outJar.toPath()) || !outJar.isFile()
                || !outJar.equals(outJar.getCanonicalFile()))
            throw new IOException("没有可恢复依赖目录归属的原 JAR: " + outJar);
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(outJar)) {
            Manifest manifest = jar.getManifest();
            Attributes attributes = manifest == null ? null : manifest.getMainAttributes();
            if (attributes == null || !"JIDE".equals(attributes.getValue("Created-By")))
                throw new IOException("原 JAR 不是 JIDE 生成的产物: " + outJar);
            String version = attributes.getValue(DEPENDENCY_MANAGEMENT);
            String managed = attributes.getValue(MANAGED_DIRECTORY);
            String runtime = attributes.getValue(DEPENDENCY_DIRECTORY);
            boolean current = version != null || managed != null;
            boolean owned = current ? "1".equals(version) && directory.getName().equals(managed)
                    && (runtime == null || directory.getName().equals(runtime))
                    : directory.getName().equals(runtime);
            if (!owned)
                throw new IOException("原 JAR 未声明当前 JIDE 依赖目录: " + directory);
            String classpath = attributes.getValue(Attributes.Name.CLASS_PATH);
            if (classpath == null || classpath.trim().length() == 0) {
                if (current && runtime == null) return new ArrayList<String>();
                throw new IOException("原 JAR 没有有效的依赖清单");
            }
            if (runtime == null) throw new IOException("原 JAR 缺少运行依赖目录声明");
            List<String> names = new ArrayList<String>();
            Set<String> seen = new HashSet<String>();
            java.util.StringTokenizer paths = new java.util.StringTokenizer(classpath);
            String prefix = directory.getName() + "/";
            while (paths.hasMoreTokens()) {
                if (names.size() >= 100000) throw new IOException("原 JAR 依赖清单过长");
                String reference = paths.nextToken();
                URI uri;
                try { uri = new URI(reference); }
                catch (java.net.URISyntaxException invalid) { throw new IOException("原 JAR 依赖路径无效", invalid); }
                String path = uri.getPath();
                if (uri.isAbsolute() || uri.isOpaque() || uri.getRawAuthority() != null
                        || uri.getRawQuery() != null || uri.getRawFragment() != null
                        || path == null || !path.startsWith(prefix))
                    throw new IOException("原 JAR 依赖路径不属于当前目录: " + reference);
                String name = path.substring(prefix.length());
                if (name.length() == 0 || name.equals(".") || name.equals("..")
                        || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || !seen.add(name))
                    throw new IOException("原 JAR 依赖文件名无效: " + reference);
                try {
                    if (!reference.equals(new URI(null, null, prefix + name, null).toASCIIString()))
                        throw new IOException("原 JAR 依赖路径不是 JIDE 生成的格式: " + reference);
                } catch (java.net.URISyntaxException invalid) { throw new IOException("原 JAR 依赖路径无效", invalid); }
                File file = new File(directory, name);
                if (java.nio.file.Files.isSymbolicLink(file.toPath()) || !file.isFile()
                        || !file.equals(file.getCanonicalFile()))
                    throw new IOException("原 JAR 依赖不存在或不是普通文件: " + file);
                names.add(name);
            }
            return names;
        }
    }

    private static boolean hasExtras(File directory, List<String> names) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("无法读取依赖目录: " + directory);
        Set<String> managed = new HashSet<String>(names);
        for (File file : files) if (!managed.contains(file.getName())) return true;
        return false;
    }

    private static void copyExtras(File source, File target, List<String> oldNames,
            List<String> newNames) throws IOException {
        Set<String> managed = new HashSet<String>(oldNames);
        File[] files = source.listFiles();
        if (files == null) throw new IOException("无法读取依赖目录: " + source);
        for (File file : files) if (!managed.contains(file.getName())) {
            if (newNames.contains(file.getName()))
                throw new IOException("新增依赖与用户文件冲突: " + file);
            copyExtra(file, new File(target, file.getName()));
        }
    }

    private static void copyExtra(File source, File target) throws IOException {
        if (java.nio.file.Files.isSymbolicLink(source.toPath()) || !source.equals(source.getCanonicalFile())) throw new IOException("用户文件包含符号链接: " + source);
        if (source.isDirectory()) {
            if (!target.mkdir()) throw new IOException("无法保留用户目录: " + target);
            File[] files = source.listFiles();
            if (files == null) throw new IOException("无法读取用户目录: " + source);
            for (File file : files) copyExtra(file, new File(target, file.getName()));
        } else if (source.isFile()) copyFile(source, target);
        else throw new IOException("不能保留特殊文件: " + source);
    }

    /**
     * 清理本次暂存或已安全复制到新位置的原目录，不跟随符号链接。
     * Remove the staging directory of this run, or the original directory already copied safely to
     * the new location; symbolic links are never followed.
     */
    private static boolean deleteCreatedTree(File directory) {
        try {
            if (java.nio.file.Files.isSymbolicLink(directory.toPath())
                    || !directory.equals(directory.getCanonicalFile())) return directory.delete();
            if (directory.isDirectory()) {
                File[] files = directory.listFiles();
                if (files == null) return false;
                for (File file : files) if (!deleteCreatedTree(file)) return false;
            }
            return !directory.exists() || directory.delete();
        } catch (IOException ignore) { return false; }
    }

    private static void copyFile(File source, File target) throws IOException {
        try (FileInputStream input = new FileInputStream(source);
                FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }

    private static void addEntries(File directory, String prefix, JarOutputStream output,
            Set<String> written) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("无法读取编译产物: " + directory);
        Arrays.sort(files);
        for (File file : files) {
            String name = prefix + file.getName();
            if (file.isDirectory()) {
                if (written.add(name + "/")) {
                    output.putNextEntry(new JarEntry(name + "/"));
                    output.closeEntry();
                }
                addEntries(file, name + "/", output, written);
            } else if (written.add(name)) {
                output.putNextEntry(new JarEntry(name));
                try (FileInputStream input = new FileInputStream(file)) {
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                output.closeEntry();
            }
        }
    }
}
