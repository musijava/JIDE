package java.net.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;

/** HTTP/1.1 upgrade and RFC 6455 framing over Socket/SSLSocket; no JVM internal APIs. */
final class WebSocketImpl implements WebSocket {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_HEADER = 65536;
    private static final ScheduledThreadPoolExecutor TIMER = timer();
    private final Socket socket;
    private final InputStream input;
    private final OutputStream output;
    private final Listener listener;
    private final String protocol;
    private final Object demandLock = new Object();
    private final Object writeLock = new Object();
    private long demand;
    private volatile boolean inputClosed;
    private volatile boolean outputClosed;
    private volatile boolean aborted;
    private volatile boolean errorDelivered;
    private int outgoingType;
    private char outgoingHighSurrogate;
    private int incomingType;
    private CharsetDecoder textDecoder;
    private byte[] undecoded = new byte[0];
    private final Executor sender;
    private CompletableFuture<Void> sends = CompletableFuture.completedFuture(null);
    private final CompletableFuture<Void> stopped = new CompletableFuture<Void>();
    private final AtomicBoolean dataPending = new AtomicBoolean();
    private final AtomicBoolean controlPending = new AtomicBoolean();

    static Builder newBuilder(HttpClient client) { return new BuilderImpl(client); }
    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "jide-websocket-timeout"); thread.setDaemon(true); return thread;
        });
        executor.setRemoveOnCancelPolicy(true); return executor;
    }
    private WebSocketImpl(Socket socket, Listener listener, String protocol, Executor sender) throws IOException {
        this.socket = socket; this.input = socket.getInputStream(); this.output = socket.getOutputStream();
        this.listener = listener; this.protocol = protocol; this.sender = sender;
    }
    private static Executor ioExecutor(final String name) {
        return task -> { Thread thread = new Thread(task, name); thread.setDaemon(true); thread.start(); };
    }
    private static final class BuilderImpl implements Builder {
        private final HttpClient client;
        private final Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        private final List<String> protocols = new ArrayList<String>();
        private Duration timeout;
        private int authenticationRetries;
        BuilderImpl(HttpClient client) { this.client = Objects.requireNonNull(client); }
        @Override public Builder header(String name, String value) {
            Objects.requireNonNull(name); Objects.requireNonNull(value);
            List<String> values = headers.get(name);
            if (values == null) { values = new ArrayList<String>(); headers.put(name, values); }
            values.add(value); return this;
        }
        @Override public Builder connectTimeout(Duration value) {
            Objects.requireNonNull(value, "timeout");
            timeout = value; return this;
        }
        @Override public Builder subprotocols(String preferred, String... rest) {
            Objects.requireNonNull(preferred); Objects.requireNonNull(rest);
            List<String> values = new ArrayList<String>(); values.add(preferred); Collections.addAll(values, rest);
            for (String value : values) Objects.requireNonNull(value);
            protocols.clear(); protocols.addAll(values); return this;
        }
        @Override public CompletableFuture<WebSocket> buildAsync(URI uri, Listener listener) {
            Objects.requireNonNull(uri, "uri"); Objects.requireNonNull(listener, "listener");
            try {
                String scheme = uri.getScheme();
                if (scheme == null || !(scheme.equalsIgnoreCase("ws") || scheme.equalsIgnoreCase("wss"))
                        || uri.getHost() == null || uri.getFragment() != null || uri.getUserInfo() != null) {
                    throw new IllegalArgumentException("invalid WebSocket URI: " + uri);
                }
                if (timeout != null && (timeout.isZero() || timeout.isNegative())) throw new IllegalArgumentException("non-positive timeout");
                Set<String> distinct = new HashSet<String>();
                for (String value : protocols) if (!token(value) || !distinct.add(value))
                    throw new IllegalArgumentException("invalid or duplicate subprotocol: " + value);
                for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                    String lower = header.getKey().toLowerCase(Locale.US);
                    if (Arrays.asList("connection", "upgrade", "host", "content-length", "sec-websocket-key",
                            "sec-websocket-version", "sec-websocket-protocol", "sec-websocket-extensions").contains(lower)) {
                        throw new IllegalArgumentException("reserved WebSocket header: " + header.getKey());
                    }
                    for (String value : header.getValue()) validateHeader(header.getKey(), value);
                }
            } catch (IllegalArgumentException invalid) {
                return failed(invalid);
            }
            final Map<String, List<String>> copiedHeaders = new LinkedHashMap<String, List<String>>();
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) copiedHeaders.put(entry.getKey(), new ArrayList<String>(entry.getValue()));
            final List<String> copiedProtocols = new ArrayList<String>(protocols);
            final Duration selectedTimeout = timeout != null ? timeout : client.connectTimeout().orElse(null);
            final Executor executor = client.executor().orElse(ioExecutor("jide-websocket-connect"));
            final CompletableFuture<WebSocket> result = new CompletableFuture<WebSocket>();
            final AtomicReference<Socket> connecting = new AtomicReference<Socket>();
            final ScheduledFuture<?> deadline = selectedTimeout == null ? null : TIMER.schedule(() -> {
                if (result.completeExceptionally(new HttpTimeoutException("WebSocket opening handshake timed out"))) {
                    Socket pending = connecting.get(); if (pending != null) try { pending.close(); } catch (IOException ignored) { }
                }
            }, timeoutMillis(selectedTimeout), TimeUnit.MILLISECONDS);
            result.whenComplete((value, failure) -> {
                if (deadline != null) deadline.cancel(false);
                if (result.isCancelled()) {
                    Socket pending = connecting.get(); if (pending != null) try { pending.close(); } catch (IOException ignored) { }
                }
            });
            try { executor.execute(() -> {
                Socket opened = null;
                try {
                    if (result.isDone()) return;
                    boolean secure = "wss".equalsIgnoreCase(uri.getScheme());
                    int port = uri.getPort() == -1 ? (secure ? 443 : 80) : uri.getPort();
                    int milliseconds = timeoutMillis(selectedTimeout);
                    Proxy proxy = Proxy.NO_PROXY;
                    java.net.ProxySelector selector = client.proxy().orElse(java.net.ProxySelector.getDefault());
                    if (selector != null) {
                        List<Proxy> selected = selector.select(httpUri(uri));
                        if (selected != null && !selected.isEmpty()) proxy = Objects.requireNonNull(selected.get(0));
                    }
                    opened = proxy.type() == Proxy.Type.SOCKS ? new Socket(proxy) : new Socket();
                    connecting.set(opened);
                    if (result.isDone()) { opened.close(); return; }
                    InetSocketAddress destination = new InetSocketAddress(uri.getHost(), port);
                    if (proxy.type() == Proxy.Type.HTTP) {
                        if (!(proxy.address() instanceof InetSocketAddress)) throw new IOException("invalid proxy address");
                        String proxyAuthorization = null;
                        for (int attempt = 0; ; attempt++) {
                            opened.connect(proxy.address(), milliseconds); opened.setSoTimeout(milliseconds);
                            String authority = authority(uri.getHost(), port);
                            opened.getOutputStream().write(("CONNECT " + authority + " HTTP/1.1\r\nHost: " + authority + "\r\n"
                                    + (proxyAuthorization == null ? "" : "Proxy-Authorization: " + proxyAuthorization + "\r\n") + "\r\n")
                                    .getBytes(StandardCharsets.ISO_8859_1));
                            opened.getOutputStream().flush();
                            Handshake tunnel = readHandshake(opened.getInputStream());
                            if (tunnel.status == 200) break;
                            if (tunnel.status == 407 && attempt < 2 && client.authenticator().isPresent()) {
                                InetSocketAddress address = (InetSocketAddress) proxy.address();
                                URI proxyUri = URI.create("http://" + authority(address.getHostString(), address.getPort()) + "/");
                                proxyAuthorization = HttpAuth.header(client.authenticator().get(), httpUri(uri), proxyUri, 407,
                                        String.join(", ", tunnel.values("Proxy-Authenticate")), "CONNECT");
                                if (proxyAuthorization != null) {
                                    opened.close(); opened = new Socket(); connecting.set(opened);
                                    if (result.isDone()) { opened.close(); return; }
                                    continue;
                                }
                            }
                            throw new IOException("proxy CONNECT failed: " + tunnel.status);
                        }
                    } else opened.connect(destination, milliseconds);
                    opened.setSoTimeout(milliseconds);
                    if (secure) {
                        SSLSocket tls = (SSLSocket) client.sslContext().getSocketFactory().createSocket(opened, uri.getHost(), port, true);
                        SSLParameters parameters = client.sslParameters();
                        parameters.setEndpointIdentificationAlgorithm("HTTPS");
                        tls.setSSLParameters(parameters); opened = tls; connecting.set(tls); tls.startHandshake();
                    }
                    byte[] randomKey = new byte[16]; RANDOM.nextBytes(randomKey);
                    String key = Base64.getEncoder().encodeToString(randomKey);
                    String path = uri.getRawPath(); if (path == null || path.isEmpty()) path = "/";
                    if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
                    String host = authority(uri.getHost(), port);
                    StringBuilder request = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: ")
                            .append(host).append("\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: ")
                            .append(key).append("\r\n");
                    if (!copiedProtocols.isEmpty()) request.append("Sec-WebSocket-Protocol: ").append(String.join(", ", copiedProtocols)).append("\r\n");
                    if (client.cookieHandler().isPresent()) {
                        Map<String, List<String>> cookies = client.cookieHandler().get().get(httpUri(uri), Collections.unmodifiableMap(copiedHeaders));
                        if (cookies != null) for (Map.Entry<String, List<String>> cookie : cookies.entrySet()) {
                            if (cookie.getKey() != null && cookie.getValue() != null) for (String value : cookie.getValue()) {
                                validateHeader(cookie.getKey(), value); request.append(cookie.getKey()).append(": ").append(value).append("\r\n");
                            }
                        }
                    }
                    for (Map.Entry<String, List<String>> header : copiedHeaders.entrySet()) for (String value : header.getValue())
                        request.append(header.getKey()).append(": ").append(value).append("\r\n");
                    request.append("\r\n");
                    opened.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
                    opened.getOutputStream().flush();
                    Handshake response = readHandshake(opened.getInputStream());
                    if (client.cookieHandler().isPresent()) client.cookieHandler().get().put(httpUri(uri), response.headers);
                    if (response.status == 401 && authenticationRetries < 2 && client.authenticator().isPresent()) {
                        String authorization = HttpAuth.header(client.authenticator().get(), httpUri(uri), 401,
                                String.join(", ", response.values("WWW-Authenticate")), "GET");
                        if (authorization != null) {
                            opened.close();
                            BuilderImpl retry = new BuilderImpl(client); retry.timeout = selectedTimeout;
                            retry.authenticationRetries = authenticationRetries + 1;
                            retry.protocols.addAll(copiedProtocols); retry.headers.putAll(copiedHeaders);
                            for (String name : new ArrayList<String>(retry.headers.keySet())) {
                                if (name.equalsIgnoreCase("Authorization")) retry.headers.remove(name);
                            }
                            retry.headers.put("Authorization", Collections.singletonList(authorization));
                            CompletableFuture<WebSocket> next = retry.buildAsync(uri, listener);
                            result.whenComplete((value, failure) -> { if (failure != null) next.cancel(true); });
                            next.whenComplete((value, failure) -> {
                                if (failure != null) result.completeExceptionally(unwrap(failure));
                                else if (!result.complete(value)) value.abort();
                            });
                            return;
                        }
                    }
                    String expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
                    String chosen = response.first("Sec-WebSocket-Protocol");
                    if (response.status != 101 || !containsToken(response.first("Upgrade"), "websocket")
                            || !containsToken(response.first("Connection"), "upgrade")
                            || response.values("Sec-WebSocket-Accept").size() != 1
                            || !expected.equals(response.first("Sec-WebSocket-Accept"))
                            || response.first("Sec-WebSocket-Extensions") != null
                            || response.values("Sec-WebSocket-Protocol").size() > 1
                            || (chosen != null && !copiedProtocols.contains(chosen))) {
                        throw new WebSocketHandshakeException(new HandshakeResponse(uri, response));
                    }
                    opened.setSoTimeout(0);
                    WebSocketImpl socket = new WebSocketImpl(opened, listener, chosen == null ? "" : chosen,
                            client.executor().orElse(ioExecutor("jide-websocket-send")));
                    final Socket connected = opened;
                    result.whenComplete((value, failure) -> { if (result.isCancelled()) socket.abort(); });
                    if (!result.complete(socket)) { connected.close(); return; }
                    Thread reader = new Thread(() -> socket.readLoop(), "jide-websocket-read");
                    reader.setDaemon(true); reader.start();
                } catch (Throwable error) {
                    if (opened != null) try { opened.close(); } catch (IOException ignored) { }
                    result.completeExceptionally(error);
                }
            }); } catch (RuntimeException rejected) { result.completeExceptionally(rejected); }
            return result;
        }
    }
    private static int timeoutMillis(Duration duration) {
        if (duration == null) return 0;
        try { return (int) Math.max(1, Math.min(Integer.MAX_VALUE, duration.toMillis())); }
        catch (ArithmeticException overflow) { return Integer.MAX_VALUE; }
    }
    private static String authority(String host, int port) {
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        return host + ":" + port;
    }
    private static URI httpUri(URI uri) {
        return URI.create(("wss".equalsIgnoreCase(uri.getScheme()) ? "https" : "http") + uri.toString().substring(uri.toString().indexOf(':')));
    }
    private static boolean token(String value) {
        if (value.length() == 0) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0)) return false;
        }
        return true;
    }
    private static void validateHeader(String name, String value) {
        Objects.requireNonNull(name); Objects.requireNonNull(value);
        if (!token(name)) throw new IllegalArgumentException("invalid header name");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(c == '\t' || (c >= 32 && c <= 126) || (c >= 128 && c <= 255))) throw new IllegalArgumentException("invalid header value");
        }
    }
    private static boolean containsToken(String value, String wanted) {
        if (value == null) return false;
        for (String part : value.split(",")) if (wanted.equalsIgnoreCase(part.trim())) return true;
        return false;
    }
    private static final class Handshake {
        final int status;
        final Map<String, List<String>> headers;
        Handshake(int status, Map<String, List<String>> headers) { this.status = status; this.headers = headers; }
        String first(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue().get(0);
            return null;
        }
        List<String> values(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue();
            return Collections.emptyList();
        }
    }
    private static Handshake readHandshake(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int state = 0;
        while (state != 4) {
            int next = input.read(); if (next == -1) throw new EOFException("handshake ended early");
            bytes.write(next); if (bytes.size() > MAX_HEADER) throw new ProtocolException("handshake headers too large");
            if ((state == 0 || state == 2) && next == '\r') state++;
            else if ((state == 1 || state == 3) && next == '\n') state++;
            else state = next == '\r' ? 1 : 0;
        }
        String[] lines = new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n");
        String[] status = lines[0].split(" ", 3);
        if (status.length < 2 || !(status[0].equals("HTTP/1.1") || status[0].equals("HTTP/1.0"))) throw new ProtocolException("invalid handshake status");
        int code; try { code = Integer.parseInt(status[1]); } catch (NumberFormatException error) { throw new ProtocolException("invalid handshake status"); }
        Map<String, List<String>> headers = new java.util.TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':'); if (colon <= 0) throw new ProtocolException("invalid handshake header");
            String name = lines[i].substring(0, colon), value = lines[i].substring(colon + 1).trim();
            validateHeader(name, value);
            List<String> values = headers.get(name); if (values == null) { values = new ArrayList<String>(); headers.put(name, values); }
            values.add(value);
        }
        return new Handshake(code, headers);
    }
    private static final class HandshakeResponse implements HttpResponse<Void> {
        final URI uri;
        final Handshake response;
        HandshakeResponse(URI uri, Handshake response) { this.uri = uri; this.response = response; }
        public int statusCode() { return response.status; }
        public HttpRequest request() { return HttpRequest.newBuilder(httpUri(uri)).build(); }
        public Optional<HttpResponse<Void>> previousResponse() { return Optional.empty(); }
        public HttpHeaders headers() { return HttpHeaders.of(response.headers, (name, value) -> true); }
        public Void body() { return null; }
        public Optional<SSLSession> sslSession() { return Optional.empty(); }
        public URI uri() { return uri; }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }

    @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
        Objects.requireNonNull(data, "data");
        if (!dataPending.compareAndSet(false, true)) return failed(new IllegalStateException("text or binary send pending"));
        final String copied = data.toString();
        CompletableFuture<WebSocket> result = enqueue(() -> {
            if (outgoingType != 0 && outgoingType != 1) throw new IllegalStateException("other message is incomplete");
            String text = outgoingHighSurrogate == 0 ? copied : outgoingHighSurrogate + copied;
            char carry = 0;
            if (!last && !text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) {
                carry = text.charAt(text.length() - 1); text = text.substring(0, text.length() - 1);
            }
            final byte[] bytes;
            try { ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(text)); bytes = new byte[encoded.remaining()]; encoded.get(bytes); }
            catch (CharacterCodingException invalid) { throw new IllegalArgumentException("invalid UTF-16 text", invalid); }
            writeFrame(outgoingType == 0 ? 1 : 0, bytes, last);
            outgoingType = last ? 0 : 1; outgoingHighSurrogate = carry;
            return this;
        });
        result.whenComplete((value, error) -> dataPending.set(false)); return result;
    }
    @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
        Objects.requireNonNull(data, "data");
        if (!dataPending.compareAndSet(false, true)) return failed(new IllegalStateException("text or binary send pending"));
        int position = data.position(); byte[] bytes = new byte[data.remaining()]; data.duplicate().get(bytes);
        CompletableFuture<WebSocket> result = sendData(2, bytes, last).thenApply(value -> { data.position(position + bytes.length); return value; });
        result.whenComplete((value, error) -> dataPending.set(false)); return result;
    }
    private CompletableFuture<WebSocket> sendData(final int type, final byte[] bytes, final boolean last) {
        return enqueue(() -> {
            if (outgoingType != 0 && outgoingType != type) throw new IllegalStateException("other message is incomplete");
            int opcode = outgoingType == 0 ? type : 0;
            writeFrame(opcode, bytes, last);
            outgoingType = last ? 0 : type;
            return this;
        });
    }
    @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer data) { return sendControl(9, data); }
    @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer data) { return sendControl(10, data); }
    private CompletableFuture<WebSocket> sendControl(final int opcode, ByteBuffer data) {
        Objects.requireNonNull(data, "message");
        if (data.remaining() > 125) return failed(new IllegalArgumentException("control payload exceeds 125 bytes"));
        if (!controlPending.compareAndSet(false, true)) return failed(new IllegalStateException("ping or pong send pending"));
        final int position = data.position(); final byte[] bytes = new byte[data.remaining()]; data.duplicate().get(bytes);
        CompletableFuture<WebSocket> result = enqueue(() -> { writeFrame(opcode, bytes, true); data.position(position + bytes.length); return this; });
        result.whenComplete((value, error) -> controlPending.set(false)); return result;
    }
    @Override public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
        Objects.requireNonNull(reason, "reason");
        if (!validClose(statusCode)) return failed(new IllegalArgumentException("invalid close status: " + statusCode));
        final byte[] encoded;
        try {
            ByteBuffer utf8 = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(CharBuffer.wrap(reason));
            encoded = new byte[utf8.remaining()]; utf8.get(encoded);
        } catch (CharacterCodingException invalid) { return failed(new IllegalArgumentException("invalid close reason", invalid)); }
        if (encoded.length > 123) return failed(new IllegalArgumentException("close reason exceeds 123 UTF-8 bytes"));
        final byte[] bytes = new byte[encoded.length + 2]; bytes[0] = (byte) (statusCode >>> 8); bytes[1] = (byte) statusCode;
        System.arraycopy(encoded, 0, bytes, 2, encoded.length);
        return enqueue(() -> { if (!outputClosed) { writeFrame(8, bytes, true); outputClosed = true; } return this; }, true);
    }
    private static boolean validClose(int code) {
        return code >= 1000 && code <= 4999 && code != 1004 && code != 1005 && code != 1006 && code != 1015
                && !(code >= 1016 && code <= 2999);
    }
    private CompletableFuture<WebSocket> enqueue(Supplier<WebSocket> action) { return enqueue(action, false); }
    private synchronized CompletableFuture<WebSocket> enqueue(Supplier<WebSocket> action, boolean closing) {
        if (aborted || (outputClosed && !closing)) return failed(new IOException("WebSocket output is closed"));
        CompletableFuture<WebSocket> result = sends.handle((unused, failure) -> null).thenApplyAsync(unused -> {
            if (aborted || (outputClosed && !closing)) throw new CompletionException(new IOException("WebSocket output is closed"));
            try { return action.get(); } catch (RuntimeException error) { throw error; }
        }, sender);
        sends = result.handle((value, failure) -> null);
        return result;
    }
    private void writeFrame(int opcode, byte[] bytes, boolean fin) {
        synchronized (writeLock) {
            try {
                if (aborted) throw new IOException("WebSocket aborted");
                output.write((fin ? 0x80 : 0) | opcode);
                if (bytes.length <= 125) output.write(0x80 | bytes.length);
                else if (bytes.length <= 65535) { output.write(0x80 | 126); output.write(bytes.length >>> 8); output.write(bytes.length); }
                else { output.write(0x80 | 127); for (int shift = 56; shift >= 0; shift -= 8) output.write((int) (((long) bytes.length) >>> shift)); }
                byte[] mask = new byte[4]; RANDOM.nextBytes(mask); output.write(mask);
                byte[] masked = bytes.clone(); for (int i = 0; i < masked.length; i++) masked[i] ^= mask[i & 3];
                output.write(masked); output.flush();
            } catch (IOException error) { failConnection(error); throw new CompletionException(error); }
        }
    }
    private static <T> CompletableFuture<T> failed(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<T>(); result.completeExceptionally(error); return result;
    }
    @Override public void request(long count) {
        if (count <= 0) throw new IllegalArgumentException("non-positive request");
        synchronized (demandLock) { long sum = demand + count; demand = sum < 0 ? Long.MAX_VALUE : sum; demandLock.notifyAll(); }
    }
    @Override public String getSubprotocol() { return protocol; }
    @Override public boolean isOutputClosed() { return outputClosed; }
    @Override public boolean isInputClosed() { return inputClosed; }
    @Override public void abort() {
        aborted = true; inputClosed = true; outputClosed = true;
        stopped.complete(null);
        synchronized (demandLock) { demandLock.notifyAll(); }
        try { socket.close(); } catch (IOException ignored) { }
    }
    private boolean awaitDemand() throws InterruptedException {
        synchronized (demandLock) {
            while (demand == 0 && !aborted && !errorDelivered) demandLock.wait();
            if (aborted || errorDelivered) return false;
            if (demand != Long.MAX_VALUE) demand--;
            return true;
        }
    }
    private void awaitCompletion(CompletionStage<?> completion) throws Exception {
        // Each callback owns independent text/buffer data. Its stage controls data retention,
        // not delivery of the next callback, which may itself complete that stage.
        if (completion != null) completion.whenComplete((value, error) -> { if (error != null && !aborted) failConnection(unwrap(error)); });
    }
    private void readLoop() {
        try {
            listener.onOpen(this);
            while (!aborted && !inputClosed) {
                int first = input.read(); if (first == -1) throw new EOFException("WebSocket peer closed without close frame");
                int second = readByte();
                boolean fin = (first & 0x80) != 0;
                int opcode = first & 15;
                if ((first & 0x70) != 0 || (second & 0x80) != 0) throw new ProtocolException("invalid reserved bits or masked server frame");
                long length = second & 127;
                if (length == 126) { length = ((long) readByte() << 8) | readByte(); if (length < 126) throw new ProtocolException("nonminimal frame length"); }
                else if (length == 127) {
                    length = 0; for (int i = 0; i < 8; i++) { int next = readByte(); if (i == 0 && (next & 0x80) != 0) throw new ProtocolException("negative frame length"); length = (length << 8) | next; }
                    if (length < 65536) throw new ProtocolException("nonminimal frame length");
                }
                if (opcode >= 8 && (!fin || length > 125)) throw new ProtocolException("invalid control frame");
                byte[] payload = opcode >= 8 ? readBytes((int) length) : null;
                if (opcode == 8) {
                    if (payload.length == 1) throw new ProtocolException("invalid close payload");
                    int code = payload.length == 0 ? 1005 : ((payload[0] & 255) << 8) | (payload[1] & 255);
                    if (payload.length != 0 && !validClose(code)) throw new ProtocolException("invalid peer close status");
                    String reason = payload.length <= 2 ? "" : StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(payload, 2, payload.length - 2)).toString();
                    inputClosed = true;
                    if (!outputClosed) { writeFrame(8, payload, true); outputClosed = true; }
                    if (awaitDemand()) awaitCompletion(listener.onClose(this, code, reason));
                    socket.close(); stopped.complete(null); return;
                }
                if (opcode == 9) {
                    if (!outputClosed) writeFrame(10, payload, true);
                    if (awaitDemand()) awaitCompletion(listener.onPing(this, ByteBuffer.wrap(payload).asReadOnlyBuffer()));
                    continue;
                }
                if (opcode == 10) {
                    if (awaitDemand()) awaitCompletion(listener.onPong(this, ByteBuffer.wrap(payload).asReadOnlyBuffer()));
                    continue;
                }
                if (opcode == 1 || opcode == 2) {
                    if (incomingType != 0) throw new ProtocolException("new message before fragmented message ended");
                    incomingType = opcode;
                    if (opcode == 1) { textDecoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT); undecoded = new byte[0]; }
                } else if (opcode != 0 || incomingType == 0) throw new ProtocolException("invalid data opcode");
                long remaining = length;
                do {
                    if (!awaitDemand()) return;
                    int size = (int) Math.min(16384, remaining);
                    byte[] chunk = readBytes(size);
                    remaining -= size;
                    boolean last = fin && remaining == 0;
                    if (incomingType == 1) awaitCompletion(listener.onText(this, decode(chunk, last), last));
                    else awaitCompletion(listener.onBinary(this, ByteBuffer.wrap(chunk).asReadOnlyBuffer(), last));
                } while (remaining != 0);
                if (fin) { incomingType = 0; textDecoder = null; undecoded = new byte[0]; }
            }
        } catch (Throwable error) {
            if (!aborted) failConnection(unwrap(error));
        }
    }
    private void failConnection(Throwable error) {
        synchronized (this) { if (aborted || errorDelivered) return; errorDelivered = true; }
        inputClosed = true; outputClosed = true; stopped.complete(null);
        synchronized (demandLock) { demandLock.notifyAll(); }
        try { socket.close(); } catch (IOException ignored) { }
        try { listener.onError(this, error); } catch (Throwable ignored) { }
    }
    private String decode(byte[] bytes, boolean last) throws CharacterCodingException {
        CharsetDecoder decoder = textDecoder;
        if (decoder == null) decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] joined = new byte[undecoded.length + bytes.length];
        System.arraycopy(undecoded, 0, joined, 0, undecoded.length); System.arraycopy(bytes, 0, joined, undecoded.length, bytes.length);
        ByteBuffer source = ByteBuffer.wrap(joined);
        CharBuffer chars = CharBuffer.allocate(joined.length + 1);
        java.nio.charset.CoderResult result = decoder.decode(source, chars, last);
        if (result.isError()) result.throwException();
        if (last) { result = decoder.flush(chars); if (result.isError()) result.throwException(); }
        undecoded = new byte[source.remaining()]; source.get(undecoded); chars.flip(); return chars.toString();
    }
    private static Throwable unwrap(Throwable error) {
        if ((error instanceof java.util.concurrent.ExecutionException || error instanceof CompletionException) && error.getCause() != null) return error.getCause();
        return error;
    }
    private int readByte() throws IOException { int value = input.read(); if (value == -1) throw new EOFException("truncated frame"); return value; }
    private byte[] readBytes(int length) throws IOException {
        byte[] data = new byte[length]; int offset = 0;
        while (offset < length) { int count = input.read(data, offset, length - offset); if (count == -1) throw new EOFException("truncated frame payload"); offset += count; }
        return data;
    }
}
