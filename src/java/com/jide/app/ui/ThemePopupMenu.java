package com.jide.app.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import com.jide.app.R;

public final class ThemePopupMenu {

    public static final class Item {
        final int titleRes;
        final CharSequence title;
        final Runnable action;
        final boolean enabled;
        final int trailingIcon, trailingDescription;
        final Runnable trailingAction;
        final boolean trailingEnabled;
        public Item(int titleRes, Runnable action) { this(titleRes, action, true); }
        public Item(int titleRes, Runnable action, boolean enabled) {
            this.titleRes = titleRes;
            this.title = null;
            this.action = action;
            this.enabled = enabled;
            this.trailingIcon = this.trailingDescription = 0;
            this.trailingAction = null;
            this.trailingEnabled = false;
        }
        public Item(CharSequence title, Runnable action) { this(title, action, true); }
        public Item(CharSequence title, Runnable action, boolean enabled) {
            this(title, action, enabled, 0, 0, null, false);
        }
        private Item(CharSequence title, Runnable action, boolean enabled, int trailingIcon,
                int trailingDescription, Runnable trailingAction, boolean trailingEnabled) {
            this.titleRes = 0;
            this.title = title;
            this.action = action;
            this.enabled = enabled;
            this.trailingIcon = trailingIcon;
            this.trailingDescription = trailingDescription;
            this.trailingAction = trailingAction;
            this.trailingEnabled = trailingEnabled;
        }
    }

    private final Context mContext;
    private final boolean mDark;
    private final List<Item> mItems = new ArrayList<Item>();
    private int mWidthDp = 190;
    private int mWidthPx;
    private int mMaxHeightDp;
    private Runnable mOnDismiss;
    private PopupWindow mWindow;

    public ThemePopupMenu(Context context, boolean dark) {
        mContext = context;
        mDark = dark;
    }

    public ThemePopupMenu add(int titleRes, Runnable action) {
        mItems.add(new Item(titleRes, action));
        return this;
    }

    public ThemePopupMenu add(int titleRes, Runnable action, boolean enabled) {
        mItems.add(new Item(titleRes, action, enabled));
        return this;
    }

    public ThemePopupMenu add(CharSequence title, Runnable action) {
        return add(title, action, true);
    }

    public ThemePopupMenu add(CharSequence title, Runnable action, boolean enabled) {
        mItems.add(new Item(title, action, enabled));
        return this;
    }

    /**
     * 行内动作与图标动作共用普通菜单样式与同一次关闭会话。
     * Independent row and icon actions share the normal menu styling and dismissal session.
     */
    public ThemePopupMenu addWithTrailingAction(CharSequence title, Runnable action, boolean enabled,
            int iconRes, int descriptionRes, Runnable trailing, boolean trailingEnabled) {
        mItems.add(new Item(title, action, enabled, iconRes, descriptionRes, trailing, trailingEnabled));
        return this;
    }

    public ThemePopupMenu widthDp(int dp) {
        mWidthDp = dp;
        mWidthPx = 0;
        return this;
    }

    /**
     * 与控件的测量宽度精确对齐，包括分数像素密度屏。
     * Match a measured control exactly, including on fractional-density displays.
     */
    public ThemePopupMenu widthPx(int px) {
        mWidthPx = Math.max(1, px);
        return this;
    }

    /**
     * 可选的高度上限；贴锚点的菜单同时适配当前可见窗口。
     * Optional height ceiling; anchored menus also fit the currently visible window.
     */
    public ThemePopupMenu maxHeightDp(int dp) {
        mMaxHeightDp = Math.max(0, dp);
        return this;
    }

    /**
     * 取消时调用一次，或在选中项的同步动作执行完毕后调用。
     * Called once on cancellation, or after the chosen item's synchronous action completes.
     */
    public ThemePopupMenu setOnDismissListener(Runnable listener) {
        mOnDismiss = listener;
        return this;
    }

    public boolean isShowing() { return mWindow != null && mWindow.isShowing(); }

    public void dismiss() {
        PopupWindow previous = mWindow;
        mWindow = null;
        if (previous != null) previous.dismiss();
    }

    /**
     * 自定义定位可保持编辑器焦点，同时共用全部菜单样式与条目。
     * Custom positioning may keep editor focus while sharing every menu style and item.
     */
    public PopupWindow createWindow(boolean focusable) {
        return createWindow(focusable, 0);
    }

    private PopupWindow createWindow(boolean focusable, int maximumHeightPx) {
        dismiss();
        float density = mContext.getResources().getDisplayMetrics().density;
        LayoutInflater inflater = LayoutInflater.from(mContext);
        View content = inflater.inflate(R.layout.popup_menu, null, false);
        LinearLayout items = (LinearLayout) content.findViewById(R.id.popup_items);
        if (mMaxHeightDp > 0 || maximumHeightPx > 0) {
            int configured = (int) (mMaxHeightDp * density + 0.5f);
            final int maximum = configured > 0 && maximumHeightPx > 0
                    ? Math.min(configured, maximumHeightPx) : Math.max(configured, maximumHeightPx);
            ScrollView scroll = new ScrollView(mContext) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int available = View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.UNSPECIFIED
                            ? maximum : Math.min(maximum, View.MeasureSpec.getSize(heightSpec));
                    super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST));
                }
            };
            scroll.setFillViewport(false);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content = scroll;
        }
        final PopupWindow window = new PopupWindow(content,
                mWidthPx > 0 ? mWidthPx : (int) (mWidthDp * density + 0.5f),
                ViewGroup.LayoutParams.WRAP_CONTENT, focusable);
        mWindow = window;
        final Runnable onDismiss = mOnDismiss;
        final class DismissSession {
            boolean inAction, deferred, delivered;
            void deliver() {
                if (delivered) return;
                delivered = true;
                if (onDismiss != null) onDismiss.run();
            }
            void dismissed() {
                if (inAction) deferred = true;
                else deliver();
            }
            void actionFinished() {
                inAction = false;
                if (deferred) deliver();
            }
            void choose(Runnable action) {
                if (delivered || inAction || !window.isShowing()) return;
                inAction = true;
                try {
                    window.dismiss();
                    if (action != null) action.run();
                } finally { actionFinished(); }
            }
            void bind(View view, Runnable action, boolean enabled) {
                view.setEnabled(enabled);
                view.setClickable(enabled);
                view.setFocusable(enabled);
                if (enabled) view.setOnClickListener(ignored -> choose(action));
            }
        }
        final DismissSession dismissal = new DismissSession();
        window.setOnDismissListener(new PopupWindow.OnDismissListener() {
            @Override public void onDismiss() {
                if (mWindow == window) mWindow = null;
                dismissal.dismissed();
            }
        });
        // PopupWindow 会提升其背景包裹层的高程。该包裹层的轮廓由不透明的圆角 drawable 提供；
        // 只有内容背景的透明窗口无法提供轮廓。
        // PopupWindow elevates its background wrapper. An opaque rounded drawable supplies
        // that wrapper's outline; a transparent window with only a content background cannot.
        window.setBackgroundDrawable(mContext.getResources().getDrawable(
                mDark ? R.drawable.bg_popup_dark : R.drawable.bg_popup));
        window.setOutsideTouchable(true);
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        window.setElevation(10 * density);
        window.setAnimationStyle(R.style.MenuPopupAnimation);
        for (int i = 0; i < mItems.size(); i++) {
            final Item it = mItems.get(i);
            TextView row = (TextView) inflater.inflate(R.layout.item_popup_menu, items, false);
            if (it.titleRes != 0) row.setText(it.titleRes);
            else row.setText(it.title);
            row.setTextColor(mContext.getResources().getColor(
                    mDark ? R.color.settings_title_dark : R.color.settings_title));
            row.setBackgroundResource(mDark ? R.drawable.bg_popup_menu_item_dark
                    : R.drawable.bg_popup_menu_item);
            // 禁用态口径只有一处。
            // The disabled appearance is defined in exactly one place.
            if (!it.enabled) row.setAlpha(ToolbarTheme.DISABLED_ALPHA);
            if (it.trailingIcon == 0) {
                dismissal.bind(row, it.action, it.enabled);
                items.addView(row);
                continue;
            }
            LinearLayout line = new LinearLayout(mContext);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, 0, Math.round(4 * density), 0);
            line.setBackgroundResource(mDark ? R.drawable.bg_popup_menu_item_dark : R.drawable.bg_popup_menu_item);
            line.setContentDescription(it.title);
            dismissal.bind(line, it.action, it.enabled);
            row.setBackgroundResource(0);
            row.setPadding(row.getPaddingLeft(), row.getPaddingTop(), 0, row.getPaddingBottom());
            row.setEnabled(it.enabled);
            row.setClickable(false);
            row.setFocusable(false);
            row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(row, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            ImageView trailing = new ImageView(mContext);
            trailing.setImageResource(it.trailingIcon);
            trailing.setImageTintList(ColorStateList.valueOf(mContext.getResources().getColor(
                    mDark ? R.color.settings_title_dark : R.color.settings_title)));
            trailing.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int iconPadding = Math.round(12 * density);
            trailing.setPadding(iconPadding, iconPadding, iconPadding, iconPadding);
            trailing.setContentDescription(mContext.getString(it.trailingDescription) + " " + it.title);
            IconButtonStyle.apply(trailing, mDark);
            dismissal.bind(trailing, it.trailingAction, it.trailingEnabled);
            if (!it.trailingEnabled) trailing.setAlpha(ToolbarTheme.DISABLED_ALPHA);
            int touch = Math.round(44 * density);
            line.addView(trailing, new LinearLayout.LayoutParams(touch, touch));
            items.addView(line);
        }
        return window;
    }

    /**
     * 贴着锚点显示；alignRight=true 时弹窗右缘与锚点右缘对齐。
     * Shows next to the anchor; when alignRight=true the popup's right edge aligns
     * with the anchor's right edge.
     */
    public void show(View anchor, boolean alignRight) {
        showAnchored(anchor, alignRight, false);
    }

    /**
     * 底部浮动控件向上展开，不受下拉父级滚动影响。
     * Bottom floating controls open upwards, independently of dropdown parent scrolling.
     */
    public void showAbove(View anchor, boolean alignRight) {
        showAnchored(anchor, alignRight, true);
    }

    private void showAnchored(View anchor, boolean alignRight, boolean forceAbove) {
        float density = mContext.getResources().getDisplayMetrics().density;
        int margin = Math.max(1, Math.round(8 * density));
        int gap = forceAbove ? Math.max(1, Math.round(4 * density)) : 0;
        Rect bounds = new Rect(); anchor.getWindowVisibleDisplayFrame(bounds);
        if (bounds.width() <= 0 || bounds.height() <= 0)
            bounds.set(0, 0, mContext.getResources().getDisplayMetrics().widthPixels,
                    mContext.getResources().getDisplayMetrics().heightPixels);
        // 极小窗口至少保留一像素的视口，而不是生成负的测量规格。
        // Tiny windows retain at least a one-pixel viewport rather than creating negative specs.
        int left = bounds.left + Math.min(margin, Math.max(0, (bounds.width() - 1) / 2));
        int right = bounds.right - Math.min(margin, Math.max(0, (bounds.width() - 1) / 2));
        int top = bounds.top + Math.min(margin, Math.max(0, (bounds.height() - 1) / 2));
        int bottom = bounds.bottom - Math.min(margin, Math.max(0, (bounds.height() - 1) / 2));
        int[] screen = new int[2]; anchor.getLocationOnScreen(screen);
        int above = Math.max(0, Math.min(bottom, screen[1] - gap) - top);
        int below = Math.max(0, bottom - Math.max(top, screen[1] + anchor.getHeight()));
        int available = Math.max(1, forceAbove ? above : Math.max(above, below));
        PopupWindow window = createWindow(true, available);
        int width = Math.max(1, Math.min(window.getWidth(), right - left));
        View content = window.getContentView();
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST));
        int height = Math.max(1, content.getMeasuredHeight());
        int x = alignRight ? screen[0] + anchor.getWidth() - width : screen[0];
        x = Math.max(left, Math.min(x, right - width));
        boolean upwards = forceAbove || height > below;
        int desiredY = upwards ? screen[1] - gap - height : screen[1] + anchor.getHeight();
        int y = Math.max(top, Math.min(desiredY, bottom - height));
        window.setWidth(width); window.setHeight(height);
        if (Build.VERSION.SDK_INT >= 23) window.setIsLaidOutInScreen(true);
        else {
            int[] inWindow = new int[2]; anchor.getLocationInWindow(inWindow);
            x -= screen[0] - inWindow[0]; y -= screen[1] - inWindow[1];
        }
        window.showAtLocation(anchor, Gravity.TOP | Gravity.LEFT, x, y);
    }
}
