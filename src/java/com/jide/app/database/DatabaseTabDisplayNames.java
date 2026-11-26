package com.jide.app.database;

import com.jide.app.project.TabModel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DatabaseTabDisplayNames {
    private DatabaseTabDisplayNames() { }

    /**
     * 返回不可变的标识快照；已有标题与文档键保持不变。
     * Returns an immutable identity snapshot; existing titles and document keys stay unchanged.
     */
    public static <T> Map<TabModel.Tab<T>, String> prefixes(List<TabModel.Tab<T>> tabs) {
        Map<TabModel.Tab<T>, String> result = new IdentityHashMap<TabModel.Tab<T>, String>();
        if (tabs == null) return Collections.unmodifiableMap(result);
        Map<String, Map<String, List<Location<T>>>> sources =
                new LinkedHashMap<String, Map<String, List<Location<T>>>>();
        for (TabModel.Tab<T> tab : tabs) {
            if (tab == null) continue;
            result.put(tab, "");
            DatabaseDocumentKey.Parsed key;
            try { key = DatabaseDocumentKey.parse(tab.path); }
            catch (IllegalArgumentException invalid) { continue; }
            if (key.kind != DatabaseDocumentKey.Kind.TABLE) continue;
            String owner = hasText(key.catalog) ? key.catalog : key.schema;
            if (!hasText(owner)) continue;
            Map<String, List<Location<T>>> tables = sources.get(key.profileId);
            if (tables == null) {
                tables = new LinkedHashMap<String, List<Location<T>>>();
                sources.put(key.profileId, tables);
            }
            List<Location<T>> group = tables.get(key.table);
            if (group == null) {
                group = new ArrayList<Location<T>>();
                tables.put(key.table, group);
            }
            group.add(new Location<T>(tab, owner));
        }
        for (Map<String, List<Location<T>>> tables : sources.values()) {
            for (List<Location<T>> group : tables.values()) {
                Set<String> owners = new HashSet<String>();
                for (Location<T> table : group) owners.add(table.owner);
                if (owners.size() < 2) continue;
                for (Location<T> table : group) result.put(table.tab, table.owner + "/");
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static boolean hasText(String value) { return value != null && value.length() != 0; }

    private static final class Location<T> {
        final TabModel.Tab<T> tab;
        final String owner;
        Location(TabModel.Tab<T> tab, String owner) { this.tab = tab; this.owner = owner; }
    }
}
