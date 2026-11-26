package com.jide.app.toolchain;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class ProjectRunFiles {
    private static final Map<String, Lease> active = new HashMap<String, Lease>();
    private static long nextId;
    private ProjectRunFiles() { }

    public static File directory(File project) { return new File(project, "out/run"); }

    public static synchronized Lease tryAcquire(File project) throws IOException {
        String key = project.getCanonicalPath();
        if (active.containsKey(key)) return null;
        Lease lease = new Lease(key, ++nextId);
        active.put(key, lease);
        return lease;
    }

    /**
     * 把编辑器对该项目的所有权恰好转移给控制台一次。
     * Transfer the editor's ownership to the console exactly once.
     */
    public static synchronized Lease claim(File project, long id) throws IOException {
        Lease lease = active.get(project.getCanonicalPath());
        if (lease == null || lease.id != id || lease.claimed) return null;
        lease.claimed = true;
        return lease;
    }

    public static final class Lease implements AutoCloseable {
        private final String key;
        public final long id;
        private boolean claimed;
        private Lease(String key, long id) { this.key = key; this.id = id; }
        @Override public void close() {
            synchronized (ProjectRunFiles.class) {
                if (active.get(key) == this) active.remove(key);
            }
        }
    }

    /**
     * 保留用户数据和上一次的输出；后续步骤会覆盖生成的文件。
     * Keep user data and previous output in place; later steps overwrite generated files.
     */
    public static void prepare(File project) throws IOException {
        File canonicalProject = project.getCanonicalFile();
        Path out = new File(canonicalProject, "out").toPath();
        Path run = out.resolve("run");
        if (Files.isSymbolicLink(out) || Files.isSymbolicLink(run))
            throw new IOException("运行输出目录不能是符号链接: " + run);
        requireWritableOutput(project, run.resolve("classes").toFile());
        Files.createDirectories(run.resolve("classes"));
    }

    /**
     * 拒绝输出路径上的链接，避免覆盖生成文件时穿透用户链接写入。
     * Refuse output links so covering a generated file cannot write through a user link.
     */
    static void requireWritableOutput(File project, File output) throws IOException {
        Path root = project.getCanonicalFile().toPath();
        Path target = output.toPath().toAbsolutePath().normalize();
        Path declaredRoot = project.toPath().toAbsolutePath().normalize();
        if (target.startsWith(declaredRoot)) target = root.resolve(declaredRoot.relativize(target));
        Path run = root.resolve("out/run");
        if (!target.startsWith(run)) throw new IOException("运行输出不在项目目录: " + output);
        for (Path path = target; path != null && path.startsWith(root); path = path.getParent()) {
            if (Files.isSymbolicLink(path))
                throw new IOException("运行产物路径不能是符号链接: " + path);
        }
    }
}
