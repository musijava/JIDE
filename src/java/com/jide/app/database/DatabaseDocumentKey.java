package com.jide.app.database;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;

public final class DatabaseDocumentKey {
    private static final String PREFIX = "database://v1/";
    private static final int MAX_FIELD_CHARS = 1024;
    private static final int MAX_KEY_CHARS = 65536;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public enum Kind { TABLE, CONSOLE }

    public static final class Parsed {
        public final Kind kind;
        public final String profileId, catalog, schema, table, tableType, consoleId;
        private Parsed(Kind kind, String profileId, String catalog, String schema,
                String table, String tableType, String consoleId) {
            this.kind = kind;
            this.profileId = profileId;
            this.catalog = catalog;
            this.schema = schema;
            this.table = table;
            this.tableType = tableType;
            this.consoleId = consoleId;
        }
    }

    private DatabaseDocumentKey() { }

    public static String table(String profileId, DatabaseEngine.Table table) {
        if (table == null) throw invalid("请选择数据库表");
        return tableKey(profileId, table.catalog, table.schema, table.name, table.type);
    }

    public static String console(String profileId, String consoleId) {
        return PREFIX + "console/" + required(profileId) + "/" + required(consoleId);
    }

    /**
     * 只有本版本模型生成的完整规范 key 才返回 true。
     * True only for complete, canonical keys produced by this version of the model.
     */
    public static boolean isDatabase(String key) {
        if (key == null || !key.startsWith(PREFIX)) return false;
        try { parse(key); return true; }
        catch (IllegalArgumentException malformed) { return false; }
    }

    public static Parsed parse(String key) {
        if (key == null || key.length() > MAX_KEY_CHARS || !key.startsWith(PREFIX))
            throw invalid("数据库标签标识无效");
        String[] parts = key.substring(PREFIX.length()).split("/", -1);
        if (parts.length == 3 && parts[0].equals("console")) {
            String profile = decode(parts[1]), console = decode(parts[2]);
            if (!key.equals(console(profile, console))) throw invalid("数据库标签标识不是规范格式");
            return new Parsed(Kind.CONSOLE, profile, null, null, null, null, console);
        }
        if (parts.length == 6 && parts[0].equals("table")) {
            String profile = decode(parts[1]), catalog = decodeNullable(parts[2]);
            String schema = decodeNullable(parts[3]), table = decode(parts[4]), type = decode(parts[5]);
            if (!key.equals(tableKey(profile, catalog, schema, table, type)))
                throw invalid("数据库标签标识不是规范格式");
            return new Parsed(Kind.TABLE, profile, catalog, schema, table, type, null);
        }
        throw invalid("数据库标签标识类型或字段无效");
    }

    private static String tableKey(String profile, String catalog, String schema, String table, String type) {
        return PREFIX + "table/" + required(profile) + "/" + nullable(catalog) + "/"
                + nullable(schema) + "/" + required(table) + "/" + required(type);
    }

    private static String required(String value) {
        if (value == null || value.length() == 0) throw invalid("数据库标签标识字段不能为空");
        return encode(value);
    }

    private static String nullable(String value) { return value == null ? "n" : "s" + encode(value); }

    private static String decodeNullable(String value) {
        if (value.equals("n")) return null;
        if (value.startsWith("s")) return decode(value.substring(1));
        throw invalid("数据库标签可空字段格式无效");
    }

    private static String encode(String value) {
        if (value.length() > MAX_FIELD_CHARS) throw invalid("数据库标签字段过长");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw invalid("数据库标签字段包含无效 Unicode");
            } else if (Character.isLowSurrogate(c)) throw invalid("数据库标签字段包含无效 Unicode");
        }
        byte[] bytes = value.getBytes(UTF8);
        StringBuilder result = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 255;
            if (unreserved(c)) result.append((char) c);
            else result.append('%').append(HEX[c >>> 4]).append(HEX[c & 15]);
        }
        return result.toString();
    }

    private static String decode(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) throw invalid("数据库标签编码被截断");
                int high = hex(value.charAt(++i)), low = hex(value.charAt(++i));
                if (high < 0 || low < 0) throw invalid("数据库标签编码无效");
                bytes.write((high << 4) | low);
            } else if (unreserved(c)) bytes.write(c);
            else throw invalid("数据库标签包含未编码字符");
        }
        try {
            String decoded = UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            if (decoded.length() > MAX_FIELD_CHARS) throw invalid("数据库标签字段过长");
            return decoded;
        } catch (CharacterCodingException malformed) {
            throw invalid("数据库标签包含无效 UTF-8");
        }
    }

    private static boolean unreserved(int c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                || c == '-' || c == '.' || c == '_' || c == '~';
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
