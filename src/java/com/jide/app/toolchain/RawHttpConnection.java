package com.jide.app.toolchain;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;

public final class RawHttpConnection extends HttpURLConnection {
    public interface BodySource {
        long contentLength();
        void writeTo(OutputStream output) throws IOException;
    }
    public static final class ProxyConnectException extends ProtocolException {
        public final int status;
        public final String challenge;
        public ProxyConnectException(int status, String challenge) {
            super("HTTP proxy CONNECT failed: " + status);
            this.status = status; this.challenge = challenge;
        }
    }
    private static final int MAX_HEADERS = 65536;
    private static final ScheduledThreadPoolExecutor CONNECT_TIMER = new ScheduledThreadPoolExecutor(1, runnable -> {
        Thread thread = new Thread(runnable, "JIDE-http-connect-timeout"); thread.setDaemon(true); return thread;
    });
    static { CONNECT_TIMER.setRemoveOnCancelPolicy(true); }
    private final Proxy proxy;
    private final InetAddress localAddress;
    private final SSLContext context;
    private final SSLParameters parameters;
    private final Map<String, List<String>> requestHeaders = new LinkedHashMap<String, List<String>>();
    private final ByteArrayOutputStream requestBody = new ByteArrayOutputStream();
    private BodySource bodySource;
    private String proxyAuthorization;
    private Map<String, List<String>> earlyResponseHeaders;
    private volatile Socket socket;
    private volatile boolean disconnected;
    private InputStream wire;
    private InputStream responseBody;
    private Map<String, List<String>> responseHeaders;
    private String statusLine;
    private volatile boolean responseStarted;
    private volatile boolean connectExpired;
    private SSLSession session;
    private int headerBytes;

    public RawHttpConnection(URL url, Proxy proxy, InetAddress localAddress,
            SSLContext context, SSLParameters parameters) {
        super(url);
        if (!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol()))
            throw new IllegalArgumentException("Unsupported HTTP protocol: " + url.getProtocol());
        if (url.getHost().isEmpty()) throw new IllegalArgumentException("HTTP URL has no host");
        this.proxy = proxy == null ? Proxy.NO_PROXY : proxy;
        this.localAddress = localAddress;
        this.context = context;
        this.parameters = parameters;
    }

    public synchronized void setBodySource(BodySource source) {
        beforeConnect();
        if (source == null) throw new NullPointerException("body source");
        if (requestBody.size() != 0) throw new IllegalStateException("Request body was already buffered");
        bodySource = source;
        setDoOutput(true);
    }

    /**
     * 显式设置的隧道凭据；不会传送到加密后的源站。
     * Explicit tunnel credentials; never transmitted to the encrypted origin.
     */
    public synchronized void setProxyAuthorization(String value) {
        beforeConnect();
        if (value != null) validateHeader("Proxy-Authorization", value);
        proxyAuthorization = value;
    }

    @Override public synchronized void setRequestMethod(String method) throws ProtocolException {
        if (connected) throw new ProtocolException("Connection already established");
        if (!token(method)) throw new ProtocolException("Invalid HTTP method");
        this.method = method;
    }
    @Override public synchronized void setRequestProperty(String name, String value) {
        beforeConnect(); validateHeader(name, value);
        String key = key(requestHeaders, name);
        requestHeaders.put(key == null ? name : key, new ArrayList<String>(Collections.singletonList(value)));
    }
    @Override public synchronized void addRequestProperty(String name, String value) {
        beforeConnect(); validateHeader(name, value);
        String key = key(requestHeaders, name);
        if (key == null) { key = name; requestHeaders.put(key, new ArrayList<String>()); }
        requestHeaders.get(key).add(value);
    }
    @Override public synchronized String getRequestProperty(String name) {
        beforeConnect(); String key = key(requestHeaders, name);
        List<String> values = key == null ? null : requestHeaders.get(key);
        return values == null || values.isEmpty() ? null : values.get(values.size() - 1);
    }
    @Override public synchronized Map<String, List<String>> getRequestProperties() {
        beforeConnect(); return immutable(requestHeaders);
    }
    private void beforeConnect() {
        if (connected) throw new IllegalStateException("Connection already established");
    }
    private static boolean token(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!(ch >= '0' && ch <= '9' || ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z'
                    || "!#$%&'*+-.^_`|~".indexOf(ch) >= 0)) return false;
        }
        return true;
    }
    private static void validateHeader(String name, String value) {
        if (!token(name)) throw new IllegalArgumentException("Invalid HTTP header name");
        if (value == null) throw new NullPointerException("header value");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == 0 || ch == 127 || ch > 255 || ch < 32 && ch != '\t')
                throw new IllegalArgumentException("Invalid HTTP header value");
        }
    }
    private static String key(Map<String, List<String>> map, String name) {
        for (String candidate : map.keySet()) if (candidate != null && candidate.equalsIgnoreCase(name)) return candidate;
        return null;
    }
    private static String first(Map<String, List<String>> map, String name) {
        String key = key(map, name);
        List<String> values = key == null ? null : map.get(key);
        return values == null || values.isEmpty() ? null : values.get(values.size() - 1);
    }
    private static Map<String, List<String>> immutable(Map<String, List<String>> input) {
        Map<String, List<String>> result = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, List<String>> entry : input.entrySet())
            result.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<String>(entry.getValue())));
        return Collections.unmodifiableMap(result);
    }
    private int port() { return url.getPort() >= 0 ? url.getPort() : "https".equalsIgnoreCase(url.getProtocol()) ? 443 : 80; }
    private String host() {
        String host = url.getHost();
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }
    private String authority() {
        String host = host();
        return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port();
    }
    private boolean secure() { return "https".equalsIgnoreCase(url.getProtocol()); }

    @Override public synchronized void connect() throws IOException {
        if (disconnected) throw new IOException("HTTP connection cancelled");
        if (connected) return;
        Socket active = proxy.type() == Proxy.Type.SOCKS ? new Socket(proxy) : new Socket();
        socket = active;
        ScheduledFuture<?> timer = getConnectTimeout() > 0 ? CONNECT_TIMER.schedule(() -> {
            connectExpired = true; disconnect();
        }, getConnectTimeout(), TimeUnit.MILLISECONDS) : null;
        try {
            if (localAddress != null) active.bind(new InetSocketAddress(localAddress, 0));
            InetSocketAddress remote;
            if (proxy.type() == Proxy.Type.HTTP) {
                if (!(proxy.address() instanceof InetSocketAddress)) throw new IOException("Invalid HTTP proxy address");
                remote = (InetSocketAddress) proxy.address();
                if (remote.isUnresolved()) remote = new InetSocketAddress(remote.getHostString(), remote.getPort());
            } else remote = proxy.type() == Proxy.Type.SOCKS
                    ? InetSocketAddress.createUnresolved(host(), port()) : new InetSocketAddress(host(), port());
            active.connect(remote, getConnectTimeout());
            active.setSoTimeout(getReadTimeout());
            if (secure()) {
                if (proxy.type() == Proxy.Type.HTTP) tunnel(active);
                SSLContext tls = context;
                if (tls == null) {
                    try { tls = SSLContext.getDefault(); }
                    catch (java.security.NoSuchAlgorithmException error) { throw new IOException(error); }
                }
                SSLSocket wrapped = (SSLSocket) tls.getSocketFactory().createSocket(active, host(), port(), true);
                // 先发布：disconnect 必须能打断阻塞中的握手以及 connect/read。
                // Publish first: disconnect must interrupt a blocked handshake as well as connect/read.
                socket = wrapped;
                SSLParameters selected = parameters == null ? wrapped.getSSLParameters() : copy(parameters);
                // HttpClient 会独立于自定义 trust manager 校验对端主机。
                // HttpClient verifies the peer host independently of a custom trust manager.
                selected.setEndpointIdentificationAlgorithm("HTTPS");
                wrapped.setSSLParameters(selected);
                wrapped.setSoTimeout(getReadTimeout());
                wrapped.startHandshake();
                session = wrapped.getSession();
                active = wrapped;
            }
            if (disconnected) throw new IOException("HTTP connection cancelled");
            wire = new BufferedInputStream(active.getInputStream());
            connected = true;
        } catch (IOException error) {
            disconnect();
            if (connectExpired) {
                SocketTimeoutException timeout = new SocketTimeoutException("HTTP connection timed out");
                timeout.initCause(error); throw timeout;
            }
            throw error;
        } catch (RuntimeException error) { disconnect(); throw error; }
        finally { if (timer != null) timer.cancel(false); }
    }
    private static SSLParameters copy(SSLParameters source) {
        SSLParameters result = new SSLParameters();
        if (source.getCipherSuites() != null) result.setCipherSuites(source.getCipherSuites());
        if (source.getProtocols() != null) result.setProtocols(source.getProtocols());
        result.setNeedClientAuth(source.getNeedClientAuth());
        if (!source.getNeedClientAuth()) result.setWantClientAuth(source.getWantClientAuth());
        result.setAlgorithmConstraints(source.getAlgorithmConstraints());
        result.setEndpointIdentificationAlgorithm(source.getEndpointIdentificationAlgorithm());
        if (source.getServerNames() != null) result.setServerNames(source.getServerNames());
        if (source.getSNIMatchers() != null) result.setSNIMatchers(source.getSNIMatchers());
        result.setUseCipherSuitesOrder(source.getUseCipherSuitesOrder());
        return result;
    }
    private void tunnel(Socket active) throws IOException {
        String target = authority();
        OutputStream output = active.getOutputStream();
        StringBuilder connect = new StringBuilder("CONNECT ").append(target).append(" HTTP/1.1\r\nHost: ")
                .append(target).append("\r\n");
        String authorization = proxyAuthorization == null ? first(requestHeaders, "Proxy-Authorization") : proxyAuthorization;
        if (authorization != null) connect.append("Proxy-Authorization: ").append(authorization).append("\r\n");
        output.write(connect.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1)); output.flush();
        // 不做预读：隧道响应之后同一个 socket 立刻转为 TLS。
        // No read-ahead: the same socket immediately becomes TLS after the tunnel response.
        InputStream input = active.getInputStream(); headerBytes = 0;
        String status = line(input); int code = parseStatus(status);
        Map<String, List<String>> headers = readHeaders(input);
        if (code != 200) {
            String challengeKey = key(headers, "Proxy-Authenticate");
            List<String> challenges = challengeKey == null ? null : headers.get(challengeKey);
            String challenge = challenges == null ? null : String.join(", ", challenges);
            throw new ProxyConnectException(code, challenge);
        }
    }
    @Override public void disconnect() {
        disconnected = true;
        Socket active = socket;
        if (active != null) try { active.close(); } catch (IOException ignored) { }
    }
    @Override public boolean usingProxy() { return proxy.type() != Proxy.Type.DIRECT; }
    @Override public void setReadTimeout(int timeout) {
        super.setReadTimeout(timeout);
        Socket active = socket;
        if (active != null && !active.isClosed()) {
            try { active.setSoTimeout(timeout); }
            catch (java.net.SocketException error) { throw new IllegalStateException(error); }
        }
    }
    public SSLSession getSSLSession() { return session; }

    @Override public synchronized OutputStream getOutputStream() throws IOException {
        if (!getDoOutput()) throw new ProtocolException("Output is disabled");
        if (bodySource != null) throw new ProtocolException("A streaming body source already owns the request body");
        if (responseStarted) throw new ProtocolException("Request already sent");
        connect();
        return new OutputStream() {
            private boolean closed;
            private void ready() throws IOException {
                if (closed || disconnected || responseStarted) throw new IOException("Request body is closed");
            }
            @Override public void write(int value) throws IOException {
                synchronized (RawHttpConnection.this) { ready(); requestBody.write(value); }
            }
            @Override public void write(byte[] value, int offset, int count) throws IOException {
                synchronized (RawHttpConnection.this) { ready(); requestBody.write(value, offset, count); }
            }
            @Override public void close() { closed = true; }
        };
    }
    @Override public synchronized int getResponseCode() throws IOException { response(); return responseCode; }
    @Override public synchronized String getResponseMessage() throws IOException { response(); return responseMessage; }
    @Override public synchronized InputStream getInputStream() throws IOException {
        response();
        if (responseCode >= 400) throw new java.io.FileNotFoundException("HTTP " + responseCode + " " + url);
        return responseBody;
    }
    @Override public synchronized InputStream getErrorStream() {
        try { response(); return responseCode >= 400 ? responseBody : null; }
        catch (IOException error) { return null; }
    }
    @Override public synchronized Map<String, List<String>> getHeaderFields() {
        try { response(); return responseHeaders; }
        catch (IOException error) { return Collections.emptyMap(); }
    }
    @Override public synchronized String getHeaderField(String name) {
        try { response(); return name == null ? statusLine : first(responseHeaders, name); }
        catch (IOException error) { return null; }
    }
    @Override public synchronized String getHeaderField(int index) {
        try {
            response(); int i = 0;
            for (List<String> values : responseHeaders.values()) for (String value : values) {
                if (i++ == index) return value;
            }
        } catch (IOException ignored) { }
        return null;
    }
    @Override public synchronized String getHeaderFieldKey(int index) {
        try {
            response(); int i = 0;
            for (Map.Entry<String, List<String>> entry : responseHeaders.entrySet())
                for (String value : entry.getValue()) if (i++ == index) return entry.getKey();
        } catch (IOException ignored) { }
        return null;
    }

    private void response() throws IOException {
        if (responseHeaders != null) return;
        if (responseStarted) throw new IOException("Previous HTTP exchange failed");
        connect(); responseStarted = true;
        try {
            sendRequest();
            Map<String, List<String>> headers = earlyResponseHeaders;
            if (headers == null) {
                int interim = 0;
                do {
                    headers = readResponseHeaders();
                    if (++interim > 32) throw new ProtocolException("Too many interim HTTP responses");
                } while (responseCode >= 100 && responseCode < 200 && responseCode != 101);
            }
            headers.put(null, Collections.singletonList(statusLine));
            // 与 HttpURLConnection 一致，第 0 个 header 是状态行。
            // Header #0 is the status line, as in HttpURLConnection.
            Map<String, List<String>> ordered = new LinkedHashMap<String, List<String>>();
            ordered.put(null, headers.remove(null)); ordered.putAll(headers);
            responseHeaders = immutable(ordered);
            InputStream body;
            if (method.equals("HEAD") || responseCode == 204 || responseCode == 304 || responseCode < 200) {
                body = new ByteArrayInputStream(new byte[0]);
            } else {
                String transfer = first(headers, "Transfer-Encoding");
                if (transfer != null) {
                    String[] encodings = transfer.toLowerCase(Locale.ROOT).split(",");
                    if (!encodings[encodings.length - 1].trim().equals("chunked"))
                        throw new ProtocolException("Unsupported response Transfer-Encoding: " + transfer);
                    if (encodings.length != 1) throw new ProtocolException("Unsupported response transfer coding");
                    body = new Chunked(wire);
                } else {
                    long length = contentLength(headers);
                    body = length < 0 ? wire : new Limited(wire, length);
                }
            }
            responseBody = new FilterInputStream(body) {
                @Override public void close() throws IOException { disconnect(); }
            };
        } catch (IOException error) { responseHeaders = null; disconnect(); throw error; }
        catch (RuntimeException error) { responseHeaders = null; disconnect(); throw error; }
    }
    private Map<String, List<String>> readResponseHeaders() throws IOException {
        headerBytes = 0; statusLine = line(wire); responseCode = parseStatus(statusLine);
        int separator = statusLine.indexOf(' ', statusLine.indexOf(' ') + 1);
        responseMessage = separator < 0 ? "" : statusLine.substring(separator + 1);
        return readHeaders(wire);
    }
    private void sendRequest() throws IOException {
        byte[] body = bodySource == null ? requestBody.toByteArray() : null;
        long bodyLength = bodySource == null ? body.length : bodySource.contentLength();
        if (bodyLength < -1) throw new ProtocolException("Invalid publisher content length");
        Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>(requestHeaders);
        String target;
        try {
            java.net.URI ascii = new java.net.URI(url.toURI().toASCIIString());
            String path = ascii.getRawPath();
            target = (path == null || path.isEmpty() ? "/" : path)
                    + (ascii.getRawQuery() == null ? "" : "?" + ascii.getRawQuery());
            if (proxy.type() == Proxy.Type.HTTP && !secure()) {
                target = url.getProtocol() + "://" + authority() + target;
            }
        } catch (java.net.URISyntaxException error) { throw new IOException(error); }
        if (first(headers, "Host") == null) {
            String host = host().indexOf(':') >= 0 ? "[" + host() + "]" : host();
            headers.put("Host", Collections.singletonList(host + (url.getPort() < 0 ? "" : ":" + port())));
        }
        if (first(headers, "Connection") == null) headers.put("Connection", Collections.singletonList("close"));
        String transfer = first(headers, "Transfer-Encoding");
        if (transfer == null && (chunkLength > 0 || bodyLength < 0)) {
            transfer = "chunked";
            headers.put("Transfer-Encoding", Collections.singletonList(transfer));
        }
        long fixed = fixedContentLengthLong >= 0 ? fixedContentLengthLong : fixedContentLength;
        if (fixed >= 0 && bodyLength != fixed) throw new ProtocolException("Fixed request length does not match body");
        boolean chunked = transfer != null && transfer.equalsIgnoreCase("chunked");
        if (transfer != null && !chunked) throw new ProtocolException("Unsupported request Transfer-Encoding");
        long declared = contentLength(headers);
        if (declared >= 0 && (declared != bodyLength || chunked))
            throw new ProtocolException("Request Content-Length does not match body");
        if (!chunked && declared < 0 && (getDoOutput() || bodyLength > 0))
            headers.put("Content-Length", Collections.singletonList(Long.toString(bodyLength)));
        StringBuilder text = new StringBuilder(method).append(' ').append(target).append(" HTTP/1.1\r\n");
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if ((secure() || proxy.type() != Proxy.Type.HTTP) && entry.getKey().equalsIgnoreCase("Proxy-Authorization")) continue;
            for (String value : entry.getValue()) text.append(entry.getKey()).append(": ").append(value).append("\r\n");
        }
        text.append("\r\n");
        OutputStream output = socket.getOutputStream();
        output.write(text.toString().getBytes(StandardCharsets.ISO_8859_1));
        output.flush();
        if (bodyLength != 0 && "100-continue".equalsIgnoreCase(first(headers, "Expect"))) {
            for (int interim = 0;; interim++) {
                if (interim >= 32) throw new ProtocolException("Too many interim HTTP responses");
                Map<String, List<String>> received = readResponseHeaders();
                if (responseCode == 100) break;
                if (responseCode >= 200 || responseCode == 101) {
                    // 最终拒绝（如 401/417）绝不能订阅或上传 publisher。
                    // A final rejection (e.g. 401/417) must never subscribe to/upload the publisher.
                    earlyResponseHeaders = received;
                    return;
                }
            }
        }
        SocketBody stream = new SocketBody(output, chunked, bodyLength);
        if (bodySource != null) bodySource.writeTo(stream);
        else stream.write(body);
        stream.finish();
    }

    /**
     * 只计数字节而不缓冲；close 结束分帧，同时保持这条双工 socket 存活。
     * Counts bytes without buffering; close finishes framing while keeping the duplex socket alive.
     */
    private final class SocketBody extends OutputStream {
        private final OutputStream output;
        private final boolean chunked;
        private final long expected;
        private long sent;
        private boolean closed;
        SocketBody(OutputStream output, boolean chunked, long expected) {
            this.output = output; this.chunked = chunked; this.expected = expected;
        }
        @Override public void write(int value) throws IOException { write(new byte[] {(byte) value}, 0, 1); }
        @Override public void write(byte[] data, int offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > data.length - count) throw new IndexOutOfBoundsException();
            if (closed || disconnected) throw new IOException("Request body is closed");
            if (expected >= 0 && count > expected - sent)
                throw new ProtocolException("Request body exceeds declared content length");
            if (count == 0) return;
            if (chunked) output.write((Integer.toHexString(count) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            output.write(data, offset, count);
            if (chunked) output.write(new byte[] {'\r', '\n'});
            sent += count;
            // 每写一项就 flush：处于背压的 publisher 可能在两次写之间等待对端。
            // Flush each item: a backpressured publisher may wait for the peer between writes.
            output.flush();
        }
        @Override public void flush() throws IOException { output.flush(); }
        @Override public void close() throws IOException { finish(); }
        void finish() throws IOException {
            if (closed) return;
            if (expected >= 0 && sent != expected)
                throw new ProtocolException("Request body is shorter than declared content length");
            if (chunked) output.write("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            output.flush(); closed = true;
        }
    }
    private static int parseStatus(String line) throws ProtocolException {
        if (!(line.startsWith("HTTP/1.1 ") || line.startsWith("HTTP/1.0 ")) || line.length() < 12)
            throw new ProtocolException("Invalid HTTP status line");
        try {
            int code = Integer.parseInt(line.substring(9, 12));
            if (code < 100 || code > 999 || line.length() > 12 && line.charAt(12) != ' ')
                throw new NumberFormatException();
            return code;
        } catch (NumberFormatException error) { throw new ProtocolException("Invalid HTTP status code"); }
    }
    private String line(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int previous = -1;
        for (;;) {
            int value = input.read();
            if (value < 0) throw new EOFException("Premature EOF in HTTP headers");
            if (++headerBytes > MAX_HEADERS) throw new ProtocolException("HTTP headers exceed " + MAX_HEADERS + " bytes");
            if (value == '\n') {
                if (previous != '\r') throw new ProtocolException("HTTP line does not end with CRLF");
                byte[] result = bytes.toByteArray();
                return new String(result, 0, result.length - 1, StandardCharsets.ISO_8859_1);
            }
            bytes.write(value); previous = value;
        }
    }
    private Map<String, List<String>> readHeaders(InputStream input) throws IOException {
        Map<String, List<String>> result = new LinkedHashMap<String, List<String>>();
        for (;;) {
            String line = line(input);
            if (line.isEmpty()) return result;
            int separator = line.indexOf(':');
            if (separator < 1 || !token(line.substring(0, separator))) throw new ProtocolException("Invalid HTTP response header");
            String name = line.substring(0, separator), value = line.substring(separator + 1).trim();
            try { validateHeader(name, value); }
            catch (IllegalArgumentException error) { throw new ProtocolException("Invalid HTTP response header value"); }
            String key = key(result, name);
            if (key == null) { key = name; result.put(key, new ArrayList<String>()); }
            result.get(key).add(value);
        }
    }
    private static long contentLength(Map<String, List<String>> headers) throws ProtocolException {
        String key = key(headers, "Content-Length");
        if (key == null) return -1;
        long length = -1;
        for (String value : headers.get(key)) {
            for (String item : value.split(",", -1)) {
                try {
                    String number = item.trim();
                    if (!number.matches("[0-9]+")) throw new NumberFormatException();
                    long candidate = Long.parseLong(number);
                    if (length >= 0 && candidate != length) throw new NumberFormatException();
                    length = candidate;
                } catch (NumberFormatException error) { throw new ProtocolException("Invalid Content-Length"); }
            }
        }
        return length;
    }
    private static final class Limited extends InputStream {
        private final InputStream input;
        private long remaining;
        Limited(InputStream input, long length) { this.input = input; this.remaining = length; }
        @Override public int read() throws IOException {
            if (remaining == 0) return -1;
            int value = input.read();
            if (value < 0) throw new EOFException("Premature EOF in HTTP body");
            remaining--; return value;
        }
        @Override public int read(byte[] data, int offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > data.length - count) throw new IndexOutOfBoundsException();
            if (count == 0) return 0;
            if (remaining == 0) return -1;
            int n = input.read(data, offset, (int) Math.min(remaining, count));
            if (n < 0) throw new EOFException("Premature EOF in HTTP body");
            remaining -= n; return n;
        }
    }
    private final class Chunked extends InputStream {
        private final InputStream input;
        private long remaining;
        private boolean complete, separator;
        Chunked(InputStream input) { this.input = input; }
        private boolean next() throws IOException {
            if (complete) return false;
            if (remaining > 0) return true;
            headerBytes = 0;
            if (separator && !line(input).isEmpty()) throw new ProtocolException("Invalid chunk separator");
            String size = line(input); int extension = size.indexOf(';');
            String number = (extension < 0 ? size : size.substring(0, extension)).trim();
            if (!number.matches("[0-9a-fA-F]+")) throw new ProtocolException("Invalid chunk size");
            try { remaining = Long.parseLong(number, 16); }
            catch (NumberFormatException error) { throw new ProtocolException("Invalid chunk size"); }
            separator = true;
            if (remaining == 0) { readHeaders(input); complete = true; return false; }
            return true;
        }
        @Override public int read() throws IOException {
            if (!next()) return -1;
            int value = input.read();
            if (value < 0) throw new EOFException("Premature EOF in chunked body");
            remaining--; return value;
        }
        @Override public int read(byte[] data, int offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > data.length - count) throw new IndexOutOfBoundsException();
            if (count == 0) return 0;
            if (!next()) return -1;
            int n = input.read(data, offset, (int) Math.min(remaining, count));
            if (n < 0) throw new EOFException("Premature EOF in chunked body");
            remaining -= n; return n;
        }
    }
}
