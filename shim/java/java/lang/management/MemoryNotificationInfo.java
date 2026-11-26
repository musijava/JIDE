package java.lang.management;

import javax.management.openmbean.CompositeData;

public class MemoryNotificationInfo {
    public static final String MEMORY_THRESHOLD_EXCEEDED = "java.management.memory.threshold.exceeded";
    public static final String MEMORY_COLLECTION_THRESHOLD_EXCEEDED = "java.management.memory.collection.threshold.exceeded";
    private final String poolName;
    private final MemoryUsage usage;
    private final long count;
    public MemoryNotificationInfo(String poolName, MemoryUsage usage, long count) {
        if (poolName == null || usage == null) throw new NullPointerException();
        this.poolName = poolName; this.usage = usage; this.count = count;
    }
    public String getPoolName() { return poolName; }
    public MemoryUsage getUsage() { return usage; }
    public long getCount() { return count; }
    public static MemoryNotificationInfo from(CompositeData data) {
        return data == null ? null : new MemoryNotificationInfo(
                ManagementSupport.item(data, "poolName", String.class),
                MemoryUsage.from(ManagementSupport.item(data, "usage", CompositeData.class)),
                ManagementSupport.item(data, "count", Long.class));
    }
}
