package java.net.http;

/** 与 JDK 同名同语义: 建连超时(是 HttpTimeoutException 的子类) */
public class HttpConnectTimeoutException extends HttpTimeoutException {
    private static final long serialVersionUID = 1L;

    public HttpConnectTimeoutException(String message) { super(message); }
}
