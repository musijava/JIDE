package com.jide.app.toolchain;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;

public final class ProgramOutput extends OutputStream {
    public interface Sink { void append(String text) throws IOException; }
    public static final int CAPTURE_CHARS = 256 * 1024;
    private final Sink sink;
    private final ThreadGroup group;
    private final CharsetDecoder decoder = Charset.forName("UTF-8").newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
    private final ByteBuffer bytes = ByteBuffer.allocate(4096 + 4);
    private final CharBuffer chars = CharBuffer.allocate(4096 + 4);
    private final char[] capture = new char[CAPTURE_CHARS];
    private int captureStart, captureSize;
    private long removed;
    private boolean finished;
    private volatile boolean finishRequested;

    public ProgramOutput(Sink sink, ThreadGroup group) { this.sink = sink; this.group = group; }

    @Override public void write(int value) throws IOException {
        if (finishRequested) return;
        write(new byte[] {(byte) value}, 0, 1);
    }

    @Override public void write(byte[] data, int off, int len) throws IOException {
        if (data == null) throw new NullPointerException();
        if (off < 0 || len < 0 || len > data.length - off) throw new IndexOutOfBoundsException();
        if (finishRequested) return;
        synchronized (this) {
            if (finishRequested || finished || (group != null && !ProgramThreads.inGroup(Thread.currentThread(), group))) return;
            while (!finishRequested && len > 0) {
                int n = Math.min(len, bytes.remaining());
                bytes.put(data, off, n);
                off += n;
                len -= n;
                decode(false);
            }
        }
    }

    private void decode(boolean end) throws IOException {
        bytes.flip();
        try {
            while (true) {
                CoderResult result = decoder.decode(bytes, chars, end);
                emit();
                if (!result.isOverflow()) break;
            }
        } finally { bytes.compact(); }
        if (end) {
            while (true) {
                CoderResult result = decoder.flush(chars);
                emit();
                if (!result.isOverflow()) break;
            }
        }
    }

    private void emit() throws IOException {
        chars.flip();
        try {
            if (chars.hasRemaining()) {
                String text = chars.toString();
                capture(text);
                if (sink != null) sink.append(text);
            }
        } finally { chars.clear(); }
    }

    private void capture(String text) {
        // 字符环形缓冲区让逐字符打印的循环保持 O(1)，即使日志已达到上限。
        // A char ring keeps print-one-character loops O(1), including after the log reaches its limit.
        int len = text.length();
        if (len >= CAPTURE_CHARS) {
            removed += captureSize + len - CAPTURE_CHARS;
            text.getChars(len - CAPTURE_CHARS, len, capture, 0);
            captureStart = 0; captureSize = CAPTURE_CHARS;
        } else {
            int excess = Math.max(0, captureSize + len - CAPTURE_CHARS);
            captureStart = (captureStart + excess) % CAPTURE_CHARS;
            captureSize -= excess; removed += excess;
            int end = (captureStart + captureSize) % CAPTURE_CHARS;
            int first = Math.min(len, CAPTURE_CHARS - end);
            text.getChars(0, first, capture, end);
            if (first < len) text.getChars(first, len, capture, 0);
            captureSize += len;
        }
        if (captureSize > 0 && Character.isLowSurrogate(capture[captureStart])) {
            captureStart = (captureStart + 1) % CAPTURE_CHARS;
            captureSize--; removed++;
        }
    }

    @Override public void flush() { /* 解码会保留不完整的 UTF-8 直到下一次写入 / Decode retains incomplete UTF-8 until the next write. */ }
    @Override public synchronized void close() throws IOException { finish(); }
    /**
     * 不要获取当前阻塞在输出汇聚处的守护线程所持有的监视器锁。
     * Do not acquire the monitor held by a daemon currently blocked in the output sink.
     */
    public void requestFinish() { finishRequested = true; }
    public synchronized void finish() throws IOException {
        if (finished) return;
        finishRequested = true;
        finished = true;
        decode(true);
    }
    public synchronized String captured() {
        char[] text = new char[captureSize];
        int first = Math.min(captureSize, CAPTURE_CHARS - captureStart);
        System.arraycopy(capture, captureStart, text, 0, first);
        if (first < captureSize) System.arraycopy(capture, 0, text, first, captureSize - first);
        return new String(text);
    }
    public synchronized long omittedChars() { return removed; }
}
