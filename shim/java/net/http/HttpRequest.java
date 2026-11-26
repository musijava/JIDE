package java.net.http;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/** Portable implementation of the public Java 21 request contract, without JDK internals. */
public abstract class HttpRequest {
    protected HttpRequest() { }

    public abstract URI uri();
    public abstract String method();
    public abstract HttpHeaders headers();
    public abstract Optional<BodyPublisher> bodyPublisher();
    public abstract Optional<Duration> timeout();
    public abstract Optional<HttpClient.Version> version();
    public abstract boolean expectContinue();

    @Override public final boolean equals(Object other) {
        if (!(other instanceof HttpRequest)) return false;
        HttpRequest request = (HttpRequest) other;
        return request.method().equals(method()) && request.uri().equals(uri())
                && request.headers().equals(headers());
    }
    @Override public final int hashCode() {
        return method().hashCode() + uri().hashCode() + headers().hashCode();
    }

    public static Builder newBuilder() { return new BuilderImpl(); }
    public static Builder newBuilder(URI uri) { return new BuilderImpl().uri(uri); }
    public static Builder newBuilder(HttpRequest request, BiPredicate<String, String> filter) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(filter, "filter");
        Builder builder = newBuilder(request.uri()).expectContinue(request.expectContinue());
        for (Map.Entry<String, List<String>> entry : request.headers().map().entrySet()) {
            for (String value : entry.getValue()) {
                if (filter.test(entry.getKey(), value)) builder.header(entry.getKey(), value);
            }
        }
        if (request.version().isPresent()) builder.version(request.version().get());
        if (request.timeout().isPresent()) builder.timeout(request.timeout().get());
        if (request.bodyPublisher().isPresent()) {
            builder.method(request.method(), request.bodyPublisher().get());
        } else if ("GET".equals(request.method())) builder.GET();
        else if ("DELETE".equals(request.method())) builder.DELETE();
        else if ("HEAD".equals(request.method())) builder.HEAD();
        else builder.method(request.method(), BodyPublishers.noBody());
        return builder;
    }

    public interface Builder {
        Builder uri(URI uri);
        Builder header(String name, String value);
        Builder headers(String... nameValuePairs);
        Builder timeout(Duration timeout);
        Builder version(HttpClient.Version version);
        Builder method(String method, BodyPublisher body);
        Builder GET();
        Builder POST(BodyPublisher body);
        Builder PUT(BodyPublisher body);
        Builder DELETE();
        default Builder HEAD() { return method("HEAD", BodyPublishers.noBody()); }
        Builder expectContinue(boolean expectContinue);
        Builder setHeader(String name, String value);
        Builder copy();
        HttpRequest build();
    }

    private static final class BuilderImpl implements Builder {
        private URI uri;
        private String method = "GET";
        private Duration timeout;
        private HttpClient.Version version;
        private BodyPublisher body;
        private boolean expectContinue;
        private final Map<String, List<String>> headers =
                new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);

        @Override public Builder uri(URI value) {
            Objects.requireNonNull(value, "uri");
            String scheme = value.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new IllegalArgumentException("invalid URI scheme: " + scheme);
            }
            if (value.getHost() == null) throw new IllegalArgumentException("unsupported URI: " + value);
            uri = value;
            return this;
        }
        @Override public Builder header(String name, String value) {
            validateHeader(name, value);
            List<String> values = headers.get(name);
            if (values == null) { values = new ArrayList<String>(); headers.put(name, values); }
            values.add(value);
            return this;
        }
        @Override public Builder setHeader(String name, String value) {
            validateHeader(name, value);
            List<String> values = new ArrayList<String>();
            values.add(value);
            headers.put(name, values);
            return this;
        }
        @Override public Builder headers(String... pairs) {
            Objects.requireNonNull(pairs, "headers");
            if (pairs.length == 0 || pairs.length % 2 != 0) {
                throw new IllegalArgumentException("headers require one or more name/value pairs");
            }
            for (int i = 0; i < pairs.length; i += 2) header(pairs[i], pairs[i + 1]);
            return this;
        }
        @Override public Builder timeout(Duration value) {
            Objects.requireNonNull(value, "timeout");
            if (value.isNegative() || value.isZero()) throw new IllegalArgumentException("non-positive timeout");
            timeout = value;
            return this;
        }
        @Override public Builder version(HttpClient.Version value) {
            version = Objects.requireNonNull(value, "version");
            return this;
        }
        @Override public Builder method(String value, BodyPublisher publisher) {
            Objects.requireNonNull(value, "method");
            if (!validToken(value) || "CONNECT".equals(value)) {
                throw new IllegalArgumentException("unsupported or invalid method: " + value);
            }
            return method0(value, Objects.requireNonNull(publisher, "bodyPublisher"));
        }
        private Builder method0(String value, BodyPublisher publisher) {
            method = value;
            body = publisher;
            return this;
        }
        @Override public Builder GET() { return method0("GET", null); }
        @Override public Builder HEAD() { return method0("HEAD", null); }
        @Override public Builder DELETE() { return method0("DELETE", null); }
        @Override public Builder POST(BodyPublisher publisher) {
            return method0("POST", Objects.requireNonNull(publisher, "bodyPublisher"));
        }
        @Override public Builder PUT(BodyPublisher publisher) {
            return method0("PUT", Objects.requireNonNull(publisher, "bodyPublisher"));
        }
        @Override public Builder expectContinue(boolean value) { expectContinue = value; return this; }
        @Override public Builder copy() {
            BuilderImpl copy = new BuilderImpl();
            copy.uri = uri; copy.method = method; copy.timeout = timeout; copy.version = version;
            copy.body = body; copy.expectContinue = expectContinue;
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                copy.headers.put(entry.getKey(), new ArrayList<String>(entry.getValue()));
            }
            return copy;
        }
        @Override public HttpRequest build() {
            if (uri == null) throw new IllegalStateException("uri is null");
            return new ImmutableRequest(this);
        }
    }

    private static final class ImmutableRequest extends HttpRequest {
        private final URI uri;
        private final String method;
        private final HttpHeaders headers;
        private final BodyPublisher body;
        private final Duration timeout;
        private final HttpClient.Version version;
        private final boolean expectContinue;
        ImmutableRequest(BuilderImpl builder) {
            uri = builder.uri; method = builder.method; headers = new HttpHeaders(builder.headers);
            body = builder.body; timeout = builder.timeout; version = builder.version;
            expectContinue = builder.expectContinue;
        }
        @Override public URI uri() { return uri; }
        @Override public String method() { return method; }
        @Override public HttpHeaders headers() { return headers; }
        @Override public Optional<BodyPublisher> bodyPublisher() { return Optional.ofNullable(body); }
        @Override public Optional<Duration> timeout() { return Optional.ofNullable(timeout); }
        @Override public Optional<HttpClient.Version> version() { return Optional.ofNullable(version); }
        @Override public boolean expectContinue() { return expectContinue; }
        @Override public String toString() { return uri + " " + method; }
    }

    private static boolean validToken(String value) {
        if (value.length() == 0) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0)) return false;
        }
        return true;
    }
    private static void validateHeader(String name, String value) {
        Objects.requireNonNull(name, "name"); Objects.requireNonNull(value, "value");
        if (!validToken(name)) throw new IllegalArgumentException("invalid header name: " + name);
        String lower = name.toLowerCase(Locale.US);
        if (Arrays.asList("connection", "content-length", "expect", "host", "upgrade").contains(lower)) {
            boolean allowed = false;
            String setting = System.getProperty("jdk.httpclient.allowRestrictedHeaders", "");
            for (String token : setting.split(",")) if (lower.equals(token.trim().toLowerCase(Locale.US))) allowed = true;
            if (!allowed) throw new IllegalArgumentException("restricted header name: " + name);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(c == '\t' || (c >= 32 && c <= 126) || (c >= 128 && c <= 255))) {
                throw new IllegalArgumentException("invalid header value");
            }
        }
    }

    public interface BodyPublisher extends Flow.Publisher<ByteBuffer> {
        long contentLength();
    }

    /** Internal compatibility helper; bytes() is deliberately absent from BodyPublisher. */
    public abstract static class BuiltinPublisher implements BodyPublisher {
        public abstract byte[] bytes();
        @Override public long contentLength() { return bytes().length; }
        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            new PullPublisher(contentLength(), new CursorFactory() {
                @Override public Cursor open() { return new ArrayCursor(bytes(), 0, bytes().length); }
            }).subscribe(subscriber);
        }
    }

    public static class BodyPublishers {
        private BodyPublishers() { }
        public static BodyPublisher noBody() { return ofByteArray(new byte[0]); }
        public static BodyPublisher ofString(String value) { return ofString(value, StandardCharsets.UTF_8); }
        public static BodyPublisher ofString(String value, Charset charset) {
            return ofByteArray(Objects.requireNonNull(value, "body").getBytes(Objects.requireNonNull(charset, "charset")));
        }
        public static BodyPublisher ofByteArray(byte[] body) {
            Objects.requireNonNull(body, "body");
            return ofByteArray(body, 0, body.length);
        }
        public static BodyPublisher ofByteArray(final byte[] body, final int offset, final int length) {
            Objects.requireNonNull(body, "body");
            if (offset < 0 || length < 0 || offset > body.length - length) throw new IndexOutOfBoundsException();
            return new PullPublisher(length, new CursorFactory() {
                @Override public Cursor open() { return new ArrayCursor(body, offset, length); }
            });
        }
        public static BodyPublisher ofByteArrays(final Iterable<byte[]> bodies) {
            Objects.requireNonNull(bodies, "bodies");
            return new PullPublisher(-1, new CursorFactory() {
                @Override public Cursor open() { return new IterableCursor(bodies.iterator()); }
            });
        }
        public static BodyPublisher ofInputStream(final Supplier<? extends InputStream> supplier) {
            Objects.requireNonNull(supplier, "streamSupplier");
            return new PullPublisher(-1, new CursorFactory() {
                @Override public Cursor open() throws IOException {
                    InputStream input = supplier.get();
                    if (input == null) throw new IOException("streamSupplier returned null");
                    return new StreamCursor(input);
                }
            });
        }
        public static BodyPublisher ofFile(final Path path) throws FileNotFoundException {
            Objects.requireNonNull(path, "path");
            if (Files.notExists(path)) throw new FileNotFoundException(path.toString());
            long length;
            try { length = Files.size(path); } catch (IOException unavailable) { length = -1; }
            return new PullPublisher(length, new CursorFactory() {
                @Override public Cursor open() throws IOException { return new StreamCursor(Files.newInputStream(path)); }
            });
        }
        public static BodyPublisher fromPublisher(Flow.Publisher<? extends ByteBuffer> publisher) {
            return new DelegatingPublisher(Objects.requireNonNull(publisher, "publisher"), -1);
        }
        public static BodyPublisher fromPublisher(Flow.Publisher<? extends ByteBuffer> publisher, long length) {
            Objects.requireNonNull(publisher, "publisher");
            if (length <= 0) throw new IllegalArgumentException("non-positive contentLength: " + length);
            return new DelegatingPublisher(publisher, length);
        }
        public static BodyPublisher concat(BodyPublisher... publishers) {
            Objects.requireNonNull(publishers, "publishers");
            BodyPublisher[] copy = publishers.clone();
            for (BodyPublisher publisher : copy) Objects.requireNonNull(publisher, "publisher");
            if (copy.length == 0) return noBody();
            if (copy.length == 1) return copy[0];
            return new ConcatPublisher(copy);
        }
    }

    private static final class DelegatingPublisher implements BodyPublisher {
        private final Flow.Publisher<? extends ByteBuffer> publisher;
        private final long length;
        DelegatingPublisher(Flow.Publisher<? extends ByteBuffer> publisher, long length) {
            this.publisher = publisher; this.length = length;
        }
        @Override public long contentLength() { return length; }
        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            publisher.subscribe(Objects.requireNonNull(subscriber, "subscriber"));
        }
    }

    private interface CursorFactory { Cursor open() throws IOException; }
    private interface Cursor {
        ByteBuffer next() throws IOException;
        boolean exhausted();
        void close();
    }
    private static final int CHUNK_SIZE = 16384;
    private static final class ArrayCursor implements Cursor {
        private final byte[] data;
        private final int end;
        private int position;
        ArrayCursor(byte[] data, int offset, int length) { this.data = data; position = offset; end = offset + length; }
        @Override public ByteBuffer next() {
            if (exhausted()) return null;
            int next = position + Math.min(CHUNK_SIZE, end - position);
            byte[] chunk = Arrays.copyOfRange(data, position, next);
            position = next;
            return ByteBuffer.wrap(chunk);
        }
        @Override public boolean exhausted() { return position == end; }
        @Override public void close() { }
    }
    private static final class IterableCursor implements Cursor {
        private final Iterator<byte[]> iterator;
        private ArrayCursor current;
        IterableCursor(Iterator<byte[]> iterator) { this.iterator = Objects.requireNonNull(iterator, "iterator"); }
        @Override public ByteBuffer next() {
            while (current == null || current.exhausted()) {
                if (!iterator.hasNext()) return null;
                byte[] value = Objects.requireNonNull(iterator.next(), "body array");
                current = new ArrayCursor(value, 0, value.length);
            }
            return current.next();
        }
        @Override public boolean exhausted() { return current != null && current.exhausted() && !iterator.hasNext(); }
        @Override public void close() { }
    }
    private static final class StreamCursor implements Cursor {
        private final InputStream input;
        private volatile boolean eof;
        private boolean closed;
        private boolean started;
        private ByteBuffer pending;
        StreamCursor(InputStream input) { this.input = input; }
        @Override public ByteBuffer next() throws IOException {
            started = true;
            if (pending == null) pending = readNext();
            ByteBuffer next = pending;
            pending = null;
            return next;
        }
        private ByteBuffer readNext() throws IOException {
            if (eof) return null;
            byte[] bytes = new byte[CHUNK_SIZE];
            int length = input.read(bytes);
            if (length == 0) {
                int value = input.read();
                if (value != -1) { bytes[0] = (byte) value; length = 1; }
                else length = -1;
            }
            if (length == -1) { eof = true; close(); return null; }
            return ByteBuffer.wrap(bytes, 0, length);
        }
        @Override public boolean exhausted() {
            // Read ahead only after the first demand, so EOF can finish after the last item
            // even when that item consumed all outstanding demand.
            if (started && pending == null && !eof) {
                try { pending = readNext(); }
                catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }
            return eof;
        }
        @Override public synchronized void close() {
            if (!closed) { closed = true; try { input.close(); } catch (IOException ignored) { } }
        }
    }
    private static final class PullPublisher implements BodyPublisher {
        private final long length;
        private final CursorFactory factory;
        PullPublisher(long length, CursorFactory factory) { this.length = length; this.factory = factory; }
        @Override public long contentLength() { return length; }
        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            Objects.requireNonNull(subscriber, "subscriber");
            Cursor cursor = null;
            Throwable failure = null;
            try { cursor = factory.open(); } catch (Throwable error) { failure = error; }
            PullSubscription subscription = new PullSubscription(subscriber, cursor, failure);
            try { subscriber.onSubscribe(subscription); } catch (Throwable error) { subscription.cancel(); return; }
            subscription.drain();
        }
    }
    private static final class PullSubscription implements Flow.Subscription {
        private final Flow.Subscriber<? super ByteBuffer> subscriber;
        private final Cursor cursor;
        private final AtomicLong demand = new AtomicLong();
        private final AtomicInteger work = new AtomicInteger();
        private volatile boolean cancelled;
        private volatile Throwable failure;
        PullSubscription(Flow.Subscriber<? super ByteBuffer> subscriber, Cursor cursor, Throwable failure) {
            this.subscriber = subscriber; this.cursor = cursor; this.failure = failure;
        }
        @Override public void request(long count) {
            if (cancelled) return;
            if (count <= 0) failure = new IllegalArgumentException("non-positive subscription request");
            else addDemand(demand, count);
            drain();
        }
        @Override public void cancel() { cancelled = true; if (cursor != null) cursor.close(); }
        void drain() {
            if (work.getAndIncrement() != 0) return;
            int missed = 1;
            for (;;) {
                if (cancelled) return;
                try {
                    if (failure != null) throw failure;
                    if (cursor.exhausted()) { complete(); return; }
                    while (!cancelled && demand.get() > 0) {
                        if (failure != null) throw failure;
                        ByteBuffer next = cursor.next();
                        if (cancelled) return;
                        if (next == null) { complete(); return; }
                        if (demand.get() != Long.MAX_VALUE) demand.decrementAndGet();
                        try { subscriber.onNext(next); } catch (Throwable badSubscriber) { cancel(); return; }
                        if (failure != null) throw failure;
                        if (!cancelled && cursor.exhausted()) { complete(); return; }
                    }
                } catch (Throwable error) {
                    if (!cancelled) {
                        cancel();
                        try { subscriber.onError(error); } catch (Throwable ignored) { }
                    }
                    return;
                }
                missed = work.addAndGet(-missed);
                if (missed == 0) return;
            }
        }
        private void complete() {
            cancel();
            try { subscriber.onComplete(); } catch (Throwable ignored) { }
        }
    }
    private static void addDemand(AtomicLong demand, long count) {
        for (;;) {
            long old = demand.get(), sum = old + count;
            if (sum < 0) sum = Long.MAX_VALUE;
            if (demand.compareAndSet(old, sum)) return;
        }
    }
    private static final class ConcatPublisher implements BodyPublisher {
        private final BodyPublisher[] publishers;
        ConcatPublisher(BodyPublisher[] publishers) { this.publishers = publishers; }
        @Override public long contentLength() {
            long result = 0;
            for (BodyPublisher publisher : publishers) {
                long length = publisher.contentLength();
                if (length < 0 || Long.MAX_VALUE - result < length) return -1;
                result += length;
            }
            return result;
        }
        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            Objects.requireNonNull(subscriber, "subscriber");
            ConcatSubscription subscription = new ConcatSubscription(subscriber, publishers);
            try { subscriber.onSubscribe(subscription); } catch (Throwable error) { subscription.cancel(); return; }
            subscription.advance();
        }
    }
    private static final class ConcatSubscription implements Flow.Subscription, Flow.Subscriber<ByteBuffer> {
        private final Flow.Subscriber<? super ByteBuffer> subscriber;
        private final BodyPublisher[] publishers;
        private final AtomicInteger work = new AtomicInteger();
        private int index;
        private long demand;
        private boolean cancelled;
        private boolean subscribing;
        private Flow.Subscription upstream;
        ConcatSubscription(Flow.Subscriber<? super ByteBuffer> subscriber, BodyPublisher[] publishers) {
            this.subscriber = subscriber; this.publishers = publishers;
        }
        @Override public void request(long count) {
            if (count <= 0) { onError(new IllegalArgumentException("non-positive subscription request")); return; }
            Flow.Subscription current;
            synchronized (this) {
                if (cancelled) return;
                long sum = demand + count;
                demand = sum < 0 ? Long.MAX_VALUE : sum;
                current = upstream;
            }
            if (current != null) current.request(count);
            else advance();
        }
        @Override public void cancel() {
            Flow.Subscription current;
            synchronized (this) { if (cancelled) return; cancelled = true; current = upstream; upstream = null; }
            if (current != null) current.cancel();
        }
        void advance() {
            if (work.getAndIncrement() != 0) return;
            int missed = 1;
            for (;;) {
                BodyPublisher next = null;
                boolean complete = false;
                synchronized (this) {
                    if (!cancelled && upstream == null && !subscribing) {
                        if (index == publishers.length) { cancelled = true; complete = true; }
                        else if (demand > 0) { subscribing = true; next = publishers[index++]; }
                    }
                }
                if (complete) { subscriber.onComplete(); return; }
                if (next != null) {
                    try { next.subscribe(this); } catch (Throwable error) { onError(error); }
                }
                missed = work.addAndGet(-missed);
                if (missed == 0) return;
            }
        }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            Objects.requireNonNull(subscription, "subscription");
            long count;
            synchronized (this) {
                if (cancelled || upstream != null) { subscription.cancel(); return; }
                upstream = subscription; subscribing = false; count = demand;
            }
            if (count > 0) subscription.request(count);
        }
        @Override public void onNext(ByteBuffer buffer) {
            boolean excess;
            synchronized (this) {
                if (cancelled) return;
                excess = demand == 0;
                if (!excess && demand != Long.MAX_VALUE) demand--;
            }
            if (excess) { onError(new IllegalStateException("publisher emitted without demand")); return; }
            try { subscriber.onNext(Objects.requireNonNull(buffer, "buffer")); }
            catch (Throwable error) { cancel(); }
        }
        @Override public void onError(Throwable error) {
            Objects.requireNonNull(error, "error");
            Flow.Subscription current;
            synchronized (this) {
                if (cancelled) return;
                cancelled = true; current = upstream; upstream = null;
            }
            if (current != null) current.cancel();
            try { subscriber.onError(error); } catch (Throwable ignored) { }
        }
        @Override public void onComplete() {
            synchronized (this) { if (cancelled) return; upstream = null; subscribing = false; }
            advance();
        }
    }
}
