package com.jide.app.database;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class DatabaseCredentialCipher {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_ENVELOPE = 256 * 1024;
    public interface KeyResolver {
        SecretKey resolve(String token) throws GeneralSecurityException, IOException;
    }
    private DatabaseCredentialCipher() { }

    public static boolean sameIdentity(DatabaseProfile a, DatabaseProfile b) {
        return a != null && b != null && a.id.equals(b.id) && a.type == b.type
                && a.host.equals(b.host) && a.port == b.port && a.user.equals(b.user);
    }
    private static byte[] identity(DatabaseProfile profile) {
        String[] parts = {"JIDE database credential v1", profile.id, profile.type.name(),
                profile.host, Integer.toString(profile.port), profile.user};
        StringBuilder value = new StringBuilder();
        for (String part : parts) value.append(part.length()).append(':').append(part);
        return value.toString().getBytes(UTF8);
    }

    public static String seal(DatabaseProfile profile, String password, SecretKey key, String token)
            throws GeneralSecurityException, IOException {
        if (profile == null || key == null || token == null || token.indexOf(':') >= 0)
            throw new IOException("密码加密参数无效");
        byte[] value = (password == null ? "" : password).getBytes(UTF8);
        if (value.length > 64 * 1024) { Arrays.fill(value, (byte) 0); throw new IOException("密码过长，无法保存"); }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // AndroidKeyStore 要求由加密提供者生成新的 IV。
            // AndroidKeyStore requires the encryption provider to generate a fresh IV.
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != 12) throw new GeneralSecurityException("Invalid GCM nonce");
            cipher.updateAAD(identity(profile));
            return "1:" + token + ':' + hex(iv) + ':' + hex(cipher.doFinal(value));
        } finally { Arrays.fill(value, (byte) 0); }
    }

    public static String open(DatabaseProfile profile, String envelope, KeyResolver resolver)
            throws GeneralSecurityException, IOException {
        if (profile == null || envelope == null || envelope.length() > MAX_ENVELOPE)
            throw new IOException("保存的密码格式无效，请重新输入");
        String[] parts = envelope.split(":", -1);
        if (parts.length != 4 || !"1".equals(parts[0]) || parts[1].length() == 0)
            throw new IOException("保存的密码格式无效，请重新输入");
        byte[] iv = unhex(parts[2]), encrypted = unhex(parts[3]);
        if (iv.length != 12 || encrypted.length < 16 || encrypted.length > 64 * 1024 + 16)
            throw new IOException("保存的密码格式无效，请重新输入");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, resolver.resolve(parts[1]), new GCMParameterSpec(128, iv));
        cipher.updateAAD(identity(profile));
        byte[] value = cipher.doFinal(encrypted);
        try { return new String(value, UTF8); }
        finally { Arrays.fill(value, (byte) 0); }
    }

    public static String hex(byte[] value) {
        char[] chars = new char[value.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < value.length; i++) {
            chars[i * 2] = digits[(value[i] & 255) >>> 4]; chars[i * 2 + 1] = digits[value[i] & 15];
        }
        return new String(chars);
    }
    public static byte[] unhex(String value) throws IOException {
        if (value == null || value.length() % 2 != 0 || value.length() > MAX_ENVELOPE)
            throw new IOException("保存的密码编码无效，请重新输入");
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int a = Character.digit(value.charAt(i * 2), 16), b = Character.digit(value.charAt(i * 2 + 1), 16);
            if (a < 0 || b < 0) throw new IOException("保存的密码编码无效，请重新输入");
            bytes[i] = (byte) ((a << 4) | b);
        }
        return bytes;
    }
}
