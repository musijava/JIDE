package java.net.http;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Android 的 HTTP 响应契约。公开类型及擦除签名与 JDK 保持一致。
 * HTTP/1.1 后端按 Flow 需求异步读取网络；InputStream、Publisher 与 lines
 * 可在消费前取得。缓冲和逐行适配器按需求逐段处理，保留分片编码的字符。
 */
public interface HttpResponse<T> {
    int statusCode();
    HttpRequest request();
    Optional<HttpResponse<T>> previousResponse();
    HttpHeaders headers();
    T body();
    URI uri();
    HttpClient.Version version();
    Optional<javax.net.ssl.SSLSession> sslSession();

    interface BodySubscriber<T> extends Flow.Subscriber<List<ByteBuffer>> {
        CompletionStage<T> getBody();
    }

    interface BodyHandler<T> {
        BodySubscriber<T> apply(ResponseInfo responseInfo);
    }

    interface ResponseInfo {
        int statusCode();
        HttpHeaders headers();
        HttpClient.Version version();
    }

    interface PushPromiseHandler<T> {
        void applyPushPromise(HttpRequest initiatingRequest, HttpRequest pushPromiseRequest,
                Function<BodyHandler<T>, CompletableFuture<HttpResponse<T>>> acceptor);

        static <T> PushPromiseHandler<T> of(
                final Function<HttpRequest, BodyHandler<T>> pushPromiseHandler,
                final ConcurrentMap<HttpRequest, CompletableFuture<HttpResponse<T>>> pushPromisesMap) {
            Objects.requireNonNull(pushPromiseHandler);
            Objects.requireNonNull(pushPromisesMap);
            return new PushPromiseHandler<T>() {
                @Override public void applyPushPromise(HttpRequest initiatingRequest,
                        HttpRequest pushed, Function<BodyHandler<T>, CompletableFuture<HttpResponse<T>>> acceptor) {
                    Objects.requireNonNull(initiatingRequest);
                    Objects.requireNonNull(pushed);
                    Objects.requireNonNull(acceptor);
                    URI origin = initiatingRequest.uri(), destination = pushed.uri();
                    if (!origin.getHost().equalsIgnoreCase(destination.getHost())
                            || !origin.getScheme().equalsIgnoreCase(destination.getScheme())
                            || effectivePort(origin) != effectivePort(destination)) return;
                    BodyHandler<T> handler = Objects.requireNonNull(pushPromiseHandler.apply(pushed));
                    pushPromisesMap.put(pushed, Objects.requireNonNull(acceptor.apply(handler)));
                }
                private int effectivePort(URI uri) {
                    return uri.getPort() == -1 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort();
                }
            };
        }
    }

    class BodyHandlers {
        private BodyHandlers() { }

        public static BodyHandler<Void> fromSubscriber(
                final Flow.Subscriber<? super List<ByteBuffer>> subscriber) {
            Objects.requireNonNull(subscriber);
            return info -> BodySubscribers.fromSubscriber(subscriber);
        }
        public static <S extends Flow.Subscriber<? super List<ByteBuffer>>, T> BodyHandler<T>
                fromSubscriber(final S subscriber, final Function<? super S, ? extends T> finisher) {
            Objects.requireNonNull(subscriber); Objects.requireNonNull(finisher);
            return info -> BodySubscribers.fromSubscriber(subscriber, finisher);
        }
        public static BodyHandler<Void> fromLineSubscriber(final Flow.Subscriber<? super String> subscriber) {
            Objects.requireNonNull(subscriber);
            return info -> BodySubscribers.fromLineSubscriber(subscriber, s -> null, charset(info), null);
        }
        public static <S extends Flow.Subscriber<? super String>, T> BodyHandler<T> fromLineSubscriber(
                final S subscriber, final Function<? super S, ? extends T> finisher, final String lineSeparator) {
            Objects.requireNonNull(subscriber); Objects.requireNonNull(finisher);
            checkSeparator(lineSeparator);
            return info -> BodySubscribers.fromLineSubscriber(subscriber, finisher, charset(info), lineSeparator);
        }
        public static BodyHandler<Void> discarding() { return info -> BodySubscribers.discarding(); }
        public static <U> BodyHandler<U> replacing(final U value) {
            return info -> BodySubscribers.replacing(value);
        }
        public static BodyHandler<String> ofString(final Charset charset) {
            Objects.requireNonNull(charset);
            return info -> BodySubscribers.ofString(charset);
        }
        public static BodyHandler<String> ofString() {
            return info -> BodySubscribers.ofString(charset(info));
        }
        public static BodyHandler<byte[]> ofByteArray() { return info -> BodySubscribers.ofByteArray(); }
        public static BodyHandler<InputStream> ofInputStream() { return info -> BodySubscribers.ofInputStream(); }
        public static BodyHandler<Stream<String>> ofLines() {
            return info -> BodySubscribers.ofLines(charset(info));
        }
        public static BodyHandler<Flow.Publisher<List<ByteBuffer>>> ofPublisher() {
            return info -> BodySubscribers.ofPublisher();
        }
        public static BodyHandler<Void> ofByteArrayConsumer(final Consumer<Optional<byte[]>> consumer) {
            Objects.requireNonNull(consumer);
            return info -> BodySubscribers.ofByteArrayConsumer(consumer);
        }
        public static BodyHandler<Path> ofFile(final Path file, OpenOption... options) {
            Objects.requireNonNull(file);
            final OpenOption[] opts = checkedOptions(options);
            return info -> BodySubscribers.ofFile(file, opts);
        }
        public static BodyHandler<Path> ofFile(final Path file) {
            return ofFile(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        }
        public static BodyHandler<Path> ofFileDownload(final Path directory, OpenOption... options) {
            Objects.requireNonNull(directory);
            final OpenOption[] opts = checkedDownloadOptions(options);
            if (!Files.isDirectory(directory) || !Files.isWritable(directory)) throw new IllegalArgumentException("not a directory: " + directory);
            return info -> {
                String disposition = info.headers().firstValue("Content-Disposition").orElse("");
                if (!disposition.toLowerCase(java.util.Locale.ROOT).startsWith("attachment;"))
                    throw new java.io.UncheckedIOException(new IOException("Content-Disposition must be attachment"));
                Matcher match = Pattern.compile("(?i)(?:^|;)\\s*filename\\s*=\\s*").matcher(disposition);
                if (!match.find()) throw downloadError("Content-Disposition has no filename");
                String name = filename(disposition.substring(match.end()));
                name = name.replace('\\', '/');
                name = name.substring(name.lastIndexOf('/') + 1).trim();
                if (name.isEmpty() || name.equals(".") || name.equals("..") || name.equals("~") || name.equals("|"))
                    throw downloadError("invalid download filename");
                return BodySubscribers.ofFile(directory.resolve(name), opts);
            };
        }
        public static <T> BodyHandler<T> buffering(final BodyHandler<T> downstream, final int bufferSize) {
            Objects.requireNonNull(downstream);
            if (bufferSize <= 0) throw new IllegalArgumentException("bufferSize must be positive");
            return info -> BodySubscribers.buffering(Objects.requireNonNull(downstream.apply(info)), bufferSize);
        }

        private static java.io.UncheckedIOException downloadError(String message) {
            return new java.io.UncheckedIOException(new IOException(message));
        }
        private static String filename(String raw) {
            if (raw.startsWith("\"")) {
                StringBuilder result = new StringBuilder();
                boolean escaped = false;
                for (int i = 1; i < raw.length(); i++) {
                    char c = raw.charAt(i);
                    if (c <= 31 || c == 127) throw downloadError("invalid filename character");
                    if (escaped) { result.append(c); escaped = false; }
                    else if (c == '\\') escaped = true;
                    else if (c == '\"') return result.toString();
                    else result.append(c);
                }
                throw downloadError("unterminated quoted filename");
            }
            int semicolon = raw.indexOf(';');
            String token = (semicolon < 0 ? raw : raw.substring(0, semicolon)).trim();
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c <= 32 || c >= 127 || "()<>@,;:\\\"/[]?={}\t".indexOf(c) >= 0)
                    throw downloadError("invalid filename token");
            }
            return token;
        }
        private static OpenOption[] checkedDownloadOptions(OpenOption[] options) {
            Objects.requireNonNull(options);
            OpenOption[] copy = options.clone();
            for (OpenOption option : copy) {
                Objects.requireNonNull(option);
                if (option == StandardOpenOption.DELETE_ON_CLOSE)
                    throw new IllegalArgumentException("DELETE_ON_CLOSE is not allowed");
            }
            return copy;
        }
        private static Charset charset(ResponseInfo info) {
            Objects.requireNonNull(info);
            String contentType = info.headers().firstValue("Content-Type").orElse("");
            Matcher match = Pattern.compile("(?i)(?:^|;)\\s*charset\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]*))")
                    .matcher(contentType);
            if (match.find()) {
                try { return Charset.forName(match.group(1) == null ? match.group(2) : match.group(1)); }
                catch (IllegalArgumentException ignored) { }
            }
            return StandardCharsets.UTF_8;
        }
        private static void checkSeparator(String separator) {
            if (separator != null && separator.isEmpty()) throw new IllegalArgumentException("empty line separator");
        }
        private static OpenOption[] checkedOptions(OpenOption[] options) {
            Objects.requireNonNull(options);
            OpenOption[] copy = options.clone();
            for (OpenOption option : copy) {
                Objects.requireNonNull(option);
                if (option == StandardOpenOption.READ || option == StandardOpenOption.DELETE_ON_CLOSE)
                    throw new IllegalArgumentException("READ and DELETE_ON_CLOSE are not allowed");
            }
            return copy;
        }
    }

    class BodySubscribers {
        private BodySubscribers() { }

        public static BodySubscriber<Void> fromSubscriber(Flow.Subscriber<? super List<ByteBuffer>> subscriber) {
            return fromSubscriber(subscriber, s -> null);
        }
        public static <S extends Flow.Subscriber<? super List<ByteBuffer>>, T> BodySubscriber<T>
                fromSubscriber(final S subscriber, final Function<? super S, ? extends T> finisher) {
            Objects.requireNonNull(subscriber); Objects.requireNonNull(finisher);
            return new Base<T>() {
                @Override public void onSubscribe(Flow.Subscription subscription) {
                    if (setSubscription(subscription)) {
                        try { subscriber.onSubscribe(subscription); } catch (Throwable error) { fail(error); }
                    }
                }
                @Override public void onNext(List<ByteBuffer> item) {
                    if (!body.isDone()) try { subscriber.onNext(Objects.requireNonNull(item)); }
                    catch (Throwable error) { fail(error); }
                }
                @Override public void onError(Throwable error) {
                    if (!body.isDone()) {
                        try { subscriber.onError(Objects.requireNonNull(error)); }
                        finally { body.completeExceptionally(error); }
                    }
                }
                @Override public void onComplete() {
                    if (!body.isDone()) try { subscriber.onComplete(); body.complete(finisher.apply(subscriber)); }
                    catch (Throwable error) { fail(error); }
                }
            };
        }
        public static BodySubscriber<Void> fromLineSubscriber(Flow.Subscriber<? super String> subscriber) {
            return fromLineSubscriber(subscriber, s -> null, StandardCharsets.UTF_8, null);
        }
        public static <S extends Flow.Subscriber<? super String>, T> BodySubscriber<T> fromLineSubscriber(
                S subscriber, Function<? super S, ? extends T> finisher, Charset charset, String lineSeparator) {
            Objects.requireNonNull(subscriber); Objects.requireNonNull(finisher); Objects.requireNonNull(charset);
            BodyHandlers.checkSeparator(lineSeparator);
            return new LineSubscriber<S, T>(subscriber, finisher, charset, lineSeparator);
        }
        public static BodySubscriber<String> ofString(final Charset charset) {
            Objects.requireNonNull(charset);
            return new Collecting<String>() {
                @Override String finish(byte[] bytes) { return new String(bytes, charset); }
            };
        }
        public static BodySubscriber<byte[]> ofByteArray() {
            return new Collecting<byte[]>() { @Override byte[] finish(byte[] bytes) { return bytes; } };
        }
        public static BodySubscriber<Path> ofFile(final Path file, OpenOption... options) {
            Objects.requireNonNull(file);
            final OpenOption[] opts = BodyHandlers.checkedOptions(options);
            return new Base<Path>() {
                FileChannel output;
                @Override public void onSubscribe(Flow.Subscription subscription) {
                    if (setSubscription(subscription)) {
                        try { output = FileChannel.open(file, opts); subscription.request(Long.MAX_VALUE); }
                        catch (Throwable error) { fail(error); }
                    }
                }
                @Override public void onNext(List<ByteBuffer> item) {
                    if (!body.isDone()) try {
                        for (ByteBuffer original : Objects.requireNonNull(item)) {
                            ByteBuffer buffer = Objects.requireNonNull(original).duplicate();
                            while (buffer.hasRemaining()) output.write(buffer);
                        }
                    } catch (Throwable error) { fail(error); closeOutput(); }
                }
                @Override public void onError(Throwable error) { super.onError(error); closeOutput(); }
                @Override public void onComplete() {
                    if (!body.isDone()) try { output.close(); output = null; body.complete(file); }
                    catch (Throwable error) { fail(error); closeOutput(); }
                }
                void closeOutput() { if (output != null) try { output.close(); } catch (IOException ignored) { } }
            };
        }
        public static BodySubscriber<Path> ofFile(Path file) {
            return ofFile(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        }
        public static BodySubscriber<Void> ofByteArrayConsumer(final Consumer<Optional<byte[]>> consumer) {
            Objects.requireNonNull(consumer);
            return new Base<Void>() {
                @Override public void onNext(List<ByteBuffer> item) {
                    if (!body.isDone()) try {
                        for (ByteBuffer buffer : Objects.requireNonNull(item)) consumer.accept(Optional.of(bytes(buffer)));
                    } catch (Throwable error) { fail(error); }
                }
                @Override public void onComplete() {
                    if (!body.isDone()) try { consumer.accept(Optional.<byte[]>empty()); body.complete(null); }
                    catch (Throwable error) { fail(error); }
                }
            };
        }
        public static BodySubscriber<InputStream> ofInputStream() { return new StreamSubscriber(); }
        public static BodySubscriber<Stream<String>> ofLines(final Charset charset) {
            Objects.requireNonNull(charset);
            return mapping(ofInputStream(), input -> new BufferedReader(new InputStreamReader(input, charset)).lines()
                    .onClose(() -> { try { input.close(); } catch (IOException e) { throw new java.io.UncheckedIOException(e); } }));
        }
        public static BodySubscriber<Flow.Publisher<List<ByteBuffer>>> ofPublisher() { return new PublisherSubscriber(); }
        public static <U> BodySubscriber<U> replacing(final U value) {
            return new Base<U>() {
                @Override public void onNext(List<ByteBuffer> item) { Objects.requireNonNull(item); }
                @Override public void onComplete() { body.complete(value); }
            };
        }
        public static BodySubscriber<Void> discarding() { return replacing(null); }
        public static <T> BodySubscriber<T> buffering(BodySubscriber<T> downstream, int bufferSize) {
            Objects.requireNonNull(downstream);
            if (bufferSize <= 0) throw new IllegalArgumentException("bufferSize must be positive");
            return new BufferingSubscriber<T>(downstream, bufferSize);
        }
        public static <T, U> BodySubscriber<U> mapping(final BodySubscriber<T> upstream,
                final Function<? super T, ? extends U> mapper) {
            Objects.requireNonNull(upstream); Objects.requireNonNull(mapper);
            return new BodySubscriber<U>() {
                final CompletionStage<U> body = upstream.getBody().thenApply(mapper);
                @Override public CompletionStage<U> getBody() { return body; }
                @Override public void onSubscribe(Flow.Subscription s) { upstream.onSubscribe(s); }
                @Override public void onNext(List<ByteBuffer> item) { upstream.onNext(item); }
                @Override public void onError(Throwable e) { upstream.onError(e); }
                @Override public void onComplete() { upstream.onComplete(); }
            };
        }

        /** 用完整响应驱动标准或自定义订阅器，公开工厂不再依赖内部类型识别。 */
        static <T> T consume(BodyHandler<T> handler, ResponseInfo info, byte[] bytes)
                throws IOException, InterruptedException {
            final BodySubscriber<T> subscriber = Objects.requireNonNull(Objects.requireNonNull(handler).apply(info));
            final byte[] content = Objects.requireNonNull(bytes);
            ArraySubscription subscription = new ArraySubscription(subscriber, content);
            try { subscriber.onSubscribe(subscription); subscription.completeEmpty(); }
            catch (Throwable error) {
                subscription.cancel();
                try { subscriber.onError(error); } catch (Throwable ignored) { }
                if (error instanceof IOException) throw (IOException) error;
                throw new IOException("response subscriber failed", error);
            }
            try { return subscriber.getBody().toCompletableFuture().get(); }
            catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof IOException) throw (IOException) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new IOException("response subscriber failed", cause);
            } catch (InterruptedException error) { subscription.cancel(); throw error; }
        }

        /** 驱动真正的网络输入流：提前完成的 body 不阻塞 send，字节按订阅需求异步读取。 */
        static <T> T consumeStream(BodyHandler<T> handler, ResponseInfo info, InputStream input,
                Executor ioExecutor, Consumer<Throwable> finished) throws IOException, InterruptedException {
            Objects.requireNonNull(input); Objects.requireNonNull(ioExecutor); Objects.requireNonNull(finished);
            final BodySubscriber<T> subscriber;
            try { subscriber = Objects.requireNonNull(Objects.requireNonNull(handler).apply(info)); }
            catch (Throwable error) {
                try { input.close(); } catch (Throwable closeError) { error.addSuppressed(closeError); }
                try { finished.accept(error); } catch (Throwable ignored) { }
                if (error instanceof RuntimeException) throw (RuntimeException) error;
                if (error instanceof Error) throw (Error) error;
                throw new IOException("response handler failed", error);
            }
            StreamSubscription subscription = new StreamSubscription(subscriber, input, ioExecutor, finished);
            try {
                subscriber.onSubscribe(subscription);
                return Objects.requireNonNull(subscriber.getBody()).toCompletableFuture().get();
            } catch (ExecutionException error) {
                subscription.cancel();
                Throwable cause = error.getCause();
                if (cause instanceof IOException) throw (IOException) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new IOException("response subscriber failed", cause);
            } catch (InterruptedException error) { subscription.cancel(); throw error; }
            catch (RuntimeException | Error error) { subscription.finish(error, true); throw error; }
        }

        private static final class StreamSubscription implements Flow.Subscription, Runnable {
            final BodySubscriber<?> subscriber;
            final InputStream input;
            final Executor executor;
            final Consumer<Throwable> finished;
            final Object signals = new Object();
            long requested;
            boolean stopped, running, lookAhead;
            byte[] pending;
            StreamSubscription(BodySubscriber<?> subscriber, InputStream input, Executor executor,
                    Consumer<Throwable> finished) {
                this.subscriber = subscriber; this.input = input; this.executor = executor; this.finished = finished;
            }
            @Override public void request(long n) {
                if (n <= 0) { finish(new IllegalArgumentException("non-positive subscription request"), true); return; }
                synchronized (this) {
                    if (stopped) return;
                    long sum = requested + n; requested = sum < 0 ? Long.MAX_VALUE : sum;
                    if (running) return;
                    running = true;
                }
                try { executor.execute(this); }
                catch (Throwable error) { finish(error, true); }
            }
            @Override public void cancel() { finish(new CancellationException("response body cancelled"), false); }
            @Override public void run() {
                for (;;) {
                    byte[] chunk = null;
                    synchronized (this) {
                        if (stopped) { running = false; return; }
                        if (pending != null && requested > 0) {
                            chunk = pending; pending = null; lookAhead = true;
                            if (requested != Long.MAX_VALUE) requested--;
                        } else if (pending != null || requested == 0 && !lookAhead) {
                            running = false; return;
                        }
                    }
                    if (chunk != null) {
                        try {
                            synchronized (signals) {
                                synchronized (this) { if (stopped) return; }
                                subscriber.onNext(item(chunk));
                            }
                        } catch (Throwable error) { finish(error, true); return; }
                    } else {
                        try {
                            byte[] buffer = new byte[8192];
                            int count = input.read(buffer);
                            if (count < 0) { finish(null, true); return; }
                            if (count == 0) continue;
                            if (count != buffer.length) buffer = java.util.Arrays.copyOf(buffer, count);
                            synchronized (this) { if (stopped) return; pending = buffer; lookAhead = false; }
                        } catch (Throwable error) { finish(error, true); return; }
                    }
                }
            }
            void finish(Throwable error, boolean signal) {
                synchronized (this) { if (stopped) return; stopped = true; pending = null; running = false; }
                try { input.close(); } catch (Throwable closeError) {
                    if (error == null) error = closeError; else error.addSuppressed(closeError);
                }
                // 网络已经结束，先释放 transport/active-call；订阅器回调可安全关闭 client。
                try { finished.accept(error); } catch (Throwable ignored) { }
                if (signal) {
                    synchronized (signals) {
                        try { if (error == null) subscriber.onComplete(); else subscriber.onError(error); }
                        catch (Throwable callbackError) {
                            if (error == null) {
                                try { subscriber.onError(callbackError); } catch (Throwable ignored) { }
                            } else error.addSuppressed(callbackError);
                        }
                    }
                }
            }
        }

        private abstract static class Base<T> implements BodySubscriber<T> {
            final CompletableFuture<T> body = new CompletableFuture<T>();
            Flow.Subscription subscription;
            @Override public CompletionStage<T> getBody() { return body; }
            final boolean setSubscription(Flow.Subscription value) {
                Objects.requireNonNull(value);
                if (subscription != null) { value.cancel(); return false; }
                subscription = value;
                return true;
            }
            @Override public void onSubscribe(Flow.Subscription value) {
                if (setSubscription(value)) value.request(Long.MAX_VALUE);
            }
            @Override public void onError(Throwable error) { body.completeExceptionally(Objects.requireNonNull(error)); }
            final void fail(Throwable error) {
                if (subscription != null) subscription.cancel();
                body.completeExceptionally(error);
            }
        }
        private abstract static class Collecting<T> extends Base<T> {
            final ByteArrayOutputStream content = new ByteArrayOutputStream();
            abstract T finish(byte[] bytes);
            @Override public void onNext(List<ByteBuffer> item) {
                if (!body.isDone()) try {
                    for (ByteBuffer buffer : Objects.requireNonNull(item)) {
                        byte[] bytes = bytes(buffer); content.write(bytes, 0, bytes.length);
                    }
                } catch (Throwable error) { fail(error); }
            }
            @Override public void onComplete() {
                if (!body.isDone()) try { body.complete(finish(content.toByteArray())); }
                catch (Throwable error) { fail(error); }
            }
        }
        private static byte[] bytes(ByteBuffer buffer) {
            ByteBuffer copy = Objects.requireNonNull(buffer).duplicate();
            byte[] bytes = new byte[copy.remaining()]; copy.get(bytes); return bytes;
        }
        private static List<ByteBuffer> item(byte[] bytes) {
            return Collections.singletonList(ByteBuffer.wrap(bytes).asReadOnlyBuffer());
        }

        /** 只订阅一次；缓冲字节和信号，但按下游 demand 发出数据。 */
        private static final class FeedPublisher<E> implements Flow.Publisher<E> {
            final ArrayDeque<E> queue = new ArrayDeque<E>();
            Flow.Subscriber<? super E> subscriber;
            Flow.Subscription upstream;
            long requested;
            boolean subscribed, cancelled, finished, draining, signalled, forwardDemand;
            Runnable replenish;
            Throwable error;
            @Override public void subscribe(Flow.Subscriber<? super E> value) {
                Objects.requireNonNull(value);
                synchronized (this) {
                    if (subscribed) {
                        value.onSubscribe(new Flow.Subscription() { public void request(long n) { } public void cancel() { } });
                        value.onError(new IllegalStateException("only one subscriber is allowed")); return;
                    }
                    subscribed = true; subscriber = value;
                }
                value.onSubscribe(new Flow.Subscription() {
                    @Override public void request(long n) {
                        synchronized (FeedPublisher.this) {
                            if (cancelled || signalled) return;
                            if (n <= 0) { error = new IllegalArgumentException("non-positive subscription request"); finished = true; queue.clear(); }
                            else { long sum = requested + n; requested = sum < 0 ? Long.MAX_VALUE : sum; }
                        }
                        Flow.Subscription source;
                        synchronized (FeedPublisher.this) { source = forwardDemand ? upstream : null; }
                        if (source != null) {
                            if (n <= 0) source.cancel(); else source.request(n);
                        }
                        drain();
                    }
                    @Override public void cancel() {
                        Flow.Subscription source;
                        synchronized (FeedPublisher.this) { cancelled = true; queue.clear(); source = upstream; }
                        if (source != null) source.cancel();
                    }
                });
                drain();
            }
            void add(E item) { synchronized (this) { if (!cancelled && !finished) queue.add(item); } drain(); }
            void complete() { synchronized (this) { finished = true; } drain(); }
            void fail(Throwable cause) { synchronized (this) { error = cause; finished = true; queue.clear(); } drain(); }
            boolean needsInput() {
                synchronized (this) { return !cancelled && !finished && requested > 0 && queue.isEmpty(); }
            }
            void drain() {
                synchronized (this) { if (draining || cancelled || subscriber == null || signalled) return; draining = true; }
                for (;;) {
                    E next = null; Throwable failure = null; boolean terminal = false; Runnable refill = null;
                    synchronized (this) {
                        if (cancelled) { draining = false; return; }
                        if (error != null) { failure = error; terminal = true; signalled = true; }
                        else if (requested > 0 && !queue.isEmpty()) { next = queue.remove(); if (requested != Long.MAX_VALUE) requested--; }
                        else if (finished && queue.isEmpty()) { terminal = true; signalled = true; }
                        else {
                            draining = false;
                            if (requested > 0 && !finished) refill = replenish;
                            if (refill == null) return;
                        }
                    }
                    if (refill != null) { refill.run(); return; }
                    try {
                        if (terminal) { if (failure == null) subscriber.onComplete(); else subscriber.onError(failure); }
                        else subscriber.onNext(next);
                    } catch (Throwable failureFromSubscriber) {
                        synchronized (this) { cancelled = true; queue.clear(); draining = false; }
                        if (upstream != null) upstream.cancel(); return;
                    }
                    if (terminal) { synchronized (this) { draining = false; } return; }
                }
            }
        }

        private static final class PublisherSubscriber extends Base<Flow.Publisher<List<ByteBuffer>>> {
            final FeedPublisher<List<ByteBuffer>> publisher = new FeedPublisher<List<ByteBuffer>>();
            @Override public void onSubscribe(Flow.Subscription subscription) {
                if (setSubscription(subscription)) {
                    publisher.upstream = subscription; publisher.forwardDemand = true;
                    body.complete(publisher);
                }
            }
            @Override public void onNext(List<ByteBuffer> buffers) {
                List<ByteBuffer> owned = new ArrayList<ByteBuffer>();
                for (ByteBuffer buffer : Objects.requireNonNull(buffers)) owned.add(ByteBuffer.wrap(bytes(buffer)).asReadOnlyBuffer());
                publisher.add(Collections.unmodifiableList(owned));
            }
            @Override public void onError(Throwable error) { publisher.fail(Objects.requireNonNull(error)); body.completeExceptionally(error); }
            @Override public void onComplete() { publisher.complete(); }
        }

        private static final class BufferingSubscriber<T> implements BodySubscriber<T> {
            final BodySubscriber<T> downstream;
            final FeedPublisher<List<ByteBuffer>> publisher = new FeedPublisher<List<ByteBuffer>>();
            final int size;
            ByteArrayOutputStream pending = new ByteArrayOutputStream();
            Flow.Subscription subscription;
            boolean inputPending;
            BufferingSubscriber(BodySubscriber<T> downstream, int size) {
                this.downstream = downstream; this.size = size;
                publisher.replenish = this::requestInput;
            }
            void requestInput() {
                Flow.Subscription source;
                synchronized (this) {
                    if (subscription == null || inputPending || !publisher.needsInput()) return;
                    inputPending = true; source = subscription;
                }
                source.request(1);
            }
            @Override public CompletionStage<T> getBody() { return downstream.getBody(); }
            @Override public void onSubscribe(Flow.Subscription value) {
                Objects.requireNonNull(value);
                if (subscription != null) { value.cancel(); return; }
                subscription = value; publisher.upstream = value; publisher.subscribe(downstream);
            }
            @Override public void onNext(List<ByteBuffer> buffers) {
                for (ByteBuffer original : Objects.requireNonNull(buffers)) {
                    ByteBuffer buffer = Objects.requireNonNull(original).duplicate();
                    while (buffer.hasRemaining()) {
                        int count = Math.min(buffer.remaining(), size - pending.size());
                        byte[] chunk = new byte[count]; buffer.get(chunk); pending.write(chunk, 0, count);
                        if (pending.size() == size) { publisher.add(item(pending.toByteArray())); pending.reset(); }
                    }
                }
                synchronized (this) { inputPending = false; }
                requestInput();
            }
            @Override public void onError(Throwable error) { pending.reset(); publisher.fail(Objects.requireNonNull(error)); }
            @Override public void onComplete() {
                if (pending.size() > 0) publisher.add(item(pending.toByteArray()));
                pending.reset(); publisher.complete();
            }
        }

        private static final class LineSubscriber<S extends Flow.Subscriber<? super String>, T> extends Base<T> {
            final S downstream;
            final Function<? super S, ? extends T> finisher;
            final java.nio.charset.CharsetDecoder decoder;
            final String separator;
            final StringBuilder line = new StringBuilder();
            final FeedPublisher<String> publisher = new FeedPublisher<String>();
            byte[] remainder = new byte[0];
            boolean inputPending, afterCR;
            LineSubscriber(S downstream, Function<? super S, ? extends T> finisher, Charset charset, String separator) {
                this.downstream = downstream; this.finisher = finisher; this.separator = separator;
                decoder = charset.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE);
                publisher.replenish = this::requestInput;
            }
            void requestInput() {
                Flow.Subscription source;
                synchronized (this) {
                    if (subscription == null || inputPending || !publisher.needsInput()) return;
                    inputPending = true; source = subscription;
                }
                source.request(1);
            }
            @Override public void onSubscribe(Flow.Subscription value) {
                if (!setSubscription(value)) return;
                publisher.upstream = value;
                publisher.subscribe(new Flow.Subscriber<String>() {
                    @Override public void onSubscribe(Flow.Subscription s) {
                        try { downstream.onSubscribe(s); }
                        catch (Throwable error) { s.cancel(); body.completeExceptionally(error); }
                    }
                    @Override public void onNext(String line) {
                        try { downstream.onNext(line); }
                        catch (Throwable error) { fail(error); throw error; }
                    }
                    @Override public void onError(Throwable error) {
                        try { downstream.onError(error); } finally { body.completeExceptionally(error); }
                    }
                    @Override public void onComplete() {
                        try { downstream.onComplete(); body.complete(finisher.apply(downstream)); }
                        catch (Throwable error) { body.completeExceptionally(error); }
                    }
                });
            }
            @Override public void onNext(List<ByteBuffer> buffers) {
                try {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    bytes.write(remainder, 0, remainder.length);
                    for (ByteBuffer buffer : Objects.requireNonNull(buffers)) {
                        byte[] part = bytes(buffer); bytes.write(part, 0, part.length);
                    }
                    decode(ByteBuffer.wrap(bytes.toByteArray()), false);
                } catch (Throwable error) { fail(error); publisher.fail(error); return; }
                synchronized (this) { inputPending = false; }
                requestInput();
            }
            void decode(ByteBuffer bytes, boolean end) throws java.nio.charset.CharacterCodingException {
                java.nio.CharBuffer chars = java.nio.CharBuffer.allocate(1024);
                for (;;) {
                    java.nio.charset.CoderResult result = decoder.decode(bytes, chars, end);
                    chars.flip(); accept(chars); chars.clear();
                    if (result.isError()) result.throwException();
                    if (!result.isOverflow()) break;
                }
                remainder = new byte[bytes.remaining()]; bytes.get(remainder);
                if (end) {
                    for (;;) {
                        java.nio.charset.CoderResult result = decoder.flush(chars);
                        chars.flip(); accept(chars); chars.clear();
                        if (result.isError()) result.throwException();
                        if (!result.isOverflow()) break;
                    }
                }
            }
            void accept(java.nio.CharBuffer chars) {
                while (chars.hasRemaining()) {
                    char c = chars.get();
                    if (separator == null) {
                        if (afterCR) { afterCR = false; if (c == '\n') continue; }
                        if (c == '\r' || c == '\n') {
                            publisher.add(line.toString()); line.setLength(0); afterCR = c == '\r';
                        } else line.append(c);
                    } else {
                        line.append(c);
                        int length = separator.length(), offset = line.length() - length;
                        boolean matches = offset >= 0;
                        for (int i = 0; matches && i < length; i++) matches = line.charAt(offset + i) == separator.charAt(i);
                        if (matches) { publisher.add(line.substring(0, offset)); line.setLength(0); }
                    }
                }
            }
            @Override public void onError(Throwable error) { publisher.fail(Objects.requireNonNull(error)); }
            @Override public void onComplete() {
                try {
                    decode(ByteBuffer.wrap(remainder), true);
                    if (line.length() > 0) publisher.add(line.toString());
                    line.setLength(0); publisher.complete();
                } catch (Throwable error) { publisher.fail(error); }
            }
        }

        private static final class StreamSubscriber extends Base<InputStream> {
            final BodyInputStream stream = new BodyInputStream();
            @Override public void onSubscribe(Flow.Subscription value) {
                if (setSubscription(value)) { stream.subscription = value; value.request(1); body.complete(stream); }
            }
            @Override public void onNext(List<ByteBuffer> buffers) {
                for (ByteBuffer buffer : Objects.requireNonNull(buffers)) stream.add(bytes(buffer));
            }
            @Override public void onError(Throwable error) { stream.finish(Objects.requireNonNull(error)); body.completeExceptionally(error); }
            @Override public void onComplete() { stream.finish(null); }
        }
        private static final class BodyInputStream extends InputStream {
            final ArrayDeque<byte[]> queue = new ArrayDeque<byte[]>();
            byte[] current;
            int offset;
            boolean closed, finished;
            Throwable error;
            Flow.Subscription subscription;
            synchronized void add(byte[] bytes) { if (!closed && bytes.length > 0) { queue.add(bytes); notifyAll(); } }
            synchronized void finish(Throwable error) { this.error = error; finished = true; notifyAll(); }
            @Override public synchronized int read() throws IOException {
                byte[] one = new byte[1]; int count = read(one, 0, 1); return count < 0 ? -1 : one[0] & 255;
            }
            @Override public synchronized int read(byte[] target, int off, int len) throws IOException {
                Objects.requireNonNull(target);
                if (off < 0 || len < 0 || len > target.length - off) throw new IndexOutOfBoundsException();
                if (len == 0) return 0;
                for (;;) {
                    if (closed) throw new IOException("stream is closed");
                    if (current != null && offset < current.length) {
                        int count = Math.min(len, current.length - offset); System.arraycopy(current, offset, target, off, count); offset += count; return count;
                    }
                    if (!queue.isEmpty()) {
                        current = queue.remove(); offset = 0;
                        if (!finished && subscription != null) subscription.request(1);
                        continue;
                    }
                    if (error != null) throw new IOException("response body failed", error);
                    if (finished) return -1;
                    try { wait(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("response read interrupted"); }
                }
            }
            @Override public synchronized int available() {
                int count = current == null ? 0 : current.length - offset;
                for (byte[] bytes : queue) { if (Integer.MAX_VALUE - count < bytes.length) return Integer.MAX_VALUE; count += bytes.length; }
                return count;
            }
            @Override public void close() {
                Flow.Subscription source;
                synchronized (this) { closed = true; queue.clear(); current = null; notifyAll(); source = subscription; }
                if (source != null) source.cancel();
            }
        }

        private static final class ArraySubscription implements Flow.Subscription {
            final BodySubscriber<?> subscriber;
            final byte[] bytes;
            long requested;
            int offset;
            boolean cancelled, draining, completed;
            ArraySubscription(BodySubscriber<?> subscriber, byte[] bytes) { this.subscriber = subscriber; this.bytes = bytes; }
            void completeEmpty() {
                boolean signal;
                synchronized (this) { signal = bytes.length == 0 && !cancelled && !completed; if (signal) completed = true; }
                if (signal) subscriber.onComplete();
            }
            @Override public void request(long n) {
                synchronized (this) {
                    if (cancelled || completed) return;
                    if (n <= 0) { cancelled = true; subscriber.onError(new IllegalArgumentException("non-positive subscription request")); return; }
                    long sum = requested + n; requested = sum < 0 ? Long.MAX_VALUE : sum;
                    if (draining) return;
                    draining = true;
                }
                for (;;) {
                    byte[] chunk = null; boolean complete = false;
                    synchronized (this) {
                        if (cancelled) { draining = false; return; }
                        if (offset == bytes.length) { completed = true; complete = true; }
                        else if (requested > 0) {
                            int count = Math.min(8192, bytes.length - offset);
                            chunk = new byte[count]; System.arraycopy(bytes, offset, chunk, 0, count); offset += count;
                            if (requested != Long.MAX_VALUE) requested--;
                        } else { draining = false; return; }
                    }
                    try { if (complete) subscriber.onComplete(); else subscriber.onNext(item(chunk)); }
                    catch (Throwable error) { cancel(); try { subscriber.onError(error); } catch (Throwable ignored) { } return; }
                    if (complete) { synchronized (this) { draining = false; } return; }
                }
            }
            @Override public synchronized void cancel() { cancelled = true; }
        }
    }
}
