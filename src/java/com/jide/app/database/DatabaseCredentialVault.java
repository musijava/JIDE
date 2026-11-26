package com.jide.app.database;

import android.content.Context;
import android.os.Build;
import android.security.KeyPairGeneratorSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.Calendar;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.x500.X500Principal;

public final class DatabaseCredentialVault implements DatabaseStore.Credentials {
    private static final String AES_ALIAS = "jide.database.credentials.aes.v1";
    private static final String RSA_ALIAS = "jide.database.credentials.rsa.v1";
    private final Context context;
    public DatabaseCredentialVault(Context context) {
        if (context == null) throw new IllegalArgumentException("密码存储上下文不能为空");
        this.context = context.getApplicationContext();
    }
    private KeyStore store() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null); return store;
    }
    @Override public synchronized String seal(DatabaseProfile profile, String password) throws IOException {
        try {
            KeyStore store = store();
            if (Build.VERSION.SDK_INT >= 23)
                return DatabaseCredentialCipher.seal(profile, password, ModernKey.get(store), "g");
            if (!store.containsAlias(RSA_ALIAS)) {
                Calendar start = Calendar.getInstance(), end = Calendar.getInstance(); end.add(Calendar.YEAR, 30);
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
                generator.initialize(new KeyPairGeneratorSpec.Builder(context).setAlias(RSA_ALIAS)
                        .setSubject(new X500Principal("CN=JIDE database credentials"))
                        .setSerialNumber(BigInteger.ONE).setStartDate(start.getTime()).setEndDate(end.getTime())
                        .setKeySize(2048).build());
                generator.generateKeyPair();
            }
            Certificate certificate = store.getCertificate(RSA_ALIAS);
            if (certificate == null) throw new GeneralSecurityException("RSA key unavailable");
            byte[] key = new byte[32]; new SecureRandom().nextBytes(key);
            try {
                Cipher wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                wrapper.init(Cipher.ENCRYPT_MODE, certificate.getPublicKey());
                String token = "r" + DatabaseCredentialCipher.hex(wrapper.doFinal(key));
                return DatabaseCredentialCipher.seal(profile, password, new SecretKeySpec(key, "AES"), token);
            } finally { Arrays.fill(key, (byte) 0); }
        } catch (GeneralSecurityException error) { throw new IOException("无法保存数据库密码，请重试"); }
    }
    @Override public synchronized String open(DatabaseProfile profile, String envelope) throws IOException {
        try {
            final KeyStore store = store();
            return DatabaseCredentialCipher.open(profile, envelope, new DatabaseCredentialCipher.KeyResolver() {
                @Override public SecretKey resolve(String token) throws GeneralSecurityException, IOException {
                    if ("g".equals(token)) {
                        if (Build.VERSION.SDK_INT < 23 || !store.containsAlias(AES_ALIAS))
                            throw new GeneralSecurityException("AES key unavailable");
                        return (SecretKey) store.getKey(AES_ALIAS, null);
                    }
                    if (!token.startsWith("r") || token.length() != 513 || !store.containsAlias(RSA_ALIAS))
                        throw new IOException("保存的密码密钥已不可用，请重新输入");
                    Cipher wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    wrapper.init(Cipher.DECRYPT_MODE, (PrivateKey) store.getKey(RSA_ALIAS, null));
                    byte[] key = wrapper.doFinal(DatabaseCredentialCipher.unhex(token.substring(1)));
                    try {
                        if (key.length != 32) throw new GeneralSecurityException("Invalid AES key");
                        return new SecretKeySpec(key, "AES");
                    } finally { Arrays.fill(key, (byte) 0); }
                }
            });
        } catch (GeneralSecurityException error) { throw new IOException("保存的数据库密码无法解密，请重新输入后保存"); }
    }
    /**
     * 避免在 Android 21/22 上解析 API 23 的类。
     * Avoid resolving API 23 classes on Android 21/22.
     */
    private static final class ModernKey {
        static SecretKey get(KeyStore store) throws GeneralSecurityException {
            if (!store.containsAlias(AES_ALIAS)) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(AES_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256).build());
                generator.generateKey();
            }
            return (SecretKey) store.getKey(AES_ALIAS, null);
        }
    }
}
