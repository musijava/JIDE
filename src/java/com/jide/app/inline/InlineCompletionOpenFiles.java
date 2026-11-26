package com.jide.app.inline;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

public final class InlineCompletionOpenFiles {
    private static final String KEYWORDS = " class interface enum record public private protected static final void "
            + "int long double float short byte boolean char return new this super if else for while try catch "
            + "throw throws null true false import package extends implements String Object var ";

    private InlineCompletionOpenFiles() { }

    public static String collect(Map<String, String> sources, String currentPath, String source, int caret,
            BooleanSupplier cancelled) {
        if (sources == null || sources.size() < 2 || cancelled.getAsBoolean()) return "";
        Set<String> focus = new LinkedHashSet<String>();
        String nearby = source.substring(Math.max(0, caret - 700), caret)
                + " " + source.substring(caret, Math.min(source.length(), caret + 200));
        for (int end = nearby.length(); end > 0 && focus.size() < 12;) {
            int point = nearby.codePointBefore(end);
            if (!Character.isJavaIdentifierPart(point)) { end -= Character.charCount(point); continue; }
            int start = end;
            while (start > 0 && Character.isJavaIdentifierPart(nearby.codePointBefore(start)))
                start -= Character.charCount(nearby.codePointBefore(start));
            String name = nearby.substring(start, end);
            if (name.length() >= 3 && Character.isJavaIdentifierStart(name.codePointAt(0))
                    && !KEYWORDS.contains(" " + name + " ")) focus.add(name);
            end = start;
        }
        if (focus.isEmpty()) return "";
        List<Snippet> snippets = new ArrayList<Snippet>();
        int files = 0;
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            if (cancelled.getAsBoolean() || files++ >= 16) break;
            String path = entry.getKey(), text = entry.getValue();
            if (path == null || path.equals(currentPath) || !path.endsWith(".java") || text == null) continue;
            String window = text.substring(0, Math.min(text.length(), 32768));
            int score = 0, anchor = -1;
            for (String name : focus) {
                int at = window.indexOf(name);
                while (at >= 0 && ((at > 0 && Character.isJavaIdentifierPart(window.codePointBefore(at)))
                        || (at + name.length() < window.length()
                        && Character.isJavaIdentifierPart(window.codePointAt(at + name.length())))))
                    at = window.indexOf(name, at + name.length());
                if (at >= 0) { score++; if (anchor < 0) anchor = at; }
            }
            if (anchor < 0) continue;
            int start = Math.max(0, anchor - 160), end = Math.min(window.length(), anchor + 480);
            // 优先取完整的源码行, 但不扩大这段有边界的摘录。
            // Prefer complete source lines without widening the bounded excerpt.
            if (start > 0) { int line = window.indexOf('\n', start); if (line >= 0 && line < anchor) start = line + 1; }
            if (end < window.length()) { int line = window.lastIndexOf('\n', end); if (line > anchor) end = line; }
            if (start > 0 && Character.isLowSurrogate(window.charAt(start))) start++;
            if (end > start && Character.isHighSurrogate(window.charAt(end - 1))) end--;
            String name = new File(path).getName().replace('\n', ' ').replace('\r', ' ');
            snippets.add(new Snippet(score, name, window.substring(start, end)));
        }
        snippets.sort(Comparator.comparingInt((Snippet value) -> -value.score).thenComparing(value -> value.name));
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < snippets.size() && i < 3 && !cancelled.getAsBoolean(); i++) {
            Snippet value = snippets.get(i);
            String excerpt = "\n" + InlineCompletionEvidence.OPEN_FILE + value.name + "\n" + value.text + "\n";
            if (result.length() + excerpt.length() <= 2200) result.append(excerpt);
        }
        return cancelled.getAsBoolean() ? "" : result.toString();
    }

    private static final class Snippet {
        final int score;
        final String name, text;
        Snippet(int score, String name, String text) { this.score = score; this.name = name; this.text = text; }
    }
}
