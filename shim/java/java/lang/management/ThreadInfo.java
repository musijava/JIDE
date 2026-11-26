package java.lang.management;

import javax.management.openmbean.CompositeData;

/** Immutable thread snapshot. ART lock/counter instrumentation is not fabricated. */
public class ThreadInfo {
    private final long id;
    private final String name;
    private final Thread.State state;
    private final StackTraceElement[] stack;
    private final boolean suspended, inNative, daemon, instrumentation;
    private final int priority;
    private final long blockedTime, blockedCount, waitedTime, waitedCount, ownerId;
    private final String lockName, ownerName;
    private final LockInfo lock;
    private final MonitorInfo[] monitors;
    private final LockInfo[] synchronizers;

    ThreadInfo(Thread thread, StackTraceElement[] stack, boolean inNative) {
        this(thread.getId(), thread.getName(), thread.getState(), stack, false,
                inNative, thread.isDaemon(), thread.getPriority(),
                false, -1, -1, -1, -1, null, null, -1, null,
                new MonitorInfo[0], new LockInfo[0]);
    }
    private ThreadInfo(long id, String name, Thread.State state, StackTraceElement[] stack,
            boolean suspended, boolean inNative, boolean daemon, int priority,
            boolean instrumentation, long blockedTime, long blockedCount, long waitedTime,
            long waitedCount, LockInfo lock, String lockName, long ownerId, String ownerName,
            MonitorInfo[] monitors, LockInfo[] synchronizers) {
        this.id = id; this.name = name; this.state = state; this.stack = stack.clone();
        this.suspended = suspended; this.inNative = inNative; this.daemon = daemon;
        this.priority = priority; this.instrumentation = instrumentation;
        this.blockedTime = blockedTime; this.blockedCount = blockedCount;
        this.waitedTime = waitedTime; this.waitedCount = waitedCount;
        this.lock = lock; this.lockName = lockName; this.ownerId = ownerId; this.ownerName = ownerName;
        this.monitors = monitors.clone(); this.synchronizers = synchronizers.clone();
    }
    public long getThreadId() { return id; }
    public String getThreadName() { return name; }
    public Thread.State getThreadState() { return state; }
    public long getBlockedTime() { return blockedTime; }
    public long getBlockedCount() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread blocked count");
        return blockedCount;
    }
    public long getWaitedTime() { return waitedTime; }
    public long getWaitedCount() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread waited count");
        return waitedCount;
    }
    public LockInfo getLockInfo() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread lock identity");
        return lock;
    }
    public String getLockName() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread lock identity");
        return lockName;
    }
    public long getLockOwnerId() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread lock ownership");
        return ownerId;
    }
    public String getLockOwnerName() {
        if (!instrumentation) throw ManagementSupport.unsupported("Thread lock ownership");
        return ownerName;
    }
    public StackTraceElement[] getStackTrace() { return stack.clone(); }
    public boolean isSuspended() {
        if (!instrumentation) throw ManagementSupport.unsupported("Debugger suspension state");
        return suspended;
    }
    public boolean isInNative() { return inNative; }
    public boolean isDaemon() { return daemon; }
    public int getPriority() { return priority; }
    public MonitorInfo[] getLockedMonitors() { return monitors.clone(); }
    public LockInfo[] getLockedSynchronizers() { return synchronizers.clone(); }

    public static ThreadInfo from(CompositeData data) {
        if (data == null) return null;
        try {
            CompositeData[] frames = ManagementSupport.item(data, "stackTrace", CompositeData[].class);
            StackTraceElement[] stack = new StackTraceElement[frames.length];
            for (int i = 0; i < frames.length; i++) {
                stack[i] = ManagementSupport.frame(frames[i]);
                if (stack[i] == null) throw new IllegalArgumentException("Null stack frame");
            }
            LockInfo lock = data.containsKey("lockInfo")
                    ? LockInfo.from(ManagementSupport.nullableItem(data, "lockInfo", CompositeData.class))
                    : parseLock(ManagementSupport.nullableItem(data, "lockName", String.class));
            MonitorInfo[] monitors = new MonitorInfo[0];
            if (data.containsKey("lockedMonitors")) {
                CompositeData[] values = ManagementSupport.item(data, "lockedMonitors", CompositeData[].class);
                monitors = new MonitorInfo[values.length];
                for (int i = 0; i < values.length; i++) {
                    monitors[i] = MonitorInfo.from(values[i]);
                    if (monitors[i] == null) throw new IllegalArgumentException("Null monitor");
                }
            }
            LockInfo[] synchronizers = new LockInfo[0];
            if (data.containsKey("lockedSynchronizers")) {
                CompositeData[] values = ManagementSupport.item(data, "lockedSynchronizers", CompositeData[].class);
                synchronizers = new LockInfo[values.length];
                for (int i = 0; i < values.length; i++) {
                    synchronizers[i] = LockInfo.from(values[i]);
                    if (synchronizers[i] == null) throw new IllegalArgumentException("Null synchronizer");
                }
            }
            return new ThreadInfo(ManagementSupport.item(data, "threadId", Long.class),
                    ManagementSupport.item(data, "threadName", String.class),
                    Thread.State.valueOf(ManagementSupport.item(data, "threadState", String.class)), stack,
                    ManagementSupport.item(data, "suspended", Boolean.class),
                    ManagementSupport.item(data, "inNative", Boolean.class),
                    data.containsKey("daemon") && ManagementSupport.item(data, "daemon", Boolean.class),
                    data.containsKey("priority") ? ManagementSupport.item(data, "priority", Integer.class)
                            : Thread.NORM_PRIORITY,
                    true, ManagementSupport.item(data, "blockedTime", Long.class),
                    ManagementSupport.item(data, "blockedCount", Long.class),
                    ManagementSupport.item(data, "waitedTime", Long.class),
                    ManagementSupport.item(data, "waitedCount", Long.class), lock,
                    ManagementSupport.nullableItem(data, "lockName", String.class),
                    ManagementSupport.item(data, "lockOwnerId", Long.class),
                    ManagementSupport.nullableItem(data, "lockOwnerName", String.class), monitors, synchronizers);
        } catch (RuntimeException e) { throw new IllegalArgumentException("Invalid ThreadInfo CompositeData", e); }
    }
    private static LockInfo parseLock(String name) {
        if (name == null) return null;
        int separator = name.lastIndexOf('@');
        if (separator < 1) throw new IllegalArgumentException("Invalid lock name");
        return new LockInfo(name.substring(0, separator),
                (int) Long.parseLong(name.substring(separator + 1), 16));
    }
    @Override public String toString() {
        StringBuilder text = new StringBuilder("\"").append(name).append("\" Id=")
                .append(id).append(' ').append(state);
        if (instrumentation && lockName != null) text.append(" on ").append(lockName);
        if (inNative) text.append(" (in native)");
        text.append('\n');
        int depth = Math.min(stack.length, 8);
        for (int i = 0; i < depth; i++) text.append("\tat ").append(stack[i]).append('\n');
        if (stack.length > depth) text.append("\t...\n");
        return text.append('\n').toString();
    }
}
