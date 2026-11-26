package com.jide.app.database;

import java.util.List;

public final class DatabaseCatalog {
    private DatabaseCatalog() {}

    public enum Type {
        MYSQL("MySQL", "com.mysql.cj.jdbc.Driver", "com.mysql", "mysql-connector-j", "8.4.0"),
        MARIADB("MariaDB", "org.mariadb.jdbc.Driver", "org.mariadb.jdbc", "mariadb-java-client", "3.5.3");

        public final String displayName, driverClass, groupId, artifactId;
        public final String defaultDriverVersion;
        public final int defaultPort = 3306;

        Type(String displayName, String driverClass, String groupId, String artifactId,
                String defaultDriverVersion) {
            this.displayName = displayName;
            this.driverClass = driverClass;
            this.groupId = groupId;
            this.artifactId = artifactId;
            this.defaultDriverVersion = defaultDriverVersion;
        }

        @Override public String toString() { return displayName; }
    }

    public static List<String> driverVersions(Type type) {
        return DatabaseDriverVersions.snapshot(type);
    }

    public static String validateDriverVersion(String version) {
        String value = version == null ? "" : version.trim();
        if (value.length() > 64 || !value.matches("[0-9]+(?:\\.[0-9]+)+(?:-[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*)?"))
            throw new IllegalArgumentException("驱动版本格式无效，例如 8.4.0 或 3.5.3");
        return value;
    }

    private static int[] numericVersion(String version) {
        String[] parts = validateDriverVersion(version).split("[-.]", 4);
        int[] result = new int[3];
        try {
            for (int i = 0; i < result.length && i < parts.length; i++) {
                if (!parts[i].matches("[0-9]+")) break;
                result[i] = Integer.parseInt(parts[i]);
            }
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("驱动版本数字过大");
        }
        return result;
    }

    public static boolean legacyMysqlCoordinates(String version) {
        int[] v = numericVersion(version);
        return v[0] < 8 || (v[0] == 8 && v[1] == 0 && v[2] < 31);
    }

    public static boolean legacyMysqlTls(String version) {
        int[] v = numericVersion(version);
        return v[0] < 8 || (v[0] == 8 && v[1] == 0 && v[2] < 13);
    }

    public static String groupId(Type type, String version) {
        return type == Type.MYSQL && legacyMysqlCoordinates(version) ? "mysql" : type.groupId;
    }

    public static String artifactId(Type type, String version) {
        return type == Type.MYSQL && legacyMysqlCoordinates(version) ? "mysql-connector-java" : type.artifactId;
    }

    public static String driverClass(Type type, String version) {
        return type == Type.MYSQL && numericVersion(version)[0] <= 5 ? "com.mysql.jdbc.Driver" : type.driverClass;
    }
}
