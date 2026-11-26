package com.jide.app.editor;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.jide.app.R;

public final class SelectionActionBar {
    public interface Listener { void onAction(int action, View view); }
    private final Context context;
    private final LinearLayout row;
    private final PopupWindow popup;
    private final TextView[] buttons;
    private final int height;
    private int theme = -1;

    public SelectionActionBar(Context context, int[] labels, int moreIndex, final Listener listener) {
        this.context = context;
        View content = LayoutInflater.from(context).inflate(R.layout.editor_selection_actions, null);
        row = (LinearLayout) content.findViewById(R.id.selection_actions_row);
        buttons = new TextView[labels.length];
        float density = context.getResources().getDisplayMetrics().density;
        height = Math.round(40f * density);
        TypedValue ripple = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        for (int i = 0; i < labels.length; i++) {
            final int action = i;
            boolean more = i == moreIndex;
            TextView button = new TextView(context);
            button.setText(labels[i]); button.setTextSize(more ? 20f : 13f);
            button.setGravity(Gravity.CENTER); button.setSingleLine(true);
            button.setIncludeFontPadding(!more);
            if (more) button.setTranslationY(-0.5f * density);
            int padding = Math.round((more ? 10f : 12f) * density);
            button.setPadding(padding, 0, padding, 0);
            if (ripple.resourceId != 0) button.setBackgroundResource(ripple.resourceId);
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { listener.onAction(action, view); }
            });
            buttons[i] = button;
            row.addView(button, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        popup = new PopupWindow(content, ViewGroup.LayoutParams.WRAP_CONTENT, height, false);
        popup.setOutsideTouchable(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setElevation(4f * density);
    }

    public LinearLayout row() { return row; }
    public PopupWindow popup() { return popup; }
    public TextView[] buttons() { return buttons; }
    public int height() { return height; }

    public void applyTheme(boolean dark) {
        int next = dark ? 1 : 0;
        if (theme == next) return;
        popup.setBackgroundDrawable(context.getDrawable(dark
                ? R.drawable.bg_selection_actions_dark : R.drawable.bg_selection_actions));
        int color = context.getResources().getColor(dark ? R.color.settings_title_dark : R.color.settings_title);
        for (TextView button : buttons) button.setTextColor(color);
        theme = next;
    }
}
