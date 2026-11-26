package com.jide.app.project;

import java.io.File;
import java.util.List;

public final class LibFingerprint {

    private LibFingerprint() { }

    /**
     * 一组 jar 路径的指纹(顺序固定: 先按路径排序, 避免目录列举顺序影响结果)。
     * 空列表/空数组 -> ""(没有依赖也是一种确定状态)。
     * Fingerprint of a set of jar paths (fixed order: paths are sorted first, so directory
     * listing order cannot affect the result).
     * An empty list/array yields "" (no dependencies is also a definite state).
     */
    public static String of(List<String> jarPaths) {
        if (jarPaths == null || jarPaths.isEmpty()) return "";
        java.util.List<String> sorted = new java.util.ArrayList<String>(jarPaths);
        java.util.Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            String p = sorted.get(i);
            File f = new File(p);
            sb.append(p).append('|').append(f.lastModified()).append('|').append(f.length()).append('\n');
        }
        return sb.toString();
    }

    /**
     * 是否需要重载类路径。
     * 首次(null)视为需要 —— 但调用方在打开项目/应用配置那条路上会先把指纹落下来, 所以正常启动不会白跑一次。
     * Whether the classpath needs reloading.
     * A null previous value counts as changed — but the caller records the fingerprint on the
     * open-project/apply-config path, so a normal start does not run it for nothing.
     */
    public static boolean changed(String previous, String current) {
        if (previous == null) return true;
        return !previous.equals(current == null ? "" : current);
    }

    /**
     * 指纹里的条目数(= 参与类路径的 jar 个数); 供日志/断言用
     * Entry count in the fingerprint (= number of classpath jars); for logs and assertions.
     */
    public static int count(String fingerprint) {
        if (fingerprint == null || fingerprint.length() == 0) return 0;
        int n = 0;
        for (int i = 0; i < fingerprint.length(); i++) {
            if (fingerprint.charAt(i) == '\n') n++;
        }
        return n;
    }
}
