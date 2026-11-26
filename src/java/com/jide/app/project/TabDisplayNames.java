package com.jide.app.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TabDisplayNames {
    private TabDisplayNames() { }

    /**
     * 按标签身份返回显示前缀快照。只有打开了不同路径的同名文件才显示目录；
     * 无前缀为空字符串，有前缀带末尾 /，调用方可以单独设置它的字号和颜色。
     * 直接位于源码根的文件只显示文件名；其他文件优先源码根相对目录，再退
     * 项目根相对目录、完整父目录，裁掉根后仍同名时使用完整父目录。
     * 未命名/无效路径不参与消歧。
     * 路径只做分隔符和 . / .. 的词法归一化，不访问文件系统或解析 package 声明。
     * Returns a snapshot of display prefixes keyed by tab identity. A directory appears only
     * when the same file name is open from different paths; no prefix is an empty string and
     * a present prefix ends with /, so callers can set its text size and color separately.
     * A file directly under the source root shows only its file name; other files prefer the
     * source-root-relative directory, then the project-root-relative directory, then the full
     * parent directory, and keep the full parent directory when the trimmed root still collides.
     * Unnamed and invalid paths take no part in disambiguation. Paths are normalized lexically
     * for separators and . / .. only, without touching the file system or parsing package
     * declarations.
     */
    public static <T> Map<TabModel.Tab<T>, String> prefixes(List<TabModel.Tab<T>> tabs,
            String sourceRoot, String projectRoot) {
        Map<TabModel.Tab<T>, String> result = new IdentityHashMap<TabModel.Tab<T>, String>();
        if (tabs == null) return Collections.unmodifiableMap(result);
        Map<String, List<Location<T>>> groups = new LinkedHashMap<String, List<Location<T>>>();
        String source = normalize(sourceRoot);
        String project = normalize(projectRoot);
        for (TabModel.Tab<T> tab : tabs) {
            if (tab == null) continue;
            result.put(tab, "");
            if (!isFilePath(tab.path)) continue;
            String path = normalize(tab.path);
            String name = TabModel.titleOf(path);
            List<Location<T>> group = groups.get(name);
            if (group == null) {
                group = new ArrayList<Location<T>>();
                groups.put(name, group);
            }
            group.add(new Location<T>(tab, path, parentOf(path)));
        }
        for (List<Location<T>> group : groups.values()) {
            Set<String> paths = new HashSet<String>();
            for (Location<T> file : group) paths.add(file.path);
            if (paths.size() < 2) continue;
            Map<String, Set<String>> prefixPaths = new LinkedHashMap<String, Set<String>>();
            for (Location<T> file : group) {
                file.prefix = directoryPrefix(file.parent, source, project);
                Set<String> matching = prefixPaths.get(file.prefix);
                if (matching == null) {
                    matching = new HashSet<String>();
                    prefixPaths.put(file.prefix, matching);
                }
                matching.add(file.path);
            }
            for (Location<T> file : group) {
                String prefix = prefixPaths.get(file.prefix).size() > 1
                        ? withSlash(file.parent) : file.prefix;
                result.put(file.tab, source != null && source.equals(file.parent) ? "" : prefix);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static final class Location<T> {
        final TabModel.Tab<T> tab;
        final String path, parent;
        String prefix;
        Location(TabModel.Tab<T> tab, String path, String parent) {
            this.tab = tab;
            this.path = path;
            this.parent = parent;
        }
    }

    private static boolean isFilePath(String path) {
        if (path == null || path.length() == 0 || path.indexOf('\0') >= 0) return false;
        char end = path.charAt(path.length() - 1);
        if (end == '/' || end == '\\') return false;
        String name = TabModel.titleOf(path);
        return !".".equals(name) && !"..".equals(name);
    }

    private static String directoryPrefix(String parent, String source, String project) {
        String relative = relativeTo(parent, source);
        if (relative == null) relative = relativeTo(parent, project);
        return withSlash(relative == null ? parent : relative);
    }

    private static String relativeTo(String path, String root) {
        if (root == null || root.length() == 0) return null;
        if (path.equals(root)) return "";
        String prefix = root.endsWith("/") ? root : root + "/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : null;
    }

    private static String withSlash(String directory) {
        if (directory.length() == 0) return "./";
        return directory.endsWith("/") ? directory : directory + "/";
    }

    private static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        if (slash < 0) return "";
        if (slash == 0 || (slash == 2 && path.charAt(1) == ':'))
            return path.substring(0, slash + 1);
        return path.substring(0, slash);
    }

    /**
     * 保留大小写及绝对/相对路径身份，同时支持 TabModel 已支持的 Windows 分隔符。
     * Keeps case and absolute/relative path identity, and supports the Windows separators
     * that TabModel already supports.
     */
    private static String normalize(String path) {
        if (path == null || path.length() == 0 || path.indexOf('\0') >= 0) return null;
        String value = path.replace('\\', '/');
        String head = "";
        int start = 0;
        if (value.startsWith("//")) { head = "//"; start = 2; }
        else if (value.startsWith("/")) { head = "/"; start = 1; }
        else if (value.length() >= 3 && value.charAt(1) == ':' && value.charAt(2) == '/') {
            head = value.substring(0, 3);
            start = 3;
        }
        List<String> parts = new ArrayList<String>();
        for (String part : value.substring(start).split("/")) {
            if (part.length() == 0 || ".".equals(part)) continue;
            if ("..".equals(part) && !parts.isEmpty() && !"..".equals(parts.get(parts.size() - 1))) {
                parts.remove(parts.size() - 1);
            } else if (!"..".equals(part) || head.length() == 0) {
                parts.add(part);
            }
        }
        StringBuilder out = new StringBuilder(head);
        for (String part : parts) {
            if (out.length() > 0 && out.charAt(out.length() - 1) != '/') out.append('/');
            out.append(part);
        }
        return out.toString();
    }
}
