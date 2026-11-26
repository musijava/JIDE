package java.lang.management;

import javax.management.openmbean.CompositeData;

public class LockInfo {
    private final String className;
    private final int identityHashCode;
    public LockInfo(String className, int identityHashCode) {
        if (className == null) throw new NullPointerException("className");
        this.className = className;
        this.identityHashCode = identityHashCode;
    }
    public String getClassName() { return className; }
    public int getIdentityHashCode() { return identityHashCode; }
    public static LockInfo from(CompositeData data) {
        return data == null ? null : new LockInfo(
                ManagementSupport.item(data, "className", String.class),
                ManagementSupport.item(data, "identityHashCode", Integer.class));
    }
    @Override public String toString() {
        return className + "@" + Integer.toHexString(identityHashCode);
    }
}
