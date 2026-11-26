package com.jide.app.diagnostics;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AppCrashHandler implements Thread.UncaughtExceptionHandler {
    private static boolean installed;
    private final File directory;
    private final int pid;
    private final String processName;
    private final Thread.UncaughtExceptionHandler previous;
    private final Termination termination;
    private final AtomicBoolean handling = new AtomicBoolean();

    public static synchronized void install(Context context) {
        if (installed) return;
        Context application = context.getApplicationContext();
        if (application == null) application = context;
        final int pid = Process.myPid();
        String packageName = application.getPackageName();
        String processName = processName(packageName, pid);
        File directory = CrashReports.processDirectory(application.getFilesDir(), processName, packageName);
        Thread.setDefaultUncaughtExceptionHandler(new AppCrashHandler(directory, pid, processName,
                Thread.getDefaultUncaughtExceptionHandler(), new Termination() {
                    @Override public void terminate() {
                        try { Process.killProcess(pid); } finally { System.exit(10); }
                    }
                }));
        installed = true;
    }

    interface Termination { void terminate(); }

    AppCrashHandler(File directory, int pid, String processName,
            Thread.UncaughtExceptionHandler previous, Termination termination) {
        this.directory = directory;
        this.pid = pid;
        this.processName = processName;
        this.previous = previous;
        this.termination = termination;
    }

    @Override public void uncaughtException(Thread thread, Throwable failure) {
        try {
            if (handling.compareAndSet(false, true)) {
                try {
                    String report = "Process: " + processName + "\n"
                            + CrashReports.format(thread, failure, pid);
                    CrashReports.save(directory, report);
                } catch (Throwable ignored) {
                    // 诊断 I/O、OOM 或其他收集器故障都不得取代这次崩溃本身。
                    // Diagnostic I/O, an OOM, or another collector failure must not replace the crash.
                }
            }
        } finally {
            try {
                if (previous != null && previous != this) previous.uncaughtException(thread, failure);
            } finally {
                // Android 的处理器通常会终止进程。若它不存在或返回，则保留兜底处理。
                // Android's handler normally terminates. Keep a fallback if it is absent or returns.
                termination.terminate();
            }
        }
    }

    private static String processName(String packageName, int pid) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                String name = Application.getProcessName();
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Throwable ignored) {}
        try (FileInputStream input = new FileInputStream("/proc/self/cmdline")) {
            byte[] buffer = new byte[256];
            int count = input.read(buffer);
            int end = 0;
            while (end < count && buffer[end] != 0) end++;
            if (end > 0) return new String(buffer, 0, end, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {}
        // 未识别的次级进程不得覆盖主进程尚未写出的报告。
        // An unidentified secondary process must not overwrite the main process's pending report.
        return packageName + ":unknown-" + pid;
    }
}
