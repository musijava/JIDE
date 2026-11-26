package com.jide.app.editor;

import com.jide.app.inline.InlineCompletionClient;
import com.jide.app.lang.completion.ProjectClasspath;
import com.jide.app.lang.ecj.EcjCompletionCore;
import com.jide.app.lang.ecj.EcjInlineContext;
import com.jide.app.lang.ecj.EcjInlineValidator;
import com.jide.app.lang.ecj.EcjOptions;
import com.jide.app.project.ProjectSourceModel;
import java.security.MessageDigest;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class InlineCompletionAnalysis {
    enum Verdict { VALID, INVALID, UNKNOWN }
    interface Scheduler {
        void postDelayed(Runnable task, long delayMs);
        void remove(Runnable task);
    }
    interface Prepared { void ready(String reference, String identity); }
    interface Validated { void ready(Verdict verdict); }
    interface Previewed { void ready(int safeLength); }
    interface Backend {
        String collect(Snapshot snapshot, EcjCompletionCore.Cancel cancel);
        default String collect(Snapshot snapshot, EcjCompletionCore.Cancel cancel,
                java.util.function.Consumer<String> sourceFacts) { return collect(snapshot, cancel); }
        Verdict validate(Snapshot snapshot, String candidate, EcjCompletionCore.Cancel cancel);
        int preview(Snapshot snapshot, String candidate, EcjCompletionCore.Cancel cancel);
    }

    static final class Snapshot {
        private static final java.util.concurrent.atomic.AtomicLong identities = new java.util.concurrent.atomic.AtomicLong();
        final String source, filePath, projectKey, classpathKey;
        // 队列超时也必须有一个安全的标识，且不在 UI 线程上哈希源码。
        // A queue timeout must still have a safe identity without hashing source on the UI thread.
        // 唯一快照在这条兜底路径上故意放弃跨请求的缓存复用。
        // Unique snapshots intentionally forgo cross-request cache reuse on this fallback path.
        final String fallbackIdentity = "inline-snapshot:" + identities.incrementAndGet();
        final int caret;
        final int projectJdk;
        final long revision, environment, projectJdkRevision, warningsRevision;
        final ProjectSourceModel.Snapshot project;
        private final String[] roots;

        Snapshot(String source, int caret, long revision, long environment, String[] roots,
                String filePath, ProjectSourceModel.Snapshot project) {
            if (source == null || caret < 0 || caret > source.length())
                throw new IllegalArgumentException("Invalid inline analysis snapshot");
            this.source = source; this.caret = caret; this.revision = revision;
            this.environment = environment; this.filePath = filePath;
            this.projectJdk = EcjOptions.projectJdk();
            this.projectJdkRevision = EcjOptions.projectJdkRevision();
            this.warningsRevision = EcjOptions.warningsRevision();
            this.roots = roots == null ? null : roots.clone();
            this.project = project;
            this.projectKey = project == null ? "" : project.environmentKey();
            this.classpathKey = ProjectClasspath.keyOf(this.roots);
        }

        boolean follows(Snapshot previous, String typed) {
            return previous != null && environment == previous.environment
                    && java.util.Objects.equals(filePath, previous.filePath)
                    && classpathKey.equals(previous.classpathKey)
                    && projectJdk == previous.projectJdk && projectJdkRevision == previous.projectJdkRevision
                    && warningsRevision == previous.warningsRevision && optionsCurrent() && previous.optionsCurrent()
                    && (project == previous.project || project != null
                            && project.isSingleSourceUpdateOf(previous.project, filePath, previous.source, source))
                    && com.jide.app.inline.InlineCompletionContext.continues(previous.source, previous.caret,
                            source, caret, typed);
        }

        String[] roots() { return roots == null ? null : roots.clone(); }

        boolean optionsCurrent() {
            return projectJdk == EcjOptions.projectJdk() && projectJdkRevision == EcjOptions.projectJdkRevision()
                    && warningsRevision == EcjOptions.warningsRevision();
        }

        ProjectSourceModel.Snapshot workingCopies() {
            ProjectSourceModel.Snapshot snapshot = project == null ? new ProjectSourceModel().snapshot() : project;
            return snapshot.withCurrentSource(filePath, source);
        }

        String identity(EcjCompletionCore.Cancel cancel) {
            try {
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                for (String value : new String[] {source, Integer.toString(caret), filePath, projectKey,
                        classpathKey, Long.toString(environment), Integer.toString(projectJdk),
                        Long.toString(projectJdkRevision), Long.toString(warningsRevision)}) {
                    String part = value == null ? "" : value;
                    hash.update((byte) (part.length() >>> 24)); hash.update((byte) (part.length() >>> 16));
                    hash.update((byte) (part.length() >>> 8)); hash.update((byte) part.length());
                    for (int i = 0; i < part.length(); i++) {
                        if ((i & 1023) == 0 && cancel.isCancelled()) return null;
                        char current = part.charAt(i);
                        hash.update((byte) (current >>> 8)); hash.update((byte) current);
                    }
                }
                StringBuilder result = new StringBuilder(64);
                for (byte current : hash.digest()) {
                    int value = current & 255;
                    result.append(Character.forDigit(value >>> 4, 16)).append(Character.forDigit(value & 15, 16));
                }
                return result.toString();
            } catch (java.security.NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("SHA-256 unavailable", unavailable);
            }
        }
    }

    private static final long BUDGET_MS = 1500L;
    private final Scheduler scheduler;
    private final Backend backend;
    private final ThreadPoolExecutor executor;
    private volatile Job active;
    private boolean closed;

    InlineCompletionAnalysis(Scheduler scheduler) {
        this(scheduler, new Backend() {
            public String collect(Snapshot snapshot, EcjCompletionCore.Cancel cancel) {
                return collect(snapshot, cancel, ignored -> { });
            }
            public String collect(Snapshot snapshot, EcjCompletionCore.Cancel cancel,
                    java.util.function.Consumer<String> sourceFacts) {
                String facts = EcjInlineContext.collect(snapshot.source, snapshot.caret, snapshot.roots(),
                        snapshot.filePath, snapshot.workingCopies(), cancel, sourceFacts);
                String snippets = com.jide.app.inline.InlineCompletionOpenFiles.collect(
                        snapshot.project == null ? null : snapshot.project.sources(), snapshot.filePath,
                        snapshot.source, snapshot.caret, cancel::isCancelled);
                // 事实与声明约束优先于示例性源码摘录。
                // Facts and declaration restrictions outrank illustrative source excerpts.
                return (facts == null ? "" : facts) + snippets;
            }
            public Verdict validate(Snapshot snapshot, String candidate, EcjCompletionCore.Cancel cancel) {
                EcjInlineValidator.Result result = EcjInlineValidator.validate(snapshot.source, snapshot.caret,
                        candidate, snapshot.roots(), snapshot.filePath, snapshot.workingCopies(), cancel);
                if (result == null) return Verdict.UNKNOWN;
                switch (result.verdict) {
                    case VALID: return Verdict.VALID;
                    case INVALID: return Verdict.INVALID;
                    default: return Verdict.UNKNOWN;
                }
            }
            public int preview(Snapshot snapshot, String candidate, EcjCompletionCore.Cancel cancel) {
                return EcjInlineValidator.preview(snapshot.source, snapshot.caret, candidate, snapshot.roots(),
                        snapshot.filePath, snapshot.workingCopies(), cancel);
            }
        });
    }

    InlineCompletionAnalysis(Scheduler scheduler, Backend backend) {
        this.scheduler = scheduler; this.backend = backend;
        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(1), new ThreadFactory() {
                    public Thread newThread(Runnable task) {
                        Thread thread = new Thread(task, "jide-inline-analysis");
                        thread.setDaemon(true);
                        return thread;
                    }
                });
    }

    synchronized InlineCompletionClient.Cancellable prepare(final Snapshot snapshot, final Prepared callback) {
        return start(new Job(snapshot) {
            volatile String identity;
            volatile String sourceReference = "";
            String reference = "";
            void compute() {
                identity = snapshot.identity(this);
                if (identity == null || isCancelled()) return;
                String collected = backend.collect(snapshot, this,
                        partial -> sourceReference = partial == null ? "" : partial);
                reference = collected == null ? "" : collected;
            }
            void deliver(boolean timeout) {
                callback.ready(timeout || reference.isEmpty() ? sourceReference : reference,
                        identity == null ? snapshot.fallbackIdentity : identity);
            }
        });
    }

    synchronized InlineCompletionClient.Cancellable validate(final Snapshot snapshot, final String candidate,
            final Validated callback) {
        return start(new Job(snapshot) {
            Verdict verdict = Verdict.UNKNOWN;
            void compute() {
                Verdict found = backend.validate(snapshot, candidate, this);
                if (found != null) verdict = found;
            }
            void deliver(boolean timeout) { callback.ready(timeout ? Verdict.UNKNOWN : verdict); }
        });
    }

    synchronized InlineCompletionClient.Cancellable preview(final Snapshot snapshot, final String candidate,
            final Previewed callback) {
        return start(new Job(snapshot) {
            int safeLength;
            void compute() { safeLength = backend.preview(snapshot, candidate, this); }
            void deliver(boolean timeout) { callback.ready(timeout ? 0 : safeLength); }
        });
    }

    private InlineCompletionClient.Cancellable start(Job job) {
        cancel();
        if (closed) return job;
        active = job;
        job.future = new FutureTask<Object>(job, null);
        scheduler.postDelayed(job.timeout, BUDGET_MS);
        executor.execute(job.future);
        return job;
    }

    synchronized void cancel() { if (active != null) active.cancel(); }

    synchronized void close() {
        if (closed) return;
        closed = true; cancel(); executor.shutdownNow();
    }

    private abstract class Job implements Runnable, InlineCompletionClient.Cancellable, EcjCompletionCore.Cancel {
        final Snapshot snapshot;
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BUDGET_MS);
        final Runnable timeout = new Runnable() { public void run() { complete(); } };
        final Runnable delivery = new Runnable() { public void run() { complete(); } };
        FutureTask<?> future;
        volatile boolean cancelled, workerCompleted;
        boolean completedInBudget;
        Job(Snapshot snapshot) { this.snapshot = snapshot; }
        abstract void compute();
        abstract void deliver(boolean timeout);

        public boolean isCancelled() {
            return cancelled || active != this || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline
                    || !snapshot.optionsCurrent();
        }

        public void run() {
            try { if (!isCancelled()) compute(); }
            // 解析失败仍按尽力而为的 UNKNOWN/raw 上下文处理。
            // Resolve failures remain best-effort UNKNOWN/raw context.
            catch (RuntimeException | LinkageError failed) { }
            // 在把结果交给 UI 队列之前，先冻结工作线程的预算判定结果。
            // Freeze the worker's budget result before handing work to the UI queue.
            // 延迟的 UI 投递不算额外的 Java 分析超时。
            // A delayed UI delivery is not an additional Java analysis timeout.
            completedInBudget = System.nanoTime() < deadline && !Thread.currentThread().isInterrupted();
            workerCompleted = true;
            if (!cancelled && active == this) scheduler.postDelayed(delivery, 0L);
        }

        public void cancel() {
            synchronized (InlineCompletionAnalysis.this) {
                cancelled = true;
                if (active == this) active = null;
                scheduler.remove(timeout); scheduler.remove(delivery);
                if (future != null) { future.cancel(true); executor.remove(future); }
            }
        }

        private void complete() {
            synchronized (InlineCompletionAnalysis.this) {
                if (cancelled || active != this || closed) return;
                if (!snapshot.optionsCurrent()) { cancel(); return; }
                // 已出队的看门狗可能先于已排队的成功投递执行。
                // A dequeued watchdog may run before an already queued successful delivery.
                // 只有在预算内真正完成的工作才能快过该看门狗。
                // Only work that actually finished within the budget can beat that watchdog.
                boolean expired = !workerCompleted || !completedInBudget;
                cancel();
                deliver(expired);
            }
        }
    }
}
