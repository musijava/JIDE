package com.jide.app.toolchain;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.CompilationProgress;
import org.eclipse.jdt.internal.compiler.ClassFile;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.IErrorHandlingPolicy;
import org.eclipse.jdt.internal.compiler.IProblemFactory;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.lang.ecj.EcjResolveCore;
import com.jide.app.project.ProjectFiles;

public final class JavaToolchain {

    /**
     * 本次运行是否被用户停止（停止不算失败，但结果 ok=false；报告文案由调用方决定）。
     * Whether the user stopped this run (a stop is not a failure, but the result has ok=false; the
     * caller decides the report text).
     */
    private static volatile boolean sStopped;

    public interface Log {
        void line(String s);
    }

    /**
     * dx 按 minSdkVersion 选 dex 版本：28 -> dex 039（dx 1.16 支持的上限），
     * 与设备（Android 16 / API 36）兼容。
     * dx picks the dex version from minSdkVersion: 28 gives dex 039, the highest version dx 1.16
     * supports, which the device (Android 16 / API 36) accepts.
     */
    public static final int DEX_MIN_SDK = 28;

    private JavaToolchain() { }

    public static final class Step {
        public final boolean ok;
        public final String log;
        /**
         * 完整结构化编译诊断，独立于控制台日志的截断。
         * Complete structured compiler diagnostics, independent of console log truncation.
         */
        public final List<Problem> problems;
        /**
         * 本次运行是否被用户停止（只有 run 会置位）。停止时 {@link #ok} 也是 false，
         * 但界面要区别对待：停止是用户自己的动作，不该报“运行失败”。
         * Whether the user stopped this run (only run sets it). A stop also leaves {@link #ok} false, but
         * the UI must treat it differently: the stop is the user's own action, so it must not report a
         * run failure.
         */
        public final boolean stopped;
        /**
         * 用户停止之后仍有几个程序线程没响应中断（死循环之类）。界面据此如实说明，不假装停了。
         * How many program threads did not react to the interrupt after the user stopped (an endless
         * loop, for example). The UI states this honestly instead of pretending the run stopped.
         */
        public final int stoppedThreads;
        public Step(boolean ok, String log) {
            this(ok, log, false, 0);
        }
        public Step(boolean ok, String log, boolean stopped) {
            this(ok, log, stopped, 0);
        }
        public Step(boolean ok, String log, boolean stopped, int stoppedThreads) {
            this(ok, log, stopped, stoppedThreads, Collections.<Problem>emptyList());
        }
        public Step(boolean ok, String log, List<Problem> problems) {
            this(ok, log, false, 0, problems);
        }
        private Step(boolean ok, String log, boolean stopped, int stoppedThreads, List<Problem> problems) {
            this.problems = Collections.unmodifiableList(new ArrayList<Problem>(problems));
            this.ok = ok;
            this.log = log == null ? "" : log;
            this.stopped = stopped;
            this.stoppedThreads = stoppedThreads;
        }
    }

    // 1. 编译
    // 1. Compile.

    public static final class Problem {
        public final String path;
        public final int line;
        public final int column;
        public final String message;
        public final boolean warning;
        public Problem(String path, int line, String message) {
            this(path, line, 0, message);
        }
        public Problem(String path, int line, int column, String message) {
            this(path, line, column, message, false);
        }
        public Problem(String path, int line, int column, String message, boolean warning) {
            this.warning = warning;
            this.path = path;
            this.line = line;
            this.column = column;
            this.message = message == null ? "" : message;
        }
    }

    /**
     * ECJ 的 sourceStart 是 UTF-16 绝对偏移，编辑器光标也按 UTF-16 列计数。
     * ECJ's sourceStart is an absolute UTF-16 offset, and editor caret columns also count UTF-16 units.
     */
    private static int sourceColumn(String source, int sourceStart) {
        if (source == null || sourceStart < 0 || sourceStart > source.length()) return 0;
        int lastNewline = Math.max(source.lastIndexOf('\n', sourceStart - 1),
                source.lastIndexOf('\r', sourceStart - 1));
        return sourceStart - lastNewline;
    }

    public interface Cancel { boolean isCancelled(); }

    public static final class ProjectCheck {
        public final List<Problem> problems;
        public final String failure;
        public final boolean cancelled;
        ProjectCheck(List<Problem> problems, String failure, boolean cancelled) {
            this.problems = Collections.unmodifiableList(new ArrayList<Problem>(problems));
            this.failure = failure;
            this.cancelled = cancelled;
        }
    }

    private static boolean isCheckCancelled(Cancel cancel) {
        return Thread.currentThread().isInterrupted() || (cancel != null && cancel.isCancelled());
    }

    /**
     * 兼容入口：失败时仍沿用工程级错误表示。
     * Compatibility entry: failures retain the old project-level error representation.
     */
    public static List<Problem> checkProject(File sourceDir, String bootJar, String[] extraJars,
            Map<String, String> openBuffers) {
        ProjectCheck check = checkProjectResult(sourceDir, bootJar, extraJars, openBuffers, null);
        List<Problem> results = new ArrayList<Problem>(check.problems);
        if (check.failure != null) results.add(new Problem(null, 0, check.failure));
        return results;
    }

    /**
     * 一份不可变的工作副本快照，不产出 class 文件，支持 ECJ 协作式取消。
     * One immutable working-copy snapshot, no class output, with cooperative ECJ cancellation.
     */
    public static ProjectCheck checkProjectResult(File sourceDir, String bootJar, String[] extraJars,
            Map<String, String> openBuffers, final Cancel cancel) {
        final List<Problem> problems = new ArrayList<Problem>();
        if (isCheckCancelled(cancel)) return new ProjectCheck(problems, null, true);
        try {
            if (sourceDir == null || !sourceDir.isDirectory())
                return new ProjectCheck(problems, "源码目录不可用", false);
            List<File> files = new ArrayList<File>();
            collectCheckFiles(sourceDir, files, cancel);
            if (isCheckCancelled(cancel)) return new ProjectCheck(problems, null, true);
            Collections.sort(files, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return a.getAbsolutePath().compareTo(b.getAbsolutePath());
                }
            });
            if (files.isEmpty()) return new ProjectCheck(problems, null, false);
            List<String> roots = classpathRoots(bootJar, extraJars);
            ProjectClasspath env = ProjectClasspath.open(roots.toArray(new String[0]));
            if (env == null) return new ProjectCheck(problems, "项目类路径不可用", false);
            List<ICompilationUnit> ready = new ArrayList<ICompilationUnit>();
            final Map<String, String> sourceByPath = new java.util.HashMap<String, String>();
            for (File file : files) {
                if (isCheckCancelled(cancel)) return new ProjectCheck(problems, null, true);
                String path = file.getAbsolutePath();
                String bufferPath = com.jide.app.project.ProjectSourceModel.normalizePath(path);
                String source = openBuffers != null && openBuffers.containsKey(bufferPath)
                        ? openBuffers.get(bufferPath) : openBuffers != null && openBuffers.containsKey(path)
                        ? openBuffers.get(path) : readText(file);
                source = source == null ? "" : source;
                sourceByPath.put(path, source);
                String rel = ProjectFiles.relativePath(sourceDir, file).replace(File.separatorChar, '/');
                ready.add(unitOf(source, rel));
            }
            CompilerOptions options = EcjOptions.create();
            options.generateClassFiles = false;
            IErrorHandlingPolicy policy = DefaultErrorHandlingPolicies.proceedWithAllProblems();
            IProblemFactory factory = new DefaultProblemFactory(Locale.US);
            final File sourceRoot = sourceDir;
            ICompilerRequestor requestor = new ICompilerRequestor() {
                @Override public void acceptResult(CompilationResult result) {
                    if (isCheckCancelled(cancel)) return;
                    String path = new File(sourceRoot, new String(result.getFileName())).getAbsolutePath();
                    CategorizedProblem[] ps = result.getProblems();
                    if (ps == null) return;
                    for (CategorizedProblem p : ps) {
                        if (isCheckCancelled(cancel)) return;
                        if (p != null && (p.isError() || EcjResolveCore.isShowableWarning(p))) {
                            problems.add(new Problem(path, Math.max(1, p.getSourceLineNumber()),
                                    sourceColumn(sourceByPath.get(path), p.getSourceStart()),
                                    p.getMessage(), p.isWarning()));
                        }
                    }
                }
            };
            CompilationProgress progress = new CompilationProgress() {
                @Override public void begin(int remainingWork) { }
                @Override public void done() { }
                @Override public boolean isCanceled() { return isCheckCancelled(cancel); }
                @Override public void setTaskName(String name) { }
                @Override public void worked(int workIncrement, int remainingWork) { }
            };
            if (isCheckCancelled(cancel)) return new ProjectCheck(problems, null, true);
            new Compiler(env, policy, options, requestor, factory, null, progress)
                    .compile(ready.toArray(new ICompilationUnit[0]));
            return new ProjectCheck(problems, null, isCheckCancelled(cancel));
        } catch (Throwable failure) {
            if (isCheckCancelled(cancel)) return new ProjectCheck(problems, null, true);
            return new ProjectCheck(problems, "项目检查失败: " + failure, false);
        }
    }

    private static void collectCheckFiles(File dir, List<File> files, Cancel cancel) throws IOException {
        if (isCheckCancelled(cancel)) return;
        File[] children = dir.listFiles();
        if (children == null) throw new IOException("无法读取源码目录: " + dir);
        for (File child : children) {
            if (isCheckCancelled(cancel)) return;
            if (child.isDirectory()) collectCheckFiles(child, files, cancel);
            else if (child.getName().endsWith(".java")) files.add(child);
        }
    }

    /**
     * 用 ECJ 内核把 sourceDir 下全部 .java 编到 outDir（一次批量编译，单元间互相可见）。
     * Compile every .java under sourceDir into outDir with the ECJ core, in one batch so units see
     * each other.
     *
     * @param bootJar 平台类（class 解析的根），取自 assets/java-core.jar / Platform class root, from assets/java-core.jar.
     * @param extraJars 额外类路径（项目 libs/*.jar，可为 null） / Extra classpath (project libs/*.jar, may be null).
     */
    public static Step compile(File sourceDir, File outDir, String bootJar, String[] extraJars) {
        return compile(sourceDir, outDir, bootJar, extraJars, false);
    }

    public static Step compile(File sourceDir, File outDir, String bootJar, String[] extraJars,
            boolean preserveVariableNames) {
        return compileSources(sourceDir, outDir, bootJar, extraJars, javaFiles(sourceDir),
                preserveVariableNames);
    }

    /**
     * 工程构建会复制正式资源，并排除自身的输出目录与依赖目录树。
     * A project build copies production resources and excludes its own output/dependency trees.
     */
    public static Step compileProject(File project, File sourceDir, File outDir,
            String bootJar, String[] extraJars) {
        return compileProject(project, sourceDir, outDir, bootJar, extraJars, false);
    }

    public static Step compileProject(File project, File sourceDir, File outDir,
            String bootJar, String[] extraJars, boolean preserveVariableNames) {
        Step result;
        try {
            outDir = ProjectResources.outputDirectory(project, outDir);
            result = compileSources(sourceDir, outDir, bootJar, extraJars,
                    ProjectResources.javaFiles(project, sourceDir, outDir), preserveVariableNames);
        } catch (IOException failure) {
            return new Step(false, "编译: " + failure.getMessage() + "\n");
        }
        if (!result.ok) return result;
        try { ProjectResources.copy(project, sourceDir, outDir); }
        catch (IOException failure) {
            return new Step(false, result.log + "复制项目资源失败: " + failure.getMessage() + "\n", result.problems);
        }
        return result;
    }

    private static Step compileSources(File sourceDir, File outDir, String bootJar,
            String[] extraJars, List<File> files, boolean preserveVariableNames) {
        StringBuilder log = new StringBuilder();
        if (files.isEmpty()) return new Step(false, "编译: 源目录下没有 .java 文件\n");
        if (!outDir.exists() && !outDir.mkdirs()) {
            return new Step(false, "编译: 无法创建输出目录 " + outDir + "\n");
        }
        // 编译前清空产物目录：这个目录是“按应用私有目录固定路径”复用的
        // （运行用 files/run/classes，打包用 files/build/classes）—— 不清就会把上一个项目
        // 的 .class 一起带走。
        // Clear the output directory before compiling: the directory is reused at a fixed path under
        // the app's private storage (files/run/classes for runs, files/build/classes for packaging), so
        // stale .class files of the previous project would otherwise be carried over.
        ProjectFiles.deleteTree(outDir);
        List<String> roots = classpathRoots(bootJar, extraJars);
        ProjectClasspath env = ProjectClasspath.open(roots.toArray(new String[0]));
        if (env == null) {
            return new Step(false, "编译: 类路径不可用 " + roots + "\n");
        }
        List<String> sources = new ArrayList<String>();
        final Map<String, String> compileSourceByPath = new java.util.HashMap<String, String>();
        for (int i = 0; i < files.size(); i++) {
            try {
                String source = readText(files.get(i));
                sources.add(source);
                compileSourceByPath.put(files.get(i).getAbsolutePath(), source);
            } catch (Throwable t) {
                return new Step(false, "编译: 读源码失败 " + files.get(i) + ": " + t + "\n");
            }
        }
        ICompilationUnit[] units = new ICompilationUnit[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            String path = ProjectFiles.relativePath(sourceDir, files.get(i)).replace(File.separatorChar, '/');
            units[i] = unitOf(sources.get(i), path);
        }

        // 语法级别和警告仍与诊断/补全同源。
        // Source level and warnings stay shared with diagnostics and completion.
        CompilerOptions options = EcjOptions.create();
        options.generateClassFiles = true;
        if (preserveVariableNames) {
            // 仅编译产物需要这些属性；诊断和补全不生成 class，也不受该设置影响。
            // Only build output needs these attributes; diagnostics and completion produce no class files
            // and ignore this setting.
            options.produceDebugAttributes |= ClassFileConstants.ATTR_VARS;
            options.produceMethodParameters = true;
        }

        final File compileSourceRoot = sourceDir;
        final List<Problem> diagnostics = new ArrayList<Problem>();
        final List<String> written = new ArrayList<String>();
        final List<String> problems = new ArrayList<String>();
        final int[] counts = new int[2];                 // {错误, 警告} / {errors, warnings}.
        IErrorHandlingPolicy policy = DefaultErrorHandlingPolicies.proceedWithAllProblems();
        IProblemFactory factory = new DefaultProblemFactory(Locale.US);
        ICompilerRequestor requestor = new ICompilerRequestor() {
            @Override public void acceptResult(CompilationResult result) {
                String fileName = new String(result.getFileName());
                String path = new File(compileSourceRoot, fileName).getAbsolutePath();
                CategorizedProblem[] ps = result.getProblems();
                if (ps != null) {
                    for (int i = 0; i < ps.length; i++) {
                        CategorizedProblem p = ps[i];
                        if (p.isError()) counts[0]++; else counts[1]++;
                        if (p.isError() || EcjResolveCore.isShowableWarning(p)) {
                            diagnostics.add(new Problem(path, Math.max(1, p.getSourceLineNumber()),
                                    sourceColumn(compileSourceByPath.get(path), p.getSourceStart()),
                                    p.getMessage(), p.isWarning()));
                        }
                        if (p.isError() && problems.size() < MAX_LOGGED_PROBLEMS) {
                            problems.add("  " + fileName + ":第" + Math.max(1, p.getSourceLineNumber())
                                    + "行: " + p.getMessage());
                        }
                    }
                }
                ClassFile[] cfs = result.getClassFiles();
                if (cfs == null) return;
                for (int i = 0; i < cfs.length; i++) {
                    try {
                        String internal = internalNameOf(cfs[i]);
                        writeClass(outDir, internal, cfs[i].getBytes());
                        written.add(internal);
                    } catch (Throwable t) {
                        counts[0]++;
                        diagnostics.add(new Problem(path, 0, "写 class 失败: " + t));
                        if (problems.size() < MAX_LOGGED_PROBLEMS) {
                            problems.add("  " + fileName + ":写 class 失败: " + t);
                        }
                    }
                }
            }
        };
        String crash = null;
        try {
            new Compiler(env, policy, options, requestor, factory).compile(units);
        } catch (Throwable t) {
            crash = stack(t);
        }
        log.append("编译(ECJ 内核): ").append(files.size()).append(" 个源文件 -> ")
           .append(outDir.getAbsolutePath()).append('\n');
        log.append("  类路径: ").append(roots).append('\n');
        log.append("  错误=").append(counts[0]).append(" 警告=").append(counts[1])
           .append(" 写出 class=").append(written.size()).append('\n');
        for (int i = 0; i < problems.size(); i++) log.append(problems.get(i)).append('\n');
        if (counts[0] > problems.size()) {
            log.append("  (更多错误已省略)\n");
        }
        if (crash != null) {
            diagnostics.add(new Problem(null, 0, "编译异常: " + crash));
            log.append("  异常: ").append(crash).append('\n');
        }
        int n = countClasses(outDir);
        log.append("  产物 class 数=").append(n)
           .append(" 大版本=").append(BytecodeHeaders.classMajor(readHead(
                   firstClass(outDir), 8))).append('\n');
        return new Step(crash == null && counts[0] == 0 && n > 0, log.toString(), diagnostics);
    }

    /**
     * 最多打印多少条错误（控制台不是错误列表，全量列表留给后续轮次）。
     * Maximum number of errors logged (the console is not an error list; a full list is left to a
     * later round).
     */
    private static final int MAX_LOGGED_PROBLEMS = 20;

    /**
     * 类路径根：平台类在前，工程依赖在后（与诊断链路同一份 roots 语义）。
     * Classpath roots: platform classes first, project dependencies after, matching the diagnostics path.
     */
    static List<String> classpathRoots(String bootJar, String[] extraJars) {
        List<String> roots = new ArrayList<String>();
        if (bootJar != null && bootJar.length() > 0) roots.add(bootJar);
        if (extraJars != null) {
            for (int i = 0; i < extraJars.length; i++) {
                String j = extraJars[i];
                if (j != null && j.length() > 0) roots.add(j);
            }
        }
        return roots;
    }

    /**
     * 编译真实文件名，保留路径以区分同名文件并让 ECJ 检查 public 类型与文件名是否一致。
     * Compile with real file names; keeping the path separates same-named files and lets ECJ check
     * that a public type matches its file name.
     */
    private static ICompilationUnit unitOf(final String source, final String path) {
        final String name = new File(path).getName();
        final String mainType = name.endsWith(".java") ? name.substring(0, name.length() - 5) : name;
        return new ICompilationUnit() {
            @Override public char[] getFileName() { return path.toCharArray(); }
            @Override public char[] getContents() { return source.toCharArray(); }
            @Override public char[] getMainTypeName() { return mainType.toCharArray(); }
            @Override public char[][] getPackageName() { return null; }
            @Override public boolean ignoreOptionalProblems() { return false; }
        };
    }

    /**
     * 类文件的内部名（含包名与嵌套 `$`），由绑定给出；绑定缺失时回退类文件自带的名字。
     * Internal name of the class file (package plus nested `$`) from the binding; falls back to the
     * name stored in the class file when the binding is missing.
     */
    private static String internalNameOf(ClassFile cf) {
        if (cf.referenceBinding != null) return new String(cf.referenceBinding.constantPoolName());
        return new String(cf.fileName());
    }

    private static void writeClass(File outDir, String internalName, byte[] bytes) throws IOException {
        File out = new File(outDir, internalName + ".class");
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileOutputStream os = new FileOutputStream(out);
        try {
            os.write(bytes);
        } finally {
            os.close();
        }
    }

    /**
     * 按 UTF-8 读文本（源码编码约定与编辑器一致）。
     * Read text as UTF-8 (the source encoding matches the editor's convention).
     */
    public static String readText(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
            return new String(b.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    // 2. 转 dex
    // 2. Convert to dex.

    /**
     * 把 classes 目录（或 jar）转成一个 dex 文件。
     * Convert a classes directory (or jar) into one dex file.
     */
    public static Step dex(File classesDir, File outDex) {
        return dex(classesDir, outDex, null, false);
    }

    public static Step dex(File classesDir, File outDex, boolean preserveVariableNames) {
        return dex(classesDir, outDex, null, preserveVariableNames);
    }

    /**
     * 同 {@link #dex(File, File)}，但把项目依赖 jar 一起打进来。
     * Same as {@link #dex(File, File)}, but the project dependency jars are bundled too.
     *
     * 依赖 jar 里的类不在任何 dex 里，于是运行时一碰就 `NoClassDefFoundError`
     * （HikariCP/MySQL 驱动/slf4j 这些只能靠导入 jar 的工程根本跑不起来）。
     * 依赖 jar 也只用于编译是不够的：编译期类路径与运行时类路径要一致。
     * Classes in the dependency jars are in no dex, so the first touch at run time raises
     * `NoClassDefFoundError`; a project that relies on imported jars for HikariCP, the MySQL driver
     * or slf4j cannot run at all.
     * Using the jars for compilation alone is not enough: the compile-time and run-time classpaths
     * must match.
     */
    public static Step dex(File classesDir, File outDex, String[] extraJars) {
        return dex(classesDir, outDex, extraJars, false);
    }

    public static Step dex(File classesDir, File outDex, String[] extraJars,
            boolean preserveVariableNames) {
        java.util.List<String> inputs = new java.util.ArrayList<String>();
        if (classesDir != null) inputs.add(classesDir.getAbsolutePath());
        if (extraJars != null) {
            for (int i = 0; i < extraJars.length; i++) {
                if (extraJars[i] != null && new java.io.File(extraJars[i]).exists()) {
                    inputs.add(extraJars[i]);
                }
            }
        }
        return Dexer.step(inputs.toArray(new String[0]), outDex, preserveVariableNames);
    }

    // 3. 运行
    // 3. Run.

    /**
     * 用 DexClassLoader 加载 dex 并反射调用 main(String[])；运行期 System.out/err 收进返回值。
     * Load the dex with DexClassLoader and invoke main(String[]) by reflection; System.out/err from
     * the run are collected into the result.
     *
     * @param optDir dex 优化产物目录（DexClassLoader 要求可写） / Optimized dex output directory (must be writable).
     */
    public static Step run(File dexFile, File optDir, String mainClass, String[] args) {
        return run(dexFile, optDir, mainClass, args, null);
    }

    /**
     * 运行入口（路径链）：dex 可以是一串（`:` 分隔，与 `DexClassLoader` 的约定一致）。
     * Run entry point for a dex path: the dex may be a list separated by `:`, the `DexClassLoader`
     * convention.
     *
     * 依赖 jar 各自转成 dex（见 {@link DexCache}）后走这里 —— 项目 classes.dex + 每个依赖的缓存 dex，
     * 一个加载器全看到。
     * Each dependency jar is converted to its own dex (see {@link DexCache}) and passed here, so one
     * loader sees the project classes.dex plus the cached dex of every dependency.
     */
    public static Step runDexPath(String dexPath, File optDir, String mainClass, String[] args,
            OutputListener listener) {
        return run(new File(dexPath), optDir, mainClass, args, listener);
    }

    public interface OutputListener { void onLine(String line); }

    public interface RuntimeListener {
        boolean onStarted();
        void onOutput(String text) throws IOException;
        default void onCompleting() { }
    }

    public static Step runDexPathStreaming(String dexPath, File optDir, String mainClass,
            String[] args, RuntimeListener listener) {
        return runRuntime(dexPath, optDir, mainClass, args, listener, null);
    }

    public static Step run(File dexFile, File optDir, String mainClass, String[] args,
            OutputListener listener) {
        return runRuntime(dexFile == null ? "" : dexFile.getPath(), optDir, mainClass, args,
                null, listener);
    }

    /**
     * 此处重定向进程级 stdio，只能由应用界面在 :runner 进程里调用。
     * This redirects process-global stdio and must be used in :runner by the application UI.
     */
    private static Step runRuntime(String dexPath, File optDir, String mainClass, String[] args,
            final RuntimeListener listener, OutputListener legacyListener) {
        sStopped = false;
        long startedAt = System.currentTimeMillis();
        PrintStream oldOut = System.out, oldErr = System.err;
        java.io.InputStream oldIn = System.in;
        final ThreadGroup group = new ThreadGroup("jide-program");
        final LegacyLines legacy = legacyListener == null ? null : new LegacyLines(legacyListener);
        final ProgramOutput stream = new ProgramOutput(new ProgramOutput.Sink() {
            @Override public void append(String text) throws IOException {
                if (listener != null) listener.onOutput(text);
                if (legacy != null) legacy.append(text);
            }
        }, listener == null ? group : null);
        PrintStream capture = null;
        final java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
                new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Throwable failure = null;
        String crash = null;
        boolean invoked = false;
        boolean stopped = false;
        int waited = 0, leftBehind = 0;
        ProgramRun.begin(group);
        try {
            if (optDir != null && !optDir.exists() && !optDir.mkdirs()) {
                throw new IOException("无法创建 dex 优化目录: " + optDir);
            }
            capture = new PrintStream(stream, true, "UTF-8");
            System.setOut(capture);
            System.setErr(capture);
            System.setIn(ProgramRun.input());
            ClassLoader loader = new ProgramClassLoader(dexPath,
                    optDir == null ? null : optDir.getAbsolutePath(),
                    JavaToolchain.class.getClassLoader());
            final Method main = loader.loadClass(mainClass).getMethod("main", String[].class);
            if (!java.lang.reflect.Modifier.isStatic(main.getModifiers()) || main.getReturnType() != Void.TYPE) {
                throw new NoSuchMethodException("main 必须是 public static void main(String[] args)");
            }
            // Java 启动器同样接受非 public 的顶层 main 类。
            // A Java launcher also accepts a non-public top-level main class.
            main.setAccessible(true);
            final String[] realArgs = args == null ? new String[0] : args.clone();
            // STOP 可能在 dex 加载器准备阶段到达；不要清除该请求后再运行 main。
            // STOP may arrive while the dex loader is preparing. Never clear that request and run main.
            if ((listener != null && !listener.onStarted()) || ProgramRun.isStopped()) {
                ProgramRun.requestStop();
            } else {
                Thread programMain = new Thread(group, new Runnable() {
                    @Override public void run() {
                        if (ProgramRun.isStopped()) return;
                        try { main.invoke(null, (Object) realArgs); }
                        catch (InvocationTargetException exception) {
                            thrown.set(exception.getCause() == null ? exception : exception.getCause());
                        } catch (Throwable exception) { thrown.set(exception); }
                    }
                }, "jide-main");
                programMain.setContextClassLoader(loader);
                // 启动线程的 daemon 标志不能改变 Java main 的语义。
                // A launcher thread's daemon flag must not change Java main semantics.
                programMain.setDaemon(false);
                invoked = ProgramRun.start(programMain);
            }
        } catch (Throwable exception) {
            failure = exception;
        } finally {
            // 该线程组包含 main 与它继承来的全部非 daemon 工作线程。
            // The group includes main and all inherited non-daemon workers.
            waited = ProgramThreads.awaitGroup(group, 100);
            if (Thread.currentThread().isInterrupted() && !ProgramRun.isStopped()) {
                ProgramRun.requestStop();
            }
            stopped = ProgramRun.isStopped();
            if (!stopped && thrown.get() != null) failure = thrown.get();
            if (stopped) leftBehind = ProgramRun.aliveCount();
            ProgramRun.end();
            stream.requestFinish();
            if (listener != null && !stopped) listener.onCompleting();
            // 格式化用户异常可能耗时，也可能执行被重写的方法。
            // Formatting the user exception may take time or run overridden methods.
            if (!stopped && failure != null) {
                try { crash = runtimeTail(stack(failure), 16384); }
                catch (Throwable formattingFailed) { crash = failure.getClass().getName(); }
            }
            try { stream.finish(); }
            catch (IOException exception) { if (!stopped && crash == null) crash = exception.toString(); }
            if (legacy != null) legacy.finish();
            System.setOut(oldOut);
            System.setErr(oldErr);
            System.setIn(oldIn);
            sStopped = stopped;
        }
        String out = stream.captured();
        StringBuilder log = new StringBuilder();
        log.append("运行(DexClassLoader + main): ").append(mainClass)
                .append(" 参数=").append(args == null ? 0 : args.length).append(" 个\n");
        if (stopped) {
            log.append("  已请求停止程序");
            if (leftBehind > 0) log.append("; ").append(leftBehind).append(" 个线程尚未响应中断");
            log.append('\n');
        } else if (waited > 0) {
            log.append("  程序 main 与非守护线程已结束\n");
        }
        if (stream.omittedChars() > 0) {
            log.append("  输出日志仅保留末尾 ").append(ProgramOutput.CAPTURE_CHARS)
                    .append(" 字符; 已省略 ").append(stream.omittedChars()).append(" 字符\n");
        }
        if (out.length() > 0) {
            log.append("  ---- 程序原始输出 ----\n").append(out);
            if (!out.endsWith("\n")) log.append('\n');
            log.append("  ------------------\n");
        } else log.append("  (程序没有输出)\n");
        log.append("  本次运行: ").append((System.currentTimeMillis() - startedAt) / 1000.0)
                .append(" 秒, 保留输出 ").append(countLines(out)).append(" 行\n");
        if (crash != null) log.append("  ").append(crash).append('\n');
        return new Step(invoked && crash == null && !stopped, log.toString(), stopped, leftBehind);
    }

    static String runtimeTail(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text;
        int from = text.length() - maxChars;
        if (Character.isLowSurrogate(text.charAt(from))) from++;
        return "[前文已省略]\n" + text.substring(from);
    }

    /**
     * 文本行数，含末尾没有换行的最后一行。
     * Text line count, including the final unterminated line.
     */
    static int countLines(String text) {
        if (text == null || text.length() == 0) return 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        return text.charAt(text.length() - 1) == '\n' ? count : count + 1;
    }

    private static final class LegacyLines {
        private final OutputListener listener;
        private final StringBuilder pending = new StringBuilder();
        LegacyLines(OutputListener listener) { this.listener = listener; }
        void append(String text) {
            for (int i = 0; i < text.length(); i++) {
                char value = text.charAt(i);
                if (value == '\n') emit();
                else {
                    pending.append(value);
                    if (pending.length() >= 16384 && !Character.isHighSurrogate(value)) emit();
                }
            }
        }
        void finish() { if (pending.length() > 0) emit(); }
        private void emit() {
            String line = pending.toString();
            pending.setLength(0);
            listener.onLine(line);
        }
    }

    // 工具
    // Utilities.

    /**
     * 源目录下全部 .java（按相对路径排序：同一个工程两次编译的单元顺序一致）。
     * All .java files under the source directory, sorted by relative path, so two builds of one
     * project compile the units in the same order.
     */
    private static List<File> javaFiles(File dir) {
        List<File> out = new ArrayList<File>();
        collect(dir, out);
        Collections.sort(out, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getAbsolutePath().compareTo(b.getAbsolutePath());
            }
        });
        return out;
    }

    private static void collect(File dir, List<File> out) {
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    private static int countClasses(File dir) {
        int n = 0;
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return 0;
        for (File f : fs) {
            if (f.isDirectory()) n += countClasses(f);
            else if (f.getName().endsWith(".class")) n++;
        }
        return n;
    }

    private static File firstClass(File dir) {
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            if (f.isDirectory()) {
                File r = firstClass(f);
                if (r != null) return r;
            } else if (f.getName().endsWith(".class")) {
                return f;
            }
        }
        return null;
    }

    /**
     * 读文件头 n 字节（不足则返回实际读到的）；失败返回 null。
     * Read the first n bytes of a file, returning what was actually read; null on failure.
     */
    public static byte[] readHead(File f, int n) {
        if (f == null || !f.isFile()) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[n];
            int got = 0;
            while (got < n) {
                int r = in.read(b, got, n - got);
                if (r <= 0) break;
                got += r;
            }
            if (got == n) return b;
            byte[] c = new byte[got];
            System.arraycopy(b, 0, c, 0, got);
            return c;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static String stack(Throwable t) {
        if (t == null) return "未知异常";
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString().trim();
    }
}
