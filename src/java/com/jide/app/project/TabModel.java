package com.jide.app.project;

import java.util.ArrayList;
import java.util.List;

public final class TabModel {

    public static final class Tab<T> {
        /**
         * 绝对路径; 未命名的临时标签为 null。
         * Absolute path; null for an unnamed temporary tab.
         */
        public String path;
        public String title;
        public boolean dirty;
        /**
         * 调用方挂载的载荷(编辑器实例等)。
         * Payload attached by the caller, such as the editor instance.
         */
        public T payload;

        public Tab(String path, String title) {
            this.path = path;
            this.title = title;
        }
    }

    private TabModel() { }

    /**
     * 已打开该路径的标签下标; 未打开返回 -1(path 为 null 时恒 -1)。
     * Index of the tab that has this path open, or -1; a null path is always -1.
     */
    public static <T> int indexOf(List<Tab<T>> tabs, String path) {
        if (tabs == null || path == null) return -1;
        for (int i = 0; i < tabs.size(); i++) {
            Tab<T> t = tabs.get(i);
            if (t != null && path.equals(t.path)) return i;
        }
        return -1;
    }

    /**
     * path 是否就是 root，或位于 root 目录下；不会把 /src2 误当成 /src 的子目录。
     * Whether path is root or lies below it; /src2 is never taken for a child of /src.
     */
    public static boolean isAtOrBelow(String path, String root) {
        if (path == null || root == null || root.length() == 0) return false;
        if (path.equals(root)) return true;
        String prefix = root.endsWith("/") ? root : root + "/";
        return path.startsWith(prefix);
    }

    /**
     * 文件树重命名文件或目录后，将已打开文件的路径映射到新位置。
     * Maps an open file's path to its new place after the file tree renames a file or
     * directory.
     */
    public static String pathAfterRename(String path, String oldPath, String newPath) {
        if (!isAtOrBelow(path, oldPath) || newPath == null) return path;
        if (path.equals(oldPath)) return newPath;
        String oldPrefix = oldPath.endsWith("/") ? oldPath : oldPath + "/";
        String newPrefix = newPath.endsWith("/") ? newPath : newPath + "/";
        return newPrefix + path.substring(oldPrefix.length());
    }

    /**
     * 重命名后同步标签路径和标题；编辑内容与脏标记保持原状。
     * Syncs the tab path and title after a rename; the edit buffer and dirty flag stay as
     * they are.
     */
    public static <T> boolean renameTab(Tab<T> tab, String oldPath, String newPath) {
        if (tab == null || tab.path == null) return false;
        String moved = pathAfterRename(tab.path, oldPath, newPath);
        if (moved.equals(tab.path)) return false;
        tab.path = moved;
        tab.title = titleOf(moved);
        return true;
    }

    /**
     * 磁盘文件删除后保留编辑缓冲区，并标为未保存的未命名文件。
     * Keeps the edit buffer after the disk file is deleted and marks the tab an unsaved
     * unnamed file.
     */
    public static <T> boolean detachDeletedTab(Tab<T> tab, String deletedPath) {
        if (tab == null || !isAtOrBelow(tab.path, deletedPath)) return false;
        tab.path = null;
        tab.title = titleOf(null);
        tab.dirty = true;
        return true;
    }

    /**
     * 删除磁盘项后关闭其所有标签；仍在列表的当前标签保持激活，否则优先右邻。
     * Closes every tab of a deleted disk entry; the active tab stays active while it is still
     * listed, otherwise the right neighbour is preferred.
     */
    public static <T> DeletedTabs<T> closeDeleted(List<Tab<T>> tabs, String deletedPath,
            int activeIndex) {
        List<Tab<T>> removed = new ArrayList<Tab<T>>();
        if (tabs == null) return new DeletedTabs<T>(removed, -1);
        Tab<T> active = activeIndex >= 0 && activeIndex < tabs.size() ? tabs.get(activeIndex) : null;
        int beforeActive = 0;
        for (int i = 0; i < tabs.size(); i++) {
            Tab<T> tab = tabs.get(i);
            if (tab != null && isAtOrBelow(tab.path, deletedPath)) removed.add(tab);
            else if (i < activeIndex) beforeActive++;
        }
        tabs.removeAll(removed);
        int next = indexOfIdentity(tabs, active);
        if (next < 0 && !tabs.isEmpty()) next = Math.min(beforeActive, tabs.size() - 1);
        return new DeletedTabs<T>(removed, next);
    }

    public static final class DeletedTabs<T> {
        public final List<Tab<T>> removed;
        public final int activeIndex;
        private DeletedTabs(List<Tab<T>> removed, int activeIndex) {
            this.removed = removed;
            this.activeIndex = activeIndex;
        }
    }

    /**
     * 打开一个文件标签: 已打开则复用(返回既有下标), 否则追加到末尾; 两种情况都返回应激活的下标。
     * Opens a file tab: an already open file is reused and its index returned, otherwise the
     * tab is appended. Both cases return the index to activate.
     */
    public static <T> int open(List<Tab<T>> tabs, String path, String title) {
        int at = indexOf(tabs, path);
        if (at >= 0) return at;
        tabs.add(new Tab<T>(path, title == null ? titleOf(path) : title));
        return tabs.size() - 1;
    }

    /**
     * 关闭第 index 个标签, 返回关闭后应激活的下标(-1 = 已无标签)。
     * 下标越界时不改动任何东西, 返回 -1。
     * Closes the tab at index and returns the index to activate afterwards, or -1 when no tab
     * remains. An out-of-range index changes nothing and returns -1.
     */
    public static <T> int closeAt(List<Tab<T>> tabs, int index) {
        if (tabs == null || index < 0 || index >= tabs.size()) return -1;
        tabs.remove(index);
        if (tabs.isEmpty()) return -1;
        // 优先右邻(原 index 位置现在就是右邻), 没有右邻取左邻(末尾)
        // Prefer the right neighbour, which now sits at the old index; without one, take the last.
        return (index < tabs.size()) ? index : tabs.size() - 1;
    }

    /**
     * 批量关闭：keep 为 null 时关全部，否则只留指定标签。
     * 返回被移走的标签供界面释放对应 View；keep 不在列表里时不改动列表。
     * Closes in bulk: a null keep closes everything, otherwise only the named tab stays.
     * Returns the removed tabs so the UI can release their views; a keep outside the list
     * leaves the list unchanged.
     */
    public static <T> List<Tab<T>> closeAllExcept(List<Tab<T>> tabs, Tab<T> keep) {
        List<Tab<T>> removed = new ArrayList<Tab<T>>();
        if (tabs == null || (keep != null && indexOfIdentity(tabs, keep) < 0)) return removed;
        for (int i = tabs.size() - 1; i >= 0; i--) {
            Tab<T> t = tabs.get(i);
            if (t == keep) continue;
            removed.add(0, t);
            tabs.remove(i);
        }
        return removed;
    }

    /**
     * 左右移动标签(长按菜单里的"左移/右移"): 返回移动后的下标; 越界返回 -1(不动)。
     * 置顶位在下标 0, 所以"左移"到 0 之后不能再越过(置顶标签本身不可移动, 由调用方判断)。
     * Moves a tab left or right (the move-left/move-right menu entries) and returns the
     * resulting index; an out-of-range move returns -1 and changes nothing. The pinned slot
     * is index 0, so a left move stops there, and the caller decides whether a pinned tab may
     * move.
     */
    public static int moveAt(List<?> tabs, int index, int delta) {
        if (tabs == null || delta == 0) return -1;
        int to = index + delta;
        if (index < 0 || index >= tabs.size() || to < 0 || to >= tabs.size()) return -1;
        java.util.Collections.swap(tabs, index, to);
        return to;
    }

    /**
     * 重排后按对象身份找回某个标签的下标(找不到返回 -1)。
     * Finds a tab's index by object identity after a reorder, or -1 when the tab is gone.
     *
     * 用途: 左移/右移/置顶都是"移动标签", 不应该改变当前选中的是哪个标签 ——
     * 旧实现把移动后的目标下标直接当成激活下标, 于是"移动一个未选中的标签, 它会变成选中"
     * 正确做法: 移动前记住激活的那个 Tab 对象, 移动后用它找回新下标。
     * Moving a tab, in either direction or to the front, must not change which tab is active.
     * Remember the active Tab object before the move and look up its new index afterwards.
     */
    public static <T> int indexOfIdentity(List<Tab<T>> tabs, Tab<T> target) {
        if (tabs == null || target == null) return -1;
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i) == target) return i;
        }
        return -1;
    }

    /**
     * 置顶: 把该标签移到最左(下标 0)并返回新的激活下标。
     * 最多只能置顶 1 个 —— 所以这里是"移动 + 调用方记住路径", 不是集合。
     * Pins a tab by moving it to the leftmost slot (index 0) and returns the new active index.
     * At most one tab stays pinned, so this is a move plus a path the caller remembers, not a
     * set.
     */
    public static <T> int moveToFront(List<Tab<T>> tabs, int index) {
        if (tabs == null || index <= 0 || index >= tabs.size()) return Math.max(0, index);
        Tab<T> t = tabs.remove(index);
        tabs.add(0, t);
        return 0;
    }

    /**
     * 标题: 取路径最后一段(路径为 null/空返回"未命名")。
     * Title taken from the last path segment; a null or empty path gives the unnamed title.
     */
    public static String titleOf(String path) {
        if (path == null || path.length() == 0) return "未命名";
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String name = (slash >= 0) ? path.substring(slash + 1) : path;
        return name.length() == 0 ? "未命名" : name;
    }

    /**
     * 按扩展名给出编辑器语言名(与 Activity 的 LANGS 取值一致); 未知/无扩展名返回"纯文本"。
     * 扩展名大小写不敏感(设备上 .JAVA 也当 Java)。
     * Editor language name for an extension, matching the Activity's LANGS values; an unknown
     * or missing extension gives plain text. The extension is case-insensitive, so .JAVA is
     * Java on device too.
     */
    public static String languageOf(String path) {
        String ext = extensionOf(path);
        if ("java".equals(ext)) return "Java";
        if ("c".equals(ext) || "h".equals(ext) || "cpp".equals(ext) || "cc".equals(ext)
                || "cxx".equals(ext) || "hpp".equals(ext) || "hh".equals(ext)) return "C/C++";
        if ("py".equals(ext)) return "Python";
        if ("js".equals(ext)) return "JavaScript";
        if ("json".equals(ext)) return "JSON";
        return "纯文本";
    }

    /**
     * 小写扩展名(不含点); 无扩展名返回 ""。
     * Lowercase extension without the dot; an empty string when there is none.
     */
    public static String extensionOf(String path) {
        if (path == null) return "";
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        int dot = path.lastIndexOf('.');
        if (dot <= slash || dot == path.length() - 1) return "";
        return path.substring(dot + 1).toLowerCase(java.util.Locale.US);
    }
}
