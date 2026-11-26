package com.jide.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.lang.ecj.SymbolNavigation;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class SymbolNavigationAdapter extends BaseAdapter {
    private static final int TYPE_HEADER = 0;
    private static final int TYPE_LOCATION = 1;
    private static final class Entry {
        final String path;
        final SymbolNavigation.Location location;
        final boolean header;
        final int count;
        Entry(String path, int count) {
            this.path = path; this.location = null; this.header = true; this.count = count;
        }
        Entry(SymbolNavigation.Location location) {
            this.path = location.path; this.location = location; this.header = false;
            this.count = 0;
        }
    }
    private final Context context;
    private final List<Entry> entries;
    private final Map<String, String> sources;
    private final boolean dark;
    private final String projectRootPath;
    private final int countLabel;

    SymbolNavigationAdapter(Context context, List<SymbolNavigation.Location> locations,
            Map<String, String> sources, boolean dark) {
        this(context, locations, sources, dark, null, null, R.string.symbol_locations_count);
    }

    SymbolNavigationAdapter(Context context, List<SymbolNavigation.Location> locations,
            Map<String, String> sources, boolean dark, final String activePath,
            String projectRootPath) {
        this(context, locations, sources, dark, activePath, projectRootPath,
                R.string.symbol_usages_count);
    }

    private SymbolNavigationAdapter(Context context, List<SymbolNavigation.Location> locations,
            Map<String, String> sources, boolean dark, final String activePath,
            String projectRootPath, int countLabel) {
        this.context = context;
        ArrayList<SymbolNavigation.Location> sorted =
                new ArrayList<SymbolNavigation.Location>(locations);
        Collections.sort(sorted, new Comparator<SymbolNavigation.Location>() {
            public int compare(SymbolNavigation.Location a, SymbolNavigation.Location b) {
                if (!a.path.equals(b.path)) {
                    if (a.path.equals(activePath)) return -1;
                    if (b.path.equals(activePath)) return 1;
                }
                int path = a.path.compareTo(b.path);
                return path != 0 ? path : Integer.compare(a.offset, b.offset);
            }
        });
        this.entries = new ArrayList<Entry>();
        for (int first = 0; first < sorted.size();) {
            String path = sorted.get(first).path;
            int end = first + 1;
            while (end < sorted.size() && path.equals(sorted.get(end).path)) end++;
            entries.add(new Entry(path, end - first));
            for (int i = first; i < end; i++) entries.add(new Entry(sorted.get(i)));
            first = end;
        }
        this.sources = sources;
        this.dark = dark;
        this.projectRootPath = trimTrailingSeparators(projectRootPath);
        this.countLabel = countLabel;
    }

    public int getCount() { return entries.size(); }
    public SymbolNavigation.Location getItem(int position) {
        return getLocation(position);
    }
    public long getItemId(int position) { return position; }
    public int getViewTypeCount() { return 2; }
    public int getItemViewType(int position) {
        return entries.get(position).header ? TYPE_HEADER : TYPE_LOCATION;
    }
    public boolean areAllItemsEnabled() { return false; }
    public boolean isEnabled(int position) { return getLocation(position) != null; }
    SymbolNavigation.Location getLocation(int position) {
        if (position < 0 || position >= entries.size()) return null;
        return entries.get(position).location;
    }

    public View getView(int position, View row, ViewGroup parent) {
        Entry entry = entries.get(position);
        if (entry.header) {
            if (row == null || row.findViewById(R.id.symbol_group_name) == null) {
                row = LayoutInflater.from(context).inflate(
                        R.layout.item_symbol_navigation_header, parent, false);
            }
            TextView name = (TextView) row.findViewById(R.id.symbol_group_name);
            TextView path = (TextView) row.findViewById(R.id.symbol_group_path);
            TextView count = (TextView) row.findViewById(R.id.symbol_group_count);
            boolean currentBuffer = "<current>".equals(entry.path);
            name.setText(currentBuffer ? context.getString(R.string.symbol_current_file)
                    : new File(entry.path).getName());
            name.setTextColor(color(dark
                    ? R.color.symbol_usages_text_dark : R.color.symbol_usages_text));
            path.setText(directoryLabel(entry.path));
            path.setVisibility(currentBuffer ? View.GONE : View.VISIBLE);
            path.setTextColor(color(dark
                    ? R.color.symbol_usages_secondary_dark : R.color.symbol_usages_secondary));
            count.setText(context.getString(countLabel, entry.count));
            count.setTextColor(color(dark
                    ? R.color.symbol_usages_accent_dark : R.color.symbol_usages_accent));
            count.setBackgroundResource(dark
                    ? R.drawable.bg_symbol_usages_count_dark : R.drawable.bg_symbol_usages_count);
            row.findViewById(R.id.symbol_group_surface).setBackgroundResource(dark
                    ? R.drawable.bg_symbol_usages_group_dark : R.drawable.bg_symbol_usages_group);
            row.findViewById(R.id.symbol_group_accent).setBackgroundResource(dark
                    ? R.drawable.bg_symbol_usages_accent_top_dark
                    : R.drawable.bg_symbol_usages_accent_top);
            return row;
        }
        if (row == null || row.findViewById(R.id.symbol_result_label) == null) {
            row = LayoutInflater.from(context).inflate(
                    R.layout.item_symbol_navigation, parent, false);
        }
        SymbolNavigation.Location location = entry.location;
        String source = sources.get(location.path);
        if (source == null) source = "";
        int offset = Math.max(0, Math.min(location.offset, source.length()));
        int line = 1, start = 0;
        for (int i = 0; i < offset; i++) if (source.charAt(i) == '\n') { line++; start = i + 1; }
        int end = source.indexOf('\n', offset);
        if (end < 0) end = source.length();
        TextView title = (TextView) row.findViewById(R.id.symbol_result_label);
        TextView snippet = (TextView) row.findViewById(R.id.symbol_result_snippet);
        title.setText(context.getString(R.string.symbol_usages_location,
                line, offset - start + 1));
        title.setContentDescription(context.getString(R.string.symbol_location_short,
                line, offset - start + 1));
        snippet.setText(source.substring(start, end).trim());
        title.setTextColor(color(dark
                ? R.color.symbol_usages_secondary_dark : R.color.symbol_usages_secondary));
        snippet.setTextColor(color(dark
                ? R.color.symbol_usages_text_dark : R.color.symbol_usages_text));
        boolean lastInFile = position + 1 == entries.size() || entries.get(position + 1).header;
        row.setPadding(row.getPaddingLeft(), row.getPaddingTop(), row.getPaddingRight(),
                lastInFile ? dp(1) : 0);
        row.findViewById(R.id.symbol_result_surface).setBackgroundResource(lastInFile
                ? (dark ? R.drawable.bg_symbol_usages_row_bottom_dark
                        : R.drawable.bg_symbol_usages_row_bottom)
                : (dark ? R.drawable.bg_symbol_navigation_dark : R.drawable.bg_symbol_navigation));
        row.findViewById(R.id.symbol_result_accent).setBackgroundResource(lastInFile
                ? (dark ? R.drawable.bg_symbol_usages_accent_bottom_dark
                        : R.drawable.bg_symbol_usages_accent_bottom)
                : (dark ? R.color.symbol_usages_accent_dark : R.color.symbol_usages_accent));
        return row;
    }

    private String directoryLabel(String path) {
        String directory = new File(path).getParent();
        if (directory == null || directory.length() == 0) return ".";
        if (projectRootPath != null) {
            if (directory.equals(projectRootPath)) return ".";
            String prefix = projectRootPath.endsWith(File.separator)
                    ? projectRootPath : projectRootPath + File.separator;
            if (directory.startsWith(prefix)) return directory.substring(prefix.length());
        }
        return directory;
    }

    private static String trimTrailingSeparators(String path) {
        if (path == null || path.length() == 0) return null;
        while (path.length() > 1 && path.endsWith(File.separator)) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private int color(int resource) { return context.getResources().getColor(resource); }
}
