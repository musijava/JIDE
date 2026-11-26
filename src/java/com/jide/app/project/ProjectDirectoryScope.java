package com.jide.app.project;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class ProjectDirectoryScope {
    private final File root;
    private final String prefix;

    public ProjectDirectoryScope(File project) throws IOException {
        if (project == null) throw new IOException("Missing project directory");
        root = project.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Missing project directory");
        String path = root.getPath();
        prefix = path.endsWith(File.separator) ? path : path + File.separator;
    }

    public File root() { return root; }

    private File checked(File file) {
        if (file == null) return null;
        try {
            File canonical = file.getCanonicalFile();
            return canonical.equals(root) || canonical.getPath().startsWith(prefix) ? canonical : null;
        } catch (IOException | SecurityException failure) {
            return null;
        }
    }

    public File directory(File file) {
        File canonical = checked(file);
        return canonical != null && canonical.isDirectory() ? canonical : null;
    }

    /**
     * 同时允许尚未创建的目录，但拒绝文件与越界的符号链接。
     * Also permits a not-yet-created directory, while rejecting files and escaping symlinks.
     */
    public String relativePath(File file) {
        File canonical = checked(file);
        if (canonical == null || canonical.exists() && !canonical.isDirectory()) return null;
        return canonical.equals(root) ? "." : canonical.getPath().substring(prefix.length());
    }

    public List<File> children(File parent) {
        File directory = directory(parent);
        List<File> result = new ArrayList<>();
        File[] files = directory == null ? null : directory.listFiles();
        if (files != null) for (File file : files) if (directory(file) != null) result.add(file);
        Collections.sort(result, new Comparator<File>() {
            @Override public int compare(File left, File right) {
                int order = left.getName().compareToIgnoreCase(right.getName());
                return order != 0 ? order : left.getName().compareTo(right.getName());
            }
        });
        return result;
    }
}
