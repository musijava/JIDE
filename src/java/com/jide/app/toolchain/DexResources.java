package com.jide.app.toolchain;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class DexResources {
    private DexResources() { }

    /**
     * 纯资源依赖可以传 null 的 dex。source 可以是 JAR, 也可以是项目产物。
     * A null dex is valid for resource-only dependencies. Source may be a JAR or project output.
     */
    public static void pack(File source, File dex, File output) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(output))) {
            if (dex != null) {
                out.putNextEntry(new ZipEntry("classes.dex"));
                try (InputStream in = new FileInputStream(dex)) { copy(in, out); }
                out.closeEntry();
            }
            if (source.isDirectory()) directory(source, source, out);
            else try (ZipFile jar = new ZipFile(source)) {
                java.util.Enumeration<? extends ZipEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (excluded(entry.getName())) continue;
                    out.putNextEntry(new ZipEntry(entry.getName()));
                    if (!entry.isDirectory()) try (InputStream in = jar.getInputStream(entry)) { copy(in, out); }
                    out.closeEntry();
                }
            }
        }
    }

    private static void directory(File root, File directory, ZipOutputStream out) throws IOException {
        if (Files.isSymbolicLink(directory.toPath())) throw new IOException("项目产物不支持符号链接: " + directory);
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("无法读取项目产物: " + directory);
        Arrays.sort(files);
        for (File file : files) {
            if (Files.isSymbolicLink(file.toPath())) throw new IOException("项目产物不支持符号链接: " + file);
            String name = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
            if (excluded(name)) continue;
            if (file.isDirectory()) {
                out.putNextEntry(new ZipEntry(name + "/")); out.closeEntry();
                directory(root, file, out);
            } else if (file.isFile()) {
                out.putNextEntry(new ZipEntry(name));
                try (InputStream in = new FileInputStream(file)) { copy(in, out); }
                out.closeEntry();
            }
        }
    }

    private static boolean excluded(String name) {
        String upper = name.toUpperCase(Locale.US);
        return name.endsWith(".class") || name.endsWith(".dex") || name.startsWith("META-INF/versions/")
                || (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA")
                    || upper.endsWith(".DSA") || upper.endsWith(".EC")));
    }
    private static void copy(InputStream in, ZipOutputStream out) throws IOException {
        byte[] buffer = new byte[16384];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }
}
