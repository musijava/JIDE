package java.util.concurrent;

/**
 * 编译期 stub: 只为让随包发布的 `java.net.http` 兼容实现能编译。
 *
 * 拒绝定义 `java.*` 包), 而 Java 8 的 API 里没有 `java.util.concurrent.Flow`(Java 9 才有) ——
 * 兼容实现里那些显式拒绝的 Flow 入口, 签名里必须出现 `Flow.Subscriber/Publisher`, 描述符才能与
 * JDK 一致(否则用户代码运行时会 NoSuchMethodError)。
 *
 * 运行时用的是 Android 自带的真 `Flow`(本 stub 只在编译 shim 时上 classpath, 不进产物)。
 */
public final class Flow {

    public interface Publisher<T> {
        void subscribe(Subscriber<? super T> subscriber);
    }

    public interface Subscriber<T> {
        void onSubscribe(Subscription subscription);
        void onNext(T item);
        void onError(Throwable throwable);
        void onComplete();
    }

    public interface Subscription {
        void request(long n);
        void cancel();
    }

    public interface Processor<T, R> extends Subscriber<T>, Publisher<R> { }

    public static int defaultBufferSize() { return 256; }

    private Flow() { }
}
