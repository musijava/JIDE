package com.jide.app.database;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class DatabaseDriverArtifact {
    public static final long MAX_BYTES = 32L * 1024 * 1024;
    public static final long MAX_EXPANDED_BYTES = 128L * 1024 * 1024;
    public static final int MAX_ENTRIES = 20000;
    private static final int MAX_METADATA_BYTES = 64 * 1024;
    private static final int MAX_DRIVER_CLASS_BYTES = 4 * 1024 * 1024;
    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/";

    private DatabaseDriverArtifact() { }

    public static final class UnverifiableVersionException extends IOException {
        UnverifiableVersionException() { super("驱动 JAR 缺少版本元数据，需要联网核对 Maven Central 官方校验和"); }
    }

    /**
     * 必须针对这个确切坐标，从固定的 HTTPS Central 取得一份可信校验和。
     * A trusted checksum must be obtained for this exact coordinate from fixed HTTPS Central.
     */
    public static void validateTrusted(File file, DatabaseProfile profile, String officialSha1) throws IOException {
        if (file == null || !file.isFile() || file.length() == 0 || file.length() > MAX_BYTES)
            throw invalid("驱动 JAR 不存在、为空或超过大小上限");
        if (officialSha1 == null || !officialSha1.matches("[0-9a-fA-F]{40}")) throw invalid("官方驱动校验和格式无效");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream input = new FileInputStream(file)) {
                byte[] bytes = new byte[16384]; int count;
                while ((count = input.read(bytes)) != -1) digest.update(bytes, 0, count);
            }
            StringBuilder actual = new StringBuilder();
            for (byte value : digest.digest()) {
                actual.append(Character.forDigit((value & 255) >>> 4, 16));
                actual.append(Character.forDigit(value & 15, 16));
            }
            if (!actual.toString().equalsIgnoreCase(officialSha1)) throw invalid("驱动内容与所选 Maven Central 官方版本不一致");
        } catch (java.security.NoSuchAlgorithmException missing) { throw new IOException("无法校验官方驱动", missing); }
        try { validate(file, profile); }
        // 精确的官方内容即确立该版本。
        // Exact official content establishes this version.
        catch (UnverifiableVersionException legacyWithoutMetadata) { }
    }

    public static String validateVersion(String version) {
        return DatabaseCatalog.validateDriverVersion(version);
    }

    public static String driverClass(DatabaseProfile profile) {
        requireProfile(profile);
        return DatabaseCatalog.driverClass(profile.type, validateVersion(profile.driverVersion));
    }

    public static String fileName(DatabaseProfile profile) {
        requireProfile(profile);
        String version = validateVersion(profile.driverVersion);
        return DatabaseCatalog.artifactId(profile.type, version) + "-" + version + ".jar";
    }

    /**
     * 固定的 HTTPS Maven Central 源；调用方必须拒绝指向其他源的跳转。
     * Fixed HTTPS Maven Central origin; callers must reject redirects to other origins.
     */
    public static String mavenUrl(DatabaseProfile profile) {
        requireProfile(profile);
        String version = validateVersion(profile.driverVersion);
        return CENTRAL + DatabaseCatalog.groupId(profile.type, version).replace('.', '/') + "/"
                + DatabaseCatalog.artifactId(profile.type, version) + "/" + version + "/"
                + fileName(profile);
    }

    /**
     * 读取每个条目，校验大小/CRC，并证明所请求驱动的标识与版本。
     * 无法证实的版本会被拒绝，而不是缓存一个名字含混的 JAR。
     * 这里校验的是构件结构，不是任意导入代码的可信性。
     * Read every entry, verify size/CRC, and prove the requested driver identity and version.
     * An unverifiable version is rejected rather than caching an ambiguously named JAR.
     * This verifies the artifact structure, not the authenticity of arbitrary imported code.
     */
    public static void validate(File file, DatabaseProfile profile) throws IOException {
        requireProfile(profile);
        String version = validateVersion(profile.driverVersion);
        if (file == null || !file.isFile() || file.length() == 0) {
            throw invalid("驱动 JAR 不存在或为空");
        }
        if (file.length() > MAX_BYTES) throw invalid("驱动 JAR 超过 32 MiB 上限");
        String className = driverClass(profile).replace('.', '/');
        String classEntry = className + ".class";
        String group = DatabaseCatalog.groupId(profile.type, version);
        String artifact = DatabaseCatalog.artifactId(profile.type, version);
        String propertiesEntry = "META-INF/maven/" + group + "/" + artifact + "/pom.properties";
        byte[] driverBytes = null, propertiesBytes = null, manifestBytes = null;
        boolean otherDriverCoordinates = false;
        long expanded = 0;
        int count = 0;
        Set<String> names = new HashSet<String>();
        byte[] buffer = new byte[16384];
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > MAX_ENTRIES) throw invalid("驱动 JAR 条目数量超过上限");
                String name = entry.getName();
                validateEntryName(name);
                if (!names.add(name)) throw invalid("驱动 JAR 包含重复条目: " + name);
                if (entry.getSize() > MAX_EXPANDED_BYTES - expanded) {
                    throw invalid("驱动 JAR 解压大小超过 128 MiB 上限");
                }
                boolean driver = name.equals(classEntry);
                boolean properties = name.equals(propertiesEntry);
                boolean manifest = name.equalsIgnoreCase("META-INF/MANIFEST.MF");
                if (manifest && manifestBytes != null) throw invalid("驱动 JAR 包含重复清单");
                if (isDriverProperties(name) && !properties) otherDriverCoordinates = true;
                int limit = driver ? MAX_DRIVER_CLASS_BYTES : MAX_METADATA_BYTES;
                ByteArrayOutputStream captured = driver || properties || manifest
                        ? new ByteArrayOutputStream() : null;
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        size += read;
                        expanded += read;
                        if (expanded > MAX_EXPANDED_BYTES) {
                            throw invalid("驱动 JAR 解压大小超过 128 MiB 上限");
                        }
                        crc.update(buffer, 0, read);
                        if (captured != null) {
                            if (size > limit) throw invalid("驱动 JAR 元数据或入口类超过上限");
                            captured.write(buffer, 0, read);
                        }
                    }
                }
                if (entry.getSize() != size || entry.getCrc() != crc.getValue()) {
                    throw invalid("驱动 JAR 条目损坏: " + name);
                }
                if (driver) driverBytes = captured.toByteArray();
                if (properties) propertiesBytes = captured.toByteArray();
                if (manifest) manifestBytes = captured.toByteArray();
            }
        }
        if (driverBytes == null) throw invalid("驱动 JAR 缺少 " + driverClass(profile));
        validateDriverClass(driverBytes, className);
        if (propertiesBytes != null) {
            Properties properties = new Properties();
            try {
                properties.load(new ByteArrayInputStream(propertiesBytes));
            } catch (IllegalArgumentException badProperties) {
                throw new IOException("驱动 JAR 的 Maven 元数据损坏", badProperties);
            }
            if (!group.equals(properties.getProperty("groupId"))
                    || !artifact.equals(properties.getProperty("artifactId"))) {
                throw invalid("驱动 JAR 的 Maven 坐标与所选驱动不一致");
            }
            requireVersion(version, properties.getProperty("version"));
        } else {
            if (otherDriverCoordinates) throw invalid("驱动 JAR 的 Maven 坐标与所选驱动不一致");
            if (manifestBytes == null) throw new UnverifiableVersionException();
            Manifest manifest = new Manifest(new ByteArrayInputStream(manifestBytes));
            Attributes attributes = manifest.getMainAttributes();
            String declared = attributes.getValue("Implementation-Version");
            if (declared == null) declared = attributes.getValue("Bundle-Version");
            // Connector/J 3.1 与 5.0 把包版本元数据放在具名的 common 段里。
            // Connector/J 3.1 and 5.0 put package version metadata in the named common section.
            if (declared == null && profile.type == DatabaseCatalog.Type.MYSQL) {
                Attributes common = manifest.getAttributes("common");
                if (common != null) declared = common.getValue("Implementation-Version");
            }
            if (declared == null) throw new UnverifiableVersionException();
            requireVersion(version, declared);
        }
    }

    private static void requireProfile(DatabaseProfile profile) {
        if (profile == null || profile.type == null) throw new IllegalArgumentException("请选择数据库类型");
    }

    private static void requireVersion(String expected, String actual) throws IOException {
        if (actual == null || !expected.equals(actual.trim())) {
            throw invalid("驱动 JAR 版本不匹配，需要 " + expected + "，实际 "
                    + (actual == null ? "未知" : actual.trim()));
        }
    }

    private static boolean isDriverProperties(String name) {
        return name.equals("META-INF/maven/mysql/mysql-connector-java/pom.properties")
                || name.equals("META-INF/maven/com.mysql/mysql-connector-j/pom.properties")
                || name.equals("META-INF/maven/org.mariadb.jdbc/mariadb-java-client/pom.properties");
    }

    private static void validateEntryName(String name) throws IOException {
        if (name == null || name.length() == 0 || name.startsWith("/")
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0) {
            throw invalid("驱动 JAR 包含非法条目路径");
        }
        for (String part : name.split("/", -1)) {
            if (part.equals("..") || part.equals(".")) throw invalid("驱动 JAR 包含越界条目路径");
        }
    }

    /**
     * 解析足够的 class 文件结构，以拒绝改名、空文件或被截断的条目类。
     * Parse enough class-file structure to reject renamed, empty, or truncated entry classes.
     */
    private static void validateDriverClass(byte[] bytes, String expectedName) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 0xCAFEBABE) throw invalid("驱动入口不是有效的 class 文件");
            in.readUnsignedShort();
            if (in.readUnsignedShort() < 45) throw invalid("驱动入口 class 版本无效");
            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            int[] classes = new int[count];
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1: utf8[i] = in.readUTF(); break;
                    case 7: classes[i] = in.readUnsignedShort(); break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                        skip(in, 4); break;
                    case 5: case 6:
                        skip(in, 8);
                        if (++i >= count) throw invalid("驱动入口 class 常量池损坏");
                        break;
                    case 8: case 16: case 19: case 20: skip(in, 2); break;
                    case 15: skip(in, 3); break;
                    default: throw invalid("驱动入口 class 常量池损坏");
                }
            }
            in.readUnsignedShort();
            int thisClass = in.readUnsignedShort();
            if (thisClass <= 0 || thisClass >= count || classes[thisClass] <= 0
                    || classes[thisClass] >= count || !expectedName.equals(utf8[classes[thisClass]])) {
                throw invalid("驱动入口 class 名称与所选驱动不一致");
            }
            in.readUnsignedShort();
            skip(in, 2L * in.readUnsignedShort());
            skipMembers(in);
            skipMembers(in);
            skipAttributes(in);
            if (in.read() != -1) throw invalid("驱动入口 class 包含无效尾部数据");
        } catch (EOFException truncated) {
            throw new IOException("驱动入口 class 文件被截断", truncated);
        }
    }

    private static void skipMembers(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            skip(in, 6);
            skipAttributes(in);
        }
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            in.readUnsignedShort();
            skip(in, in.readInt() & 0xFFFFFFFFL);
        }
    }

    private static void skip(DataInputStream in, long count) throws IOException {
        while (count > 0) {
            long skipped = in.skip(count);
            if (skipped == 0) {
                if (in.read() == -1) throw new EOFException();
                skipped = 1;
            }
            count -= skipped;
        }
    }

    private static IOException invalid(String message) { return new IOException(message); }
}
