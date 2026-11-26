package com.jide.app.editor;

public final class TapGesture {

    /**
     * 判定结果。
     * Classification result.
     */
    // 与上次点击无关: 按单击处理
    // Unrelated to the previous tap: handled as a single tap.
    public static final int NONE = 0;
    public static final int DOUBLE = 1;    // 双击: 选中该词 / Double tap: select the word.

    private TapGesture() { }

    /**
     * @param now 本次抬手的 uptime(ms) / Uptime of this lift-up in ms.
     * @param lastUpTime 上次抬手的 uptime(ms); 0 表示"没有上一次" / Previous lift-up uptime in ms; 0 means none.
     * @param x,y 本次坐标 / Current coordinates.
     * @param lastX,lastY 上次坐标 / Previous coordinates.
     * @param line,col 本次命中的行/列 / Line and column hit by this lift-up.
     * @param lastLine 上次命中行 / Line hit by the previous lift-up.
     * @param wordStart,wordEnd 上次点击所在词区间 [start, end] / Word range of the previous tap.
     * @param timeoutMs 双击超时 / Double-tap timeout.
     * @param slopPx 位置容差 / Position tolerance.
     */
    public static int classify(long now, long lastUpTime, float x, float y, float lastX,
            float lastY, int line, int col, int lastLine, int wordStart, int wordEnd,
            int timeoutMs, float slopPx) {
        if (lastUpTime <= 0) return NONE;                       // 没有上一次点击 / No previous tap.
        // 超时: 间隔久了只算单击
        // Timeout: a longer interval counts as a single tap.
        if (now - lastUpTime >= timeoutMs) return NONE;
        if (Math.abs(x - lastX) > slopPx) return NONE;
        if (Math.abs(y - lastY) > slopPx) return NONE;
        if (line != lastLine) return NONE;
        // 两次要落在同一个词上
        // Both taps must land on the same word.
        if (col < wordStart || col > wordEnd) return NONE;
        return DOUBLE;
    }
}
