package com.jide.app.editor;

import com.jide.app.lang.JavaHighlighter;
import com.jide.app.lang.LanguageSpec;
import com.jide.app.lang.RuleHighlighter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class EditorStructure {
    public static final class GuideIndex {
        private final ArrayList<int[]> sorted;
        private final int[] maxEnd;
        private final Set<Integer> boundaries = new HashSet<>();

        public GuideIndex(List<int[]> guides) {
            sorted = new ArrayList<>(guides);
            for (int[] guide : guides) {
                boundaries.add(guide[0]);
                boundaries.add(guide[1]);
            }
            Collections.sort(sorted, Comparator.comparingInt(guide -> guide[0]));
            maxEnd = new int[sorted.size()];
            index(0, sorted.size());
        }

        public boolean isBoundary(int line) { return boundaries.contains(line); }

        private int index(int start, int end) {
            if (start == end) return -1;
            int mid = (start + end) >>> 1;
            return maxEnd[mid] = Math.max(sorted.get(mid)[1],
                    Math.max(index(start, mid), index(mid + 1, end)));
        }

        public List<int[]> crossing(int first, int last) {
            ArrayList<int[]> result = new ArrayList<>();
            collect(0, sorted.size(), first, last, result);
            return result;
        }

        private void collect(int start, int end, int first, int last, List<int[]> result) {
            if (start == end) return;
            int mid = (start + end) >>> 1;
            if (maxEnd[mid] <= first) return;
            collect(start, mid, first, last, result);
            int[] guide = sorted.get(mid);
            if (guide[0] >= last) return;
            if (guide[1] > first) result.add(guide);
            collect(mid + 1, end, first, last, result);
        }
    }

    public final List<int[]> folds = new ArrayList<>();
    public final List<int[]> guides = new ArrayList<>();
    public GuideIndex guideIndex;
    private final List<? extends CharSequence> lines;
    private final List<JavaHighlighter.LineTokens> tokens = new ArrayList<>();
    private final int tabSize;
    private final LatestAnalysisWorker.Cancel cancel;

    private EditorStructure(List<? extends CharSequence> lines, int tabSize,
            LatestAnalysisWorker.Cancel cancel) {
        this.lines = lines;
        this.tabSize = tabSize;
        this.cancel = cancel;
    }

    public static EditorStructure scan(List<? extends CharSequence> lines, LanguageSpec language,
            int tabSize, boolean guides, LatestAnalysisWorker.Cancel cancel) {
        EditorStructure result = new EditorStructure(lines, tabSize, cancel);
        result.scan(language, guides);
        if (guides && (cancel == null || !cancel.isCancelled())) result.guideIndex = new GuideIndex(result.guides);
        return result;
    }

    private void scan(LanguageSpec language, boolean withGuides) {
        ArrayDeque<int[]> stack = new ArrayDeque<>();
        int state = RuleHighlighter.STATE_NORMAL;
        JavaHighlighter.Token[] scratch = null;
        for (int line = 0; line < lines.size(); line++) {
            if (cancel != null && cancel.isCancelled()) return;
            CharSequence text = lines.get(line);
            JavaHighlighter.LineTokens entry = RuleHighlighter.highlightState(text, state, scratch, language);
            state = entry.endState;
            if (withGuides) tokens.add(entry);
            else scratch = entry.tokens;
            for (int col = 0; col < text.length(); col++) {
                char ch = text.charAt(col);
                if ((ch != '{' && ch != '}') || isSkippable(entry, col)) continue;
                if (ch == '{') stack.push(new int[] { line, col });
                else if (!stack.isEmpty()) {
                    int[] open = stack.pop();
                    if (open[0] < line) {
                        folds.add(new int[] { open[0], line });
                        if (withGuides) addBlockGuide(open[0], open[1], line, col);
                    }
                }
            }
        }
        tokens.clear();
    }

    private int indentWidth(CharSequence line, int end) {
        int width = 0;
        for (int i = 0; i < end; i++)
            width += line.charAt(i) == '\t' ? tabSize - width % tabSize : 1;
        return width;
    }

    private static boolean isSkippable(JavaHighlighter.LineTokens entry, int column) {
        return RuleHighlighter.isNonCodeAtColumn(entry.tokens, entry.count, column);
    }

    /**
     * 使用与源码对齐的缩进，包括条件折成更多行的头部。
     * Use aligned source indentation, including headers whose condition wraps onto more lines.
     */
    private void addBlockGuide(int openLine, int openCol, int closeLine, int closeCol) {
        CharSequence closing = lines.get(closeLine);
        for (int c = 0; c < closeCol; c++) {
            if (closing.charAt(c) != ' ' && closing.charAt(c) != '\t') return;
        }
        int column = indentWidth(closing, closeCol);
        for (int line = blockGuideHeaderLine(openLine, openCol); line >= 0; line--) {
            CharSequence text = lines.get(line);
            JavaHighlighter.LineTokens entry = tokens.get(line);
            int first = 0;
            while (first < text.length() && (Character.isWhitespace(text.charAt(first))
                    || isSkippable(entry, first))) first++;
            if (first == text.length()) continue;
            // 前导注释不算缩进，即使同一行后面还跟着一个 token。
            // Leading comments are not indentation, even if a token follows them on the same line.
            for (int c = 0; c < first; c++) {
                if (text.charAt(c) != ' ' && text.charAt(c) != '\t') return;
            }
            int indent = indentWidth(text, first);
            if (indent == column) {
                guides.add(new int[] { line, closeLine, first, closeCol });
                return;
            }
            if (indent < column) return;
            // 折行的头部可以跨越注释和括号表达式，但不能跨越另一个块。
            // A wrapped header may span comments and parenthesized expressions, not another block.
            for (int c = first; c < text.length(); c++) {
                char ch = text.charAt(c);
                if ((ch == '{' || ch == '}') && !isSkippable(entry, c)) {
                    if (line != openLine || ch != '{') return;
                }
            }
        }
    }

    private int blockGuideHeaderLine(int openLine, int openCol) {
        int depth = 0;
        boolean closing = false;
        for (int line = openLine; line >= 0; line--) {
            CharSequence text = lines.get(line);
            JavaHighlighter.LineTokens entry = tokens.get(line);
            for (int col = line == openLine ? openCol - 1 : text.length() - 1; col >= 0; col--) {
                char ch = text.charAt(col);
                if (Character.isWhitespace(ch) || isSkippable(entry, col)) continue;
                if (!closing) {
                    if (ch != ')') return openLine;
                    closing = true;
                }
                if (ch == ')') depth++;
                else if (ch == '(' && --depth == 0) return line;
            }
        }
        return openLine;
    }

}
