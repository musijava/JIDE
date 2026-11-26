package com.jide.app.toolchain;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class JarClasses {

    /**
     * 解出 jar 里可用的 class 到 outDir(保持包结构); 返回解出的类数。
     * Extract usable classes from the jar into outDir, keeping packages; returns the count.
     */
    public static int extract(File jar, File outDir) throws java.io.IOException {
        int n = 0;
        ZipFile z = new ZipFile(jar);
        try {
            java.util.Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory() || !name.endsWith(".class")) continue;
                if (!usable(name)) continue;
                File f = new File(outDir, name);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new java.io.IOException("无法创建目录 " + parent);
                }
                InputStream in = z.getInputStream(e);
                try {
                    FileOutputStream o = new FileOutputStream(f);
                    try {
                        if ("com/zaxxer/hikari/pool/PoolBase.class".equals(name)) {
                            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[16384];
                            int r;
                            while ((r = in.read(buf)) > 0) bytes.write(buf, 0, r);
                            o.write(HikariJdbcCompat.adapt(name, bytes.toByteArray()));
                        } else {
                            byte[] buf = new byte[16384];
                            int r;
                            while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
                        }
                    } finally {
                        o.close();
                    }
                } finally {
                    in.close();
                }
                n++;
            }
        } finally {
            z.close();
        }
        return n;
    }

    /**
     * 该条目是否可以用来 dex(过滤规则见类注释)。
     * Whether this entry can be dexed (see the class comment for the filter rules).
     */
    public static boolean usable(String entryName) {
        if (entryName == null || !entryName.endsWith(".class")) return false;
        if (entryName.startsWith("META-INF/versions/")) return false;
        if (entryName.equals("module-info.class") || entryName.endsWith("/module-info.class")) {
            return false;
        }
        String up = entryName.toUpperCase(Locale.US);
        return !up.endsWith(".SF") && !up.endsWith(".RSA") && !up.endsWith(".DSA")
                && !up.endsWith(".EC");
    }

    private JarClasses() { }
}
