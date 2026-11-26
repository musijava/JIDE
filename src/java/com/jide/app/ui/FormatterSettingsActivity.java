package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Parcelable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toolbar;
import com.jide.app.R;
import com.jide.app.editor.JdtFormatterOptions;
import com.jide.app.editor.JdtFormatterOptions.Option;
import com.jide.app.editor.JdtFormatterOptions.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;

public final class FormatterSettingsActivity extends Activity {
    private static final String PREFIX = "org.eclipse.jdt.core.formatter.";
    private static final String STATE_QUERY = "formatter.query";
    private static final String STATE_CATEGORY = "formatter.category";
    private static final String STATE_LIST = "formatter.list";
    private static final String STATE_EDIT_KEY = "formatter.edit.key";
    private static final String STATE_EDIT_VALUE = "formatter.edit.value";
    private static final String STATE_EDIT_RAW = "formatter.edit.raw";
    private static final String STATE_SELECTION = "formatter.edit.selection";
    private static final int[] CATEGORIES = {
        R.string.formatter_category_all, R.string.formatter_category_indent,
        R.string.formatter_category_spaces, R.string.formatter_category_wrapping,
        R.string.formatter_category_blank, R.string.formatter_category_braces,
        R.string.formatter_category_comments, R.string.formatter_category_other
    };
    private static final int[] WRAPS = {
        R.string.formatter_wrap_none, R.string.formatter_wrap_compact,
        R.string.formatter_wrap_compact_first, R.string.formatter_wrap_one_per_line,
        R.string.formatter_wrap_next_shifted, R.string.formatter_wrap_next_per_line
    };
    private static final int[] INDENTS = {
        R.string.formatter_indent_default, R.string.formatter_indent_on_column,
        R.string.formatter_indent_by_one
    };

    private boolean mDark;
    private JdtFormatterPreferences mPreferences;
    private List<Option> mOptions;
    private Map<String, String> mValues, mOverrides;
    private EditText mSearch;
    private ChoiceField mCategory;
    private DatabaseTreeListView mList;
    private TextView mCount;
    private Button mResetAll;
    private final ArrayList<Option> mVisible = new ArrayList<Option>();
    private final OptionsAdapter mAdapter = new OptionsAdapter();
    private AlertDialog mEditDialog;
    private String mEditingKey;
    private boolean mEditingRaw;
    private EditText mEditInput;
    private ChoiceField mChoice, mForce, mWrap, mIndent;
    private ThemePopupMenu mChoiceMenu;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        android.content.SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE);
        mDark = prefs.getBoolean("set_dark", true);
        mPreferences = new JdtFormatterPreferences(prefs);
        mOptions = JdtFormatterOptions.catalog();
        setContentView(R.layout.activity_formatter_settings);
        Toolbar toolbar = (Toolbar) findViewById(R.id.formatter_toolbar);
        toolbar.setTitle(R.string.formatter_settings_title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setBackgroundColor(color(R.color.toolbar_bg_light, R.color.toolbar_bg_dark));
        toolbar.setTitleTextColor(color(R.color.settings_title, R.color.settings_title_dark));
        if (toolbar.getNavigationIcon() != null)
            toolbar.getNavigationIcon().setTint(color(R.color.icon_light, R.color.icon_dark));
        IconButtonStyle.bindToolbar(toolbar, mDark);
        findViewById(R.id.formatter_shadow).setBackgroundResource(mDark
                ? R.drawable.bg_tab_bar_shadow_dark : R.drawable.bg_tab_bar_shadow);
        ToolbarTheme.applyStatusBar(this, mDark);
        ToolbarTheme.applyNavigationBar(this, mDark);
        findViewById(R.id.formatter_root).setBackgroundColor(color(R.color.settings_bg, R.color.window_bg_dark));
        mSearch = (EditText) findViewById(R.id.formatter_search);
        mSearch.setSaveEnabled(false);
        styleInput(mSearch);
        mSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter(); }
            @Override public void afterTextChanged(Editable value) { }
        });
        mCategory = new ChoiceField((TextView) findViewById(R.id.formatter_category), labels(CATEGORIES), 0);
        mCategory.onSelection = () -> filter();
        mCount = (TextView) findViewById(R.id.formatter_count);
        mCount.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
        mResetAll = (Button) findViewById(R.id.formatter_reset_all);
        mResetAll.setTextColor(color(R.color.accent, R.color.symbol_usages_accent_dark));
        mResetAll.setBackgroundResource(mDark ? R.drawable.bg_app_dialog_button_dark : R.drawable.bg_app_dialog_button);
        mResetAll.setOnClickListener(v -> confirmResetAll());
        mList = (DatabaseTreeListView) findViewById(R.id.formatter_options);
        mList.setColors(mDark ? 0xFF969A9F : 0xFF8A8F98, 0xFF4B8BF5);
        mList.setSaveEnabled(false);
        mList.setDivider(new ColorDrawable(color(R.color.settings_bg, R.color.window_bg_dark)));
        mList.setDividerHeight(dp(1));
        // 每行只提供一个跟随主题的原生涟漪。
        // Each row supplies one themed native ripple.
        mList.setSelector(new ColorDrawable(0));
        TextView empty = (TextView) findViewById(R.id.formatter_empty);
        empty.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
        mList.setEmptyView(empty);
        mList.setAdapter(mAdapter);
        mList.setOnItemClickListener((parent, view, position, id) -> showEditor(mVisible.get(position), false, null));
        reload();
        if (state != null) {
            mSearch.setText(state.getString(STATE_QUERY, ""));
            mCategory.setSelection(Math.max(0, Math.min(CATEGORIES.length - 1, state.getInt(STATE_CATEGORY))));
            filter();
            final Parcelable listState = state.getParcelable(STATE_LIST);
            final String key = state.getString(STATE_EDIT_KEY);
            mList.post(() -> {
                if (listState != null) mList.onRestoreInstanceState(listState);
                Option option = key == null ? null : JdtFormatterOptions.option(key);
                if (option != null && !isFinishing()) showEditor(option, state.getBoolean(STATE_EDIT_RAW), state);
            });
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(STATE_QUERY, mSearch.getText().toString());
        state.putInt(STATE_CATEGORY, mCategory.getSelectedItemPosition());
        state.putParcelable(STATE_LIST, mList.onSaveInstanceState());
        if (mEditingKey != null && mEditDialog != null && mEditDialog.isShowing()) {
            state.putString(STATE_EDIT_KEY, mEditingKey);
            state.putBoolean(STATE_EDIT_RAW, mEditingRaw);
            state.putString(STATE_EDIT_VALUE, editingValue());
            if (mEditInput != null) state.putInt(STATE_SELECTION, Math.max(0, mEditInput.getSelectionStart()));
        }
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        if (mEditDialog != null) mEditDialog.dismiss();
        if (mChoiceMenu != null) mChoiceMenu.dismiss();
        super.onDestroy();
    }

    private void reload() {
        mValues = mPreferences.effective();
        mOverrides = mPreferences.overrides();
        filter();
    }

    private void filter() {
        if (mValues == null || mCategory == null || mList == null) return;
        String query = mSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        String[] terms = query.length() == 0 ? new String[0] : query.split("\\s+");
        int group = mCategory.getSelectedItemPosition();
        mList.cancelScrollbarDrag();
        mVisible.clear();
        for (Option option : mOptions) {
            if (group > 0 && category(option.key) != group) continue;
            String searchable = (caption(option) + " " + FormatterOptionText.description(option) + " "
                    + option.name + " " + option.key + " " + option.description + " "
                    + getString(CATEGORIES[category(option.key)]))
                    .toLowerCase(Locale.ROOT);
            boolean matches = true;
            for (String term : terms) if (!searchable.contains(term)) { matches = false; break; }
            if (matches) mVisible.add(option);
        }
        mAdapter.notifyDataSetChanged();
        mCount.setText(getString(R.string.formatter_count, mVisible.size(), mOptions.size(), mOverrides.size()));
        mResetAll.setEnabled(!mOverrides.isEmpty());
        mResetAll.setAlpha(mOverrides.isEmpty() ? .45f : 1f);
    }

    private static int category(String key) {
        String name = shortKey(key).toLowerCase(Locale.ROOT);
        if (name.contains("comment") || name.contains("javadoc")) return 6;
        if (name.contains("blank_line") || name.contains("empty_line")) return 4;
        if (name.contains("insert_space") || name.contains("space_before") || name.contains("space_after")) return 2;
        if (name.startsWith("alignment") || name.contains("wrap") || name.contains("line_split")
                || name.equals("linesplit") || name.contains("new_line") || name.contains("one_line")) return 3;
        if (name.contains("indent") || name.contains("tabulation") || name.contains("tab_size")) return 1;
        if (name.contains("brace") || name.contains("parenthes")) return 5;
        return 7;
    }

    private static String shortKey(String key) { return key.startsWith(PREFIX) ? key.substring(PREFIX.length()) : key; }

    private String caption(Option option) { return FormatterOptionText.title(option); }

    private void confirmResetAll() {
        AppDialogs.builder(this, mDark).setTitle(R.string.formatter_reset_all)
                .setMessage(R.string.formatter_reset_all_message)
                .setPositiveButton(R.string.action_reset_default, (dialog, which) -> {
                    mPreferences.resetAll(); reload();
                }).setNegativeButton(R.string.action_cancel, null).show();
    }

    private void showEditor(final Option option, boolean rawAlignment, Bundle draft) {
        if (mEditDialog != null) mEditDialog.dismiss();
        if (mChoiceMenu != null) mChoiceMenu.dismiss();
        mEditingKey = option.key;
        mEditInput = null;
        mChoice = mForce = mWrap = mIndent = null;
        String value = draft == null ? mValues.get(option.key) : draft.getString(STATE_EDIT_VALUE);
        if (value == null) value = mPreferences.defaultValue(option.key);
        if (option.type == Type.ALIGNMENT && !canEditAlignmentStructurally(value)) rawAlignment = true;
        mEditingRaw = rawAlignment;
        Context context = AppDialogs.context(this, mDark);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), 0, dp(12), dp(4));
        if (option.deprecated) content.addView(text(context, getString(R.string.formatter_deprecated), 12, false), matchWrap());
        boolean structured = option.type == Type.ALIGNMENT && !rawAlignment;
        if (structured) {
            int wrapping = 0, indent = 0;
            boolean force = false;
            try {
                wrapping = DefaultCodeFormatterConstants.getWrappingStyle(value);
                indent = DefaultCodeFormatterConstants.getIndentStyle(value);
                force = DefaultCodeFormatterConstants.getForceWrapping(value);
            } catch (IllegalArgumentException ignored) { }
            mForce = addChoice(context, content, R.string.formatter_force_wrap,
                    new String[] {getString(R.string.formatter_no), getString(R.string.formatter_yes)}, force ? 1 : 0);
            mWrap = addChoice(context, content, R.string.formatter_wrap_style, labels(WRAPS), wrapping);
            mIndent = addChoice(context, content, R.string.formatter_indent_style, labels(INDENTS), indent);
            TextView raw = text(context, getString(R.string.formatter_raw_alignment), 12, true);
            raw.setGravity(Gravity.CENTER);
            raw.setMinHeight(dp(36));
            raw.setPadding(dp(8), dp(4), dp(8), dp(4));
            raw.setBackgroundResource(mDark ? R.drawable.bg_app_dialog_button_dark : R.drawable.bg_app_dialog_button);
            raw.setOnClickListener(v -> {
                Bundle next = new Bundle();
                next.putString(STATE_EDIT_VALUE, editingValue());
                showEditor(option, true, next);
            });
            LinearLayout.LayoutParams rawParams = matchWrap();
            rawParams.topMargin = dp(8);
            content.addView(raw, rawParams);
        } else if (!option.allowedValues.isEmpty() && option.type != Type.ALIGNMENT) {
            mChoice = addChoice(context, content, R.string.formatter_value_hint,
                    choiceLabels(option), option.allowedValues.indexOf(value));
        } else {
            addLabel(context, content, option.type == Type.ALIGNMENT
                    ? getString(R.string.formatter_raw_alignment_hint) : getString(R.string.formatter_value_hint));
            mEditInput = new EditText(context);
            mEditInput.setSingleLine(true);
            mEditInput.setTextSize(13);
            mEditInput.setMinHeight(dp(36));
            mEditInput.setPadding(dp(8), dp(4), dp(8), dp(4));
            styleInput(mEditInput);
            if (option.type == Type.INTEGER || option.type == Type.ALIGNMENT) {
                mEditInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
                if (option.type == Type.INTEGER) mEditInput.setHint(getString(R.string.formatter_integer_hint, option.min, option.max));
            }
            mEditInput.setText(value);
            int selection = draft == null ? value.length() : draft.getInt(STATE_SELECTION, value.length());
            mEditInput.setSelection(Math.max(0, Math.min(value.length(), selection)));
            content.addView(mEditInput, matchWrap());
        }
        TextView defaults = text(context, getString(R.string.formatter_default_value,
                displayValue(option, mPreferences.defaultValue(option.key))), 11, false);
        LinearLayout.LayoutParams defaultParams = matchWrap();
        defaultParams.topMargin = dp(8);
        content.addView(defaults, defaultParams);
        String explanation = FormatterOptionText.description(option);
        if (explanation.length() > 0) {
            TextView description = text(context, explanation, 12, false);
            description.setTextIsSelectable(true);
            LinearLayout.LayoutParams descriptionParams = matchWrap();
            descriptionParams.topMargin = dp(10);
            content.addView(description, descriptionParams);
        }
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.addView(content);
        final AlertDialog dialog = AppDialogs.builder(this, mDark).setTitle(caption(option)).setView(scroll)
                .setPositiveButton(R.string.action_save, null)
                .setNeutralButton(R.string.action_reset_default, (owner, which) -> {
                    mPreferences.reset(option.key); reload();
                }).setNegativeButton(R.string.action_cancel, null).create();
        mEditDialog = dialog;
        dialog.setOnDismissListener(owner -> {
            if (mEditDialog == dialog) {
                mEditDialog = null; mEditingKey = null;
                if (mChoiceMenu != null) mChoiceMenu.dismiss();
            }
        });
        dialog.setOnShowListener(owner -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(mOverrides.containsKey(option.key));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    mPreferences.set(option.key, editingValue());
                    reload();
                    dialog.dismiss();
                } catch (IllegalArgumentException error) {
                    AppToast.show(this, R.string.formatter_invalid_value, AppToast.LENGTH_SHORT);
                }
            });
        });
        dialog.show();
    }

    private String editingValue() {
        Option option = JdtFormatterOptions.option(mEditingKey);
        if (mEditInput != null) return mEditInput.getText().toString();
        if (mChoice != null) return option.allowedValues.get(mChoice.getSelectedItemPosition());
        return DefaultCodeFormatterConstants.createAlignmentValue(mForce.getSelectedItemPosition() == 1,
                mWrap.getSelectedItemPosition(), mIndent.getSelectedItemPosition());
    }

    private static boolean canEditAlignmentStructurally(String value) {
        try {
            String encoded = DefaultCodeFormatterConstants.createAlignmentValue(
                    DefaultCodeFormatterConstants.getForceWrapping(value),
                    DefaultCodeFormatterConstants.getWrappingStyle(value),
                    DefaultCodeFormatterConstants.getIndentStyle(value));
            return encoded.equals(value);
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private ChoiceField addChoice(Context context, LinearLayout parent, int title, String[] values, int selected) {
        addLabel(context, parent, getString(title));
        TextView view = new TextView(context);
        view.setContentDescription(getString(title));
        ChoiceField choice = new ChoiceField(view, values, selected);
        parent.addView(view, matchWrap());
        return choice;
    }

    private void addLabel(Context context, LinearLayout parent, String title) {
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(10);
        params.bottomMargin = dp(4);
        parent.addView(text(context, title, 12, false), params);
    }

    /**
     * 下拉面板只有一层跟随主题的底色；箭头是装饰，不是第二个触摸目标。
     * One themed dropdown surface; the chevron is decoration, not a second touch target.
     */
    private final class ChoiceField {
        private final TextView view;
        private final String[] choices;
        private int selected = -1;
        private final CharSequence accessibilityTitle;
        Runnable onSelection;

        ChoiceField(TextView view, String[] choices, int selected) {
            this.view = view;
            this.choices = choices;
            accessibilityTitle = view.getContentDescription();
            view.setTextColor(color(R.color.input_text, R.color.input_text_dark));
            view.setTextSize(12);
            view.setMinHeight(dp(36));
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(dp(8), dp(4), dp(8), dp(4));
            view.setBackgroundResource(mDark ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(android.graphics.Color.WHITE);
            mask.setCornerRadius(dp(8));
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(
                    color(R.color.icon_ripple, R.color.icon_ripple_dark)), view.getBackground(), mask));
            android.graphics.drawable.Drawable arrow = getResources().getDrawable(R.drawable.ic_chevron_down).mutate();
            arrow.setTint(color(R.color.icon_light, R.color.icon_dark));
            arrow.setBounds(0, 0, dp(14), dp(14));
            view.setCompoundDrawablePadding(dp(8));
            view.setCompoundDrawables(null, null, arrow, null);
            view.setFocusable(true);
            view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,
                        android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.Spinner");
                    info.setCanOpenPopup(true);
                }
            });
            view.setOnClickListener(anchor -> open());
            setSelection(selected);
        }

        int getSelectedItemPosition() { return selected; }

        void setSelection(int position) {
            int next = Math.max(0, Math.min(choices.length - 1, position));
            boolean changed = selected != next;
            selected = next;
            view.setText(choices[selected]);
            view.setContentDescription(accessibilityTitle == null ? choices[selected]
                    : accessibilityTitle + "，" + choices[selected]);
            if (changed && onSelection != null) onSelection.run();
        }

        private void open() {
            if (mChoiceMenu != null) mChoiceMenu.dismiss();
            final ThemePopupMenu menu = new ThemePopupMenu(FormatterSettingsActivity.this, mDark)
                    .widthPx(view.getWidth()).maxHeightDp(320);
            for (int i = 0; i < choices.length; i++) {
                final int position = i;
                menu.add(choices[i] + (i == selected ? "  ✓" : ""), () -> setSelection(position));
            }
            mChoiceMenu = menu;
            menu.setOnDismissListener(() -> { if (mChoiceMenu == menu) mChoiceMenu = null; });
            menu.show(view, false);
        }
    }

    private String[] labels(int[] resources) {
        String[] result = new String[resources.length];
        for (int i = 0; i < result.length; i++) result[i] = getString(resources[i]);
        return result;
    }

    private String[] choiceLabels(Option option) {
        String[] choices = new String[option.allowedValues.size()];
        for (int i = 0; i < choices.length; i++)
            choices[i] = FormatterOptionText.value(option, option.allowedValues.get(i));
        return choices;
    }

    private String displayValue(Option option, String value) {
        if (option.type == Type.ALIGNMENT && canEditAlignmentStructurally(value)) {
            try {
                int wrap = DefaultCodeFormatterConstants.getWrappingStyle(value);
                int indent = DefaultCodeFormatterConstants.getIndentStyle(value);
                if (wrap >= 0 && wrap < WRAPS.length && indent >= 0 && indent < INDENTS.length)
                    return getString(WRAPS[wrap]) + " · " + getString(INDENTS[indent])
                            + (DefaultCodeFormatterConstants.getForceWrapping(value)
                                    ? " · " + getString(R.string.formatter_force_wrap) : "");
            } catch (IllegalArgumentException ignored) { }
        }
        if (option.type == Type.ALIGNMENT) return getString(R.string.formatter_encoded_value, value);
        return FormatterOptionText.value(option, value);
    }

    private String currentValue(Option option) {
        return getString(mOverrides.containsKey(option.key)
                ? R.string.formatter_modified_value : R.string.formatter_current_value,
                displayValue(option, mValues.get(option.key)));
    }

    private TextView text(Context context, String value, int size, boolean accent) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(accent ? color(R.color.accent, R.color.symbol_usages_accent_dark)
                : color(R.color.settings_desc, R.color.settings_desc_dark));
        return view;
    }

    private void styleInput(EditText input) {
        input.setTextColor(color(R.color.input_text, R.color.input_text_dark));
        input.setHintTextColor(color(R.color.input_hint, R.color.input_hint_dark));
        input.setBackgroundResource(mDark ? R.drawable.bg_app_dialog_input_dark : R.drawable.bg_app_dialog_input);
    }

    private int color(int light, int dark) { return getResources().getColor(mDark ? dark : light); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private final class OptionsAdapter extends BaseAdapter {
        @Override public int getCount() { return mVisible.size(); }
        @Override public Option getItem(int position) { return mVisible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(FormatterSettingsActivity.this).inflate(R.layout.item_formatter_option, parent, false);
                GradientDrawable surface = new GradientDrawable();
                surface.setColor(color(R.color.settings_row_bg, R.color.settings_row_bg_dark));
                row.setBackground(new RippleDrawable(ColorStateList.valueOf(color(R.color.icon_ripple, R.color.icon_ripple_dark)), surface, null));
            }
            Option option = getItem(position);
            TextView title = (TextView) row.findViewById(R.id.formatter_option_title);
            title.setText(caption(option));
            title.setTextColor(color(R.color.settings_title, R.color.settings_title_dark));
            TextView key = (TextView) row.findViewById(R.id.formatter_option_key);
            key.setText(getString(CATEGORIES[category(option.key)]) + " · " + shortKey(option.key)
                    + (option.deprecated ? " · " + getString(R.string.formatter_deprecated) : ""));
            key.setTextColor(color(R.color.settings_desc, R.color.settings_desc_dark));
            TextView value = (TextView) row.findViewById(R.id.formatter_option_value);
            boolean modified = mOverrides.containsKey(option.key);
            value.setText(currentValue(option));
            value.setTextColor(modified ? color(R.color.accent, R.color.symbol_usages_accent_dark)
                    : color(R.color.settings_desc, R.color.settings_desc_dark));
            return row;
        }
    }
}
