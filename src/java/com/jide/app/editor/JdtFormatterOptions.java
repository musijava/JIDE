package com.jide.app.editor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants.*;

public final class JdtFormatterOptions {
    public enum Type { BOOLEAN, INSERT, ENUM, INTEGER, ALIGNMENT, TEXT }

    public static final class Option {
        public final String key, name, description, defaultValue;
        public final Type type;
        public final List<String> allowedValues;
        public final int min, max;
        public final boolean deprecated;

        private Option(String[] row, Map<String, String> profile) {
            key = row[1];
            String label = row[0].substring("FORMATTER_".length())
                    .toLowerCase(Locale.ROOT).replace('_', ' ');
            name = Character.toUpperCase(label.charAt(0)) + label.substring(1);
            type = Type.valueOf(row[2]);
            min = Integer.parseInt(row[3]);
            max = Integer.parseInt(row[4]);
            deprecated = Boolean.parseBoolean(row[5]);
            defaultValue = profile.containsKey(key) ? profile.get(key) : row[6];
            allowedValues = row[7].isEmpty() ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(Arrays.asList(row[7].split("\\|", -1)));
            description = row[8];
        }
    }

    private static final Map<String, Option> OPTIONS = createCatalog();
    private static final List<Option> CATALOG = Collections.unmodifiableList(
            new ArrayList<Option>(OPTIONS.values()));

    private JdtFormatterOptions() { }

    private static Map<String, Option> createCatalog() {
        Map<String, String> profile = JdtFormatter.profile(new CodeStyle());
        Map<String, Option> options = new LinkedHashMap<String, Option>();
        for (String data : JdtFormatterOptionData.ROWS) {
            Option option = new Option(data.split("\t", -1), profile);
            if (options.put(option.key, option) != null) {
                throw new IllegalStateException("Duplicate JDT formatter option: " + option.key);
            }
        }
        // 升级 JDT 时必须同步更新 schema，绝不能静默隐藏新增的设置。
        // A JDT upgrade must also update the schema, never silently hide new settings.
        for (String key : profile.keySet()) {
            if (!options.containsKey(key)) {
                throw new IllegalStateException("Missing JDT formatter metadata: " + key);
            }
        }
        return Collections.unmodifiableMap(options);
    }

    public static List<Option> catalog() { return CATALOG; }
    public static Option get(String key) { return OPTIONS.get(key); }
    public static Option option(String key) { return get(key); }

    /**
     * 校验并归一化单个值，拒绝未知选项与编译器选项。
     * Validate and normalize one value, rejecting unknown and compiler options.
     */
    public static String validate(String key, String value) {
        Option option = get(key);
        if (option == null) throw new IllegalArgumentException("Unknown JDT formatter option: " + key);
        if (value == null) throw new IllegalArgumentException("Missing value: " + option.name);
        String normalized = value.trim();
        if (option.type == Type.TEXT) {
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("Formatter tags cannot contain newlines");
            }
            // JDT 会去掉标签内的空白；空标签会禁用该标签。
            // JDT trims tag whitespace; an empty tag disables that particular tag.
            return normalized;
        }
        if (option.type == Type.INTEGER || option.type == Type.ALIGNMENT) {
            final int number;
            try { number = Integer.parseInt(normalized); }
            catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Expected an integer: " + option.name, invalid);
            }
            if (option.type == Type.INTEGER) {
                if (number < option.min || number > option.max) {
                    throw new IllegalArgumentException("Value outside " + option.min + ".."
                            + option.max + ": " + option.name);
                }
            } else {
                // 公开的三字段工厂无法编码内部的保留标记。
                // 无损保留所有已定义的标记；拒绝未知位与拆分模式。
                // The public three-field factory cannot encode the internal preserve flag.
                // Keep all defined flags losslessly; reject unknown bits and split modes.
                int split = number & 0x70;
                if (number < 0 || (number & ~0x7f) != 0 || split > 0x50) {
                    throw new IllegalArgumentException("Invalid JDT alignment: " + option.name);
                }
            }
            return Integer.toString(number);
        }
        if (!option.allowedValues.contains(normalized)) {
            throw new IllegalArgumentException("Expected " + option.allowedValues + ": " + option.name);
        }
        return normalized;
    }

    /**
     * JIDE 配置档加上基础缩进设置，不含自定义或编译器覆盖。
     * JIDE profile plus basic indent settings, with no custom or compiler overrides.
     */
    public static Map<String, String> defaults(CodeStyle style) {
        if (style == null) style = new CodeStyle();
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Option option : CATALOG) result.put(option.key, option.defaultValue);
        result.putAll(JdtFormatter.profile(style));
        return Collections.unmodifiableMap(result);
    }

    /**
     * UI 与引擎使用的有效设置。旧选项在显式的现代覆盖之前展开，
     * 因此旧的聚合项不会隐藏更新的、更具体的选择。
     * 已废弃的键在此仍然可见；引擎在展开后移除它们。
     * Effective settings for the UI and engine. Legacy options expand before explicit
     * modern overrides, so an old aggregate never hides a newer, specific choice.
     * Deprecated keys remain visible here; the engine removes them after expansion.
     */
    public static Map<String, String> effective(CodeStyle style) {
        if (style == null) style = new CodeStyle();
        Map<String, String> result = new LinkedHashMap<String, String>(defaults(style));
        Map<String, String> overrides = style.getJdtOptions();
        expandAliases(overrides, result);
        result.putAll(overrides);
        return Collections.unmodifiableMap(result);
    }

    @SuppressWarnings("deprecation")
    private static void expandAliases(Map<String, String> from, Map<String, String> to) {
        copy(from, to, FORMATTER_COMMENT_CLEAR_BLANK_LINES,
                FORMATTER_COMMENT_CLEAR_BLANK_LINES_IN_BLOCK_COMMENT,
                FORMATTER_COMMENT_CLEAR_BLANK_LINES_IN_JAVADOC_COMMENT);
        copy(from, to, FORMATTER_COMMENT_FORMAT, FORMATTER_COMMENT_FORMAT_LINE_COMMENT,
                FORMATTER_COMMENT_FORMAT_BLOCK_COMMENT, FORMATTER_COMMENT_FORMAT_JAVADOC_COMMENT);
        String annotation = from.get(FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION);
        if (annotation != null) {
            copy(from, to, FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_TYPE,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_ENUM_CONSTANT,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_FIELD,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_METHOD,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_PACKAGE,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_PARAMETER,
                    FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_LOCAL_VARIABLE);
            String alignment = createAlignmentValue("insert".equals(annotation),
                    "insert".equals(annotation) ? WRAP_ONE_PER_LINE : WRAP_NO_SPLIT);
            put(to, alignment, FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_TYPE,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_ENUM_CONSTANT,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_FIELD,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_METHOD,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_PACKAGE,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_PARAMETER,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_LOCAL_VARIABLE);
        }
        copy(from, to, FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_MEMBER,
                FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_TYPE,
                FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_ENUM_CONSTANT,
                FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_FIELD,
                FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_METHOD,
                FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_PACKAGE);
        String memberAnnotation = from.get(FORMATTER_INSERT_NEW_LINE_AFTER_ANNOTATION_ON_MEMBER);
        if (memberAnnotation != null) {
            // 该旧键同时设置注解对齐，而不只是声明前的最后一次换行。
            // This legacy key also sets annotation alignment, not just the final break
            // before the declaration.
            String alignment = createAlignmentValue("insert".equals(memberAnnotation),
                    "insert".equals(memberAnnotation) ? WRAP_ONE_PER_LINE : WRAP_NO_SPLIT);
            put(to, alignment, FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_TYPE,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_ENUM_CONSTANT,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_FIELD,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_METHOD,
                    FORMATTER_ALIGNMENT_FOR_ANNOTATIONS_ON_PACKAGE);
        }
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_ANNOTATION_DECLARATION,
                FORMATTER_KEEP_ANNOTATION_DECLARATION_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_ANONYMOUS_TYPE_DECLARATION,
                FORMATTER_KEEP_ANONYMOUS_TYPE_DECLARATION_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_BLOCK,
                FORMATTER_KEEP_IF_THEN_BODY_BLOCK_ON_ONE_LINE,
                FORMATTER_KEEP_SWITCH_CASE_WITH_ARROW_ON_ONE_LINE,
                FORMATTER_KEEP_LOOP_BODY_BLOCK_ON_ONE_LINE,
                FORMATTER_KEEP_CODE_BLOCK_ON_ONE_LINE,
                FORMATTER_KEEP_LAMBDA_BODY_BLOCK_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_ENUM_CONSTANT,
                FORMATTER_KEEP_ENUM_CONSTANT_DECLARATION_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_ENUM_DECLARATION,
                FORMATTER_KEEP_ENUM_DECLARATION_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_METHOD_BODY,
                FORMATTER_KEEP_METHOD_BODY_ON_ONE_LINE);
        empty(from, to, FORMATTER_INSERT_NEW_LINE_IN_EMPTY_TYPE_DECLARATION,
                FORMATTER_KEEP_TYPE_DECLARATION_ON_ONE_LINE);
        copy(from, to, FORMATTER_ALIGNMENT_FOR_BINARY_EXPRESSION,
                FORMATTER_ALIGNMENT_FOR_MULTIPLICATIVE_OPERATOR,
                FORMATTER_ALIGNMENT_FOR_ADDITIVE_OPERATOR,
                FORMATTER_ALIGNMENT_FOR_STRING_CONCATENATION,
                FORMATTER_ALIGNMENT_FOR_BITWISE_OPERATOR,
                FORMATTER_ALIGNMENT_FOR_LOGICAL_OPERATOR);
        copy(from, to, FORMATTER_WRAP_BEFORE_BINARY_OPERATOR,
                FORMATTER_WRAP_BEFORE_MULTIPLICATIVE_OPERATOR,
                FORMATTER_WRAP_BEFORE_ADDITIVE_OPERATOR,
                FORMATTER_WRAP_BEFORE_STRING_CONCATENATION,
                FORMATTER_WRAP_BEFORE_BITWISE_OPERATOR,
                FORMATTER_WRAP_BEFORE_LOGICAL_OPERATOR);
        copy(from, to, FORMATTER_INSERT_SPACE_BEFORE_BINARY_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_MULTIPLICATIVE_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_ADDITIVE_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_STRING_CONCATENATION,
                FORMATTER_INSERT_SPACE_BEFORE_BITWISE_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_LOGICAL_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_SHIFT_OPERATOR,
                FORMATTER_INSERT_SPACE_BEFORE_RELATIONAL_OPERATOR);
        copy(from, to, FORMATTER_INSERT_SPACE_AFTER_BINARY_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_MULTIPLICATIVE_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_ADDITIVE_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_STRING_CONCATENATION,
                FORMATTER_INSERT_SPACE_AFTER_BITWISE_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_LOGICAL_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_SHIFT_OPERATOR,
                FORMATTER_INSERT_SPACE_AFTER_RELATIONAL_OPERATOR);
    }

    private static void copy(Map<String, String> from, Map<String, String> to,
            String legacy, String... targets) {
        String value = from.get(legacy);
        if (value != null) put(to, value, targets);
    }

    private static void empty(Map<String, String> from, Map<String, String> to,
            String legacy, String... targets) {
        String value = from.get(legacy);
        if (value != null) put(to, "insert".equals(value) ? ONE_LINE_NEVER : ONE_LINE_IF_EMPTY, targets);
    }

    private static void put(Map<String, String> to, String value, String... targets) {
        for (String target : targets) to.put(target, value);
    }
}
