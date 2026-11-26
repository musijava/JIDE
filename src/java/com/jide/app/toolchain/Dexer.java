package com.jide.app.toolchain;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;

public final class Dexer {

    /**
     * 设备内运行的最低 API(与应用的 minSdk 对齐; 决定脱糖策略)。
     * Lowest API level the app runs on, aligned with the app's minSdk; it decides the
     * desugaring policy.
     */
    private static final int MIN_API = 21;

    public static final class Result {
        public final boolean ok;
        public final String log;
        Result(boolean ok, String log) { this.ok = ok; this.log = log; }
    }

    /**
     * 便于调用方直接当步骤结果用。
     * Lets callers use the result directly as a pipeline step.
     */
    public static JavaToolchain.Step step(String[] inputs, File outDex) {
        return step(inputs, outDex, false);
    }

    public static JavaToolchain.Step step(String[] inputs, File outDex,
            boolean preserveVariableNames) {
        Result r = dex(inputs, outDex, preserveVariableNames);
        return new JavaToolchain.Step(r.ok, r.log);
    }

    // 数据库驱动准备在离开其界面后可能与程序运行重叠。
    // D8 会接管整个进程的输出，因此所有调用方共用这把转换锁。
    // Database driver preparation can overlap a program run after leaving its screen.
    // D8 captures process-wide output, so every caller shares this conversion lock.
    public static synchronized Result dex(String[] inputs, File outDex) {
        return dex(inputs, outDex, false);
    }

    public static synchronized Result dex(String[] inputs, File outDex,
            boolean preserveVariableNames) {
        StringBuilder log = new StringBuilder();
        File parent = outDex.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return new Result(false, "dex: 无法创建输出目录 " + parent + "\n");
        }
        if (outDex.exists() && !outDex.delete()) {
            return new Result(false, "dex: 无法覆盖旧产物 " + outDex + "\n");
        }
        // 目录要展开成 .class 文件: d8 的 API(`addProgramFiles`)不像命令行那样接受目录,
        // 直接给目录会报 `Unsupported source file type`jar/文件按原样给。
        // Directories are expanded to .class files: the d8 API (`addProgramFiles`) does not
        // accept a directory the way its command line does and reports
        // `Unsupported source file type`; jar files are passed as they are.
        java.util.List<java.nio.file.Path> paths = new java.util.ArrayList<java.nio.file.Path>();
        for (int i = 0; inputs != null && i < inputs.length; i++) {
            if (inputs[i] == null) continue;
            File f = new File(inputs[i]);
            if (!f.exists()) continue;
            if (f.isDirectory()) {
                collectClasses(f, paths);
            } else {
                paths.add(f.toPath());
            }
        }
        if (paths.isEmpty()) return new Result(false, "dex: 没有输入\n");

        // d8 会往 System.out/err 打日志: 收进缓冲, 供控制台显示(与当年 dx 的处理一致)
        // d8 logs to System.out/err, so the output is captured into a buffer for the console.
        PrintStream oldOut = System.out, oldErr = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        String crash = null;
        boolean ok = false;
        try {
            System.setOut(new PrintStream(o, true, "UTF-8"));
            System.setErr(new PrintStream(e, true, "UTF-8"));
            com.android.tools.r8.D8Command.Builder b = com.android.tools.r8.D8Command.builder();
            for (java.nio.file.Path path : paths) {
                if (path.toString().endsWith(".class")) {
                    byte[] original = java.nio.file.Files.readAllBytes(path);
                    b.addClassProgramData(CodeSourceCalls.adapt(original),
                            com.android.tools.r8.origin.Origin.unknown());
                } else {
                    b.addProgramFiles(path);
                }
            }
            b.setMinApiLevel(MIN_API);
            // RELEASE 丢弃局部变量的调试名。DEBUG 保留 ECJ 生成的类元数据,
            // 前提是项目开启了名字保留设置。
            // RELEASE drops local-variable debug names. DEBUG retains the class metadata
            // produced by ECJ when the project's name-retention setting is enabled.
            b.setMode(preserveVariableNames
                    ? com.android.tools.r8.CompilationMode.DEBUG
                    : com.android.tools.r8.CompilationMode.RELEASE);
            b.setOutput(outDex.getParentFile().toPath(), com.android.tools.r8.OutputMode.DexIndexed);
            com.android.tools.r8.D8.run(b.build());
            ok = true;
        } catch (Throwable t) {
            crash = stack(t);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        // d8 的 Dex 输出模式把它写成 <目录>/classes.dex: 命名成我们要的文件名
        // d8's dex output mode writes <dir>/classes.dex, so it is renamed to the file name
        // the caller asked for.
        File produced = new File(outDex.getParentFile(), "classes.dex");
        if (ok && produced.isFile() && !produced.equals(outDex)) {
            if (outDex.exists()) outDex.delete();
            if (!produced.renameTo(outDex)) {
                log.append("dex: 产物改名失败 ").append(produced).append(" -> ").append(outDex).append('\n');
            }
        }
        log.append("转 dex(d8 ").append(d8Version()).append("): ")
           .append(paths.size()).append(" 个输入 -> ").append(outDex.getName()).append('\n');
        log.append("  产物=").append(outDex.length()).append(" 字节 版本=")
           .append(BytecodeHeaders.dexVersion(readHead(outDex, 8))).append('\n');
        String otext = o.toString().trim(), etext = e.toString().trim();
        if (otext.length() > 0) log.append("  d8 out: ").append(etext.length() > 0 ? otext : otext).append('\n');
        if (etext.length() > 0) log.append("  d8 err: ").append(etext).append('\n');
        if (crash != null) log.append("  异常: ").append(crash).append('\n');
        return new Result(ok && outDex.isFile() && outDex.length() > 0, log.toString());
    }

    /**
     * 递归收集目录下的 .class 文件。
     * Collects the .class files below a directory recursively.
     */
    private static void collectClasses(File dir, java.util.List<java.nio.file.Path> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        java.util.Arrays.sort(fs);
        for (int i = 0; i < fs.length; i++) {
            if (fs[i].isDirectory()) collectClasses(fs[i], out);
            else if (fs[i].getName().endsWith(".class")) out.add(fs[i].toPath());
        }
    }

    private static String d8Version() {
        try {
            return com.android.tools.r8.Version.getVersionString();
        } catch (Throwable t) {
            return "8.x";
        }
    }

    private static byte[] readHead(File f, int n) {
        try {
            byte[] b = new byte[n];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int r = in.read(b);
            in.close();
            return (r == n) ? b : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String stack(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }

    private Dexer() { }
}
