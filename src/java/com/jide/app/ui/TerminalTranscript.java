package com.jide.app.ui;

public final class TerminalTranscript {
    public static final class Change {
        public final int start, length, rows;
        public final String suffix;
        private Change(int start, int length, int rows, String suffix) {
            this.start = start; this.length = length; this.rows = rows; this.suffix = suffix;
        }
    }
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder control = new StringBuilder();
    private int cursor, escape, newlines, dirty = Integer.MAX_VALUE;
    private int cachedLineStart, cachedLineEnd;
    private boolean oscEscape;
    private char pendingSurrogate;

    public String snapshot() { return text.toString(); }
    public int length() { return text.length(); }
    public int visibleRows() { return text.length() == 0 ? 0 : newlines + 1; }
    public int newlineCount() { return newlines; }
    public Change takeChange() {
        if (dirty == Integer.MAX_VALUE) return null;
        int start = Math.min(dirty, text.length());
        if (start > 0 && start < text.length() && Character.isLowSurrogate(text.charAt(start))) start--;
        Change change = new Change(start, text.length(), visibleRows(), text.substring(start));
        dirty = Integer.MAX_VALUE;
        return change;
    }
    private void changed(int from) { dirty = Math.min(dirty, from); }

    public void restore(String snapshot) {
        clear();
        if (snapshot != null) { text.append(snapshot); newlines = countNewlines(snapshot); }
        cursor = text.length(); cachedLineStart = -1; cachedLineEnd = cursor;
    }
    public void clear() {
        text.setLength(0); control.setLength(0);
        cursor = escape = newlines = 0; dirty = 0;
        cachedLineStart = cachedLineEnd = 0;
        oscEscape = false; pendingSurrogate = 0;
    }

    /**
     * 普通文本段一次性追加或替换；控制序列与 Unicode 状态会跨越数据块边界。
     * Ordinary runs are appended/replaced once;
     * controls and Unicode state cross chunk boundaries.
     */
    public void append(String chunk) {
        if (chunk == null) return;
        for (int i = 0; i < chunk.length();) {
            char c = chunk.charAt(i);
            if (pendingSurrogate != 0) {
                if (Character.isLowSurrogate(c)) {
                    put(new String(new char[] { pendingSurrogate, c }), 0, 2);
                    pendingSurrogate = 0; i++; continue;
                }
                put("\uFFFD", 0, 1); pendingSurrogate = 0;
            }
            if (escape == 3) {
                if (c == 7 || (oscEscape && c == '\\')) { escape = 0; oscEscape = false; }
                else oscEscape = c == 27;
                i++; continue;
            }
            if (escape == 1) {
                escape = c == '[' ? 2 : c == ']' ? 3 : 0;
                control.setLength(0); i++; continue;
            }
            if (escape == 2) {
                if (c >= '@' && c <= '~') {
                    applyControl(c); control.setLength(0); escape = 0;
                } else if (control.length() < 128) control.append(c);
                else { control.setLength(0); escape = 0; }
                i++; continue;
            }
            if (c == 27) { escape = 1; i++; continue; }
            if (c == '\r') { cursor = lineStart(); i++; continue; }
            if (c == '\n') {
                cursor = lineEnd();
                if (cursor == text.length()) { changed(cursor); text.append('\n'); newlines++; }
                cursor++; cachedLineStart = cursor; cachedLineEnd = -1; i++; continue;
            }
            if (c == '\b') {
                int start = lineStart();
                if (cursor > start) cursor = Character.offsetByCodePoints(text, cursor, -1);
                i++; continue;
            }
            if (c == '\t') {
                int spaces = 8 - Character.codePointCount(text, lineStart(), cursor) % 8;
                put("        ", 0, spaces); i++; continue;
            }
            if (c < 32 || c == 127) { i++; continue; }
            int begin = i;
            while (i < chunk.length()) {
                c = chunk.charAt(i);
                if (c < 32 || c == 127) break;
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 == chunk.length()) break;
                    if (Character.isLowSurrogate(chunk.charAt(i + 1))) { i += 2; continue; }
                }
                i++;
            }
            if (i > begin) put(chunk, begin, i);
            if (i < chunk.length() && Character.isHighSurrogate(chunk.charAt(i))
                    && i + 1 == chunk.length()) { pendingSurrogate = chunk.charAt(i); i++; }
        }
    }

    /**
     * 已接受的输入先于其响应回显，与终端的 CR 光标无关。
     * Accepted input is echoed before its response, independently of the terminal's CR cursor.
     */
    public void appendInput(String input) {
        if (input == null || input.isEmpty()) return;
        changed(text.length()); text.append(input); newlines += countNewlines(input);
        cursor = text.length(); cachedLineStart = -1; cachedLineEnd = cursor;
    }

    private void put(String value, int start, int end) {
        changed(cursor);
        if (cursor == text.length()) {
            text.append(value, start, end);
            if (cachedLineEnd >= 0) cachedLineEnd += end - start;
            cursor += end - start;
            return;
        }
        int oldEnd = cursor, lineEnd = lineEnd();
        for (int i = start; i < end && oldEnd < lineEnd;) {
            i += Character.charCount(Character.codePointAt(value, i));
            oldEnd = Character.offsetByCodePoints(text, oldEnd, 1);
        }
        text.replace(cursor, oldEnd, value.substring(start, end));
        cachedLineEnd = lineEnd + end - start - (oldEnd - cursor);
        cursor += end - start;
    }
    private int lineStart() {
        if (cachedLineStart < 0) cachedLineStart = text.lastIndexOf("\n", Math.max(-1, cursor - 1)) + 1;
        return cachedLineStart;
    }
    private int lineEnd() {
        if (cachedLineEnd >= 0) return cachedLineEnd;
        int end = text.indexOf("\n", cursor);
        cachedLineEnd = end < 0 ? text.length() : end;
        return cachedLineEnd;
    }
    private static int countNewlines(String value) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) == '\n') count++;
        return count;
    }
    private void applyControl(char command) {
        int mode = 0;
        try {
            String first = control.toString().split(";", -1)[0];
            if (!first.isEmpty()) mode = Integer.parseInt(first);
        } catch (NumberFormatException ignored) { return; }
        if (command == 'K') {
            int start = lineStart(), end = lineEnd();
            changed(mode == 0 ? cursor : start);
            if (mode == 0) { text.delete(cursor, end); cachedLineEnd = cursor; }
            else if (mode == 1) {
                int inclusiveEnd = cursor < end ? Character.offsetByCodePoints(text, cursor, 1) : end;
                for (int i = start; i < inclusiveEnd; i++) text.setCharAt(i, ' ');
            } else if (mode == 2) {
                int column = cursor - start;
                text.delete(start, end);
                for (int i = 0; i < column; i++) text.insert(start + i, ' ');
                cursor = start + column;
                cachedLineEnd = cursor;
            }
        } else if (command == 'J' && (mode == 2 || mode == 3)) {
            text.setLength(0); cursor = newlines = 0; changed(0);
            cachedLineStart = cachedLineEnd = 0;
        }
        // SGR 颜色与不支持的 cursor 控制序列被消费掉，不会以乱码出现。
        // SGR colors and unsupported cursor controls are consumed instead of appearing as garbage.
    }
}
