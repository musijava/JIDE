package com.jide.app.diagnostics;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

public final class CrashReports {
    public static final int MAX_REPORT_BYTES = 128 * 1024;
    private static final int MAX_HISTORY_BYTES = 512 * 1024;
    private static final String PENDING = "pending-crash.txt";
    private static final String PROCESSES = "crash-processes";
    private static final String TRUNCATED = "\n[report truncated]\n";

    private CrashReports() {}

    public static String format(Thread thread, Throwable failure, int pid) {
        BoundedWriter buffer = new BoundedWriter(MAX_REPORT_BYTES);
        PrintWriter out = new PrintWriter(buffer);
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        date.setTimeZone(TimeZone.getTimeZone("UTC"));
        out.println("JIDE uncaught exception");
        out.println("Time: " + date.format(new Date()));
        out.println("PID: " + pid);
        out.println("Thread: " + thread.getName() + " (id=" + thread.getId()
                + ", state=" + thread.getState() + ", daemon=" + thread.isDaemon() + ")");
        out.println();
        failure.printStackTrace(out);
        if (needsThreadSnapshot(thread, failure)) writeThreadSnapshot(out, thread);
        out.flush();
        return limitUtf8(buffer.toString(), buffer.truncated);
    }

    /**
     * 保留第一份待处理报告；其后的故障只保留在有界历史中。
     * Retains the first pending report; later faults are retained only in bounded history.
     */
    public static void save(File directory, String report) throws IOException {
        ensureDirectory(directory);
        byte[] bytes = limitUtf8(report, false).getBytes(StandardCharsets.UTF_8);
        try (LockedDirectory locked = lock(directory)) {
            File pending = new File(directory, PENDING);
            rejectSymlink(pending);
            if (!pending.exists()) atomicWrite(directory, pending, bytes);
            File history = new File(directory, "crash.txt");
            rejectSymlink(history);
            byte[] previous = readTail(history, MAX_HISTORY_BYTES);
            byte[] separator = "\n\n".getBytes(StandardCharsets.UTF_8);
            byte[] combined = new byte[previous.length + separator.length + bytes.length];
            System.arraycopy(previous, 0, combined, 0, previous.length);
            System.arraycopy(separator, 0, combined, previous.length, separator.length);
            System.arraycopy(bytes, 0, combined, previous.length + separator.length, bytes.length);
            int start = Math.max(0, combined.length - MAX_HISTORY_BYTES);
            while (start < combined.length && (combined[start] & 0xc0) == 0x80) start++;
            atomicWrite(directory, history, Arrays.copyOfRange(combined, start, combined.length));
        }
    }

    /**
     * 下次正常启动时读取一份完整报告，包括 runner 进程的报告。
     * Reads one complete report, including a runner-process report, on the next healthy launch.
     */
    public static String readPending(File filesDirectory) {
        try {
            for (File pending : pendingFiles(filesDirectory)) {
                String report = readReport(pending);
                if (report != null) return report;
            }
        } catch (IOException | RuntimeException ignored) {
            // 上报过程绝不应阻止应用正常启动。
            // Reporting must never prevent the normal application from starting.
        }
        return null;
    }

    /**
     * 延迟的关闭回调不得确认期间到达的另一份报告。
     * A delayed close callback must not acknowledge another report that arrived meanwhile.
     */
    public static void acknowledge(File filesDirectory, String expected) {
        if (expected == null) return;
        try {
            for (File pending : pendingFiles(filesDirectory)) {
                try (LockedDirectory locked = lock(pending.getParentFile())) {
                    String report = readReport(pending);
                    if (expected.equals(report)) {
                        pending.delete();
                        return;
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 文件被占用或不可用时会保留到下次启动。
            // A busy or unavailable file is kept for a later launch.
        }
    }

    /**
     * 只读取本次运行中本进程的崩溃报告，不确认任何待处理报告。
     * Reads only this process's crash during one run, without acknowledging any pending report.
     */
    public static String readProcessReport(File filesDirectory, String processName, String packageName,
            int pid, long startedAt, long endedAt) {
        if (filesDirectory == null || startedAt <= 0 || endedAt < startedAt) return null;
        try {
            File directory = processDirectory(filesDirectory, processName, packageName);
            if (!isDirectory(filesDirectory) || !isDirectory(new File(filesDirectory, PROCESSES))
                    || !isDirectory(directory)) return null;
            String history = new String(readTail(new File(directory, "crash.txt"), MAX_HISTORY_BYTES),
                    StandardCharsets.UTF_8);
            String report = matchingProcessReport(history, processName, pid, startedAt, endedAt);
            if (report != null) return report;
            return matchingProcessReport(readReport(new File(directory, PENDING)),
                    processName, pid, startedAt, endedAt);
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    private static String matchingProcessReport(String text, String processName, int pid,
            long startedAt, long endedAt) {
        if (text == null) return null;
        String marker = "Process: " + processName + "\nJIDE uncaught exception\nTime: ";
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        date.setTimeZone(TimeZone.getTimeZone("UTC"));
        date.setLenient(false);
        int end = text.length(), from;
        while ((from = text.lastIndexOf(marker, end - 1)) >= 0) {
            int time = from + marker.length(), lineEnd = text.indexOf('\n', time);
            if (lineEnd >= 0 && lineEnd < end && (from == 0 || text.charAt(from - 1) == '\n')) {
                java.text.ParsePosition position = new java.text.ParsePosition(time);
                Date parsed = date.parse(text, position);
                String pidLine = "\nPID: " + pid + "\n";
                if (parsed != null && position.getIndex() == lineEnd && parsed.getTime() >= startedAt
                        && parsed.getTime() <= endedAt && (pid <= 0 || text.startsWith(pidLine, lineEnd))) {
                    return text.substring(from, end).trim();
                }
            }
            end = from;
            if (end == 0) break;
        }
        return null;
    }

    static File processDirectory(File filesDirectory, String processName, String packageName) {
        if (processName.equals(packageName)) return filesDirectory;
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < processName.length() && safe.length() < 96; i++) {
            char c = processName.charAt(i);
            safe.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ? c : '_');
        }
        safe.append('-').append(Integer.toHexString(processName.hashCode()));
        return new File(new File(filesDirectory, PROCESSES), safe.toString());
    }

    private static List<File> pendingFiles(File filesDirectory) throws IOException {
        List<File> result = new ArrayList<>();
        if (!isDirectory(filesDirectory)) return result;
        addPending(result, filesDirectory);
        File processRoot = new File(filesDirectory, PROCESSES);
        if (isDirectory(processRoot)) {
            File[] children = processRoot.listFiles();
            if (children != null) {
                for (File child : children) if (isDirectory(child)) addPending(result, child);
            }
        }
        Collections.sort(result, new Comparator<File>() {
            @Override public int compare(File left, File right) {
                int byTime = Long.compare(left.lastModified(), right.lastModified());
                return byTime != 0 ? byTime : left.getAbsolutePath().compareTo(right.getAbsolutePath());
            }
        });
        return result;
    }

    private static void addPending(List<File> result, File directory) throws IOException {
        File pending = new File(directory, PENDING);
        if (isRegularFile(pending)) result.add(pending);
    }

    private static String readReport(File file) throws IOException {
        if (!isRegularFile(file)
                || file.length() <= 0 || file.length() > MAX_REPORT_BYTES) return null;
        try (FileInputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer, 0,
                    Math.min(buffer.length, MAX_REPORT_BYTES + 1 - output.size()))) > 0) {
                output.write(buffer, 0, count);
                if (output.size() > MAX_REPORT_BYTES) return null;
            }
            if (output.size() == 0) return null;
            byte[] bytes = output.toByteArray();
            String text = new String(bytes, StandardCharsets.UTF_8);
            return Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8)) ? text : null;
        }
    }

    private static byte[] readTail(File file, int limit) throws IOException {
        if (!file.exists()) return new byte[0];
        if (!isRegularFile(file)) throw new IOException("Invalid crash history");
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long length = input.length();
            int size = (int) Math.min(limit, length);
            input.seek(length - size);
            byte[] bytes = new byte[size];
            input.readFully(bytes);
            int start = 0;
            while (start < bytes.length && (bytes[start] & 0xc0) == 0x80) start++;
            return Arrays.copyOfRange(bytes, start, bytes.length);
        }
    }

    private static void ensureDirectory(File directory) throws IOException {
        rejectSymlink(directory);
        if (!directory.exists() && !directory.mkdirs()) throw new IOException("Cannot create crash directory");
        if (!isDirectory(directory)) throw new IOException("Invalid crash directory");
    }

    private static boolean isDirectory(File directory) throws IOException {
        return directory != null && directory.isDirectory() && !isSymlink(directory);
    }

    private static boolean isRegularFile(File file) throws IOException {
        return file.isFile() && !isSymlink(file);
    }

    private static boolean isSymlink(File file) throws IOException {
        File absolute = file.getAbsoluteFile();
        File parent = absolute.getParentFile();
        // Android 可能通过 /data/data 或 /data/user 别名暴露 filesDir。只应
        // 在解析父目录后比较叶子节点，而不是拒绝该别名。
        // Android may expose filesDir through /data/data or /data/user aliases. Only
        // compare the leaf after resolving its parent, rather than rejecting that alias.
        File leaf = parent == null ? absolute : new File(parent.getCanonicalFile(), absolute.getName());
        return !leaf.getCanonicalFile().equals(leaf);
    }

    private static void rejectSymlink(File file) throws IOException {
        if (isSymlink(file)) throw new IOException("Symbolic crash path rejected");
    }

    private static LockedDirectory lock(File directory) throws IOException {
        File file = new File(directory, ".crash.lock");
        rejectSymlink(file);
        RandomAccessFile output = new RandomAccessFile(file, "rw");
        try {
            FileLock lock = output.getChannel().tryLock();
            if (lock == null) throw new IOException("Crash storage busy");
            return new LockedDirectory(output, lock);
        } catch (IOException | RuntimeException failure) {
            output.close();
            if (failure instanceof OverlappingFileLockException) throw new IOException("Crash storage busy", failure);
            throw failure;
        }
    }

    private static void atomicWrite(File directory, File target, byte[] bytes) throws IOException {
        rejectSymlink(target);
        File temporary = File.createTempFile(".crash-", ".tmp", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(bytes); }
            if (!temporary.renameTo(target)) throw new IOException("Cannot publish crash report");
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static String limitUtf8(String text, boolean alreadyTruncated) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_REPORT_BYTES && !alreadyTruncated) return text;
        int limit = MAX_REPORT_BYTES - TRUNCATED.getBytes(StandardCharsets.UTF_8).length;
        int end = Math.min(bytes.length, limit);
        while (end > 0 && end < bytes.length && (bytes[end] & 0xc0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8) + TRUNCATED;
    }

    private static boolean needsThreadSnapshot(Thread thread, Throwable failure) {
        if (thread.getName().contains("Finalizer")) return true;
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 16; depth++, current = current.getCause()) {
            if (current instanceof java.util.concurrent.TimeoutException) return true;
            for (StackTraceElement frame : current.getStackTrace()) {
                if (frame.getClassName().contains("Daemons$")
                        || frame.getClassName().contains("ZipFile$CleanableResource")) return true;
            }
            if (current == current.getCause()) break;
        }
        return false;
    }

    private static void writeThreadSnapshot(PrintWriter out, Thread crashing) {
        out.println("\nBounded thread snapshot (up to 16 threads, 24 frames each):");
        try {
            ThreadGroup root = crashing.getThreadGroup();
            for (int i = 0; root != null && root.getParent() != null && i < 32; i++) root = root.getParent();
            Thread[] threads = new Thread[96];
            int count = root == null ? 0 : root.enumerate(threads, true);
            Arrays.sort(threads, 0, count, new Comparator<Thread>() {
                @Override public int compare(Thread left, Thread right) {
                    int priorityLeft = left == crashing ? 0 : left.getName().contains("Finalizer") ? 1 : 2;
                    int priorityRight = right == crashing ? 0 : right.getName().contains("Finalizer") ? 1 : 2;
                    int priority = Integer.compare(priorityLeft, priorityRight);
                    return priority != 0 ? priority : Long.compare(left.getId(), right.getId());
                }
            });
            for (int i = 0; i < Math.min(count, 16); i++) {
                Thread thread = threads[i];
                out.println("\"" + thread.getName() + "\" id=" + thread.getId() + " " + thread.getState());
                StackTraceElement[] frames = thread.getStackTrace();
                for (int f = 0; f < Math.min(frames.length, 24); f++) out.println("    at " + frames[f]);
                if (frames.length > 24) out.println("    [frames truncated]");
            }
            if (count > 16) out.println("[threads truncated]");
        } catch (RuntimeException failure) {
            out.println("[thread snapshot unavailable: " + failure.getClass().getName() + "]");
        }
    }

    private static final class BoundedWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        private final int limit;
        private boolean truncated;
        BoundedWriter(int limit) { this.limit = limit; }
        @Override public void write(char[] chars, int offset, int length) {
            int accepted = Math.min(length, limit - text.length());
            text.append(chars, offset, accepted);
            if (accepted < length) truncated = true;
        }
        @Override public void write(String value, int offset, int length) {
            int accepted = Math.min(length, limit - text.length());
            text.append(value, offset, offset + accepted);
            if (accepted < length) truncated = true;
        }
        @Override public void flush() {}
        @Override public void close() {}
        @Override public String toString() { return text.toString(); }
    }

    private static final class LockedDirectory implements AutoCloseable {
        private final RandomAccessFile output;
        private final FileLock lock;
        LockedDirectory(RandomAccessFile output, FileLock lock) { this.output = output; this.lock = lock; }
        @Override public void close() throws IOException {
            try { lock.release(); } finally { output.close(); }
        }
    }
}
