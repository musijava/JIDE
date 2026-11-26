package com.jide.app.ui;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.jide.app.git.GitCredentialCipher;
import com.jide.app.git.GitCredentialStore;
import java.io.IOException;
import java.security.KeyStore;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

public final class GitCredentialVault implements GitCredentialStore.Cipher {
    private static final String ALIAS = "jide.git.credentials.aes.v1";
    private static synchronized SecretKey key(boolean create) throws IOException {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
            if (!store.containsAlias(ALIAS)) {
                if (!create) throw new IOException();
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
                generator.generateKey();
            }
            SecretKey key = (SecretKey) store.getKey(ALIAS, null);
            if (key == null) throw new IOException();
            return key;
        } catch (Exception failure) { throw new IOException("Git 登录信息密钥不可用，请重新输入"); }
    }
    @Override public byte[] seal(String identity, byte[] plaintext) throws IOException {
        return new GitCredentialCipher(key(true)).seal(identity, plaintext);
    }
    @Override public byte[] open(String identity, byte[] envelope) throws IOException {
        return new GitCredentialCipher(key(false)).open(identity, envelope);
    }
}
