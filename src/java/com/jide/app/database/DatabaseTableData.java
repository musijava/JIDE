package com.jide.app.database;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class DatabaseTableData {
    public static final int MAX_PAGE_SIZE = 10000;
    private DatabaseTableData() {}

    public static final class Cell {
        public final String display;
        public final Object value;
        public final boolean editable, truncated;
        Cell(String display, Object value, boolean editable, boolean truncated) {
            this.display = display; this.value = value; this.editable = editable; this.truncated = truncated;
        }
    }

    public static final class Row {
        public final List<Cell> cells;
        public final boolean editable;
        final DatabaseEngine.Table table;
        Row(DatabaseEngine.Table table, List<Cell> cells, boolean editable) {
            this.table = table;
            this.cells = Collections.unmodifiableList(new ArrayList<>(cells));
            this.editable = editable;
        }
    }

    public static final class Page {
        public final DatabaseEngine.Table table;
        public final List<DatabaseEngine.Column> columns;
        public final List<Row> rows;
        public final int offset, size;
        public final long rowOffset, totalRows;
        public final boolean hasMore, readOnly;
        public final String readOnlyReason;
        final Object sessionToken;
        Page(DatabaseEngine.Table table, List<DatabaseEngine.Column> columns, List<Row> rows,
                int offset, int size, boolean hasMore, boolean readOnly, String reason, Object sessionToken) {
            this(table, columns, rows, (long) offset, size,
                    (long) offset + rows.size() + (hasMore ? 1 : 0), readOnly, reason, sessionToken);
        }
        Page(DatabaseEngine.Table table, List<DatabaseEngine.Column> columns, List<Row> rows,
                long offset, int size, long totalRows, boolean readOnly, String reason, Object sessionToken) {
            this.table = table;
            this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
            // 旧调用方用小页时使用 offset；导航使用 rowOffset 且不做收窄。
            // Legacy callers use offset for small pages; navigation uses rowOffset without narrowing.
            this.offset = (int)Math.min(Integer.MAX_VALUE, offset); this.rowOffset = offset;
            this.size = size; this.totalRows = totalRows;
            this.hasMore = offset < totalRows && rows.size() < totalRows - offset;
            this.readOnly = readOnly; readOnlyReason = reason;
            this.sessionToken = sessionToken;
        }
        public long lastOffset() { return totalRows <= 0 ? 0 : ((totalRows - 1) / size) * size; }
    }

    public static final class FilterValues {
        public final DatabaseEngine.Column column;
        public final List<Cell> values;
        public final boolean hasMore;
        FilterValues(DatabaseEngine.Column column, List<Cell> values, boolean hasMore) {
            this.column = column;
            this.values = Collections.unmodifiableList(new ArrayList<>(values));
            this.hasMore = hasMore;
        }
    }

    public static String readOnlyReason(Page page, Row row, int columnIndex) {
        if (page == null || row == null || columnIndex < 0 || columnIndex >= page.columns.size()
                || columnIndex >= row.cells.size()) return "请先选择有效的数据单元格";
        if (page.readOnly) return page.readOnlyReason;
        DatabaseEngine.Column column = page.columns.get(columnIndex);
        Cell cell = row.cells.get(columnIndex);
        if (column.readOnlyReason != null) return column.readOnlyReason;
        if (cell.truncated) return "此单元格超过预览上限，无法使用不完整的原值安全修改";
        if (!cell.editable) return "此单元格的原值无法按 " + column.type + " 完整解析，仅支持查看";
        if (!row.editable) {
            for (int i = 0; i < row.cells.size(); i++) {
                Cell other = row.cells.get(i);
                DatabaseEngine.Column otherColumn = page.columns.get(i);
                if (other.truncated && supportedType(otherColumn))
                    return "此行的 " + otherColumn.name + " 包含截断值，无法安全核对原始数据";
                if (otherColumn.primaryKey && (other.display == null || !other.editable && !otherColumn.generated))
                    return "此行的主键 " + otherColumn.name + " 无法完整解析，不能安全定位";
            }
            return "此行包含无法完整解析的原值，不能安全核对并发修改";
        }
        return null;
    }

    public static boolean supportedType(DatabaseEngine.Column column) {
            // 多位的 BIT 是二进制位串，不是 setBoolean 处理的布尔值。
            // A multi-bit BIT is a binary bit string, not the boolean handled by setBoolean.
        return supportedType(column.jdbcType) && !(column.jdbcType == Types.BIT && column.size > 1);
    }

    public static boolean supportedType(int type) {
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
            case Types.DECIMAL: case Types.NUMERIC: case Types.FLOAT: case Types.REAL: case Types.DOUBLE:
            case Types.BOOLEAN: case Types.BIT: case Types.DATE: case Types.TIME: case Types.TIMESTAMP:
                return true;
            default: return false;
        }
    }

    public static Object parse(DatabaseEngine.Column column, String text, boolean isNull) {
        if (!supportedType(column)) throw new IllegalArgumentException("此列的数据类型仅支持预览");
        if (isNull) {
            if (!column.nullable) throw new IllegalArgumentException(column.name + " 不允许 NULL");
            return null;
        }
        String value = text == null ? "" : text;
        if (value.length() > DatabaseEngine.MAX_CELL_CHARS) throw new IllegalArgumentException("编辑值超过 " + DatabaseEngine.MAX_CELL_CHARS + " 个字符");
        try {
            switch (column.jdbcType) {
                case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
                    BigInteger integer = new BigInteger(value.trim());
                    boolean unsigned = column.type != null && column.type.toUpperCase(java.util.Locale.ROOT).contains("UNSIGNED");
                    int bits = column.jdbcType == Types.TINYINT ? 8 : column.jdbcType == Types.SMALLINT ? 16 : column.jdbcType == Types.INTEGER ? 32 : 64;
                    BigInteger min = unsigned ? BigInteger.ZERO : BigInteger.ONE.shiftLeft(bits - 1).negate();
                    BigInteger max = BigInteger.ONE.shiftLeft(unsigned ? bits : bits - 1).subtract(BigInteger.ONE);
                    if (integer.compareTo(min) < 0 || integer.compareTo(max) > 0) throw new IllegalArgumentException();
                    return bits == 64 && unsigned ? new BigDecimal(integer) : Long.valueOf(integer.longValue());
                case Types.DECIMAL: case Types.NUMERIC:
                    BigDecimal decimal = new BigDecimal(value.trim());
                    BigDecimal reduced = decimal.stripTrailingZeros();
                    int fraction = Math.max(0, reduced.scale());
                    int whole = Math.max(0, reduced.precision() - reduced.scale());
                    if ((column.scale >= 0 && fraction > column.scale)
                            || (column.size > 0 && whole > column.size - Math.max(0, column.scale))
                            || (column.type != null && column.type.toUpperCase(java.util.Locale.ROOT).contains("UNSIGNED") && decimal.signum() < 0))
                        throw new IllegalArgumentException();
                    return decimal;
                case Types.FLOAT: case Types.DOUBLE:
                    double number = Double.parseDouble(value.trim());
                    if (Double.isNaN(number) || Double.isInfinite(number)) throw new IllegalArgumentException();
                    return Double.valueOf(number);
                case Types.REAL:
                    float real = Float.parseFloat(value.trim());
                    if (Float.isNaN(real) || Float.isInfinite(real)) throw new IllegalArgumentException();
                    return Float.valueOf(real);
                case Types.BIT: case Types.BOOLEAN:
                    if ("1".equals(value) || "true".equalsIgnoreCase(value)) return Boolean.TRUE;
                    if ("0".equals(value) || "false".equalsIgnoreCase(value)) return Boolean.FALSE;
                    throw new IllegalArgumentException();
                case Types.DATE:
                    if (column.type != null && column.type.toUpperCase(java.util.Locale.ROOT).startsWith("YEAR")) {
                        String year = value.trim();
                        if (!year.matches("[0-9]{4}")) throw new IllegalArgumentException();
                        int numericYear = Integer.parseInt(year);
                        if (numericYear != 0 && (numericYear < 1901 || numericYear > 2155)) throw new IllegalArgumentException();
                        return year;
                    }
                    String dateInput = value.trim(); java.sql.Date date = java.sql.Date.valueOf(dateInput);
                    if (!dateInput.equals(date.toString())) throw new IllegalArgumentException();
                    return date;
                case Types.TIME:
                    String timeInput = value.trim();
                    if (!timeInput.matches("-?[0-9]{1,3}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,6})?")) throw new IllegalArgumentException();
                    String unsignedTime = timeInput.startsWith("-") ? timeInput.substring(1) : timeInput;
                    String[] pieces = unsignedTime.split(":");
                    if (Integer.parseInt(pieces[0]) > 838 || Integer.parseInt(pieces[1]) > 59
                            || Integer.parseInt(pieces[2].substring(0, 2)) > 59) throw new IllegalArgumentException();
                    // MySQL 的 TIME 是有符号时长，可以带小数，也可以超过 24 小时。
                    // MySQL TIME is a signed duration and may contain fractions or more than 24 hours.
                    if (timeInput.startsWith("-") || Integer.parseInt(pieces[0]) > 23 || timeInput.contains(".")) return timeInput;
                    if (pieces[0].length() == 1) timeInput = "0" + timeInput;
                    java.sql.Time time = java.sql.Time.valueOf(timeInput);
                    if (!timeInput.equals(time.toString())) throw new IllegalArgumentException();
                    return time;
                case Types.TIMESTAMP:
                    String timestampInput = value.trim();
                    if (!timestampInput.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?")) throw new IllegalArgumentException();
                    java.sql.Timestamp timestamp = java.sql.Timestamp.valueOf(timestampInput);
                    if (!timestamp.toString().substring(0, 19).equals(timestampInput.substring(0, 19))) throw new IllegalArgumentException();
                    return timestamp;
                default:
                    if (column.size > 0 && value.codePointCount(0, value.length()) > column.size) throw new IllegalArgumentException();
                    return value;
            }
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(column.name + " 的值不符合 " + column.type + " 类型");
        }
    }

    static boolean sameTable(DatabaseEngine.Table one, DatabaseEngine.Table two) {
        return equal(one.catalog, two.catalog) && equal(one.schema, two.schema) && equal(one.name, two.name) && equal(one.type, two.type);
    }
    private static boolean equal(Object one, Object two) { return one == null ? two == null : one.equals(two); }
}
