package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.jide.app.R;
import java.util.ArrayList;

public final class ExpandedTabsLayout extends ViewGroup {
    private final TextView overflow;
    private final ArrayList<View> tabs = new ArrayList<View>();
    private TabRows.Plan plan;
    private int[] rowHeights = new int[3];

    public ExpandedTabsLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        overflow = new TextView(context);
        overflow.setText("···");
        overflow.setTextSize(17);
        overflow.setGravity(Gravity.CENTER);
        overflow.setClickable(true);
        overflow.setFocusable(true);
        overflow.setContentDescription(context.getString(R.string.tabs_all));
        overflow.setMinimumHeight(dp(30));
        addView(overflow, new MarginLayoutParams(dp(36), LayoutParams.WRAP_CONTENT));
        setClipChildren(true);
        setDarkTheme(false);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    public View overflowView() { return overflow; }
    public void setDarkTheme(boolean dark) {
        overflow.setTextColor(getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light));
        overflow.setBackgroundResource(dark ? R.drawable.bg_quick_key_dark : R.drawable.bg_quick_key);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int available = Math.max(1, width - getPaddingLeft() - getPaddingRight());
        tabs.clear();
        for (int i = 0; i < getChildCount(); i++) if (getChildAt(i) != overflow) tabs.add(getChildAt(i));
        int[] widths = new int[tabs.size()];
        for (int i = 0; i < tabs.size(); i++) {
            View tab = tabs.get(i);
            MarginLayoutParams lp = (MarginLayoutParams) tab.getLayoutParams();
            int tabWidth = Math.max(1, available - lp.leftMargin - lp.rightMargin);
            TextView title = (TextView) tab.findViewById(R.id.tab_title);
            if (title != null) {
                // 为实际的内边距、脏标记与钉住标记留出空间，而不是让长标题占满整行后再被裁掉。
                // 宽度或标记变化时重新测量。
                // Leave room for actual padding, dirty marks and pins instead of clipping them after
                // a long title consumes the entire row. Recompute when width/marks change.
                tab.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int titleWidth = Math.max(1, tabWidth
                        - (tab.getMeasuredWidth() - title.getMeasuredWidth()));
                if (title.getMaxWidth() != titleWidth) title.setMaxWidth(titleWidth);
            }
            tab.measure(MeasureSpec.makeMeasureSpec(tabWidth,
                    MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            widths[i] = tab.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
        }
        overflow.measure(MeasureSpec.makeMeasureSpec(Math.min(dp(36), available), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        plan = TabRows.pack(widths, available, 3, overflow.getMeasuredWidth());
        rowHeights = new int[3];
        for (int i = 0; i < plan.visibleCount; i++) {
            View tab = tabs.get(i);
            MarginLayoutParams lp = (MarginLayoutParams) tab.getLayoutParams();
            rowHeights[plan.row[i]] = Math.max(rowHeights[plan.row[i]],
                    tab.getMeasuredHeight() + lp.topMargin + lp.bottomMargin);
        }
        if (plan.overflowRow >= 0) rowHeights[plan.overflowRow] = Math.max(
                rowHeights[plan.overflowRow], overflow.getMeasuredHeight());
        int height = getPaddingTop() + getPaddingBottom();
        for (int i = 0; i < plan.rows; i++) height += rowHeights[i] + (i == 0 ? 0 : dp(3));
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (plan == null) return;
        int[] rowY = new int[3], rowX = new int[3];
        for (int i = 0; i < 3; i++) {
            rowX[i] = getPaddingLeft();
            rowY[i] = i == 0 ? getPaddingTop() : rowY[i - 1] + rowHeights[i - 1] + dp(3);
        }
        for (int i = 0; i < tabs.size(); i++) {
            View tab = tabs.get(i);
            if (i >= plan.visibleCount) { tab.setVisibility(GONE); tab.layout(0, 0, 0, 0); continue; }
            tab.setVisibility(VISIBLE);
            MarginLayoutParams lp = (MarginLayoutParams) tab.getLayoutParams();
            int row = plan.row[i], x = rowX[row] + lp.leftMargin;
            int y = rowY[row] + lp.topMargin + Math.max(0,
                    (rowHeights[row] - tab.getMeasuredHeight() - lp.topMargin - lp.bottomMargin) / 2);
            tab.layout(x, y, x + tab.getMeasuredWidth(), y + tab.getMeasuredHeight());
            rowX[row] += plan.width[i];
        }
        if (plan.overflowRow < 0) { overflow.setVisibility(GONE); overflow.layout(0, 0, 0, 0); }
        else {
            overflow.setVisibility(VISIBLE);
            int row = plan.overflowRow, y = rowY[row] + (rowHeights[row] - overflow.getMeasuredHeight()) / 2;
            overflow.layout(rowX[row], y, rowX[row] + plan.overflowWidth, y + overflow.getMeasuredHeight());
        }
    }

    @Override protected LayoutParams generateDefaultLayoutParams() {
        return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
    @Override public LayoutParams generateLayoutParams(AttributeSet attrs) { return new MarginLayoutParams(getContext(), attrs); }
    @Override protected LayoutParams generateLayoutParams(LayoutParams params) {
        return params instanceof MarginLayoutParams ? new MarginLayoutParams((MarginLayoutParams) params)
                : new MarginLayoutParams(params);
    }
    @Override protected boolean checkLayoutParams(LayoutParams params) { return params instanceof MarginLayoutParams; }
}
