package java.lang.management;

import javax.management.openmbean.CompositeData;

public class MonitorInfo extends LockInfo {
    private final int stackDepth;
    private final StackTraceElement stackFrame;
    public MonitorInfo(String className, int identityHashCode, int stackDepth,
            StackTraceElement stackFrame) {
        super(className, identityHashCode);
        if ((stackDepth >= 0) != (stackFrame != null))
            throw new IllegalArgumentException("Stack depth and frame disagree");
        this.stackDepth = stackDepth;
        this.stackFrame = stackFrame;
    }
    public int getLockedStackDepth() { return stackDepth; }
    public StackTraceElement getLockedStackFrame() { return stackFrame; }
    public static MonitorInfo from(CompositeData data) {
        if (data == null) return null;
        return new MonitorInfo(ManagementSupport.item(data, "className", String.class),
                ManagementSupport.item(data, "identityHashCode", Integer.class),
                ManagementSupport.item(data, "lockedStackDepth", Integer.class),
                ManagementSupport.frame(ManagementSupport.nullableItem(
                        data, "lockedStackFrame", CompositeData.class)));
    }
}
