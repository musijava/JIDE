package com.jide.app.project;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class OpenedFileRefresh {
    private OpenedFileRefresh() { }

    public static final class Snapshot {
        public final String fingerprint;
        /**
         * 编辑器在输入时规整 CRLF；指纹仍覆盖原始字节。
         * The editor normalizes CRLF on input; fingerprint still covers the original bytes.
         */
        public final String text;

        private Snapshot(byte[] bytes) {
            fingerprint = fingerprint(bytes);
            text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
        }

        public boolean sameContent(Snapshot other) {
            return other != null && fingerprint.equals(other.fingerprint);
        }
    }

    /**
     * 保存成功时确切知道写入了哪些字节，无需再去采样后续的写入者。
     * A successful save knows exactly which bytes it wrote, without sampling a later writer.
     */
    public static Snapshot written(String text) {
        return bytes((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
    }

    public static Snapshot bytes(byte[] bytes) {
        if (bytes == null) throw new IllegalArgumentException("bytes");
        return new Snapshot(bytes);
    }

    /**
     * 即使长度与修改时间未变也读全部字节。读取失败从不推进基线。
     * Read every byte even if length and mtime are unchanged. Failures never advance a baseline.
     */
    public static Snapshot read(File file) throws IOException {
        if (file == null) throw new IOException("Missing file");
        for (int attempt = 0; attempt < 3; attempt++) {
            checkInterrupted();
            if (!file.isFile()) throw new IOException("File is missing or is not a regular file: " + file);
            long length = file.length(), modified = file.lastModified();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            FileInputStream input = new FileInputStream(file);
            try {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkInterrupted();
                    output.write(buffer, 0, count);
                }
            } finally {
                input.close();
            }
            checkInterrupted();
            if (file.isFile() && file.length() == length && file.lastModified() == modified
                    && output.size() == length) return bytes(output.toByteArray());
        }
        throw new IOException("File changed while being read: " + file);
    }

    public interface CopyPermissions {
        void copy(File source, File staged) throws IOException;
    }

    /**
     * 只替换用户同意覆盖的那部分磁盘内容。
     * Replace only the disk content the user approved overwriting.
     */
    public static boolean writeIfUnchanged(File file, String text, Snapshot expected,
                                           CopyPermissions permissions) throws IOException {
        File target = file.getCanonicalFile();
        if (!target.isFile()) return false;
        if (!target.canWrite()) throw new IOException("File is not writable: " + file);
        File staged = File.createTempFile(".jide-save-", ".tmp", target.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(staged)) {
                output.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!target.equals(file.getCanonicalFile()) || !target.isFile()) return false;
            permissions.copy(target, staged);
            if (!target.equals(file.getCanonicalFile()) || !target.isFile()
                    || !expected.sameContent(read(target))) return false;
            if (!staged.renameTo(target)) throw new IOException("Could not replace file: " + file);
            return true;
        } finally {
            staged.delete();
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
    }

    private static String fingerprint(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                int unsigned = value & 255;
                out.append(Character.forDigit(unsigned >>> 4, 16));
                out.append(Character.forDigit(unsigned & 15, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static final class State {
        private String path;
        private String baseline;
        private boolean missing;
        private String failure;
        private long revision;

        public State(String path, Snapshot baseline) {
            this.path = path;
            this.baseline = baseline == null ? null : baseline.fingerprint;
        }

        public static State restored(String path, String diskFingerprint) {
            State state = new State(path, null);
            state.baseline = diskFingerprint;
            return state;
        }

        public String diskFingerprint() { return baseline; }

        public void edited() { revision++; }

        public void moved(String path) {
            this.path = path;
            revision++;
        }

        public void saved(String path, Snapshot baseline) {
            this.path = path;
            this.baseline = baseline == null ? null : baseline.fingerprint;
            missing = false;
            failure = null;
            revision++;
        }

        public Request request() { return new Request(this, path, baseline, missing, failure, revision); }

        public boolean current(Request request, String currentPath) {
            return request != null && request.state == this && request.revision == revision
                    && request.baseline == baseline && path != null && path.equals(currentPath)
                    && path.equals(request.path);
        }

        /**
         * 记录本次请求读到的磁盘版本。
         * Record the disk version read for this request.
         */
        public boolean acknowledge(Request request, String currentPath, Snapshot disk) {
            if (!current(request, currentPath) || disk == null) return false;
            baseline = disk.fingerprint;
            missing = false;
            failure = null;
            revision++;
            return true;
        }

        /**
         * 保留已删除文件只记录其缺失，保存前不会把它重建出来。
         * Keeping a deleted file acknowledges absence without recreating it before a save.
         */
        public boolean acknowledgeMissing(Request request, String currentPath) {
            if (!current(request, currentPath)) return false;
            baseline = null;
            missing = true;
            failure = null;
            revision++;
            return true;
        }

        public boolean acknowledgeFailure(Request request, String currentPath, String message) {
            if (!current(request, currentPath) || message == null) return false;
            failure = message;
            revision++;
            return true;
        }
    }

    public static final class Request {
        public final State state;
        public final String path;
        private final String baseline;
        private final boolean missing;
        private final String failure;
        private final long revision;

        private Request(State state, String path, String baseline, boolean missing, String failure,
                        long revision) {
            this.state = state;
            this.path = path;
            this.baseline = baseline;
            this.missing = missing;
            this.failure = failure;
            this.revision = revision;
        }

        public boolean changed(Snapshot disk) {
            return disk != null && !disk.fingerprint.equals(baseline);
        }

        public boolean missingAcknowledged() { return missing; }

        public boolean failureAcknowledged(String message) {
            return failure != null && failure.equals(message);
        }
    }
}
