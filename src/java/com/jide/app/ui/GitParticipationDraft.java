package com.jide.app.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;

public final class GitParticipationDraft {
    /**
     * 真实仓库路径不会包含 NUL；普通字符串沿用 v1 的排除格式。
     * A real repository path cannot contain NUL; ordinary strings retain the v1 exclusion format.
     */
    public static final String INCLUDE_PREFIX = "\u0000+";
    private final Map<String, Boolean> original = new LinkedHashMap<>();
    private final Map<String, Boolean> selection = new LinkedHashMap<>();
    private boolean loaded;

    public boolean loadOnce(List<String> persisted) {
        if (loaded) return false;
        decode(persisted, original);
        selection.putAll(original);
        loaded = true;
        return true;
    }

    public boolean isLoaded() { return loaded; }
    public boolean isDirty() { return loaded && !original.equals(selection); }
    /**
     * 不透明的持久化规则，包含带 + 号的包含例外项。
     * Opaque persisted rules, including signed inclusion exceptions.
     */
    public List<String> exclusions() {
        return encode(selection);
    }
    public List<String> savedSelection() { return encode(original); }
    /**
     * 只返回真正被排除的路径，适合用于展示或恢复某个已保存的缺失路径。
     * Only actual excluded paths, suitable for presenting or restoring a saved missing path.
     */
    public List<String> excludedPaths() {
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Boolean> rule : selection.entrySet()) if (!rule.getValue()) result.add(rule.getKey());
        return Collections.unmodifiableList(result);
    }

    /**
     * 较早的一次保存完成后只推进基线，不丢弃较新的编辑。
     * A completed older save advances the baseline without discarding newer edits.
     */
    public void markSaved(List<String> persisted) {
        original.clear();
        decode(persisted, original);
        loaded = true;
    }
    /** 保存失败后恢复已被确认的仓库选择。 / Restore the acknowledged repository selection after a failed save. */
    public void restore(List<String> persisted) {
        original.clear();
        decode(persisted, original);
        selection.clear();
        selection.putAll(original);
        loaded = true;
    }

    public boolean excluded(String path) {
        return path != null && !participating(path, selection);
    }

    public boolean inherited(String path) {
        if (path == null) return false;
        int slash = path.lastIndexOf('/');
        return slash >= 0 && !participating(path.substring(0, slash), selection);
    }

    public static final class DisplayState {
        public final boolean anySelected, partial;
        private DisplayState(boolean anySelected, boolean partial) {
            this.anySelected = anySelected;
            this.partial = partial;
        }
    }

    /**
     * 未读取的目录直接展示其子树规则，不触发扫描。
     * Unread directories display their subtree rules without requesting a scan.
     */
    public DisplayState displayState(String path, boolean directory) {
        if (!loaded || path == null || path.isEmpty()) return new DisplayState(false, false);
        boolean anySelected = !excluded(path), anyExcluded = !anySelected;
        if (directory) for (Map.Entry<String, Boolean> rule : selection.entrySet()) {
            if (!rule.getKey().startsWith(path + "/")) continue;
            if (rule.getValue()) anySelected = true;
            else anyExcluded = true;
        }
        return new DisplayState(anySelected, directory && anySelected && anyExcluded);
    }

    /**
     * 完整缓存描述真实子项；为 null 时沿用未读取规则的回退逻辑。
     * A complete cache describes actual children; null retains the unread rule fallback.
     */
    public DisplayState displayState(String path, boolean directory, List<DisplayState> completeChildren) {
        if (!loaded || path == null || path.isEmpty() || !directory || completeChildren == null)
            return displayState(path, directory);
        if (completeChildren.isEmpty()) return displayState(path, false);
        boolean anySelected = false, anyExcluded = false;
        for (DisplayState child : completeChildren) {
            if (child == null) return displayState(path, directory);
            anySelected |= child.anySelected;
            anyExcluded |= !child.anySelected || child.partial;
        }
        return new DisplayState(anySelected, anySelected && anyExcluded);
    }

    public boolean partiallyExcluded(String directory) {
        if (directory == null || excluded(directory)) return false;
        for (Map.Entry<String, Boolean> rule : selection.entrySet())
            if (!rule.getValue() && rule.getKey().startsWith(directory + "/")) return true;
        return false;
    }

    /**
     * 文件夹的改变会作用于所有后代，包括从未加载过的目录。
     * A folder changes all descendants, including directories which have never been loaded.
     */
    public boolean setParticipating(String path, boolean participating, boolean directory) {
        if (!loaded || path == null || path.length() == 0 || path.indexOf('\u0000') >= 0) return false;
        Map<String, Boolean> before = new LinkedHashMap<>(selection);
        if (directory) selection.keySet().removeIf(item -> item.startsWith(path + "/"));
        selection.remove(path);
        if (participating(path, selection) != participating) selection.put(path, participating);
        return !before.equals(selection);
    }

    /**
     * 只有完整且非空的目录快照才能证明所有子项都被重新选中。
     * Only a complete nonempty directory snapshot can prove that every child was reselected.
     */
    public boolean promoteDirectory(String directory, List<String> completeDirectChildPaths) {
        return promoteDirectory(directory, completeDirectChildPaths, completeDirectChildPaths);
    }

    public boolean promoteDirectory(String directory, List<String> completeDirectChildPaths, List<String> directDirectories) {
        if (!loaded || directory == null || directory.isEmpty() || completeDirectChildPaths == null
                || completeDirectChildPaths.isEmpty() || directDirectories == null) return false;
        Set<String> directories = new HashSet<>(directDirectories);
        String prefix = directory + "/";
        for (String child : completeDirectChildPaths) {
            if (child == null || !child.startsWith(prefix) || child.indexOf('/', prefix.length()) >= 0
                    || excluded(child) || directories.contains(child) && partiallyExcluded(child)) return false;
        }
        return setParticipating(directory, true, true);
    }

    private static boolean participating(String path, Map<String, Boolean> rules) {
        String current = path;
        while (true) {
            Boolean rule = rules.get(current);
            if (rule != null) return rule;
            int slash = current.lastIndexOf('/');
            if (slash < 0) return true;
            current = current.substring(0, slash);
        }
    }
    private static void decode(List<String> persisted, Map<String, Boolean> into) {
        if (persisted == null) return;
        for (String rule : persisted) {
            if (rule == null) continue;
            boolean include = rule.startsWith(INCLUDE_PREFIX);
            String path = include ? rule.substring(INCLUDE_PREFIX.length()) : rule;
            into.put(path, include);
        }
    }
    private static List<String> encode(Map<String, Boolean> rules) {
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Boolean> rule : new TreeMap<>(rules).entrySet())
            result.add(rule.getValue() ? INCLUDE_PREFIX + rule.getKey() : rule.getKey());
        return Collections.unmodifiableList(result);
    }
}
