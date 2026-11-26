package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toolbar;
import com.jide.app.R;
import com.jide.app.inline.InlineCompletionConfig;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class InlineCompletionSettingsActivity extends Activity {
    private static final int DELAY = 1, TOKENS = 3, TIMEOUT = 4,
            MODEL = 5, ENDPOINT = 6, API_KEY = 7, INPUT_TOKENS = 8;
    private final Map<Integer, TextView> summaries = new LinkedHashMap<Integer, TextView>();
    private boolean dark, binding, passwordVisible;
    private InlineCompletionPreferences preferences;
    private InlineCompletionConfig config;
    private Switch enabled, stream, filterContent, showProgress;
    private AlertDialog editDialog;
    private EditText editInput;
    private int editing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        android.content.SharedPreferences stored = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        dark = stored.getBoolean("set_dark", true);
        preferences = new InlineCompletionPreferences(this, stored);
        config = preferences.read();
        setContentView(R.layout.activity_inline_completion_settings);
        Toolbar toolbar = (Toolbar) findViewById(R.id.inline_settings_toolbar);
        toolbar.setTitle(R.string.inline_settings_title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationOnClickListener(view -> finish());
        toolbar.setBackgroundColor(color(R.color.toolbar_bg_light, R.color.toolbar_bg_dark));
        toolbar.setTitleTextColor(color(R.color.settings_title, R.color.settings_title_dark));
        if (toolbar.getNavigationIcon() != null)
            toolbar.getNavigationIcon().setTint(color(R.color.icon_light, R.color.icon_dark));
        IconButtonStyle.bindToolbar(toolbar, dark);
        ToolbarTheme.applyStatusBar(this, dark);
        ToolbarTheme.applyNavigationBar(this, dark);
        findViewById(R.id.inline_settings_root).setBackgroundColor(color(R.color.settings_bg, R.color.window_bg_dark));
        findViewById(R.id.inline_settings_shadow).setBackgroundResource(dark
                ? R.drawable.bg_tab_bar_shadow_dark : R.drawable.bg_tab_bar_shadow);
        LinearLayout rows = (LinearLayout) findViewById(R.id.inline_settings_rows);
        // 动态行共用子项 ID；这些行的状态归属持久化设置，而不是视图层级状态。
        // Dynamic rows share child IDs; persisted settings, rather than hierarchy state, own them.
        rows.setSaveFromParentEnabled(false);
        LayoutInflater inflater = LayoutInflater.from(this);
        addGroup(inflater, rows, R.string.inline_settings_title);
        addEnabled(inflater, rows);
        TextView notice = new TextView(this);
        notice.setText(R.string.inline_privacy_notice);
        notice.setTextSize(12);
        notice.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
        notice.setPadding(dp(16), dp(10), dp(16), dp(12));
        rows.addView(notice, matchWrap());
        addGroup(inflater, rows, R.string.inline_service_group);
        addAction(inflater, rows, API_KEY, R.string.inline_api_key);
        addAction(inflater, rows, MODEL, R.string.inline_model);
        addAction(inflater, rows, ENDPOINT, R.string.inline_endpoint);
        addGroup(inflater, rows, R.string.inline_request_group);
        addStream(inflater, rows);
        addFilterContent(inflater, rows);
        addShowProgress(inflater, rows);
        addAction(inflater, rows, DELAY, R.string.inline_delay);
        addAction(inflater, rows, INPUT_TOKENS, R.string.inline_max_input_tokens);
        addAction(inflater, rows, TOKENS, R.string.inline_max_tokens);
        addAction(inflater, rows, TIMEOUT, R.string.inline_timeout);
        updateSummaries();
        Draft retained = getLastNonConfigurationInstance() instanceof Draft
                ? (Draft) getLastNonConfigurationInstance() : null;
        if (retained != null) rows.post(() -> showEditor(retained.field, retained));
        if (preferences.isKeyUnavailable()) AppToast.show(this, R.string.inline_key_unavailable, AppToast.LENGTH_LONG);
    }

    private void addGroup(LayoutInflater inflater, LinearLayout rows, int title) {
        View row = inflater.inflate(R.layout.item_settings_group, rows, false);
        TextView label = (TextView) row.findViewById(R.id.setting_title);
        label.setText(title);
        label.setTextColor(color(R.color.accent, R.color.symbol_usages_accent_dark));
        row.setBackgroundColor(color(R.color.settings_bg, R.color.window_bg_dark));
        rows.addView(row);
    }

    private View row(LayoutInflater inflater, LinearLayout parent, int title) {
        View row = inflater.inflate(R.layout.item_settings_row, parent, false);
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
        parent.addView(row);
        return row;
    }

    private void addEnabled(LayoutInflater inflater, LinearLayout parent) {
        View row = row(inflater, parent, R.string.inline_enabled);
        enabled = (Switch) row.findViewById(R.id.setting_switch);
        enabled.setChecked(config.enabled);
        enabled.setOnCheckedChangeListener((button, checked) -> {
            if (binding) return;
            save(new InlineCompletionConfig(checked, config.delayMs, config.maxTokens,
                    config.timeoutMs, config.apiKey, config.model, config.endpoint,
                    config.maxInputTokens, config.stream, config.filterContent, config.showProgress));
        });
        row.setOnClickListener(view -> enabled.setChecked(!enabled.isChecked()));
    }

    private void addAction(LayoutInflater inflater, LinearLayout parent, int field, int title) {
        View row = row(inflater, parent, title);
        row.findViewById(R.id.setting_switch).setVisibility(View.GONE);
        TextView summary = (TextView) row.findViewById(R.id.setting_desc);
        summary.setVisibility(View.VISIBLE);
        summaries.put(field, summary);
        row.setFocusable(true);
        row.setOnClickListener(view -> showEditor(field, null));
    }

    private void addStream(LayoutInflater inflater, LinearLayout parent) {
        View row = row(inflater, parent, R.string.inline_stream);
        stream = (Switch) row.findViewById(R.id.setting_switch);
        stream.setChecked(config.stream);
        stream.setOnCheckedChangeListener((button, checked) -> {
            if (binding || checked == config.stream) return;
            save(new InlineCompletionConfig(config.enabled, config.delayMs,
                    config.maxTokens, config.timeoutMs, config.apiKey, config.model, config.endpoint,
                    config.maxInputTokens, checked, config.filterContent, config.showProgress));
        });
        row.setOnClickListener(view -> stream.setChecked(!stream.isChecked()));
    }

    private void addFilterContent(LayoutInflater inflater, LinearLayout parent) {
        View row = row(inflater, parent, R.string.inline_filter_content);
        TextView description = (TextView) row.findViewById(R.id.setting_desc);
        description.setText(R.string.inline_filter_content_desc);
        description.setVisibility(View.VISIBLE);
        filterContent = (Switch) row.findViewById(R.id.setting_switch);
        filterContent.setChecked(config.filterContent);
        filterContent.setOnCheckedChangeListener((button, checked) -> {
            if (binding || checked == config.filterContent) return;
            save(new InlineCompletionConfig(config.enabled, config.delayMs,
                    config.maxTokens, config.timeoutMs, config.apiKey, config.model, config.endpoint,
                    config.maxInputTokens, config.stream, checked, config.showProgress));
        });
        row.setOnClickListener(view -> filterContent.setChecked(!filterContent.isChecked()));
    }

    private void addShowProgress(LayoutInflater inflater, LinearLayout parent) {
        View row = row(inflater, parent, R.string.inline_show_progress);
        showProgress = (Switch) row.findViewById(R.id.setting_switch);
        showProgress.setChecked(config.showProgress);
        showProgress.setOnCheckedChangeListener((button, checked) -> {
            if (binding || checked == config.showProgress) return;
            save(new InlineCompletionConfig(config.enabled, config.delayMs,
                    config.maxTokens, config.timeoutMs, config.apiKey, config.model, config.endpoint,
                    config.maxInputTokens, config.stream, config.filterContent, checked));
        });
        row.setOnClickListener(view -> showProgress.setChecked(!showProgress.isChecked()));
    }

    private void bindSwitches() {
        binding = true;
        try {
            enabled.setChecked(config.enabled);
            stream.setChecked(config.stream);
            filterContent.setChecked(config.filterContent);
            showProgress.setChecked(config.showProgress);
        } finally { binding = false; }
    }

    private void updateSummaries() {
        bindSwitches();
        summaries.get(API_KEY).setText(config.apiKey.isEmpty() ? R.string.inline_key_not_set : R.string.inline_key_set);
        summaries.get(MODEL).setText(config.model);
        summaries.get(ENDPOINT).setText(config.endpoint);
        summaries.get(DELAY).setText(getString(R.string.inline_delay_summary, config.delayMs));
        summaries.get(INPUT_TOKENS).setText(getString(R.string.inline_input_tokens_summary, config.maxInputTokens));
        summaries.get(TOKENS).setText(getString(R.string.inline_tokens_summary, limit(config.maxTokens)));
        updateTimeoutSummary();
    }

    private void updateTimeoutSummary() {
        summaries.get(TIMEOUT).setText(getString(config.stream
                ? R.string.inline_stream_timeout_summary : R.string.inline_timeout_summary, config.timeoutMs));
    }

    private String limit(int value) { return value == 0 ? getString(R.string.inline_unlimited) : Integer.toString(value); }

    private int title(int field) {
        switch (field) {
            case DELAY: return R.string.inline_delay;
            case TOKENS: return R.string.inline_max_tokens;
            case TIMEOUT: return R.string.inline_timeout;
            case INPUT_TOKENS: return R.string.inline_max_input_tokens;
            case MODEL: return R.string.inline_model;
            case ENDPOINT: return R.string.inline_endpoint;
            default: return R.string.inline_api_key;
        }
    }

    private String value(int field) {
        switch (field) {
            case DELAY: return Integer.toString(config.delayMs);
            case TOKENS: return Integer.toString(config.maxTokens);
            case TIMEOUT: return Integer.toString(config.timeoutMs);
            case INPUT_TOKENS: return Integer.toString(config.maxInputTokens);
            case MODEL: return config.model;
            case ENDPOINT: return config.endpoint;
            default: return config.apiKey;
        }
    }

    private int hint(int field) {
        if (field == API_KEY) return R.string.inline_key_hint;
        if (field == MODEL) return R.string.inline_model_hint;
        if (field == ENDPOINT) return R.string.inline_endpoint_hint;
        if (field == TOKENS) return R.string.inline_tokens_hint;
        if (field == INPUT_TOKENS) return R.string.inline_input_tokens_hint;
        if (field == TIMEOUT) return config.stream
                ? R.string.inline_stream_timeout_hint : R.string.inline_positive_ms_hint;
        return R.string.inline_delay_hint;
    }

    private void showEditor(final int field, Draft draft) {
        if (editDialog != null) editDialog.dismiss();
        editing = field;
        passwordVisible = draft != null && draft.visible;
        Context context = AppDialogs.context(this, dark);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(8));
        TextView help = new TextView(context);
        help.setText(hint(field));
        help.setTextSize(12);
        help.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
        content.addView(help, matchWrap());
        editInput = new EditText(context);
        editInput.setSaveEnabled(false);
        editInput.setSingleLine(true);
        editInput.setTextSize(12);
        editInput.setMinHeight(dp(34));
        editInput.setPadding(dp(8), dp(4), dp(8), dp(4));
        editInput.setTextColor(color(R.color.input_text, R.color.input_text_dark));
        editInput.setHintTextColor(color(R.color.input_hint, R.color.input_hint_dark));
        editInput.setBackgroundResource(dark ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
        editInput.setInputType(field <= TIMEOUT
                || field == INPUT_TOKENS ? InputType.TYPE_CLASS_NUMBER
                : field == ENDPOINT ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | (field == API_KEY ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        editInput.setText(draft == null ? value(field) : draft.value);
        int selection = draft == null ? editInput.length() : Math.min(editInput.length(), draft.selection);
        editInput.setSelection(Math.max(0, selection));
        LinearLayout.LayoutParams inputParams = matchWrap();
        inputParams.topMargin = dp(4);
        if (field == API_KEY) content.addView(passwordField(context, editInput), inputParams);
        else content.addView(editInput, inputParams);
        final AlertDialog dialog = AppDialogs.builder(this, dark).setTitle(title(field)).setView(content)
                .setPositiveButton(R.string.action_save, null).setNegativeButton(R.string.action_cancel, null).create();
        editDialog = dialog;
        dialog.setOnDismissListener(owner -> {
            if (editDialog == dialog) { editDialog = null; editInput = null; editing = 0; }
        });
        dialog.setOnShowListener(owner -> {
            Runnable updateSave = () -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setEnabled(!value(field).equals(editInput.getText().toString()));
            editInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) { updateSave.run(); }
                @Override public void afterTextChanged(Editable value) { }
            });
            updateSave.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                try {
                    InlineCompletionConfig changed = changed(field, editInput.getText().toString());
                    if (save(changed)) dialog.dismiss();
                } catch (IllegalArgumentException invalid) {
                    AppToast.show(this, field == ENDPOINT ? R.string.inline_invalid_endpoint
                            : field == MODEL ? R.string.inline_invalid_model
                            : field == API_KEY ? R.string.inline_invalid_key
                            : field == INPUT_TOKENS ? R.string.inline_invalid_input_tokens
                            : R.string.inline_invalid_number,
                            AppToast.LENGTH_SHORT);
                }
            });
        });
        dialog.show();
    }

    private View passwordField(Context context, final EditText input) {
        FrameLayout box = new FrameLayout(context);
        GradientDrawable surface = shape(color(R.color.database_table_surface, R.color.database_table_surface_dark));
        box.setBackground(surface);
        box.setPadding(dp(1), dp(1), dp(1), dp(1));
        box.setAddStatesFromChildren(true);
        StateListDrawable border = new StateListDrawable();
        GradientDrawable focused = shape(android.graphics.Color.TRANSPARENT);
        focused.setStroke(Math.max(1, Math.round(1.5f * getResources().getDisplayMetrics().density)),
                color(R.color.database_table_cell_focus, R.color.database_table_cell_focus_dark));
        GradientDrawable idle = shape(android.graphics.Color.TRANSPARENT);
        idle.setStroke(Math.max(1, dp(1)), color(R.color.database_table_border, R.color.database_table_border_dark));
        border.addState(new int[] {android.R.attr.state_focused}, focused);
        border.addState(new int[0], idle);
        box.setForeground(border);
        input.setBackground(null);
        input.setPadding(dp(8), dp(4), dp(32), dp(4));
        box.addView(input, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        final ImageView eye = new ImageView(context);
        eye.setPadding(dp(9), dp(9), dp(9), dp(9));
        eye.setColorFilter(color(R.color.icon_light, R.color.icon_dark));
        eye.setBackgroundResource(dark ? R.drawable.bg_icon_button_dark : R.drawable.bg_icon_button);
        eye.setFocusable(true);
        Runnable update = () -> {
            int start = input.getSelectionStart(), end = input.getSelectionEnd();
            input.setTransformationMethod(passwordVisible ? null : PasswordTransformationMethod.getInstance());
            input.setSelection(Math.max(0, Math.min(input.length(), start)), Math.max(0, Math.min(input.length(), end)));
            eye.setImageResource(passwordVisible ? R.drawable.git_ic_visibility_off : R.drawable.git_ic_visibility);
            eye.setContentDescription(getString(passwordVisible ? R.string.inline_hide_key : R.string.inline_show_key));
        };
        eye.setOnClickListener(view -> { passwordVisible = !passwordVisible; update.run(); });
        update.run();
        box.addView(eye, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.END | Gravity.CENTER_VERTICAL));
        return box;
    }

    private InlineCompletionConfig changed(int field, String raw) {
        String text = raw.trim();
        boolean numeric = field <= TIMEOUT || field == INPUT_TOKENS;
        int number = numeric ? Integer.parseInt(text) : 0;
        if (numeric && (number < 0 || field == TIMEOUT && number == 0))
            throw new IllegalArgumentException();
        InlineCompletionConfig result = new InlineCompletionConfig(config.enabled,
                field == DELAY ? number : config.delayMs,
                field == TOKENS ? number : config.maxTokens, field == TIMEOUT ? number : config.timeoutMs,
                field == API_KEY ? text : config.apiKey, field == MODEL ? text : config.model,
                field == ENDPOINT ? text : config.endpoint,
                field == INPUT_TOKENS ? number : config.maxInputTokens, config.stream, config.filterContent, config.showProgress);
        InlineCompletionPreferences.validate(result);
        return result;
    }

    private boolean save(InlineCompletionConfig changed) {
        try {
            preferences.save(changed);
            config = changed;
            updateSummaries();
            return true;
        } catch (IOException unavailable) {
            updateSummaries();
            AppToast.show(this, R.string.inline_save_failed, AppToast.LENGTH_LONG);
            return false;
        }
    }

    private static final class Draft {
        int field, selection;
        boolean visible;
        String value;
    }

    /**
     * 未保存的密钥在旋转后仍保留于内存，从不写入保存实例状态。
     * Unsaved secrets survive rotation in memory and are never written into saved-instance state.
     */
    @Override public Object onRetainNonConfigurationInstance() {
        if (editDialog == null || !editDialog.isShowing() || editInput == null) return null;
        Draft draft = new Draft();
        draft.field = editing;
        draft.value = editInput.getText().toString();
        draft.selection = Math.max(0, editInput.getSelectionStart());
        draft.visible = passwordVisible;
        return draft;
    }

    @Override protected void onDestroy() {
        if (editDialog != null) editDialog.dismiss();
        super.onDestroy();
    }

    private GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(8));
        return shape;
    }

    private int color(int light, int night) { return getResources().getColor(dark ? night : light); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
}
