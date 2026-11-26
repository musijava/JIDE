package com.jide.app.ui;

import android.content.SharedPreferences;
import com.jide.app.editor.CodeStyle;
import com.jide.app.editor.JdtFormatterOptions;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class JdtFormatterPreferences {
    private static final String PREFIX = "formatter.jdt.";
    private final SharedPreferences preferences;

    public JdtFormatterPreferences(SharedPreferences preferences) {
        if (preferences == null) throw new IllegalArgumentException("preferences");
        this.preferences = preferences;
    }

    public Map<String, String> overrides() {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (!entry.getKey().startsWith(PREFIX) || !(entry.getValue() instanceof String)) continue;
            String key = entry.getKey().substring(PREFIX.length());
            String value = (String) entry.getValue();
            try {
                result.put(key, JdtFormatterOptions.validate(key, value));
            } catch (IllegalArgumentException ignored) {
                // 损坏或已不再支持的值不能破坏设置或格式化。
                // A damaged or no-longer-supported value must not break settings or formatting.
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public Map<String, String> effective() {
        CodeStyle style = baseStyle();
        applyTo(style);
        return JdtFormatterOptions.effective(style);
    }

    public String value(String key) { return effective().get(key); }

    public String defaultValue(String key) {
        return JdtFormatterOptions.defaults(baseStyle()).get(key);
    }

    public void set(String key, String value) {
        String normalized = JdtFormatterOptions.validate(key, value);
        preferences.edit().putString(PREFIX + key, normalized).apply();
    }

    public void reset(String key) {
        if (JdtFormatterOptions.option(key) == null) throw new IllegalArgumentException("Unknown option");
        preferences.edit().remove(PREFIX + key).apply();
    }

    public void resetAll() {
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(PREFIX)) editor.remove(key);
        }
        editor.apply();
    }

    public void applyTo(CodeStyle style) { style.setJdtOptions(overrides()); }

    private CodeStyle baseStyle() {
        CodeStyle style = new CodeStyle();
        style.setUseTabs(preferences.getBoolean("set_use_tabs", false));
        style.setTabSize(preferences.getInt("set_tab_size", CodeStyle.DEFAULT_TAB_SIZE));
        return style;
    }
}
