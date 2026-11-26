package java.net.http;

import java.io.IOException;
import java.util.Objects;

public final class WebSocketHandshakeException extends IOException {
    private final HttpResponse<?> response;
    public WebSocketHandshakeException(HttpResponse<?> response) {
        super("WebSocket handshake failed");
        this.response = Objects.requireNonNull(response, "response");
    }
    public HttpResponse<?> getResponse() { return response; }
    @Override public WebSocketHandshakeException initCause(Throwable cause) {
        super.initCause(cause); return this;
    }
}
