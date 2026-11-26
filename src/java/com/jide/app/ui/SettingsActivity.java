package com.jide.app.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.jide.app.R;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public final class SettingsActivity extends Activity {

    /**
     * 一项设置: 开关型 / 数值型 / 动作型
     * One setting: toggle, number or action.
     */
    private static final class Spec {
        final String key;
        final int titleRes, descRes;
        final boolean number;
        final int min, max, step, def;
        Spec(String key, int titleRes, int descRes, boolean number, int min, int max, int step, int def) {
            this.key = key; this.titleRes = titleRes; this.descRes = descRes;
            this.number = number; this.min = min; this.max = max; this.step = step; this.def = def;
        }
    }

    static final String EXTRA_HIGHLIGHT_CONFIG = "highlight_config_json";
    private static final String STATE_HIGHLIGHT_CONFIG = "selected_highlight_config";
    private static final int REQ_PICK_HIGHLIGHT_CONFIG = 100;
    private static final int MAX_CONFIG_BYTES = 256 * 1024;
    private static final String KEY_QUICK_KEYS = "set_quick_keys";
    private static final String KEY_SIDEBAR_ENTRY_OPPOSITE = "sidebar.entry_opposite";
    static final String KEY_PRESERVE_VARIABLE_NAMES = "set_preserve_variable_names";
    private String mSelectedConfigJson;

    private final Spec[] mSpecs = {
        new Spec("set_dark", R.string.set_dark, 0, false, 0, 0, 0, 1),
        new Spec("set_auto_save_background", R.string.set_auto_save_background, 0,
                false, 0, 0, 0, 0),
        new Spec("set_auto_save_interval_seconds", R.string.set_auto_save_interval,
                R.string.set_auto_save_interval_desc, true, 0, 60, 1, 0),
        new Spec("set_use_tabs", R.string.set_use_tabs, 0, false, 0, 0, 0, 0),
        new Spec("set_tab_size", R.string.set_tab_size, 0,
                true, 1, 16, 1, 4),
        new Spec("set_folding", R.string.set_folding, 0, false, 0, 0, 0, 1),
        new Spec("set_block_guides", R.string.set_block_guides, 0, false, 0, 0, 0, 1),
        new Spec("set_block_guide_min_lines", R.string.set_block_guide_min_lines,
                R.string.set_block_guide_min_lines_desc, true, 3, Integer.MAX_VALUE, 1, 3),
        new Spec("set_gutter", R.string.set_gutter, 0, false, 0, 0, 0, 1),
        new Spec("set_diag_scroll", R.string.set_diag_scroll, 0,
                false, 0, 0, 0, 1),
        new Spec("set_system_scroll_inertia", R.string.set_scroll_mode, 0,
                false, 0, 0, 0, 0),
        new Spec("set_scroll_inertia", R.string.set_scroll_inertia, R.string.set_scroll_inertia_desc,
                true, 0, 200, 10, 100),
        new Spec("set_scroll_deceleration", R.string.set_scroll_deceleration, R.string.set_scroll_deceleration_desc,
                true, 100, 5000, 100, 500),
        new Spec(KEY_PRESERVE_VARIABLE_NAMES, R.string.set_preserve_variable_names, 0,
                false, 0, 0, 0, 0),
        new Spec("set_diagnostics", R.string.set_diagnostics, 0,
                false, 0, 0, 0, 1),
        new Spec("set_method_usage_analysis", R.string.set_method_usage_analysis, 0,
                false, 0, 0, 0, 1),
        new Spec("set_unused_member_highlight", R.string.set_unused_member_highlight, 0,
                false, 0, 0, 0, 1),
        new Spec("set_warnings", R.string.set_warnings, 0,
                false, 0, 0, 0, 1),
        new Spec("set_show_diagnostic_status", R.string.set_show_diagnostic_status,
                0, false, 0, 0, 0, 1),
    };

    /**
     * 设置页内直接处理的动作行。
     * Action row handled inside the settings page.
     */
    private final Spec[] mActions = {
        new Spec("act_import_config", R.string.act_import_config, 0, false, 0, 0, 0, 0),
        new Spec("act_quick_keys", R.string.set_quick_keys, 0, false, 0, 0, 0, 0),
        new Spec("act_formatter_config", R.string.formatter_settings_title, 0,
                false, 0, 0, 0, 0),
        new Spec("act_completion_config", R.string.completion_settings_title, 0,
                false, 0, 0, 0, 0),
    };

    private SharedPreferences mPrefs;
    private android.app.AlertDialog mNumberDialog;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        mPrefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        if (savedInstanceState != null) {
            mSelectedConfigJson = savedInstanceState.getString(STATE_HIGHLIGHT_CONFIG);
            updateResult();
        }
        LinearLayout rows = (LinearLayout) findViewById(R.id.settings_rows);
        // 重复的行 ID 不能把一个 Switch 的选中态回填到每一项设置上。
        // Repeated row IDs must not restore one Switch's checked state into every preference.
        // 这些值由偏好设置管理; 同时忽略旧版本遗留的冲突层级状态。
        // Preferences own these values; also ignore colliding hierarchy state from older versions.
        rows.setSaveFromParentEnabled(false);
        LayoutInflater inflater = LayoutInflater.from(this);
        int[] groups = {R.string.settings_group_appearance, R.string.settings_group_editing,
                R.string.settings_group_completion, R.string.settings_group_compilation,
                R.string.settings_group_diagnostics};
        for (int group = 0; group < groups.length; group++) {
            addGroupHeader(inflater, rows, groups[group]);
            for (Spec spec : mSpecs) if (groupOf(spec.key) == group) addRow(inflater, rows, spec);
            for (Spec spec : mActions) if (groupOf(spec.key) == group) addActionRow(inflater, rows, spec);
            if (group == 0) addSidebarPlacementRow(inflater, rows);
        }
        updateDiagnosticDependencies();
        updateScrollDependencies();
        android.widget.Toolbar tb = (android.widget.Toolbar) findViewById(R.id.settings_toolbar);
        tb.setNavigationIcon(R.drawable.ic_back);   // 返回箭头 / Back arrow.
        tb.setNavigationOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        tb.setTitle(R.string.action_settings);
        // 放在最后: 先设好导航图标/标题, applyTheme 才能给它们着色(否则返回箭头不变色)
        // Keep last: set the nav icon and title first, else the back arrow stays untinted.
        applyTheme();
    }

    private int groupOf(String key) {
        if ("set_dark".equals(key) || "set_gutter".equals(key)
                || "act_import_config".equals(key)) return 0;
        if ("set_use_tabs".equals(key) || "set_tab_size".equals(key)
                || "set_auto_save_background".equals(key)
                || "set_auto_save_interval_seconds".equals(key)
                || "set_folding".equals(key) || "set_block_guides".equals(key)
                || "set_block_guide_min_lines".equals(key)
                || "set_diag_scroll".equals(key)
                || "set_system_scroll_inertia".equals(key)
                || "set_scroll_inertia".equals(key) || "set_scroll_deceleration".equals(key)
                || "act_quick_keys".equals(key) || "act_formatter_config".equals(key)) return 1;
        if (KEY_PRESERVE_VARIABLE_NAMES.equals(key)) return 3;
        if ("set_diagnostics".equals(key) || "set_method_usage_analysis".equals(key)
                || "set_unused_member_highlight".equals(key)
                || "set_warnings".equals(key)
                || "set_show_diagnostic_status".equals(key)) return 4;
        return 2;
    }

    /**
     * 分类标题与设置行分开，主题切换时保持层次。
     * Group headers are separate from setting rows so the hierarchy survives theme changes.
     */
    private void addGroupHeader(LayoutInflater inflater, LinearLayout parent, int titleRes) {
        View row = inflater.inflate(R.layout.item_settings_group, parent, false);
        TextView title = (TextView) row.findViewById(R.id.setting_title);
        title.setText(titleRes);
        row.setTag("settings_group");
        parent.addView(row);
    }

    /**
     * 动作留在设置页执行，不结束当前 Activity。
     * Actions run on the settings page and do not finish the current Activity.
     */
    private void addActionRow(LayoutInflater inflater, LinearLayout parent, final Spec spec) {
        View row = inflater.inflate(R.layout.item_settings_row, parent, false);
        ((TextView) row.findViewById(R.id.setting_title)).setText(spec.titleRes);
        TextView desc = (TextView) row.findViewById(R.id.setting_desc);
        if (spec.descRes != 0) {
            desc.setText(spec.descRes);
            desc.setVisibility(View.VISIBLE);
        }
        row.setTag("settings_action");
        row.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        row.findViewById(R.id.setting_stepper).setVisibility(View.GONE);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackgroundResource(R.drawable.bg_toolbar_button);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if ("act_quick_keys".equals(spec.key)) askQuickKeys();
                else if ("act_import_config".equals(spec.key)) importConfig();
                else if ("act_formatter_config".equals(spec.key))
                    startActivity(new Intent(SettingsActivity.this, FormatterSettingsActivity.class));
                else if ("act_completion_config".equals(spec.key))
                    startActivity(new Intent(SettingsActivity.this, CompletionSettingsActivity.class));
            }
        });
        parent.addView(row);
    }

    private void askQuickKeys() {
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_text_input, null, false);
        final android.widget.EditText input =
                (android.widget.EditText) content.findViewById(R.id.dialog_input);
        input.setText(QuickKeys.editableText(mPrefs.getString(KEY_QUICK_KEYS, null)));
        boolean dark = mPrefs.getBoolean("set_dark", true);
        input.setTextColor(getResources().getColor(dark ? R.color.input_text_dark : R.color.input_text));
        input.setHintTextColor(getResources().getColor(dark ? R.color.input_hint_dark : R.color.input_hint));
        input.setBackgroundResource(dark?R.drawable.bg_app_dialog_input_dark:R.drawable.bg_app_dialog_input);
        android.content.Context ctx = dark
                ? new android.view.ContextThemeWrapper(this, R.style.AppThemeDark) : this;
        AppDialogs.builder(ctx)
                .setTitle(R.string.dlg_quick_keys)
                .setMessage(R.string.dlg_quick_keys_msg)
                .setView(content)
                .setPositiveButton(R.string.action_save, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        mPrefs.edit().putString(KEY_QUICK_KEYS,
                                QuickKeys.editableText(input.getText().toString())).apply();
                    }
                })
                .setNeutralButton(R.string.action_reset_default, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        mPrefs.edit().remove(KEY_QUICK_KEYS).apply();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void addSidebarPlacementRow(LayoutInflater inflater, LinearLayout parent) {
        View row = inflater.inflate(R.layout.item_settings_row, parent, false);
        ((TextView) row.findViewById(R.id.setting_title)).setText(R.string.set_sidebar_placement);
        final TextView desc = (TextView) row.findViewById(R.id.setting_desc);
        updateSidebarPlacementSummary(desc);
        desc.setVisibility(View.VISIBLE);
        row.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        row.findViewById(R.id.setting_stepper).setVisibility(View.GONE);
        row.setTag("settings_action");
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { askSidebarPlacement(desc); }
        });
        parent.addView(row);
    }

    private void updateSidebarPlacementSummary(TextView desc) {
        desc.setText(mPrefs.getBoolean(KEY_SIDEBAR_ENTRY_OPPOSITE, true)
                ? R.string.sidebar_placement_opposite : R.string.sidebar_placement_same);
    }

    private void askSidebarPlacement(final TextView desc) {
        boolean dark = mPrefs.getBoolean("set_dark", true);
        android.content.Context context = dark
                ? new android.view.ContextThemeWrapper(this, R.style.AppThemeDark) : this;
        AppDialogs.builder(context)
                .setTitle(R.string.set_sidebar_placement)
                .setSingleChoiceItems(R.array.sidebar_placement_options,
                        mPrefs.getBoolean(KEY_SIDEBAR_ENTRY_OPPOSITE, true) ? 0 : 1,
                        new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dialog, int which) {
                        mPrefs.edit().putBoolean(KEY_SIDEBAR_ENTRY_OPPOSITE, which == 0).apply();
                        updateSidebarPlacementSummary(desc);
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void importConfig() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_PICK_HIGHLIGHT_CONFIG);
        } catch (Throwable e) {
            AppToast.show(this, R.string.picker_failed, AppToast.LENGTH_SHORT);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_HIGHLIGHT_CONFIG || resultCode != RESULT_OK
                || data == null || data.getData() == null) return;
        try (InputStream input = getContentResolver().openInputStream(data.getData());
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new java.io.IOException("empty document");
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (output.size() + n > MAX_CONFIG_BYTES) {
                    AppToast.show(this, R.string.config_too_large, AppToast.LENGTH_SHORT);
                    return;
                }
                output.write(buffer, 0, n);
            }
            String json = output.toString("UTF-8");
            new org.json.JSONObject(json);
            mSelectedConfigJson = json;
            updateResult();
            AppToast.show(this, R.string.config_selected, AppToast.LENGTH_SHORT);
        } catch (org.json.JSONException e) {
            AppToast.show(this, R.string.config_failed, AppToast.LENGTH_SHORT);
        } catch (Exception e) {
            AppToast.show(this, R.string.config_read_failed, AppToast.LENGTH_SHORT);
        }
    }

    private void updateResult() {
        if (mSelectedConfigJson == null) return;
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_HIGHLIGHT_CONFIG, mSelectedConfigJson));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(STATE_HIGHLIGHT_CONFIG, mSelectedConfigJson);
        super.onSaveInstanceState(state);
    }

    private void addRow(LayoutInflater inflater, LinearLayout parent, final Spec spec) {
        boolean numberEditor = spec.number && !"set_tab_size".equals(spec.key);
        View row = inflater.inflate(numberEditor ? R.layout.item_settings_number : R.layout.item_settings_row,
                parent, false);
        row.setTag(spec.key);
        ((TextView) row.findViewById(R.id.setting_title)).setText(spec.titleRes);
        TextView desc = (TextView) row.findViewById(R.id.setting_desc);
        if (spec.descRes != 0) {
            desc.setText(spec.descRes);
            desc.setVisibility(View.VISIBLE);
        }
        if ("set_system_scroll_inertia".equals(spec.key)) {
            row.setTag("settings_action");
            row.findViewById(R.id.setting_switch).setVisibility(View.GONE);
            row.findViewById(R.id.setting_stepper).setVisibility(View.GONE);
            updateScrollModeSummary(desc);
            desc.setVisibility(View.VISIBLE);
            row.setClickable(true);
            row.setFocusable(true);
            row.setBackgroundResource(R.drawable.bg_toolbar_button);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { askScrollMode(desc); }
            });
        } else if (numberEditor) {
            final TextView value = (TextView) row.findViewById(R.id.setting_value);
            value.setText(buildValue(spec, readNumber(spec)));
        } else if (spec.number) {
            final TextView value = (TextView) row.findViewById(R.id.setting_value);
            row.findViewById(R.id.setting_switch).setVisibility(View.GONE);
            row.findViewById(R.id.setting_stepper).setVisibility(View.VISIBLE);
            value.setText(buildValue(spec, readNumber(spec)));
            row.findViewById(R.id.setting_plus).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int next = Math.min(spec.max, readNumber(spec) + spec.step);
                    write(spec, next);
                    value.setText(buildValue(spec, next));
                }
            });
            row.findViewById(R.id.setting_minus).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int next = Math.max(spec.min, readNumber(spec) - spec.step);
                    write(spec, next);
                    value.setText(buildValue(spec, next));
                }
            });
        } else {
            android.widget.Switch sw = (android.widget.Switch) row.findViewById(R.id.setting_switch);
            row.findViewById(R.id.setting_stepper).setVisibility(View.GONE);
            sw.setChecked(mPrefs.getBoolean(spec.key, spec.def != 0));
            sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                    mPrefs.edit().putBoolean(spec.key, on).apply();
                    if ("set_diagnostics".equals(spec.key)) updateDiagnosticDependencies();
                    applyTheme();   // 切主题立刻生效 / Theme changes take effect at once.
                }
            });
        }
        if (spec.number) {
            View target = numberEditor ? row : row.findViewById(R.id.setting_value);
            target.setFocusable(true);
            target.setOnClickListener(view -> {
                if (row.isEnabled() && view.isEnabled()) showNumberEditor(spec, row);
            });
        }
        parent.addView(row);
    }

    private String numberRangeMessage(Spec spec) {
        return spec.max == Integer.MAX_VALUE
                ? getString(R.string.setting_integer_minimum, spec.min)
                : getString(R.string.setting_integer_range, spec.min, spec.max);
    }

    private void showNumberEditor(final Spec spec, final View row) {
        if (isFinishing() || isDestroyed() || !row.isEnabled()) return;
        if (mNumberDialog != null) mNumberDialog.dismiss();
        boolean dark = mPrefs.getBoolean("set_dark", true);
        View content = LayoutInflater.from(AppDialogs.context(this, dark))
                .inflate(R.layout.dialog_settings_number, null, false);
        TextView range = (TextView) content.findViewById(R.id.dialog_number_range);
        range.setText(numberRangeMessage(spec));
        range.setTextColor(getResources().getColor(dark ? R.color.input_hint_dark : R.color.input_hint));
        final android.widget.EditText input = (android.widget.EditText) content.findViewById(R.id.dialog_input);
        input.setTextColor(getResources().getColor(dark ? R.color.input_text_dark : R.color.input_text));
        input.setHintTextColor(getResources().getColor(dark ? R.color.input_hint_dark : R.color.input_hint));
        input.setBackgroundResource(dark ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(readNumber(spec)));
        input.selectAll();
        input.requestFocus();
        final android.app.AlertDialog dialog = AppDialogs.builder(this, dark).setTitle(spec.titleRes)
                .setView(content)
                .setPositiveButton(R.string.action_save, null).setNegativeButton(R.string.action_cancel, null).create();
        mNumberDialog = dialog;
        dialog.setOnDismissListener(owner -> { if (mNumberDialog == dialog) mNumberDialog = null; });
        dialog.setOnShowListener(owner -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    if (saveNumberInput(spec, row, input.getText().toString())) dialog.dismiss();
                }));
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private boolean saveNumberInput(Spec spec, View row, String text) {
        if (isFinishing() || isDestroyed() || !row.isEnabled()) return false;
        final int next;
        try {
            next = Integer.parseInt(text.trim());
            if (next < spec.min || next > spec.max) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            AppToast.show(this, numberRangeMessage(spec), AppToast.LENGTH_SHORT);
            return false;
        }
        if (mPrefs.getInt(spec.key, spec.def) != next) write(spec, next);
        ((TextView) row.findViewById(R.id.setting_value)).setText(buildValue(spec, next));
        return true;
    }

    @Override protected void onDestroy() {
        if (mNumberDialog != null) mNumberDialog.dismiss();
        super.onDestroy();
    }

    private void updateScrollModeSummary(TextView desc) {
        desc.setText(mPrefs.getBoolean("set_system_scroll_inertia", false)
                ? R.string.scroll_mode_system : R.string.scroll_mode_constant);
    }

    private void askScrollMode(final TextView desc) {
        boolean dark = mPrefs.getBoolean("set_dark", true);
        android.content.Context context = dark
                ? new android.view.ContextThemeWrapper(this, R.style.AppThemeDark) : this;
        AppDialogs.builder(context)
                .setTitle(R.string.set_scroll_mode)
                .setSingleChoiceItems(R.array.scroll_mode_options,
                        mPrefs.getBoolean("set_system_scroll_inertia", false) ? 1 : 0,
                        new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dialog, int which) {
                        mPrefs.edit().putBoolean("set_system_scroll_inertia", which == 1).apply();
                        updateScrollModeSummary(desc);
                        updateScrollDependencies();
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * 系统惯性模式下保留已保存的固定减速度，以便切回时直接可用。
     * System inertia keeps the stored constant deceleration available for switching back.
     */
    private void updateScrollDependencies() {
        boolean enabled = !mPrefs.getBoolean("set_system_scroll_inertia", false);
        LinearLayout rows = (LinearLayout) findViewById(R.id.settings_rows);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (!"set_scroll_deceleration".equals(row.getTag())) continue;
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : .45f);
            row.findViewById(R.id.setting_value).setEnabled(enabled);
        }
    }

    /**
     * 关闭诊断只暂停其选项，不改变已保存的选择。
     * Disabling diagnostics suspends its options without changing the saved choices.
     */
    private void updateDiagnosticDependencies() {
        boolean enabled = mPrefs.getBoolean("set_diagnostics", true);
        LinearLayout rows = (LinearLayout) findViewById(R.id.settings_rows);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (!"set_warnings".equals(row.getTag())
                    && !"set_show_diagnostic_status".equals(row.getTag())) continue;
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : .45f);
            row.findViewById(R.id.setting_switch).setEnabled(enabled);
        }
    }

    private int readNumber(Spec spec) {
        return Math.max(spec.min, Math.min(spec.max, mPrefs.getInt(spec.key, spec.def)));
    }

    private void write(Spec spec, int value) {
        mPrefs.edit().putInt(spec.key, value).apply();
    }

    private String buildValue(Spec spec, int value) {
        if ("set_scroll_inertia".equals(spec.key)) return value + "%";
        return (spec.key.equals("set_text_size")) ? (value + "px") : String.valueOf(value);
    }

    /**
     * 深色适配: 底色/卡片/文字/工具栏与阴影一起切换。
     * 取值仍在 colors.xml(浅深各一支)，这里只做"选一支"。
     * Dark theme: background, cards, text, toolbar and shadow switch together.
     * Values still live in colors.xml (one set per theme); this only picks one.
     */
    private void applyTheme() {
        boolean dark = mPrefs.getBoolean("set_dark", true);
        ToolbarTheme.applyStatusBar(this, dark);
        ToolbarTheme.applyNavigationBar(this, dark);
        View root = findViewById(R.id.root);
        if (root != null) {
            root.setBackgroundColor(getResources().getColor(
                    dark ? R.color.window_bg_dark : R.color.settings_bg));
        }
        android.widget.Toolbar tb = (android.widget.Toolbar) findViewById(R.id.settings_toolbar);
        tb.setBackgroundColor(getResources().getColor(
                dark ? R.color.toolbar_bg_dark : R.color.toolbar_bg_light));
        tb.setTitleTextColor(getResources().getColor(
                dark ? R.color.settings_title_dark : R.color.settings_title));
        android.graphics.drawable.Drawable nav = tb.getNavigationIcon();
        if (nav != null) {
            nav.setTint(getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light));
        }
        IconButtonStyle.bindToolbar(tb, dark);
        findViewById(R.id.settings_shadow).setBackgroundResource(dark
                ? R.drawable.bg_tab_bar_shadow_dark : R.drawable.bg_tab_bar_shadow);
        LinearLayout rows = (LinearLayout) findViewById(R.id.settings_rows);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            boolean group = "settings_group".equals(row.getTag());
            if ("settings_action".equals(row.getTag()) || row.findViewById(R.id.setting_edit) != null) {
                android.graphics.drawable.GradientDrawable surface = new android.graphics.drawable.GradientDrawable();
                surface.setColor(getResources().getColor(dark ? R.color.settings_row_bg_dark : R.color.settings_row_bg));
                row.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(getResources().getColor(
                                dark ? R.color.icon_ripple_dark : R.color.icon_ripple)), surface, null));
            } else row.setBackgroundColor(getResources().getColor(group
                    ? (dark ? R.color.window_bg_dark : R.color.settings_bg)
                    : (dark ? R.color.settings_row_bg_dark : R.color.settings_row_bg)));
            TextView title = (TextView) row.findViewById(R.id.setting_title);
            TextView desc = (TextView) row.findViewById(R.id.setting_desc);
            if (title != null) {
                title.setTextColor(getResources().getColor(
                        group ? (dark ? R.color.symbol_usages_accent_dark : R.color.accent)
                                : (dark ? R.color.settings_title_dark : R.color.settings_title)));
            }
            if (desc != null) {
                desc.setTextColor(getResources().getColor(
                        dark ? R.color.settings_desc_dark : R.color.settings_desc));
            }
            int accent = getResources().getColor(dark ? R.color.symbol_usages_accent_dark : R.color.accent);
            TextView value = (TextView) row.findViewById(R.id.setting_value);
            if (value != null) value.setTextColor(accent);
            android.widget.ImageView edit = (android.widget.ImageView) row.findViewById(R.id.setting_edit);
            if (edit != null) edit.setImageTintList(android.content.res.ColorStateList.valueOf(accent));
        }
    }
}
