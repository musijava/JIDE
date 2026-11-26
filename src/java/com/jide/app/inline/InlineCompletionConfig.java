package com.jide.app.inline;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;

public final class InlineCompletionConfig {
    public static final int MIN_INPUT_TOKENS = 1024;
    public static final int MAX_INPUT_TOKENS = 32768;
    public static final int DEFAULT_INPUT_TOKENS = 8192;
    public final boolean enabled;
    public final boolean stream;
    public final boolean filterContent;
    public final boolean showProgress;
    public final int delayMs;
    public final int maxTokens;
    public final int timeoutMs;
    public final int maxInputTokens;
    public final String apiKey;
    public final String model;
    public final String endpoint;
    private final boolean officialEndpoint;

    public InlineCompletionConfig(boolean enabled, int delayMs, int maxTokens,
            int timeoutMs, String apiKey, String model, String endpoint) {
        this(enabled, delayMs, maxTokens, timeoutMs, apiKey, model, endpoint, DEFAULT_INPUT_TOKENS);
    }

    public InlineCompletionConfig(boolean enabled, int delayMs, int maxTokens,
            int timeoutMs, String apiKey, String model, String endpoint,
            int maxInputTokens) {
        this(enabled, delayMs, maxTokens, timeoutMs, apiKey, model, endpoint,
                maxInputTokens, false);
    }

    public InlineCompletionConfig(boolean enabled, int delayMs, int maxTokens,
            int timeoutMs, String apiKey, String model, String endpoint,
            int maxInputTokens, boolean stream) {
        this(enabled, delayMs, maxTokens, timeoutMs, apiKey, model, endpoint,
                maxInputTokens, stream, true);
    }

    public InlineCompletionConfig(boolean enabled, int delayMs, int maxTokens,
            int timeoutMs, String apiKey, String model, String endpoint,
            int maxInputTokens, boolean stream, boolean filterContent) {
        this(enabled, delayMs, maxTokens, timeoutMs, apiKey, model, endpoint,
                maxInputTokens, stream, filterContent, true);
    }

    public InlineCompletionConfig(boolean enabled, int delayMs, int maxTokens,
            int timeoutMs, String apiKey, String model, String endpoint,
            int maxInputTokens, boolean stream, boolean filterContent, boolean showProgress) {
        if (delayMs < 0) throw new IllegalArgumentException("触发延迟不能小于零");
        if (maxTokens < 0) throw new IllegalArgumentException("最大输出 token 数不能小于零");
        if (timeoutMs <= 0) throw new IllegalArgumentException("超时时间必须大于零");
        if (maxInputTokens < MIN_INPUT_TOKENS || maxInputTokens > MAX_INPUT_TOKENS)
            throw new IllegalArgumentException("最大输入 token 数必须为 1024～32768");
        this.apiKey = normalize(apiKey);
        this.model = normalize(model);
        this.endpoint = normalize(endpoint);
        if (containsNewline(this.apiKey)) throw new IllegalArgumentException("API 密钥不能包含换行");
        if (this.model.isEmpty() || containsNewline(this.model))
            throw new IllegalArgumentException("请输入有效的模型名称");
        try {
            URI uri = new URI(this.endpoint);
            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme)
                    || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() < -1)
                throw new IllegalArgumentException("请输入完整的 HTTPS 接口地址");
            this.officialEndpoint = "api.deepseek.com".equalsIgnoreCase(uri.getHost());
        } catch (URISyntaxException invalid) {
            // 异常与日志中都不要带上输入的地址或凭据。
            // Do not include the entered address or credential in exceptions or logs.
            throw new IllegalArgumentException("请输入有效的接口地址");
        }
        this.enabled = enabled;
        this.stream = stream;
        this.filterContent = filterContent;
        this.showProgress = showProgress;
        this.delayMs = delayMs;
        this.maxTokens = maxTokens;
        this.timeoutMs = timeoutMs;
        this.maxInputTokens = maxInputTokens;
    }

    public static InlineCompletionConfig defaults() {
        return new InlineCompletionConfig(false, 300, 512, 5000, "", "deepseek-flash",
                "https://api.deepseek.com/beta/completions");
    }

    public boolean canRequest() {
        return enabled && !apiKey.isEmpty();
    }

    /**
     * 只有配置的 token 上限与提供方的硬上限约束生成长度。
     * Only the configured token limit and the provider's hard cap bound generation.
     */
    public int effectiveMaxTokens() {
        return officialEndpoint && maxTokens > 0 ? Math.min(4096, maxTokens) : maxTokens;
    }

    private static String normalize(String value) { return value == null ? "" : value.trim(); }
    private static boolean containsNewline(String value) {
        return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof InlineCompletionConfig)) return false;
        InlineCompletionConfig that = (InlineCompletionConfig) other;
        return enabled == that.enabled && stream == that.stream && filterContent == that.filterContent
                && showProgress == that.showProgress
                && delayMs == that.delayMs
                && maxTokens == that.maxTokens && timeoutMs == that.timeoutMs
                && maxInputTokens == that.maxInputTokens
                && apiKey.equals(that.apiKey) && model.equals(that.model) && endpoint.equals(that.endpoint);
    }

    @Override public int hashCode() {
        return Objects.hash(enabled, delayMs, maxTokens, timeoutMs, apiKey, model, endpoint,
                maxInputTokens, stream, filterContent, showProgress);
    }

    @Override public String toString() {
        return "InlineCompletionConfig{enabled=" + enabled + ", stream=" + stream
                + ", filterContent=" + filterContent + ", showProgress=" + showProgress + ", delayMs=" + delayMs
                + ", maxTokens=" + maxTokens
                + ", timeoutMs=" + timeoutMs
                + ", maxInputTokens=" + maxInputTokens + ", credential="
                + (apiKey.isEmpty() ? "empty" : "configured") + "}";
    }
}
