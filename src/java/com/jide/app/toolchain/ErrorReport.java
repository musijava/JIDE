package com.jide.app.toolchain;

public final class ErrorReport {

    private ErrorReport() { }

    /**
     * ECJ 汇总行 "错误=N" 里的 N；没有这行就返回 0。
     * The N in the ECJ summary line "错误=N"; 0 when that line is missing.
     */
    public static int errors(String log) {
        if (log == null) return 0;
        int i = log.indexOf("错误=");
        if (i < 0) return 0;
        int j = i + "错误=".length();
        int k = j;
        while (k < log.length() && Character.isDigit(log.charAt(k))) k++;
        try {
            return Integer.parseInt(log.substring(j, k));
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 编译错误明细：兼容旧日志“第N行”与带路径的新日志“path/File.java:第N行”。
     * Compile error detail lines: accepts both the bare "第N行" and the pathed "path/File.java:第N行".
     */
    private static boolean isErrorLine(String line) {
        String text = line.trim();
        return text.startsWith("第") || text.indexOf(":第") > 0
                || text.indexOf(":写 class 失败:") > 0;
    }

    /**
     * 日志里错误明细的总条数。
     * Total number of error detail lines in the log.
     */
    public static int errorLines(String log) {
        if (log == null) return 0;
        int n = 0;
        String[] lines = log.split("\n");
        for (int i = 0; i < lines.length; i++) {
            if (isErrorLine(lines[i])) n++;
        }
        return n;
    }

    /**
     * 前 max 条错误行拼成一段（每条一行，已去首尾空白）；调用方自己补“……还有 N 个”。
     * Joins the first max error lines into one block, one per line and trimmed.
     * The caller adds the "…还有 N 个" note itself.
     */
    public static String digest(String log, int max) {
        StringBuilder sb = new StringBuilder();
        if (log == null) return "";
        String[] lines = log.split("\n");
        int n = 0;
        for (int i = 0; i < lines.length && n < max; i++) {
            String t = lines[i].trim();
            if (!isErrorLine(t)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
            n++;
        }
        return sb.toString();
    }

    /**
     * 日志的前 n 行（弹窗里只给关键信息，完整日志在 Download/jide-run.txt）。
     * The first n log lines; the dialog shows only the key information and the full log
     * lives in Download/jide-run.txt.
     */
    public static String firstLines(String log, int n) {
        if (log == null) return "";
        String[] lines = log.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length && i < n; i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }
}
