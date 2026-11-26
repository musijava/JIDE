package com.jide.app.project;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.jide.app.util.MiniJson;

public final class EditorSession {

    /**
     * 打开的标签（按标签栏顺序）。
     * Open tabs, in tab-strip order.
     */
    public final List<String> tabs = new ArrayList<String>();
    /**
     * 置顶标签路径（最多 1 个；null = 没有）。
     * Path of the pinned tab (at most one; null when there is none).
     */
    public String pinned;
    /**
     * 当前选中的标签路径。
     * Path of the active tab.
     */
    public String active;
    /**
     * 各文件的现场：路径 -> 状态。
     * Per-file state, path to state.
     */
    public final Map<String, FileState> files = new LinkedHashMap<String, FileState>();

    public static final class FileState {
        /**
         * 光标行列。
         * Caret line and column.
         */
        public final int line;
        public final int col;
        /**
         * 编辑器字号（px）；<= 0 表示这次没记录（用视图当前值）。
         * Editor font size in px; a value <= 0 means it was not recorded this time, so the view's
         * current size applies.
         */
        public final float fontPx;
        /**
         * 滚动位置（px）。
         * Scroll position in px.
         */
        public final int scrollX;
        public final int scrollY;
        /**
         * 已折叠块的起始行（升序；空 = 没有折叠）。
         * Start lines of the folded blocks (ascending; empty means no folds).
         */
        public final int[] folds;

        public FileState(int line, int col, float fontPx, int scrollX, int scrollY, int[] folds) {
            this.line = line;
            this.col = col;
            this.fontPx = fontPx;
            this.scrollX = scrollX;
            this.scrollY = scrollY;
            this.folds = (folds == null) ? new int[0] : folds;
        }

        /**
         * 这次是否记了字号。
         * Whether the font size was recorded this time.
         */
        public boolean hasFont() { return fontPx > 0f; }
    }

    /**
     * 记录某个文件的现场（行列任一为负则忽略 —— 那时视图还没内容）；不记折叠。
     * Record the state of one file; a negative line or column is ignored because the view has no
     * content yet. Folds are not recorded.
     */
    public void setState(String path, int line, int col, float fontPx, int scrollX, int scrollY) {
        setState(path, line, col, fontPx, scrollX, scrollY, null);
    }

    /**
     * 同上，并把已折叠块的起始行一起记下（升序去重；越界/负数由还原方按当时的块过滤）。
     * As above, and records the start lines of the folded blocks too (ascending, deduplicated;
     * out-of-range or negative values are filtered by the restoring side against the blocks present at
     * that moment).
     */
    public void setState(String path, int line, int col, float fontPx, int scrollX, int scrollY,
            int[] folds) {
        if (path == null || line < 0 || col < 0) return;
        files.put(path, new FileState(line, col, fontPx,
                Math.max(0, scrollX), Math.max(0, scrollY), saneFolds(folds)));
    }

    /**
     * 折叠行号序列：负数丢掉，升序去重（坏输入不该把还原搞乱）。
     * Sequence of fold lines: negatives are dropped, order and duplicates are normalized, so bad
     * input cannot derange restoration.
     */
    private static int[] saneFolds(int[] folds) {
        if (folds == null || folds.length == 0) return new int[0];
        java.util.TreeSet<Integer> set = new java.util.TreeSet<Integer>();
        for (int i = 0; i < folds.length; i++) {
            if (folds[i] >= 0) set.add(Integer.valueOf(folds[i]));
        }
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer v : set) out[i++] = v.intValue();
        return out;
    }

    /**
     * 取某文件的现场；没有则 null。
     * State of one file; null when there is none.
     */
    public FileState stateOf(String path) {
        return (path == null) ? null : files.get(path);
    }

    /**
     * 是否为空会话（没有任何标签）。
     * Whether the session is empty (no tabs).
     */
    public boolean isEmpty() {
        return tabs.isEmpty();
    }

    /**
     * 序列化（字段顺序固定，便于对拍）；每文件一行：[行, 列, 字号, scrollX, scrollY, [折叠行…]]。
     * Serialize with a fixed field order so two runs can be compared; one row per file:
     * [line, col, font, scrollX, scrollY, [fold lines...]].
     */
    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tabs", new ArrayList<String>(tabs));
        if (pinned != null) m.put("pinned", pinned);
        if (active != null) m.put("active", active);
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, FileState> e : files.entrySet()) {
            FileState s = e.getValue();
            List<Object> row = new ArrayList<Object>(6);
            row.add(Integer.valueOf(s.line));
            row.add(Integer.valueOf(s.col));
            row.add(Float.valueOf(s.fontPx));
            row.add(Integer.valueOf(s.scrollX));
            row.add(Integer.valueOf(s.scrollY));
            // 没有折叠就不写这一列（旧版本读到也照常）。
            // Without folds this column is omitted, and older readers still cope.
            if (s.folds.length > 0) {
                List<Object> fl = new ArrayList<Object>(s.folds.length);
                for (int i = 0; i < s.folds.length; i++) fl.add(Integer.valueOf(s.folds[i]));
                row.add(fl);
            }
            f.put(e.getKey(), row);
        }
        m.put("files", f);
        return MiniJson.write(m);
    }

    /**
     * 解析；坏输入返回空会话（不返回 null，调用方始终拿到可用对象）。
     * Parse; bad input yields an empty session instead of null, so the caller always gets a usable
     * object.
     */
    public static EditorSession parse(String json) {
        EditorSession s = new EditorSession();
        Map<String, Object> m = MiniJson.parseObject(json);
        if (m == null) return s;
        s.tabs.addAll(MiniJson.strList(m, "tabs"));
        s.pinned = MiniJson.str(m, "pinned", null);
        s.active = MiniJson.str(m, "active", null);
        Map<String, Object> f = MiniJson.obj(m, "files");
        if (f != null) {
            for (Map.Entry<String, Object> e : f.entrySet()) {
                Object v = e.getValue();
                if (!(v instanceof List)) continue;
                List<?> l = (List<?>) v;
                // 行列是必须的；字号/滚动可缺。
                // Line and column are required; font and scroll may be missing.
                if (l.size() < 2) continue;
                int line = toInt(l.get(0)), col = toInt(l.get(1));
                if (line < 0 || col < 0) continue;
                float font = (l.size() > 2) ? toFloat(l.get(2)) : 0f;
                int sx = (l.size() > 3) ? toInt(l.get(3)) : 0;
                int sy = (l.size() > 4) ? toInt(l.get(4)) : 0;
                s.setState(e.getKey(), line, col, font, sx, sy,
                        (l.size() > 5) ? toIntArray(l.get(5)) : null);
            }
        }
        // 置顶/选中必须是打开着的标签，否则丢掉（容错：上次的文件可能已被删）。
        // The pinned and active paths must be open tabs and are dropped otherwise, since the file from
        // last time may have been deleted.
        if (s.pinned != null && !s.tabs.contains(s.pinned)) s.pinned = null;
        if (s.active != null && !s.tabs.contains(s.active)) s.active = null;
        return s;
    }

    /**
     * 折叠行序列：只接受数字（坏元素丢掉）。
     * Fold line sequence: only numbers are accepted, and bad elements are dropped.
     */
    private static int[] toIntArray(Object o) {
        if (!(o instanceof List)) return null;
        List<?> l = (List<?>) o;
        int[] tmp = new int[l.size()];
        int n = 0;
        for (int i = 0; i < l.size(); i++) {
            int v = toInt(l.get(i));
            if (v >= 0) tmp[n++] = v;
        }
        int[] out = new int[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    private static int toInt(Object o) {
        if (o instanceof Double) return (int) Math.round(((Double) o).doubleValue());
        if (o instanceof String) {
            try { return Integer.parseInt(((String) o).trim()); } catch (Throwable ignore) { }
        }
        return -1;
    }

    /**
     * 字号：只接受正数（0/坏值 -> 0 = 这次没记录）。
     * Font size: only positive values are accepted; 0 or a bad value becomes 0, meaning it was not
     * recorded this time.
     */
    private static float toFloat(Object o) {
        double d = -1;
        if (o instanceof Double) d = ((Double) o).doubleValue();
        else if (o instanceof String) {
            try { d = Double.parseDouble(((String) o).trim()); } catch (Throwable ignore) { }
        }
        return (d > 0) ? (float) d : 0f;
    }
}
