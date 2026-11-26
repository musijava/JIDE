package com.jide.app.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class GitCredentialCipher implements GitCredentialStore.Cipher {
    private final SecretKey key;
    public GitCredentialCipher(SecretKey key) { this.key = key; }

    @Override public byte[] seal(String identity, byte[] plaintext) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != 12) throw new GeneralSecurityException();
            cipher.updateAAD(identity.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] envelope = new byte[13 + ciphertext.length];
            envelope[0] = 1;
            System.arraycopy(iv, 0, envelope, 1, 12);
            System.arraycopy(ciphertext, 0, envelope, 13, ciphertext.length);
            return envelope;
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw new IOException("无法加密 Git 登录信息");
        }
    }

    @Override public byte[] open(String identity, byte[] envelope) throws IOException {
        if (envelope == null || envelope.length < 29 || envelope[0] != 1)
            throw new IOException("保存的 Git 登录信息格式无效，请重新输入");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(128, Arrays.copyOfRange(envelope, 1, 13)));
            cipher.updateAAD(identity.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(envelope, 13, envelope.length - 13);
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw new IOException("保存的 Git 登录信息无法解密，请重新输入");
        }
    }
}
