package com.jide.app.lang.jdt;

import java.util.HashMap;
import java.util.Map;
import com.jide.app.lang.completion.CompletionMatching;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.internal.codeassist.impl.AssistOptions;

public final class JdtCompletionSettings {
    public static final String PREFIX = CompletionMatching.PREFIX, SUBSTRING = CompletionMatching.SUBSTRING,
            CAMEL = CompletionMatching.CAMEL, SMART = CompletionMatching.SMART;
    public static final String MATCH_MODE_OPTION = "com.jide.app.codeComplete.matchMode";
    public static final String AUTO_IMPORT_OPTION = "com.jide.app.codeComplete.autoImport";

    private JdtCompletionSettings() { }

    /**
     * 编辑器偏好默认沿用原有的字面前缀行为。
     * The editor preference defaults to its original literal-prefix behavior.
     */
    public static String normalize(String mode) {
        return CompletionMatching.normalize(mode);
    }

    /**
     * 没有编辑器偏好的独立适配器调用方沿用 JDT 的默认值。
     * Independent adapter callers without an editor preference retain JDT's defaults.
     */
    public static String mode(Map<String, String> options) {
        return options != null && options.containsKey(MATCH_MODE_OPTION)
                ? normalize(options.get(MATCH_MODE_OPTION)) : SMART;
    }

    public static boolean autoImport(Map<String, String> options) {
        return options == null || !"false".equals(options.get(AUTO_IMPORT_OPTION));
    }

    /**
     * 返回一张独立的可变映射，供编译器与补全引擎使用。
     * Return a detached, mutable map suitable for the compiler and completion engine.
     */
    public static Map<String, String> configure(Map<String, String> options, String mode) {
        Map<String, String> configured = options == null
                ? new HashMap<String, String>() : new HashMap<String, String>(options);
        String selected = normalize(mode);
        configured.put(MATCH_MODE_OPTION, selected);
        configured.put(JavaCore.CODEASSIST_CAMEL_CASE_MATCH, enabled(CAMEL.equals(selected) || SMART.equals(selected)));
        configured.put(JavaCore.CODEASSIST_SUBSTRING_MATCH, enabled(SUBSTRING.equals(selected) || SMART.equals(selected)));
        configured.put(JavaCore.CODEASSIST_SUBWORD_MATCH, enabled(SMART.equals(selected)));
        return configured;
    }

    /**
     * JDT 3.37 会忽略其 substring 映射选项；这里只配置这个新建引擎的选项。
     * JDT 3.37 ignores its substring map option; configure only this fresh engine's options.
     */
    static void apply(AssistOptions target, Map<String, String> options) {
        if (options == null || !options.containsKey(MATCH_MODE_OPTION)) return;
        String selected = mode(options);
        target.camelCaseMatch = CAMEL.equals(selected) || SMART.equals(selected);
        target.substringMatch = SUBSTRING.equals(selected) || SMART.equals(selected);
        target.subwordMatch = SMART.equals(selected);
    }

    private static String enabled(boolean value) { return value ? JavaCore.ENABLED : JavaCore.DISABLED; }

    /**
     * 用 JDT 的匹配器匹配显示名，并应用编辑器的大小写偏好。
     * Match display names using JDT's matchers, with the editor's case preference applied.
     */
    public static boolean matches(String name, String prefix, boolean caseSensitive, String mode) {
        return CompletionMatching.matches(name, prefix, caseSensitive, mode);
    }
}
