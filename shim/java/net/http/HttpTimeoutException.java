package java.net.http;

import java.io.IOException;

/** 与 JDK 同名同语义: 请求在超时时间内没完成 */
public class HttpTimeoutException extends IOException {
    private static final long serialVersionUID = 1L;

    public HttpTimeoutException(String message) { super(message); }
}
