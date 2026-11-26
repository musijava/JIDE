package com.jide.app.ui;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

final class EditorWindowInsets {
    private final View content;
    private final int baseLeft, baseTop, baseRight, baseBottom;
    private int navigationBarInset;

    static void configure(Activity activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
        } else {
            View decor = activity.getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    EditorWindowInsets(View content) {
        this.content = content;
        baseLeft = content.getPaddingLeft();
        baseTop = content.getPaddingTop();
        baseRight = content.getPaddingRight();
        baseBottom = content.getPaddingBottom();
    }

    /**
     * 编辑器滚动可以露出它的最后一行, 而不必给窗口背景补内边距。
     * Editor scrolling can expose its last line without padding the window's background.
     */
    int navigationBarInset() {
        return navigationBarInset;
    }

    void apply(WindowInsets insets) {
        if (insets == null) return;
        int left, top, right, bottom;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets safe = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            left = safe.left;
            top = safe.top;
            right = safe.right;
            // ime() 已包含导航区域; 绝不要再叠加一次导航栏高度。
            // ime() already includes the navigation area; never add navigation height again.
            boolean imeVisible = insets.isVisible(WindowInsets.Type.ime());
            bottom = imeVisible ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
            navigationBarInset = imeVisible ? 0
                    : insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        } else {
            left = insets.getSystemWindowInsetLeft();
            top = insets.getSystemWindowInsetTop();
            right = insets.getSystemWindowInsetRight();
            int systemBottom = insets.getSystemWindowInsetBottom();
            boolean imeVisible = systemBottom > insets.getStableInsetBottom();
            bottom = imeVisible ? systemBottom : 0;
            navigationBarInset = imeVisible ? 0 : systemBottom;
        }
        left += baseLeft;
        top += baseTop;
        right += baseRight;
        bottom += baseBottom;
        if (content.getPaddingLeft() != left || content.getPaddingTop() != top
                || content.getPaddingRight() != right || content.getPaddingBottom() != bottom) {
            content.setPadding(left, top, right, bottom);
        }
    }
}
