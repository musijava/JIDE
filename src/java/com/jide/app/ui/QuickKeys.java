package com.jide.app.ui;

import java.util.ArrayList;
import java.util.List;

public final class QuickKeys {

    /**
     * 默认键表(顺序就是栏里的顺序)。
     * Default key list; the order matches the order in the bar.
     */
    public static final String[] DEFAULTS = {
        "Tab", "=", "(", ")", "[", "]", "{", "}", "&", "?", "!", ";", "/", "|",
        "\"", "'", "_", "+", "-", "*", "<", ">", "$", ":",
    };

    /**
     * 制表符键的配置 token，兼容现有已保存键表。
     * Config token for the tab key; compatible with already saved key lists.
     */
    public static final String TAB = "Tab";

    private QuickKeys() { }

    /**
     * 解析设置里的键表。空白分隔各项；紧贴其它文字的逗号或分号也作为分隔符，
     * 单独输入的逗号或分号则是快捷键本身。这样默认键表显示后直接保存不会丢失分号。
     * Parses the settings key list. Whitespace and an attached comma or semicolon separate items.
     * A lone comma or semicolon is the key itself; saving the shown defaults keeps it.
     */
    public static List<String> parse(String text) {
        List<String> out = new ArrayList<String>();
        if (text != null) {
            String[] groups = text.split("\\s+");
            for (int i = 0; i < groups.length; i++) {
                String group = groups[i];
                if (group.equals(",") || group.equals(";")) {
                    if (!out.contains(group)) out.add(group);
                    continue;
                }
                String[] parts = group.split("[,;]+");
                for (int j = 0; j < parts.length; j++) {
                    String part = parts[j];
                    if (part.length() > 0 && !TAB.equals(part) && !out.contains(part)) out.add(part);
                }
            }
        }
        if (out.isEmpty()) {
            for (int i = 1; i < DEFAULTS.length; i++) out.add(DEFAULTS[i]);
        }
        out.add(0, TAB);
        return out;
    }

    /**
     * 设置只编辑可配置的键；旧的 Tab token 不进入输入框。
     * Settings edit only the configurable keys; legacy Tab tokens never enter the input.
     */
    public static String editableText(String text) {
        List<String> keys = parse(text);
        return join(keys.subList(1, keys.size()));
    }

    /**
     * 键表 -> 设置里那一行的文本(用空格连起来，便于人读/编辑)。
     * Key list to the single settings line, space-separated for easy reading and editing.
     */
    public static String join(List<String> keys) {
        if (keys == null || keys.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(keys.get(i));
        }
        return sb.toString();
    }

    /**
     * 普通文字键的标签；Tab 由图标键展示，此处保留可读名称。
     * Label for ordinary text keys; Tab is shown as an icon key, so a readable name is kept here.
     */
    public static String displayText(String key) {
        if (key == null) return "";
        return key;
    }

    /**
     * 某个配置项插入编辑器的内容：Tab 插一个 `\t`，其余保留配置文字。
     * Text inserted for a key: Tab inserts `\t`, other keys keep their configured text.
     */
    public static String textToInsert(String key) {
        if (key == null) return "";
        return TAB.equals(key) ? "\t" : key;
    }
}
