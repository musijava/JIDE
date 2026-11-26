package com.jide.app.database;

import com.jide.app.util.MiniJson;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DatabaseConsoleSession {
    private static final int MAX_JSON_CHARS = 4 * 1024 * 1024;
    private static final int MAX_SOURCES = 64, MAX_DOCUMENTS = 128;
    private static final int MAX_SCHEMA_CHARS = 1024, MAX_KEY_CHARS = 16384;
    private final Map<String, Source> sources = new LinkedHashMap<String, Source>();

    private static final class Source {
        final String identity;
        String schema;
        final Map<String, Document> documents = new LinkedHashMap<String, Document>();
        Source(String identity) { this.identity = identity; }
    }
    private static final class Document {
        String schema,sql;
        Document(String schema) { this.schema = schema; }
    }

    public DatabaseConsoleSession() { }

    /**
     * 快照缺失、不受支持或格式错误时恢复为空会话。
     * Missing, unsupported or malformed snapshots restore an empty session.
     */
    public static DatabaseConsoleSession parse(String json) {
        DatabaseConsoleSession result = new DatabaseConsoleSession();
        if (!boundedJson(json)) return result;
        Map<String, Object> root = MiniJson.parseObject(json);
        if (root == null || !(root.get("version") instanceof Double)
                || (((Double) root.get("version")).doubleValue() != 1d
                        && ((Double) root.get("version")).doubleValue() != 2d)
                || !(root.get("sources") instanceof List)) return result;
        boolean restoreSql = ((Double) root.get("version")).doubleValue() == 2d;
        List<?> entries = (List<?>) root.get("sources");
        if (entries.size() > MAX_SOURCES) return result;
        Set<String> duplicateSources = new HashSet<String>();
        for (Object value : entries) {
            if (!(value instanceof Map)) continue;
            Map<?, ?> entry = (Map<?, ?>) value;
            String id = string(entry.get("id")), identity = string(entry.get("identity"));
            if (!validText(id, 128, false) || !id.equals(id.trim())
                    || !validIdentity(id, identity)) continue;
            if (duplicateSources.contains(id)) continue;
            if (result.sources.containsKey(id)) {
                result.sources.remove(id);
                duplicateSources.add(id);
                continue;
            }
            Source source = new Source(identity);
            String schema = string(entry.get("schema"));
            if (validSchema(schema)) source.schema = schema;
            Object rawDocuments = entry.get("documents");
            if (rawDocuments instanceof List && ((List<?>) rawDocuments).size() <= MAX_DOCUMENTS) {
                Set<String> duplicateDocuments = new HashSet<String>();
                for (Object rawDocument : (List<?>) rawDocuments) {
                    if (!(rawDocument instanceof Map)) continue;
                    Map<?, ?> document = (Map<?, ?>) rawDocument;
                    String key = string(document.get("key")), selected = string(document.get("schema"));
                    if (!validConsole(id, key) || !validSchema(selected) || duplicateDocuments.contains(key)) continue;
                    if (source.documents.containsKey(key)) {
                        source.documents.remove(key);
                        duplicateDocuments.add(key);
                    } else if (result.documentCount() + source.documents.size() < MAX_DOCUMENTS) {
                        Document saved = new Document(selected);
                        String sql = string(document.get("sql"));
                        if (restoreSql && validText(sql, MAX_JSON_CHARS, true)) saved.sql = sql;
                        source.documents.put(key, saved);
                    }
                }
            }
            if (source.schema != null || !source.documents.isEmpty()) result.sources.put(id, source);
        }
        return result;
    }

    /**
     * null 会清除该 source 及其 console；空字符串表示未选中任何数据库。
     * Null forgets the source and its consoles; the empty string records no selected database.
     */
    public void rememberSource(DatabaseProfile profile, String schema) {
        Source source = source(profile, false);
        if (!validProfile(profile)) return;
        if (schema == null) { sources.remove(profile.id); return; }
        if (!validSchema(schema)) return;
        if (source == null) source = source(profile, true);
        if (source != null) source.schema = schema;
    }

    /**
     * console 键归属于连接 profile，与其他已打开的 console 相互独立。
     * Console keys belong to the connection profile, independently of other open consoles.
     */
    public void rememberDocument(DatabaseProfile profile, String key, String schema) {
        if (!validProfile(profile) || !validConsole(profile.id, key)) return;
        Source source = source(profile, false);
        if (schema == null) {
            if (source != null) source.documents.remove(key);
            return;
        }
        if (!validSchema(schema)) return;
        if (source == null) source = source(profile, true);
        if (source != null && (source.documents.containsKey(key) || documentCount() < MAX_DOCUMENTS)) {
            Document document = source.documents.get(key);
            if (document == null) source.documents.put(key, new Document(schema));
            else document.schema = schema;
        }
    }

    /**
     * 保存完整缓冲区，绝不保存被截断的前缀。null 只清除其已提交的 SQL。
     * Saves the complete buffer, never a truncated prefix. Null forgets only its submitted SQL.
     */
    public boolean rememberExecution(DatabaseProfile profile, String key, String sql) {
        if (!validProfile(profile) || !validConsole(profile.id, key)
                || sql != null && !validText(sql, MAX_JSON_CHARS, true)) return false;
        Source source = source(profile, false);
        if (source == null) {
            if (sql == null) return true;
            source = source(profile, true);
        }
        if (source == null) return false;
        Document document = source.documents.get(key);
        boolean created = document == null;
        if (created) {
            if (sql == null) return true;
            if (documentCount() >= MAX_DOCUMENTS) return false;
            document = new Document("");source.documents.put(key, document);
        }
        String previous = document.sql;document.sql = sql;
        if (toJson().length() <= MAX_JSON_CHARS) return true;
        if (created) source.documents.remove(key);
        else document.sql = previous;
        return false;
    }

    public String sourceSchema(DatabaseProfile profile) {
        Source source = source(profile, false);
        return source == null ? null : source.schema;
    }

    public String documentSchema(DatabaseProfile profile, String key) {
        if (!validProfile(profile) || !validConsole(profile.id, key)) return null;
        Source source = source(profile, false);
        Document document = source == null ? null : source.documents.get(key);
        return document == null ? null : document.schema;
    }

    public String documentSql(DatabaseProfile profile, String key) {
        if (!validProfile(profile) || !validConsole(profile.id, key)) return null;
        Source source = source(profile, false);
        Document document = source == null ? null : source.documents.get(key);
        return document == null ? null : document.sql;
    }

    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("version", Integer.valueOf(2));
        List<Object> entries = new ArrayList<Object>();
        for (Map.Entry<String, Source> stored : sources.entrySet()) {
            Source source = stored.getValue();
            if (source.schema == null && source.documents.isEmpty()) continue;
            Map<String, Object> entry = new LinkedHashMap<String, Object>();
            entry.put("id", stored.getKey());
            entry.put("identity", source.identity);
            if (source.schema != null) entry.put("schema", source.schema);
            List<Object> documents = new ArrayList<Object>();
            for (Map.Entry<String, Document> selected : source.documents.entrySet()) {
                Map<String, Object> document = new LinkedHashMap<String, Object>();
                document.put("key", selected.getKey());
                document.put("schema", selected.getValue().schema);
                if (selected.getValue().sql != null) document.put("sql", selected.getValue().sql);
                documents.add(document);
            }
            entry.put("documents", documents);
            entries.add(entry);
        }
        root.put("sources", entries);
        return MiniJson.write(root);
    }

    private Source source(DatabaseProfile profile, boolean create) {
        if (!validProfile(profile)) return null;
        String identity = identity(profile);
        Source stored = sources.get(profile.id);
        if (stored != null && !stored.identity.equals(identity)) {
            // 连接已变更，无法恢复先前连接的数据库上下文。
            // A changed connection cannot recover an earlier connection's database context.
            sources.remove(profile.id);
            stored = null;
        }
        if (stored == null && create && sources.size() < MAX_SOURCES) {
            stored = new Source(identity);
            sources.put(profile.id, stored);
        }
        return stored;
    }

    private int documentCount() {
        int count = 0;
        for (Source source : sources.values()) count += source.documents.size();
        return count;
    }

    private static String identity(DatabaseProfile profile) {
        return MiniJson.write(Arrays.asList(profile.type.name(), profile.host, Integer.valueOf(profile.port),
                profile.user, profile.database, Boolean.valueOf(profile.tls)));
    }

    private static boolean validIdentity(String id, String identity) {
        if (identity == null || identity.length() > 4096 || !boundedJson(identity)) return false;
        Object parsed = MiniJson.parse(identity);
        if (!(parsed instanceof List)) return false;
        List<?> values = (List<?>) parsed;
        if (values.size() != 6 || !(values.get(2) instanceof Double) || !(values.get(5) instanceof Boolean)) return false;
        String type = string(values.get(0)), host = string(values.get(1));
        String user = string(values.get(3)), database = string(values.get(4));
        double port = ((Double) values.get(2)).doubleValue();
        if (!validText(type, 16, false) || !validText(host, 253, false)
                || !validText(user, 256, true) || !validText(database, 256, true)
                || port < 1d || port > 65535d || port != Math.rint(port)) return false;
        try {
            DatabaseCatalog.Type kind = DatabaseCatalog.Type.valueOf(type);
            DatabaseProfile profile = new DatabaseProfile(id, "session", kind, kind.defaultDriverVersion,
                    host, (int) port, database, user, ((Boolean) values.get(5)).booleanValue());
            return identity.equals(identity(profile));
        } catch (IllegalArgumentException malformed) { return false; }
    }

    private static boolean validProfile(DatabaseProfile profile) {
        return profile != null && validText(profile.id, 128, false)
                && validText(profile.host, 253, false) && validText(profile.user, 256, true)
                && validText(profile.database, 256, true);
    }

    private static boolean validConsole(String profileId, String key) {
        if (key == null || key.length() > MAX_KEY_CHARS) return false;
        try {
            DatabaseDocumentKey.Parsed parsed = DatabaseDocumentKey.parse(key);
            return parsed.kind == DatabaseDocumentKey.Kind.CONSOLE && profileId.equals(parsed.profileId);
        } catch (IllegalArgumentException malformed) { return false; }
    }

    private static boolean validSchema(String value) { return validText(value, MAX_SCHEMA_CHARS, true); }
    private static String string(Object value) { return value instanceof String ? (String) value : null; }

    private static boolean validText(String value, int limit, boolean emptyAllowed) {
        if (value == null || value.length() > limit || !emptyAllowed && value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0) return false;
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }

    /**
     * MiniJson 仍是解析器；其递归遍历前先拒绝过大或过深的输入。
     * MiniJson remains the parser; reject oversized/deep inputs before its recursive walk.
     */
    private static boolean boundedJson(String json) {
        if (json == null || json.length() > MAX_JSON_CHARS) return false;
        int depth = 0;
        boolean quoted = false, escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (quoted) {
                if (c < 0x20) return false;
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '{' || c == '[') { if (++depth > 8) return false; }
            else if (c == '}' || c == ']') { if (--depth < 0) return false; }
        }
        return !quoted && depth == 0;
    }
}
