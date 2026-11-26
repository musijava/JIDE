package com.jide.app.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import com.jide.app.R;

public final class SearchToolbarRow extends ViewGroup {
    // 固定的子视图顺序: 前导图标、输入框、各个控件、尾部图标。
    // Persistent child order: leading icon, input box, individual controls, trailing icon.
    private int fieldViewportHeight;
    private final int controlGap;
    private final int closeGap;
    private int leadingGap;
    private final int rowGap;
    private final int minimumFieldWidth;
    private SearchToolbarGeometry.Plan plan;

    public SearchToolbarRow(Context context, AttributeSet attrs) {
        super(context, attrs);
        fieldViewportHeight = getResources().getDimensionPixelSize(R.dimen.search_field_content_height);
        controlGap = getResources().getDimensionPixelSize(R.dimen.search_control_gap);
        closeGap = getResources().getDimensionPixelSize(R.dimen.search_close_gap);
        leadingGap = getResources().getDimensionPixelSize(R.dimen.search_expand_gap);
        rowGap = getResources().getDimensionPixelSize(R.dimen.search_row_gap);
        minimumFieldWidth = getResources().getDimensionPixelSize(R.dimen.search_input_min_width)
                + getResources().getDimensionPixelSize(R.dimen.search_history_size);
    }

    /**
     * 前导间隙与替换用的槽位共用已经取整的内边距像素。
     * The leading gap shares the already-rounded padding pixels with the replacement gutter.
     */
    public void setLeadingGap(int gap) {
        int pixels = Math.max(0, gap);
        if (leadingGap == pixels) return;
        leadingGap = pixels;
        requestLayout();
    }

    public void setFieldViewportHeight(int height) {
        int contentHeight = Math.max(0, height);
        if (fieldViewportHeight == contentHeight) return;
        fieldViewportHeight = contentHeight;
        requestLayout();
    }

    private int childWidthSpec(View child, int maximum) {
        int width = child.getLayoutParams().width;
        return width >= 0 ? MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
                : MeasureSpec.makeMeasureSpec(Math.max(0, maximum), MeasureSpec.AT_MOST);
    }

    private void measureNatural(View child, int maximumWidth) {
        int height = child.getLayoutParams().height;
        child.measure(childWidthSpec(child, maximumWidth), height >= 0
                ? MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
                : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    }

    /**
     * 直接量取各控件的自然宽度；控件不会拿到被压缩的视口。
     * Natural widths are measured directly; controls never get a compressed viewport.
     */
    private int measureControls(int contentWidth, int[] widths, int[] heights) {
        View leading = getChildAt(0);
        measureNatural(leading, contentWidth);
        int maximum = Math.max(0, contentWidth - leading.getMeasuredWidth() - leadingGap);
        int naturalWidth = 0;
        for (int index = 2; index < getChildCount() - 1; index++) {
            View control = getChildAt(index);
            measureNatural(control, maximum);
            int slot = index - 2;
            if (widths != null) widths[slot] = control.getMeasuredWidth();
            if (heights != null) heights[slot] = control.getMeasuredHeight();
            naturalWidth += controlGap + control.getMeasuredWidth();
        }
        return naturalWidth;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int contentWidth = Math.max(0, width - getPaddingLeft() - getPaddingRight());
        int count = getChildCount() - 3;
        int[] widths = new int[count];
        int[] heights = new int[count];
        int reserve = measureControls(contentWidth, widths, heights);
        View leading = getChildAt(0);
        View trailing = getChildAt(getChildCount() - 1);
        measureNatural(trailing, contentWidth);
        int fieldHeight = Math.max(fieldViewportHeight,
                Math.max(leading.getMeasuredHeight(), trailing.getMeasuredHeight()));
        plan = SearchToolbarGeometry.layout(contentWidth, leading.getMeasuredWidth() + leadingGap,
                trailing.getMeasuredWidth() + closeGap, minimumFieldWidth, fieldHeight,
                controlGap, rowGap, reserve, widths, heights);
        getChildAt(1).measure(MeasureSpec.makeMeasureSpec(plan.fieldWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(fieldHeight, MeasureSpec.EXACTLY));
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
                resolveSize(plan.height + getPaddingTop() + getPaddingBottom(), heightMeasureSpec));
    }

    private void layoutChild(View child, int logicalLeft, int top, int width, int height) {
        int physicalLeft = getLayoutDirection() == LAYOUT_DIRECTION_RTL
                ? getWidth() - getPaddingRight() - logicalLeft - width
                : getPaddingLeft() + logicalLeft;
        child.layout(physicalLeft, getPaddingTop() + top, physicalLeft + width,
                getPaddingTop() + top + height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (plan == null) return;
        View leading = getChildAt(0);
        View field = getChildAt(1);
        View trailing = getChildAt(getChildCount() - 1);
        layoutChild(leading, 0, (plan.firstLineHeight - leading.getMeasuredHeight()) / 2,
                leading.getMeasuredWidth(), leading.getMeasuredHeight());
        layoutChild(field, leading.getMeasuredWidth() + leadingGap, plan.fieldTop,
                field.getMeasuredWidth(), field.getMeasuredHeight());
        int contentWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        layoutChild(trailing, contentWidth - trailing.getMeasuredWidth(),
                (plan.firstLineHeight - trailing.getMeasuredHeight()) / 2,
                trailing.getMeasuredWidth(), trailing.getMeasuredHeight());
        for (int index = 2; index < getChildCount() - 1; index++) {
            View control = getChildAt(index);
            layoutChild(control, plan.controlLeft[index - 2], plan.controlTop[index - 2],
                    control.getMeasuredWidth(), control.getMeasuredHeight());
        }
    }

    @Override protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    @Override public LayoutParams generateLayoutParams(AttributeSet attrs) {
        return new LayoutParams(getContext(), attrs);
    }
}
