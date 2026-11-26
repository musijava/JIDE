package java.util.concurrent;

/** Java 9 Flow contracts, supplied for Android releases without these types. */
public final class Flow {
    public interface Publisher<T> { void subscribe(Subscriber<? super T> subscriber); }
    public interface Subscriber<T> {
        void onSubscribe(Subscription subscription);
        void onNext(T item);
        void onError(Throwable throwable);
        void onComplete();
    }
    public interface Subscription { void request(long n); void cancel(); }
    public interface Processor<T, R> extends Subscriber<T>, Publisher<R> { }
    public static int defaultBufferSize() { return 256; }
    private Flow() { }
}
