package com.jide.app.project;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class SourceFingerprint {
    private SourceFingerprint() { }

    /**
     * 与 lib 指纹一致，只比较路径、大小和修改时间，不解析源码内容。
     * Like lib fingerprints, compares paths, sizes and mtimes without parsing source contents.
     */
    public static String of(File root) {
        if (Thread.currentThread().isInterrupted()) return null;
        if (root == null) return "";
        List<String> entries = new ArrayList<String>();
        String rootPath = path(root);
        if (!collect(root, entries, new HashSet<String>())) return null;
        Collections.sort(entries);
        StringBuilder result = new StringBuilder(rootPath).append('\n');
        for (String entry : entries) result.append(entry).append('\n');
        return result.toString();
    }

    private static boolean collect(File directory, List<String> entries, Set<String> visited) {
        if (Thread.currentThread().isInterrupted()) return false;
        String current = path(directory);
        if (!visited.add(current)) return true;
        File[] children;
        try { children = directory.listFiles(); }
        catch (SecurityException failure) { children = null; }
        if (children == null) {
            entries.add("!" + current);
            return true;
        }
        for (File child : children) {
            if (Thread.currentThread().isInterrupted()) return false;
            try {
                if (child.isDirectory()) {
                    if (!collect(child, entries, visited)) return false;
                } else if (child.getName().endsWith(".java")) {
                    String name = path(child);
                    entries.add(name.length() + ":" + name + '|' + child.lastModified() + '|' + child.length());
                }
            } catch (SecurityException failure) { entries.add("!" + path(child)); }
        }
        return true;
    }

    private static String path(File file) {
        try { return file.getCanonicalPath(); }
        catch (IOException | SecurityException failure) { return file.getAbsolutePath(); }
    }
}
