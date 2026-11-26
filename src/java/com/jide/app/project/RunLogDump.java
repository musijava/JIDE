package com.jide.app.project;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileWriter;

public final class RunLogDump {

    /**
     * 固定的取证文件名(用户与主机侧都按它找)。
     * Fixed diagnostics file name that both the app and the host side look for.
     */
    public static final String FILE_NAME = "jide-run.txt";

    /**
     * 覆盖写入运行日志(自动带一行时间戳头, 与崩溃日志同格式); 失败返回 false。
     * 返回 false 时不打断运行 —— 取证通道写不进去(没给存储权限等)不该让程序跑不起来。
     * Writes the run log in full, prefixed with one timestamp line in the crash-log format;
     * returns false on failure. A false result never interrupts the run: a diagnostics
     * channel that cannot be written (missing storage permission, for instance) must not
     * stop the app.
     */
    public static boolean write(Context ctx, String text) {
        try {
            File f = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), FILE_NAME);
            FileWriter fw = new FileWriter(f, false);
            fw.write("==== " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",
                    java.util.Locale.US).format(new java.util.Date()) + " ====\n");
            fw.write(text == null ? "" : text);
            fw.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private RunLogDump() { }
}
