package com.jide.app.project;

public final class FileTreeOrder {

    /**
     * 文件树排序偏好(int); 未设置时沿用名称排序。
     * File tree sort preference as an int; when unset, name ordering applies.
     */
    public static final String PREF_SORT_MODE = "set_file_tree_sort";
    public static final int SORT_NAME = 0;
    public static final int SORT_UPDATED = 1;

    /**
     * 展开的目录前缀(纯文本三角, 不依赖 Android)
     * Expanded-directory prefix: a plain-text triangle, independent of Android.
     */
    public static final String EXPANDED_MARK = "▾ ";
    /**
     * 折叠的目录前缀
     * Collapsed-directory prefix.
     */
    public static final String COLLAPSED_MARK = "▸ ";
    /**
     * 文件的缩进占位(与目录箭头同宽, 列对齐)
     * Indent placeholder for a file, as wide as the directory arrow so the columns align.
     */
    public static final String FILE_MARK = "   ";

    private FileTreeOrder() { }

    /**
     * 未知或旧偏好安全回到名称排序。
     * An unknown or older preference falls back to name ordering.
     */
    public static int normalizeSortMode(int mode) {
        return mode == SORT_UPDATED ? SORT_UPDATED : SORT_NAME;
    }

    /**
     * 目录在前; 同类按名字忽略大小写比较, 完全相同再按原串(稳定且确定)
     * Directories first; within a group names compare case-insensitively, and identical names
     * compare by raw string, which is stable and deterministic.
     */
    public static int compare(boolean dirA, String nameA, boolean dirB, String nameB) {
        return compare(SORT_NAME, dirA, nameA, 0, dirB, nameB, 0);
    }

    /**
     * 目录始终在前; 更新时间模式同类按最新优先, 时间相同再用原有名称规则。
     * 调用方在一次目录列举开始时快照时间, 避免比较期间文件更新破坏排序顺序。
     * Directories always come first; in modified-time mode a group orders newest first and
     * equal times fall back to the name rule.
     * The caller snapshots the time when a directory listing starts, so a file updated during
     * the comparison cannot break the sort order.
     */
    public static int compare(int mode, boolean dirA, String nameA, long updatedA,
            boolean dirB, String nameB, long updatedB) {
        if (dirA != dirB) return dirA ? -1 : 1;
        if (normalizeSortMode(mode) == SORT_UPDATED) {
            int updated = Long.compare(updatedB, updatedA);
            if (updated != 0) return updated;
        }
        String a = (nameA == null) ? "" : nameA;
        String b = (nameB == null) ? "" : nameB;
        int c = a.compareToIgnoreCase(b);
        if (c != 0) return c;
        return a.compareTo(b);
    }

    /**
     * 行标签: 目录带 ▾/▸, 文件前面留同宽占位。
     * 没有子项的目录不显示展开标记: 点了也没东西可展开, 显示箭头会误导。
     * Row label: a directory carries ▾ or ▸ and a file is preceded by an equally wide placeholder.
     * A directory without children shows no expand marker, since there is nothing to expand and
     * an arrow would mislead.
     */
    public static String rowLabel(boolean dir, boolean expanded, boolean hasChildren, String name) {
        StringBuilder sb = new StringBuilder();
        if (dir && hasChildren) sb.append(expanded ? EXPANDED_MARK : COLLAPSED_MARK);
        else sb.append(FILE_MARK);
        sb.append(name == null ? "" : name);
        return sb.toString();
    }

    /**
     * 行缩进(dp 由调用方给基准): 每层多缩进一级, 层级为负按 0 处理
     * Row indent in dp, whose base the caller supplies: each level adds one step and a negative
     * level counts as 0.
     */
    public static int indentPx(int depth, int perLevelPx) {
        int d = depth < 0 ? 0 : depth;
        return d * perLevelPx;
    }
}
