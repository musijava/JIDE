package com.jide.app.toolchain;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.CookieHandler;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AndroidHttp {

    public interface Control {
        void attach(HttpURLConnection connection) throws IOException;
        boolean cancelled();
    }

    public interface Authentication {
        String authorization(URI target, URI credentialTarget, int status, String challenge, String method) throws IOException;
    }

    public static final class ConnectTimeoutException extends SocketTimeoutException {
        public ConnectTimeoutException(String message) { super(message); }
    }

    public static final class Request {
        public String method = "GET";
        public String url;
        public final Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        public byte[] body;
        public RawHttpConnection.BodySource bodySource;
        /**
         * >0 生效; 连接与读取都用它(JDK 的 HttpRequest.timeout 是整次交换的上限, 这里取同一数值)。
         * Takes effect when > 0; both connect and read use it (JDK HttpRequest.timeout is the
         * limit of the whole exchange, so the same value is used here).
         */
        public int timeoutMs = 0;
        public int connectTimeoutMs;
        public long deadlineNanos;
        public CookieHandler cookieHandler;
        public ProxySelector proxySelector;
        public SSLContext sslContext;
        public SSLParameters sslParameters;
        public Authenticator authenticator;
        public Authentication authentication;
        public InetAddress localAddress;
        public Control control;
        /**
         * 是否跟随重定向(JDK 的 Redirect.NORMAL/ALWAYS 都是跟)。
         * Whether to follow redirects (JDK Redirect.NORMAL and Redirect.ALWAYS both follow).
         */
        public boolean followRedirects = true;
        public boolean allowDowngrade = true;

        public void addHeader(String name, String value) {
            if (name == null) return;
            List<String> vs = headers.get(name);
            if (vs == null) {
                vs = new ArrayList<String>();
                headers.put(name, vs);
            }
            if (value != null) vs.add(value);
        }
    }

    public static final class Response {
        public int status;
        public final Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        public byte[] body = new byte[0];
        public String uri;
        public String method;
        public SSLSession sslSession;
        public final List<Response> previous = new ArrayList<Response>();
    }

    public static final class Transport implements java.io.Closeable {
        public final Response response;
        public final InputStream input;
        private final HttpURLConnection connection;
        private final InputStream underlying;
        private boolean closed;
        Transport(Response response, InputStream input, HttpURLConnection connection, Request request) {
            this.response = response; this.connection = connection;
            this.underlying = input == null ? new java.io.ByteArrayInputStream(new byte[0]) : input;
            this.input = new java.io.FilterInputStream(underlying) {
                void prepare() throws IOException {
                    if (request.control != null && request.control.cancelled()) throw new IOException("HTTP request cancelled");
                    connection.setReadTimeout(remainingTimeout(request, request.timeoutMs));
                }
                @Override public int read() throws IOException { prepare(); return in.read(); }
                @Override public int read(byte[] data, int offset, int length) throws IOException {
                    prepare(); return in.read(data, offset, length);
                }
                @Override public void close() throws IOException { Transport.this.close(); }
            };
        }
        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            try { connection.disconnect(); } finally { underlying.close(); }
        }
    }

    /**
     * 发一次请求; 网络/协议错误原样抛出(调用方按 JDK 的语义处理 IOException)。
     * Sends one request; network and protocol errors propagate unchanged, so callers handle
     * IOException with JDK semantics.
     */
    public static Response send(Request req) throws IOException {
        try (Transport transport = open(req)) {
            transport.response.body = readAll(transport.input, req, transport.connection);
            return transport.response;
        }
    }

    public static Transport open(Request req) throws IOException {
        if (req == null || req.url == null) throw new IOException("请求缺少 URL");
        URL url = new URL(req.url);
        String method = req.method == null ? "GET" : req.method;
        byte[] body = req.body;
        RawHttpConnection.BodySource bodySource = req.bodySource;
        Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>(req.headers);
        List<Response> previous = new ArrayList<Response>();
        int authRetries = 0;
        for (int redirects = 0; ; ) {
            URI uri = URI.create(url.toString());
            Proxy selected = selectProxy(req, uri);
            Transport transport;
            try { transport = exchange(req, url, selected, method, body, bodySource, headers); }
            catch (RawHttpConnection.ProxyConnectException error) {
                String authorization = error.status == 407 && req.authentication != null && authRetries < 3 && error.challenge != null
                        ? req.authentication.authorization(uri, proxyUri(selected, uri), 407, error.challenge, "CONNECT") : null;
                if (authorization == null) throw error;
                authRetries++;
                replaceHeader(headers, "Proxy-Authorization", authorization);
                continue;
            }
            Response response = transport.response;
            String location = first(response.headers, "Location");
            int status = response.status;
            if ((status == 401 || status == 407) && req.authentication != null && authRetries < 3) {
                String challenge = first(response.headers, status == 401 ? "WWW-Authenticate" : "Proxy-Authenticate");
                String authorization;
                try { authorization = challenge == null ? null : req.authentication.authorization(uri,
                        status == 407 ? proxyUri(selected, uri) : uri, status, challenge, method); }
                catch (IOException | RuntimeException error) { transport.close(); throw error; }
                if (authorization != null) {
                    transport.close(); authRetries++;
                    replaceHeader(headers, status == 401 ? "Authorization" : "Proxy-Authorization", authorization);
                    continue;
                }
            }
            boolean redirect = status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
            if (!req.followRedirects || !redirect || location == null) {
                response.previous.addAll(previous);
                return transport;
            }
            if (redirects >= 5) { transport.close(); throw new IOException("Too many HTTP redirects"); }
            URL target;
            try { target = new URL(url, location); }
            catch (IOException error) { transport.close(); throw error; }
            if (!target.getProtocol().equals("http") && !target.getProtocol().equals("https"))
                { transport.close(); throw new IOException("Unsupported redirect protocol: " + target.getProtocol()); }
            if (!req.allowDowngrade && url.getProtocol().equals("https") && target.getProtocol().equals("http")) {
                response.previous.addAll(previous); return transport;
            }
            transport.close();
            redirects++; authRetries = 0;
            previous.add(response);
            if (status == 303 && !method.equals("HEAD") || (status == 301 || status == 302) && method.equals("POST")) {
                method = "GET"; body = null; bodySource = null;
            }
            if (!sameOrigin(url, target)) {
                Map<String, List<String>> safe = new LinkedHashMap<String, List<String>>();
                for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                    if (!entry.getKey().equalsIgnoreCase("Authorization") && !entry.getKey().equalsIgnoreCase("Cookie")
                            && !entry.getKey().equalsIgnoreCase("Proxy-Authorization")) safe.put(entry.getKey(), entry.getValue());
                }
                headers = safe;
            }
            url = target;
        }
    }

    private static void replaceHeader(Map<String, List<String>> headers, String name, String value) {
        headers.keySet().removeIf(key -> name.equalsIgnoreCase(key));
        headers.put(name, Collections.singletonList(value));
    }

    private static Proxy selectProxy(Request req, URI uri) {
        if (req.proxySelector == null) return Proxy.NO_PROXY;
        List<Proxy> proxies = req.proxySelector.select(uri);
        return proxies == null || proxies.isEmpty() || proxies.get(0) == null ? Proxy.NO_PROXY : proxies.get(0);
    }

    private static URI proxyUri(Proxy proxy, URI fallback) throws IOException {
        if (!(proxy.address() instanceof InetSocketAddress)) return fallback;
        InetSocketAddress address = (InetSocketAddress) proxy.address();
        try { return new URI("http", null, address.getHostString(), address.getPort(), "/", null, null); }
        catch (java.net.URISyntaxException error) { throw new IOException("Invalid HTTP proxy address", error); }
    }

    private static boolean sameOrigin(URL first, URL second) {
        int firstPort = first.getPort() == -1 ? first.getDefaultPort() : first.getPort();
        int secondPort = second.getPort() == -1 ? second.getDefaultPort() : second.getPort();
        return first.getProtocol().equalsIgnoreCase(second.getProtocol()) && first.getHost().equalsIgnoreCase(second.getHost())
                && firstPort == secondPort;
    }

    private static Transport exchange(Request req, URL url, Proxy selected, String method, byte[] body, RawHttpConnection.BodySource bodySource,
            Map<String, List<String>> headers) throws IOException {
        URI uri;
        try { uri = url.toURI(); } catch (java.net.URISyntaxException error) { throw new IOException(error); }
        RawHttpConnection c = new RawHttpConnection(url, selected, req.localAddress, req.sslContext, req.sslParameters);
        boolean transferred = false;
        try {
            if (req.control != null) req.control.attach(c);
            c.setRequestMethod(method);
            if (bodySource != null) c.setBodySource(bodySource);
            c.setProxyAuthorization(first(headers, "Proxy-Authorization"));
            c.setInstanceFollowRedirects(false);
            int connectionTimeout = req.connectTimeoutMs > 0 ? req.connectTimeoutMs : req.timeoutMs;
            c.setConnectTimeout(remainingTimeout(req, connectionTimeout));
            c.setReadTimeout(remainingTimeout(req, req.timeoutMs));
            if (req.authenticator != null && req.authentication == null) {
                throw new UnsupportedOperationException("This transport requires a per-client authentication callback");
            }
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                List<String> vs = e.getValue();
                if (vs == null || vs.isEmpty()) continue;
                if (vs.size() == 1) {
                    c.setRequestProperty(e.getKey(), vs.get(0));
                } else {
                    // 多值头按 JDK 的写法重复给出(逗号合并会让 Set-Cookie 这类头失去语义)。
                    // Multi-value headers are repeated the way JDK does (joining them with
                    // commas would drop the semantics of headers such as Set-Cookie).
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < vs.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(vs.get(i));
                    }
                    c.setRequestProperty(e.getKey(), sb.toString());
                }
            }
            if (req.cookieHandler != null) {
                Map<String, List<String>> cookies = req.cookieHandler.get(uri, immutable(headers));
                for (Map.Entry<String, List<String>> entry : cookies.entrySet())
                    for (String value : entry.getValue()) c.addRequestProperty(entry.getKey(), value);
            }
            if (body != null && (body.length > 0 || method.equals("POST") || method.equals("PUT"))) {
                c.setDoOutput(true);
            }
            try { c.connect(); }
            catch (SocketTimeoutException error) { throw new ConnectTimeoutException("Connection timed out: " + url); }
            if (body != null && c.getDoOutput()) {
                OutputStream os = c.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            }
            Response r = new Response();
            r.status = c.getResponseCode();
            r.uri = c.getURL().toString();
            r.method = method;
            r.sslSession = c.getSSLSession();
            Map<String, List<String>> hs = c.getHeaderFields();
            if (hs != null) {
                for (Map.Entry<String, List<String>> e : hs.entrySet()) {
                    // 首行(状态行)没有名字。
                    // The status line has no name.
                    if (e.getKey() == null) continue;
                    r.headers.put(e.getKey(), new ArrayList<String>(e.getValue()));
                }
            }
            if (req.cookieHandler != null) req.cookieHandler.put(uri, immutable(r.headers));
            InputStream in = (r.status >= 400) ? c.getErrorStream() : c.getInputStream();
            Transport result = new Transport(r, in, c, req);
            transferred = true;
            return result;
        } finally {
            if (!transferred) c.disconnect();
        }
    }

    private static int remainingTimeout(Request request, int configured) throws SocketTimeoutException {
        if (request.deadlineNanos == 0) return configured;
        long remaining = request.deadlineNanos - System.nanoTime();
        if (remaining <= 0) throw new SocketTimeoutException("HTTP request deadline exceeded");
        int millis = (int) Math.max(1, Math.min(Integer.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
        return configured > 0 ? Math.min(configured, millis) : millis;
    }

    private static byte[] readAll(InputStream in, Request request, HttpURLConnection connection) throws IOException {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            for (;;) {
                if (request.control != null && request.control.cancelled()) throw new IOException("HTTP request cancelled");
                connection.setReadTimeout(remainingTimeout(request, request.timeoutMs));
                n = in.read(buf);
                if (n == -1) break;
                if (n > 0) o.write(buf, 0, n);
            }
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    /**
     * 取一个头的第一个值(大小写不敏感, 与 JDK 的 HttpHeaders 一致)。
     * Returns the first value of one header (case-insensitive, matching JDK HttpHeaders).
     */
    public static String first(Map<String, List<String>> headers, String name) {
        if (headers == null || name == null) return null;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                List<String> vs = e.getValue();
                return (vs == null || vs.isEmpty()) ? null : vs.get(0);
            }
        }
        return null;
    }

    /**
     * 不可变视图(交给兼容实现的 HttpHeaders 用)。
     * Immutable view, for the HttpHeaders of the compatible implementation.
     */
    public static Map<String, List<String>> immutable(Map<String, List<String>> headers) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        if (headers != null) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                out.put(e.getKey(), Collections.unmodifiableList(new ArrayList<String>(e.getValue())));
            }
        }
        return Collections.unmodifiableMap(out);
    }

    private AndroidHttp() { }
}
