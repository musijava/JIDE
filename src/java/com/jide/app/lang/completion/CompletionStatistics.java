package com.jide.app.lang.completion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class CompletionStatistics {
    public static final int MAX_ENTRIES = 256;
    private static final int MAX_KEY_LENGTH = 4096;
    private static final int MAX_ENCODED_LENGTH = (MAX_KEY_LENGTH + 32) * MAX_ENTRIES + 32;
    private static final String PREFIX = "JCS2:";
    private static final String RECENT = "\u0000recent:";
    private static final String CLOCK = "\u0000clock";

    private CompletionStatistics() { }

    public static int count(Map<String, Integer> statistics, String key) {
        return validKey(key) ? positive(statistics, key) : 0;
    }

    public static int recent(Map<String, Integer> statistics, String key) {
        return validKey(key) && count(statistics, key) > 0
                ? positive(statistics, RECENT + key) : 0;
    }

    /**
     * 只有已解析符号且 key 带上下文限定的条目才可参与学习。
     * Only a resolved symbol with a context-qualified key is eligible for learning.
     */
    public static void record(Map<String, Integer> statistics, String key) {
        if (statistics == null || !validKey(key)) return;
        List<Record> records = records(statistics);
        int clock = positive(statistics, CLOCK);
        for (Record record : records) clock = Math.max(clock, record.recent);
        // 持久化序号达到整数上限时保留相对的最近使用顺序。
        // Preserve relative recency when the persisted sequence reaches the integer limit.
        if (clock >= Integer.MAX_VALUE - 1) {
            clock = records.size();
            for (int i = 0; i < records.size(); i++) records.get(i).recent = clock - i;
        }
        Record selected = null;
        for (Record record : records) if (record.key.equals(key)) { selected = record; break; }
        if (selected == null) {
            if (records.size() == MAX_ENTRIES) records.remove(records.size() - 1);
            selected = new Record(key, 0, 0);
            records.add(selected);
        }
        if (selected.count < Integer.MAX_VALUE) selected.count++;
        selected.recent = ++clock;
        write(statistics, records, clock);
    }

    /**
     * 脱离统计的独立快照；为 null 表示没有可应用的学习权重。
     * A detached snapshot; null means there is no learned relevance to apply.
     */
    public static Map<String, Integer> snapshot(Map<String, Integer> statistics) {
        List<Record> records = records(statistics);
        if (records.isEmpty()) return null;
        Map<String, Integer> copy = new HashMap<String, Integer>();
        write(copy, records, 0);
        return copy;
    }

    /**
     * 带长度前缀的 key 可以保留逗号、冒号、Unicode 和完整的方法签名。
     * Length-prefixed keys retain commas, colons, Unicode and complete method signatures.
     */
    public static String save(Map<String, Integer> statistics) {
        List<Record> records = records(statistics);
        if (records.isEmpty()) return "";
        StringBuilder out = new StringBuilder(PREFIX).append(records.size()).append(':');
        for (Record record : records) {
            out.append(record.key.length()).append(':').append(record.key)
                    .append(record.count).append(':').append(record.recent).append(':');
        }
        return out.toString();
    }

    /**
     * 非法或截断的数据整份忽略；只有名称的旧格式数据不会被导入。
     * Invalid or truncated data is ignored atomically; legacy name-only data is not imported.
     */
    public static Map<String, Integer> load(String encoded) {
        Map<String, Integer> out = new HashMap<String, Integer>();
        if (encoded == null || encoded.length() > MAX_ENCODED_LENGTH
                || !encoded.startsWith(PREFIX)) return out;
        try {
            Reader reader = new Reader(encoded, PREFIX.length());
            int size = reader.number();
            if (size < 1 || size > MAX_ENTRIES) return out;
            List<Record> records = new ArrayList<Record>(size);
            for (int i = 0; i < size; i++) {
                int length = reader.number();
                if (length < 1 || length > MAX_KEY_LENGTH) return new HashMap<String, Integer>();
                String key = reader.key(length);
                int count = reader.number(), recent = reader.number();
                if (!validKey(key) || count < 1 || out.containsKey(key))
                    return new HashMap<String, Integer>();
                out.put(key, Integer.valueOf(count));
                records.add(new Record(key, count, recent));
            }
            if (reader.offset != encoded.length()) return new HashMap<String, Integer>();
            write(out, records, 0);
            return out;
        } catch (IllegalArgumentException ignored) {
            return new HashMap<String, Integer>();
        }
    }

    private static int positive(Map<String, Integer> statistics, String key) {
        Integer value = statistics == null ? null : statistics.get(key);
        return value == null || value.intValue() < 1 ? 0 : value.intValue();
    }

    private static boolean validKey(String key) {
        return key != null && key.length() > 0 && key.length() <= MAX_KEY_LENGTH
                && key.indexOf('\u0000') < 0;
    }

    private static List<Record> records(Map<String, Integer> statistics) {
        List<Record> records = new ArrayList<Record>();
        if (statistics == null) return records;
        for (Map.Entry<String, Integer> entry : statistics.entrySet()) {
            String key = entry.getKey();
            if (!validKey(key) || entry.getValue() == null || entry.getValue().intValue() < 1) continue;
            records.add(new Record(key, entry.getValue().intValue(), positive(statistics, RECENT + key)));
        }
        Collections.sort(records, new Comparator<Record>() {
            @Override public int compare(Record a, Record b) {
                int byRecent = Integer.compare(b.recent, a.recent);
                if (byRecent != 0) return byRecent;
                int byCount = Integer.compare(b.count, a.count);
                return byCount != 0 ? byCount : a.key.compareTo(b.key);
            }
        });
        if (records.size() > MAX_ENTRIES)
            return new ArrayList<Record>(records.subList(0, MAX_ENTRIES));
        return records;
    }

    private static void write(Map<String, Integer> statistics, List<Record> records, int clock) {
        statistics.clear();
        for (Record record : records) {
            statistics.put(record.key, Integer.valueOf(record.count));
            statistics.put(RECENT + record.key, Integer.valueOf(record.recent));
            clock = Math.max(clock, record.recent);
        }
        if (!records.isEmpty()) statistics.put(CLOCK, Integer.valueOf(clock));
    }

    private static final class Record {
        final String key;
        int count, recent;
        Record(String key, int count, int recent) {
            this.key = key; this.count = count; this.recent = recent;
        }
    }

    private static final class Reader {
        final String encoded;
        int offset;
        Reader(String encoded, int offset) { this.encoded = encoded; this.offset = offset; }
        int number() {
            int value = 0, start = offset;
            while (offset < encoded.length()) {
                char c = encoded.charAt(offset++);
                if (c == ':' && offset > start + 1) return value;
                if (c < '0' || c > '9' || value > (Integer.MAX_VALUE - (c - '0')) / 10)
                    throw new IllegalArgumentException();
                value = value * 10 + c - '0';
            }
            throw new IllegalArgumentException();
        }
        String key(int length) {
            if (length > encoded.length() - offset) throw new IllegalArgumentException();
            String key = encoded.substring(offset, offset + length);
            offset += length;
            return key;
        }
    }
}
