package java.lang.management;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.management.JMX;
import javax.management.MBeanServer;
import javax.management.MBeanServerConnection;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import javax.management.StandardMBean;
import javax.management.StandardEmitterMBean;
import javax.management.NotificationBroadcasterSupport;
import javax.management.NotificationEmitter;

/**
 * Public JDK management contracts backed by public Java/Android information.
 * ART does not expose HotSpot's VMManagement instrumentation. Unavailable
 * counters fail explicitly instead of returning invented values. JMX itself
 * uses the portable implementation already included with the APK.
 */
public class ManagementFactory {
    public static final String CLASS_LOADING_MXBEAN_NAME = "java.lang:type=ClassLoading";
    public static final String COMPILATION_MXBEAN_NAME = "java.lang:type=Compilation";
    public static final String MEMORY_MXBEAN_NAME = "java.lang:type=Memory";
    public static final String OPERATING_SYSTEM_MXBEAN_NAME = "java.lang:type=OperatingSystem";
    public static final String RUNTIME_MXBEAN_NAME = "java.lang:type=Runtime";
    public static final String THREAD_MXBEAN_NAME = "java.lang:type=Threading";
    public static final String GARBAGE_COLLECTOR_MXBEAN_DOMAIN_TYPE = "java.lang:type=GarbageCollector";
    public static final String MEMORY_MANAGER_MXBEAN_DOMAIN_TYPE = "java.lang:type=MemoryManager";
    public static final String MEMORY_POOL_MXBEAN_DOMAIN_TYPE = "java.lang:type=MemoryPool";

    private static final Threads THREADS = new Threads();
    private static final RuntimeInfo RUNTIME = new RuntimeInfo();
    private static final Memory MEMORY = new Memory();
    private static final OperatingSystem OS = new OperatingSystem();
    private static final ClassLoading CLASSES = new ClassLoading();
    private static final Logging LOGGING = new Logging();
    private static MBeanServer platform;
    private ManagementFactory() { }

    public static ClassLoadingMXBean getClassLoadingMXBean() { return CLASSES; }
    public static MemoryMXBean getMemoryMXBean() { return MEMORY; }
    public static ThreadMXBean getThreadMXBean() { return THREADS; }
    public static RuntimeMXBean getRuntimeMXBean() { return RUNTIME; }
    // There is no portable management view of ART's compiler.
    public static CompilationMXBean getCompilationMXBean() { return null; }
    public static OperatingSystemMXBean getOperatingSystemMXBean() { return OS; }
    public static List<MemoryPoolMXBean> getMemoryPoolMXBeans() { return Collections.emptyList(); }
    public static List<MemoryManagerMXBean> getMemoryManagerMXBeans() { return Collections.emptyList(); }
    public static List<GarbageCollectorMXBean> getGarbageCollectorMXBeans() { return Collections.emptyList(); }

    public static synchronized MBeanServer getPlatformMBeanServer() {
        if (platform == null) {
            MBeanServer server = MBeanServerFactory.createMBeanServer();
            register(server, THREADS, ThreadMXBean.class);
            register(server, RUNTIME, RuntimeMXBean.class);
            register(server, MEMORY, MemoryMXBean.class);
            register(server, OS, OperatingSystemMXBean.class);
            register(server, CLASSES, ClassLoadingMXBean.class);
            register(server, LOGGING, PlatformLoggingMXBean.class);
            platform = server;
        }
        return platform;
    }
    private static <T extends PlatformManagedObject> void register(MBeanServer server, T bean, Class<T> type) {
        try {
            Object wrapper = bean instanceof NotificationEmitter
                    ? new StandardEmitterMBean(bean, type, true, (NotificationEmitter) bean)
                    : new StandardMBean(bean, type, true);
            server.registerMBean(wrapper, bean.getObjectName());
        }
        catch (Exception e) { throw new IllegalStateException("Cannot register " + type.getName(), e); }
    }
    public static <T> T newPlatformMXBeanProxy(MBeanServerConnection connection, String beanName,
            Class<T> type) throws IOException {
        if (connection == null || type == null) throw new NullPointerException();
        if (!getPlatformManagementInterfaces().contains(type))
            throw new IllegalArgumentException("Not a platform MXBean interface: " + type.getName());
        ObjectName name = ManagementSupport.name(beanName);
        boolean matched = false;
        for (String pattern : patterns(type)) matched |= ManagementSupport.name(pattern).apply(name);
        if (!matched) throw new IllegalArgumentException("Not a " + type.getName() + " name: " + beanName);
        try {
            if (!connection.isInstanceOf(name, type.getName()))
                throw new IllegalArgumentException("MXBean does not implement " + type.getName());
        } catch (javax.management.InstanceNotFoundException e) {
            throw new IllegalArgumentException("MXBean is not registered: " + beanName, e);
        }
        return JMX.newMXBeanProxy(connection, name, type, type == MemoryMXBean.class);
    }
    public static <T extends PlatformManagedObject> T getPlatformMXBean(Class<T> type) {
        singleton(type);
        List<T> beans = getPlatformMXBeans(type);
        return beans.isEmpty() ? null : beans.get(0);
    }
    public static <T extends PlatformManagedObject> List<T> getPlatformMXBeans(Class<T> type) {
        known(type);
        PlatformManagedObject bean = type == ThreadMXBean.class ? THREADS
                : type == RuntimeMXBean.class ? RUNTIME : type == MemoryMXBean.class ? MEMORY
                : type == OperatingSystemMXBean.class ? OS : type == ClassLoadingMXBean.class ? CLASSES
                : type == PlatformLoggingMXBean.class ? LOGGING : null;
        return bean == null ? Collections.<T>emptyList() : Collections.singletonList(type.cast(bean));
    }
    public static <T extends PlatformManagedObject> T getPlatformMXBean(MBeanServerConnection connection,
            Class<T> type) throws IOException {
        singleton(type);
        List<T> beans = getPlatformMXBeans(connection, type);
        return beans.isEmpty() ? null : beans.get(0);
    }
    public static <T extends PlatformManagedObject> List<T> getPlatformMXBeans(MBeanServerConnection connection,
            Class<T> type) throws IOException {
        if (connection == null) throw new NullPointerException("connection");
        known(type);
        List<T> result = new ArrayList<T>();
        Set<ObjectName> names = new LinkedHashSet<ObjectName>();
        for (String pattern : patterns(type))
            names.addAll(connection.queryNames(ManagementSupport.name(pattern), null));
        for (ObjectName name : names) result.add(newPlatformMXBeanProxy(connection, name.toString(), type));
        return result;
    }
    public static Set<Class<? extends PlatformManagedObject>> getPlatformManagementInterfaces() {
        Set<Class<? extends PlatformManagedObject>> interfaces = new LinkedHashSet<Class<? extends PlatformManagedObject>>();
        Collections.addAll(interfaces, ClassLoadingMXBean.class, CompilationMXBean.class,
                MemoryMXBean.class, OperatingSystemMXBean.class, RuntimeMXBean.class, ThreadMXBean.class,
                MemoryPoolMXBean.class, MemoryManagerMXBean.class, GarbageCollectorMXBean.class, BufferPoolMXBean.class,
                PlatformLoggingMXBean.class);
        return Collections.unmodifiableSet(interfaces);
    }
    private static void known(Class<?> type) {
        if (type == null) throw new NullPointerException("type");
        if (!getPlatformManagementInterfaces().contains(type))
            throw new IllegalArgumentException("Not a platform MXBean interface: " + type.getName());
    }
    private static void singleton(Class<?> type) {
        known(type);
        if (type == MemoryPoolMXBean.class || type == MemoryManagerMXBean.class
                || type == GarbageCollectorMXBean.class || type == BufferPoolMXBean.class)
            throw new IllegalArgumentException("Not a singleton MXBean: " + type.getName());
    }
    private static String[] patterns(Class<?> type) {
        if (type == MemoryManagerMXBean.class) return new String[] {
                MEMORY_MANAGER_MXBEAN_DOMAIN_TYPE + ",name=*", GARBAGE_COLLECTOR_MXBEAN_DOMAIN_TYPE + ",name=*"};
        return new String[] {pattern(type)};
    }
    private static String pattern(Class<?> type) {
        known(type);
        if (type == ThreadMXBean.class) return THREAD_MXBEAN_NAME;
        if (type == RuntimeMXBean.class) return RUNTIME_MXBEAN_NAME;
        if (type == MemoryMXBean.class) return MEMORY_MXBEAN_NAME;
        if (type == OperatingSystemMXBean.class) return OPERATING_SYSTEM_MXBEAN_NAME;
        if (type == ClassLoadingMXBean.class) return CLASS_LOADING_MXBEAN_NAME;
        if (type == CompilationMXBean.class) return COMPILATION_MXBEAN_NAME;
        if (type == PlatformLoggingMXBean.class) return "java.util.logging:type=Logging";
        if (type == MemoryPoolMXBean.class) return MEMORY_POOL_MXBEAN_DOMAIN_TYPE + ",name=*";
        if (type == MemoryManagerMXBean.class) return "java.lang:type=*,name=*";
        if (type == GarbageCollectorMXBean.class) return GARBAGE_COLLECTOR_MXBEAN_DOMAIN_TYPE + ",name=*";
        return "java.nio:type=BufferPool,name=*";
    }

    private abstract static class Bean implements PlatformManagedObject {
        private final ObjectName name;
        Bean(String name) { this.name = ManagementSupport.name(name); }
        @Override public ObjectName getObjectName() { return name; }
    }
    private static final class Threads extends Bean implements ThreadMXBean {
        private final Method currentCpu = androidMethod("android.os.Debug", "threadCpuTimeNanos");
        private final Method currentTid = androidMethod("android.os.Process", "myTid");
        private final long ticksPerSecond = clockTicks();
        private final boolean currentCpuSupported = currentTid != null && ticksPerSecond > 0
                && currentTicks(false) >= 0;
        private volatile boolean cpuEnabled = true;
        Threads() { super(THREAD_MXBEAN_NAME); }
        @Override public int getThreadCount() { return Thread.getAllStackTraces().size(); }
        @Override public int getPeakThreadCount() { throw ManagementSupport.unsupported("VM lifetime peak thread count"); }
        @Override public long getTotalStartedThreadCount() { throw ManagementSupport.unsupported("VM lifetime started thread count"); }
        @Override public int getDaemonThreadCount() {
            int count = 0;
            for (Thread thread : Thread.getAllStackTraces().keySet()) if (thread.isDaemon()) count++;
            return count;
        }
        @Override public long[] getAllThreadIds() {
            Set<Thread> all = Thread.getAllStackTraces().keySet();
            long[] ids = new long[all.size()]; int i = 0;
            for (Thread thread : all) ids[i++] = thread.getId();
            Arrays.sort(ids); return ids;
        }
        @Override public ThreadInfo getThreadInfo(long id) { return getThreadInfo(id, 0); }
        @Override public ThreadInfo[] getThreadInfo(long[] ids) { return getThreadInfo(ids, 0); }
        @Override public ThreadInfo getThreadInfo(long id, int depth) { return getThreadInfo(new long[] {id}, depth)[0]; }
        @Override public ThreadInfo[] getThreadInfo(long[] ids, int depth) {
            validate(ids, depth);
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            ThreadInfo[] result = new ThreadInfo[ids.length];
            for (Map.Entry<Thread, StackTraceElement[]> entry : all.entrySet()) {
                for (int i = 0; i < ids.length; i++) {
                    if (entry.getKey().getId() == ids[i]) result[i] = info(entry.getKey(), entry.getValue(), depth);
                }
            }
            return result;
        }
        private static void validate(long[] ids, int depth) {
            if (ids == null) throw new NullPointerException("ids");
            if (depth < 0) throw new IllegalArgumentException("Negative maxDepth");
            for (long id : ids) if (id <= 0) throw new IllegalArgumentException("Nonpositive thread ID");
        }
        private static ThreadInfo info(Thread thread, StackTraceElement[] stack, int depth) {
            return new ThreadInfo(thread, Arrays.copyOf(stack, Math.min(stack.length, depth)),
                    stack.length > 0 && stack[0].isNativeMethod());
        }
        private static void locks(boolean monitors, boolean synchronizers) {
            if (monitors || synchronizers) throw ManagementSupport.unsupported("VM lock snapshots");
        }
        @Override public ThreadInfo[] getThreadInfo(long[] ids, boolean monitors, boolean synchronizers) {
            return getThreadInfo(ids, monitors, synchronizers, Integer.MAX_VALUE);
        }
        @Override public ThreadInfo[] getThreadInfo(long[] ids, boolean monitors, boolean synchronizers, int depth) {
            validate(ids, depth); locks(monitors, synchronizers); return getThreadInfo(ids, depth);
        }
        @Override public ThreadInfo[] dumpAllThreads(boolean monitors, boolean synchronizers) {
            return dumpAllThreads(monitors, synchronizers, Integer.MAX_VALUE);
        }
        @Override public ThreadInfo[] dumpAllThreads(boolean monitors, boolean synchronizers, int depth) {
            if (depth < 0) throw new IllegalArgumentException("Negative maxDepth");
            locks(monitors, synchronizers);
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            ThreadInfo[] result = new ThreadInfo[all.size()]; int i = 0;
            for (Map.Entry<Thread, StackTraceElement[]> entry : all.entrySet())
                result[i++] = info(entry.getKey(), entry.getValue(), depth);
            return result;
        }
        @Override public boolean isThreadContentionMonitoringSupported() { return false; }
        @Override public boolean isThreadContentionMonitoringEnabled() { throw ManagementSupport.unsupported("Thread contention monitoring"); }
        @Override public void setThreadContentionMonitoringEnabled(boolean enable) { throw ManagementSupport.unsupported("Thread contention monitoring"); }
        @Override public long getCurrentThreadCpuTime() {
            if (!currentCpuSupported) throw ManagementSupport.unsupported("Current thread CPU time");
            if (!cpuEnabled) return -1;
            if (currentCpu != null) {
                try { return ((Number) currentCpu.invoke(null)).longValue(); }
                catch (Exception e) { /* Use public procfs accounting if the precise clock fails. */ }
            }
            return nanos(currentTicks(false));
        }
        @Override public long getCurrentThreadUserTime() {
            if (!currentCpuSupported) throw ManagementSupport.unsupported("Current thread user time");
            return cpuEnabled ? nanos(currentTicks(true)) : -1;
        }
        private long currentTicks(boolean userOnly) {
            if (currentTid == null || ticksPerSecond <= 0) return -1;
            try {
                String stat = readLine("/proc/self/task/" + currentTid.invoke(null) + "/stat");
                if (stat == null) return -1;
                String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split("\\s+");
                // Fields after the command start at #3; user/system ticks are #14/#15.
                long user = Long.parseLong(fields[11]);
                return userOnly ? user : user + Long.parseLong(fields[12]);
            } catch (Exception e) { return -1; }
        }
        private long nanos(long ticks) {
            if (ticks < 0) return -1;
            return (ticks / ticksPerSecond) * 1000000000L
                    + (ticks % ticksPerSecond) * 1000000000L / ticksPerSecond;
        }
        @Override public long getThreadCpuTime(long id) {
            validate(new long[] {id}, 0); throw ManagementSupport.unsupported("Arbitrary thread CPU time");
        }
        @Override public long getThreadUserTime(long id) {
            validate(new long[] {id}, 0); throw ManagementSupport.unsupported("Arbitrary thread user time");
        }
        @Override public boolean isThreadCpuTimeSupported() { return false; }
        @Override public boolean isCurrentThreadCpuTimeSupported() { return currentCpuSupported; }
        @Override public boolean isThreadCpuTimeEnabled() {
            if (!currentCpuSupported) throw ManagementSupport.unsupported("Thread CPU time");
            return cpuEnabled;
        }
        @Override public void setThreadCpuTimeEnabled(boolean enable) {
            if (!currentCpuSupported) throw ManagementSupport.unsupported("Thread CPU time");
            cpuEnabled = enable;
        }
        @Override public long[] findMonitorDeadlockedThreads() { throw ManagementSupport.unsupported("VM monitor deadlock detection"); }
        @Override public void resetPeakThreadCount() { throw ManagementSupport.unsupported("VM lifetime peak thread count"); }
        @Override public long[] findDeadlockedThreads() { throw ManagementSupport.unsupported("VM deadlock detection"); }
        @Override public boolean isObjectMonitorUsageSupported() { return false; }
        @Override public boolean isSynchronizerUsageSupported() { return false; }
    }

    private static final class Memory extends NotificationBroadcasterSupport implements MemoryMXBean {
        private final ObjectName name = ManagementSupport.name(MEMORY_MXBEAN_NAME);
        @Override public ObjectName getObjectName() { return name; }
        @Override public int getObjectPendingFinalizationCount() { throw ManagementSupport.unsupported("Pending finalization count"); }
        @Override public MemoryUsage getHeapMemoryUsage() {
            java.lang.Runtime runtime = java.lang.Runtime.getRuntime();
            // Read free first: the following total cannot be lower when the heap expands between reads.
            long free = runtime.freeMemory(), committed = runtime.totalMemory(), max = runtime.maxMemory();
            return new MemoryUsage(-1, Math.max(0, committed - free), committed, Math.max(committed, max));
        }
        @Override public MemoryUsage getNonHeapMemoryUsage() { throw ManagementSupport.unsupported("Non-heap VM memory accounting"); }
        @Override public boolean isVerbose() { throw ManagementSupport.unsupported("VM memory verbosity"); }
        @Override public void setVerbose(boolean enable) { throw ManagementSupport.unsupported("VM memory verbosity"); }
        @Override public void gc() { System.gc(); }
    }
    private static final class OperatingSystem extends Bean implements OperatingSystemMXBean {
        OperatingSystem() { super(OPERATING_SYSTEM_MXBEAN_NAME); }
        @Override public String getName() { return System.getProperty("os.name", ""); }
        @Override public String getArch() { return System.getProperty("os.arch", ""); }
        @Override public String getVersion() { return System.getProperty("os.version", ""); }
        @Override public int getAvailableProcessors() { return java.lang.Runtime.getRuntime().availableProcessors(); }
        @Override public double getSystemLoadAverage() {
            String average = readLine("/proc/loadavg");
            if (average == null) return -1;
            try { return Double.parseDouble(average.split("\\s+")[0]); }
            catch (RuntimeException e) { return -1; }
        }
    }
    private static final class ClassLoading extends Bean implements ClassLoadingMXBean {
        ClassLoading() { super(CLASS_LOADING_MXBEAN_NAME); }
        @Override public long getTotalLoadedClassCount() { throw ManagementSupport.unsupported("Loaded class count"); }
        @Override public int getLoadedClassCount() { throw ManagementSupport.unsupported("Loaded class count"); }
        @Override public long getUnloadedClassCount() { throw ManagementSupport.unsupported("Unloaded class count"); }
        @Override public boolean isVerbose() { throw ManagementSupport.unsupported("Class loading verbosity"); }
        @Override public void setVerbose(boolean enable) { throw ManagementSupport.unsupported("Class loading verbosity"); }
    }
    private static final class Logging extends Bean implements PlatformLoggingMXBean {
        Logging() { super("java.util.logging:type=Logging"); }
        @Override public List<String> getLoggerNames() {
            return Collections.list(java.util.logging.LogManager.getLogManager().getLoggerNames());
        }
        @Override public String getLoggerLevel(String loggerName) {
            java.util.logging.Logger logger = java.util.logging.LogManager.getLogManager().getLogger(loggerName);
            if (logger == null) return null;
            java.util.logging.Level level = logger.getLevel();
            return level == null ? "" : level.getName();
        }
        @Override public void setLoggerLevel(String loggerName, String levelName) {
            java.util.logging.Logger logger = java.util.logging.LogManager.getLogManager().getLogger(loggerName);
            if (logger == null) throw new IllegalArgumentException("Unknown logger: " + loggerName);
            logger.setLevel(levelName == null ? null : java.util.logging.Level.parse(levelName));
        }
        @Override public String getParentLoggerName(String loggerName) {
            java.util.logging.Logger logger = java.util.logging.LogManager.getLogManager().getLogger(loggerName);
            if (logger == null) return null;
            java.util.logging.Logger parent = logger.getParent();
            return parent == null ? "" : parent.getName();
        }
    }
    private static final class RuntimeInfo extends Bean implements RuntimeMXBean {
        private final Method startElapsed = androidMethod("android.os.Process", "getStartElapsedRealtime");
        private final Method elapsed = androidMethod("android.os.SystemClock", "elapsedRealtime");
        private final long startTime = actualStartTime();
        private final long measuredAt = System.nanoTime();
        private final long initialUptime = startTime < 0 ? -1 : Math.max(0, System.currentTimeMillis() - startTime);
        RuntimeInfo() { super(RUNTIME_MXBEAN_NAME); }
        @Override public long getPid() {
            Method method = androidMethod("android.os.Process", "myPid");
            if (method != null) try { return ((Number) method.invoke(null)).longValue(); }
                catch (Exception e) { throw new IllegalStateException(e); }
            String stat = readLine("/proc/self/stat");
            if (stat != null) try { return Long.parseLong(stat.substring(0, stat.indexOf(' '))); }
                catch (RuntimeException e) { /* Try the portable host API below. */ }
            try {
                Class<?> handles = Class.forName("java.lang.ProcessHandle");
                return ((Number) handles.getMethod("pid").invoke(handles.getMethod("current").invoke(null))).longValue();
            } catch (Exception e) { throw ManagementSupport.unsupported("Process ID"); }
        }
        @Override public String getName() {
            String host = readLine("/proc/sys/kernel/hostname");
            return getPid() + "@" + (host == null ? "localhost" : host);
        }
        @Override public String getVmName() { return property("java.vm.name"); }
        @Override public String getVmVendor() { return property("java.vm.vendor"); }
        @Override public String getVmVersion() { return property("java.vm.version"); }
        @Override public String getSpecName() { return property("java.vm.specification.name"); }
        @Override public String getSpecVendor() { return property("java.vm.specification.vendor"); }
        @Override public String getSpecVersion() { return property("java.vm.specification.version"); }
        @Override public String getManagementSpecVersion() { return "3.0"; }
        @Override public String getClassPath() { return property("java.class.path"); }
        @Override public String getLibraryPath() { return property("java.library.path"); }
        @Override public boolean isBootClassPathSupported() { return System.getProperty("sun.boot.class.path") != null; }
        @Override public String getBootClassPath() {
            if (!isBootClassPathSupported()) throw ManagementSupport.unsupported("Boot class path");
            return property("sun.boot.class.path");
        }
        @Override public List<String> getInputArguments() { throw ManagementSupport.unsupported("VM input arguments"); }
        @Override public long getUptime() {
            if (startElapsed != null && elapsed != null) {
                try { return ((Number) elapsed.invoke(null)).longValue() - ((Number) startElapsed.invoke(null)).longValue(); }
                catch (Exception e) { throw new IllegalStateException(e); }
            }
            if (initialUptime < 0) throw ManagementSupport.unsupported("Process start time");
            return initialUptime + (System.nanoTime() - measuredAt) / 1000000;
        }
        @Override public long getStartTime() {
            if (startTime < 0) throw ManagementSupport.unsupported("Process start time");
            return startTime;
        }
        @Override public Map<String, String> getSystemProperties() {
            Map<String, String> properties = new java.util.HashMap<String, String>();
            java.util.Properties source = System.getProperties();
            synchronized (source) {
                for (String key : source.stringPropertyNames()) properties.put(key, source.getProperty(key));
            }
            return properties;
        }
        private long actualStartTime() {
            if (startElapsed != null && elapsed != null) {
                try { return System.currentTimeMillis() - (((Number) elapsed.invoke(null)).longValue()
                            - ((Number) startElapsed.invoke(null)).longValue()); }
                catch (Exception e) { /* Try host API; unavailable never becomes shim load time. */ }
            }
            try {
                Class<?> handles = Class.forName("java.lang.ProcessHandle");
                Object process = handles.getMethod("current").invoke(null);
                Object info = handles.getMethod("info").invoke(process);
                Object optional = Class.forName("java.lang.ProcessHandle$Info").getMethod("startInstant").invoke(info);
                Object instant = java.util.Optional.class.getMethod("orElse", Object.class).invoke(optional, new Object[] {null});
                return instant == null ? -1 : ((Number) java.time.Instant.class.getMethod("toEpochMilli").invoke(instant)).longValue();
            } catch (Exception e) { return -1; }
        }
        private static String property(String name) { return System.getProperty(name, ""); }
    }
    private static long clockTicks() {
        try {
            int key = Class.forName("android.system.OsConstants").getField("_SC_CLK_TCK").getInt(null);
            return ((Number) Class.forName("android.system.Os").getMethod("sysconf", int.class)
                    .invoke(null, key)).longValue();
        } catch (Exception e) { return -1; }
        catch (LinkageError e) { return -1; }
    }
    private static Method androidMethod(String type, String name) {
        try { return Class.forName(type).getMethod(name); }
        catch (ReflectiveOperationException e) { return null; }
        catch (LinkageError e) { return null; }
    }
    private static String readLine(String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) { return reader.readLine(); }
        catch (IOException e) { return null; }
        catch (SecurityException e) { return null; }
    }
}
