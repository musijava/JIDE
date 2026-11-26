package com.jide.app.toolchain;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

import java.io.File;
import java.io.IOException;

public final class ProgramRuntimeService extends Service {
    private final Handler commands = new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) { command(message); }
    };
    private final Messenger inbox = new Messenger(commands);
    private final Object ackLock = new Object();
    private final ProgramEventBuffer events = new ProgramEventBuffer();
    private Messenger owner;
    private IBinder ownerBinder;
    private String token;
    private volatile boolean stopping, destroyed;
    private boolean started;
    private volatile boolean ready, runnerProcess, executionFinished;
    private long awaitingAck;
    private Thread runtime, delivery, exitHook;
    private final IBinder.DeathRecipient ownerDeath = new IBinder.DeathRecipient() {
        @Override public void binderDied() { terminateProcess(); }
    };
    private final Runnable killTimeout = new Runnable() {
        @Override public void run() { terminateProcess(); }
    };

    @Override public IBinder onBind(Intent intent) {
        int idePid = intent == null ? 0 : intent.getIntExtra(ProgramRunProtocol.OWNER_PID, 0);
        runnerProcess = idePid > 0 && idePid != Process.myPid();
        return inbox.getBinder();
    }
    @Override public boolean onUnbind(Intent intent) { terminateProcess(); return false; }
    @Override public void onDestroy() { terminateProcess(); super.onDestroy(); }

    private void command(Message message) {
        if (destroyed || message.sendingUid != Process.myUid()) return;
        Bundle data = message.getData();
        String incomingToken = data.getString(ProgramRunProtocol.TOKEN);
        if (message.what == ProgramRunProtocol.START) {
            if (!started) begin(message.replyTo, incomingToken, data);
            else if (incomingToken != null && !incomingToken.equals(token)) rejectStart(message.replyTo, incomingToken);
            return;
        }
        if (!started || token == null || !token.equals(incomingToken) || message.replyTo == null
                || !message.replyTo.getBinder().equals(ownerBinder)) return;
        switch (message.what) {
            case ProgramRunProtocol.EVENT_ACK:
                synchronized (ackLock) {
                    if (awaitingAck == data.getLong(ProgramRunProtocol.SEQUENCE)) {
                        awaitingAck = 0;
                        ackLock.notifyAll();
                    }
                }
                break;
            case ProgramRunProtocol.INPUT:
                if (!stopping && ready) events.input(data.getLong(ProgramRunProtocol.REQUEST),
                        data.getString(ProgramRunProtocol.TEXT));
                else if (!stopping && executionFinished) events.rejectLateInput(data.getLong(ProgramRunProtocol.REQUEST));
                break;
            case ProgramRunProtocol.EOF:
                if (!stopping && ready) events.eof();
                break;
            case ProgramRunProtocol.STOP:
                stopProgram();
                break;
            default: break;
        }
    }

    private void rejectStart(Messenger client, String newToken) {
        if (client == null) return;
        Bundle data = new Bundle();
        data.putString(ProgramRunProtocol.TOKEN, newToken);
        data.putLong(ProgramRunProtocol.SEQUENCE, 1);
        data.putString(ProgramRunProtocol.ERROR, "前一次运行进程正在结束，请重新运行。");
        data.putString(ProgramRunProtocol.LOG, "前一次运行进程正在结束，本次程序没有启动。\n");
        Message rejected = Message.obtain(null, ProgramRunProtocol.FINISHED);
        rejected.setData(data);
        try { client.send(rejected); } catch (RemoteException gone) { }
    }

    private void begin(Messenger client, String sessionToken, final Bundle data) {
        // 清单错误绝不能让整进程终止操作在 IDE 进程里执行。
        // A manifest error must never make process-wide termination run in the IDE process.
        int idePid = data.getInt(ProgramRunProtocol.OWNER_PID);
        if (client == null || sessionToken == null || sessionToken.length() < 16
                || idePid <= 0 || idePid == Process.myPid()) return;
        started = true;
        runnerProcess = true;
        owner = client;
        ownerBinder = client.getBinder();
        token = sessionToken;
        try { ownerBinder.linkToDeath(ownerDeath, 0); }
        catch (RemoteException deadOwner) { terminateProcess(); return; }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try { Api30.recordSession(this, token); } catch (RuntimeException unavailable) { }
        }
        events.processStarted();
        exitHook = new Thread(new Runnable() {
            @Override public void run() { events.drainForExit(700); }
        }, "jide-runner-exit-output");
        try { Runtime.getRuntime().addShutdownHook(exitHook); }
        catch (Throwable unsupported) { exitHook = null; }
        delivery = new Thread(new Runnable() {
            @Override public void run() { deliver(); }
        }, "jide-runner-events");
        delivery.setDaemon(true);
        delivery.start();
        runtime = new Thread(new Runnable() {
            @Override public void run() {
                JavaToolchain.Step result;
                try {
                    ProgramVmOptions.apply(data.getString(ProgramRunProtocol.VM_OPTIONS));
                    String opt = data.getString(ProgramRunProtocol.OPT);
                    result = JavaToolchain.runDexPathStreaming(data.getString(ProgramRunProtocol.DEX),
                            opt == null ? null : new File(opt), data.getString(ProgramRunProtocol.MAIN),
                            data.getStringArray(ProgramRunProtocol.ARGS), new JavaToolchain.RuntimeListener() {
                        @Override public boolean onStarted() {
                            if (stopping || destroyed) return false;
                            ready = true;
                            return events.ready();
                        }
                        @Override public void onOutput(String text) throws IOException { events.append(text); }
                        @Override public void onCompleting() {
                            executionFinished = true;
                            ready = false;
                            if (stopping || destroyed) return;
                            notifyExecutionFinished();
                            events.quiesceOutput(Thread.currentThread());
                        }
                    });
                } catch (Throwable exception) {
                    java.io.StringWriter trace = new java.io.StringWriter();
                    exception.printStackTrace(new java.io.PrintWriter(trace));
                    String failure = JavaToolchain.runtimeTail(trace.toString(), 16384);
                    events.finish(false, failure, "运行失败。\n" + failure);
                    return;
                }
                events.finish(result.stopped, result.ok || result.stopped ? null
                                : JavaToolchain.runtimeTail(result.log, 16384),
                        result.log);
            }
        }, "jide-runner-session");
        runtime.start();
    }

    private void stopProgram() {
        if (stopping) return;
        stopping = true;
        ready = false;
        events.stop();
        ProgramRun.requestStop();
        commands.postDelayed(killTimeout, 350);
    }

    /**
     * 发布生命周期状态时，不等待输出/输入事件的 ACK。
     * Publish lifecycle state without waiting for an output/input event's ACK.
     */
    private void notifyExecutionFinished() {
        Bundle data = new Bundle();
        data.putString(ProgramRunProtocol.TOKEN, token);
        data.putInt(ProgramRunProtocol.RUNNER_PID, Process.myPid());
        Message message = Message.obtain(null, ProgramRunProtocol.EXECUTION_FINISHED);
        message.setData(data);
        // 这条通知失败时，缓冲区仍会发出带序号的完成事件。
        // The buffer still sends the sequenced completion event if this notification fails.
        try { owner.send(message); }
        catch (RemoteException | RuntimeException unavailable) { }
    }

    /**
     * 同一时刻只允许一个事件处于 Binder/UI 中。UI 回调后才 ACK，形成真实背压。
     * One event in Binder/UI at a time; UI ACKs after the callback, giving real backpressure.
     */
    private void deliver() {
        long sequence = 0;
        try {
            while (!destroyed) {
                ProgramEventBuffer.Event event = events.take();
                if (event == null) return;
                Bundle data = new Bundle();
                data.putString(ProgramRunProtocol.TOKEN, token);
                data.putInt(ProgramRunProtocol.RUNNER_PID, Process.myPid());
                data.putLong(ProgramRunProtocol.SEQUENCE, ++sequence);
                if (event.text != null) data.putString(ProgramRunProtocol.TEXT, event.text);
                data.putLong(ProgramRunProtocol.REQUEST, event.request);
                data.putBoolean(ProgramRunProtocol.ACCEPTED, event.accepted);
                data.putBoolean(ProgramRunProtocol.STOPPED, event.stopped);
                if (event.error != null) data.putString(ProgramRunProtocol.ERROR, event.error);
                if (event.log != null) data.putString(ProgramRunProtocol.LOG,
                        JavaToolchain.runtimeTail(event.log, 32 * 1024));
                Message message = Message.obtain(null, event.what);
                message.setData(data);
                synchronized (ackLock) { awaitingAck = sequence; }
                owner.send(message);
                synchronized (ackLock) {
                    while (!destroyed && awaitingAck != 0) ackLock.wait();
                }
                events.delivered(event);
                if (event.what == ProgramRunProtocol.FINISHED) { terminateProcess(); return; }
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (RemoteException ownerGone) { }
        finally { if (!destroyed && events.isAborted()) terminateProcess(); }
        terminateProcess();
    }

    private void terminateProcess() {
        if (destroyed) return;
        destroyed = true;
        stopping = true;
        events.abort();
        synchronized (ackLock) { ackLock.notifyAll(); }
        if (ownerBinder != null) {
            try { ownerBinder.unlinkToDeath(ownerDeath, 0); } catch (Throwable ignored) { }
        }
        // killProcess 会跳过 shutdown hook，顽固的守护线程/hook 也无法拖延 Stop 或销毁。
        // killProcess skips shutdown hooks, so no stubborn hook can delay Stop or destruction.
        if (runnerProcess) Process.killProcess(Process.myPid());
    }

    private static final class Api30 {
        static void recordSession(Service service, String token) {
            android.app.ActivityManager manager = (android.app.ActivityManager)
                    service.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (manager != null) manager.setProcessStateSummary(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
