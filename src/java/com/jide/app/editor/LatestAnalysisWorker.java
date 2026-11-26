package com.jide.app.editor;

import java.util.concurrent.CancellationException;

public final class LatestAnalysisWorker implements AutoCloseable {
    public interface Cancel {
        boolean isCancelled();
    }

    public interface Task {
        void run(Cancellation cancellation) throws Exception;
        default void onFailure(Throwable failure) { }
    }

    public static final class Cancellation implements Cancel {
        private volatile boolean cancelled;

        @Override public boolean isCancelled() {
            return cancelled || Thread.currentThread().isInterrupted();
        }

        public void throwIfCancelled() {
            if (isCancelled()) throw new CancellationException("Analysis cancelled");
        }
    }

    private static final class Request {
        final Task task;
        final Cancellation cancellation = new Cancellation();
        Request(Task task) { this.task = task; }
    }

    private final Object lock = new Object();
    private final String threadName;
    private Thread thread;
    private Request active;
    private Request pending;
    private boolean closed;

    public LatestAnalysisWorker(String threadName) {
        this.threadName = threadName == null ? "JIDE-analysis" : threadName;
    }

    /**
     * 取消当前活动的工作, 并替换掉任何尚未开始的请求。
     * Cancels active work and replaces any request which has not started yet.
     */
    public Cancellation submit(Task task) {
        if (task == null) throw new NullPointerException("task");
        synchronized (lock) {
            if (closed) throw new IllegalStateException("Worker is closed");
            cancelLocked();
            pending = new Request(task);
            Cancellation cancellation = pending.cancellation;
            if (thread == null) {
                thread = new Thread(new Runnable() {
                    @Override public void run() { work(); }
                }, threadName);
                thread.setDaemon(true);
                thread.start();
            }
            lock.notifyAll();
            return cancellation;
        }
    }

    /**
     * 一次编辑可以立刻中止开销大的分析, 不必等下一次防抖到期。
     * An edit can stop expensive analysis immediately, before the next debounce expires.
     */
    public void cancel() {
        synchronized (lock) { cancelLocked(); }
    }

    /**
     * 只取消这个 token 所标识的可选请求, 不动更新的工作。
     * Cancel only the optional request identified by this token, leaving newer work alone.
     */
    public void cancel(Cancellation cancellation) {
        if (cancellation == null) return;
        synchronized (lock) {
            // 已完成的请求可能仍有排队等待的 UI 发布。
            // A finished request may still have a UI publication queued.
            cancellation.cancelled = true;
            if (pending != null && pending.cancellation == cancellation) {
                pending = null;
            }
            if (active != null && active.cancellation == cancellation) {
                thread.interrupt();
            }
        }
    }

    private void cancelLocked() {
        if (pending != null) {
            pending.cancellation.cancelled = true;
            pending = null;
        }
        if (active != null) {
            active.cancellation.cancelled = true;
            // 持锁可以保证这个中断不会落到更新的请求上。
            // The lock prevents this interrupt from reaching a newer request.
            thread.interrupt();
        }
    }

    @Override public void close() {
        synchronized (lock) {
            closed = true;
            cancelLocked();
            lock.notifyAll();
        }
    }

    private void work() {
        while (true) {
            Request request;
            synchronized (lock) {
                while (!closed && pending == null) {
                    try { lock.wait(); }
                    catch (InterruptedException ignored) { }
                }
                if (closed) return;
                request = pending;
                pending = null;
                active = request;
                // 上一个任务的中断不得取消本任务。
                // A previous task's interrupt must not cancel this task.
                Thread.interrupted();
            }
            try {
                request.cancellation.throwIfCancelled();
                request.task.run(request.cancellation);
            } catch (Throwable failure) {
                // 提供方可能在本请求仍然存活时取消它自己那份过期的环境。
                // 它的属主必须终止或重新调度该请求。
                // A provider may cancel its own stale environment while this request is
                // still live. Its owner must terminate or reschedule that request.
                if (!request.cancellation.isCancelled()) {
                    try { request.task.onFailure(failure); }
                    catch (Throwable ignored) { /* 回调不得搁浅最新请求。 / A callback must not strand work. */ }
                }
            } finally {
                synchronized (lock) {
                    if (active == request) active = null;
                }
            }
        }
    }
}
