package com.jide.app.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toolbar;
import com.jide.app.R;
import com.jide.app.lang.jdt.JdtCompletionSettings;

public final class CompletionSettingsActivity extends Activity {
    public static final String KEY_ENGINE = "set_completion_engine";
    public static final String ENGINE_JDT = "jdt";
    public static final String ENGINE_CUSTOM = "custom";
    public static final String KEY_MATCH_MODE = "set_completion_match_mode";
    public static final String KEY_AUTO_IMPORT = "set_completion_auto_import";
    private static final String[] ENGINES = {ENGINE_JDT, ENGINE_CUSTOM};
    private static final String[] MODES = {JdtCompletionSettings.PREFIX,
            JdtCompletionSettings.SUBSTRING, JdtCompletionSettings.CAMEL, JdtCompletionSettings.SMART};
    private SharedPreferences preferences;
    private boolean dark;
    private TextView engineSummary, matchSummary;
    private View matchRow, autoImportRow;

    /**
     * 全新安装以及无法识别的已存取值都使用官方引擎。
     * New installations and unrecognized stored values use the official engine.
     */
    public static boolean usesOfficialEngine(SharedPreferences preferences) {
        return preferences == null
                || !ENGINE_CUSTOM.equals(preferences.getString(KEY_ENGINE, ENGINE_JDT));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        dark = preferences.getBoolean("set_dark", true);
        setContentView(R.layout.activity_settings);
        Toolbar toolbar = (Toolbar) findViewById(R.id.settings_toolbar);
        toolbar.setTitle(R.string.completion_settings_title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationOnClickListener(view -> finish());
        toolbar.setBackgroundColor(color(R.color.toolbar_bg_light, R.color.toolbar_bg_dark));
        toolbar.setTitleTextColor(color(R.color.settings_title, R.color.settings_title_dark));
        if (toolbar.getNavigationIcon() != null)
            toolbar.getNavigationIcon().setTint(color(R.color.icon_light, R.color.icon_dark));
        IconButtonStyle.bindToolbar(toolbar, dark);
        ToolbarTheme.applyStatusBar(this, dark);
        ToolbarTheme.applyNavigationBar(this, dark);
        findViewById(R.id.root).setBackgroundColor(color(R.color.settings_bg, R.color.window_bg_dark));
        findViewById(R.id.settings_shadow).setBackgroundResource(dark
                ? R.drawable.bg_tab_bar_shadow_dark : R.drawable.bg_tab_bar_shadow);
        LinearLayout rows = (LinearLayout) findViewById(R.id.settings_rows);
        rows.setSaveFromParentEnabled(false);
        LayoutInflater inflater = LayoutInflater.from(this);
        addSwitch(inflater, rows, "set_completion", R.string.set_completion, true);
        View engine = row(inflater, rows, R.string.completion_engine);
        engine.setTag(KEY_ENGINE);
        engine.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        engineSummary = (TextView) engine.findViewById(R.id.setting_desc);
        engineSummary.setVisibility(View.VISIBLE);
        engine.setOnClickListener(view -> chooseEngine());
        matchRow = row(inflater, rows, R.string.completion_match_mode);
        matchRow.setTag(KEY_MATCH_MODE);
        matchRow.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        matchSummary = (TextView) matchRow.findViewById(R.id.setting_desc);
        matchSummary.setVisibility(View.VISIBLE);
        matchRow.setOnClickListener(view -> chooseMatchMode());
        addSwitch(inflater, rows, "set_case_sensitive", R.string.set_case_sensitive, false);
        autoImportRow = addSwitch(inflater, rows, KEY_AUTO_IMPORT, R.string.completion_auto_import, true);
        updateEngineOptions();
        addSwitch(inflater, rows, "set_enter_confirm", R.string.set_enter_confirm, true);
        addSwitch(inflater, rows, "set_popup_wide", R.string.set_popup_wide, false);
        addSwitch(inflater, rows, "set_param_info", R.string.set_param_info, true);
        View inline = row(inflater, rows, R.string.inline_settings_title);
        inline.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        inline.setOnClickListener(view -> startActivity(new Intent(this, InlineCompletionSettingsActivity.class)));
    }

    private View row(LayoutInflater inflater, LinearLayout rows, int title) {
        View row = inflater.inflate(R.layout.item_settings_row, rows, false);
        TextView label = (TextView) row.findViewById(R.id.setting_title);
        label.setText(title);
        label.setTextColor(color(R.color.settings_title, R.color.settings_title_dark));
        TextView description = (TextView) row.findViewById(R.id.setting_desc);
        description.setVisibility(View.GONE);
        description.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
        row.findViewById(R.id.setting_stepper).setVisibility(View.GONE);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(color(R.color.settings_row_bg, R.color.settings_row_bg_dark));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(
                color(R.color.icon_ripple, R.color.icon_ripple_dark)), surface, null));
        row.setClickable(true);
        row.setFocusable(true);
        rows.addView(row);
        return row;
    }

    private View addSwitch(LayoutInflater inflater, LinearLayout rows, String key, int title,
            boolean defaultValue) {
        View row = row(inflater, rows, title);
        row.setTag(key);
        Switch control = (Switch) row.findViewById(R.id.setting_switch);
        control.setChecked(preferences.getBoolean(key, defaultValue));
        control.setOnCheckedChangeListener((button, checked) ->
                preferences.edit().putBoolean(key, checked).apply());
        row.setOnClickListener(view -> control.setChecked(!control.isChecked()));
        return row;
    }

    private int selectedEngine() {
        return usesOfficialEngine(preferences) ? 0 : 1;
    }

    private void chooseEngine() {
        android.content.Context context = dark
                ? new android.view.ContextThemeWrapper(this, R.style.AppThemeDark) : this;
        AppDialogs.builder(context).setTitle(R.string.completion_engine)
                .setSingleChoiceItems(R.array.completion_engines, selectedEngine(), (dialog, which) -> {
                    if (which < 0 || which >= ENGINES.length) return;
                    preferences.edit().putString(KEY_ENGINE, ENGINES[which]).apply();
                    updateEngineOptions();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private void updateEngineOptions() {
        engineSummary.setText(getResources().getStringArray(R.array.completion_engines)[selectedEngine()]);
        updateMatchSummary();
    }

    private int selectedMode() {
        String mode = JdtCompletionSettings.normalize(preferences.getString(KEY_MATCH_MODE, JdtCompletionSettings.PREFIX));
        for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(mode)) return i;
        return 0;
    }

    private void updateMatchSummary() {
        String[] labels = getResources().getStringArray(R.array.completion_match_modes);
        int selected = selectedMode();
        matchSummary.setText(labels[selected]);
    }

    private void chooseMatchMode() {
        android.content.Context context = dark
                ? new android.view.ContextThemeWrapper(this, R.style.AppThemeDark) : this;
        AppDialogs.builder(context).setTitle(R.string.completion_match_mode)
                .setSingleChoiceItems(R.array.completion_match_modes, selectedMode(), (dialog, which) -> {
                    if (which < 0 || which >= MODES.length) return;
                    preferences.edit().putString(KEY_MATCH_MODE, MODES[which]).apply();
                    updateMatchSummary();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private int color(int light, int darkColor) { return getResources().getColor(dark ? darkColor : light); }
}
