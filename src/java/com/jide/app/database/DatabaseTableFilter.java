package com.jide.app.database;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.nio.charset.StandardCharsets;

public final class DatabaseTableFilter {
    public final String column;
    public final List<String> values;
    public final boolean includeNull;

    public DatabaseTableFilter(String column, List<String> values, boolean includeNull) {
        if (column == null || column.isEmpty()) throw new IllegalArgumentException("请选择筛选字段");
        if (values == null) throw new IllegalArgumentException("筛选值不能为空列表引用");
        if (values.size() > DatabaseEngine.MAX_ROWS) throw new IllegalArgumentException("单字段筛选值过多");
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null) throw new IllegalArgumentException("请使用 NULL 选项筛选空值");
            if (value.length() > DatabaseEngine.MAX_CELL_CHARS) throw new IllegalArgumentException("筛选值过长");
            unique.add(value);
        }
        this.column = column;
        this.values = Collections.unmodifiableList(new ArrayList<>(unique));
        this.includeNull = includeNull;
    }

    /**
     * 可读的 WHERE 表达式镜像。执行仍使用绑定值，直到用户编辑这段表达式。
     * Readable WHERE mirror. Execution keeps using bound values until a user edits this expression.
     */
    public static String toWhere(String raw, List<DatabaseTableFilter> filters, List<DatabaseEngine.Column> columns) {
        String base = raw == null ? "" : raw.trim();
        checkLength(base.length());
        if (filters == null || filters.isEmpty()) return base;
        if (filters.size() > DatabaseEngine.MAX_COLUMNS) throw new IllegalArgumentException("筛选字段过多");
        StringBuilder sql = new StringBuilder();
        if (!base.isEmpty()) sql.append('(').append(base).append(')');
        LinkedHashSet<String> names = new LinkedHashSet<>();
        int parameters = 0;
        for (DatabaseTableFilter filter : filters) {
            if (filter == null || !names.add(filter.column)) throw new IllegalArgumentException("无效或重复的字段筛选");
            DatabaseEngine.Column column = null;
            if (columns != null) for (DatabaseEngine.Column candidate : columns)
                if (candidate.name.equals(filter.column)) { column = candidate; break; }
            if (column == null) throw new IllegalArgumentException("未知筛选字段: " + filter.column);
            if (!DatabaseTableData.supportedType(column)) throw new IllegalArgumentException("此字段类型暂不支持按值筛选");
            parameters += filter.values.size();
            if (parameters > DatabaseEngine.MAX_ROWS) throw new IllegalArgumentException("筛选值总数过多");
            if (sql.length() > 0) sql.append(" AND ");
            sql.append('(');
            String name = DatabaseEngine.quoteIdentifier(column.name);
            if (!filter.values.isEmpty()) {
                sql.append(name).append(" IN (");
                boolean first = true;
                for (String input : filter.values) {
                    if (!first) sql.append(", ");
                    first = false;
                    Object value = DatabaseTableData.parse(column, input, false);
                    if (value instanceof Number) sql.append(value.toString());
                    else if (value instanceof Boolean) sql.append((Boolean) value ? '1' : '0');
                    else sql.append(literal(value.toString()));
                    checkLength(sql.length());
                }
                sql.append(')');
                if (filter.includeNull) sql.append(" OR ").append(name).append(" IS NULL");
            } else if (filter.includeNull) sql.append(name).append(" IS NULL");
            else sql.append("1 = 0");
            sql.append(')');
            checkLength(sql.length());
        }
        return sql.toString();
    }

    private static String literal(String value) {
        boolean hex = false;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) == '\\' || Character.isISOControl(value.charAt(i))) { hex = true; break; }
        // 双写单引号在普通模式与 NO_BACKSLASH_ESCAPES 模式下都安全。
        // Doubled apostrophes are safe in both normal and NO_BACKSLASH_ESCAPES SQL modes.
        if (!hex) return "'" + value.replace("'", "''") + "'";
        StringBuilder result = new StringBuilder("CONVERT(X'");
        for (byte current : value.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = current & 255;
            result.append("0123456789ABCDEF".charAt(unsigned >>> 4)).append("0123456789ABCDEF".charAt(unsigned & 15));
        }
        return result.append("' USING utf8mb4)").toString();
    }

    private static void checkLength(int length) {
        if (length > 65536) throw new IllegalArgumentException("筛选条件超过 65536 个字符，请缩小字段值选择范围");
    }
}
