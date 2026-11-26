package com.jide.app.ui;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import com.jide.app.R;

final class OperationFailureSheet {
    static ProjectErrorsDialog show(final Activity activity, final boolean dark,
            String title, final String message) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        final ProjectErrorsDialog dialog = new ProjectErrorsDialog(activity, dark);
        dialog.setDiagnosticContentStyle();
        int textColor = activity.getResources().getColor(dark
                ? R.color.settings_title_dark : R.color.settings_title);
        TextView heading = (TextView) dialog.findViewById(R.id.project_errors_title);
        heading.setText(title);
        heading.setTextColor(textColor);
        dialog.findViewById(R.id.project_errors_grip).setBackgroundResource(dark
                ? R.drawable.bg_project_error_grip_dark : R.drawable.bg_project_error_grip);
        dialog.findViewById(R.id.project_errors_empty).setVisibility(View.GONE);
        ListView list = (ListView) dialog.findViewById(R.id.project_errors_list);
        list.setVisibility(View.VISIBLE);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return 1; }
            @Override public String getItem(int position) { return message; }
            @Override public long getItemId(int position) { return position; }
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return false; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView text = recycled instanceof TextView ? (TextView) recycled : new TextView(activity);
                int padding = Math.round(16 * activity.getResources().getDisplayMetrics().density);
                text.setPadding(padding, padding, padding, padding);
                text.setTextSize(12);
                text.setTextColor(activity.getResources().getColor(dark
                        ? R.color.settings_title_dark : R.color.settings_title));
                text.setText(message == null ? "" : message);
                text.setTextIsSelectable(true);
                return text;
            }
        });
        dialog.setCompactListHeight(Math.round(320 * activity.getResources().getDisplayMetrics().density));
        dialog.show();
        return dialog;
    }
}
