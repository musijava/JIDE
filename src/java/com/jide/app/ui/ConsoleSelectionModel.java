package com.jide.app.ui;

public final class ConsoleSelectionModel {
    private int anchor, moving;
    private boolean dragging;
    public void begin(int start, int end, boolean leading) {
        anchor = leading ? Math.max(start, end) : Math.min(start, end);
        moving = leading ? Math.min(start, end) : Math.max(start, end);
        dragging = true;
    }
    public void move(int offset, CharSequence text) {
        if (!dragging) return;
        int length = text == null ? 0 : text.length();
        moving = Math.max(0, Math.min(length, offset));
        if (moving > 0 && moving < length && Character.isLowSurrogate(text.charAt(moving))
                && Character.isHighSurrogate(text.charAt(moving - 1))) moving--;
        anchor = Math.max(0, Math.min(length, anchor));
    }
    public void end() { dragging = false; }
    public void rebase(int start, int removed, int inserted) {
        if (!dragging) return;
        anchor = shifted(anchor, start, removed, inserted);
        moving = shifted(moving, start, removed, inserted);
    }
    private static int shifted(int offset, int start, int removed, int inserted) {
        if (offset < start) return offset;
        if (offset >= start + removed) return offset + inserted - removed;
        return start + Math.min(inserted, offset - start);
    }
    public boolean dragging() { return dragging; }
    public int movingOffset() { return moving; }
    public int start() { return Math.min(anchor, moving); }
    public int endOffset() { return Math.max(anchor, moving); }
    public static int[] wordRange(CharSequence text, int offset) {
        int length = text == null ? 0 : text.length();
        if (length == 0) return new int[] {0, 0};
        int position = Math.max(0, Math.min(length - 1, offset));
        if (position > 0 && Character.isLowSurrogate(text.charAt(position))) position--;
        boolean word = Character.isJavaIdentifierPart(Character.codePointAt(text, position));
        int start = position, end = position + Character.charCount(Character.codePointAt(text, position));
        if (word) {
            while (start > 0 && Character.isJavaIdentifierPart(Character.codePointBefore(text, start)))
                start -= Character.charCount(Character.codePointBefore(text, start));
            while (end < length && Character.isJavaIdentifierPart(Character.codePointAt(text, end)))
                end += Character.charCount(Character.codePointAt(text, end));
        }
        return new int[] {start, end};
    }
}
