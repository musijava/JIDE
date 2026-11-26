package com.jide.app.database;

import java.net.URLEncoder;
import java.util.Properties;
import java.util.UUID;

public final class DatabaseProfile {
    public final String id, name, driverVersion, host, database, user;
    public final DatabaseCatalog.Type type;
    public final int port;
    public final boolean tls;

    public DatabaseProfile(String id, String name, DatabaseCatalog.Type type, String driverVersion,
            String host, int port, String database, String user, boolean tls) {
        this.id = text(id, "连接标识", 128, false);
        this.name = text(name, "连接名称", 200, false);
        if (type == null) throw new IllegalArgumentException("请选择数据库类型");
        this.type = type;
        this.driverVersion = DatabaseCatalog.validateDriverVersion(driverVersion);
        if (type == DatabaseCatalog.Type.MYSQL) DatabaseCatalog.legacyMysqlCoordinates(this.driverVersion);
        String h = text(host, "主机", 253, false);
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.indexOf(':') >= 0) {
            // 只有 IPv6 字面量可以包含冒号: 拒绝端口、URL 语法与作用域注入。
            // Only IPv6 literals may contain colons: reject ports, URL syntax, and scope injection.
            if (!h.matches("[0-9A-Fa-f:.]+") || h.indexOf(':') == h.lastIndexOf(':'))
                throw new IllegalArgumentException("IPv6 地址格式无效");
            try {
                if (!(java.net.InetAddress.getByName(h) instanceof java.net.Inet6Address))
                    throw new IllegalArgumentException("IPv6 地址格式无效");
            } catch (java.net.UnknownHostException ex) {
                throw new IllegalArgumentException("IPv6 地址格式无效");
            }
        } else if (!h.matches("[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?")) {
            throw new IllegalArgumentException("主机只接受域名、IPv4 或 IPv6 地址");
        } else {
            String[] labels = h.split("\\.", -1);
            if (h.matches("[0-9]+(?:\\.[0-9]+){3}")) {
                for (String label : labels) {
                    try { if (Integer.parseInt(label) > 255) throw new IllegalArgumentException("IPv4 地址格式无效"); }
                    catch (NumberFormatException ex) { throw new IllegalArgumentException("IPv4 地址格式无效"); }
                }
            } else {
                for (String label : labels)
                    if (label.length() == 0 || label.length() > 63 || label.startsWith("-") || label.endsWith("-"))
                        throw new IllegalArgumentException("主机域名格式无效");
            }
        }
        this.host = h;
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口应为 1–65535");
        this.port = port;
        this.database = text(database, "数据库", 256, true);
        this.user = text(user, "用户", 256, true);
        this.tls = tls;
    }

    private static String text(String input, String label, int max, boolean emptyAllowed) {
        String value = input == null ? "" : input.trim();
        if ((!emptyAllowed && value.length() == 0) || value.length() > max)
            throw new IllegalArgumentException(label + "不能为空或超过 " + max + " 个字符");
        for (int i = 0; i < value.length(); i++)
            if (Character.isISOControl(value.charAt(i))) throw new IllegalArgumentException(label + "包含控制字符");
        return value;
    }

    public static String newId() { return UUID.randomUUID().toString(); }

    public DatabaseProfile withId(String newId) {
        return new DatabaseProfile(newId, name, type, driverVersion, host, port, database, user, tls);
    }

    public String jdbcUrl() {
        try {
            String address = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
            String db = URLEncoder.encode(database, "UTF-8").replace("+", "%20");
            return "jdbc:" + (type == DatabaseCatalog.Type.MYSQL ? "mysql" : "mariadb")
                    + "://" + address + ":" + port + "/" + db;
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public Properties connectionProperties(String password) {
        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", password == null ? "" : password);
        props.setProperty("connectTimeout", "10000");
        props.setProperty("socketTimeout", "30000");
        props.setProperty("allowMultiQueries", "false");
        // TINYINT(1) 是整数的显示宽度，并不限定只能取 0 和 1。
        // TINYINT(1) is an integer display width, not a restriction to 0 and 1.
        // 列元数据与结果值在 MySQL/MariaDB 驱动中都保持数值类型。
        // Keep both column metadata and result values numeric in MySQL/MariaDB drivers.
        props.setProperty("tinyInt1isBit", "false");
        if (type == DatabaseCatalog.Type.MYSQL) {
            if (DatabaseCatalog.legacyMysqlTls(driverVersion)) {
                props.setProperty("useSSL", Boolean.toString(tls));
                props.setProperty("requireSSL", Boolean.toString(tls));
                props.setProperty("verifyServerCertificate", Boolean.toString(tls));
            } else props.setProperty("sslMode", tls ? "VERIFY_IDENTITY" : "DISABLED");
        } else if (driverVersion.startsWith("1.") || driverVersion.startsWith("2.")) {
            props.setProperty("useSsl", Boolean.toString(tls));
            props.setProperty("trustServerCertificate", "false");
            props.setProperty("disableSslHostnameVerification", "false");
        } else props.setProperty("sslMode", tls ? "verify-full" : "disable");
        return props;
    }
}
