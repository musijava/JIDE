package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.project.ProjectDirectoryScope;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class ProjectDirectoryPicker {
    interface Callback { void selected(File directory); }

    private final Activity activity;
    private final Context context;
    private final ProjectDirectoryScope scope;
    private final boolean dark;
    private final TextView path;
    private final ListView list;
    private final DirectoryViewport viewport;
    private final ArrayAdapter<String> adapter;
    private final List<File> entries = new ArrayList<>();
    private File current;
    private File selected;
    private AlertDialog dialog;
    private boolean hasParent;

    static AlertDialog show(Activity activity, boolean dark, File project, File initial, Callback callback)
            throws IOException {
        ProjectDirectoryPicker picker = new ProjectDirectoryPicker(activity, dark, project, initial, callback);
        if (!activity.isFinishing() && !activity.isDestroyed()) picker.dialog.show();
        return picker.dialog;
    }

    private ProjectDirectoryPicker(Activity owner, boolean night, File project, File initial,
            Callback callback) throws IOException {
        activity = owner; dark = night; context = AppDialogs.context(owner, dark);
        scope = new ProjectDirectoryScope(project);
        selected = scope.directory(initial);
        current = selected == null ? null : scope.directory(selected.getParentFile());
        if (current == null) current = scope.root();
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(12), dp(4), dp(12), dp(8));
        path = new TextView(context); path.setTextSize(11);
        path.setTextColor(color(R.color.database_table_muted, R.color.database_table_muted_dark));
        path.setPadding(0, 0, 0, dp(6));
        body.addView(path, new LinearLayout.LayoutParams(-1, -2));
        viewport = new DirectoryViewport(context);
        list = new ListView(context); list.setDividerHeight(0);
        // ListView 会按下所在的行；只保留行自身的圆角水波纹，不再叠加第二个选择器。
        // ListView presses its row; keep only the row's rounded ripple, without a second selector.
        list.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setBackgroundColor(color(R.color.database_table_surface, R.color.database_table_surface_dark));
        adapter = new ArrayAdapter<String>(context, android.R.layout.simple_list_item_1) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                LinearLayout row;
                TextView name;
                CheckBox mark;
                if (recycled instanceof LinearLayout) {
                    row = (LinearLayout) recycled;
                    name = (TextView) row.getChildAt(0);
                    mark = (CheckBox) row.getChildAt(1);
                } else {
                    row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
                    name = new TextView(context); name.setTextSize(12); name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    name.setTextColor(color(R.color.database_table_text, R.color.database_table_text_dark));
                    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                    mark = selectionMark(); row.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
                }
                name.setText(getItem(position));
                row.setPadding(dp(8), 0, 0, 0);
                row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(32)));
                row.setBackgroundResource(dark ? R.drawable.bg_search_button_dark : R.drawable.bg_search_button);
                boolean parentRow = hasParent && position == 0;
                mark.setVisibility(parentRow ? View.GONE : View.VISIBLE);
                if (!parentRow) {
                    File directory = entries.get(position - (hasParent ? 1 : 0));
                    mark.setChecked(selected != null && selected.equals(scope.directory(directory)));
                    mark.setContentDescription(directory.getPath());
                    mark.setOnClickListener(view -> chooseDirectory(directory));
                } else mark.setOnClickListener(null);
                return row;
            }
        };
        list.setAdapter(adapter); viewport.addView(list, new FrameLayout.LayoutParams(-1, -1));
        TextView empty = new TextView(context); empty.setText(R.string.project_directory_empty);
        empty.setTextSize(12); empty.setGravity(Gravity.CENTER);
        empty.setTextColor(color(R.color.database_table_muted, R.color.database_table_muted_dark));
        viewport.addView(empty, new FrameLayout.LayoutParams(-1, -1)); list.setEmptyView(empty);
        body.addView(viewport, new LinearLayout.LayoutParams(-1, -2));
        list.setOnItemClickListener((parent, row, position, id) -> {
            browseDirectory(position);
        });
        dialog = AppDialogs.builder(activity, dark).setTitle(R.string.project_directory_title)
                .setView(body).setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok, null).create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> confirmSelection(callback));
            updateSelection();
        });
        refresh();
    }

    private void refresh() {
        hasParent = !current.equals(scope.root());
        String currentPath = current.getPath();
        path.setText(currentPath.endsWith(File.separator) ? currentPath : currentPath + File.separator);
        entries.clear(); entries.addAll(scope.children(current));
        adapter.clear();
        if (hasParent) adapter.add(activity.getString(R.string.project_directory_up));
        for (File file : entries) adapter.add(file.getName() + "/");
        updateSelection(); list.setSelection(0);
        viewport.setRowCount(adapter.getCount());
    }

    private CheckBox selectionMark() {
        CheckBox mark = new CheckBox(context);
        CompactChoiceStyle.apply(mark, dark);
        mark.setMinWidth(0); mark.setMinimumWidth(0);
        mark.setPadding(dp(5), 0, dp(5), 0);
        mark.setFocusable(false);
        return mark;
    }

    private void browseDirectory(int position) {
        if (activity.isFinishing() || activity.isDestroyed() || position < 0 || position >= adapter.getCount()) return;
        File next = hasParent && position == 0 ? current.getParentFile()
                : entries.get(position - (hasParent ? 1 : 0));
        File allowed = scope.directory(next);
        if (allowed != null) { current = allowed; refresh(); }
    }

    private void chooseDirectory(File directory) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        File allowed = scope.directory(directory);
        if (allowed == null) return;
        selected = allowed.equals(selected) ? null : allowed;
        updateSelection();
    }

    private void updateSelection() {
        if (selected != null && scope.directory(selected) == null) selected = null;
        adapter.notifyDataSetChanged();
        View confirm = dialog == null ? null : dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (confirm != null) confirm.setEnabled(selected != null);
    }

    private void confirmSelection(Callback callback) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        File allowed = scope.directory(selected);
        if (allowed == null) { updateSelection(); return; }
        callback.selected(allowed); dialog.dismiss();
    }

    /**
     * ListView 需要自然高度: 只写 MATCH_PARENT 会在 AT_MOST 的对话框里占满。
     * ListView needs a natural height: MATCH_PARENT alone fills an AT_MOST dialog.
     */
    private static final class DirectoryViewport extends FrameLayout {
        private int rowCount;
        DirectoryViewport(Context context) { super(context); }
        void setRowCount(int value) {
            rowCount = Math.max(0, value);
            requestLayout();
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            float density = getResources().getDisplayMetrics().density;
            int maximum = Math.max(1, Math.min(Math.round(240 * density),
                    getResources().getDisplayMetrics().heightPixels * 2 / 5));
            int natural = rowCount == 0 ? Math.round(64 * density)
                    : (int) Math.min((long) maximum, (long) rowCount * Math.round(32 * density));
            int height = resolveSize(Math.min(maximum, natural), heightSpec);
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    private int color(int light, int night) { return activity.getResources().getColor(dark ? night : light); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
}
