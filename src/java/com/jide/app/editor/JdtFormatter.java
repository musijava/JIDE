package com.jide.app.editor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalTokens;
import org.eclipse.jdt.internal.formatter.DefaultCodeFormatter;
import org.eclipse.text.edits.DeleteEdit;
import org.eclipse.text.edits.InsertEdit;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;

final class JdtFormatter {
    private JdtFormatter() { }

    static List<Formatter.Change> edits(String source, CodeStyle style) {
        Map<String, String> options = options(style);
        List<int[]> protectedTokens = protectedTokens(source, options);
        if (protectedTokens == null) return null;
        DefaultCodeFormatter formatter = new DefaultCodeFormatter(options);
        int kind = formatKind(source);
        TextEdit tree = formatter.format(kind | CodeFormatter.F_INCLUDE_COMMENTS,
                source, 0, source.length(), 0, "\n");
        if (tree == null && kind != CodeFormatter.K_UNKNOWN) {
            tree = formatter.format(CodeFormatter.K_UNKNOWN | CodeFormatter.F_INCLUDE_COMMENTS,
                    source, 0, source.length(), 0, "\n");
        }
        if (tree == null) return null;
        List<Formatter.Change> result = new ArrayList<Formatter.Change>();
        return collect(tree, protectedTokens, result) ? result : null;
    }

    /**
     * UNKNOWN 会解析完整文件，但仍以 UNKNOWN 作为包装类型，因此诸如末尾换行
     * 这类编译单元选项会被静默忽略。而显式的 CU 类型接受已恢复的语法，
     * 所以先进行分类，并对合法的表达式/语句/类体片段保留 UNKNOWN。
     * UNKNOWN parses complete files but retains UNKNOWN as the wrapping kind, so
     * compilation-unit options such as a final newline would be silently ignored.
     * An explicit CU kind accepts recovered syntax, however, so classify first and
     * keep UNKNOWN for valid expressions/statements/class-body fragments.
     */
    private static int formatKind(String source) {
        CompilationUnit unit = parseUnit(source, "FormatterInput.java");
        if (!hasErrors(unit)) {
            return unit.getModule() == null ? CodeFormatter.K_COMPILATION_UNIT : CodeFormatter.K_MODULE_INFO;
        }
        // 模块语法通过其常规的编译单元名来识别。
        // Module syntax is recognized using its conventional compilation-unit name.
        CompilationUnit module = parseUnit(source, "module-info.java");
        if (module.getModule() != null && !hasErrors(module)) return CodeFormatter.K_MODULE_INFO;
        return CodeFormatter.K_UNKNOWN;
    }

    private static CompilationUnit parseUnit(String source, String unitName) {
        ASTParser parser = ASTParser.newParser(AST.JLS21);
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(source.toCharArray());
        parser.setUnitName(unitName);
        Map<String, String> parserOptions = JavaCore.getOptions();
        parserOptions.put("org.eclipse.jdt.core.compiler.source", "21");
        parserOptions.put("org.eclipse.jdt.core.compiler.compliance", "21");
        parserOptions.put("org.eclipse.jdt.core.compiler.codegen.targetPlatform", "21");
        parserOptions.put("org.eclipse.jdt.core.compiler.doc.comment.support", "enabled");
        parserOptions.put("org.eclipse.jdt.core.compiler.problem.enablePreviewFeatures", "enabled");
        parserOptions.put("org.eclipse.jdt.core.compiler.problem.reportPreviewFeatures", "ignore");
        parser.setCompilerOptions(parserOptions);
        return (CompilationUnit) parser.createAST(null);
    }

    private static boolean hasErrors(CompilationUnit unit) {
        for (IProblem problem : unit.getProblems()) {
            if (problem.isError()) return true;
        }
        return false;
    }

    private static Map<String, String> options(CodeStyle style) {
        Map<String, String> options = new LinkedHashMap<String, String>(JdtFormatterOptions.effective(style));
        // 已废弃的 JDT 键优先级不一致（有些总是生效）。展开由我们负责，
        // 因此显式的现代值总会生效；只把现代键传给 JDT。
        // Deprecated JDT keys have inconsistent precedence (some always win). Expansion
        // is ours so explicit modern values always win; pass only modern keys to JDT.
        for (JdtFormatterOptions.Option option : JdtFormatterOptions.catalog()) {
            if (option.deprecated) options.remove(option.key);
        }
        options.put("org.eclipse.jdt.core.compiler.source", "21");
        options.put("org.eclipse.jdt.core.compiler.compliance", "21");
        options.put("org.eclipse.jdt.core.compiler.codegen.targetPlatform", "21");
        return options;
    }

    /**
     * 不含编译器选项键或自定义覆盖的基线配置。
     * Baseline profile without compiler keys or custom overrides.
     */
    static Map<String, String> profile(CodeStyle style) {
        Map<String, String> options = DefaultCodeFormatterConstants.getJavaConventionsSettings();
        options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR,
                style.isUseTabs() ? DefaultCodeFormatterConstants.MIXED : "space");
        options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_SIZE,
                Integer.toString(style.isUseTabs() ? style.getTabSize() : style.getIndentSize()));
        options.put(DefaultCodeFormatterConstants.FORMATTER_INDENTATION_SIZE,
                Integer.toString(style.getIndentSize()));
        options.put(DefaultCodeFormatterConstants.FORMATTER_USE_TABS_ONLY_FOR_LEADING_INDENTATIONS,
                DefaultCodeFormatterConstants.TRUE);
        int continuation = (style.getContinuationIndent() + style.getIndentSize() - 1)
                / style.getIndentSize();
        options.put(DefaultCodeFormatterConstants.FORMATTER_CONTINUATION_INDENTATION,
                Integer.toString(continuation));
        options.put(DefaultCodeFormatterConstants.FORMATTER_CONTINUATION_INDENTATION_FOR_ARRAY_INITIALIZER,
                Integer.toString(continuation));
        options.put(DefaultCodeFormatterConstants.FORMATTER_LINE_SPLIT, "120");
        options.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_AFTER_OPENING_BRACE_IN_ARRAY_INITIALIZER,
                "do not insert");
        options.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_SPACE_BEFORE_CLOSING_BRACE_IN_ARRAY_INITIALIZER,
                "do not insert");
        options.put(DefaultCodeFormatterConstants.FORMATTER_INDENT_SWITCHSTATEMENTS_COMPARE_TO_SWITCH,
                DefaultCodeFormatterConstants.TRUE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_INDENT_SWITCHSTATEMENTS_COMPARE_TO_CASES,
                DefaultCodeFormatterConstants.TRUE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_TEXT_BLOCK_INDENTATION,
                Integer.toString(DefaultCodeFormatterConstants.INDENT_PRESERVE));
        options.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_LINE_COMMENT,
                DefaultCodeFormatterConstants.FALSE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_BLOCK_COMMENT,
                DefaultCodeFormatterConstants.FALSE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_JAVADOC_COMMENT,
                DefaultCodeFormatterConstants.FALSE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_INSERT_NEW_LINE_AT_END_OF_FILE_IF_MISSING,
                "do not insert");
        return options;
    }

    private static boolean collect(TextEdit edit, List<int[]> protectedTokens,
            List<Formatter.Change> result) {
        if (edit.hasChildren()) {
            for (TextEdit child : edit.getChildren()) {
                if (!collect(child, protectedTokens, result)) return false;
            }
            return true;
        }
        if (edit instanceof MultiTextEdit) return true;
        String text;
        if (edit instanceof ReplaceEdit) text = ((ReplaceEdit) edit).getText();
        else if (edit instanceof InsertEdit) text = ((InsertEdit) edit).getText();
        else if (edit instanceof DeleteEdit) text = "";
        else return false;
        int start = edit.getOffset(), end = start + edit.getLength();
        if (overlapsProtectedToken(protectedTokens, start, end)) return true;
        result.add(new Formatter.Change(start, edit.getLength(), text));
        return true;
    }

    private static boolean overlapsProtectedToken(List<int[]> tokens, int start, int end) {
        int low = 0, high = tokens.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (tokens.get(middle)[1] <= start) low = middle + 1;
            else high = middle;
        }
        if (low == tokens.size()) return false;
        int[] token = tokens.get(low);
        return start == end ? start > token[0] : token[0] < end;
    }

    /**
     * 保留对应格式化开关已关闭的字面量和注释。
     * Keep literals and comments whose corresponding formatting switch is disabled.
     */
    private static List<int[]> protectedTokens(String source, Map<String, String> options) {
        Scanner scanner = scanner(source);
        List<int[]> tokens = new ArrayList<int[]>();
        while (true) {
            int kind;
            try {
                kind = scanner.getNextToken();
            } catch (InvalidInputException unfinished) {
                return null;
            }
            if (kind == TerminalTokens.TokenNameEOF) return tokens;
            if (kind == TerminalTokens.TokenNameStringLiteral
                    || kind == TerminalTokens.TokenNameCharacterLiteral
                    || (kind == TerminalTokens.TokenNameTextBlock && preservesTextBlockIndent(options))
                    || (kind == TerminalTokens.TokenNameCOMMENT_LINE && !enabled(options,
                            DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_LINE_COMMENT))
                    || (kind == TerminalTokens.TokenNameCOMMENT_BLOCK && !enabled(options,
                            DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_BLOCK_COMMENT))
                    || (kind == TerminalTokens.TokenNameCOMMENT_JAVADOC && !enabled(options,
                            DefaultCodeFormatterConstants.FORMATTER_COMMENT_FORMAT_JAVADOC_COMMENT))) {
                int start = scanner.getCurrentTokenStartPosition();
                int end = scanner.getCurrentTokenEndPosition() + 1;
                if (kind == TerminalTokens.TokenNameCOMMENT_LINE) {
                    // ECJ 把行终止符包含在此 token 中。保留原始的注释正文，
                    // 但允许 JDT 缩进后面的代码行。
                    // ECJ includes the line terminator in this token. Keep the raw
                    // comment body, but allow JDT to indent the following code line.
                    while (end > start && (source.charAt(end - 1) == '\r'
                            || source.charAt(end - 1) == '\n')) end--;
                }
                tokens.add(new int[] {start, end});
            }
        }
    }

    private static boolean enabled(Map<String, String> options, String key) {
        return DefaultCodeFormatterConstants.TRUE.equals(options.get(key));
    }

    private static boolean preservesTextBlockIndent(Map<String, String> options) {
        return Integer.toString(DefaultCodeFormatterConstants.INDENT_PRESERVE).equals(
                options.get(DefaultCodeFormatterConstants.FORMATTER_TEXT_BLOCK_INDENTATION));
    }

    private static Scanner scanner(String source) {
        Scanner scanner = new Scanner();
        scanner.sourceLevel = ClassFileConstants.JDK21;
        scanner.complianceLevel = ClassFileConstants.JDK21;
        scanner.tokenizeComments = true;
        scanner.setSource(source.toCharArray());
        return scanner;
    }

    /**
     * 注释格式化可以合法地改动非空白字符。应改为在应用完整编辑树之后校验
     * 可执行 token，而不是阻止这些编辑。文本块重新缩进必须保留其 cooked
     * 字面量内容。
     * Comment formatting can legitimately edit non-whitespace characters. Verify
     * executable tokens after applying the complete edit tree instead of blocking
     * those edits. Text-block reindent must preserve its cooked literal content.
     */
    static boolean preservesTokens(String before, String after, CodeStyle style) {
        boolean preserveTextBlock = preservesTextBlockIndent(JdtFormatterOptions.effective(style));
        List<String> original = executableTokens(before, preserveTextBlock);
        return original != null && original.equals(executableTokens(after, preserveTextBlock));
    }

    private static List<String> executableTokens(String source, boolean preserveTextBlock) {
        Scanner scanner = scanner(source);
        List<String> tokens = new ArrayList<String>();
        try {
            while (true) {
                int kind = scanner.getNextToken();
                if (kind == TerminalTokens.TokenNameEOF) return tokens;
                if (kind == TerminalTokens.TokenNameCOMMENT_LINE
                        || kind == TerminalTokens.TokenNameCOMMENT_BLOCK
                        || kind == TerminalTokens.TokenNameCOMMENT_JAVADOC) continue;
                // 嵌套泛型的结束符号可能被格式化选项加空格。其扫描器表示
                // 随后会在 >>、>>> 和 > token 之间变化。
                // Nested generic closers can be spaced by a formatter option. Their
                // scanner representation then changes between >>, >>> and > tokens.
                if (kind == TerminalTokens.TokenNameRIGHT_SHIFT
                        || kind == TerminalTokens.TokenNameUNSIGNED_RIGHT_SHIFT) {
                    int count = kind == TerminalTokens.TokenNameRIGHT_SHIFT ? 2 : 3;
                    for (int i = 0; i < count; i++) tokens.add(TerminalTokens.TokenNameGREATER + ":>");
                } else {
                    String value = kind == TerminalTokens.TokenNameTextBlock && !preserveTextBlock
                            ? new String(scanner.getCurrentTextBlock())
                            : source.substring(scanner.getCurrentTokenStartPosition(),
                                    scanner.getCurrentTokenEndPosition() + 1);
                    tokens.add(kind + ":" + value);
                }
            }
        } catch (InvalidInputException invalid) {
            return null;
        }
    }
}
