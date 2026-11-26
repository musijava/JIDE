package com.jide.app.editor;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class Formatter {
    private Formatter() { }

    static final class Change {
        final int offset, length;
        final String text;
        Change(int offset, int length, String text) {
            this.offset = offset; this.length = length; this.text = text;
        }
    }

    public static String[] format(String[] lines, CodeStyle style, boolean javaSyntax) {
        Result result = formatDocument(lines, style, javaSyntax);
        return result == null ? null : result.lines;
    }

    public static final class Result {
        public final String[] lines;
        public final boolean changed;
        private final String[] original;
        private final int[] originalStarts, outputStarts;
        private final List<Change> changes;
        private final boolean indentationOnly;

        private Result(String[] original, String[] lines,
                List<Change> changes, boolean indentationOnly) {
            this.original = original.clone();
            this.lines = lines;
            this.changes = changes;
            this.indentationOnly = indentationOnly;
            this.originalStarts = lineStarts(original);
            this.outputStarts = lineStarts(lines);
            this.changed = !Arrays.equals(original, lines);
        }

        public int[] mapCaret(int oldLine, int oldCol) {
            if (original.length == 0) return new int[] {0, 0};
            int row = Math.max(0, Math.min(oldLine, original.length - 1));
            int col = Math.max(0, Math.min(oldCol, original[row].length()));
            if (!changed) return new int[] {row, col};
            if (indentationOnly) {
                return new int[] {row, mapCaretColumn(original[row], lines[row], col)};
            }
            int offset = originalStarts[row] + col;
            int delta = 0;
            for (Change edit : changes) {
                if (offset < edit.offset) break;
                // 正好落在插入边界上的 token 跟随它被插入的空白。
                // A token at an insertion boundary follows its inserted whitespace.
                if (offset < edit.offset + edit.length) {
                    return positionAt(edit.offset + delta + edit.text.length());
                }
                delta += edit.text.length() - edit.length;
            }
            return positionAt(offset + delta);
        }

        private int[] positionAt(int offset) {
            int row = Arrays.binarySearch(outputStarts, offset);
            if (row < 0) row = -row - 2;
            row = Math.max(0, Math.min(row, lines.length - 1));
            return new int[] {row, Math.max(0, Math.min(offset - outputStarts[row],
                    lines[row].length()))};
        }
    }

    /**
     * 格式化整个文档，同时保留它的源 token。
     * Format the entire document while preserving its source tokens.
     */
    public static Result formatDocument(String[] lines, CodeStyle style, boolean javaSyntax) {
        if (lines == null) return null;
        if (lines.length == 0) {
            return new Result(lines, lines.clone(), Collections.<Change>emptyList(), false);
        }
        if (style == null) style = new CodeStyle();
        if (!javaSyntax) {
            return new Result(lines, IndentFormatter.reindent(lines, style, false),
                    Collections.<Change>emptyList(), true);
        }
        String source = join(lines);
        List<Change> edits = JdtFormatter.edits(source, style);
        if (edits == null || edits.isEmpty()) {
            return new Result(lines, lines.clone(), Collections.<Change>emptyList(), false);
        }
        Collections.sort(edits, new Comparator<Change>() {
            @Override public int compare(Change left, Change right) {
                return Integer.compare(left.offset, right.offset);
            }
        });
        StringBuilder output = new StringBuilder();
        int cursor = 0;
        for (Change edit : edits) {
            int end = edit.offset + edit.length;
            if (edit.offset < cursor || end < edit.offset || end > source.length()) {
                // 绝不改动源 token，也不部分应用一棵无效的编辑树。
                // Never change source tokens or partially apply an invalid edit tree.
                return new Result(lines, lines.clone(), Collections.<Change>emptyList(), false);
            }
            output.append(source, cursor, edit.offset).append(edit.text);
            cursor = end;
        }
        output.append(source, cursor, source.length());
        String formatted = output.toString();
        if (!JdtFormatter.preservesTokens(source, formatted, style)) {
            return new Result(lines, lines.clone(), Collections.<Change>emptyList(), false);
        }
        return new Result(lines, formatted.split("\n", -1), edits, false);
    }

    private static int[] lineStarts(String[] lines) {
        int[] starts = new int[lines.length];
        for (int i = 1; i < lines.length; i++) {
            starts[i] = starts[i - 1] + lines[i - 1].length() + 1;
        }
        return starts;
    }

    private static String join(String[] lines) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) text.append('\n');
            text.append(lines[i]);
        }
        return text.toString();
    }

    /**
     * 供单独的“仅缩进”动作使用的旧映射。
     * Legacy mapping for the separate indentation-only action.
     */
    public static int mapCaretColumn(CharSequence oldLine, CharSequence newLine, int oldCol) {
        int col = Math.max(0, Math.min(oldCol, oldLine.length()));
        int nonBlank = 0;
        for (int i = 0; i < col; i++) {
            if (!Character.isWhitespace(oldLine.charAt(i))) nonBlank++;
        }
        if (nonBlank == 0) {
            int i = 0;
            while (i < newLine.length() && Character.isWhitespace(newLine.charAt(i))) i++;
            return i;
        }
        int seen = 0;
        for (int i = 0; i < newLine.length(); i++) {
            if (!Character.isWhitespace(newLine.charAt(i)) && ++seen == nonBlank) return i + 1;
        }
        return newLine.length();
    }
}
