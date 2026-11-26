package com.jide.app.ui;

public final class ConsolePendingInput {
    public static final int MAX_VISIBLE_CHARS = 16384, MAX_VISIBLE_ROWS = 128;
    private final StringBuilder text = new StringBuilder();
    private int head, firstNewline = -1;

    public int length() { return text.length() - head; }
    public boolean isEmpty() { return length() == 0; }
    public boolean hasNewline() { return firstNewline >= head; }
    public String snapshot() { return text.substring(head); }
    public String visibleText(int start) { return text.substring(head + start); }

    public static int protectedTail(int visibleStart, int inFlightLength) {
        return Math.max(0, inFlightLength - visibleStart);
    }
    public static int pendingPosition(int displayPosition, int outputLength, int visibleStart) {
        return visibleStart + displayPosition - outputLength;
    }
    public static boolean isEditablePosition(int displayPosition, int outputLength, int visibleStart, int inFlightLength) {
        return displayPosition >= outputLength
                && pendingPosition(displayPosition, outputLength, visibleStart) >= Math.max(0, inFlightLength);
    }
    /**
     * 两端都必须属于尚未发送的输入，包括 ACK 先于渲染的那段时间窗口。
     * Both ends must belong to unsent input, including the ACK-before-render window.
     */
    public static boolean isEditableRange(int a, int b, int displayLength, int outputLength,
            int visibleStart, int inFlightLength, int pendingLength) {
        int start = Math.min(a, b), end = Math.max(a, b);
        if (start < 0 || start >= end || end > displayLength || start < outputLength) return false;
        int inputStart = pendingPosition(start, outputLength, visibleStart);
        int inputEnd = pendingPosition(end, outputLength, visibleStart);
        return inputStart >= Math.max(0, inFlightLength) && inputEnd <= pendingLength;
    }

    public static int selectionInWindow(int pendingPosition, int visibleStart, int visibleLength) {
        return Math.max(0, Math.min(visibleLength, pendingPosition - visibleStart));
    }

    public void restore(String value) {
        text.setLength(0); head = 0;
        if (value != null) text.append(value);
        firstNewline = text.indexOf("\n");
    }

    /**
     * 位置属于尚未消费的输入，从不属于输出，也不属于隐藏的已接受前缀。
     * Positions belong to the unconsumed input, never to output or a hidden accepted prefix.
     */
    public void replace(int start, int end, CharSequence value) {
        if (start < 0 || end < start || end > length()) throw new IndexOutOfBoundsException();
        int absolute = head + start;
        text.replace(absolute, head + end, value == null ? "" : value.toString());
        if (firstNewline < absolute && firstNewline >= head) return;
        firstNewline = text.indexOf("\n", absolute);
    }

    public String requestPrefix(boolean eof, int maximumChars) {
        if (!hasNewline() && !eof) return "";
        int end = Math.min(hasNewline() ? firstNewline + 1 : text.length(), head + Math.max(2, maximumChars));
        if (end < text.length() && end > head && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) end--;
        return text.substring(head, end);
    }

    /**
     * 把相邻的完整行合并为一个有界的传输请求；保留未完成的尾部。
     * Batch adjacent completed lines into one bounded transport request; preserve an unfinished tail.
     */
    public String requestBatch(boolean eof, int maximumChars) {
        if (!hasNewline() && !eof) return "";
        int end = Math.min(text.length(), head + Math.max(2, maximumChars));
        if (!eof && firstNewline < end) end = text.lastIndexOf("\n", end - 1) + 1;
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) end--;
        return text.substring(head, end);
    }

    /**
     * 被拒绝或过期的请求无法移除任何输入。已接受的前缀会推进偏移量。
     * A rejected or stale request cannot remove any input. Accepted prefixes advance one offset.
     */
    public boolean consume(String submitted) {
        if (submitted == null || submitted.length() > length()) return false;
        for (int i = 0; i < submitted.length(); i++)
            if (text.charAt(head + i) != submitted.charAt(i)) return false;
        head += submitted.length();
        if (firstNewline >= 0 && firstNewline < head) firstNewline = text.indexOf("\n", head);
        if (head > 4096 && head >= text.length() / 2) {
            text.delete(0, head);
            if (firstNewline >= 0) firstNewline -= head;
            head = 0;
        }
        return true;
    }

    /**
     * 保持最新的尾部可见；隐藏的前缀在收到确认前一直留在 FIFO 中。
     * Keep the newest tail visible; the hidden prefix remains in the FIFO until acknowledged.
     */
    public int visibleStart() {
        int start = Math.max(head, text.length() - MAX_VISIBLE_CHARS);
        int rows = 1;
        for (int i = text.length() - 1; i >= start; i--) {
            if (text.charAt(i) == '\n' && ++rows > MAX_VISIBLE_ROWS) { start = i + 1; break; }
        }
        if (start < text.length() && Character.isLowSurrogate(text.charAt(start))) start++;
        return start - head;
    }
}
