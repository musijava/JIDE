package com.jide.app.toolchain;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public final class ToolchainJars {

    /**
     * java.* 的类定义（编译期类路径）。
     * Class definitions of java.* (compile-time classpath).
     */
    public static String core(Context ctx) {
        int level = com.jide.app.lang.ecj.EcjOptions.projectJdk();
        String stem = level == 21 ? "java-core" : "java-api-" + level;
        return ensure(ctx, stem, stem + ".jar");
    }

    /**
     * 编译期桩（LambdaMetafactory 等）。
     * Compile-time stubs (LambdaMetafactory and others).
     */
    public static String stubs(Context ctx) {
        return ensure(ctx, "java-stubs", "java-stubs.jar");
    }

    /**
     * 解包（需要时）并返回绝对路径；失败返回 null（调用方按“缺 jar”处理，不静默当成功）。
     * Extract it when needed and return the absolute path; null on failure, which callers treat
     * as a missing jar instead of a silent success.
     *
     * @param stem 资产与文件名的公共前缀（`java-core` / `java-stubs`） / Common asset/file-name prefix (`java-core`/`java-stubs`).
     */
    private static String ensure(Context ctx, String stem, String asset) {
        try {
            String stamp = readStamp(ctx, stem);
            File target = new File(ctx.getFilesDir(), stem + "-" + stamp + ".jar");
            if (!target.exists() || !zipReadable(target)) {
                InputStream is = ctx.getAssets().open(asset);
                FileOutputStream fos = new FileOutputStream(target);
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                fos.close();
                is.close();
                // 解包成功后才清旧文件。
                // Clear stale files only after a successful extract.
                removeStale(ctx, stem, target);
            }
            return target.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 资产的指纹（build.py 随资产一起写出的 `*.stamp`）；读不到就用 "0"（仍能工作，只是不换名）。
     * Fingerprint of the asset (the `*.stamp` build.py writes next to it).
     * "0" when unreadable, which still works but keeps the same file name.
     */
    private static String readStamp(Context ctx, String stem) {
        try {
            InputStream is = ctx.getAssets().open(stem + ".stamp");
            byte[] buf = new byte[64];
            int n = is.read(buf);
            is.close();
            if (n <= 0) return "0";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                char c = (char) (buf[i] & 0xFF);
                if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                    sb.append(c);
                }
            }
            return (sb.length() == 0) ? "0" : sb.toString();
        } catch (Throwable t) {
            return "0";
        }
    }

    /**
     * 清掉同一族的旧文件（含早期固定名的那个）。
     * Remove stale files of the same family, including the earlier fixed-name one.
     */
    private static void removeStale(Context ctx, String stem, File keep) {
        File[] fs = ctx.getFilesDir().listFiles();
        if (fs == null) return;
        for (int i = 0; i < fs.length; i++) {
            String n = fs[i].getName();
            if (!n.endsWith(".jar")) continue;
            if (!n.startsWith(stem)) continue;
            if (fs[i].equals(keep)) continue;
            fs[i].delete();
        }
    }

    private static boolean zipReadable(File f) {
        try {
            java.util.zip.ZipFile z = new java.util.zip.ZipFile(f);
            boolean ok = z.size() > 0;
            z.close();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private ToolchainJars() { }
}
