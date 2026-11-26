package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class SearchEngine {
    // Character.isJavaIdentifierPart 接受的 Unicode 类别；ICU 同样支持这些类别。
    // Unicode categories accepted by Character.isJavaIdentifierPart; ICU supports these too.
    private static final String IDENTIFIER_PART = "[\\p{L}\\p{Nl}\\p{Sc}\\p{Pc}\\p{Nd}"
            + "\\p{Mc}\\p{Mn}\\p{Cf}\\x00-\\x08\\x0E-\\x1B\\x7F-\\x9F]";
    private SearchEngine() { }

    public static final class Match {
        public final int start, end;
        private Match(int start, int end) { this.start = start; this.end = end; }
    }

    public static final class Replacement {
        public final int start, end, count;
        public final String text, error;
        private Replacement(int start, int end, String text, int count, String error) {
            this.start = start; this.end = end; this.text = text;
            this.count = count; this.error = error;
        }
    }

    public static final class Result {
        public final String source, query, error;
        public final boolean caseSensitive, regex, wholeWord;
        public final List<Match> matches;
        private final Pattern pattern;
        private Result(String source, String query, boolean caseSensitive, boolean regex,
                boolean wholeWord, Pattern pattern, List<Match> matches, String error) {
            this.source = source; this.query = query; this.caseSensitive = caseSensitive;
            this.regex = regex; this.wholeWord = wholeWord; this.pattern = pattern;
            this.matches = Collections.unmodifiableList(matches); this.error = error;
        }

        public boolean isFor(String text, String query, boolean caseSensitive, boolean regex) {
            return isFor(text, query, caseSensitive, regex, false);
        }

        public boolean isFor(String text, String query, boolean caseSensitive, boolean regex,
                boolean wholeWord) {
            return source.equals(text) && this.query.equals(query)
                    && this.caseSensitive == caseSensitive && this.regex == regex
                    && this.wholeWord == wholeWord;
        }

        /**
         * 最近的前一个/后一个匹配，最多环绕一次。零长度匹配排除当前同一位置。
         * Nearest preceding/next match, wrapping once. Zero-length matches exclude the same point.
         */
        public int nextIndex(int fromOffset, boolean forward) {
            if (matches.isEmpty()) return -1;
            if (forward) {
                for (int i = 0; i < matches.size(); i++)
                    if (matches.get(i).start > fromOffset) return i;
                return 0;
            }
            for (int i = matches.size() - 1; i >= 0; i--) {
                Match match = matches.get(i);
                if (match.start < fromOffset && match.end <= fromOffset) return i;
            }
            return matches.size() - 1;
        }

        /**
         * 基于当前位置的导航避免重复零长度匹配与相邻匹配。
         * Current-index navigation avoids repeating zero-length and adjacent matches.
         */
        public int adjacentIndex(int current, boolean forward) {
            if (matches.isEmpty() || current < 0 || current >= matches.size()) return -1;
            return (current + (forward ? 1 : matches.size() - 1)) % matches.size();
        }

        public Replacement replaceCurrent(int index, String replacement) {
            if (index < 0 || index >= matches.size()) return empty(error);
            return plan(replacement, index);
        }

        public Replacement replaceAll(String replacement) { return plan(replacement, -1); }

        private Replacement plan(String replacement, int onlyIndex) {
            if (!error.isEmpty() || pattern == null || matches.isEmpty()) return empty(error);
            String value = replacement == null ? "" : replacement;
            if (!regex) value = Matcher.quoteReplacement(value);
            Matcher matcher = pattern.matcher(source);
            StringBuffer output = new StringBuffer();
            int index = 0, count = 0, start = -1, end = 0;
            try {
                // Matcher.find 在空匹配之后也会前进，文件末尾同样如此：最多 length+1 次。
                // Matcher.find advances after an empty match, including at EOF: at most length+1.
                while (matcher.find()) {
                    if (!acceptMatch(source, matcher.start(), matcher.end(), wholeWord)) continue;
                    if (onlyIndex < 0 || onlyIndex == index) {
                        if (start < 0) start = matcher.start();
                        matcher.appendReplacement(output, value);
                        end = matcher.end();
                        count++;
                        if (onlyIndex >= 0) break;
                    }
                    index++;
                }
            } catch (IllegalArgumentException badReplacement) {
                return empty(message(badReplacement));
            } catch (IndexOutOfBoundsException badGroup) {
                return empty(message(badGroup));
            }
            if (count == 0) return empty("");
            // appendReplacement 会带上原始前缀；编辑器保持该前缀不变。
            // appendReplacement includes the original prefix; the editor keeps that prefix intact.
            return new Replacement(start, end, output.substring(start), count, "");
        }
    }

    private static String message(RuntimeException error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static Replacement empty(String error) {
        return new Replacement(0, 0, "", 0, error);
    }

    /**
     * Java 标识符边界包含 Unicode 字母、标记、数字、'_' 和 '$'。
     * Java identifier boundaries include Unicode letters, marks, digits, '_' and '$'.
     */
    private static boolean acceptMatch(String source, int start, int end, boolean wholeWord) {
        return !wholeWord || (isCodePointBoundary(source, start) && isCodePointBoundary(source, end)
                && (start == 0
                || !Character.isJavaIdentifierPart(source.codePointBefore(start)))
                && (end == source.length()
                || !Character.isJavaIdentifierPart(source.codePointAt(end))));
    }

    private static boolean isCodePointBoundary(String source, int offset) {
        return offset == 0 || offset == source.length()
                || !Character.isHighSurrogate(source.charAt(offset - 1))
                || !Character.isLowSurrogate(source.charAt(offset));
    }

    private static Pattern compilePattern(String expression, int flags, boolean wholeWord) {
        Pattern original = Pattern.compile(expression, flags);
        if (!wholeWord) return original;
        String prefix = "(?<!" + IDENTIFIER_PART + ")(?:";
        String suffix = ")(?!" + IDENTIFIER_PART + ")";
        try {
            return Pattern.compile(prefix + expression + suffix, flags);
        } catch (PatternSyntaxException wrappedError) {
            // 模式末尾合法的引号/注释不得吞掉外层包装的收尾分组。
            // Legal end-of-pattern quotes/comments must not consume the wrapper's closing group.
            boolean comments = (original.flags() & Pattern.COMMENTS) != 0;
            if (comments) {
                try { return Pattern.compile(prefix + expression + "\n" + suffix, flags); }
                catch (PatternSyntaxException stillOpen) { }
            }
            try {
                return Pattern.compile(prefix + expression + "\\E" + (comments ? "\n" : "") + suffix, flags);
            } catch (PatternSyntaxException stillOpen) {
                throw wrappedError;
            }
        }
    }

    public static Result search(String text, String query, boolean caseSensitive, boolean regex) {
        return search(text, query, caseSensitive, regex, false);
    }

    public static Result search(String text, String query, boolean caseSensitive, boolean regex,
            boolean wholeWord) {
        String source = text == null ? "" : text;
        String needle = query == null ? "" : query;
        List<Match> matches = new ArrayList<Match>();
        Pattern pattern = null;
        String error = "";
        if (!needle.isEmpty()) {
            int flags = Pattern.MULTILINE;
            if (!caseSensitive) flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
            try {
                pattern = compilePattern(regex ? needle : Pattern.quote(needle), flags, wholeWord);
                Matcher matcher = pattern.matcher(source);
                while (matcher.find()) {
                    if (acceptMatch(source, matcher.start(), matcher.end(), wholeWord))
                        matches.add(new Match(matcher.start(), matcher.end()));
                }
            } catch (PatternSyntaxException invalidPattern) {
                error = invalidPattern.getDescription();
            }
        }
        return new Result(source, needle, caseSensitive, regex, wholeWord, pattern, matches, error);
    }
}
