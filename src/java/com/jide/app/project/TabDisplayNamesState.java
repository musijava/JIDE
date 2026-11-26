package com.jide.app.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class TabDisplayNamesState<T> {
    public interface Calculator<T> {
        Map<TabModel.Tab<T>, String> prefixes(List<TabModel.Tab<T>> tabs,
                String sourceRoot, String projectRoot);
    }

    private final Calculator<T> calculator;
    private Map<TabModel.Tab<T>, Entry> entries = new IdentityHashMap<TabModel.Tab<T>, Entry>();
    private String sourceRoot, projectRoot;

    public TabDisplayNamesState(Calculator<T> calculator) {
        if (calculator == null) throw new IllegalArgumentException("Missing tab prefix calculator");
        this.calculator = calculator;
    }

    /**
     * 关闭/重排标签与普通刷新只保留当前快照。
     * 新增标识或路径变化会重算上下文，在最新候选为空时保留未变标签的非空前缀。
     * 根目录变化会使本状态的各前缀失效；文件与数据库文档由调用方分别持有状态。
     * Closing/reordering tabs and ordinary refreshes only retain the current snapshot.
     * New identities or changed paths recalculate context, preserving an unchanged tab's
     * nonempty prefix when its latest candidate is empty. Root changes invalidate this
     * state's prefixes; callers use separate states for file and database documents.
     */
    public Map<TabModel.Tab<T>, String> update(List<TabModel.Tab<T>> tabs,
            String sourceRoot, String projectRoot) {
        boolean rootsChanged = !same(this.sourceRoot, sourceRoot) || !same(this.projectRoot, projectRoot);
        boolean recalculate = false;
        Map<TabModel.Tab<T>, Entry> next = new IdentityHashMap<TabModel.Tab<T>, Entry>();
        List<TabModel.Tab<T>> live = new ArrayList<TabModel.Tab<T>>();
        if (tabs != null) for (TabModel.Tab<T> tab : tabs) {
            if (tab == null || next.containsKey(tab)) continue;
            Entry previous = entries.get(tab);
            boolean changed = rootsChanged || previous == null || !same(previous.path, tab.path);
            next.put(tab, new Entry(tab.path, changed ? "" : previous.prefix));
            live.add(tab);
            recalculate |= changed;
        }
        if (recalculate) {
            Map<TabModel.Tab<T>, String> calculated = calculator.prefixes(live, sourceRoot, projectRoot);
            for (TabModel.Tab<T> tab : live) {
                String prefix = calculated.get(tab);
                if (prefix != null && prefix.length() != 0) next.get(tab).prefix = prefix;
            }
        }
        Map<TabModel.Tab<T>, String> result = new IdentityHashMap<TabModel.Tab<T>, String>();
        for (Map.Entry<TabModel.Tab<T>, Entry> entry : next.entrySet())
            result.put(entry.getKey(), entry.getValue().prefix);
        this.entries = next;
        this.sourceRoot = sourceRoot;
        this.projectRoot = projectRoot;
        return Collections.unmodifiableMap(result);
    }

    private static boolean same(String first, String second) {
        return first == null ? second == null : first.equals(second);
    }

    private static final class Entry {
        final String path;
        String prefix;
        Entry(String path, String prefix) { this.path = path; this.prefix = prefix; }
    }
}
