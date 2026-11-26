package com.jide.app.git;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

public final class GitCredentialStore {
    private static final Object LOCK = new Object();
    private static final int FIELD_LIMIT = 64 * 1024, ENVELOPE_LIMIT = 256 * 1024;
    public interface Cipher {
        byte[] seal(String identity, byte[] plaintext) throws IOException;
        byte[] open(String identity, byte[] envelope) throws IOException;
    }
    public static final class Credentials implements AutoCloseable {
        public final String username;
        public final char[] password;
        Credentials(String username, char[] password) { this.username = username; this.password = password; }
        @Override public void close() { Arrays.fill(password, '\0'); }
    }
    private final File directory;
    private final Cipher cipher;
    public GitCredentialStore(File directory, Cipher cipher) {
        if (directory == null || cipher == null) throw new IllegalArgumentException();
        this.directory = directory;
        this.cipher = cipher;
    }

    public boolean has(String url) throws IOException {
        synchronized (LOCK) { return Files.isRegularFile(file(identity(url)), LinkOption.NOFOLLOW_LINKS); }
    }

    public Credentials load(String url) throws IOException {
        synchronized (LOCK) {
            String identity = identity(url);
            Path path = file(identity);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
            byte[] plaintext = null;
            try {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > ENVELOPE_LIMIT)
                    throw new IOException();
                plaintext = cipher.open(identity, Files.readAllBytes(path));
                if (plaintext == null || plaintext.length > FIELD_LIMIT * 2 + 8) throw new IOException();
                DataInputStream data = new DataInputStream(new ByteArrayInputStream(plaintext));
                String username = decode(readField(data));
                byte[] secret = readField(data);
                try {
                    if (data.available() != 0) throw new IOException();
                    CharBuffer chars = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(secret));
                    char[] password = new char[chars.remaining()]; chars.get(password);
                    if (chars.hasArray()) Arrays.fill(chars.array(), '\0');
                    return new Credentials(username, password);
                } finally { Arrays.fill(secret, (byte) 0); }
            } catch (Exception failure) {
                throw new GitRepository.UserException("保存的 Git 登录信息无法读取，请重新输入或清除后重试");
            } finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
        }
    }

    public void save(String url, String username, char[] password) throws IOException {
        synchronized (LOCK) {
            String identity = identity(url);
            if (username == null || password == null) throw new GitRepository.UserException("Git 登录信息不能为空");
            if (username.length() > FIELD_LIMIT || password.length > FIELD_LIMIT)
                throw new GitRepository.UserException("Git 登录信息过长，请重新输入");
            byte[] secret = null, plaintext = null;
            Path temporary = null;
            try {
                byte[] user = username.getBytes(StandardCharsets.UTF_8);
                ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .encode(CharBuffer.wrap(password));
                secret = new byte[encoded.remaining()]; encoded.get(secret);
                if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
                if (user.length > FIELD_LIMIT || secret.length > FIELD_LIMIT) throw new IOException();
                plaintext = new byte[8 + user.length + secret.length];
                ByteBuffer.wrap(plaintext).putInt(user.length).put(user).putInt(secret.length).put(secret);
                byte[] encrypted = cipher.seal(identity, plaintext);
                if (encrypted == null || encrypted.length > ENVELOPE_LIMIT) throw new IOException();
                Path target = file(identity);
                Files.createDirectories(directory.toPath());
                temporary = Files.createTempFile(directory.toPath(), ".credential-", ".tmp");
                try (FileOutputStream output = new FileOutputStream(temporary.toFile())) {
                    output.write(encrypted); output.flush(); output.getFD().sync();
                }
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception failure) {
                throw new GitRepository.UserException("无法保存 Git 登录信息，原有账号已保留，请重试");
            } finally {
                if (secret != null) Arrays.fill(secret, (byte) 0);
                if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
                if (temporary != null) {
                    try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
                }
            }
        }
    }

    public void clear(String url) throws IOException {
        synchronized (LOCK) {
            try { Files.deleteIfExists(file(identity(url))); }
            catch (IOException failure) { throw new GitRepository.UserException("无法清除 Git 登录信息，请重试"); }
        }
    }

    private Path file(String identity) throws IOException {
        try {
            Path path = directory.toPath().toAbsolutePath().normalize();
            if (Files.isSymbolicLink(path) || path.getParent() == null) throw new IOException();
            // Context 提供这个应用私有的父目录。Android 可能通过
            // /data/user/0 之类的系统别名暴露它；解析该父目录，同时拒绝符号链接的凭据目录。
            // Context supplies this app-private parent. Android may expose it through an OS alias
            // such as /data/user/0; resolve that parent while rejecting a linked credential directory.
            path = path.getParent().toFile().getCanonicalFile().toPath().resolve(path.getFileName());
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder();
            for (byte value : digest) name.append(String.format(Locale.ROOT, "%02x", value & 255));
            return path.resolve(name + ".credential");
        } catch (Exception failure) { throw new GitRepository.UserException("Git 登录信息存储目录不可用"); }
    }

    static String identity(String url) throws IOException {
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() > 65535)
                throw new IOException();
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            String path = uri.normalize().getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
            return "https://" + host + (port == -1 || port == 443 ? "" : ":" + port) + path;
        } catch (Exception invalid) { throw new GitRepository.UserException("Git 登录信息需要有效的 HTTPS 仓库地址"); }
    }

    private static byte[] readField(DataInputStream data) throws IOException {
        int size = data.readInt();
        if (size < 0 || size > FIELD_LIMIT || size > data.available()) throw new IOException();
        byte[] value = new byte[size]; data.readFully(value); return value;
    }
    private static String decode(byte[] value) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(value)).toString();
    }
}
