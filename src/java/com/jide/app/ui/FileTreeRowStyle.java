package com.jide.app.ui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.jide.app.R;
import com.jide.app.project.FileTreeOrder;
import com.jide.app.project.TabModel;

public final class FileTreeRowStyle {
    private FileTreeRowStyle() { }

    public static View inflate(Context context, ViewGroup parent) {
        return LayoutInflater.from(context).inflate(R.layout.item_file_row, parent, false);
    }

    public static void bind(View row, boolean dark, String name, boolean directory,
            boolean expanded, boolean hasChildren, int depth, boolean selected) {
        Resources resources = row.getResources();
        TextView title = (TextView) row.findViewById(R.id.row_name);
        ImageView mark = (ImageView) row.findViewById(R.id.row_mark);
        ImageView icon = (ImageView) row.findViewById(R.id.row_icon);
        row.setSelected(selected);
        row.setBackgroundResource(dark ? R.drawable.bg_tree_row_dark : R.drawable.bg_tree_row);
        int start = resources.getDimensionPixelSize(R.dimen.panel_row_pad_start)
                + FileTreeOrder.indentPx(depth, resources.getDimensionPixelSize(R.dimen.panel_indent));
        int end = Math.max(resources.getDimensionPixelSize(R.dimen.panel_row_pad_end),
                resources.getDimensionPixelSize(R.dimen.panel_grip_width));
        row.setPaddingRelative(start, 0, end, 0);
        title.setText(name);
        title.setTypeface(null, directory ? Typeface.BOLD : Typeface.NORMAL);
        title.setTextColor(resources.getColor(directory
                ? dark ? R.color.tree_dir_text_dark : R.color.tree_dir_text
                : dark ? R.color.tree_text_dark : R.color.tree_text));
        mark.setVisibility(directory && hasChildren ? View.VISIBLE : View.INVISIBLE);
        mark.setImageResource(R.drawable.ic_tree_arrow_right);
        mark.setRotation(directory && expanded ? 90f : 0f);
        icon.setImageResource(directory
                ? expanded ? R.drawable.ic_dir_open : R.drawable.ic_dir_closed : iconFor(name));
    }

    /**
     * 使用与编辑器页签和语言选择相同的扩展名规则。
     * Uses the same extension rules as editor tabs and language selection.
     */
    public static int iconFor(String fileName) {
        String extension = TabModel.extensionOf(fileName);
        if ("java".equals(extension)) return R.drawable.ic_file_java;
        if ("json".equals(extension) || "xml".equals(extension)) return R.drawable.ic_file_json;
        if ("md".equals(extension) || "txt".equals(extension)) return R.drawable.ic_file_text;
        if ("jar".equals(extension) || "class".equals(extension)) return R.drawable.ic_file_archive;
        return R.drawable.ic_file_generic;
    }
}
