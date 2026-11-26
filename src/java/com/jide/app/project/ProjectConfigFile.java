package com.jide.app.project;

import com.jide.app.util.MiniJson;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ProjectConfigFile {
    public static final Object LOCK = new Object();
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private ProjectConfigFile() { }

    public static Map<String,Object> read(File file) throws IOException {
        synchronized (LOCK) {
            if (!file.exists()) return new LinkedHashMap<>();
            if (!file.isFile() || file.length() > MAX_BYTES) throw new IOException("项目配置无效或过大，原文件已保留");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) >= 0) {
                    if (output.size() + count > MAX_BYTES) throw new IOException("项目配置过大，原文件已保留");
                    output.write(buffer, 0, count);
                }
            }
            Map<String,Object> result = MiniJson.parseObject(output.toString("UTF-8"));
            if (result == null) throw new IOException("项目配置损坏，原文件已保留");
            return result;
        }
    }
    public static void update(File file, Map<String,Object> fields) throws IOException {
        synchronized (LOCK) {
            Map<String,Object> current = read(file);
            current.putAll(fields);
            byte[] bytes = MiniJson.write(current).getBytes("UTF-8");
            if (bytes.length > MAX_BYTES) throw new IOException("项目配置过大，原文件已保留");
            File parent = file.getAbsoluteFile().getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建项目配置目录");
            File temporary = File.createTempFile("jide-config-", ".tmp", parent);
            try {
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    output.write(bytes); output.flush(); output.getFD().sync();
                }
                if (!temporary.renameTo(file)) throw new IOException("无法替换项目配置，原文件已保留");
            } finally { if (temporary.exists()) temporary.delete(); }
        }
    }
}
