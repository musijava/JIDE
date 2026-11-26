package java.net.http;

import com.jide.app.toolchain.AndroidHttp;
import com.jide.app.toolchain.RawHttpConnection;
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Standard HTTP API backed by public Socket/TLS transport (HTTP/1.1 fallback). */
public abstract class HttpClient implements AutoCloseable {
    public enum Version { HTTP_1_1, HTTP_2 }
    public enum Redirect { NEVER, ALWAYS, NORMAL }
    protected HttpClient() { }
    public static HttpClient newHttpClient() { return newBuilder().build(); }
    public static Builder newBuilder() { return new BuilderImpl(); }
    public abstract Optional<CookieHandler> cookieHandler();
    public abstract Optional<Duration> connectTimeout();
    public abstract Redirect followRedirects();
    public abstract Optional<ProxySelector> proxy();
    public abstract SSLContext sslContext();
    public abstract SSLParameters sslParameters();
    public abstract Optional<Authenticator> authenticator();
    public abstract Version version();
    public abstract Optional<Executor> executor();
    public abstract <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException;
    public abstract <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler);
    public abstract <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
            HttpResponse.PushPromiseHandler<T> pushHandler);
    public WebSocket.Builder newWebSocketBuilder() {
        throw new UnsupportedOperationException("WebSocket transport unavailable for this HttpClient");
    }
    public void shutdown() { }
    public boolean awaitTermination(Duration duration) throws InterruptedException { Objects.requireNonNull(duration); return true; }
    public boolean isTerminated() { return true; }
    public void shutdownNow() { shutdown(); }
    @Override public void close() { shutdown(); }

    public interface Builder {
        ProxySelector NO_PROXY = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { Objects.requireNonNull(uri); return Collections.singletonList(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {
                Objects.requireNonNull(uri); Objects.requireNonNull(address); Objects.requireNonNull(error);
            }
        };
        Builder connectTimeout(Duration duration);
        Builder followRedirects(Redirect policy);
        Builder version(Version version);
        Builder executor(Executor executor);
        Builder cookieHandler(CookieHandler handler);
        Builder sslContext(SSLContext context);
        Builder proxy(ProxySelector selector);
        Builder priority(int priority);
        Builder sslParameters(SSLParameters parameters);
        Builder authenticator(Authenticator authenticator);
        default Builder localAddress(InetAddress address) {
            Objects.requireNonNull(address);
            throw new UnsupportedOperationException("URLConnection does not expose a local socket binding");
        }
        HttpClient build();
    }
    private static final class BuilderImpl implements Builder {
        Duration timeout;
        Redirect redirect = Redirect.NEVER;
        Version version = Version.HTTP_2;
        Executor executor;
        CookieHandler cookies;
        ProxySelector proxy;
        SSLContext ssl;
        SSLParameters parameters;
        Authenticator authenticator;
        InetAddress local;
        @Override public Builder connectTimeout(Duration value) {
            Objects.requireNonNull(value);
            if (value.isZero() || value.isNegative()) throw new IllegalArgumentException("non-positive timeout");
            timeout = value; return this;
        }
        @Override public Builder followRedirects(Redirect value) { redirect = Objects.requireNonNull(value); return this; }
        @Override public Builder version(Version value) { version = Objects.requireNonNull(value); return this; }
        @Override public Builder executor(Executor value) { executor = Objects.requireNonNull(value); return this; }
        @Override public Builder cookieHandler(CookieHandler value) { cookies = Objects.requireNonNull(value); return this; }
        @Override public Builder sslContext(SSLContext value) { ssl = Objects.requireNonNull(value); return this; }
        @Override public Builder proxy(ProxySelector value) { proxy = Objects.requireNonNull(value); return this; }
        @Override public Builder priority(int value) {
            if (value < 1 || value > 256) throw new IllegalArgumentException("priority must be in 1..256");
            return this; // HTTP/2 priorities have no effect on an HTTP/1.1 fallback.
        }
        @Override public Builder sslParameters(SSLParameters value) { parameters = copyParameters(Objects.requireNonNull(value)); return this; }
        @Override public Builder authenticator(Authenticator value) { authenticator = Objects.requireNonNull(value); return this; }
        @Override public Builder localAddress(InetAddress value) { local = Objects.requireNonNull(value); return this; }
        @Override public HttpClient build() { return new ClientImpl(this); }
    }
    static SSLParameters copyParameters(SSLParameters original) {
        SSLParameters copy = new SSLParameters();
        copy.setCipherSuites(original.getCipherSuites()); copy.setProtocols(original.getProtocols());
        if (original.getNeedClientAuth()) copy.setNeedClientAuth(true); else copy.setWantClientAuth(original.getWantClientAuth());
        copy.setAlgorithmConstraints(original.getAlgorithmConstraints());
        copy.setEndpointIdentificationAlgorithm(original.getEndpointIdentificationAlgorithm());
        copy.setServerNames(original.getServerNames()); copy.setSNIMatchers(original.getSNIMatchers());
        copy.setUseCipherSuitesOrder(original.getUseCipherSuitesOrder());
        String[] optional = {"ApplicationProtocols", "EnableRetransmissions", "MaximumPacketSize", "SignatureSchemes", "NamedGroups"};
        for (String property : optional) {
            try {
                java.lang.reflect.Method getter = SSLParameters.class.getMethod("get" + property);
                Object value = getter.invoke(original);
                if (value instanceof String[]) value = ((String[]) value).clone();
                SSLParameters.class.getMethod("set" + property, getter.getReturnType()).invoke(copy, value);
            } catch (NoSuchMethodException absentOnPlatform) { }
            catch (ReflectiveOperationException error) { throw new IllegalArgumentException("Cannot copy SSLParameters " + property, error); }
        }
        return copy;
    }
    private static final ScheduledThreadPoolExecutor TIMER = timer();
    private static final ExecutorService BODY_IO = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "jide-http-body"); thread.setDaemon(true); return thread;
    });
    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "jide-http-timeouts"); thread.setDaemon(true); return thread;
        });
        timer.setRemoveOnCancelPolicy(true); return timer;
    }
    private static final class ClientImpl extends HttpClient {
        final Duration timeout;
        final Redirect redirect;
        final Version version;
        final Executor executor;
        final CookieHandler cookies;
        final ProxySelector configuredProxy, effectiveProxy;
        final SSLContext ssl;
        final SSLParameters parameters;
        final Authenticator authenticator;
        final InetAddress local;
        final Set<Call> calls = new HashSet<Call>();
        boolean stopped;
        ClientImpl(BuilderImpl builder) {
            timeout = builder.timeout; redirect = builder.redirect; version = builder.version;
            executor = builder.executor; cookies = builder.cookies; configuredProxy = builder.proxy;
            effectiveProxy = configuredProxy == null ? ProxySelector.getDefault() : configuredProxy;
            authenticator = builder.authenticator;
            local = builder.local;
            try { ssl = builder.ssl == null ? SSLContext.getDefault() : builder.ssl; }
            catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
            parameters = copyParameters(builder.parameters == null ? ssl.getDefaultSSLParameters() : builder.parameters);
        }
        @Override public Optional<CookieHandler> cookieHandler() { return Optional.ofNullable(cookies); }
        @Override public Optional<Duration> connectTimeout() { return Optional.ofNullable(timeout); }
        @Override public Redirect followRedirects() { return redirect; }
        @Override public Optional<ProxySelector> proxy() { return Optional.ofNullable(configuredProxy); }
        @Override public SSLContext sslContext() { return ssl; }
        @Override public SSLParameters sslParameters() { return copyParameters(parameters); }
        @Override public Optional<Authenticator> authenticator() { return Optional.ofNullable(authenticator); }
        @Override public Version version() { return version; }
        @Override public Optional<Executor> executor() { return Optional.ofNullable(executor); }
        @Override public WebSocket.Builder newWebSocketBuilder() { return WebSocketImpl.newBuilder(this); }
        synchronized Call begin() throws IOException {
            if (stopped) throw new IOException("HttpClient has been shut down");
            Call call = new Call(); call.onCancel = () -> complete(call); calls.add(call); return call;
        }
        synchronized void end(Call call) { calls.remove(call); notifyAll(); }
        void complete(Call call) {
            if (!call.completed.compareAndSet(false, true)) return;
            ScheduledFuture<?> alarm = call.alarm;
            if (alarm != null) alarm.cancel(false);
            AndroidHttp.Transport transport = call.transport;
            if (transport != null) try { transport.close(); } catch (IOException ignored) { }
            call.thread = null; call.connection = null;
            end(call);
        }
        @Override public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                throws IOException, InterruptedException {
            Objects.requireNonNull(request); Objects.requireNonNull(handler);
            if (Thread.interrupted()) throw new InterruptedException();
            Call call = begin();
            call.started = true;
            return exchange(request, handler, call);
        }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            return sendAsync(request, handler, null);
        }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                HttpResponse.PushPromiseHandler<T> pushHandler) {
            Objects.requireNonNull(request); Objects.requireNonNull(handler);
            final Call call;
            try { call = begin(); } catch (IOException error) {
                CompletableFuture<HttpResponse<T>> failed = new CompletableFuture<HttpResponse<T>>();
                failed.completeExceptionally(error); return failed;
            }
            CompletableFuture<HttpResponse<T>> future = new CompletableFuture<HttpResponse<T>>() {
                @Override public boolean cancel(boolean interrupt) {
                    boolean cancelled = super.cancel(interrupt);
                    if (cancelled) {
                        call.cancel();
                        synchronized (ClientImpl.this) { if (!call.started) ClientImpl.this.complete(call); }
                    }
                    return cancelled;
                }
            };
            call.future = future;
            try {
                (executor == null ? ForkJoinPool.commonPool() : executor).execute(() -> {
                    synchronized (ClientImpl.this) { call.started = true; }
                    try { if (!future.isCancelled() && !call.cancelled) future.complete(exchange(request, handler, call)); }
                    catch (Throwable error) { complete(call); future.completeExceptionally(error); }
                    finally { if (call.cancelled) complete(call); }
                });
            } catch (RuntimeException error) { complete(call); future.completeExceptionally(error); }
            // HTTP/1.1 has no server push; accepting the handler does not synthesize push events.
            return future;
        }
        <T> HttpResponse<T> exchange(HttpRequest request, HttpResponse.BodyHandler<T> handler, Call call)
                throws IOException, InterruptedException {
            boolean transferred = false;
            call.thread = Thread.currentThread();
            long nanos = request.timeout().isPresent() ? durationNanos(request.timeout().get()) : 0;
            if (nanos > 0) call.alarm = TIMER.schedule(() -> {
                if (!call.completed.get()) { call.timedOut = true; call.cancel(); }
            }, nanos, TimeUnit.NANOSECONDS);
            try {
                if (call.cancelled) throw new IOException("HTTP exchange cancelled");
                AndroidHttp.Request req = new AndroidHttp.Request();
                req.method = request.method(); req.url = request.uri().toString();
                req.followRedirects = redirect != Redirect.NEVER; req.allowDowngrade = redirect == Redirect.ALWAYS;
                req.connectTimeoutMs = timeout == null ? 0 : durationMillis(timeout);
                req.timeoutMs = nanos == 0 ? 0 : durationMillis(request.timeout().get());
                req.deadlineNanos = nanos == 0 ? 0 : System.nanoTime() + nanos;
                req.cookieHandler = cookies; req.proxySelector = effectiveProxy;
                req.sslContext = ssl; req.sslParameters = parameters; req.authenticator = authenticator; req.control = call;
                if (authenticator != null) req.authentication = (uri,credentialTarget,status,challenge,method) ->
                        HttpAuth.header(authenticator,uri,credentialTarget,status,challenge,method);
                req.localAddress = local;
                for (Map.Entry<String, List<String>> entry : request.headers().map().entrySet())
                    for (String value : entry.getValue()) req.addHeader(entry.getKey(), value);
                if (request.expectContinue()) req.addHeader("Expect", "100-Continue");
                if (request.bodyPublisher().isPresent()) {
                    final HttpRequest.BodyPublisher publisher = request.bodyPublisher().get();
                    req.bodySource = new RawHttpConnection.BodySource() {
                        @Override public long contentLength() { return publisher.contentLength(); }
                        @Override public void writeTo(java.io.OutputStream output) throws IOException {
                            try { publish(publisher, output, call); }
                            catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                                throw new java.io.InterruptedIOException("HTTP body publication interrupted");
                            }
                        }
                    };
                }
                AndroidHttp.Response response;
                try {
                    call.transport = AndroidHttp.open(req);
                    if (call.cancelled || call.completed.get()) {
                        call.transport.close(); throw new IOException("HTTP exchange cancelled");
                    }
                    response = call.transport.response;
                }
                catch (AndroidHttp.ConnectTimeoutException error) { throw new HttpConnectTimeoutException(error.getMessage()); }
                catch (java.net.SocketTimeoutException error) { throw new HttpTimeoutException(error.getMessage()); }
                HttpHeaders headers = new HttpHeaders(response.headers);
                HttpResponse.ResponseInfo info = new HttpResponse.ResponseInfo() {
                    @Override public int statusCode() { return response.status; }
                    @Override public HttpHeaders headers() { return headers; }
                    @Override public Version version() { return Version.HTTP_1_1; }
                };
                T body = HttpResponse.BodySubscribers.consumeStream(handler, info, call.transport.input, BODY_IO,
                        failure -> complete(call));
                transferred = true;
                HttpResponse<T> previous = null;
                for (AndroidHttp.Response redirected : response.previous) {
                    previous = new ShimResponse<T>(redirected.status, new HttpHeaders(redirected.headers),
                            HttpRequest.newBuilder(URI.create(redirected.uri)).method(redirected.method, HttpRequest.BodyPublishers.noBody()).build(),
                            null, redirected.uri, previous, redirected.sslSession);
                }
                return new ShimResponse<T>(response.status, headers, request, body, response.uri, previous, response.sslSession);
            } catch (IOException | InterruptedException error) {
                if (call.timedOut) { Thread.interrupted(); throw new HttpTimeoutException("request timed out: " + request.uri()); }
                if (call.cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException("HTTP exchange interrupted");
                throw error;
            } finally {
                call.thread = null;
                if (!transferred) complete(call);
            }
        }
        @Override public synchronized void shutdown() { stopped = true; notifyAll(); }
        @Override public void shutdownNow() {
            Call[] active;
            synchronized (this) { stopped = true; active = calls.toArray(new Call[0]); notifyAll(); }
            for (Call call : active) {
                call.cancel();
                if (call.future != null) call.future.cancel(true);
                synchronized (this) { if (!call.started) complete(call); }
            }
        }
        @Override public synchronized boolean isTerminated() { return stopped && calls.isEmpty(); }
        @Override public synchronized boolean awaitTermination(Duration duration) throws InterruptedException {
            Objects.requireNonNull(duration);
            if (duration.isNegative() || duration.isZero()) return isTerminated();
            long remaining = durationNanos(duration), before = System.nanoTime();
            while (!isTerminated() && remaining > 0) {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
                long after = System.nanoTime(); remaining -= after - before; before = after;
            }
            return isTerminated();
        }
        @Override public void close() {
            shutdown(); boolean interrupted = false;
            for (;;) {
                try { if (awaitTermination(Duration.ofDays(1))) break; }
                catch (InterruptedException error) { interrupted = true; shutdownNow(); }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
    private static final class Call implements AndroidHttp.Control {
        volatile Thread thread;
        volatile HttpURLConnection connection;
        volatile boolean cancelled, timedOut;
        boolean started;
        CompletableFuture<?> future;
        volatile ScheduledFuture<?> alarm;
        volatile AndroidHttp.Transport transport;
        final java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable onCancel;
        @Override public void attach(HttpURLConnection value) throws IOException {
            connection = value;
            if (cancelled) { value.disconnect(); throw new IOException("HTTP exchange cancelled"); }
        }
        @Override public boolean cancelled() { return cancelled; }
        void cancel() {
            if (completed.get()) return;
            cancelled = true;
            Thread running = thread; if (running != null) running.interrupt();
            HttpURLConnection active = connection; if (active != null) active.disconnect();
            Runnable callback = onCancel;
            if (callback != null) callback.run();
        }
    }
    private static void publish(HttpRequest.BodyPublisher publisher, java.io.OutputStream output, Call call) throws IOException, InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Throwable[] failure = new Throwable[1]; Flow.Subscription[] subscription = new Flow.Subscription[1];
        publisher.subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription value) {
                if (subscription[0] != null) { value.cancel(); return; }
                subscription[0] = value; value.request(1);
            }
            @Override public void onNext(ByteBuffer value) {
                try {
                    ByteBuffer copy = Objects.requireNonNull(value).duplicate();
                    byte[] chunk = new byte[Math.min(8192, copy.remaining())];
                    if (call.cancelled) throw new IOException("HTTP exchange cancelled");
                    while (copy.hasRemaining()) {
                        int length = Math.min(chunk.length, copy.remaining());
                        copy.get(chunk, 0, length); output.write(chunk, 0, length);
                    }
                    subscription[0].request(1);
                } catch (Throwable error) {
                    failure[0] = error; subscription[0].cancel(); done.countDown();
                }
            }
            @Override public void onError(Throwable error) { failure[0] = error; done.countDown(); }
            @Override public void onComplete() { done.countDown(); }
        });
        try { done.await(); }
        catch (InterruptedException error) { if (subscription[0] != null) subscription[0].cancel(); throw error; }
        if (failure[0] != null) throw new IOException("request body publication failed", failure[0]);
        if (call.cancelled) throw new IOException("HTTP exchange cancelled");
    }
    static long durationNanos(Duration duration) {
        try { return duration.toNanos(); } catch (ArithmeticException error) { return Long.MAX_VALUE; }
    }
    static int durationMillis(Duration duration) {
        try { return (int) Math.max(1, Math.min(Integer.MAX_VALUE, duration.toMillis())); }
        catch (ArithmeticException error) { return Integer.MAX_VALUE; }
    }
    static final class ShimResponse<T> implements HttpResponse<T> {
        final int status; final HttpHeaders headers; final HttpRequest request; final T body;
        final URI uri; final HttpResponse<T> previous; final SSLSession session;
        ShimResponse(int status, HttpHeaders headers, HttpRequest request, T body, String uri, HttpResponse<T> previous, SSLSession session) {
            this.status = status; this.headers = headers; this.request = request; this.body = body;
            this.uri = URI.create(uri); this.previous = previous; this.session = session;
        }
        @Override public int statusCode() { return status; }
        @Override public HttpRequest request() { return request; }
        @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.ofNullable(previous); }
        @Override public HttpHeaders headers() { return headers; }
        @Override public T body() { return body; }
        @Override public URI uri() { return uri; }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public Optional<SSLSession> sslSession() { return Optional.ofNullable(session); }
        @Override public String toString() { return "(" + request.method() + " " + uri + ") " + status; }
    }
}
