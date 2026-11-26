package com.jide.app.database;

import java.io.InputStream;
import java.io.Reader;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.LinkedHashMap;

public final class DatabaseEngine implements AutoCloseable {
    public interface Progress { void onProgress(String message); }
    public interface DriverProvider { Driver load(DatabaseProfile profile, Progress progress) throws Exception; }

    public static final int DEFAULT_ROWS = 200;
    public static final int MAX_ROWS = 1000;
    public static final int MAX_CELL_CHARS = 4096;
    public static final int MAX_COLUMNS = 256;
    public static final int QUERY_TIMEOUT_SECONDS = 30;
    private static final int VALIDATION_TIMEOUT_SECONDS = 5;
    private static final long VALIDATION_IDLE_NANOS = 30L * 1000000000L;
    private static final int MAX_RESULT_CHARS = 2 * 1024 * 1024;
    private static final int MAX_OBJECTS = 5000;
    private final DriverProvider provider;
    private final Progress progress;
    private final Object operationLock = new Object();
    private final Object stateLock = new Object();
    private Connection connection, pendingConnection;
    private ClassLoader connectionLoader;
    // 成功登录的凭据只留在内存中，并在显式断开时清除。
    // Successful credentials remain in memory only, and are revoked on explicit disconnect.
    private DatabaseProfile reconnectProfile;
    private String reconnectPassword;
    private long lastActivityNanos;
    private Boolean connectionAutoCommit;
    private boolean connectionMayHaveTransaction;
    // 串行工作线程的状态；DDL 会让受影响对象已有的可编辑页失效。
    // Serial-worker state; DDL invalidates existing editable pages for its affected objects.
    private final Map<String, Long> tableSchemaEpochs = new java.util.HashMap<>();
    private Statement activeStatement;
    private Thread operationThread;
    private long generation;
    private boolean closed;

    private static final class PageSession {
        final Connection connection;
        final String tableKey;
        final long schemaEpoch;
        PageSession(Connection connection, String tableKey, long schemaEpoch) {
            this.connection = connection; this.tableKey = tableKey; this.schemaEpoch = schemaEpoch;
        }
    }

    private long tableSchemaEpoch(String key) {
        Long value = tableSchemaEpochs.get(key);
        return value == null ? 0 : value;
    }

    private boolean currentPageSession(Object value, Table table, Connection session) {
        if (!(value instanceof PageSession)) return false;
        PageSession stamp = (PageSession) value;
        return stamp.connection == session && stamp.tableKey.equals(tableIdentifier(table))
                && stamp.schemaEpoch == tableSchemaEpoch(stamp.tableKey);
    }

    public DatabaseEngine(DriverProvider provider) { this(provider, null); }
    public DatabaseEngine(DriverProvider provider, Progress progress) {
        if (provider == null) throw new IllegalArgumentException("驱动提供器不能为空");
        this.provider = provider;
        this.progress = progress;
    }

    public static final class ConnectionInfo {
        public final String productName, productVersion, driverName, driverVersion;
        ConnectionInfo(DatabaseMetaData meta) throws SQLException {
            productName = shortText(meta.getDatabaseProductName(), 256);
            productVersion = shortText(meta.getDatabaseProductVersion(), 256);
            driverName = shortText(meta.getDriverName(), 256);
            driverVersion = shortText(meta.getDriverVersion(), 256);
        }
    }

    public static final class Table {
        public final String catalog, schema, name, type;
        public Table(String catalog, String schema, String name, String type) {
            if (name == null || name.length() == 0) throw new IllegalArgumentException("表名不能为空");
            this.catalog = catalog;
            this.schema = schema;
            this.name = name;
            this.type = type == null ? "TABLE" : type;
        }
        @Override public String toString() { return name; }
    }

    public static final class Column {
        public final String name, type, defaultValue, readOnlyReason;
        public final int size, jdbcType, scale;
        public final boolean nullable, nullabilityKnown, primaryKey, autoIncrement, generated, editable, hasDefault, requiredForInsert;
        Column(ResultSet rs, Set<String> keys) throws SQLException {
            name = shortText(rs.getString("COLUMN_NAME"), 256);
            type = shortText(rs.getString("TYPE_NAME"), 256);
            size = rs.getInt("COLUMN_SIZE");
            int nullability=rs.getInt("NULLABLE");
            nullabilityKnown=nullability==DatabaseMetaData.columnNoNulls||nullability==DatabaseMetaData.columnNullable;
            nullable = nullability==DatabaseMetaData.columnNullable;
            defaultValue = shortText(optionalMetadata(rs, "COLUMN_DEF"), MAX_CELL_CHARS);
            jdbcType = rs.getInt("DATA_TYPE");
            scale = rs.getInt("DECIMAL_DIGITS");
            primaryKey = keys.contains(name);
            autoIncrement = "YES".equalsIgnoreCase(optionalMetadata(rs, "IS_AUTOINCREMENT"));
            generated = "YES".equalsIgnoreCase(optionalMetadata(rs, "IS_GENERATEDCOLUMN"));
            hasDefault = defaultValue != null;
            requiredForInsert = !nullable && !hasDefault && !autoIncrement && !generated;
            // AUTO_INCREMENT 只是一种默认值生成策略；显式给值与修改仍然合法。
            // AUTO_INCREMENT is a default-generation policy; explicit values and edits remain legal.
            readOnlyReason = generated ? "此字段是数据库计算的生成列，不能直接修改"
                    : !DatabaseTableData.supportedType(this) ? "此字段类型 " + type + " 目前仅支持完整性受限的预览" : null;
            editable = readOnlyReason == null;
        }
        private static String optionalMetadata(ResultSet rs, String name) {
            try { return rs.getString(name); } catch (SQLException ignored) { return null; }
        }
    }

    public static final class Result {
        public final List<String> columns;
        public final List<List<String>> rows;
        public final int updateCount;
        public final boolean truncated;
        public final long elapsedMillis;
        public final long rowOffset,totalRows,pageIndex,pageCount;
        public final int pageSize;
        public final boolean hasPrevious,hasNext,paged;
        Result(List<String> columns, List<List<String>> rows, int updateCount, boolean truncated, long started) {
            this(columns,rows,updateCount,truncated,Math.max(0L,(System.nanoTime()-started)/1000000L),0,rows.size(),0,1,rows.size(),false);
        }
        Result(List<String> columns,List<List<String>> rows,int updateCount,boolean truncated,long elapsedMillis,
                long rowOffset,long totalRows,long pageIndex,long pageCount,int pageSize,boolean paged) {
            this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
            List<List<String>> copy = new ArrayList<>();
            for (List<String> row : rows) copy.add(Collections.unmodifiableList(row));
            this.rows = Collections.unmodifiableList(copy);
            this.updateCount = updateCount;
            this.truncated = truncated;
            this.elapsedMillis=elapsedMillis;this.rowOffset=rowOffset;this.totalRows=totalRows;this.pageIndex=pageIndex;this.pageCount=pageCount;this.pageSize=pageSize;this.paged=paged;
            hasPrevious=paged&&pageIndex>0;hasNext=paged&&pageIndex+1<pageCount;
        }
    }

    private final class Operation implements AutoCloseable {
        final Thread thread = Thread.currentThread();
        final ClassLoader originalLoader = thread.getContextClassLoader();
        final long token;
        Connection session;
        Operation(boolean needsConnection) throws SQLException { this(needsConnection, -1L); }
        Operation(boolean needsConnection, long expectedToken) throws SQLException {
            synchronized (stateLock) {
                if (closed) throw new SQLException("数据库会话已关闭");
                if (thread.isInterrupted()) throw new SQLException("操作已取消");
                if (expectedToken >= 0 && expectedToken != generation) throw new SQLException("操作已取消");
                if (needsConnection && connection == null && reconnectProfile == null) throw new SQLException("请先连接数据库");
                token = generation;
                session = connection;
                operationThread = thread;
                if (needsConnection && connectionLoader != null) thread.setContextClassLoader(connectionLoader);
            }
            if (needsConnection) {
                try { prepareConnection(this); }
                catch (SQLException | RuntimeException | Error failure) { close(); throw failure; }
            }
        }
        void check() throws SQLException {
            synchronized (stateLock) {
                if (closed || token != generation || thread.isInterrupted()) throw new SQLException("操作已取消");
            }
        }
        void statement(Statement statement) throws SQLException {
            synchronized (stateLock) { check(); activeStatement = statement; }
        }
        @Override public void close() {
            thread.setContextClassLoader(originalLoader);
            synchronized (stateLock) {
                if (operationThread == thread) operationThread = null;
                activeStatement = null;
                pendingConnection = null;
                if (session != null && session == connection) lastActivityNanos = System.nanoTime();
                // 本引擎自身的中断之后，执行器线程仍可复用。
                // Executor threads can be reused after this engine's own interrupt.
                if (token != generation) Thread.interrupted();
            }
        }
    }

    public ConnectionInfo connect(DatabaseProfile profile, String password) throws Exception {
        synchronized (operationLock) {
            try (Operation operation = new Operation(false)) {
                Connection candidate = null;
                boolean installed = false;
                try {
                    candidate = open(profile, password, operation);
                    ConnectionInfo info = new ConnectionInfo(candidate.getMetaData());
                    boolean autoCommit = candidate.getAutoCommit();
                    operation.check();
                    Connection previous;
                    synchronized (stateLock) {
                        operation.check();
                        previous = connection;
                        connection = candidate;
                        connectionLoader = Thread.currentThread().getContextClassLoader();
                        reconnectProfile = profile;
                        reconnectPassword = password;
                        lastActivityNanos = System.nanoTime();
                        connectionAutoCommit = autoCommit;
                        connectionMayHaveTransaction = false;
                        pendingConnection = null;
                        installed = true;
                    }
                    if (previous != null) asynchronous("JIDE database replace", () -> closeQuietly(previous));
                    return info;
                } catch (Exception ex) { throw connectionFailure(ex, password); }
                finally { if (!installed) closeCandidate(candidate); }
            }
        }
    }

    public ConnectionInfo testConnection(DatabaseProfile profile, String password) throws Exception {
        synchronized (operationLock) {
            try (Operation operation = new Operation(false)) {
                Connection candidate = null;
                try {
                    candidate = open(profile, password, operation);
                    ConnectionInfo info = new ConnectionInfo(candidate.getMetaData());
                    operation.check();
                    return info;
                } catch (Exception ex) { throw connectionFailure(ex, password); }
                finally { closeCandidate(candidate); }
            }
        }
    }

    /**
     * 用一个独立的临时会话完成认证，不保留这次凭据。
     * Authenticate an independent, temporary session without retaining these credentials.
     */
    public void verifyPassword(DatabaseProfile profile, String password) throws SQLException {
        try { testConnection(profile, password); }
        catch (SQLException failure) { throw failure; }
        catch (Exception failure) { throw connectionFailure(failure, password); }
    }

    private Connection open(DatabaseProfile profile, String password, Operation operation) throws Exception {
        if (profile == null) throw new IllegalArgumentException("连接配置不能为空");
        Driver driver = provider.load(profile, message -> {
            synchronized (stateLock) {
                if (generation != operation.token || closed) return;
            }
            if (progress != null) progress.onProgress(message);
        });
        operation.check();
        if (driver == null) throw new SQLException("数据库驱动未加载");
        Thread.currentThread().setContextClassLoader(driver.getClass().getClassLoader());
        Connection candidate = driver.connect(profile.jdbcUrl(), profile.connectionProperties(password));
        if (candidate == null) throw new SQLException("所选驱动不接受此数据库连接地址");
        try {
            synchronized (stateLock) { operation.check(); pendingConnection = candidate; }
        } catch (SQLException canceled) { closeQuietly(candidate); throw canceled; }
        return candidate;
    }

    public boolean isConnected() { synchronized (stateLock) { return connection != null && !closed; } }

    /**
     * 供界面判定用的缓存状态；真正的健康检查与重连在工作线程上执行。
     * Cached state for UI gates; actual health checks and reconnection run on the worker.
     */
    public boolean hasReconnectSettings() { synchronized (stateLock) { return reconnectProfile != null && !closed; } }

    private void prepareConnection(Operation operation) throws SQLException {
        operation.check();
        Connection previous = operation.session;
        boolean stale = false;
        if (previous != null) {
            try {
                stale = previous.isClosed();
                long idle;
                synchronized (stateLock) { idle = System.nanoTime() - lastActivityNanos; }
                if (!stale && idle >= VALIDATION_IDLE_NANOS) stale = !validate(previous, operation);
            } catch (SQLException error) {
                operation.check();
                if (!connectionLost(error, previous)) throw error;
                stale = true;
            }
            operation.check();
            if (stale) {
                Boolean autoCommit;
                boolean manual;
                synchronized (stateLock) { autoCommit = connectionAutoCommit; manual = connectionMayHaveTransaction; }
                discardSession(previous);
                operation.session = null;
                if (!Boolean.TRUE.equals(autoCommit) || manual)
                    throw new SQLException("连接已失效，原 SQL 事务状态不能恢复；请重新连接并核对数据库内容", "25000");
            }
        }
        if (operation.session != null) return;
        DatabaseProfile profile;
        String password;
        synchronized (stateLock) { operation.check(); profile = reconnectProfile; password = reconnectPassword; }
        if (profile == null) throw new SQLException("请先连接数据库");
        if (progress != null) progress.onProgress("连接已失效，正在重新连接数据库…");
        Connection candidate = null;
        boolean installed = false;
        try {
            candidate = open(profile, password, operation);
            boolean autoCommit = candidate.getAutoCommit();
            synchronized (stateLock) {
                operation.check();
                connection = candidate;
                connectionLoader = operation.thread.getContextClassLoader();
                lastActivityNanos = System.nanoTime();
                connectionAutoCommit = autoCommit;
                connectionMayHaveTransaction = false;
                operation.session = candidate;
                pendingConnection = null;
                installed = true;
            }
        } catch (Exception error) {
            throw connectionFailure(error, password);
        }
        finally { if (!installed) closeCandidate(candidate); }
    }

    private boolean validate(Connection session, Operation operation) throws SQLException {
        boolean supported = true;
        boolean valid = false;
        try { valid = session.isValid(VALIDATION_TIMEOUT_SECONDS); }
        catch (SQLFeatureNotSupportedException unsupported) { supported = false; }
        catch (AbstractMethodError | NoSuchMethodError unsupported) { supported = false; }
        operation.check();
        if (supported) return valid;
        // Connector/J 3.x/5.x 与旧版 MariaDB 驱动可能早于 JDBC 4 的 isValid。
        // Connector/J 3.x/5.x and old MariaDB drivers can predate JDBC 4 isValid.
        try (Statement statement = session.createStatement()) {
            operation.statement(statement);
            try { statement.setQueryTimeout(VALIDATION_TIMEOUT_SECONDS); }
            catch (SQLFeatureNotSupportedException ignored) { }
            try (ResultSet result = statement.executeQuery("SELECT 1")) {
                boolean next = result.next();
                operation.check();
                return next;
            }
        } finally { clearStatement(); }
    }

    private interface ConnectedTask<T> { T run(Operation operation) throws SQLException; }

    /**
     * 只有可信的读取操作会选择单次重试；用户 SQL 从不参与。
     * Only trusted read operations opt into a single retry; user SQL never opts in.
     */
    private <T> T connected(boolean retryRead, ConnectedTask<T> task) throws SQLException {
        synchronized (operationLock) {
            final long requestToken;
            synchronized (stateLock) { requestToken = generation; }
            for (int attempt = 0; ; attempt++) {
                try (Operation operation = new Operation(true, requestToken)) {
                    boolean autoCommit;
                    boolean manual;
                    synchronized (stateLock) { autoCommit = Boolean.TRUE.equals(connectionAutoCommit); manual = connectionMayHaveTransaction; }
                    try {
                        autoCommit = operation.session.getAutoCommit();
                        rememberAutoCommit(operation, autoCommit);
                        T value = task.run(operation);
                        try { rememberAutoCommit(operation, operation.session.getAutoCommit()); }
                        catch (SQLException stateFailure) {
                            if (connectionLost(stateFailure, operation.session)) discardSession(operation.session);
                            else synchronized (stateLock) { if (connection == operation.session) connectionAutoCommit = null; }
                        }
                        return value;
                    }
                    catch (SQLException error) {
                        if (!connectionLost(error, operation.session)) throw error;
                        discardSession(operation.session);
                        if (retryRead && attempt == 0 && autoCommit && !manual && hasReconnectSettings()) {
                            operation.check();
                            continue;
                        }
                        throw error;
                    }
                }
            }
        }
    }

    private void rememberAutoCommit(Operation operation, boolean automatic) {
        synchronized (stateLock) {
            if (connection == operation.session) {
                connectionAutoCommit = automatic;
            }
        }
    }

    private void transactionSql(Operation operation, String sql, boolean success) {
        String text = sql.trim();
        // 忽略普通的开头注释，但把 MySQL 可执行注释保留为未知状态。
        // Ignore ordinary leading comments, but retain MySQL executable comments as unknown state.
        while (true) {
            if (text.startsWith("/*") && !text.startsWith("/*!") && !text.startsWith("/*M!")) {
                int end = text.indexOf("*/", 2); if (end < 0) break;
                text = text.substring(end + 2).trim();
            } else if (text.startsWith("--") || text.startsWith("#")) {
                int end = text.indexOf('\n'); if (end < 0) { text = ""; break; }
                text = text.substring(end + 1).trim();
            } else break;
        }
        String command = text.toUpperCase(java.util.Locale.ROOT);
        boolean ended = command.matches("(?:COMMIT|ROLLBACK)(?:\\s+WORK)?\\s*;?")
                || command.matches("SET\\s+(?:(?:SESSION|LOCAL)\\s+)?(?:@@(?:SESSION\\.|LOCAL\\.)?)?`?AUTOCOMMIT`?\\s*=\\s*(?:1|ON|TRUE)\\s*;?");
        boolean maybe = command.matches("(?s)(?:BEGIN\\b|START\\s+TRANSACTION\\b|CALL\\b|SET\\b|COMMIT\\b|ROLLBACK\\b).*")
                || command.contains("/*!") || command.contains("/*M!");
        synchronized (stateLock) {
            if (connection != operation.session) return;
            if (success && ended) connectionMayHaveTransaction = false;
            else if (!success && maybe) connectionMayHaveTransaction = true;
        }
    }

    private static boolean connectionLost(SQLException error, Connection session) {
        Set<Throwable> seen = Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        java.util.ArrayDeque<Throwable> pending = new java.util.ArrayDeque<>();
        pending.add(error);
        while (!pending.isEmpty()) {
            Throwable item = pending.removeFirst();
            if (!seen.add(item)) continue;
            if (item instanceof java.net.SocketException || item instanceof java.net.SocketTimeoutException) return true;
            if (item instanceof SQLException) {
                SQLException sql = (SQLException) item;
                String state = sql.getSQLState();
                if (state != null && state.startsWith("08")) return true;
                if (sql instanceof java.sql.SQLRecoverableException || sql instanceof java.sql.SQLNonTransientConnectionException
                        || sql instanceof java.sql.SQLTransientConnectionException) return true;
                String message = sql.getMessage();
                if (message != null) {
                    String lower = message.toLowerCase(java.util.Locale.ROOT);
                    if (lower.contains("no operations allowed after connection closed")
                            || lower.contains("communications link failure") || lower.contains("connection is closed")
                            || lower.contains("connection has been closed") || lower.contains("connection was closed")) return true;
                }
                SQLException next = sql.getNextException();
                if (next != null) pending.add(next);
            }
            if (item.getCause() != null) pending.add(item.getCause());
        }
        if (session != null) try { return session.isClosed(); } catch (SQLException ignored) { }
        return false;
    }

    /**
     * SQLState 的 28 类表示认证/授权失败，而不是网络超时。
     * SQLState class 28 is an authentication/authorization failure, not a network timeout.
     */
    public static boolean isAuthenticationFailure(Throwable error) {
        if (error == null) return false;
        Set<Throwable> seen = Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        java.util.ArrayDeque<Throwable> pending = new java.util.ArrayDeque<>();
        pending.add(error);
        while (!pending.isEmpty()) {
            Throwable item = pending.removeFirst();
            if (!seen.add(item)) continue;
            if (item instanceof SQLException) {
                SQLException sql = (SQLException) item;
                String state = sql.getSQLState();
                if (state != null && state.startsWith("28")) return true;
                if (sql.getNextException() != null) pending.add(sql.getNextException());
            }
            if (item.getCause() != null) pending.add(item.getCause());
        }
        return false;
    }

    public List<String> schemas() throws SQLException {
        return connected(true, operation -> {
                List<String> names = new ArrayList<>();
                DatabaseMetaData meta = operation.session.getMetaData();
                try (ResultSet rs = meta.getCatalogs(); Statement statement = metadataStatement(operation, rs)) {
                    while (rs.next()) { operation.check(); addObject(names, rs.getString("TABLE_CAT")); }
                }
                clearStatement();
                if (names.isEmpty()) {
                    try (ResultSet rs = meta.getSchemas(); Statement statement = metadataStatement(operation, rs)) {
                        while (rs.next()) { operation.check(); addObject(names, rs.getString("TABLE_SCHEM")); }
                    } catch (SQLFeatureNotSupportedException ignored) { }
                }
                operation.check();
                if (names.isEmpty()) addObject(names, operation.session.getCatalog());
                return Collections.unmodifiableList(names);
        });
    }

    private static void addObject(List<String> names, String name) throws SQLException {
        if (name == null || name.length() == 0 || names.contains(name)) return;
        if (names.size() >= MAX_OBJECTS) throw new SQLException("数据库对象超过 " + MAX_OBJECTS + " 个，请缩小范围");
        names.add(name);
    }

    public List<Table> tables(String schema) throws SQLException {
        return connected(true, operation -> {
                List<Table> result = new ArrayList<>();
                try (ResultSet rs = operation.session.getMetaData().getTables(schema, null, "%", new String[] {"TABLE", "VIEW"});
                        Statement statement = metadataStatement(operation, rs)) {
                    while (rs.next()) {
                        operation.check();
                        if (result.size() >= MAX_OBJECTS) throw new SQLException("表数量超过 " + MAX_OBJECTS + " 个");
                        String catalog = rs.getString("TABLE_CAT");
                        result.add(new Table(catalog == null ? schema : catalog, rs.getString("TABLE_SCHEM"),
                                rs.getString("TABLE_NAME"), rs.getString("TABLE_TYPE")));
                    }
                }
                operation.check();
                return Collections.unmodifiableList(result);
        });
    }

    public List<Column> columns(Table table) throws SQLException {
        if (table == null) throw new IllegalArgumentException("请选择表");
        return connected(true, operation -> readColumns(table, operation));
    }

    private List<Column> readColumns(Table table, Operation operation) throws SQLException {
        List<Column> result = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        DatabaseMetaData meta = operation.session.getMetaData();
        try (ResultSet rs = meta.getPrimaryKeys(table.catalog, table.schema, table.name);
                Statement statement = metadataStatement(operation, rs)) {
            while (rs.next()) { operation.check(); keys.add(rs.getString("COLUMN_NAME")); }
        } catch (SQLFeatureNotSupportedException ignored) { }
        String escape = meta.getSearchStringEscape();
        try (ResultSet rs = meta.getColumns(table.catalog, escapedPattern(table.schema, escape),
                escapedPattern(table.name, escape), "%"); Statement statement = metadataStatement(operation, rs)) {
            while (rs.next()) {
                operation.check();
                if (result.size() >= MAX_OBJECTS) throw new SQLException("列数量超过 " + MAX_OBJECTS + " 个");
                result.add(new Column(rs, keys));
            }
        }
        operation.check();
        return Collections.unmodifiableList(result);
    }

    private static String escapedPattern(String value, String escape) {
        if (value == null || escape == null || escape.length() == 0) return value;
        return value.replace(escape, escape + escape).replace("%", escape + "%").replace("_", escape + "_");
    }

    private Statement metadataStatement(Operation operation, ResultSet rs) throws SQLException {
        Statement statement;
        try { statement = rs.getStatement(); }
        catch (SQLFeatureNotSupportedException ignored) { return null; }
        if (statement != null) {
            try { operation.statement(statement); }
            catch (SQLException canceled) { try { statement.close(); } catch (SQLException ignored) { } throw canceled; }
        }
        return statement;
    }

    private void clearStatement() { synchronized (stateLock) { activeStatement = null; } }

    public static String quoteIdentifier(String name) {
        if (name == null || name.length() == 0) throw new IllegalArgumentException("数据库对象名称不能为空");
        return "`" + name.replace("`", "``") + "`";
    }

    public Result preview(Table table, int limit) throws SQLException {
        if (table == null) throw new IllegalArgumentException("请选择表");
        String owner = table.catalog != null && !table.catalog.isEmpty() ? table.catalog : table.schema;
        String identifier = owner == null || owner.isEmpty() ? quoteIdentifier(table.name)
                : quoteIdentifier(owner) + "." + quoteIdentifier(table.name);
        int rows = rowLimit(limit);
        return executeInternal("SELECT * FROM " + identifier + " LIMIT " + (rows + 1), rows, null, true);
    }

    private static int rowLimit(int limit) {
        if (limit < 1 || limit > MAX_ROWS) throw new IllegalArgumentException("结果行数应为 1–" + MAX_ROWS);
        return limit;
    }

    private static String tableIdentifier(Table table) {
        if (table == null) throw new IllegalArgumentException("请选择表");
        String owner = table.catalog != null && !table.catalog.isEmpty() ? table.catalog : table.schema;
        return owner == null || owner.isEmpty() ? quoteIdentifier(table.name)
                : quoteIdentifier(owner) + "." + quoteIdentifier(table.name);
    }

    /**
     * WHERE 是显式输入的 SQL；名称与分页数字绝不来自原始 SQL 输入。
     * WHERE is explicitly entered SQL; names and paging numbers never come from raw SQL input.
     */
    public DatabaseTableData.Page page(Table table, String where, String orderColumn, boolean ascending,
            int offset, int size) throws SQLException {
        return page(table, where, Collections.emptyList(), orderColumn, ascending, offset, size);
    }
    public DatabaseTableData.Page page(Table table, String where, String orderColumn, boolean ascending,
            long offset, int size) throws SQLException {
        return page(table, where, Collections.emptyList(), orderColumn, ascending, offset, size);
    }

    /**
     * 表头筛选使用不可变的取值选择与带类型的绑定参数，并以 AND 组合。
     * Header filters use immutable value selections and typed bind parameters, combined with AND.
     */
    public DatabaseTableData.Page page(Table table, String where, List<DatabaseTableFilter> filters,
            String orderColumn, boolean ascending, int offset, int size) throws SQLException {
        return page(table, where, filters, orderColumn, ascending, (long)offset, size);
    }
    public DatabaseTableData.Page page(Table table, String where, List<DatabaseTableFilter> filters,
            String orderColumn, boolean ascending, long offset, int size) throws SQLException {
        if (offset < 0) throw new IllegalArgumentException("页偏移不能为负数");
        if(size < 1 || size > DatabaseTableData.MAX_PAGE_SIZE)throw new IllegalArgumentException("每页行数应为 1–"+DatabaseTableData.MAX_PAGE_SIZE);
        String filter = rawFilter(where);
        List<DatabaseTableFilter> selections = copyFilters(filters);
        // 显式输入的 WHERE 表达式可能调用带副作用的函数。
        // An explicitly entered WHERE expression can call a function with side effects.
        return connected(filter.isEmpty(), operation -> {
                List<Column> columns = readColumns(table, operation);
                if (columns.isEmpty() || columns.size() > MAX_COLUMNS) throw new SQLException("无法读取表列或表超过 " + MAX_COLUMNS + " 列");
                Set<String> names = new HashSet<>();
                boolean hasKey = false, supportedKey = true;
                StringBuilder sql = new StringBuilder("SELECT SQL_CALC_FOUND_ROWS ");
                for (Column column : columns) {
                    names.add(column.name);
                    if (sql.length() > 27) sql.append(", ");
                    sql.append(quoteIdentifier(column.name));
                    if (column.primaryKey) { hasKey = true; supportedKey &= DatabaseTableData.supportedType(column); }
                }
                String reason = !"TABLE".equalsIgnoreCase(table.type) ? "视图仅支持查看"
                        : !hasKey ? "此表没有主键，仅支持查看" : !supportedKey ? "此表主键类型仅支持预览" : null;
                sql.append(" FROM ").append(tableIdentifier(table));
                EditSql selection = filterSql(columns, filter, selections, null);
                sql.append(selection.sql);
                if (orderColumn != null && !orderColumn.isEmpty()) {
                    if (!names.contains(orderColumn)) throw new IllegalArgumentException("排序列不属于此表");
                    sql.append(" ORDER BY ").append(quoteIdentifier(orderColumn)).append(ascending ? " ASC" : " DESC");
                    for (Column column : columns) if (column.primaryKey && !column.name.equals(orderColumn))
                        sql.append(", ").append(quoteIdentifier(column.name)).append(" ASC");
                } else {
                    boolean firstKey = true;
                    for (Column column : columns) if (column.primaryKey) {
                        sql.append(firstKey ? " ORDER BY " : ", ").append(quoteIdentifier(column.name)).append(" ASC");
                        firstKey = false;
                    }
                }
                sql.append(" LIMIT ").append(size + 1).append(" OFFSET ").append(offset);
                List<DatabaseTableData.Row> rows = new ArrayList<>();
                int totalChars = 0;
                try (Statement statement = selection.values.isEmpty() ? operation.session.createStatement()
                        : operation.session.prepareStatement(sql.toString())) {
                    operation.statement(statement);
                    // SQL LIMIT 限定预览行数。在下一个 Statement 上改动 JDBC maxRows，
                    // 会让 Connector/J 在 FOUND_ROWS() 之前发出 SET SQL_SELECT_LIMIT。
                    // SQL LIMIT bounds preview rows. A JDBC maxRows change on the next Statement
                    // can make Connector/J issue SET SQL_SELECT_LIMIT before FOUND_ROWS().
                    statement.setMaxRows(0);
                    timeout(statement);
                    if (statement instanceof PreparedStatement) {
                        for (int i = 0; i < selection.values.size(); i++)
                            bind((PreparedStatement) statement, i + 1, selection.columns.get(i), selection.values.get(i));
                    }
                    try (ResultSet rs = statement instanceof PreparedStatement
                            ? ((PreparedStatement) statement).executeQuery() : statement.executeQuery(sql.toString())) {
                        while (rs.next()) {
                            operation.check();
                            if (rows.size() == size || totalChars >= MAX_RESULT_CHARS) break;
                            List<DatabaseTableData.Cell> cells = new ArrayList<>();
                            boolean rowEditable = reason == null;
                            for (int i = 0; i < columns.size(); i++) {
                                Column column = columns.get(i);
                                int cap = Math.max(1, Math.min(MAX_CELL_CHARS, MAX_RESULT_CHARS - totalChars));
                                String display = readCell(rs, i + 1, column.jdbcType, cap);
                                boolean truncated = display != null && display.endsWith("…") && display.length() >= cap;
                                if (display != null) totalChars += display.length();
                                boolean supported = DatabaseTableData.supportedType(column);
                                Object value = null;
                                boolean valid = supported && !truncated;
                                if (valid && display != null) {
                                    try { value = DatabaseTableData.parse(column, display, false); }
                                    catch (IllegalArgumentException badValue) { valid = false; }
                                }
                                if ((column.primaryKey && (display == null || !valid)) || (supported && !valid)) rowEditable = false;
                                cells.add(new DatabaseTableData.Cell(display, value, valid && column.editable, truncated));
                            }
                            rows.add(new DatabaseTableData.Row(table, cells, rowEditable));
                        }
                    }
                }
                // 这必须紧跟在同一串行会话上的分页 SELECT 之后。
                // 它读取服务端的计数，不会把任意 WHERE 再求值一次。
                // This must immediately follow the page SELECT on the same serialized session.
                // It reads the server's count, without evaluating an arbitrary WHERE a second time.
                long totalRows;
                try(Statement statement=operation.session.createStatement()){
                    operation.statement(statement);timeout(statement);operation.check();
                    try(ResultSet count=statement.executeQuery("SELECT FOUND_ROWS()")){
                        if(!count.next())throw new SQLException("数据库未返回分页总行数");
                        String value=count.getString(1);
                        try{totalRows=Long.parseLong(value);}catch(RuntimeException invalid){throw new SQLException("数据库返回的总行数无效",invalid);}
                        if(totalRows<0)throw new SQLException("数据库返回的总行数无效");
                    }
                }
                operation.check();
                String tableKey = tableIdentifier(table);
                long epoch = tableSchemaEpoch(tableKey);
                tableSchemaEpochs.put(tableKey, epoch);
                return new DatabaseTableData.Page(table, columns, rows, offset, size, totalRows,
                        reason != null, reason, new PageSession(operation.session, tableKey, epoch));
        });
    }

    /**
     * 在其余生效筛选条件下的有界候选值；被查询列自身的筛选不计入。
     * Bounded candidates under the other active filters; the queried column's own selection is
     * excluded.
     */
    public DatabaseTableData.FilterValues distinctValues(Table table, String columnName, String where,
            List<DatabaseTableFilter> filters, String search, int limit) throws SQLException {
        return distinctValues(table,columnName,where,filters,search,limit,true);
    }

    /**
     * 排序方向属于本列，而不是某个无关的表排序表达式。
     * Direction belongs to this column, rather than an unrelated table sort expression.
     */
    public DatabaseTableData.FilterValues distinctValues(Table table, String columnName, String where,
            List<DatabaseTableFilter> filters, String search, int limit, boolean ascending) throws SQLException {
        rowLimit(limit);
        String filter = rawFilter(where);
        List<DatabaseTableFilter> selections = copyFilters(filters);
        String searchText = search == null ? "" : search;
        if (searchText.length() > MAX_CELL_CHARS) throw new IllegalArgumentException("搜索值过长");
        return connected(filter.isEmpty(), operation -> {
            List<Column> columns = readColumns(table, operation);
            Column column = findColumn(columns, columnName);
            if (!DatabaseTableData.supportedType(column)) throw new IllegalArgumentException("此字段类型暂不支持按值筛选");
            EditSql selection = filterSql(columns, filter, selections, column.name);
            StringBuilder sql = new StringBuilder("SELECT DISTINCT ").append(quoteIdentifier(column.name))
                    .append(" FROM ").append(tableIdentifier(table)).append(selection.sql);
            if (!searchText.isEmpty()) sql.append(selection.sql.isEmpty() ? " WHERE " : " AND ")
                    .append("CAST(").append(quoteIdentifier(column.name)).append(" AS CHAR) LIKE ? ESCAPE '='");
            sql.append(" ORDER BY ").append(quoteIdentifier(column.name)).append(ascending?" ASC LIMIT ":" DESC LIMIT ").append(limit + 1);
            boolean prepared = !selection.values.isEmpty() || !searchText.isEmpty();
            List<DatabaseTableData.Cell> candidates = new ArrayList<>();
            boolean hasMore = false;
            try (Statement statement = prepared ? operation.session.prepareStatement(sql.toString())
                    : operation.session.createStatement()) {
                operation.statement(statement); statement.setMaxRows(limit + 1); timeout(statement);
                if (prepared) {
                    PreparedStatement parameters = (PreparedStatement) statement;
                    for (int i = 0; i < selection.values.size(); i++)
                        bind(parameters, i + 1, selection.columns.get(i), selection.values.get(i));
                    if (!searchText.isEmpty()) parameters.setString(selection.values.size() + 1,
                            "%" + searchText.replace("=", "==").replace("%", "=%").replace("_", "=_") + "%");
                }
                try (ResultSet rs = prepared ? ((PreparedStatement) statement).executeQuery() : statement.executeQuery(sql.toString())) {
                    while (rs.next()) {
                        operation.check();
                        if (candidates.size() == limit) { hasMore = true; break; }
                        candidates.add(filterCandidate(rs, column));
                    }
                }
            }
            operation.check();
            return new DatabaseTableData.FilterValues(column, candidates, hasMore);
        });
    }

    private static DatabaseTableData.Cell filterCandidate(ResultSet result, Column column) throws SQLException {
        String display = readCell(result, 1, column.jdbcType, MAX_CELL_CHARS);
        boolean truncated = display != null && display.endsWith("…") && display.length() >= MAX_CELL_CHARS;
        Object value = null;
        boolean complete = !truncated;
        if (display != null && complete) {
            try { value = DatabaseTableData.parse(column, display, false); }
            catch (IllegalArgumentException invalid) { complete = false; }
        }
        return new DatabaseTableData.Cell(display, value, complete, truncated);
    }

    private static String rawFilter(String where) {
        String filter = where == null ? "" : where.trim();
        if (filter.length() > 65536) throw new IllegalArgumentException("筛选条件过长");
        return filter;
    }

    private static List<DatabaseTableFilter> copyFilters(List<DatabaseTableFilter> filters) {
        if (filters == null) return Collections.emptyList();
        if (filters.size() > MAX_COLUMNS) throw new IllegalArgumentException("筛选字段过多");
        List<DatabaseTableFilter> result = new ArrayList<>(filters);
        for (DatabaseTableFilter filter : result) if (filter == null) throw new IllegalArgumentException("无效的字段筛选");
        return Collections.unmodifiableList(result);
    }

    private static EditSql filterSql(List<Column> columns, String raw, List<DatabaseTableFilter> filters, String excluding) throws SQLException {
        StringBuilder sql = new StringBuilder();
        List<Column> bindings = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        Set<String> names = new HashSet<>();
        if (!raw.isEmpty()) sql.append(" WHERE (").append(raw).append(')');
        for (DatabaseTableFilter filter : filters) {
            Column column = findColumn(columns, filter.column);
            if (!names.add(column.name)) throw new IllegalArgumentException("同一字段不能重复筛选");
            if (column.name.equals(excluding)) continue;
            if (!DatabaseTableData.supportedType(column)) throw new IllegalArgumentException("此字段类型暂不支持按值筛选");
            if (values.size() + filter.values.size() > MAX_ROWS) throw new IllegalArgumentException("筛选值总数过多");
            sql.append(sql.length() == 0 ? " WHERE (" : " AND (");
            if (!filter.values.isEmpty()) {
                sql.append(quoteIdentifier(column.name)).append(" IN (");
                boolean firstValue = true;
                for (String input : filter.values) {
                    if (!firstValue) sql.append(", ");
                    firstValue = false;
                    sql.append('?');
                    bindings.add(column); values.add(DatabaseTableData.parse(column, input, false));
                }
                sql.append(')');
                if (filter.includeNull) sql.append(" OR ").append(quoteIdentifier(column.name)).append(" IS NULL");
            } else if (filter.includeNull) sql.append(quoteIdentifier(column.name)).append(" IS NULL");
            else sql.append("1 = 0");
            sql.append(')');
        }
        return new EditSql(sql.toString(), bindings, values);
    }

    public String ddl(Table table) throws SQLException {
        return connected(true, operation -> {
            try (Statement statement = operation.session.createStatement()) {
                operation.statement(statement);
                statement.setMaxRows(1); timeout(statement);
                try (ResultSet rs = statement.executeQuery("SHOW CREATE TABLE " + tableIdentifier(table))) {
                    if (!rs.next()) throw new SQLException("数据库未返回建表语句");
                    String value = readCell(rs, 2, Types.LONGVARCHAR, 256 * 1024);
                    operation.check();
                    return value;
                }
            }
        });
    }

    /**
     * 读取完整的服务端定义，包括 JDBC 列元数据里没有的属性。
     * Reads complete server definitions, including attributes absent from JDBC column metadata.
     */
    public DatabaseTableStructure tableStructure(Table table) throws SQLException {
        if (table == null || !"TABLE".equalsIgnoreCase(table.type))
            throw new IllegalArgumentException("只能修改普通数据表的结构");
        return connected(true, operation -> readTableStructure(table, operation));
    }

    private DatabaseTableStructure readTableStructure(Table table, Operation operation) throws SQLException {
        boolean noBackslashEscapes;
        try (Statement statement = operation.session.createStatement()) {
            operation.statement(statement); timeout(statement); statement.setMaxRows(1);
            try (ResultSet mode = statement.executeQuery("SELECT @@SESSION.sql_mode")) {
                if (!mode.next()) throw new SQLException("无法读取数据库 SQL 模式，未修改表结构");
                String value = mode.getString(1);
                noBackslashEscapes = value != null && java.util.Arrays.asList(value.toUpperCase(java.util.Locale.ROOT)
                        .split(",")).contains("NO_BACKSLASH_ESCAPES");
            }
            operation.check();
            try (ResultSet result = statement.executeQuery("SHOW CREATE TABLE " + tableIdentifier(table))) {
                if (!result.next()) throw new SQLException("数据库未返回完整建表语句");
                StringBuilder sql = new StringBuilder();
                try (Reader reader = result.getCharacterStream(2)) {
                    if (reader == null) throw new SQLException("数据库未返回完整建表语句");
                    char[] buffer = new char[4096]; int count;
                    while ((count = reader.read(buffer)) != -1) {
                        operation.check();
                        if (sql.length() + count > 1024 * 1024) throw new SQLException("建表语句超过 1 MiB，未截断或修改结构");
                        sql.append(buffer, 0, count);
                    }
                } catch (java.io.IOException error) {
                    throw new SQLException("读取完整建表语句失败", error);
                }
                operation.check();
                try { return DatabaseTableStructure.parse(table, sql.toString(), noBackslashEscapes); }
                catch (IllegalArgumentException error) { throw new SQLException(error.getMessage(), error); }
            }
        }
    }

    public static final class StructureChangeFailure extends SQLException {
        public final boolean requiresRecheck;
        public StructureChangeFailure(Throwable cause, boolean requiresRecheck) {
            super(cause.getMessage()==null?cause.getClass().getSimpleName():cause.getMessage(),
                    cause instanceof SQLException?((SQLException)cause).getSQLState():null,
                    cause instanceof SQLException?((SQLException)cause).getErrorCode():0,cause);
            this.requiresRecheck=requiresRecheck;
        }
    }
    /**
     * 未归类的失败一律按保守处理，直到结构被显式核对。
     * Unclassified failures remain conservative until the structure is explicitly checked.
     */
    public static boolean structureRequiresRecheck(Throwable failure) {
        return !(failure instanceof StructureChangeFailure)||((StructureChangeFailure)failure).requiresRecheck;
    }

    /**
     * 只执行一条已审阅的 ALTER，并先取一次新的基线。MySQL/MariaDB 的 DDL 会隐式提交。
     * One reviewed ALTER, with a fresh baseline check. MySQL/MariaDB DDL implicitly commits.
     */
    public DatabaseTableStructure applyTableStructure(DatabaseTableStructure.Plan plan) throws SQLException {
        if (plan == null) throw new IllegalArgumentException("表结构修改不能为空");
        final boolean[] changed={false};
        try{return connected(false, operation -> {
          try {
            boolean manual;
            synchronized (stateLock) { manual = connectionMayHaveTransaction; }
            if (manual || !operation.session.getAutoCommit())
                throw new SQLException("当前连接已有手动事务或事务状态无法确认；请先提交或回滚 SQL 控制台事务，再修改表结构", "25000");
            DatabaseTableStructure current = readTableStructure(plan.snapshot.table, operation);
            if (!plan.snapshot.sameSchema(current)) {
                changed[0]=true;
                throw new SQLException("表结构已改变，请重新读取并核对字段后再次预览修改");
            }
            boolean sent = false, applied = false;
            try (Statement statement = operation.session.createStatement()) {
                operation.statement(statement); timeout(statement);
                operation.check();
                sent = true;changed[0]=true;
                statement.execute(plan.sql);
                applied = true; operation.check();
            } catch (SQLException error) {
                boolean cancelled;
                synchronized (stateLock) { cancelled = closed || operation.token != generation || operation.thread.isInterrupted(); }
                if (sent && (connectionLost(error, operation.session) || applied || cancelled))
                    throw new SQLException("表结构修改结果无法确认，未自动重试；请重新连接并读取表结构核对后再操作", "08007", error);
                if(sent){
                    // 旧版服务端可能只执行了 ALTER 的一部分。
                    // 连接健康加上一个服务端错误，本身并不能证明每个子句都被拒绝。
                    // Older servers can partially apply an ALTER. A healthy connection and
                    // a server error alone do not prove that every clause was rejected.
                    try { changed[0]=!plan.snapshot.sameSchema(readTableStructure(plan.snapshot.table,operation)); }
                    catch(SQLException checkFailure){
                        error.addSuppressed(checkFailure);
                        if(connectionLost(checkFailure,operation.session))
                            throw new SQLException("表结构修改结果无法确认，未自动重试；请重新连接并读取表结构核对后再操作","08007",error);
                    }
                }
                throw error;
            }
            try { return readTableStructure(plan.snapshot.table, operation); }
            catch (SQLException error) {
                throw new SQLException("表结构修改已执行，但无法重新读取结构；请重新加载并核对字段，不要重复执行修改", error.getSQLState(), error);
            }
          } finally {
            // 持有 operationLock 直到旧数据页失效。
            // 已确认未发生变化的拒绝，则保持这些页可写、可见内容原样。
            // Hold operationLock until old data pages are invalidated. Confirmed unchanged
            // rejection keeps those pages writable and leaves their visible content intact.
            if(changed[0]){
                String tableKey=tableIdentifier(plan.snapshot.table);
                tableSchemaEpochs.put(tableKey,tableSchemaEpoch(tableKey)+1);
            }
          }
        });}catch(SQLException failure){throw new StructureChangeFailure(failure,changed[0]);}
    }

    /**
     * 执行与建表预览中完全一致的不可变 SQL，从不重试 DDL。
     * Executes the same immutable SQL shown in the create-table preview, never retries DDL.
     */
    public Table createTable(DatabaseTableDefinition definition)throws SQLException{
        if(definition==null)throw new IllegalArgumentException("请填写新表定义");Table table=definition.table();executeTableDdl(table,definition.sql());return table;
    }
    public void dropTable(Table table)throws SQLException{
        requireOwnedTable(table);executeTableDdl(table,"DROP TABLE "+tableIdentifier(table)+";");
    }
    public void dropTable(DatabaseTableStructure snapshot)throws SQLException{
        if(snapshot==null)throw new IllegalArgumentException("请先重新读取并确认删除的数据表结构");
        requireOwnedTable(snapshot.table);executeTableDdl(snapshot.table,"DROP TABLE "+tableIdentifier(snapshot.table)+";",snapshot);
    }
    /**
     * 只删除一次显式指定的数据库，并保留已有的手动事务。
     * Drop one explicitly named database once, preserving existing manual transactions.
     */
    public void dropSchema(String schema)throws SQLException{
        DatabaseTableDefinition.validateObjectName(schema);
        String identifier=quoteIdentifier(schema),prefix=identifier+".";
        connected(false,operation->{
            DatabaseProfile profile;boolean manual;
            synchronized(stateLock){profile=reconnectProfile;manual=connectionMayHaveTransaction;}
            if(profile==null||profile.type!=DatabaseCatalog.Type.MYSQL&&profile.type!=DatabaseCatalog.Type.MARIADB)
                throw new SQLFeatureNotSupportedException("删除数据库仅支持 MySQL 和 MariaDB");
            if(manual||!operation.session.getAutoCommit())throw new SQLException("当前连接已有手动事务或事务状态无法确认；请先提交或回滚 SQL 控制台事务，再删除数据库","25000");
            boolean sent=false,applied=false;
            try(Statement statement=operation.session.createStatement()){
                operation.statement(statement);timeout(statement);operation.check();
                for(Map.Entry<String,Long> entry:tableSchemaEpochs.entrySet())
                    if(entry.getKey().startsWith(prefix))entry.setValue(entry.getValue()+1);
                sent=true;statement.execute("DROP DATABASE "+identifier+";");applied=true;operation.check();
            }catch(SQLException error){
                boolean cancelled;synchronized(stateLock){cancelled=closed||operation.token!=generation||operation.thread.isInterrupted();}
                if(sent&&(applied||cancelled||connectionLost(error,operation.session)))throw new SQLException("删除数据库的结果无法确认，未自动重试；请重新连接并核对数据库后再操作","08007",error);
                throw error;
            }
            return null;
        });
    }
    private static void requireOwnedTable(Table table){
        if(table==null||!"TABLE".equalsIgnoreCase(table.type))throw new IllegalArgumentException("此操作只支持普通数据表");
        String owner=table.catalog!=null&&!table.catalog.isEmpty()?table.catalog:table.schema;
        DatabaseTableDefinition.validateObjectName(owner);DatabaseTableDefinition.validateObjectName(table.name);
    }
    private void executeTableDdl(Table table,String sql)throws SQLException{
        executeTableDdl(table,sql,null);
    }
    private void executeTableDdl(Table table,String sql,DatabaseTableStructure snapshot)throws SQLException{
        requireOwnedTable(table);
        connected(false,operation->{
            boolean manual;synchronized(stateLock){manual=connectionMayHaveTransaction;}
            if(manual||!operation.session.getAutoCommit())throw new SQLException("当前连接已有手动事务或事务状态无法确认；请先提交或回滚 SQL 控制台事务，再创建或删除表","25000");
            if(snapshot!=null&&!snapshot.sameSchema(readTableStructure(table,operation)))throw new SQLException("数据表结构已改变，请重新读取并核对后再次预览删除");
            boolean sent=false,applied=false;
            try(Statement statement=operation.session.createStatement()){
                operation.statement(statement);timeout(statement);operation.check();
                String key=tableIdentifier(table);tableSchemaEpochs.put(key,tableSchemaEpoch(key)+1);
                sent=true;statement.execute(sql);applied=true;operation.check();
            }catch(SQLException error){
                boolean cancelled;synchronized(stateLock){cancelled=closed||operation.token!=generation||operation.thread.isInterrupted();}
                if(sent&&(applied||cancelled||connectionLost(error,operation.session)))throw new SQLException("创建或删除表的结果无法确认，未自动重试；请重新连接并核对数据表后再操作","08007",error);
                throw error;
            }
            return null;
        });
    }
    public DatabaseExport.Report exportTable(Table table,boolean includeData,java.io.OutputStream output)throws SQLException{
        return export(table,null,includeData,output);
    }
    public DatabaseExport.Report exportSchema(String schema,boolean includeData,java.io.OutputStream output)throws SQLException{
        DatabaseTableDefinition.validateObjectName(schema);return export(null,schema,includeData,output);
    }
    private DatabaseExport.Report export(Table table,String schema,boolean includeData,java.io.OutputStream output)throws SQLException{
        return connected(false,operation->{
            boolean manual;synchronized(stateLock){manual=connectionMayHaveTransaction;}
            if(manual||!operation.session.getAutoCommit())throw new SQLException("当前连接已有手动事务或事务状态无法确认；请先提交或回滚 SQL 控制台事务，再导出","25000");
            boolean mysql;synchronized(stateLock){mysql=reconnectProfile!=null&&reconnectProfile.type==DatabaseCatalog.Type.MYSQL;}
            return DatabaseExport.write(operation.session,table,schema,includeData,output,mysql,new DatabaseExport.Control(){
                public void statement(Statement statement)throws SQLException{operation.statement(statement);}
                public void check()throws SQLException{operation.check();}
            });
        });
    }

    private static void timeout(Statement statement) throws SQLException {
        try { statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS); }
        catch (SQLFeatureNotSupportedException ignored) { }
    }

    /**
     * 把所有暂存的改动一起提交，回滚之后仍保留它们。
     * Commits all staged changes together, retaining them after any rollback.
     */
    public int submit(DatabaseTableEdits edits) throws SQLException {
        if (edits == null) throw new IllegalArgumentException("暂存内容不能为空");
        return connected(false, operation -> {
                if (!currentPageSession(edits.sessionToken, edits.table, operation.session))
                    throw new SQLException("连接或表结构已改变；暂存修改已保留，请重新加载表并核对数据库内容后再处理草稿");
                boolean manual;
                synchronized (stateLock) { manual = connectionMayHaveTransaction; }
                if (manual || !operation.session.getAutoCommit())
                    throw new SQLException("当前连接已有手动事务或事务状态无法确认；暂存修改已保留，请先提交或回滚 SQL 控制台事务");
                List<DatabaseTableEdits.Change> changes = edits.beginSubmission();
                if (changes.isEmpty()) { edits.finishSubmission(true); return 0; }
                boolean transaction = false, committed = false, healthy = true, commitAttempted = false;
                int total = 0;
                try {
                    requireTransactionalTable(edits.table, operation);
                    try { operation.session.setAutoCommit(false); transaction = true; }
                    catch (SQLException beginFailure) { healthy = false; throw beginFailure; }
                    for (DatabaseTableEdits.Change change : changes) {
                        operation.check();
                        EditSql sql = editSql(edits, change);
                        try (PreparedStatement statement = operation.session.prepareStatement(sql.sql)) {
                            operation.statement(statement); timeout(statement);
                            for (int i = 0; i < sql.values.size(); i++) bind(statement, i + 1, sql.columns.get(i), sql.values.get(i));
                            operation.check();
                            int affected = statement.executeUpdate();
                            operation.check();
                            if (affected != 1) throw new SQLException("数据库内容已改变或无法唯一定位行；已回滚全部暂存修改");
                            total += affected;
                        }
                    }
                    operation.check();
                    commitAttempted = true;
                    operation.session.commit(); committed = true;
                    return total;
                } finally {
                    if (transaction && !committed) {
                        try { operation.session.rollback(); }
                        catch (SQLException rollbackFailure) { healthy = false; }
                    }
                    if (transaction && healthy) {
                        try { operation.session.setAutoCommit(true); }
                        catch (SQLException restoreFailure) { healthy = false; }
                    }
                    if (!healthy || (commitAttempted && !committed)) discardSession(operation.session);
                    edits.finishSubmission(committed);
                    if (commitAttempted && !committed) {
                        throw new SQLException("提交结果无法确认，连接已关闭；暂存修改已保留且未自动重试，请重新加载表并核对数据库内容后再处理草稿", "08007");
                    }
                    if (!healthy && !committed)
                        throw new SQLException("事务回滚或状态恢复失败，连接已关闭；暂存修改已保留且未自动重试，请重新加载表并核对数据库内容后再处理草稿", "08007");
                }
        });
    }

    private static final class EditSql {
        final String sql;
        final List<Column> columns;
        final List<Object> values;
        EditSql(String sql, List<Column> columns, List<Object> values) { this.sql = sql; this.columns = columns; this.values = values; }
    }

    private void requireTransactionalTable(Table table, Operation operation) throws SQLException {
        if (!operation.session.getMetaData().supportsTransactions()) throw new SQLException("当前驱动不支持事务，此表仅支持查看");
        String catalog = table.catalog != null && !table.catalog.isEmpty() ? table.catalog
                : table.schema != null && !table.schema.isEmpty() ? table.schema : operation.session.getCatalog();
        if (catalog == null || catalog.isEmpty()) throw new SQLException("无法确定表数据库，不能安全提交");
        try (PreparedStatement statement = operation.session.prepareStatement(
                "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
            operation.statement(statement); timeout(statement);
            statement.setString(1, catalog); statement.setString(2, table.name);
            try (ResultSet rs = statement.executeQuery()) {
                operation.check();
                if (!rs.next() || !"InnoDB".equalsIgnoreCase(rs.getString(1)))
                    throw new SQLException("表数据提交仅支持 InnoDB 事务表；其他存储引擎仅支持查看");
            }
        }
    }

    private static EditSql editSql(DatabaseTableEdits edits, DatabaseTableEdits.Change change) throws SQLException {
        List<Column> bindColumns = new ArrayList<>(); List<Object> values = new ArrayList<>();
        StringBuilder sql = new StringBuilder();
        if (change.kind == DatabaseTableEdits.Kind.INSERT) {
            sql.append("INSERT INTO ").append(tableIdentifier(edits.table));
            if (change.values.isEmpty()) sql.append(" () VALUES ()");
            else {
                StringBuilder marks = new StringBuilder(); sql.append(" (");
                for (Map.Entry<String, Object> value : change.values.entrySet()) {
                    if (!bindColumns.isEmpty()) { sql.append(", "); marks.append(", "); }
                    sql.append(quoteIdentifier(value.getKey())); marks.append('?');
                    bindColumns.add(findColumn(edits.columns, value.getKey())); values.add(value.getValue());
                }
                sql.append(") VALUES (").append(marks).append(')');
            }
        } else {
            if (change.original == null || !change.original.editable) throw new SQLException("暂存行无法安全定位");
            if (change.kind == DatabaseTableEdits.Kind.DELETE) sql.append("DELETE FROM ").append(tableIdentifier(edits.table));
            else {
                sql.append("UPDATE ").append(tableIdentifier(edits.table)).append(" SET ");
                for (Map.Entry<String, Object> value : change.values.entrySet()) {
                    if (!bindColumns.isEmpty()) sql.append(", ");
                    sql.append(quoteIdentifier(value.getKey())).append(" = ?");
                    bindColumns.add(findColumn(edits.columns, value.getKey())); values.add(value.getValue());
                }
                if (bindColumns.isEmpty()) throw new SQLException("没有待更新列");
            }
            sql.append(" WHERE "); boolean first = true, hasKey = false;
            for (int i = 0; i < edits.columns.size(); i++) {
                Column column = edits.columns.get(i);
                DatabaseTableData.Cell cell = change.original.cells.get(i);
                if (column.primaryKey) hasKey = true;
                if (!DatabaseTableData.supportedType(column)) continue;
                if (cell.truncated) throw new SQLException("原始行包含截断数据，不能提交");
                if (!first) sql.append(" AND "); first = false;
                if (stringType(column.jdbcType))
                    sql.append("CAST(").append(quoteIdentifier(column.name)).append(" AS BINARY) <=> CAST(? AS BINARY)");
                else sql.append(quoteIdentifier(column.name)).append(" <=> ?");
                bindColumns.add(column); values.add(cell.value);
            }
            if (!hasKey || first) throw new SQLException("此表没有可安全定位的主键");
        }
        return new EditSql(sql.toString(), bindColumns, values);
    }

    private static Column findColumn(List<Column> columns, String name) throws SQLException {
        for (Column column : columns) if (column.name.equals(name)) return column;
        throw new SQLException("未知列");
    }

    private static boolean stringType(int type) {
        return type == Types.CHAR || type == Types.VARCHAR || type == Types.LONGVARCHAR
                || type == Types.NCHAR || type == Types.NVARCHAR || type == Types.LONGNVARCHAR;
    }

    private static void bind(PreparedStatement statement, int index, Column column, Object value) throws SQLException {
        if (value == null) { statement.setNull(index, column.jdbcType); return; }
        switch (column.jdbcType) {
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
                if (value instanceof java.math.BigDecimal) statement.setBigDecimal(index, (java.math.BigDecimal) value);
                else statement.setLong(index, ((Number) value).longValue()); break;
            case Types.DECIMAL: case Types.NUMERIC: statement.setBigDecimal(index, (java.math.BigDecimal) value); break;
            case Types.FLOAT: case Types.DOUBLE: statement.setDouble(index, ((Number) value).doubleValue()); break;
            case Types.REAL: statement.setFloat(index, ((Number) value).floatValue()); break;
            case Types.BIT: case Types.BOOLEAN: statement.setBoolean(index, (Boolean) value); break;
            case Types.DATE:
                if (value instanceof String) statement.setString(index, (String) value);
                else statement.setDate(index, (java.sql.Date) value); break;
            case Types.TIME:
                if (value instanceof String) statement.setString(index, (String) value);
                else statement.setTime(index, (java.sql.Time) value); break;
            case Types.TIMESTAMP: statement.setTimestamp(index, (java.sql.Timestamp) value); break;
            default: statement.setString(index, (String) value);
        }
    }

    private void discardSession(Connection session) {
        synchronized (stateLock) {
            if (connection == session) { connection = null; connectionLoader = null; connectionAutoCommit = null; connectionMayHaveTransaction = false; }
        }
        asynchronous("JIDE database transaction close", () -> closeQuietly(session));
    }

    public Result execute(String sql, int limit) throws SQLException {
        return execute(sql, limit, null);
    }

    public Result execute(String sql, int limit, String catalog) throws SQLException {
        return executeInternal(sql, limit, catalog, false);
    }

    /**
     * 用户 SQL 只执行一次。分页只读取它完成后生成的私有磁盘快照。
     * Execute user SQL once. Paging reads only its completed, private on-disk snapshot.
     */
    public DatabaseQueryResult executePaged(String sql,int pageSize,String catalog,java.io.File directory)throws SQLException{
        if(sql==null||sql.trim().isEmpty())throw new IllegalArgumentException("请输入 SQL");
        if(sql.length()>1024*1024)throw new IllegalArgumentException("SQL 超过 1 MiB");
        DatabaseQueryResult.checkPageSize(pageSize);final long started=System.nanoTime();
        return connected(false,operation->{
            boolean sent=false,complete=false;DatabaseQueryResult snapshot=null;
            try{
                // Connector/J 在创建 Statement 时捕获当前数据库。
                // Connector/J captures the current database when a Statement is created.
                if(catalog!=null&&!catalog.isEmpty())operation.session.setCatalog(catalog);
                try(Statement statement=operation.session.createStatement()){
                    operation.statement(statement);
                    // 0 表示不限制总行数。fetch size 只控制驱动的缓冲，不控制结果行数。
                    // Zero means no total-row cap. Fetch size controls driver buffering, never result count.
                    statement.setMaxRows(0);
                    try{statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);}catch(SQLFeatureNotSupportedException ignored){}
                    boolean mysql;
                    synchronized(stateLock){mysql=reconnectProfile!=null&&reconnectProfile.type==DatabaseCatalog.Type.MYSQL;}
                    try{statement.setFetchSize(mysql?Integer.MIN_VALUE:pageSize);}
                    catch(SQLException unsupported){
                        if(connectionLost(unsupported,operation.session))throw unsupported;
                        try{statement.setFetchSize(pageSize);}catch(SQLFeatureNotSupportedException ignored){}
                    }
                    operation.check();transactionSql(operation,sql,false);sent=true;
                    boolean query=statement.execute(sql);operation.check();transactionSql(operation,sql,true);
                    if(!query)snapshot=DatabaseQueryResult.update(statement.getUpdateCount(),started,pageSize);
                    else try(ResultSet result=statement.getResultSet()){
                        if(result==null)throw new SQLException("驱动未返回查询结果");
                        ResultSetMetaData meta=result.getMetaData();int count=meta.getColumnCount();
                        if(count<0||count>MAX_COLUMNS)throw new SQLException("查询结果列数超过 "+MAX_COLUMNS);
                        List<String> columns=new ArrayList<>();int[] types=new int[count];
                        for(int i=1;i<=count;i++){columns.add(shortText(meta.getColumnLabel(i),256));types[i-1]=meta.getColumnType(i);}
                        try(DatabaseQueryResult.Builder builder=new DatabaseQueryResult.Builder(directory,columns,pageSize)){
                            while(result.next()){
                                operation.check();List<String> row=new ArrayList<>();boolean clipped=false;
                                for(int i=1;i<=count;i++){operation.check();String value=readCell(result,i,types[i-1],MAX_CELL_CHARS);row.add(value);clipped|=value!=null&&value.endsWith("…");}
                                builder.append(row,clipped);
                            }
                            operation.check();snapshot=builder.finish(started);
                        }catch(java.io.IOException failure){throw new SQLException("无法保存查询结果: "+failure.getMessage(),failure);}
                    }
                }
                operation.check();complete=true;return snapshot;
            }catch(SQLException error){
                if(sent&&connectionLost(error,operation.session))throw new SQLException("SQL 执行结果无法确认，连接已失效且未自动重试；请重新连接并核对数据库内容后再执行","08007");
                throw error;
            }finally{if(!complete&&snapshot!=null)snapshot.close();}
        });
    }

    private Result executeInternal(String sql, int limit, String catalog, boolean trustedRead) throws SQLException {
        if (sql == null || sql.trim().isEmpty()) throw new IllegalArgumentException("请输入 SQL");
        if (sql.length() > 1024 * 1024) throw new IllegalArgumentException("SQL 超过 1 MiB");
        int rows = rowLimit(limit);
        long started = System.nanoTime();
        return connected(trustedRead, operation -> {
            boolean sent = false;
            // 在驱动快照 Statement 状态之前，先选中文档的数据库。
            // Select the document's database before the driver snapshots its Statement state.
            if (catalog != null && !catalog.isEmpty()) operation.session.setCatalog(catalog);
            try (Statement statement = operation.session.createStatement()) {
                operation.statement(statement);
                statement.setMaxRows(rows + 1);
                try { statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS); }
                // socketTimeout 仍然限定网络等待。
                // socketTimeout still bounds network waits.
                catch (SQLFeatureNotSupportedException ignored) { }
                try { statement.setFetchSize(Math.min(rows + 1, 100)); }
                catch (SQLFeatureNotSupportedException ignored) { }
                operation.check();
                if (!trustedRead) transactionSql(operation, sql, false);
                sent = true;
                boolean query = statement.execute(sql);
                operation.check();
                if (!trustedRead) transactionSql(operation, sql, true);
                if (!query) return new Result(Collections.emptyList(), Collections.emptyList(),
                        statement.getUpdateCount(), false, started);
                try (ResultSet result = statement.getResultSet()) {
                    return readResult(result, operation, rows, started);
                }
            } catch (SQLException error) {
                if (!trustedRead && sent && connectionLost(error, operation.session))
                    throw new SQLException("SQL 执行结果无法确认，连接已失效且未自动重试；请重新连接并核对数据库内容后再执行", "08007");
                throw error;
            }
        });
    }

    private Result readResult(ResultSet result, Operation operation, int limit, long started) throws SQLException {
        if (result == null) throw new SQLException("驱动未返回查询结果");
        ResultSetMetaData meta = result.getMetaData();
        int count = meta.getColumnCount();
        if (count < 0 || count > MAX_COLUMNS) throw new SQLException("查询结果列数超过 " + MAX_COLUMNS);
        List<String> columns = new ArrayList<>();
        int[] types = new int[count];
        for (int i = 1; i <= count; i++) {
            columns.add(shortText(meta.getColumnLabel(i), 256));
            types[i - 1] = meta.getColumnType(i);
        }
        List<List<String>> rows = new ArrayList<>();
        int characters = 0;
        boolean truncated = false;
        while (result.next()) {
            operation.check();
            if (rows.size() == limit || characters >= MAX_RESULT_CHARS) { truncated = true; break; }
            List<String> row = new ArrayList<>();
            for (int i = 1; i <= count; i++) {
                operation.check();
                int cap = Math.max(1, Math.min(MAX_CELL_CHARS, MAX_RESULT_CHARS - characters));
                String value = readCell(result, i, types[i - 1], cap);
                if (value != null) { characters += value.length(); if (value.endsWith("…")) truncated = true; }
                row.add(value);
            }
            rows.add(row);
        }
        operation.check();
        return new Result(columns, rows, -1, truncated, started);
    }

    private static String readCell(ResultSet rs, int index, int type, int cap) throws SQLException {
        try {
            if (type == Types.BINARY || type == Types.VARBINARY || type == Types.LONGVARBINARY || type == Types.BLOB) {
                try (InputStream input = rs.getBinaryStream(index)) {
                    if (input == null) return null;
                    StringBuilder value = new StringBuilder("0x");
                    int max = Math.min(128, Math.max(1, (cap - 2) / 2));
                    for (int i = 0; i < max; i++) {
                        int b = input.read();
                        if (b < 0) return value.toString();
                        value.append("0123456789ABCDEF".charAt(b >>> 4)).append("0123456789ABCDEF".charAt(b & 15));
                    }
                    if (input.read() >= 0) value.append('…');
                    return value.toString();
                }
            }
            if (type == Types.CHAR || type == Types.VARCHAR || type == Types.LONGVARCHAR
                    || type == Types.NCHAR || type == Types.NVARCHAR || type == Types.LONGNVARCHAR
                    || type == Types.CLOB || type == Types.NCLOB || type == Types.SQLXML) {
                try (Reader reader = rs.getCharacterStream(index)) {
                    if (reader == null) return null;
                    char[] buffer = new char[Math.min(cap + 1, 1024)];
                    StringBuilder value = new StringBuilder();
                    while (value.length() <= cap) {
                        int read = reader.read(buffer, 0, Math.min(buffer.length, cap + 1 - value.length()));
                        if (read < 0) break;
                        if (read == 0) continue;
                        value.append(buffer, 0, read);
                    }
                    return shortText(value.toString(), cap);
                }
            }
            return shortText(rs.getString(index), cap);
        } catch (java.io.IOException ex) { throw new SQLException("读取数据库单元格失败: " + ex.getMessage(), ex); }
    }

    private static String shortText(String value, int max) {
        if (value == null || value.length() <= max) return value;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "…";
    }

    private static SQLException connectionFailure(Exception error, String password) {
        String message = error.getMessage();
        if (message == null || message.isEmpty()) message = error.getClass().getSimpleName();
        if (password != null && !password.isEmpty()) {
            message = message.replace(password, "***");
            try { message = message.replace(java.net.URLEncoder.encode(password, "UTF-8"), "***"); }
            catch (java.io.UnsupportedEncodingException ignored) { }
        }
        message = message.replaceAll("(?i)(password\\s*[=:]\\s*)[^\\s&;]+", "$1***");
        String state = error instanceof SQLException ? ((SQLException) error).getSQLState() : null;
        int code = error instanceof SQLException ? ((SQLException) error).getErrorCode() : 0;
        // 不要保留驱动的异常对象，它的 cause 或 nextException 可能带着凭据。
        // Do not retain a driver exception whose cause or nextException may contain credentials.
        return new SQLException(shortText(message, 2000), state, code);
    }

    public void cancel() {
        Statement statement;
        Connection pending;
        Thread worker;
        synchronized (stateLock) {
            generation++;
            statement = activeStatement;
            pending = pendingConnection;
            pendingConnection = null;
            worker = operationThread;
        }
        if (worker != null) worker.interrupt();
        if (statement != null || pending != null) asynchronous("JIDE database cancel", () -> {
            if (statement != null) try { statement.cancel(); } catch (Exception ignored) { }
            closeQuietly(pending);
        });
    }

    @Override public void close() {
        Connection previous;
        synchronized (stateLock) {
            if (closed) return;
            closed = true;
            previous = connection;
            connection = null;
            connectionLoader = null;
            reconnectProfile = null;
            reconnectPassword = null;
            connectionAutoCommit = null;
            connectionMayHaveTransaction = false;
        }
        cancel();
        if (previous != null) asynchronous("JIDE database close", () -> closeQuietly(previous));
    }

    /**
     * 结束当前会话，同时保留可以再次连接的引擎。
     * End the current session while retaining an engine that can connect again.
     */
    public void disconnect() {
        Connection previous;
        synchronized (stateLock) {
            previous = connection;
            connection = null;
            connectionLoader = null;
            reconnectProfile = null;
            reconnectPassword = null;
            connectionAutoCommit = null;
            connectionMayHaveTransaction = false;
            cancel();
        }
        if (previous != null) asynchronous("JIDE database disconnect", () -> closeQuietly(previous));
    }

    private static void asynchronous(String name, Runnable runnable) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static void closeQuietly(Connection connection) {
        if (connection != null) try { connection.close(); } catch (Exception ignored) { }
    }

    private void closeCandidate(Connection candidate) {
        if (candidate == null) return;
        synchronized (stateLock) {
            // 取消已经接管。
            // Cancellation already took ownership.
            if (pendingConnection != candidate) return;
            pendingConnection = null;
        }
        closeQuietly(candidate);
    }
}
