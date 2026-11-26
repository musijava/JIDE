package com.jide.app.ui;

import com.jide.app.git.GitParticipation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GitParticipationTree {
    static final class Row {
        final String path;
        final GitParticipation.Entry entry;
        final int depth;
        Row(String path, GitParticipation.Entry entry, int depth) {
            this.path = path;
            this.entry = entry;
            this.depth = depth;
        }
        boolean failed() { return entry == null; }
    }

    private final Map<String, GitParticipation.Snapshot> directories = new LinkedHashMap<>();
    private final Set<String> expanded = new LinkedHashSet<>();
    private final Set<String> failures = new LinkedHashSet<>();

    boolean isLoaded() { return directories.containsKey(""); }
    boolean expanded(String path) { return expanded.contains(path); }
    boolean failed(String path) { return failures.contains(path); }
    boolean needsRead(String path) { return !directories.containsKey(path) || failed(path); }
    boolean hasChildren(String path) {
        GitParticipation.Snapshot snapshot = directories.get(path);
        return snapshot == null || !snapshot.entries.isEmpty() || failed(path);
    }

    /**
     * 刷新只读取根目录和用户已展开的目录；展开操作只读取一个目录。
     * A refresh reads root and only directories the user has opened; opening reads one directory.
     */
    List<String> loadDirectories(String requested) {
        if (requested != null && !requested.isEmpty()) return Collections.singletonList(requested);
        Set<String> required = new LinkedHashSet<>(expanded);
        for (String path : expanded) {
            int slash = path.lastIndexOf('/');
            while (slash > 0) {
                required.add(path.substring(0, slash));
                slash = path.lastIndexOf('/', slash - 1);
            }
        }
        List<String> result = new ArrayList<>(required);
        Collections.sort(result, Comparator.comparingInt(GitParticipationTree::depth).thenComparing(path -> path));
        result.add(0, "");
        return result;
    }

    boolean toggle(String path) {
        GitParticipation.Entry entry = entry(path);
        if (entry == null || !entry.directory || !hasChildren(path)) return false;
        if (!expanded.remove(path)) expanded.add(path);
        return true;
    }

    void bind(GitParticipation.Snapshot snapshot) {
        if (snapshot == null || snapshot.directory == null) return;
        String path = snapshot.directory;
        GitParticipation.Entry parent = path.isEmpty() ? null : entry(path);
        if (!path.isEmpty() && (parent == null || !parent.directory)) return;
        GitParticipation.Snapshot previous = directories.get(path);
        if (previous != null) {
            for (GitParticipation.Entry old : previous.entries) {
                if (!old.directory) continue;
                boolean retained = false;
                for (GitParticipation.Entry current : snapshot.entries)
                    if (old.path.equals(current.path) && current.directory) { retained = true; break; }
                if (!retained) removeBranch(old.path);
            }
        }
        directories.put(path, snapshot);
        failures.remove(path);
    }

    void fail(String path) {
        GitParticipation.Entry entry = path == null || path.isEmpty() ? null : entry(path);
        if (path != null && (path.isEmpty() || entry != null && entry.directory)) failures.add(path);
    }

    List<GitParticipation.Entry> roots() {
        GitParticipation.Snapshot root = directories.get("");
        return root == null ? Collections.emptyList() : new ArrayList<>(root.entries);
    }

    /**
     * 返回完整的直接子项快照；没有可信的缓存列表时返回 null。
     * A complete direct-child snapshot, or null when no trustworthy listing is cached.
     */
    List<String> cachedChildren(String directory) {
        GitParticipation.Snapshot snapshot = directories.get(directory);
        if (snapshot == null || failures.contains(directory)) return null;
        List<String> children = new ArrayList<>();
        for (GitParticipation.Entry entry : snapshot.entries) children.add(entry.path);
        return children;
    }

    List<String> cachedDirectories(String directory) {
        GitParticipation.Snapshot snapshot = directories.get(directory);
        if (snapshot == null || failures.contains(directory)) return null;
        List<String> children = new ArrayList<>();
        for (GitParticipation.Entry entry : snapshot.entries) if (entry.directory) children.add(entry.path);
        return children;
    }

    List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        append("", 0, rows, new LinkedHashSet<>());
        return rows;
    }

    void clear() { directories.clear(); expanded.clear(); failures.clear(); }

    private void append(String directory, int depth, List<Row> rows, Set<String> visiting) {
        if (!visiting.add(directory)) return;
        GitParticipation.Snapshot snapshot = directories.get(directory);
        if (snapshot != null) for (GitParticipation.Entry entry : snapshot.entries) {
            rows.add(new Row(entry.path, entry, depth));
            if (entry.directory && expanded.contains(entry.path)) {
                if (failures.contains(entry.path)) rows.add(new Row(entry.path, null, depth + 1));
                append(entry.path, depth + 1, rows, visiting);
            }
        }
        visiting.remove(directory);
    }

    private GitParticipation.Entry entry(String path) {
        if (path == null || path.isEmpty()) return null;
        int slash = path.lastIndexOf('/');
        GitParticipation.Snapshot parent = directories.get(slash < 0 ? "" : path.substring(0, slash));
        if (parent != null) for (GitParticipation.Entry entry : parent.entries)
            if (path.equals(entry.path)) return entry;
        return null;
    }

    private void removeBranch(String path) {
        directories.keySet().removeIf(value -> within(value, path));
        expanded.removeIf(value -> within(value, path));
        failures.removeIf(value -> within(value, path));
    }
    private static boolean within(String value, String parent) { return value.equals(parent) || value.startsWith(parent + "/"); }
    private static int depth(String path) {
        int depth = 0;
        for (int index = 0; index < path.length(); index++) if (path.charAt(index) == '/') ++depth;
        return depth;
    }
}
