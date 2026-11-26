package com.jide.app.inline;

import com.jide.app.util.MiniJson;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class InlineCompletionClient implements AutoCloseable {
    public enum End { STOP, TOKEN_LIMIT, EMPTY, IDLE_TIMEOUT, REQUEST_TIMEOUT, HTTP_ERROR,
        IO_ERROR, INVALID_RESPONSE, INCOMPLETE_RESPONSE, UNAVAILABLE }
    public interface Cancellable { void cancel(); }
    public interface Callback {
        void onResult(String accumulated, boolean finished);
        default void onInterrupted(String accumulated) { onResult(accumulated, true); }
        /**
         * 限额文本只是本地边界和语义检查的依据，永远不是完整的补全建议。
         * Limit text is evidence for local boundary/semantic checks, never a complete suggestion.
         */
        default void onTerminal(String accumulated, End end) {
            if (end == End.STOP) onResult(accumulated, true);
            else if (end == End.IDLE_TIMEOUT || end == End.REQUEST_TIMEOUT || end == End.IO_ERROR) onInterrupted("");
            else onResult("", true);
        }
    }
    private static final int MAX_EVENT_CHARS = 262144;
    private static final int MAX_COMPLETION_CHARS = 1048576;
    private static final int MAX_RESPONSE_CHARS = MAX_COMPLETION_CHARS + MAX_EVENT_CHARS;
    private static final class InvalidResponseException extends IOException {
        InvalidResponseException(String message) { super(message); }
    }
    private static final Cancellable NO_REQUEST = new Cancellable() { public void cancel() { } };
    private final ThreadPoolExecutor workers;
    private final ThreadPoolExecutor cleanup;
    private final ScheduledExecutorService deadlines;
    private final Set<Request> requests = Collections.newSetFromMap(new ConcurrentHashMap<Request, Boolean>());
    private volatile boolean closed;

    public InlineCompletionClient() {
        ThreadFactory factory = new ThreadFactory() {
            public Thread newThread(Runnable task) {
                Thread thread = new Thread(task, "jide-inline-completion");
                thread.setDaemon(true);
                return thread;
            }
        };
        workers = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(1), factory, new ThreadPoolExecutor.AbortPolicy());
        workers.allowCoreThreadTimeOut(true);
        // disconnect() 可能同步排空一个响应，或等待平台 socket 锁。
        // 它绝不能在编辑器回调中运行，也不能占用唯一的 deadline 线程。
        // disconnect() may synchronously drain a response or wait on a platform socket lock.
        // It must never run in an editor callback or occupy the only deadline thread.
        cleanup = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(2), factory, new ThreadPoolExecutor.AbortPolicy());
        cleanup.allowCoreThreadTimeOut(true);
        ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1, factory);
        watchdog.setRemoveOnCancelPolicy(true);
        watchdog.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        deadlines = watchdog;
    }

    public Cancellable request(InlineCompletionConfig config, String prefix, String suffix, Callback callback) {
        if (config == null || callback == null) throw new IllegalArgumentException("request arguments");
        if (closed || !config.canRequest()) {
            terminal(callback, "", End.UNAVAILABLE);
            return NO_REQUEST;
        }
        final Request request = new Request(config, prefix == null ? "" : prefix,
                suffix == null ? "" : suffix, callback);
        requests.add(request);
        try {
            request.scheduleDeadline();
            request.future = workers.submit(request);
            if (request.done) request.stopIo();
        } catch (RuntimeException rejected) {
            request.fail();
        }
        return request;
    }

    /**
     * 可注入的连接边界，用于可复现的主机端测试; 生产环境始终使用 HTTPS。
     * Injectable connection boundary for deterministic host tests; production always uses HTTPS.
     */
    protected HttpURLConnection openConnection(URL url) throws IOException {
        return (HttpURLConnection) url.openConnection();
    }

    @Override public void close() {
        closed = true;
        for (Request request : new ArrayList<Request>(requests)) request.cancel();
        workers.shutdownNow();
        deadlines.shutdownNow();
        // 不等待平台 IO，也不丢弃已排队的 socket 清理任务。
        // Do not wait for platform IO or discard already queued socket cleanup.
        cleanup.shutdown();
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        try { connection.disconnect(); }
        catch (RuntimeException ignored) { /* 该请求已与编辑器状态隔离。 / The request is already fenced from editor state. */ }
    }

    private static void deliver(Callback callback, String text, boolean finished) {
        try { callback.onResult(text, finished); }
        catch (RuntimeException ignored) { /* 编辑器正在关闭，不能留驻一个网络工作线程。 / An editor closing must not retain a network worker. */ }
    }

    private static void terminal(Callback callback, String text, End end) {
        try { callback.onTerminal(text, end); }
        catch (RuntimeException ignored) { /* 已关闭的编辑器不能留驻一个网络工作线程。 / A closed editor must not retain a network worker. */ }
    }

    private final class Request implements Runnable, Cancellable {
        final InlineCompletionConfig config;
        final String prefix, suffix;
        final Callback callback;
        final long startedNanos = System.nanoTime();
        volatile long deadlineNanos;
        volatile HttpURLConnection connection;
        volatile Future<?> future;
        volatile ScheduledFuture<?> timer;
        volatile boolean done;
        boolean disconnectQueued;
        boolean skipLineFeed;
        boolean stopped;
        End responseEnd = End.INCOMPLETE_RESPONSE;
        final StringBuilder accumulated = new StringBuilder();
        final Object emission = new Object();
        final Runnable deadlineCheck = new Runnable() {
            public void run() { finish(false, true, true); }
        };

        Request(InlineCompletionConfig config, String prefix, String suffix, Callback callback) {
            this.config = config; this.prefix = prefix; this.suffix = suffix; this.callback = callback;
            deadlineNanos = startedNanos + TimeUnit.MILLISECONDS.toNanos(config.timeoutMs);
        }

        private synchronized void scheduleDeadline() {
            if (done) return;
            ScheduledFuture<?> previous = timer;
            timer = deadlines.schedule(deadlineCheck, Math.max(1L, deadlineNanos - System.nanoTime()),
                    TimeUnit.NANOSECONDS);
            if (previous != null) previous.cancel(false);
        }

        private void updateReadTimeout() {
            HttpURLConnection current = connection;
            if (current != null && !done) current.setReadTimeout(readTimeoutMillis());
        }

        private int readTimeoutMillis() {
            // 有些平台在 socket 连接时就固化该值，之后对该 socket 调用 setter 不再生效。
            // 所以从一开始就保留完整的空闲区间; 精确的首个字符等待由独立的 watchdog 保证。
            // Some platforms capture this value when the socket is connected and do not
            // apply later setters to that socket. Keep the full idle interval available
            // from the start; the independent watchdog enforces the exact first-text wait.
            return config.stream ? config.timeoutMs : remainingMillis();
        }

        public void run() {
            try {
                if (expired()) { interrupt(); return; }
                HttpURLConnection current = openConnection(new URL(config.endpoint));
                connection = current;
                if (done) return;
                current.setInstanceFollowRedirects(false);
                current.setRequestMethod("POST");
                current.setConnectTimeout(remainingMillis());
                current.setReadTimeout(readTimeoutMillis());
                current.setDoOutput(true);
                current.setRequestProperty("Authorization", "Bearer " + config.apiKey);
                current.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                current.setRequestProperty("Accept", config.stream ? "text/event-stream" : "application/json");
                Map<String, Object> body = new LinkedHashMap<String, Object>();
                body.put("model", config.model); body.put("prompt", prefix); body.put("suffix", suffix);
                body.put("stream", Boolean.valueOf(config.stream));
                body.put("temperature", Double.valueOf(0.0));
                int tokenBudget = config.effectiveMaxTokens();
                if (tokenBudget > 0) body.put("max_tokens", Integer.valueOf(tokenBudget));
                byte[] bytes = MiniJson.write(body).getBytes(StandardCharsets.UTF_8);
                current.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = current.getOutputStream()) { output.write(bytes); }
                if (expired()) { interrupt(); return; }
                int status = current.getResponseCode();
                if (status < 200 || status >= 300) { fail(End.HTTP_ERROR); return; }
                updateReadTimeout();
                try (InputStream stream = current.getInputStream();
                        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String type = current.getContentType();
                    if (type != null && type.toLowerCase(java.util.Locale.ROOT).contains("text/event-stream")) {
                        // 以响应类型为准，包括忽略所请求模式的服务。只有显式选择的流模式
                        // 才能输出部分建议。
                        // Respect the response type, including services that ignore the requested
                        // mode. Only an explicitly selected stream may emit partial suggestions.
                        readEvents(reader);
                    } else {
                        readResponse(reader);
                    }
                }
            } catch (InvalidResponseException ignored) { fail(); }
            catch (IOException ignored) { if (expired()) interrupt(); else fail(End.IO_ERROR); }
            catch (RuntimeException ignored) { fail(); }
            finally {
                HttpURLConnection current = connection;
                connection = null;
                if (current != null) disconnectQuietly(current);
            }
        }

        private void readResponse(BufferedReader reader) throws IOException {
            StringBuilder json = new StringBuilder();
            char[] buffer = new char[4096];
            int count;
            while (!done && (count = reader.read(buffer)) != -1) {
                if (expired()) { interrupt(); return; }
                if (json.length() + count > MAX_RESPONSE_CHARS) { fail(); return; }
                json.append(buffer, 0, count);
            }
            if (!done) {
                if (appendEvent(json.toString()) && stopped) succeed(); else fail(End.INVALID_RESPONSE);
            }
        }

        private void readEvents(BufferedReader reader) throws IOException {
            StringBuilder event = new StringBuilder();
            String line;
            while (!done && (line = readBoundedLine(reader)) != null) {
                if (expired()) { interrupt(); return; }
                if (line.isEmpty()) {
                    if (event.length() > 0) {
                        String data = event.toString(); event.setLength(0);
                        if ("[DONE]".equals(data.trim())) {
                            // [DONE] 只结束传输层。最终的内容事件仍须给出受支持的终止原因，
                            // 与 JSON 响应一样。
                            // [DONE] only ends the transport. The final content event must
                            // still establish a supported terminal reason, as in a JSON response.
                            if (stopped) succeed(); else fail(End.INCOMPLETE_RESPONSE);
                            return;
                        }
                        if (!appendEvent(data)) { fail(); return; }
                        if (stopped) { succeed(); return; }
                    }
                } else if (line.startsWith("data:")) {
                    String data = line.substring(5);
                    if (data.startsWith(" ")) data = data.substring(1);
                    if (event.length() > 0) event.append('\n');
                    event.append(data);
                    if (event.length() > MAX_EVENT_CHARS) { fail(); return; }
                }
                // 故意忽略 SSE 注释与 id/event/retry 字段。
                // SSE comments, id/event/retry fields are intentionally ignored.
            }
            if (done) return;
            if (event.length() > 0) {
                if ("[DONE]".equals(event.toString().trim())) {
                    if (stopped) succeed(); else fail(End.INCOMPLETE_RESPONSE);
                    return;
                }
                if (!appendEvent(event.toString())) { fail(); return; }
            }
            if (stopped) succeed(); else fail(End.INCOMPLETE_RESPONSE);
        }

        private String readBoundedLine(BufferedReader reader) throws IOException {
            StringBuilder result = new StringBuilder();
            int character;
            while ((character = reader.read()) != -1) {
                if (done || expired()) return null;
                if (skipLineFeed) {
                    skipLineFeed = false;
                    if (character == '\n') continue;
                }
                if (character == '\n') break;
                if (character == '\r') {
                    // CR 立即结束一行; 消费可选的 LF 不得延迟派发。
                    // CR completes a line now; consuming an optional LF must not delay dispatch.
                    skipLineFeed = true;
                    break;
                }
                result.append((char) character);
                if (result.length() > MAX_EVENT_CHARS) throw new InvalidResponseException("Oversized SSE event");
            }
            return character == -1 && result.length() == 0 ? null : result.toString();
        }

        private boolean appendEvent(String data) {
            if (expired()) { interrupt(); return true; }
            Map<String, Object> object = MiniJson.parseObject(data);
            if (object == null || object.containsKey("error")) return false;
            Object choicesObject = object.get("choices");
            if (!(choicesObject instanceof List)) return false;
            List<?> choices = (List<?>) choicesObject;
            // 可选的流式用量事件，不含候选。
            // Optional stream usage event, without a candidate.
            if (choices.isEmpty()) return true;
            if (!(choices.get(0) instanceof Map)) return false;
            @SuppressWarnings("unchecked") Map<String, Object> choice = (Map<String, Object>) choices.get(0);
            Object text = choice.get("text");
            if (text != null && !(text instanceof String)) return false;
            Object reason = choice.get("finish_reason");
            // 只有显式的 token 上限才可以作为带校验的语句前缀。
            // EOF、过滤器与未知状态都不会把候选交给编辑器。
            // Only an explicit token limit may be considered for a checked statement prefix.
            // EOF, filters and unknown states carry no candidate to the editor.
            if (reason != null && !"stop".equals(reason) && !"length".equals(reason)) return false;
            String chunk = text == null ? "" : (String) text;
            final String partial;
            synchronized (this) {
                if (done || expired()) return true;
                if (accumulated.length() + chunk.length() > MAX_COMPLETION_CHARS) return false;
                accumulated.append(chunk);
                stopped = reason != null;
                responseEnd = "length".equals(reason) ? End.TOKEN_LIMIT : End.STOP;
                if (config.stream && !chunk.isEmpty()) {
                    // 只有真正生成的文本才刷新所选流的空闲预算。
                    // 已排队的旧 watchdog 会在同一把锁下重新检查该 deadline。
                    // Only actual generated text renews a selected stream's idle budget.
                    // A queued old watchdog rechecks this deadline under the same lock.
                    deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.timeoutMs);
                    scheduleDeadline();
                }
                partial = config.stream && !stopped && !chunk.isEmpty() ? accumulated.toString() : null;
            }
            // 有些 socket 实现只在下一次读取时应用超时更新。
            // 所以要在该次读取之前、请求锁之外设置，取消才能保持及时。
            // Some socket implementations apply timeout updates only at their next read.
            // Set it before that read, outside the request lock so cancellation stays prompt.
            if (config.stream && !chunk.isEmpty()) updateReadTimeout();
            if (partial != null) {
                // 与终止投递串行化，但调用编辑器代码时绝不持有请求状态锁:
                // 回调期间 cancel() 必须保持及时。
                // Serialize with terminal delivery, but never hold the request state lock
                // while calling editor code: cancel() must remain prompt during a callback.
                synchronized (emission) {
                    if (!done) deliver(callback, partial, false);
                }
            }
            return true;
        }

        private int remainingMillis() {
            long remaining = deadlineNanos - System.nanoTime();
            return (int) Math.max(1L, Math.min((long) config.timeoutMs,
                    TimeUnit.NANOSECONDS.toMillis(remaining) + 1L));
        }
        private boolean expired() {
            return done || System.nanoTime() - deadlineNanos >= 0L;
        }
        private void succeed() { finish(false, false); }
        private void fail() { fail(End.INVALID_RESPONSE); }
        private void fail(End reason) { finish(true, false, false, reason); }
        /**
         * 中断的响应不能变成看似完整的预览。
         * An interrupted response must not become an apparently complete preview.
         */
        private void interrupt() { finish(false, true); }
        private void finish(boolean failed, boolean interrupted) {
            finish(failed, interrupted, false);
        }
        private void finish(boolean failed, boolean interrupted, boolean deadlineOnly) {
            finish(failed, interrupted, deadlineOnly, null);
        }
        private void finish(boolean failed, boolean interrupted, boolean deadlineOnly, End failure) {
            final String result;
            final End end;
            synchronized (this) {
                if (done) return;
                if (deadlineOnly && !expired()) return;
                if (!failed && expired()) interrupted = true;
                done = true;
                ScheduledFuture<?> timeout = timer;
                if (timeout != null) timeout.cancel(false);
                requests.remove(this);
                result = failed || interrupted ? "" : accumulated.toString();
                end = interrupted ? (config.stream ? End.IDLE_TIMEOUT : End.REQUEST_TIMEOUT)
                        : failed ? failure : config.filterContent && result.trim().isEmpty()
                        && responseEnd == End.STOP ? End.EMPTY : responseEnd;
            }
            synchronized (emission) {
                terminal(callback, result, end);
            }
            stopIo();
        }
        public void cancel() {
            synchronized (this) {
                if (done) return;
                done = true;
                ScheduledFuture<?> timeout = timer;
                if (timeout != null) timeout.cancel(false);
                requests.remove(this);
            }
            stopIo();
        }
        void stopIo() {
            Future<?> task = future;
            if (task != null) task.cancel(true);
            workers.purge();
            final HttpURLConnection current;
            synchronized (this) {
                current = connection;
                if (current == null || disconnectQueued) return;
                disconnectQueued = true;
            }
            try {
                cleanup.execute(new Runnable() {
                    public void run() { disconnectQuietly(current); }
                });
            } catch (RuntimeException saturatedOrClosed) {
                // 这里绝不使用 CallerRuns: 调用方可能是 UI/watchdog 线程。
                // 网络工作线程的 finally 块始终关闭自己的连接。
                // Never use CallerRuns here: the caller may be the UI/watchdog thread.
                // The network worker's finally block always closes its own connection.
            }
        }
    }
}
