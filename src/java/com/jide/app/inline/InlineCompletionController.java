package com.jide.app.inline;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class InlineCompletionController implements AutoCloseable {
    public interface Scheduler {
        void postDelayed(Runnable task, long delayMs);
        void remove(Runnable task);
        long now();
    }
    public interface Listener {
        void onSuggestion(String text, boolean finished);
        default void onBusy(boolean busy) { }
        default void onOutcome(String reason) { }
    }
    public interface Preparation { InlineCompletionClient.Cancellable prepare(Prepared callback); }
    public interface Prepared { void onReady(String reference, String identity); }
    private static final int PREPARATION_TIMEOUT_MS = 2000;
    private static final int REFERENCE_CHARACTERS = 9000;
    private static final int CACHE_ENTRIES = 32;
    private static final int CACHE_CHARACTERS = 131072;
    private final InlineCompletionClient client;
    private final Scheduler scheduler;
    private final Listener listener;
    private final LinkedHashMap<Key, String> cache = new LinkedHashMap<Key, String>(16, 0.75f, true);
    private InlineCompletionConfig config = InlineCompletionConfig.defaults();
    private long generation;
    private long cooldownUntil;
    private Runnable pending;
    private Active active;
    private Key completedKey;
    private int cacheCharacters;
    private boolean closed, busy;
    private long lastInputAt = -1, inputInterval;
    private long responseLatency;

    public InlineCompletionController(InlineCompletionClient client, Scheduler scheduler, Listener listener) {
        if (client == null || scheduler == null || listener == null)
            throw new IllegalArgumentException("controller arguments");
        this.client = client; this.scheduler = scheduler; this.listener = listener;
    }

    public synchronized void configure(InlineCompletionConfig next) {
        if (next == null) throw new IllegalArgumentException("config");
        if (closed || config.equals(next)) return;
        cancelInternal();
        config = next;
        cache.clear(); cacheCharacters = 0;
        lastInputAt = -1; inputInterval = responseLatency = cooldownUntil = 0;
        listener.onSuggestion("", true);
    }

    /**
     * 调用方提供有界上下文，并先拒绝选区、输入法组合与隐藏的编辑器。
     * The caller supplies bounded context and rejects selections/composing/hidden editors first.
     */
    public synchronized void changed(String prefix, String suffix, int caret) {
        changed(prefix, suffix, caret, null);
    }

    public synchronized void changed(String prefix, String suffix, int caret, final Preparation preparation) {
        changed(prefix, suffix, caret, preparation, false);
    }

    public synchronized void changed(String prefix, String suffix, int caret, final Preparation preparation,
            boolean adaptive) {
        if (closed) return;
        cancelInternal();
        listener.onSuggestion("", true);
        if (!config.canRequest() || caret < 0) return;
        final Key key = new Key(prefix == null ? "" : prefix, suffix == null ? "" : suffix, caret, config);
        final long expected = generation;
        long cooldown = Math.max(0L, cooldownUntil - scheduler.now());
        pending = new Runnable() {
            public void run() { start(expected, key, preparation); }
        };
        scheduler.postDelayed(pending, Math.max(requestDelay(key, adaptive), cooldown));
    }

    private long requestDelay(Key key, boolean adaptive) {
        long now = scheduler.now(), delay = config.delayMs;
        if (adaptive && delay > 0) {
            if (lastInputAt >= 0 && now > lastInputAt && now - lastInputAt < 2000L) {
                long interval = now - lastInputAt;
                inputInterval = inputInterval == 0 ? interval : (inputInterval * 3 + interval) / 4;
                delay = Math.max(delay / 2, Math.min(Math.min(1000L, delay * 2), inputInterval * 3 / 2));
            }
            String prefix = key.prefix;
            if (!prefix.isEmpty() && "({.\n".indexOf(prefix.charAt(prefix.length() - 1)) >= 0)
                delay = Math.max(config.delayMs / 3, delay * 2 / 3);
            if (responseLatency > 0) delay = Math.max(config.delayMs / 3, delay - Math.min(delay / 3, responseLatency / 4));
            lastInputAt = now;
        }
        return delay;
    }

    /**
     * 编辑器已证明这是精确插入，且依赖与后缀都没有变化。
     * The editor has proved an exact insertion with unchanged dependencies and suffix.
     */
    public synchronized boolean consume(String typed) {
        Active request = active;
        if (closed || request == null || !request.prepared || request.finished || typed == null || typed.isEmpty()) return false;
        String clean = request.key.config.filterContent
                ? InlineCompletionContext.clean(request.latest, request.key.suffix) : request.latest;
        if (!clean.startsWith(request.consumedPrefix) || request.consumed > clean.length()
                || !clean.startsWith(typed, request.consumed)) return false;
        request.consumed += typed.length();
        request.consumedPrefix += typed;
        listener.onSuggestion(clean.substring(request.consumed), false);
        return true;
    }

    private synchronized void start(long expected, Key key, Preparation preparation) {
        if (closed || generation != expected || !config.equals(key.config)) return;
        pending = null;
        final Active request = new Active(expected, key);
        request.requiresIdentity = preparation != null;
        active = request;
        setBusy(true);
        if (closed || active != request || generation != expected) return;
        if (preparation == null) { prepared(request, "", ""); return; }
        armTimeout(request, PREPARATION_TIMEOUT_MS);
        try {
            InlineCompletionClient.Cancellable handle = preparation.prepare(new Prepared() {
                public void onReady(final String reference, final String identity) {
                    enqueuePrepared(request, reference, identity);
                }
            });
            if (active == request && !request.prepared && !request.finished) request.preparation = handle;
            else if (handle != null) handle.cancel();
        } catch (RuntimeException failure) {
            expire(request);
        }
    }

    private synchronized void enqueuePrepared(final Active request, final String reference, final String identity) {
        if (closed || active != request || generation != request.generation
                || request.finished || request.prepared || request.preparationDelivery != null) return;
        request.preparationDelivery = new Runnable() {
            public void run() { prepared(request, reference, identity); }
        };
        if (request.timeout != null) scheduler.remove(request.timeout);
        scheduler.postDelayed(request.preparationDelivery, 0L);
    }

    private synchronized void prepared(final Active request, String reference, String identity) {
        request.preparationDelivery = null;
        if (closed || active != request || generation != request.generation
                || request.finished || request.prepared) return;
        if (request.requiresIdentity && (identity == null || identity.isEmpty())) {
            expire(request);
            return;
        }
        request.prepared = true;
        request.preparation = null;
        if (request.timeout != null) scheduler.remove(request.timeout);
        Key initial = request.key;
        request.key = new Key(initial.prefix, initial.suffix, initial.caret, initial.config,
                boundedReference(reference), identity == null ? "" : identity);
        String cached = cache.get(request.key);
        if (cached != null) {
            request.finished = true;
            active = null;
            completedKey = request.key;
            listener.onSuggestion(cached, true);
            if (active == null) setBusy(false);
            return;
        }
        armTimeout(request, config.timeoutMs);
        request.startedAt = scheduler.now();
        try {
            InlineCompletionPrompt prompt = InlineCompletionPrompt.build(config, request.key.prefix,
                    request.key.suffix, instructions(), request.key.reference);
            InlineCompletionClient.Cancellable handle = client.request(config, prompt.prefix, prompt.suffix,
                    new InlineCompletionClient.Callback() {
                        public void onResult(String text, boolean finished) {
                            enqueue(request, text == null ? "" : text, finished);
                        }
                        @Override public void onInterrupted(String text) {
                            enqueue(request, "", true, true);
                        }
                        @Override public void onTerminal(String text, InlineCompletionClient.End end) {
                            terminal(request, text, end);
                        }
                    });
            if (active == request && !request.finished) request.handle = handle;
            else if (handle != null) handle.cancel();
        } catch (RuntimeException failure) {
            expire(request);
        }
    }

    /**
     * 流式预览只是临时的；只有已完成的响应才能进入缓存。
     * Streaming previews are provisional; only a completed response may enter the cache.
     */
    private synchronized void enqueue(final Active request, String text, boolean finished) {
        enqueue(request, text, finished, false);
    }

    private synchronized void terminal(Active request, String text, InlineCompletionClient.End end) {
        if (active != request || request.finished || request.latestFinished) return;
        request.end = end;
        // 在裁剪受限响应之前，先按后缀校验完整的插入内容。
        // Validate the complete insertion against its suffix before trimming a limited response.
        // 受 token 限制的表达式可能已经完整，因为分隔符位于后缀中。
        // A token-limited expression may already be complete because delimiters live in the suffix.
        enqueue(request, end == InlineCompletionClient.End.STOP || end == InlineCompletionClient.End.TOKEN_LIMIT
                ? (text == null ? "" : text) : "", true, end != InlineCompletionClient.End.STOP);
    }

    private synchronized void enqueue(final Active request, String text, boolean finished, boolean interrupted) {
        if (closed || active != request || generation != request.generation
                || request.finished || request.latestFinished
                || (!finished && !request.key.config.stream)) return;
        // 空闲预算由到达时间决定，即使 UI 队列被阻塞。
        // Arrival time owns the idle budget, even while the UI queue is blocked.
        // 迟到的数据块绝不能复活尚未派发的看门狗。
        // A late chunk must not revive a watchdog that has not been dispatched yet.
        if (request.key.config.stream) {
            if (scheduler.now() >= request.timeoutAt) return;
            if (!finished && text.length() > request.receivedCharacters) {
                request.receivedCharacters = text.length();
                armTimeout(request, request.key.config.timeoutMs);
            }
        }
        if (!text.isEmpty() && !request.latencyRecorded) {
            long elapsed = Math.max(0L, scheduler.now() - request.startedAt);
            responseLatency = responseLatency == 0 ? elapsed : (responseLatency * 3 + elapsed) / 4;
            request.latencyRecorded = true;
        }
        request.latest = text;
        request.latestFinished |= finished;
        request.interrupted |= interrupted;
        if (finished) scheduler.remove(request.timeout);
        if (request.delivery != null) return;
        request.delivery = new Runnable() {
            public void run() { publish(request); }
        };
        scheduler.postDelayed(request.delivery, 0L);
    }

    private void armTimeout(final Active request, long delayMs) {
        if (request.timeout != null) scheduler.remove(request.timeout);
        long now = scheduler.now();
        request.timeoutAt = now > Long.MAX_VALUE - delayMs ? Long.MAX_VALUE : now + delayMs;
        request.timeout = new Runnable() {
            public void run() { expire(request, this); }
        };
        scheduler.postDelayed(request.timeout, delayMs);
    }

    private synchronized void expire(Active request, Runnable timeout) {
        // removeCallbacks 无法撤回已经出队的旧 interval 或 preparation 计时器。
        // removeCallbacks cannot retract an old interval or preparation timer already dequeued.
        if (request.timeout == timeout) expire(request);
    }

    private synchronized void publish(Active request) {
        request.delivery = null;
        if (closed || active != request || generation != request.generation || request.finished) return;
        boolean finished = request.latestFinished;
        String text = request.key.config.filterContent
                ? InlineCompletionContext.clean(request.latest, request.key.suffix) : request.latest;
        if (request.consumed > 0) {
            text = text.startsWith(request.consumedPrefix) ? text.substring(request.consumed) : "";
        }
        if (finished) {
            request.finished = true;
            active = null;
            scheduler.remove(request.timeout);
            listener.onOutcome(request.end.name().toLowerCase(java.util.Locale.ROOT)
                    + (request.end == InlineCompletionClient.End.TOKEN_LIMIT
                    ? (!request.key.config.filterContent ? ":unfiltered"
                    : text.isEmpty() ? ":empty" : ":validate_in_context") : ""));
            if (!text.isEmpty() && !request.interrupted && request.consumed == 0) {
                putCache(request.key, text);
                completedKey = request.key;
            }
        }
        listener.onSuggestion(text, finished);
        if (finished && active == null) setBusy(false);
    }

    private synchronized void expire(Active request) {
        if (closed || active != request || request.finished) return;
        // removeCallbacks 无法撤回已被 UI 出队的看门狗。
        // removeCallbacks cannot retract a watchdog already dequeued by the UI.
        // 在运行之前就被接受的终止回调仍然拥有完整结果。
        // A terminal callback accepted before it runs still owns the complete result.
        if (request.latestFinished) {
            if (request.delivery != null) scheduler.remove(request.delivery);
            publish(request);
            return;
        }
        if (!request.prepared && request.preparationDelivery != null) {
            Runnable preparedDelivery = request.preparationDelivery;
            scheduler.remove(preparedDelivery);
            preparedDelivery.run();
            return;
        }
        // 已过期的请求没有完整响应，即使其传输层缓冲了文本。
        // An expired request has no complete response, even if its transport buffered text.
        listener.onOutcome(request.prepared ? (request.key.config.stream ? "idle_timeout" : "request_timeout")
                : "preparation_timeout");
        cancelInternal();
        listener.onSuggestion("", true);
    }

    public synchronized void cancel() {
        if (closed) return;
        cancelInternal();
        listener.onSuggestion("", true);
    }

    /**
     * 停止任何待处理的请求，但不改变已经完成的预览。
     * Stop any pending request without changing an already completed preview.
     */
    public synchronized void stop() {
        if (!closed) cancelInternal();
    }

    public synchronized void accepted() {
        if (closed) return;
        long now = scheduler.now();
        cooldownUntil = now > Long.MAX_VALUE - 500L ? Long.MAX_VALUE : now + 500L;
        cancelInternal();
        listener.onSuggestion("", true);
    }

    /**
     * 语义拒绝之后，不得再作为缓存建议提供。
     * A semantic rejection must not be served again as a cached suggestion.
     */
    public synchronized void rejected() {
        if (completedKey == null) return;
        String previous = cache.remove(completedKey);
        if (previous != null) cacheCharacters -= (int) (completedKey.characters() + previous.length());
        completedKey = null;
    }

    private void cancelInternal() {
        generation++;
        completedKey = null;
        if (pending != null) { scheduler.remove(pending); pending = null; }
        Active request = active;
        active = null;
        if (request != null) {
            request.finished = true;
            if (request.timeout != null) scheduler.remove(request.timeout);
            if (request.delivery != null) scheduler.remove(request.delivery);
            if (request.preparationDelivery != null) scheduler.remove(request.preparationDelivery);
            if (request.preparation != null) request.preparation.cancel();
            if (request.handle != null) request.handle.cancel();
        }
        setBusy(false);
    }

    private void setBusy(boolean next) {
        if (busy == next) return;
        busy = next;
        listener.onBusy(next);
    }

    private void putCache(Key key, String text) {
        long measured = key.characters() + text.length();
        if (measured > CACHE_CHARACTERS) return;
        int size = (int) measured;
        String previous = cache.put(key, text);
        if (previous == null) cacheCharacters += size;
        else cacheCharacters += text.length() - previous.length();
        Iterator<Map.Entry<Key, String>> iterator = cache.entrySet().iterator();
        while ((cache.size() > CACHE_ENTRIES || cacheCharacters > CACHE_CHARACTERS) && iterator.hasNext()) {
            Map.Entry<Key, String> entry = iterator.next();
            cacheCharacters -= entry.getKey().characters() + entry.getValue().length();
            iterator.remove();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        cancelInternal();
        closed = true;
        cache.clear(); cacheCharacters = 0;
        listener.onSuggestion("", true);
        client.close();
    }

    private static final class Active {
        final long generation;
        Key key;
        InlineCompletionClient.Cancellable handle, preparation;
        Runnable timeout, delivery, preparationDelivery;
        String latest = "", consumedPrefix = "";
        long timeoutAt, startedAt;
        int receivedCharacters, consumed;
        boolean latencyRecorded;
        boolean latestFinished, finished, prepared, requiresIdentity, interrupted;
        InlineCompletionClient.End end = InlineCompletionClient.End.STOP;
        Active(long generation, Key key) { this.generation = generation; this.key = key; }
    }

    private static final class Key {
        final String prefix, suffix, reference, identity;
        final int caret;
        final InlineCompletionConfig config;
        Key(String prefix, String suffix, int caret, InlineCompletionConfig config) {
            this(prefix, suffix, caret, config, "", "");
        }
        Key(String prefix, String suffix, int caret, InlineCompletionConfig config, String reference, String identity) {
            this.prefix = prefix; this.suffix = suffix; this.caret = caret; this.config = config;
            this.reference = reference; this.identity = identity;
        }
        long characters() { return (long) prefix.length() + suffix.length() + reference.length() + identity.length(); }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return caret == key.caret && prefix.equals(key.prefix) && suffix.equals(key.suffix)
                    && reference.equals(key.reference) && identity.equals(key.identity) && config.equals(key.config);
        }
        @Override public int hashCode() {
            int hash = 31 * prefix.hashCode() + suffix.hashCode();
            hash = 31 * (31 * hash + caret) + config.hashCode();
            return 31 * (31 * hash + reference.hashCode()) + identity.hashCode();
        }
    }

    private static String boundedReference(String reference) {
        if (reference == null || reference.isEmpty()) return "";
        int end = Math.min(reference.length(), REFERENCE_CHARACTERS);
        if (end < reference.length() && Character.isHighSurrogate(reference.charAt(end - 1))) end--;
        // 即使上游签名包含异常文本，也要把事实保留在注释内部。
        // Keep facts inside their comment even if an upstream signature contains unusual text.
        String text = reference.substring(0, end).replace("*/", "* /");
        end = Math.min(text.length(), REFERENCE_CHARACTERS);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    private static String instructions() {
        return "Continue only the current declaration, statement or expression at the cursor. "
                + "Preserve surrounding logic and argument meanings. Use only supported accessible APIs, "
                + "respecting types, overloads, static access and every call-chain return type. "
                + "Do not invent members or unavailable APIs; return empty when required evidence is missing. "
                + "Do not redeclare existing variables, parameters, fields, types or same-signature methods/constructors. "
                + "Use the generation position and scope restrictions; account for later suffix declarations and your own output. "
                + "Changing a return type, static modifier, parameter name or generic argument does not make a legal overload. "
                + "Reuse suitable variables; introduce locals only with nonconflicting scope and valid initialization. "
                + "Respect final/capture rules, expected types, checked exceptions, Java level and valid control flow. "
                + "Keep legal overloads, inherited overrides and disjoint scopes. "
                + "Never copy a callable API/reference declaration into a new declaration that already exists. "
                + "Do not repeat the prefix, suffix or reference examples, or add unrelated wrappers/imports. "
                + "Declaration constraints override reference examples. Leave retained suffix statements reachable. "
                + "If required declaration/scope evidence is incomplete, prefer empty output over a guessed declaration.\n"
                + "Complete missing text between the exact prefix and suffix, including within identifiers. "
                + "In comments or strings continue that content, preserving escapes and existing closing delimiters.";
    }
}
