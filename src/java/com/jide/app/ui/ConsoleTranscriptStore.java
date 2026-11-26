package com.jide.app.ui;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.Reader;
import java.io.Writer;

final class ConsoleTranscriptStore {
    static final int INLINE_CHARS = 32768;
    private ConsoleTranscriptStore() { }

    static String save(File directory, String text) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create console state directory");
        File file = File.createTempFile("console-", ".txt", directory);
        boolean saved = false;
        try {
            try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), "UTF-8")) {
                writer.write(text);
            }
            saved = true;
            return file.getName();
        } finally {
            if (!saved) file.delete();
        }
    }

    static String load(File directory, String name) throws IOException {
        File file = resolve(directory, name);
        StringBuilder result = new StringBuilder();
        char[] buffer = new char[8192];
        try (Reader reader = new InputStreamReader(new FileInputStream(file), "UTF-8")) {
            int count;
            while ((count = reader.read(buffer)) != -1) result.append(buffer, 0, count);
        }
        return result.toString();
    }

    static void delete(File directory, String name) {
        if (name == null) return;
        try { resolve(directory, name).delete(); } catch (IOException ignored) { }
    }

    private static File resolve(File directory, String name) throws IOException {
        if (name == null || !name.startsWith("console-") || !name.endsWith(".txt")
                || !new File(name).getName().equals(name)) throw new IOException("Invalid console snapshot");
        File file = new File(directory, name);
        if (!file.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()))
            throw new IOException("Invalid console snapshot location");
        return file;
    }
}
