package com.jide.app.toolchain;

import com.jide.app.project.ProjectConfig;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class ProjectResources {
    private ProjectResources() { }

    /**
     * 非 Java 源文件，加上约定的生产资源根目录，都保留原始路径。
     * Non-Java source files plus conventional production resource roots, with original paths.
     */
    public static void copy(File project, File source, File output) throws IOException {
        output = outputDirectory(project, output);
        Inputs inputs = new Inputs(project, source, output);
        Map<String, File> resources = inputs.resources();
        for (Map.Entry<String, File> resource : resources.entrySet()) {
            File target = new File(output, resource.getKey());
            writable(output, target);
            Files.createDirectories(target.getParentFile().toPath());
            Files.copy(resource.getValue().toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 包含路径与字节，因此资源的修改、新增与删除都会让构建失效。
     * Includes paths and bytes, so resource edits, additions and removals invalidate a build.
     */
    public static String fingerprint(File project, File source, File output) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Map.Entry<String, File> resource : new Inputs(project, source, output).resources().entrySet()) {
            digest.update(resource.getKey().getBytes("UTF-8")); digest.update((byte) 0);
            File file = resource.getValue();
            digest.update(Long.toString(file.length()).getBytes("UTF-8")); digest.update((byte) 0);
            try (InputStream in = Files.newInputStream(file.toPath())) {
                byte[] bytes = new byte[16384]; int count;
                while ((count = in.read(bytes)) != -1) digest.update(bytes, 0, count);
            }
            digest.update((byte) 0);
        }
        StringBuilder value = new StringBuilder();
        for (byte item : digest.digest()) value.append(String.format(java.util.Locale.US, "%02x", item & 255));
        return value.toString();
    }

    /**
     * 编译与编译前入口发现共用的只读源输入。
     * Read-only source inputs shared by compilation and pre-compilation entry discovery.
     */
    public static List<File> javaFiles(File project, File source, File output) throws IOException {
        Inputs inputs = new Inputs(project, source, output);
        List<File> files = new ArrayList<File>();
        inputs.scanJava(inputs.source, files);
        return files;
    }

    static Map<String, File> resourceFiles(File project, File source, File output) throws IOException {
        return new Inputs(project, source, output).resources();
    }

    static File outputDirectory(File project, File output) throws IOException {
        Path target = output.toPath().toAbsolutePath().normalize();
        if (project != null) {
            Path declared = project.toPath().toAbsolutePath().normalize();
            if (target.startsWith(declared)) target = project.getCanonicalFile().toPath().resolve(declared.relativize(target));
        }
        for (Path current = target; current != null; current = current.getParent())
            if (Files.isSymbolicLink(current)) throw new IOException("编译输出不能是符号链接: " + current);
        return target.toFile();
    }

    private static void writable(File root, File target) throws IOException {
        Path path = target.toPath().toAbsolutePath().normalize();
        Path base = root.toPath().toAbsolutePath().normalize();
        if (!path.startsWith(base)) throw new IOException("资源输出不在编译目录: " + target);
        for (Path current = path; current != null; current = current.getParent())
            if (Files.isSymbolicLink(current)) throw new IOException("资源输出不能是符号链接: " + current);
    }

    private static final class Inputs {
        final File source;
        final List<File> roots = new ArrayList<File>();
        final List<File> excluded = new ArrayList<File>();
        final List<File> dependencies = new ArrayList<File>();
        Inputs(File project, File src, File output) throws IOException {
            if (src == null || !src.isDirectory()) throw new IOException("源码目录不可用: " + src);
            rejectLink(src);
            source = src.getCanonicalFile();
            File destination = outputDirectory(project, output);
            if (source.toPath().startsWith(destination.toPath()))
                throw new IOException("编译输出不能包含源码目录: " + output);
            excluded.add(destination);
            roots.add(source);
            if (project != null) {
                File root = project.getCanonicalFile();
                excluded.add(new File(root, "out"));
                excluded.add(new File(root, ".git"));
                ProjectConfig config = ProjectConfig.read(root);
                config = config == null ? ProjectConfig.defaults() : config;
                File library = config.libDir(root).getCanonicalFile();
                for (String jar : config.libJars(root)) dependencies.add(new File(jar).getCanonicalFile());
                excluded.add(new File(root, "src/test/resources"));
                addRoot(new File(root, "resources"), destination);
                addRoot(new File(root, "src/main/resources"), destination);
                boolean containsSource = false;
                for (File input : roots) if (input.toPath().startsWith(library.toPath())) containsSource = true;
                if (!containsSource) excluded.add(library);
            }
        }
        void addRoot(File root, File destination) throws IOException {
            if (!root.exists() && !Files.isSymbolicLink(root.toPath())) return;
            rejectLink(root);
            if (!root.isDirectory()) throw new IOException("资源根不是目录: " + root);
            root = root.getCanonicalFile();
            if (root.toPath().startsWith(destination.toPath()))
                throw new IOException("编译输出不能包含资源目录: " + root);
            if (!roots.contains(root)) roots.add(root);
        }
        boolean excluded(File file) throws IOException {
            if (file.getName().equals(".git")) return true;
            Path path = file.getCanonicalFile().toPath();
            if (dependencies.contains(path.toFile())) return true;
            for (File item : excluded) if (path.startsWith(item.toPath())) return true;
            return false;
        }
        void scanJava(File directory, List<File> result) throws IOException {
            if (excluded(directory)) return;
            for (File file : children(directory)) {
                if (excluded(file)) continue;
                rejectLink(file);
                if (file.isDirectory()) {
                    if (!roots.subList(1, roots.size()).contains(file)) scanJava(file, result);
                } else if (file.getName().endsWith(".java")) result.add(file);
            }
        }
        Map<String, File> resources() throws IOException {
            Map<String, File> result = new TreeMap<String, File>();
            for (File root : roots) scanResources(root, root, result);
            return result;
        }
        void scanResources(File root, File directory, Map<String, File> result) throws IOException {
            if (excluded(directory)) return;
            for (File file : children(directory)) {
                if (excluded(file)) continue;
                rejectLink(file);
                if (file.isDirectory()) {
                    if (!file.equals(root) && roots.contains(file)) continue;
                    scanResources(root, file, result);
                } else if (file.isFile() && !file.getName().endsWith(".java") && !file.getName().endsWith(".class")) {
                    String path = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
                    File previous = result.get(path);
                    if (previous != null && !same(previous, file)) throw new IOException("项目资源冲突: " + path
                            + " (" + previous + ", " + file + ")");
                    if (previous == null) result.put(path, file);
                }
            }
        }
        File[] children(File directory) throws IOException {
            File[] files = directory.listFiles();
            if (files == null) throw new IOException("无法读取项目输入: " + directory);
            Arrays.sort(files); return files;
        }
    }
    private static void rejectLink(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath())) throw new IOException("项目输入不支持符号链接: " + file);
    }
    private static boolean same(File one, File two) throws IOException {
        if (one.length() != two.length()) return false;
        try (InputStream a = Files.newInputStream(one.toPath()); InputStream b = Files.newInputStream(two.toPath())) {
            byte[] first = new byte[16384], second = new byte[16384];
            int count;
            while ((count = a.read(first)) != -1) {
                int filled = 0, part;
                while (filled < count && (part = b.read(second, filled, count - filled)) != -1) filled += part;
                if (filled != count) return false;
                for (int i = 0; i < count; i++) if (first[i] != second[i]) return false;
            }
            return b.read() == -1;
        }
    }
}
