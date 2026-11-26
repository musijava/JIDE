package com.jide.app.ui;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.lang.quickfix.JavaQuickFix;
import java.util.List;

final class QuickFixAdapter extends BaseAdapter {
    private final Context context;
    private final List<JavaQuickFix.Fix> fixes;
    private final boolean dark;

    QuickFixAdapter(Context context, List<JavaQuickFix.Fix> fixes, boolean dark) {
        this.context = context;
        this.fixes = fixes;
        this.dark = dark;
    }

    @Override public int getCount() { return fixes.size(); }
    @Override public JavaQuickFix.Fix getItem(int position) { return fixes.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View row, ViewGroup parent) {
        if (row == null) row = LayoutInflater.from(context).inflate(
                R.layout.item_quick_fix, parent, false);
        JavaQuickFix.Fix fix = getItem(position);
        row.findViewById(R.id.quick_fix_surface).setBackgroundResource(dark
                ? R.drawable.bg_quick_fix_dark : R.drawable.bg_quick_fix);
        TextView label = (TextView) row.findViewById(R.id.quick_fix_label);
        TextView detail = (TextView) row.findViewById(R.id.quick_fix_detail);
        ImageView icon = (ImageView) row.findViewById(R.id.quick_fix_icon);
        ImageView arrow = (ImageView) row.findViewById(R.id.quick_fix_arrow);
        int textColor = color(dark ? R.color.settings_title_dark : R.color.settings_title);
        int secondary = color(dark ? R.color.settings_desc_dark : R.color.settings_desc);
        int accent = color(dark ? R.color.quick_fix_accent_dark : R.color.accent);
        label.setText(fix.actionLabel);
        label.setTextColor(textColor);
        detail.setTextColor(secondary);
        detail.setText(fix.detail);
        if (fix.kind == JavaQuickFix.Kind.IMPORT) {
            // 完整包名留给用户判断同名类，突出实际导入的类名。
            // Keep the full package name for same-named classes; highlight the imported name.
            SpannableString name = new SpannableString(fix.detail);
            int simple = fix.detail.lastIndexOf('.') + 1;
            name.setSpan(new ForegroundColorSpan(accent), simple, name.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            detail.setText(name);
        }
        icon.setImageResource(fix.kind == JavaQuickFix.Kind.IMPORT ? R.drawable.ic_quick_fix_import
                : fix.kind == JavaQuickFix.Kind.DELETE ? R.drawable.ic_quick_fix_delete
                : R.drawable.ic_quick_fix_edit);
        icon.setColorFilter(accent);
        arrow.setColorFilter(secondary);
        return row;
    }

    @SuppressWarnings("deprecation")
    private int color(int resource) { return context.getResources().getColor(resource); }
}
