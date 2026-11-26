package com.jide.app.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayDeque;

public final class ProgramRun {
    private static volatile boolean sRunning;
    private static volatile boolean sStopped;
    private static volatile ThreadGroup sGroup;
    private static volatile ProgramInput sInput;
    private static volatile int sStoppedThreads;

    private ProgramRun() { }

    public static synchronized void begin(ThreadGroup group) {
        if (sInput != null) sInput.closeQuietly();
        sRunning = true;
        sStopped = false;
        sStoppedThreads = 0;
        sGroup = group;
        sInput = new ProgramInput();
    }

    public static synchronized void end() {
        // 先快照再清空线程组，这样旧调用方还能报告残留线程。
        // Snapshot before clearing the group, so legacy callers can report residual threads.
        sStoppedThreads = sStopped ? ProgramThreads.inGroup(sGroup).size() : 0;
        sRunning = false;
        if (sInput != null) sInput.closeQuietly();
        sInput = null;
        sGroup = null;
    }

    public static boolean isRunning() { return sRunning; }
    public static boolean isStopped() { return sStopped; }
    public static boolean isInputOpen() {
        ProgramInput in = sInput;
        return sRunning && !sStopped && in != null && !in.isClosed();
    }

    /**
     * 旧的行 API：精确追加一个 LF。
     * Legacy line API: append precisely one LF.
     */
    public static boolean feed(String line) {
        return feedRaw((line == null ? "" : line) + "\n");
    }

    /**
     * 精确接受这些字符，不追加换行。
     * 返回 false 表示没有接受任何内容。
     * Accept exactly these characters, without adding a newline.
     * False means nothing was accepted.
     */
    public static boolean feedRaw(String text) {
        ProgramInput in = sInput;
        if (!sRunning || sStopped || in == null) return false;
        return in.feed(text == null ? "" : text);
    }

    /**
     * EOF 会排空已接受的字节并唤醒读线程；它不会停止程序。
     * EOF drains already accepted bytes and wakes readers; it does not stop the program.
     */
    public static boolean endInput() {
        ProgramInput in = sInput;
        return sRunning && !sStopped && in != null && in.closeQuietly();
    }

    public static InputStream input() {
        ProgramInput in = sInput;
        if (in != null) return in;
        ProgramInput closed = new ProgramInput();
        closed.closeQuietly();
        return closed;
    }

    /**
     * 启动主线程与记录 Stop 不会交错，因此不会误启动一次已取消的运行。
     * Starting a main thread and recording Stop cannot cross and accidentally start a cancelled run.
     */
    public static synchronized boolean start(Thread thread) {
        if (!sRunning || sStopped) return false;
        thread.start();
        return true;
    }

    public static synchronized void requestStop() {
        sStopped = true;
        ProgramInput in = sInput;
        if (in != null) in.closeQuietly();
        for (Thread thread : ProgramThreads.inGroup(sGroup)) {
            try { thread.interrupt(); } catch (Throwable ignore) { }
        }
    }

    public static int aliveCount() {
        ThreadGroup group = sGroup;
        return group == null ? sStoppedThreads : ProgramThreads.inGroup(group).size();
    }

    static final class ProgramInput extends InputStream {
        // 从不消费输入的程序也不会让 runner 无限增长。
        // A program that never consumes input cannot grow the runner indefinitely.
        private static final int MAX_BYTES = 64 * 1024;
        private static final Charset UTF8 = Charset.forName("UTF-8");
        // 这个 InputStream 会作为 System.in 暴露出去，main 返回后的守护线程也能拿到。
        // The InputStream is exposed as System.in, including to daemon threads after main returns.
        private final Object inputLock = new Object();
        private final ArrayDeque<byte[]> lines = new ArrayDeque<byte[]>();
        private byte[] current;
        private int pos;
        private int queuedBytes;
        private boolean closed;
        private boolean eof;

        boolean feed(String text) {
            synchronized (inputLock) {
                if (closed || text.length() > MAX_BYTES) return false;
                byte[] bytes = text.getBytes(UTF8);
                if (bytes.length > MAX_BYTES - queuedBytes) return false;
                if (bytes.length > 0) {
                    lines.addLast(bytes);
                    queuedBytes += bytes.length;
                }
                inputLock.notifyAll();
                return true;
            }
        }

        boolean closeQuietly() {
            synchronized (inputLock) {
                if (closed) return false;
                closed = true;
                inputLock.notifyAll();
                return true;
            }
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : one[0] & 255;
        }

        @Override public int read(byte[] bytes, int off, int len) throws IOException {
            if (bytes == null) throw new NullPointerException();
            if (off < 0 || len < 0 || len > bytes.length - off) throw new IndexOutOfBoundsException();
            if (len == 0) return 0;
            synchronized (inputLock) {
                while (true) {
                    if (current != null && pos < current.length) {
                        int n = Math.min(len, current.length - pos);
                        System.arraycopy(current, pos, bytes, off, n);
                        pos += n;
                        queuedBytes -= n;
                        if (pos == current.length) current = null;
                        return n;
                    }
                    if (!lines.isEmpty()) {
                        current = lines.pollFirst();
                        pos = 0;
                        continue;
                    }
                    if (closed) { eof = true; return -1; }
                    try { inputLock.wait(); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return -1;
                    }
                }
            }
        }

        @Override public int available() {
            synchronized (inputLock) { return queuedBytes; }
        }
        @Override public void close() { closeQuietly(); }
        boolean isClosed() {
            synchronized (inputLock) { return closed; }
        }
        boolean isEof() {
            synchronized (inputLock) { return eof; }
        }
    }
}
