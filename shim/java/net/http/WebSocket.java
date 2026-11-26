package java.net.http;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Public Java 21 WebSocket API backed by a portable RFC 6455 transport. */
public interface WebSocket {
    int NORMAL_CLOSURE = 1000;
    CompletableFuture<WebSocket> sendText(CharSequence data, boolean last);
    CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last);
    CompletableFuture<WebSocket> sendPing(ByteBuffer message);
    CompletableFuture<WebSocket> sendPong(ByteBuffer message);
    CompletableFuture<WebSocket> sendClose(int statusCode, String reason);
    void request(long n);
    String getSubprotocol();
    boolean isOutputClosed();
    boolean isInputClosed();
    void abort();

    interface Builder {
        Builder header(String name, String value);
        Builder connectTimeout(Duration timeout);
        Builder subprotocols(String mostPreferred, String... lesserPreferred);
        CompletableFuture<WebSocket> buildAsync(URI uri, Listener listener);
    }
    interface Listener {
        default void onOpen(WebSocket socket) { socket.request(1); }
        default CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            socket.request(1); return null;
        }
        default CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) {
            socket.request(1); return null;
        }
        default CompletionStage<?> onPing(WebSocket socket, ByteBuffer message) {
            socket.request(1); return null;
        }
        default CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
            socket.request(1); return null;
        }
        default CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) { return null; }
        default void onError(WebSocket socket, Throwable error) { }
    }
}
