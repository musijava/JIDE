package com.jide.app.toolchain;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import com.jide.app.diagnostics.CrashReports;
import java.util.List;

final class ProgramExitDiagnostics {
    static final class Result {
        final String error, log;
        Result(String detail, boolean success) { error = success ? null : detail; log = detail + "\n"; }
    }

    private static final class Exit {
        int reason, status, pid;
        String description;
    }

    static Result collect(Context context, int pid, long startedAt, long endedAt) {
        return collect(context, pid, startedAt, endedAt, null);
    }

    static Result collect(Context context, int pid, long startedAt, long endedAt, String session) {
        return collect(context, pid, startedAt, endedAt, session, false);
    }

    static Result collect(Context context, int pid, long startedAt, long endedAt, String session,
                          boolean executionCompletedBeforeExit) {
        String process = context.getPackageName() + ":runner";
        String crash = null, queryFailure = null;
        Exit exit = null;
        // Android 可能在投递 Binder 死亡后再过片刻才发布退出记录。
        // Android may publish its exit record shortly after delivering Binder death.
        for (int attempt = 0; attempt < 7; attempt++) {
            crash = CrashReports.readProcessReport(context.getFilesDir(), process, context.getPackageName(),
                    pid, startedAt, endedAt);
            if (Build.VERSION.SDK_INT >= 30) {
                try { exit = Api30.find(context, process, pid, startedAt, endedAt, session); }
                catch (RuntimeException unavailable) { queryFailure = unavailable.toString(); }
            }
            if (exit != null || crash != null || Build.VERSION.SDK_INT < 30 || queryFailure != null) break;
            if (attempt < 6) {
                try { Thread.sleep(200); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
            }
        }
        StringBuilder detail = new StringBuilder();
        if (exit != null) {
            if (executionCompletedBeforeExit && exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY) {
                detail.append("程序执行已结束，运行进程在交付最后结果前被系统回收。\n");
            } else {
                detail.append("运行进程已结束。\n");
            }
            detail.append("原因: ").append(reason(exit.reason)).append('\n');
            detail.append("进程 PID: ").append(exit.pid).append('\n');
            if (exit.reason == ApplicationExitInfo.REASON_EXIT_SELF) {
                detail.append("退出码: ").append(exit.status).append('\n');
            } else if (exit.reason == ApplicationExitInfo.REASON_SIGNALED
                    || exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                detail.append("终止信号: ").append(signal(exit.status)).append('\n');
            }
            if (exit.description != null && !exit.description.trim().isEmpty())
                detail.append("系统说明: ").append(limit(exit.description, 4096)).append('\n');
        } else {
            detail.append("运行进程意外结束。\n");
            if (pid > 0) detail.append("进程 PID: ").append(pid).append('\n');
            if (Build.VERSION.SDK_INT < 30) detail.append("当前 Android 版本不支持查询系统进程退出记录。\n");
            else if (queryFailure != null) detail.append("系统退出记录读取失败: ")
                    .append(limit(queryFailure, 1024)).append('\n');
            else detail.append("系统尚未提供本次运行的退出记录。\n");
        }
        if (crash != null) detail.append("\n运行进程崩溃报告:\n").append(limit(crash, 32 * 1024)).append('\n');
        else if (exit == null) detail.append("未找到本次运行的崩溃报告，无法确定具体终止原因。\n");
        detail.append("已保留接收到的控制台输出。");
        return new Result(detail.toString(), crash == null && exit != null
                && exit.reason == ApplicationExitInfo.REASON_EXIT_SELF && exit.status == 0);
    }

    static String reason(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF: return "程序主动退出";
            case ApplicationExitInfo.REASON_SIGNALED: return "进程被信号终止";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "系统内存不足，运行进程被回收";
            case ApplicationExitInfo.REASON_CRASH: return "Java 未捕获异常";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "原生代码崩溃";
            case ApplicationExitInfo.REASON_ANR: return "运行进程无响应";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "运行进程初始化失败";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "应用权限发生变化";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "资源使用超出系统限制";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "进程被用户或系统停止";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "用户会话已停止";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "依赖进程已结束";
            case ApplicationExitInfo.REASON_OTHER: return "其他系统原因";
            default: return "系统未说明原因 (" + reason + ")";
        }
    }

    private static String signal(int status) {
        String name;
        switch (status) {
            case 6: name = "SIGABRT"; break;
            case 9: name = "SIGKILL"; break;
            case 11: name = "SIGSEGV"; break;
            case 15: name = "SIGTERM"; break;
            default: return Integer.toString(status);
        }
        return name + " (" + status + ")";
    }

    private static String limit(String value, int maximum) {
        if (value.length() <= maximum) return value;
        int head = maximum * 3 / 4, tail = value.length() - maximum / 4;
        if (Character.isHighSurrogate(value.charAt(head - 1))) head--;
        if (Character.isLowSurrogate(value.charAt(tail))) tail++;
        return value.substring(0, head) + "\n[中间内容已省略]\n" + value.substring(tail);
    }

    /**
     * 在 Android 5–10 上把新增的框架类型挡在 API 门控之后。
     * Keep new framework types behind the API gate on Android 5–10.
     */
    private static final class Api30 {
        static Exit find(Context context, String process, int pid, long startedAt, long endedAt, String session) {
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) return null;
            List<ApplicationExitInfo> records = manager.getHistoricalProcessExitReasons(
                    context.getPackageName(), pid, 16);
            ApplicationExitInfo latest = null;
            if (records != null) for (ApplicationExitInfo record : records) {
                byte[] summary = record == null ? null : record.getProcessStateSummary();
                boolean identified = session != null && summary != null && summary.length != 0;
                if (identified && !java.util.Arrays.equals(summary,
                        session.getBytes(java.nio.charset.StandardCharsets.UTF_8))) continue;
                // 系统记账可能在 Binder 死亡之后才完成。
                // 只有会话完全匹配才允许这点小延迟；仅凭 PID/时间的回退绝不借用更晚的一次运行。
                // System bookkeeping can finish after Binder death. Only an exact session match
                // permits that small delay; PID/time-only fallbacks never borrow a later run.
                long latestTime = identified ? endedAt + 2000 : endedAt;
                if (record == null || !process.equals(record.getProcessName())
                        || (pid > 0 && record.getPid() != pid) || record.getTimestamp() < startedAt
                        || record.getTimestamp() > latestTime) continue;
                if (latest == null || record.getTimestamp() > latest.getTimestamp()) latest = record;
            }
            if (latest == null) return null;
            Exit exit = new Exit();
            exit.reason = latest.getReason(); exit.status = latest.getStatus(); exit.pid = latest.getPid();
            exit.description = latest.getDescription();
            return exit;
        }
    }
}
