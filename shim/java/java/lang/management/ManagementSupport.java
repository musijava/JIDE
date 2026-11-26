package java.lang.management;

import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;

/** No Android/private-JDK linkage is required at class loading. */
final class ManagementSupport {
    private ManagementSupport() { }
    static UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException(operation + " is unavailable on this runtime");
    }
    static ObjectName name(String name) {
        try { return new ObjectName(name); }
        catch (javax.management.MalformedObjectNameException e) { throw new IllegalArgumentException(e); }
    }
    static <T> T item(CompositeData data, String key, Class<T> type) {
        T value = nullableItem(data, key, type);
        if (value == null) throw new IllegalArgumentException("Null " + key);
        return value;
    }
    static <T> T nullableItem(CompositeData data, String key, Class<T> type) {
        try {
            Object value = data.get(key);
            if (value != null && !type.isInstance(value))
                throw new IllegalArgumentException("Wrong type for " + key);
            return type.cast(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid CompositeData item " + key, e);
        }
    }
    static StackTraceElement frame(CompositeData data) {
        if (data == null) return null;
        String declaring = item(data, "className", String.class);
        String method = item(data, "methodName", String.class);
        String file = nullableItem(data, "fileName", String.class);
        int line = item(data, "lineNumber", Integer.class);
        boolean nativeMethod = item(data, "nativeMethod", Boolean.class);
        if (data.containsKey("classLoaderName") && data.containsKey("moduleName")
                && data.containsKey("moduleVersion")) {
            try {
                return StackTraceElement.class.getConstructor(String.class, String.class, String.class,
                        String.class, String.class, String.class, int.class).newInstance(
                        nullableItem(data, "classLoaderName", String.class),
                        nullableItem(data, "moduleName", String.class),
                        nullableItem(data, "moduleVersion", String.class), declaring, method, file,
                        nativeMethod ? -2 : line);
            } catch (ReflectiveOperationException e) { /* Java 8/older Android frame constructor. */ }
        }
        return new StackTraceElement(declaring, method, file, nativeMethod ? -2 : line);
    }
}
