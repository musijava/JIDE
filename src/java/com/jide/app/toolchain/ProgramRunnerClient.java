package com.jide.app.toolchain;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

import java.io.File;
import java.util.ArrayList;
import java.util.UUID;

public final class ProgramRunnerClient {
    public interface Listener {
        void onStarted();
        void onOutput(String rawText);
        void onInputResult(long requestId, boolean accepted);
        void onInputClosed();
        /**
         * 执行已结束；排队中的输出与已接受输入的回显仍可能在 onFinished 之前到达。
         * Execution ended; queued output/accepted-input echoes may still arrive before onFinished.
         */
        default void onExecutionFinished() { }
        void onFinished(boolean stopped, String error, String log);
    }

    private final Context context;
    private final Listener listener;
    private final String token = UUID.randomUUID().toString();
    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) { event(message); }
    };
    private final Messenger inbox = new Messenger(handler);
    private final ArrayList<Runnable> releaseCallbacks = new ArrayList<Runnable>();
    private Messenger remote;
    private IBinder remoteBinder;
    private Bundle startData;
    private boolean used, bound, runSent, binderDead, released, inputPending;
    private long inputRequest, eventSequence;
    private volatile boolean ready, inputOpen, active, stopped, closed, terminal;
    private boolean handlingFinish, executionEnded;
    private int runnerPid;
    private long startedAt = System.currentTimeMillis();
    private final Runnable startTimeout = new Runnable() {
        @Override public void run() {
            if (!ready && !terminal && !closed) {
                if (runSent) send(ProgramRunProtocol.STOP, packet());
                finish(stopped, "运行进程启动超时。", "运行进程启动超时，已取消启动。\n");
            }
        }
    };
    private final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        @Override public void binderDied() {
            handler.post(new Runnable() {
                @Override public void run() { died(); }
            });
        }
    };
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            connected(binder);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            // BIND_AUTO_CREATE 尝试重连已死的运行进程之后，绝不再重新提交 START。
            // Never resubmit START after BIND_AUTO_CREATE tries to reconnect a dead runner.
            if (remoteBinder == null || !remoteBinder.isBinderAlive()) died();
            else finish(stopped, "运行进程连接已断开。", "运行进程连接已断开。\n");
        }
    };

    public ProgramRunnerClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void start(final String dexPath, final File optDir, final String main, final String[] args) {
        start(dexPath, optDir, main, args, null);
    }

    public void start(final String dexPath, final File optDir, final String main, final String[] args,
            final String vmOptions) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(new Runnable() {
                @Override public void run() { start(dexPath, optDir, main, args, vmOptions); }
            });
            return;
        }
        if (used || closed || stopped || terminal) return;
        used = true;
        startedAt = System.currentTimeMillis();
        active = true;
        startData = packet();
        startData.putString(ProgramRunProtocol.DEX, dexPath);
        startData.putString(ProgramRunProtocol.OPT, optDir == null ? null : optDir.getAbsolutePath());
        startData.putString(ProgramRunProtocol.MAIN, main);
        startData.putStringArray(ProgramRunProtocol.ARGS, args == null ? new String[0] : args.clone());
        startData.putString(ProgramRunProtocol.VM_OPTIONS, vmOptions);
        startData.putInt(ProgramRunProtocol.OWNER_PID, Process.myPid());
        Intent intent = new Intent(context, ProgramRuntimeService.class);
        intent.putExtra(ProgramRunProtocol.OWNER_PID, Process.myPid());
        try { bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE); }
        catch (RuntimeException exception) {
            finish(false, "无法连接运行进程: " + exception, "无法连接运行进程。\n");
            return;
        }
        if (!bound) finish(false, "无法连接运行进程。", "无法连接运行进程。\n");
        else handler.postDelayed(startTimeout, 15000);
    }

    private void connected(IBinder binder) {
        if (closed || stopped || terminal || !bound) { unbind(); releaseIfSafe(); return; }
        remoteBinder = binder;
        remote = new Messenger(binder);
        try { binder.linkToDeath(death, 0); }
        catch (RemoteException alreadyDead) { died(); return; }
        // 发送之前先标记：发送异常不能证明远端没有收到 START。
        // Mark before send: a send exception cannot prove the remote failed to receive START.
        runSent = true;
        handler.removeCallbacks(startTimeout);
        handler.postDelayed(startTimeout, 30000);
        if (!send(ProgramRunProtocol.START, startData)) {
            connectionFailed("运行进程启动连接失败。", "运行进程启动连接失败。\n");
        }
        startData = null;
    }

    public boolean isReady() { return ready && !terminal && !closed && !stopped; }
    public boolean isInputOpen() { return isReady() && inputOpen; }
    public boolean isActive() { return active && !terminal && !closed && !stopped; }

    /**
     * 仅在显式重跑可以替换正在结束的会话时使用的 UI 线程检查。
     * UI-thread check used only when an explicit rerun can replace an ending session.
     */
    public boolean isProcessAlive() {
        return !binderDead && remoteBinder != null && remoteBinder.isBinderAlive();
    }

    /**
     * 在 UI 线程调用；同一时刻至多只有一个输入请求在途。返回 false 表示保留调用方的文本。
     * Called on the UI thread; at most one input request is in flight.
     * False preserves the caller's text.
     */
    public boolean sendLine(long requestId, String line) {
        return sendText(requestId, (line == null ? "" : line) + "\n");
    }

    public boolean sendText(long requestId, String rawText) {
        if (Looper.myLooper() != Looper.getMainLooper() || !isInputOpen() || inputPending
                || rawText == null || rawText.length() > ProgramRunProtocol.MAX_INPUT_CHARS) return false;
        Bundle data = packet();
        data.putLong(ProgramRunProtocol.REQUEST, requestId);
        data.putString(ProgramRunProtocol.TEXT, rawText);
        inputPending = true;
        inputRequest = requestId;
        if (send(ProgramRunProtocol.INPUT, data)) return true;
        inputPending = false;
        connectionFailed("输入连接已断开。", "输入连接已断开。\n");
        return false;
    }

    /**
     * Ctrl-D/EOF：只在待处理的原始输入已被接受之后才发送。程序继续执行。
     * Ctrl-D/EOF: only after pending raw input has been accepted. Program execution continues.
     */
    public boolean endInput() {
        if (Looper.myLooper() != Looper.getMainLooper() || !isInputOpen() || inputPending) return false;
        inputOpen = false;
        if (send(ProgramRunProtocol.EOF, packet())) return true;
        connectionFailed("输入连接已断开。", "输入连接已断开。\n");
        return false;
    }

    public void stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(new Runnable() { @Override public void run() { stop(); } });
            return;
        }
        if (closed || terminal || stopped) return;
        stopped = true;
        ready = false; inputOpen = false;
        if (runSent) {
            send(ProgramRunProtocol.STOP, packet());
            // 即使其用户代码忽略中断，解绑也会销毁私有的运行进程。
            // Unbind destroys the private runner even if its user code ignores interruption.
            finish(true, null, "程序已停止。\n");
        } else finish(true, null, "已取消程序启动。\n");
    }

    public void close() { close(null); }

    /**
     * 释放晚于 FINISHED：只有在运行进程的 Binder 死亡之后，清理才能触碰 dex/classes。
     * Release is later than FINISHED: cleanup may touch dex/classes
     * only after runner Binder death.
     */
    public void close(final Runnable onReleased) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(new Runnable() { @Override public void run() { close(onReleased); } });
            return;
        }
        if (onReleased != null) {
            if (released) handler.post(onReleased);
            else releaseCallbacks.add(onReleased);
        }
        if (!closed) {
            closed = true; active = false; ready = false; inputOpen = false;
            handler.removeCallbacks(startTimeout);
            if (!terminal && runSent && remote != null && !binderDead) send(ProgramRunProtocol.STOP, packet());
            if (!handlingFinish) unbind();
        }
        releaseIfSafe();
    }

    private void event(Message message) {
        Bundle data = message.getData();
        if (!token.equals(data.getString(ProgramRunProtocol.TOKEN)) || !runSent) return;
        long sequence = data.getLong(ProgramRunProtocol.SEQUENCE);
        if (message.what == ProgramRunProtocol.EXECUTION_FINISHED && sequence == 0) {
            if (!closed && !terminal && !stopped && !binderDead) {
                int pid = data.getInt(ProgramRunProtocol.RUNNER_PID);
                if (pid > 0) runnerPid = pid;
                markExecutionEnded();
            }
            return;
        }
        if (sequence <= eventSequence) { acknowledge(sequence); return; }
        eventSequence = sequence;
        boolean done = false;
        try {
            if (closed || terminal || stopped) return;
            int pid = data.getInt(ProgramRunProtocol.RUNNER_PID);
            if (pid > 0) runnerPid = pid;
            switch (message.what) {
                case ProgramRunProtocol.PROCESS_STARTED:
                    break;
                case ProgramRunProtocol.READY:
                    if (executionEnded || binderDead) break;
                    handler.removeCallbacks(startTimeout);
                    ready = true; inputOpen = true;
                    listener.onStarted();
                    break;
                case ProgramRunProtocol.OUTPUT:
                    listener.onOutput(data.getString(ProgramRunProtocol.TEXT, ""));
                    break;
                case ProgramRunProtocol.INPUT_RESULT:
                    long request = data.getLong(ProgramRunProtocol.REQUEST);
                    if (!inputPending || request != inputRequest) break;
                    inputPending = false;
                    listener.onInputResult(request, data.getBoolean(ProgramRunProtocol.ACCEPTED));
                    break;
                case ProgramRunProtocol.INPUT_CLOSED:
                    inputOpen = false;
                    listener.onInputClosed();
                    break;
                case ProgramRunProtocol.EXECUTION_FINISHED:
                    markExecutionEnded();
                    break;
                case ProgramRunProtocol.FINISHED:
                    handler.removeCallbacks(startTimeout);
                    done = true;
                    handlingFinish = true;
                    terminal = true; active = false; ready = false; inputOpen = false;
                    listener.onFinished(data.getBoolean(ProgramRunProtocol.STOPPED),
                            data.getString(ProgramRunProtocol.ERROR), data.getString(ProgramRunProtocol.LOG, ""));
                    break;
                default: break;
            }
        } finally {
            // 先回调，再 ACK：输入回显在其相应的输出到达之前就已提交。
            // Callback first, then ACK: an input echo is committed before its consequent output arrives.
            acknowledge(sequence);
            handlingFinish = false;
            if (done) { unbind(); releaseIfSafe(); }
        }
    }

    private void acknowledge(long sequence) {
        Bundle ack = packet();
        ack.putLong(ProgramRunProtocol.SEQUENCE, sequence);
        if (!send(ProgramRunProtocol.EVENT_ACK, ack) && !terminal && !closed) {
            // Binder 事务失败不一定意味着 Binder 死亡。没有这条失败路径，
            // 运行进程会永远等待这个 ACK，连已经完成的 main 都会被掩盖。
            // A failed Binder transaction need not mean Binder death. Without this failure path,
            // the runner waits for this ACK forever, hiding even an already completed main.
            connectionFailed("运行输出确认连接已断开。", "运行输出确认连接已断开；已接收的输出已保留。\n");
        }
    }
    private Bundle packet() {
        Bundle data = new Bundle();
        data.putString(ProgramRunProtocol.TOKEN, token);
        return data;
    }
    private boolean send(int what, Bundle data) {
        if (remote == null || binderDead) return false;
        Message message = Message.obtain(null, what);
        message.replyTo = inbox;
        message.setData(data);
        try { remote.send(message); return true; }
        catch (RemoteException gone) { return false; }
    }

    private void markExecutionEnded() {
        if (executionEnded) return;
        executionEnded = true;
        handler.removeCallbacks(startTimeout);
        active = false; ready = false; inputOpen = false;
        listener.onExecutionFinished();
    }

    private void died() {
        if (binderDead) return;
        boolean completedBeforeDeath = executionEnded;
        binderDead = true;
        handler.removeCallbacks(startTimeout);
        boolean diagnose = !terminal && !closed && !stopped;
        active = false; ready = false; inputOpen = false;
        try {
            if (diagnose) markExecutionEnded();
        } finally {
            unbind();
            if (remoteBinder != null) {
                try { remoteBinder.unlinkToDeath(death, 0); } catch (Throwable ignored) { }
            }
            remote = null;
            releaseIfSafe();
        }
        if (diagnose) {
            if (!terminal && !closed && !stopped) diagnoseDeath(completedBeforeDeath);
        } else if (!terminal && !closed) finish(true, null, "程序已停止。\n");
    }

    private void connectionFailed(String error, String log) {
        // 失败的输出 ACK/输入发送可能比 binderDied 更早到达 UI looper。
        // A failed output ACK/input send can reach the UI looper before binderDied does.
        if (binderDead || (remoteBinder != null && !remoteBinder.isBinderAlive())) died();
        else finish(stopped, error, log);
    }

    private void diagnoseDeath(final boolean completedBeforeDeath) {
        final int pid = runnerPid;
        final long since = startedAt, endedAt = System.currentTimeMillis();
        new Thread(new Runnable() {
            @Override public void run() {
                ProgramExitDiagnostics.Result result;
                try { result = ProgramExitDiagnostics.collect(context, pid, since, endedAt, token, completedBeforeDeath); }
                catch (Throwable unavailable) {
                    result = new ProgramExitDiagnostics.Result("运行进程意外结束，诊断信息读取失败: "
                            + unavailable + "\n已保留接收到的控制台输出。", false);
                }
                final ProgramExitDiagnostics.Result report = result;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (!terminal && !closed) finish(stopped, stopped ? null : report.error, report.log);
                    }
                });
            }
        }, "jide-runner-exit-diagnostics").start();
    }

    private void finish(boolean wasStopped, String error, String log) {
        if (terminal) return;
        handler.removeCallbacks(startTimeout);
        terminal = true; active = false; ready = false; inputOpen = false;
        unbind();
        if (!closed) listener.onFinished(wasStopped, error, log);
        releaseIfSafe();
    }
    private void unbind() {
        if (!bound) return;
        bound = false;
        try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
    }
    private void releaseIfSafe() {
        if (released || bound || (runSent && !binderDead)) return;
        released = true;
        ArrayList<Runnable> callbacks = new ArrayList<Runnable>(releaseCallbacks);
        releaseCallbacks.clear();
        for (Runnable callback : callbacks) handler.post(callback);
    }
}
