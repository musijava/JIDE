package com.jide.app.editor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class CodeStyle {

    public static final int DEFAULT_TAB_SIZE = 4;
    public static final int DEFAULT_INDENT_SIZE = 4;
    public static final int DEFAULT_CONTINUATION_INDENT = 8;

    private volatile Map<String, String> jdtOptions = Collections.emptyMap();

    private boolean useTabs = false;
    private int tabSize = DEFAULT_TAB_SIZE;
    private int indentSize = DEFAULT_INDENT_SIZE;
    private int continuationIndent = DEFAULT_CONTINUATION_INDENT;

    /**
     * 显式配置的 JDT 选项的不可变快照。
     * Immutable snapshot of explicitly configured JDT options.
     */
    public Map<String, String> getJdtOptions() { return jdtOptions; }

    /**
     * 先校验整次更新，再发布拷贝出的不可变快照。
     * Validate the entire update before publishing a copied, immutable snapshot.
     */
    public void setJdtOptions(Map<String, String> options) {
        if (options == null) throw new IllegalArgumentException("Missing JDT formatter options");
        Map<String, String> validated = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : options.entrySet()) {
            validated.put(entry.getKey(), JdtFormatterOptions.validate(entry.getKey(), entry.getValue()));
        }
        jdtOptions = Collections.unmodifiableMap(validated);
    }

    public boolean isUseTabs() { return useTabs; }

    public void setUseTabs(boolean on) { useTabs = on; }

    public int getTabSize() { return tabSize; }

    public void setTabSize(int n) {
        if (n >= 1 && n <= 16) tabSize = n;
    }

    public int getIndentSize() { return indentSize; }

    public void setIndentSize(int n) {
        if (n >= 1 && n <= 16) indentSize = n;
    }

    public int getContinuationIndent() { return continuationIndent; }

    public void setContinuationIndent(int n) {
        if (n >= 0 && n <= 32) continuationIndent = n;
    }

    /**
     * 一级缩进字符串。
     * One level of indentation as a string.
     */
    public String indentUnit() {
        return indentOf(indentSize);
    }

    /**
     * 缩进列数 -> 字符串(useTabs 时先用 tab 铺满, 余下列补空格)。
     * Indentation columns to a string; with useTabs, tabs first and spaces for the rest.
     */
    public String indentOf(int columns) {
        if (columns <= 0) return "";
        if (!useTabs) return spaces(columns);
        StringBuilder sb = new StringBuilder();
        int c = columns;
        while (c >= tabSize) {
            sb.append('\t');
            c -= tabSize;
        }
        while (c > 0) {
            sb.append(' ');
            c--;
        }
        return sb.toString();
    }

    /**
     * 已有缩进字符串占用的视觉列数(tab 按 tabSize 对齐)。
     * Visual columns taken by an existing indentation string; tabs align to tabSize.
     */
    public int visualWidth(CharSequence indent) {
        int w = 0;
        if (indent == null) return 0;
        for (int i = 0; i < indent.length(); i++) {
            char ch = indent.charAt(i);
            if (ch == '\t') w += tabSize - (w % tabSize);
            else w++;
        }
        return w;
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder(Math.max(0, n));
        for (int k = 0; k < n; k++) sb.append(' ');
        return sb.toString();
    }
}
