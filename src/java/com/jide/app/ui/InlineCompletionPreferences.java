package com.jide.app.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.KeyPairGeneratorSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.jide.app.git.GitCredentialCipher;
import com.jide.app.inline.InlineCompletionConfig;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.x500.X500Principal;

public final class InlineCompletionPreferences {
    private static final String PREFIX = "inline_completion.";
    private static final String SECRET = PREFIX + "key_envelope";
    private final SharedPreferences preferences;
    private final KeyCipher cipher;
    private volatile boolean keyUnavailable;

    public interface KeyCipher {
        String seal(String endpoint, String key) throws IOException;
        String open(String endpoint, String envelope) throws IOException;
    }

    public InlineCompletionPreferences(Context context, SharedPreferences preferences) {
        this(preferences, new Vault(context));
    }

    public InlineCompletionPreferences(SharedPreferences preferences, KeyCipher cipher) {
        if (preferences == null || cipher == null) throw new IllegalArgumentException("preferences");
        this.preferences = preferences;
        this.cipher = cipher;
    }

    public InlineCompletionConfig read() {
        synchronized (preferences) { return readLocked(); }
    }

    private InlineCompletionConfig readLocked() {
        InlineCompletionConfig defaults = InlineCompletionConfig.defaults();
        Map<String, ?> values = preferences.getAll();
        Object envelope = values.get(SECRET);
        Object storedEndpoint = values.get(PREFIX + "endpoint");
        boolean invalidEndpoint = storedEndpoint == null ? envelope != null
                : !(storedEndpoint instanceof String) || !validEndpoint(((String) storedEndpoint).trim());
        String endpoint = string(values, "endpoint", defaults.endpoint).trim();
        if (!validEndpoint(endpoint)) endpoint = defaults.endpoint;
        String model = string(values, "model", defaults.model).trim();
        if (model.length() == 0 || model.indexOf('\r') >= 0 || model.indexOf('\n') >= 0) model = defaults.model;
        String key = "";
        keyUnavailable = invalidEndpoint;
        // 损坏的地址不得把已有密钥静默改发到默认服务。
        // A damaged address must not quietly redirect a saved key to the default service.
        // 地址/密钥重新确认前保持不可请求。
        // Remain unable to request until the address/key are confirmed again.
        if (invalidEndpoint) { }
        else if (envelope instanceof String && !((String) envelope).isEmpty()) {
            try {
                key = cipher.open(endpoint, (String) envelope);
                if (key == null || key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0) {
                    key = "";
                    keyUnavailable = true;
                }
            }
            catch (IOException | RuntimeException unavailable) { keyUnavailable = true; }
        } else if (envelope != null) keyUnavailable = true;
        Object enabled = values.get(PREFIX + "enabled");
        Object stream = values.get(PREFIX + "stream");
        Object filterContent = values.get(PREFIX + "filter_content");
        Object showProgress = values.get(PREFIX + "show_progress");
        return new InlineCompletionConfig(enabled instanceof Boolean ? (Boolean) enabled : defaults.enabled,
                number(values, "delay_ms", defaults.delayMs, true),
                number(values, "max_tokens", defaults.maxTokens, true),
                number(values, "timeout_ms", defaults.timeoutMs, false), key, model, endpoint,
                inputTokens(values, defaults.maxInputTokens),
                stream instanceof Boolean ? (Boolean) stream : defaults.stream,
                filterContent instanceof Boolean ? (Boolean) filterContent : defaults.filterContent,
                showProgress instanceof Boolean ? (Boolean) showProgress : defaults.showProgress);
    }

    public boolean isKeyUnavailable() { return keyUnavailable; }

    public void save(InlineCompletionConfig config) throws IOException {
        validate(config);
        synchronized (preferences) { saveLocked(config); }
    }

    private void saveLocked(InlineCompletionConfig config) throws IOException {
        // 加密必须在改动任何偏好设置之前完成，包括启用开关。
        // Encryption must succeed before any preference is mutated, including the enable switch.
        String encrypted;
        try { encrypted = config.apiKey.isEmpty() ? null : cipher.seal(config.endpoint, config.apiKey); }
        catch (RuntimeException unavailable) { throw new IOException("无法安全保存 API 密钥"); }
        if (!config.apiKey.isEmpty() && (encrypted == null || encrypted.isEmpty()))
            throw new IOException("无法安全保存 API 密钥");
        Map<String, Object> before = snapshot();
        try {
            SharedPreferences.Editor editor = preferences.edit()
                    .putBoolean(PREFIX + "enabled", config.enabled)
                    .putBoolean(PREFIX + "stream", config.stream)
                    .putBoolean(PREFIX + "filter_content", config.filterContent)
                    .putBoolean(PREFIX + "show_progress", config.showProgress)
                    .putInt(PREFIX + "delay_ms", config.delayMs)
                    .remove(PREFIX + "max_lines")
                    .putInt(PREFIX + "max_tokens", config.maxTokens)
                    .putInt(PREFIX + "timeout_ms", config.timeoutMs)
                    .remove(PREFIX + "preview_lines")
                    .putInt(PREFIX + "max_input_tokens", config.maxInputTokens)
                    .remove(PREFIX + "prefix_tokens")
                    .remove(PREFIX + "suffix_tokens")
                    .putString(PREFIX + "model", config.model)
                    .putString(PREFIX + "endpoint", config.endpoint);
            if (encrypted == null) editor.remove(SECRET); else editor.putString(SECRET, encrypted);
            if (!editor.commit()) throw new IOException();
        } catch (IOException | RuntimeException unavailable) {
            restore(before);
            throw new IOException("无法保存行内续写设置，请重试");
        }
        keyUnavailable = false;
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, ?> entry : preferences.getAll().entrySet())
            if (entry.getKey().startsWith(PREFIX)) result.put(entry.getKey(), entry.getValue());
        return result;
    }

    /**
     * Android 的 commit 即使报告失败，也已先更新了内存。
     * Android commit updates memory before writing disk, even when it reports failure.
     */
    @SuppressWarnings("unchecked")
    private void restore(Map<String, Object> before) {
        try {
            SharedPreferences.Editor editor = preferences.edit();
            for (String key : preferences.getAll().keySet()) if (key.startsWith(PREFIX)) editor.remove(key);
            for (Map.Entry<String, Object> entry : before.entrySet()) {
                String key = entry.getKey(); Object value = entry.getValue();
                if (value instanceof String) editor.putString(key, (String) value);
                else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
                else if (value instanceof Integer) editor.putInt(key, (Integer) value);
                else if (value instanceof Long) editor.putLong(key, (Long) value);
                else if (value instanceof Float) editor.putFloat(key, (Float) value);
                else if (value instanceof Set) editor.putStringSet(key, new HashSet<String>((Set<String>) value));
            }
            // 写盘再次失败时，仍会先恢复内存快照再返回。
            // A second disk failure still restores the in-memory snapshot before returning.
            editor.commit();
        // 该次保存仍按失败返回。
        // The original save still reports failure.
        } catch (RuntimeException unavailable) { }
    }

    public static void validate(InlineCompletionConfig config) {
        if (config == null || config.delayMs < 0 || config.maxTokens < 0
                || config.timeoutMs <= 0 || config.apiKey == null || config.model == null
                || config.maxInputTokens < InlineCompletionConfig.MIN_INPUT_TOKENS
                || config.maxInputTokens > InlineCompletionConfig.MAX_INPUT_TOKENS
                || config.model.trim().isEmpty() || !validEndpoint(config.endpoint))
            throw new IllegalArgumentException("行内续写配置无效");
    }

    public static boolean validEndpoint(String value) {
        if (value == null || value.isEmpty()) return false;
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && !uri.getHost().isEmpty() && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getPort() >= -1 && uri.getPort() <= 65535;
        } catch (Exception invalid) { return false; }
    }

    private static String string(Map<String, ?> values, String name, String fallback) {
        Object value = values.get(PREFIX + name);
        return value instanceof String ? (String) value : fallback;
    }

    private static int number(Map<String, ?> values, String name, int fallback, boolean zeroAllowed) {
        Object value = values.get(PREFIX + name);
        if (!(value instanceof Integer)) return fallback;
        int number = (Integer) value;
        return number >= (zeroAllowed ? 0 : 1) ? number : fallback;
    }

    private static int inputTokens(Map<String, ?> values, int fallback) {
        // 旧的侧边预算不含规则/证据，其总和不是输入总量上限。
        // The old side budgets excluded rules/evidence, so their sum is not a total-input limit.
        // 读取旧版本安装时直接采用新默认值，不重写偏好设置。
        // Reading an older installation uses the new default without rewriting preferences.
        int value = number(values, "max_input_tokens", fallback, false);
        return value >= InlineCompletionConfig.MIN_INPUT_TOKENS
                && value <= InlineCompletionConfig.MAX_INPUT_TOKENS ? value : fallback;
    }

    private static final class Vault implements KeyCipher {
        private static final String AES_ALIAS = "jide.inline_completion.credentials.aes.v1";
        private static final String RSA_ALIAS = "jide.inline_completion.credentials.rsa.v1";
        private static final String AAD = "JIDE inline completion API key v1\n";
        private final Context context;

        Vault(Context context) {
            if (context == null) throw new IllegalArgumentException("context");
            this.context = context.getApplicationContext();
        }

        private KeyStore store() throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            return store;
        }

        @Override public synchronized String seal(String endpoint, String key) throws IOException {
            byte[] plaintext = key.getBytes(StandardCharsets.UTF_8);
            if (plaintext.length > 64 * 1024) {
                Arrays.fill(plaintext, (byte) 0);
                throw new IOException("API 密钥过长，无法保存");
            }
            try {
                KeyStore store = store();
                if (Build.VERSION.SDK_INT >= 23) return "a:" + hex(new GitCredentialCipher(
                        ModernKey.get(store, true)).seal(AAD + endpoint, plaintext));
                if (!store.containsAlias(RSA_ALIAS)) {
                    Calendar start = Calendar.getInstance(), end = Calendar.getInstance();
                    end.add(Calendar.YEAR, 30);
                    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
                    generator.initialize(new KeyPairGeneratorSpec.Builder(context).setAlias(RSA_ALIAS)
                            .setSubject(new X500Principal("CN=JIDE inline completion credentials"))
                            .setSerialNumber(BigInteger.ONE).setStartDate(start.getTime()).setEndDate(end.getTime())
                            .setKeySize(2048).build());
                    generator.generateKeyPair();
                }
                byte[] raw = new byte[32];
                new SecureRandom().nextBytes(raw);
                try {
                    Cipher wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    wrapper.init(Cipher.ENCRYPT_MODE, store.getCertificate(RSA_ALIAS).getPublicKey());
                    String wrapped = hex(wrapper.doFinal(raw));
                    return "r:" + wrapped + ':' + hex(new GitCredentialCipher(
                            new SecretKeySpec(raw, "AES")).seal(AAD + endpoint, plaintext));
                } finally { Arrays.fill(raw, (byte) 0); }
            } catch (Exception unavailable) { throw new IOException("无法加密 API 密钥，请重试"); }
            finally { Arrays.fill(plaintext, (byte) 0); }
        }

        @Override public synchronized String open(String endpoint, String envelope) throws IOException {
            if (envelope == null || envelope.length() > 256 * 1024)
                throw new IOException("保存的 API 密钥无效，请重新设置");
            try {
                String[] parts = envelope.split(":", -1);
                KeyStore store = store();
                SecretKey key;
                byte[] encrypted;
                if (parts.length == 2 && "a".equals(parts[0]) && Build.VERSION.SDK_INT >= 23) {
                    key = ModernKey.get(store, false);
                    encrypted = unhex(parts[1]);
                } else if (parts.length == 3 && "r".equals(parts[0]) && parts[1].length() == 512
                        && store.containsAlias(RSA_ALIAS)) {
                    Cipher wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    wrapper.init(Cipher.DECRYPT_MODE, (PrivateKey) store.getKey(RSA_ALIAS, null));
                    byte[] raw = wrapper.doFinal(unhex(parts[1]));
                    try {
                        if (raw.length != 32) throw new IOException();
                        key = new SecretKeySpec(raw, "AES");
                    } finally { Arrays.fill(raw, (byte) 0); }
                    encrypted = unhex(parts[2]);
                } else throw new IOException();
                byte[] plaintext = new GitCredentialCipher(key).open(AAD + endpoint, encrypted);
                try { return new String(plaintext, StandardCharsets.UTF_8); }
                finally { Arrays.fill(plaintext, (byte) 0); }
            } catch (Exception unavailable) { throw new IOException("保存的 API 密钥无法读取，请重新设置"); }
        }

        private static String hex(byte[] data) {
            char[] result = new char[data.length * 2];
            final char[] digits = "0123456789abcdef".toCharArray();
            for (int i = 0; i < data.length; i++) {
                result[i * 2] = digits[(data[i] & 255) >>> 4];
                result[i * 2 + 1] = digits[data[i] & 15];
            }
            return new String(result);
        }

        private static byte[] unhex(String value) throws IOException {
            if (value.length() % 2 != 0) throw new IOException();
            byte[] result = new byte[value.length() / 2];
            for (int i = 0; i < result.length; i++) {
                int a = Character.digit(value.charAt(i * 2), 16), b = Character.digit(value.charAt(i * 2 + 1), 16);
                if (a < 0 || b < 0) throw new IOException();
                result[i] = (byte) ((a << 4) | b);
            }
            return result;
        }

        /**
         * 把 API 23 的 keystore 类隔在 Android 21/22 的执行路径之外。
         * Keep API 23 keystore classes out of the Android 21/22 execution path.
         */
        private static final class ModernKey {
            static SecretKey get(KeyStore store, boolean create) throws Exception {
                if (!store.containsAlias(AES_ALIAS)) {
                    if (!create) throw new IOException();
                    KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                    generator.init(new KeyGenParameterSpec.Builder(AES_ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
                    generator.generateKey();
                }
                SecretKey key = (SecretKey) store.getKey(AES_ALIAS, null);
                if (key == null) throw new IOException();
                return key;
            }
        }
    }
}
