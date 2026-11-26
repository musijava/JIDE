package com.jide.app.toolchain;

import java.io.IOException;
import java.util.ArrayDeque;

public final class ProgramEventBuffer implements ProgramOutput.Sink {
    public static final int MAX_QUEUED_CHARS = 64 * 1024;
    public static final int CHUNK_CHARS = 8 * 1024;
    public static final long BATCH_MILLIS = 32;

    public static final class Event {
        public final int what;
        public final String text, error, log;
        public final long request;
        public final boolean accepted, stopped;
        private Event(int what, String text, long request, boolean accepted,
                boolean stopped, String error, String log) {
            this.what = what; this.text = text; this.request = request;
            this.accepted = accepted; this.stopped = stopped; this.error = error; this.log = log;
        }
    }

    private final ArrayDeque<Event> events = new ArrayDeque<Event>();
    private final StringBuilder pending = new StringBuilder();
    private int queuedChars;
    private long pendingAt;
    private boolean closed, aborted;
    private Event delivering;
    private Event executionFinished;
    private Thread outputFinisher;
    private boolean outputQuiesced, readyQueued;

    @Override public synchronized void append(String text) throws IOException {
        int off = 0;
        while (canAppend() && off < text.length()) {
            while (canAppend() && queuedChars >= MAX_QUEUED_CHARS) {
                try { wait(); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("程序输出已中断", interrupted);
                }
            }
            if (!canAppend()) return;
            boolean wasEmpty = pending.length() == 0;
            if (wasEmpty) pendingAt = System.nanoTime();
            int n = Math.min(text.length() - off,
                    Math.min(CHUNK_CHARS - pending.length(), MAX_QUEUED_CHARS - queuedChars));
            // Binder 的一次分块不能拆开 UTF-16 surrogate pair。
            // A Binder chunk must not split a UTF-16 surrogate pair.
            if (n > 0 && off + n < text.length() && Character.isHighSurrogate(text.charAt(off + n - 1))) n--;
            if (n == 0) {
                if (pending.length() > 0) { seal(); notifyAll(); }
                else {
                    // 一个空闲字符放不下 emoji：需释放锁以便投递或处理 Stop。
                    // One free char cannot contain an emoji: release the lock for delivery/Stop.
                    try { wait(); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("程序输出已中断", interrupted);
                    }
                }
                continue;
            }
            pending.append(text, off, off + n);
            queuedChars += n;
            off += n;
            boolean sealed = pending.length() >= CHUNK_CHARS - 1;
            if (sealed) seal();
            // 逐字符输出的循环不得为每个字符唤醒投递线程。
            // Character-at-a-time print loops must not wake the delivery worker for every character.
            if (wasEmpty || sealed) notifyAll();
        }
    }

    private boolean canAppend() {
        return !closed && (!outputQuiesced || Thread.currentThread() == outputFinisher);
    }

    /**
     * 主线程和所有非 daemon 子线程确实已经结束。释放被阻塞的 daemon 写线程。
     * Main and all non-daemon children have really ended. Release blocked daemon writers.
     */
    public synchronized void quiesceOutput(Thread finisher) {
        if (closed || outputQuiesced) return;
        outputQuiesced = true;
        outputFinisher = finisher;
        seal();
        executionFinished = new Event(ProgramRunProtocol.EXECUTION_FINISHED, null,
                0, false, false, null, null);
        notifyAll();
    }

    public synchronized void processStarted() {
        if (!closed) control(new Event(ProgramRunProtocol.PROCESS_STARTED, null, 0, false, false, null, null));
    }

    public synchronized boolean ready() {
        if (closed) return false;
        readyQueued = true;
        control(new Event(ProgramRunProtocol.READY, null, 0, false, false, null, null));
        return true;
    }

    /**
     * 在每次响应写入都获取的同一把锁下送入输入并发布其 ACK。
     * Feed and publish its ACK under the same lock acquired by every response write.
     */
    public synchronized void input(long request, String text) {
        if (aborted || closed) return;
        boolean accepted = !outputQuiesced && text != null && text.length() <= ProgramRunProtocol.MAX_INPUT_CHARS
                && ProgramRun.feedRaw(text);
        control(new Event(ProgramRunProtocol.INPUT_RESULT, null, request, accepted, false, null, null));
        if (!accepted && !ProgramRun.isInputOpen()) {
            control(new Event(ProgramRunProtocol.INPUT_CLOSED, null, 0, false, false, null, null));
        }
    }

    public synchronized void eof() {
        if (closed) return;
        ProgramRun.endInput();
        control(new Event(ProgramRunProtocol.INPUT_CLOSED, null, 0, false, false, null, null));
    }

    /**
     * 最终 FINISHED 入队之后仍在竞争的输入照样被拒绝，且其拒绝先于该终止事件投递。
     * A racing input after final FINISHED was queued is still rejected, before that terminal event.
     */
    public synchronized void rejectLateInput(long request) {
        if (aborted) return;
        Event terminal = events.peekLast();
        if (terminal != null && terminal.what == ProgramRunProtocol.FINISHED) events.removeLast();
        control(new Event(ProgramRunProtocol.INPUT_RESULT, null, request, false, false, null, null));
        control(new Event(ProgramRunProtocol.INPUT_CLOSED, null, 0, false, false, null, null));
        if (terminal != null && terminal.what == ProgramRunProtocol.FINISHED) events.addLast(terminal);
    }

    public synchronized void finish(boolean stopped, String error, String log) {
        if (closed) return;
        closed = true;
        control(new Event(ProgramRunProtocol.FINISHED, null, 0, false, stopped, error, log));
    }

    /**
     * STOP 直接丢弃积压数据并立刻唤醒写线程，而不等待大量输出涌完。
     * STOP discards backlog and wakes writers immediately instead of waiting for a flood of output.
     */
    public synchronized void stop() {
        if (aborted) return;
        closed = true;
        events.clear(); pending.setLength(0); queuedChars = 0;
        executionFinished = null;
        events.add(new Event(ProgramRunProtocol.FINISHED, null, 0, false, true, null,
                "程序已停止，运行进程将结束。\n"));
        notifyAll();
    }

    public synchronized void abort() {
        aborted = true; closed = true;
        events.clear(); pending.setLength(0); queuedChars = 0;
        executionFinished = null;
        notifyAll();
    }

    private void control(Event event) { seal(); events.addLast(event); notifyAll(); }
    private void seal() {
        if (pending.length() == 0) return;
        events.addLast(new Event(ProgramRunProtocol.OUTPUT, pending.toString(), 0, false, false, null, null));
        pending.setLength(0);
    }

    /**
     * 同一时刻只保留一个在途事件，直到客户端 ACK 之后调用 delivered()。
     * One in-flight event is retained until delivered() after its client ACK.
     */
    public synchronized Event take() throws InterruptedException {
        while (!aborted) {
            if (delivering != null) throw new IllegalStateException("event still in flight");
            // READY 必须最先送出。已接受的输入仍排在随后产生的输出前面。
            // READY must come first. Accepted input still keeps its place before consequent output.
            if (executionFinished != null && !readyQueued) {
                delivering = executionFinished;
                executionFinished = null;
                return delivering;
            }
            if (!events.isEmpty()) {
                delivering = events.removeFirst();
                if (delivering.text != null) queuedChars -= delivering.text.length();
                notifyAll();
                return delivering;
            }
            if (pending.length() > 0) {
                long age = (System.nanoTime() - pendingAt) / 1000000L;
                if (closed || age >= BATCH_MILLIS) { seal(); continue; }
                wait(Math.max(1, BATCH_MILLIS - age));
            } else if (closed) return null;
            else wait();
        }
        return null;
    }

    public synchronized void delivered(Event event) {
        if (delivering == event) {
            delivering = null;
            if (event.what == ProgramRunProtocol.READY) readyQueued = false;
        }
        notifyAll();
    }

    /**
     * Runtime.exit 钩子可排空已解码的输出，无需主线程等待。
     * Runtime.exit hooks can drain already decoded output without any main-thread wait.
     */
    public synchronized boolean drainForExit(long timeoutMillis) {
        closed = true;
        seal();
        notifyAll();
        long end = System.nanoTime() + Math.max(0, timeoutMillis) * 1000000L;
        while (!aborted && (!events.isEmpty() || executionFinished != null || delivering != null)) {
            long left = (end - System.nanoTime()) / 1000000L;
            if (left <= 0) return false;
            try { wait(Math.max(1, left)); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
        }
        return !aborted;
    }
    public synchronized int queuedChars() { return queuedChars; }
    public synchronized boolean isAborted() { return aborted; }
}
