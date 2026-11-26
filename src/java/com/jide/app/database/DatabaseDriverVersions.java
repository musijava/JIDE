package com.jide.app.database;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DatabaseDriverVersions {
    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/";
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final Pattern VERSION = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>");
    private static final List<String> MYSQL = sorted(new String[] {
        "2.0.14", "3.0.8", "3.0.10", "3.1.11", "3.1.12", "3.1.13", "3.1.14", "5.0.3",
        "5.0.2", "5.0.4", "5.0.5", "5.0.7", "5.0.8", "5.1.1", "5.1.2", "5.1.3",
        "5.1.4", "5.1.5", "5.1.6", "5.1.8", "5.1.9", "5.1.10", "5.1.11", "5.1.12",
        "5.1.13", "5.1.14", "5.1.15", "5.1.16", "5.1.17", "5.1.18", "5.1.19", "5.1.20",
        "5.1.21", "5.1.22", "5.1.23", "5.1.24", "5.1.25", "5.1.26", "5.1.27", "5.1.28",
        "5.1.29", "5.1.30", "5.1.31", "5.1.32", "5.1.33", "5.1.34", "5.1.35", "5.1.36",
        "5.1.37", "5.1.38", "5.1.39", "5.1.40", "5.1.41", "5.1.42", "5.1.43", "5.1.44",
        "5.1.45", "5.1.46", "5.1.47", "5.1.48", "5.1.49", "6.0.2", "6.0.3", "6.0.4",
        "6.0.5", "6.0.6", "8.0.7", "8.0.8", "8.0.9", "8.0.11", "8.0.12", "8.0.13",
        "8.0.14", "8.0.15", "8.0.16", "8.0.17", "8.0.18", "8.0.19", "8.0.20", "8.0.21",
        "8.0.22", "8.0.23", "8.0.24", "8.0.25", "8.0.26", "8.0.27", "8.0.28", "8.0.29",
        "8.0.30", "8.0.31", "8.0.32", "8.0.33", "8.1.0", "8.2.0", "8.3.0", "8.4.0",
        "9.0.0", "9.1.0", "9.2.0", "9.3.0", "9.4.0", "9.5.0", "9.6.0", "9.7.0",
        "26.7.0"
    });
    private static final List<String> MARIADB = sorted(new String[] {
        "1.1.7", "1.1.8", "1.1.9", "1.1.10", "1.2.0", "1.2.1", "1.2.2", "1.2.3",
        "1.3.0-beta-1", "1.3.0-beta-2", "1.3.0", "1.3.1", "1.3.2", "1.3.3", "1.3.4", "1.3.5",
        "1.3.6", "1.3.7", "1.4.0-beta-1", "1.4.0", "1.4.1", "1.4.2", "1.4.3", "1.4.4",
        "1.4.5", "1.4.6", "1.5.0-RC1", "1.5.1-RC", "1.5.2", "1.5.3", "1.5.4", "1.5.5",
        "1.5.6", "1.5.7", "1.5.8", "1.5.9", "1.6.0", "1.6.1", "1.6.2", "1.6.3",
        "1.6.4", "1.6.5", "1.7.0", "1.7.1", "1.7.2", "1.7.3", "1.7.4", "1.7.5",
        "1.7.6", "1.8.0", "2.0.0-RC", "2.0.1", "2.0.2", "2.0.3", "2.1.0", "2.1.1",
        "2.1.2", "2.2.0", "2.2.1", "2.2.2", "2.2.3", "2.2.4", "2.2.5", "2.2.6",
        "2.3.0", "2.4.0", "2.4.1", "2.4.2", "2.4.3", "2.4.4", "2.5.0", "2.5.1",
        "2.5.2", "2.5.3", "2.5.4", "2.6.0", "2.6.1", "2.6.2", "2.7.0", "2.7.1",
        "2.7.2", "2.7.3", "2.7.4", "2.7.5", "2.7.6", "2.7.7", "2.7.8", "2.7.9",
        "2.7.10", "2.7.11", "2.7.12", "2.7.13", "2.7.14", "2.7.15", "3.0.0-alpha", "3.0.1-beta",
        "3.0.2-rc", "3.0.3", "3.0.4", "3.0.5", "3.0.6", "3.0.7", "3.0.8", "3.0.9",
        "3.0.10", "3.0.11", "3.1.0", "3.1.1", "3.1.2", "3.1.3", "3.1.4", "3.2.0",
        "3.3.0", "3.3.1", "3.3.2", "3.3.3", "3.3.4", "3.3.5", "3.3.6", "3.4.0",
        "3.4.1", "3.4.2", "3.4.3", "3.4.4", "3.5.0", "3.5.1", "3.5.2", "3.5.3",
        "3.5.4", "3.5.5", "3.5.6", "3.5.7", "3.5.8", "3.5.9", "3.5.10"
    });
    private static volatile List<String> mysql = MYSQL, maria = MARIADB;
    private DatabaseDriverVersions() { }

    public static List<String> snapshot(DatabaseCatalog.Type type) {
        if (type == null) throw new IllegalArgumentException("请选择数据库类型");
        return type == DatabaseCatalog.Type.MYSQL ? mysql : maria;
    }

    /**
     * 任何错误下，snapshot() 仍返回上一份完整的不可变列表。
     * On any error the previous complete immutable list remains available through snapshot().
     */
    public static List<String> fetch(DatabaseCatalog.Type type) throws IOException {
        if (type == null) throw new IllegalArgumentException("请选择数据库类型");
        List<String> versions = new ArrayList<>();
        if (type == DatabaseCatalog.Type.MYSQL) {
            versions.addAll(read("mysql/mysql-connector-java"));
            versions.addAll(read("com/mysql/mysql-connector-j"));
        } else versions.addAll(read("org/mariadb/jdbc/mariadb-java-client"));
        List<String> result = sorted(versions.toArray(new String[0]));
        if (type == DatabaseCatalog.Type.MYSQL) mysql = result; else maria = result;
        return result;
    }

    private static List<String> read(String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(CENTRAL + path + "/maven-metadata.xml").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
        long started = System.nanoTime();
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("版本读取已取消");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("无法读取 Maven Central 驱动版本目录");
            if (connection.getContentLength() > MAX_METADATA_BYTES) throw new IOException("驱动版本目录过大");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("版本读取已取消");
                    if (bytes.size() + count > MAX_METADATA_BYTES) throw new IOException("驱动版本目录过大");
                    if (System.nanoTime() - started > 15000000000L) throw new IOException("驱动版本目录读取超时");
                    bytes.write(buffer, 0, count);
                }
            }
            return parseMetadata(new String(bytes.toByteArray(), "UTF-8"));
        } finally { connection.disconnect(); }
    }

    /**
     * 有界提取不调用 XML 解析器，也不解析远程 XML 实体。
     * Bounded extraction does not invoke an XML parser or resolve remote XML entities.
     */
    public static List<String> parseMetadata(String metadata) throws IOException {
        if (metadata == null || metadata.length() > MAX_METADATA_BYTES || !metadata.contains("<metadata"))
            throw new IOException("驱动版本目录格式无效");
        int first = metadata.indexOf("<versions>"), last = metadata.indexOf("</versions>", first);
        if (first < 0 || last < 0) throw new IOException("驱动版本目录缺少版本列表");
        Matcher matcher = VERSION.matcher(metadata.substring(first + 10, last));
        List<String> versions = new ArrayList<>();
        try {
            while (matcher.find()) {
                if (versions.size() >= 5000) throw new IOException("驱动版本目录条目过多");
                versions.add(DatabaseCatalog.validateDriverVersion(matcher.group(1)));
            }
        } catch (IllegalArgumentException invalid) { throw new IOException("驱动版本目录含无效版本", invalid); }
        if (versions.isEmpty()) throw new IOException("驱动版本目录为空");
        return sorted(versions.toArray(new String[0]));
    }

    private static List<String> sorted(String[] versions) {
        Set<String> unique = new HashSet<>(); Collections.addAll(unique, versions);
        List<String> result = new ArrayList<>(unique);
        Collections.sort(result, (a, b) -> compare(b, a));
        return Collections.unmodifiableList(result);
    }
    private static int compare(String one, String two) {
        String[] a = one.split("-", 2), b = two.split("-", 2);
        String[] x = a[0].split("\\."), y = b[0].split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int compared = new BigInteger(i < x.length ? x[i] : "0").compareTo(new BigInteger(i < y.length ? y[i] : "0"));
            if (compared != 0) return compared;
        }
        if (a.length != b.length) return a.length == 1 ? 1 : -1;
        return one.compareTo(two);
    }
}
