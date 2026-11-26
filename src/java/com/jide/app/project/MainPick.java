package com.jide.app.project;

import java.util.List;

public final class MainPick {

    /**
     * 没有 main 入口。
     * No main entry point.
     */
    public static final String NONE = "";
    /**
     * 需要弹窗问用户(与 {@link #NONE} 区分开: 空串是"没有", null 是"要问")。
     * Asks the user through a dialog (distinct from {@link #NONE}: an empty string means
     * "no entry", null means "ask").
     */
    public static final String ASK = null;

    private MainPick() { }

    /**
     * @param mains 源码里扫到的入口类(全限定名) / Entry classes found in source, fully qualified
     * @return 可直接用的类名; {@link #ASK}(null)表示必须弹窗; {@link #NONE}(空串)表示没有入口 / Class name; ASK asks, NONE means none
     */
    public static String resolve(List<String> mains) {
        if (mains == null || mains.isEmpty()) return NONE;
        if (mains.size() == 1) return mains.get(0);
        return ASK;                     // 多个入口: 每次都问 / Several entry points: ask each time
    }

    /**
     * 运行优先当前文件的已核实入口；没有当前入口时由用户选择，即使只剩一项。
     * Running prefers the verified entry point of the current file; without one the user
     * chooses, even when only one entry remains.
     */
    public static String resolveForRun(List<String> mains, String preferred) {
        if (mains == null || mains.isEmpty()) return NONE;
        if (preferred != null && preferred.length() > 0 && mains.contains(preferred)) return preferred;
        return ASK;
    }
}
