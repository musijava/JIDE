package com.jide.app.toolchain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ProgramThreads {

    private ProgramThreads() { }

    /**
     * 枚举用的数组大小(够用即可; 不够时 {@link Thread#enumerate} 会静默截断, 所以末尾还会交叉核对一次)。
     * Array size used for enumeration; {@link Thread#enumerate} truncates silently when it
     * is too small, so the tail is cross-checked afterwards.
     */
    private static final int ENUM_CAP = 128;
    private static final int GROUP_ENUM_CAP = 16384;

    /**
     * 启动程序之前取一份"已经在跑的线程"快照。
     * Takes a snapshot of the threads already running before the program starts.
     */
    public static Set<Thread> snapshot() {
        Set<Thread> out = new HashSet<Thread>();
        out.addAll(live());
        return out;
    }

    /**
     * 当前存活线程(先用便宜的分组枚举, 再补一次全量核对)。
     * Live threads: a cheap group enumeration first, then one full cross-check.
     */
    public static List<Thread> live() {
        List<Thread> out = new ArrayList<Thread>();
        Thread[] arr = new Thread[ENUM_CAP];
        int n = Thread.enumerate(arr);
        for (int i = 0; i < n && i < arr.length; i++) {
            if (arr[i] != null) out.add(arr[i]);
        }
        return out;
    }

    /**
     * 线程 t 是否属于线程组 g(沿父链判断, 含子组) —— 纯判定, 主机可断言。
     * Whether thread t belongs to thread group g, walking the parent chain and including
     * child groups. Pure predicate, so the host can assert it.
     *
     * 用途: 每次运行都有自己的线程组, 输出通道据此只接收本次运行的线程打出来的东西。
     * 上一轮运行里"不响应中断"的残留线程会一直活着(ART 里没法强杀), 它们打出来的字会落到
     * 当前那个全局 System.out 上 —— 不过滤的话就串到新项目/新一次运行的控制台里去了
     * Each run owns its thread group, and the output channel uses it to accept only what this
     * run's threads write. Leftover threads of an earlier run that ignore interruption stay
     * alive (ART cannot force-kill them) and write to the current global System.out; without
     * this filter their text leaks into the console of a new project or a new run.
     */
    public static boolean inGroup(Thread t, ThreadGroup g) {
        if (t == null || g == null) return false;
        for (ThreadGroup cur = t.getThreadGroup(); cur != null; cur = cur.getParent()) {
            if (cur == g) return true;
        }
        return false;
    }

    /**
     * 某个程序线程组里的全部存活成员，含子组与守护线程。
     * All live members of one program group, including child groups and daemon threads.
     */
    public static List<Thread> inGroup(ThreadGroup group) {
        return inGroup(group, true);
    }

    private static List<Thread> inGroup(ThreadGroup group, boolean mustStillBeAlive) {
        List<Thread> out = new ArrayList<Thread>();
        if (group == null) return out;
        int cap = Math.max(ENUM_CAP, Math.min(GROUP_ENUM_CAP, group.activeCount() * 2 + 16));
        while (true) {
            Thread[] threads = new Thread[cap];
            int n = group.enumerate(threads, true);
            if (n < cap || cap >= GROUP_ENUM_CAP) {
                for (int i = 0; i < n && i < cap; i++) {
                    if (threads[i] != null && (!mustStillBeAlive || threads[i].isAlive())) out.add(threads[i]);
                }
                if (n < cap) return out;
                break;
            }
            cap = Math.min(GROUP_ENUM_CAP, cap * 2);
        }
        // 全量枚举也覆盖成员数超过分配上限的线程组。
        // Full enumeration also covers a group with more members than the allocation cap.
        try {
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                if ((!mustStillBeAlive || thread.isAlive()) && inGroup(thread, group)
                        && !out.contains(thread)) out.add(thread);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /**
     * 只等程序本身，绝不等 Android Binder/Handler 或 IDE 的工作线程。
     * Wait only for the program, never for Android Binder/Handler or IDE worker threads.
     */
    public static int awaitGroup(ThreadGroup group, long pollMs) {
        int waited = 0;
        Set<Thread> previous = new HashSet<Thread>();
        Thread self = Thread.currentThread();
        while (!ProgramRun.isStopped()) {
            // 枚举之后才结束的线程也留在本轮里: 它可能刚起了子线程。
            // Keep a thread that ended after enumeration in this poll: it may have started a child.
            List<Thread> current = inGroup(group, false);
            // 递归遍历可能跨越两个兄弟线程组之间的交接。
            // A recursive traversal can cross a handoff between two sibling groups.
            if (!hasProgramWorker(current, self) && !ProgramRun.isStopped()) current = inGroup(group, false);
            for (java.util.Iterator<Thread> it = current.iterator(); it.hasNext();) {
                Thread thread = it.next();
                if (thread == self || thread.isDaemon()) it.remove();
                else if (!previous.remove(thread)) waited++;
            }
            if (current.isEmpty() || ProgramRun.isStopped()) return waited;
            previous.clear();
            previous.addAll(current);
            // 限时 join 可能阻塞在用户代码持有的 Thread 对象监视器上。
            // A timed join can block acquiring a monitor held by user code on the Thread object.
            try { Thread.sleep(Math.max(1, pollMs)); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return waited;
            }
        }
        return waited;
    }

    private static boolean hasProgramWorker(List<Thread> threads, Thread self) {
        for (Thread thread : threads) {
            if (thread != self && !thread.isDaemon()) return true;
        }
        return false;
    }

    /**
     * 挑出"程序新起的非守护线程"(纯判定, 主机可断言):
     * 排除快照里已有的(调用方自己的线程池/IDE 线程)、守护线程、以及 {@code self}。
     * Picks the new non-daemon threads started by the program (pure predicate, so the host
     * can assert it): threads already in the snapshot (the caller's own pools or IDE
     * threads), daemon threads and {@code self} are excluded.
     */
    public static List<Thread> pickNew(List<Thread> live, Set<Thread> before, Thread self) {
        List<Thread> out = new ArrayList<Thread>();
        if (live == null) return out;
        for (int i = 0; i < live.size(); i++) {
            Thread t = live.get(i);
            if (t == null || t == self) continue;
            if (!t.isAlive() || t.isDaemon()) continue;
            if (before != null && before.contains(t)) continue;
            out.add(t);
        }
        return out;
    }

    /**
     * 等程序自己起的非守护线程全部结束(真实 JVM 的退出语义)。
     * Waits until every non-daemon thread started by the program ends, as a real JVM exit
     * does.
     *
     * @param before 启动程序前的线程快照({@link #snapshot()}) / Snapshot before the program starts ({@link #snapshot()})
     * @param pollMs 每轮 join 的等待上限(毫秒); 只为让循环有机会重新枚举, 不影响总时长 / Join wait per poll in ms; lets the loop re-enumerate
     * @return 等过的线程个数(用于日志; 0 表示程序没起后台线程) / Threads waited for, for logging; 0 means the program started none
     */
    public static int awaitNew(Set<Thread> before, long pollMs) {
        Thread self = Thread.currentThread();
        int waited = 0;
        while (true) {
            // 用户点停止: 不再等, 交回调用方收尾。
            // User pressed stop: stop waiting and hand control back to the caller.
            if (ProgramRun.isStopped()) return waited;
            List<Thread> pending = pickNew(live(), before, self);
            if (pending.isEmpty()) {
                // 分组枚举可能截断/漏掉别组的线程: 收尾再全量核对一次(这一步贵, 所以只做一次)
                // Group enumeration can truncate or miss threads of other groups, so the tail
                // runs one full cross-check; that step is expensive, hence only once.
                List<Thread> all = new ArrayList<Thread>();
                try {
                    all.addAll(Thread.getAllStackTraces().keySet());
                } catch (Throwable ignore) {
                    return waited;
                }
                pending = pickNew(all, before, self);
                if (pending.isEmpty()) return waited;
            }
            boolean progressed = false;
            for (int i = 0; i < pending.size(); i++) {
                if (ProgramRun.isStopped()) return waited;
                Thread t = pending.get(i);
                try {
                    t.join(Math.max(1, pollMs));
                    progressed = true;
                } catch (InterruptedException ie) {
                    // 被中断: 不再等, 交回调用方。
                    // Interrupted: stop waiting and hand control back to the caller.
                    Thread.currentThread().interrupt();
                    return waited;
                }
            }
            if (progressed) waited = Math.max(waited, pending.size());
        }
    }
}
