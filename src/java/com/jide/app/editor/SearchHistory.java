package com.jide.app.editor;

import com.jide.app.util.MiniJson;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SearchHistory {
    public static final int MAX_ENTRIES = 50;
    public static final class Entry {
        public final String text;
        public final long timestampMillis;
        private Entry(String text, long timestampMillis) {
            this.text = text; this.timestampMillis = timestampMillis;
        }
    }
    private final boolean allowEmpty;
    private final ArrayList<Entry> entries = new ArrayList<Entry>();
    public SearchHistory(boolean allowEmpty) { this.allowEmpty = allowEmpty; }

    public void record(String text, long timestampMillis) {
        if (text == null || (!allowEmpty && text.isEmpty())) return;
        long newest = timestampMillis;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry old = entries.get(i);
            if (old.text.equals(text)) {
                newest = Math.max(newest, old.timestampMillis);
                entries.remove(i);
            }
        }
        entries.add(0, new Entry(text, newest));
        Collections.sort(entries, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                return a.timestampMillis > b.timestampMillis ? -1 : a.timestampMillis == b.timestampMillis ? 0 : 1;
            }
        });
        while (entries.size() > MAX_ENTRIES) entries.remove(entries.size() - 1);
    }

    public List<Entry> snapshot() {
        return Collections.unmodifiableList(new ArrayList<Entry>(entries));
    }

    /**
     * 只删除完全相同的文本；其他条目的时间戳和顺序保持不变。
     * Removes only this exact text; other entries keep their timestamps and order.
     */
    public boolean remove(String text) {
        if (text == null) return false;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).text.equals(text)) {
                entries.remove(i);
                return true;
            }
        }
        return false;
    }

    public String serialize() {
        List<Object> stored = new ArrayList<Object>();
        for (Entry entry : entries) {
            Map<String, Object> value = new LinkedHashMap<String, Object>();
            value.put("text", entry.text);
            // 十进制文本可避免把数字当作 double 的 JSON 读取器丢失精度。
            // Decimal text avoids precision loss in JSON readers that represent numbers as double.
            value.put("time", Long.toString(entry.timestampMillis));
            stored.add(value);
        }
        return MiniJson.write(stored);
    }

    /**
     * 替换当前列表；忽略格式错误的行，有效行仍可正常使用。
     * Replaces the current list; malformed rows are ignored and valid rows remain usable.
     */
    public void load(String serialized) {
        entries.clear();
        Object decoded = MiniJson.parse(serialized);
        if (!(decoded instanceof List)) return;
        List<?> rows = (List<?>) decoded;
        // 时间戳相同时，倒序遍历可保持序列化时的顺序。
        // Reverse iteration preserves serialized ordering when timestamps are equal.
        for (int i = rows.size() - 1; i >= 0; i--) {
            Object row = rows.get(i);
            if (!(row instanceof Map)) continue;
            Map<?, ?> value = (Map<?, ?>) row;
            if (!(value.get("text") instanceof String) || !(value.get("time") instanceof String)) continue;
            try { record((String) value.get("text"), Long.parseLong((String) value.get("time"))); }
            // 只跳过这一条损坏的记录。
            // Skip only this damaged row.
            catch (NumberFormatException invalidTime) { }
        }
    }
}
