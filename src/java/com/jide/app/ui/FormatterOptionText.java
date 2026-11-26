package com.jide.app.ui;

import com.jide.app.editor.JdtFormatterOptions.Option;
import com.jide.app.editor.JdtFormatterOptions.Type;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class FormatterOptionText {
    private static final Map<String, String[]> TEXT = createText();

    private FormatterOptionText() { }

    private static Map<String, String[]> createText() {
        Map<String, String[]> result = new LinkedHashMap<String, String[]>();
        for (String[][] part : new String[][][] {FormatterOptionTextPart1.ROWS, FormatterOptionTextPart2.ROWS}) {
            for (String[] row : part) {
                if (row.length != 3 || result.put(row[0], new String[] {row[1], row[2]}) != null)
                    throw new IllegalStateException("Duplicate or incomplete formatter translation");
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public static String title(Option option) {
        String[] text = TEXT.get(option.key);
        return text == null ? "格式化选项" : text[0];
    }

    public static String description(Option option) {
        String[] text = TEXT.get(option.key);
        return text == null ? "" : text[1];
    }

    public static String value(Option option, String value) {
        if (value == null) return "";
        if (option.type == Type.BOOLEAN) return "true".equals(value) ? "是" : "否";
        if (option.type == Type.INSERT) return "insert".equals(value) ? "插入" : "不插入";
        if (option.type != Type.ENUM) return value;
        if (option.key.endsWith("text_block_indentation")) {
            if ("0".equals(value)) return "默认缩进";
            if ("1".equals(value)) return "与起始列对齐";
            if ("2".equals(value)) return "增加一级缩进";
            if ("3".equals(value)) return "保留当前缩进";
        }
        if ("end_of_line".equals(value)) return "放在行尾";
        if ("next_line".equals(value)) return "另起一行";
        if ("next_line_shifted".equals(value)) return "另起一行并缩进";
        if ("next_line_on_wrap".equals(value)) return "前段换行时大括号另起一行";
        if ("common_lines".equals(value)) return "括号与内容同行";
        if ("separate_lines_if_not_empty".equals(value)) return "有内容时括号单独占行";
        if ("separate_lines_if_wrapped".equals(value)) return "内容换行时括号单独占行";
        if ("separate_lines".equals(value)) return "括号始终单独占行";
        if ("preserve_positions".equals(value)) return "保留原有位置";
        if ("one_line_never".equals(value)) return "总是拆成多行";
        if ("one_line_if_empty".equals(value)) return "内容为空时保持单行";
        if ("one_line_if_single_item".equals(value)) return "最多一项内容时保持单行";
        if ("one_line_always".equals(value)) return "尽量保持单行";
        if ("one_line_preserve".equals(value)) return "原本单行的保持单行";
        if ("tab".equals(value)) return "制表符";
        if ("space".equals(value)) return "空格";
        if ("mixed".equals(value)) return "Tab 与空格混合";
        return value;
    }
}
