package com.jide.app.ui;

import java.lang.ref.WeakReference;

final class RunConsoleSession {
    interface Host {
        boolean isAvailable();
        boolean isRunning();
        void returnToConsole();
        void stopFromHome();
        void releaseForRestart(Runnable ready);
    }

    private static WeakReference<Host> remembered;
    private static Runnable observer;
    private static Object restartToken;

    private RunConsoleSession() {}

    static boolean remember(Host host) {
        if (host == null || !host.isAvailable()) return false;
        Host previous = current();
        if (previous != null) return previous == host;
        remembered = new WeakReference<>(host);
        notifyChanged();
        return true;
    }

    static Host current() {
        Host host = remembered == null ? null : remembered.get();
        if (remembered != null && (host == null || !host.isAvailable())) {
            clear();
            notifyChanged();
            // 观察者可能在回调中同步注册另一个控制台。
            // An observer may synchronously register a different console.
            return current();
        }
        return host;
    }

    static void changed(Host host) {
        if (host != null && current() == host) notifyChanged();
    }

    static void forget(Host host) {
        if (host == null || remembered == null || remembered.get() != host) return;
        clear();
        notifyChanged();
    }

    static void observe(Runnable listener) {
        observer = listener;
        notifyChanged();
    }

    static void unobserve(Runnable listener) {
        if (observer == listener) observer = null;
    }

    static boolean isRestarting() {
        current();
        return restartToken != null;
    }

    /**
     * 停止并关闭已记住的控制台，使用与重新运行相同的释放屏障。
     * Stop and close the remembered console, using the same release barrier as a rerun.
     */
    static boolean terminate() {
        return restart(() -> {});
    }

    static boolean restart(final Runnable ready) {
        final Host host = current();
        if (host == null || ready == null || restartToken != null) return false;
        final Object token = new Object();
        final WeakReference<Host> expected = new WeakReference<>(host);
        restartToken = token;
        notifyChanged();
        try {
            // 同步的观察者可以取消或替换挂起的会话。
            // A synchronous observer can cancel or replace the pending session.
            if (restartToken != token || current() != host) return false;
            host.releaseForRestart(() -> {
                Host active = current();
                if (restartToken != token || active == null || active != expected.get()) return;
                clear();
                notifyChanged();
                ready.run();
            });
            return true;
        } catch (RuntimeException | Error failure) {
            if (restartToken == token) {
                restartToken = null;
                notifyChanged();
            }
            throw failure;
        }
    }

    private static void clear() {
        remembered = null;
        restartToken = null;
    }

    private static void notifyChanged() {
        Runnable listener = observer;
        if (listener != null) listener.run();
    }
}
