package com.jide.app.ui;

import android.content.Context;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.jide.app.R;
import java.util.ArrayList;
import java.util.List;

public final class TabListPopup<T> {
    public static final class Entry<T> {
        public final T identity;
        public final CharSequence title;
        public final boolean dirty, pinned, active;

        public Entry(T identity, CharSequence title, boolean dirty, boolean pinned, boolean active) {
            this.identity = identity;
            this.title = title;
            this.dirty = dirty;
            this.pinned = pinned;
            this.active = active;
        }
    }

    public interface Listener<T> {
        void onSelect(T identity);
        void onClose(T identity);
    }

    private final Context context;
    private final View anchor;
    /**
     * 展开状态下按钮会旋转；其条带父容器保持未变换，作为锚点。
     * The button rotates for the open state; its strip parent remains an untransformed anchor.
     */
    private final View popupAnchor;
    private final boolean dark;
    private final Listener<T> listener;
    private final List<Entry<T>> entries = new ArrayList<Entry<T>>();
    private final ListView list;
    private final PopupWindow window;
    private final Rows rows = new Rows();
    private Runnable dismissed;

    public TabListPopup(Context context, View anchor, boolean dark, Listener<T> listener) {
        this.context = context;
        this.anchor = anchor;
        this.popupAnchor = anchor.getParent() instanceof View ? (View) anchor.getParent() : anchor;
        this.dark = dark;
        this.listener = listener;
        list = new ListView(context);
        list.setDivider(null);
        list.setPadding(dp(4), dp(4), dp(4), dp(4));
        list.setClipToPadding(false);
        list.setBackground(null);
        list.setAdapter(rows);
        window = new PopupWindow(list, 1, 1, true);
        // 带阴影的窗口包装层负责圆角轮廓；列表 padding 保持恰好 4dp。
        // The elevated window wrapper owns the rounded outline; list padding stays exactly 4dp.
        window.setBackgroundDrawable(context.getResources().getDrawable(
                dark ? R.drawable.bg_popup_dark : R.drawable.bg_popup));
        window.setOutsideTouchable(true);
        window.setElevation(dp(10));
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        window.setAnimationStyle(R.style.TabListPopupAnimation);
        window.setOnDismissListener(new PopupWindow.OnDismissListener() {
            @Override public void onDismiss() {
                entries.clear();
                if (dismissed != null) dismissed.run();
            }
        });
    }

    private int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public boolean isDarkTheme() { return dark; }
    public boolean isShowing() { return window.isShowing(); }
    public void setOnDismissListener(Runnable listener) { dismissed = listener; }

    /**
     * 反映当前顺序、脏标记、活动页签与固定状态，但不重建窗口。
     * Reflect the current order, dirty marks, active tab and pin without replacing the window.
     */
    public void update(List<Entry<T>> current) {
        entries.clear();
        entries.addAll(current);
        rows.notifyDataSetChanged();
        if (entries.isEmpty()) dismiss();
        else if (isShowing()) {
            int[] size = dimensions();
            window.update(popupAnchor, size[2], dp(4), size[0], size[1]);
        }
    }

    public boolean show() {
        if (entries.isEmpty() || anchor.getWindowToken() == null || anchor.getWidth() <= 0
                || anchor.getVisibility() != View.VISIBLE || popupAnchor.getWindowToken() == null
                || popupAnchor.getWidth() <= 0 || popupAnchor.getHeight() <= 0) return false;
        int[] size = dimensions();
        window.setWidth(size[0]);
        window.setHeight(size[1]);
        // 使用未旋转的条带父容器：否则按钮 180° 箭头动画会把它的屏幕原点
        // 移到对角，且 PopupWindow 会多算一个按钮高度。
        // Use the unrotated strip parent: the button's 180° arrow animation otherwise moves
        // its screen origin to the opposite corner and PopupWindow adds one button height.
        window.showAsDropDown(popupAnchor, size[2], dp(4), Gravity.LEFT);
        return isShowing();
    }

    private int[] dimensions() {
        Rect visible = new Rect();
        anchor.getWindowVisibleDisplayFrame(visible);
        int margin = Math.min(dp(8), Math.max(0, (visible.width() - 1) / 2));
        int width = Math.min(measuredWidth(), Math.max(1, visible.width() - margin * 2));
        int[] popupLocation = new int[2];
        popupAnchor.getLocationOnScreen(popupLocation);
        // 按钮的水平边界取自其未变换的布局坐标；
        // getLocationOnScreen(anchor) 会带上箭头的旋转矩阵。
        // Derive the button's horizontal bounds from its untransformed layout coordinates;
        // getLocationOnScreen(anchor) includes the arrow's rotation matrix.
        int buttonRight = popupLocation[0]
                + (popupAnchor == anchor ? anchor.getWidth() : anchor.getRight() - popupAnchor.getScrollX());
        int left = Math.max(visible.left + margin,
                Math.min(buttonRight - width, visible.right - margin - width));
        int below = visible.bottom - popupLocation[1] - popupAnchor.getHeight() - dp(4);
        int above = popupLocation[1] - visible.top - dp(4);
        int available = Math.max(1, Math.max(below, above));
        int rowHeight = context.getResources().getDimensionPixelSize(R.dimen.tab_list_item_height);
        int height = Math.min(entries.size() * rowHeight + dp(8),
                Math.min(available, Math.max(1, visible.height() * 3 / 5)));
        return new int[] { width, height, left - popupLocation[0] };
    }

    private int measuredWidth() {
        int width = 0;
        View row = null;
        int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        for (int i = 0; i < entries.size(); i++) {
            // 只绑定实际显示的 Spanned 标签与控件。不受约束的行测量
            // 会带上度量 span、脏标记、固定可见性与关闭按钮。
            // Bind exactly the displayed Spanned label and controls. An unconstrained row
            // measure includes metric spans, the dirty mark, pin visibility and close button.
            row = rows.getView(i, row, list);
            row.measure(unspecified, unspecified);
            width = Math.max(width, row.getMeasuredWidth());
        }
        Rect backgroundPadding = new Rect();
        if (window.getBackground() != null) window.getBackground().getPadding(backgroundPadding);
        return Math.max(1, width + list.getPaddingLeft() + list.getPaddingRight()
                + backgroundPadding.left + backgroundPadding.right);
    }

    public void dismiss() { window.dismiss(); }

    /**
     * 在 Activity 离开或切换主题时释放编辑器标识与监听器。
     * Release editor identities and listeners when the Activity leaves or changes theme.
     */
    public void dispose() {
        dismissed = null;
        window.setOnDismissListener(null);
        window.setAnimationStyle(0);
        window.dismiss();
        entries.clear();
        list.setAdapter(null);
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Entry<T> getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView != null ? convertView
                    : LayoutInflater.from(context).inflate(R.layout.item_tab_list, parent, false);
            final Entry<T> entry = getItem(position);
            int color = context.getResources().getColor(entry.active ? R.color.tab_active_text
                    : dark ? R.color.settings_title_dark : R.color.settings_title);
            // 键盘焦点用 ListView 的 selected 状态；activated 状态标记当前活动页签。
            // ListView owns selected state for keyboard focus; activated marks the active tab.
            row.setActivated(entry.active);
            row.setContentDescription(entry.title);
            row.setBackgroundResource(dark ? R.drawable.bg_tab_list_item_dark : R.drawable.bg_tab_list_item);
            TextView title = (TextView) row.findViewById(R.id.tab_list_title);
            android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder(entry.title);
            // 条带的活动底色是中性色；此列表保留自己的蓝色活动行。
            // 只给复制出的前缀 span 重新着色，保留其大小、区间与条带标签。
            // The strip has a neutral active surface; this list keeps its blue active row.
            // Recolor only the copied prefix spans, preserving their size, range and the strip label.
            if (entry.active) {
                int prefixColor = context.getResources().getColor(R.color.tab_path_active_text);
                for (android.text.style.ForegroundColorSpan span : label.getSpans(
                        0, label.length(), android.text.style.ForegroundColorSpan.class)) {
                    int start = label.getSpanStart(span), end = label.getSpanEnd(span);
                    int flags = label.getSpanFlags(span);
                    label.removeSpan(span);
                    label.setSpan(new android.text.style.ForegroundColorSpan(prefixColor), start, end, flags);
                }
            }
            if (entry.dirty) label.append(" *");
            title.setText(label);
            title.setTextColor(color);
            ImageView pin = (ImageView) row.findViewById(R.id.tab_list_pin);
            pin.setVisibility(entry.pinned ? View.VISIBLE : View.GONE);
            if (pin.getDrawable() != null) pin.getDrawable().setTint(color);
            ImageButton close = (ImageButton) row.findViewById(R.id.tab_list_close);
            close.setContentDescription(context.getString(R.string.tabs_close, entry.title));
            close.setBackgroundResource(dark || entry.active
                    ? R.drawable.bg_icon_button_dark : R.drawable.bg_icon_button);
            if (close.getDrawable() != null) close.getDrawable().setTint(color);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    dismiss();
                    listener.onSelect(entry.identity);
                }
            });
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { listener.onClose(entry.identity); }
            });
            return row;
        }
    }
}
