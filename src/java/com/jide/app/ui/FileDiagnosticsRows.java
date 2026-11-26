package com.jide.app.ui;

import java.util.List;

public final class FileDiagnosticsRows {
    private final String[] keys;
    private final boolean[] last;

    public FileDiagnosticsRows(List<Object> rows) {
        keys = new String[rows.size()];
        last = new boolean[rows.size()];
        String key = null;
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i);
            if (row instanceof ProjectDiagnosticsModel.Section)
                key = ((ProjectDiagnosticsModel.Section) row).key;
            keys[i] = key;
            last[i] = i + 1 == rows.size()
                    || rows.get(i + 1) instanceof ProjectDiagnosticsModel.Section;
        }
    }

    public String keyAt(int position) { return keys[position]; }
    public boolean lastInFile(int position) { return last[position]; }
    public int size() { return keys.length; }

    /**
     * 位移只取决于屏幕上可见的像素，与整份文件的行数无关。
     * Movement depends only on pixels visible on screen, never the full file's row count.
     */
    public static float followingOffset(float visibleHeight, float progress, boolean expanding) {
        float p = Math.max(0f, Math.min(1f, progress));
        return Math.max(0f, visibleHeight) * (1f - p) * (expanding ? -1f : 1f);
    }

    public static float closedFraction(float progress, boolean expanding) {
        float p = Math.max(0f, Math.min(1f, progress));
        return expanding ? 1f - p : p;
    }
}
