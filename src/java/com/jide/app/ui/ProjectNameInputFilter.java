package com.jide.app.ui;

import android.text.InputFilter;
import android.text.Spanned;
import android.widget.EditText;
import com.jide.app.project.ProjectNameRules;
import java.util.Arrays;

public final class ProjectNameInputFilter {
    private ProjectNameInputFilter() { }

    public static void apply(EditText input) {
        InputFilter[] filters = input.getFilters();
        for (InputFilter filter : filters) if (filter instanceof NameFilter) return;
        InputFilter[] updated = Arrays.copyOf(filters, filters.length + 1);
        updated[filters.length] = new NameFilter();
        input.setFilters(updated);
    }

    private static final class NameFilter implements InputFilter {
        @Override public CharSequence filter(CharSequence source, int start, int end,
                Spanned dest, int dstart, int dend) {
            // 删除必须保持可用, 包括在修正既有的非法名称时。
            // Deletion must remain available, including while correcting a preexisting invalid name.
            if (start == end) return null;
            String candidate = dest.subSequence(0, dstart).toString()
                    + source.subSequence(start, end) + dest.subSequence(dend, dest.length());
            if (!ProjectNameRules.hasInvalidCharacters(candidate)
                    && (candidate.trim().isEmpty() || ProjectNameRules.isValid(candidate))) return null;
            // 空替换会抹除选中的文本; 改为保留既有的 span。
            // An empty replacement would erase selected text; retain its original spans instead.
            return dest.subSequence(dstart, dend);
        }
    }
}
