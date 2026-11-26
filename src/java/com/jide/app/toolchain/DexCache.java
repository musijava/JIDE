package com.jide.app.toolchain;

import android.content.Context;

import java.io.File;
import java.security.MessageDigest;

public final class DexCache {
    // 解压/脱糖流程变化后不得复用旧流程产出的 dex。
    // Extraction/desugaring changes must not reuse dex produced by an older pipeline.
    private static final String CACHE_FORMAT = "d8-8.3.37-resources-jdbc-codesource-v7";

    public static final class Result {
        public final File dex;
        public final String log;
        public final boolean cached;
        Result(File dex, String log, boolean cached) {
            this.dex = dex;
            this.log = log;
            this.cached = cached;
        }
    }

    public static Result dexFor(Context ctx, File jar, File workDir) {
        return dexFor(ctx, jar, workDir, new File(workDir, "dexcache"));
    }

    public static Result dexFor(Context ctx, File jar, File workDir, File cacheDir) {
        if (jar == null || !jar.isFile()) {
            return new Result(null, "依赖不存在: " + jar + "\n", false);
        }
        String fp;
        try {
            fp = fingerprint(jar);
        } catch (Throwable t) {
            return new Result(null, "读依赖失败 " + jar.getName() + ": " + t + "\n", false);
        }
        File dir = cacheDir;
        if (!dir.exists() && !dir.mkdirs()) {
            return new Result(null, "无法创建 dex 缓存目录 " + dir + "\n", false);
        }
        String base = jar.getName();
        File target = new File(dir, base + "-" + fp + ".jar");
        if (target.isFile() && target.length() > 0) {
            return new Result(target, "依赖 " + base + ": 命中 dex 缓存\n", true);
        }
        File tmp = new File(dir, base + "-" + fp + ".dex.tmp");
        File packed = new File(dir, base + "-" + fp + ".jar.tmp");
        if (tmp.exists()) tmp.delete();
        // 解压是一次性的缓存工作, 产物可随意丢弃。绝不清空项目的运行目录,
        // 那里可能有程序或用户放置、需要在多次运行之间保留的数据。
        // Extraction is disposable cache work. Never clear the project's run directory,
        // where the program or user may have placed data to keep between runs.
        File inDir = new File(dir, "work/dexin/" + base);
        try {
            int n = JarClasses.extract(jar, inDir);
            JavaToolchain.Step s = n == 0 ? new JavaToolchain.Step(true, "") : JavaToolchain.dex(inDir, tmp);
            StringBuilder log = new StringBuilder();
            log.append("依赖 ").append(base).append(": ").append(n).append(" 个 class -> ")
               .append(n == 0 ? "保留资源类路径" : s.ok ? "转 dex 成功" : "转 dex 失败").append('\n');
            if (!s.ok) log.append(s.log);
            if (!s.ok || n > 0 && (!tmp.isFile() || tmp.length() == 0)) {
                return new Result(null, log.toString(), false);
            }
            DexResources.pack(jar, n == 0 ? null : tmp, packed);
            if (target.exists()) target.delete();
            if (!packed.renameTo(target)) {
                log.append("缓存改名失败: ").append(packed).append('\n');
                return new Result(null, log.toString(), false);
            }
            removeStale(dir, base, target);
            return new Result(target, log.toString(), false);
        } catch (Throwable t) {
            return new Result(null, "依赖 " + base + " 转 dex 异常: " + t + "\n", false);
        } finally {
            tmp.delete();
            packed.delete();
            deleteTree(inDir);
        }
    }

    /**
     * jar 的指纹: md5(前 12 位) + 大小 + 转换版本。
     * Fingerprint of a jar: md5 (first 12 hex chars) + size + transform version.
     */
    private static String fingerprint(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(d[i] & 0xF, 16));
        }
        return sb.append('-').append(f.length()).append('-').append(CACHE_FORMAT).toString();
    }

    /** 同名依赖的旧指纹缓存清掉 / Clears old-fingerprint caches of dependencies with the same name. */
    private static void removeStale(File dir, String base, File keep) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (int i = 0; i < fs.length; i++) {
            String n = fs[i].getName();
            if (!n.startsWith(base + "-")) continue;
            if (fs[i].equals(keep)) continue;
            fs[i].delete();
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] fs = f.listFiles();
        if (fs != null) for (int i = 0; i < fs.length; i++) deleteTree(fs[i]);
        f.delete();
    }

    private DexCache() { }
}
