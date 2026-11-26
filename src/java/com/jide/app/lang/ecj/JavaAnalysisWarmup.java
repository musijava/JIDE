package com.jide.app.lang.ecj;

import java.util.concurrent.atomic.AtomicBoolean;

public final class JavaAnalysisWarmup {
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private JavaAnalysisWarmup() { }

    public static void start() {
        if (!STARTED.compareAndSet(false, true)) return;
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    EcjInitialHighlighter.collect("class JideWarmup { static int value; void method() {} }");
                } catch (Throwable ignored) {
                    // 预热是可选的；每次真实分析仍各自处理失败。
                    // Warmup is optional; every real analysis still handles its own failure.
                }
            }
        }, "jide-parser-warmup");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }
}
