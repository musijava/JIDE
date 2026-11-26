package com.jide.app.ui;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.RadioButton;
import android.widget.TextView;
import com.jide.app.R;

public final class ProjectConfigDialogTheme {
    private ProjectConfigDialogTheme() { }

    public static void apply(View root, boolean dark) {
        Resources resources = root.getResources();
        int text = resources.getColor(dark ? R.color.input_text_dark : R.color.input_text);
        int hint = resources.getColor(dark ? R.color.input_hint_dark : R.color.input_hint);
        int description = resources.getColor(dark ? R.color.settings_desc_dark : R.color.settings_desc);
        int accent = resources.getColor(R.color.accent);
        ColorStateList controls = new ColorStateList(new int[][] {
                new int[] {android.R.attr.state_checked}, new int[0]
        }, new int[] {accent, description});
        apply(root, dark, text, hint, description, controls);
    }

    private static void apply(View view, boolean dark, int text, int hint, int description,
            ColorStateList controls) {
        if (view instanceof EditText) {
            EditText input = (EditText) view;
            input.setTextColor(text);
            input.setHintTextColor(hint);
            input.setTextSize(12);
            input.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
            float density=input.getResources().getDisplayMetrics().density;
            int end = input.getId() == R.id.cfg_src || input.getId() == R.id.cfg_lib ? 36 : 8;
            input.setPaddingRelative(Math.round(8*density),Math.round(4*density),Math.round(end*density),Math.round(4*density));
            input.setIncludeFontPadding(true);input.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.START);
            input.setMinHeight(Math.round(34*density));input.setMinimumHeight(Math.round(34*density));
        } else if (view instanceof RadioButton) {
            RadioButton radio = (RadioButton) view;
            radio.setTextColor(text);
            radio.setTextSize(12);radio.setMinHeight(0);radio.setMinimumHeight(0);
            radio.setPadding(radio.getPaddingLeft(), 0, radio.getPaddingRight(), 0);
            radio.setButtonTintList(controls);
        } else if (view instanceof ImageButton) {
            ImageButton picker = (ImageButton) view;
            picker.setImageTintList(ColorStateList.valueOf(text));
            picker.setBackgroundResource(dark
                    ? R.drawable.bg_project_config_pick_dark : R.drawable.bg_project_config_pick);
            int inset = Math.round(6 * picker.getResources().getDisplayMetrics().density);
            picker.setPadding(inset, inset, inset, inset);
        } else if (view instanceof TextView) {
            ((TextView) view).setTextColor(description);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++)
                apply(group.getChildAt(index), dark, text, hint, description, controls);
        }
    }
}
