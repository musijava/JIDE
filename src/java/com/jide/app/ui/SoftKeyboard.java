package com.jide.app.ui;

public final class SoftKeyboard {

    private SoftKeyboard() { }

    /**
     * 键盘是否弹起。
     * Whether the soft keyboard is up.
     *
     * @param rootHeight   根视图高度(px) / Root view height (px)
     * @param visibleBottom 可见区域底边(px, 屏幕坐标) / Bottom edge of the visible area (px, screen coordinates)
     * @param visibleTop    可见区域顶边(px, 屏幕坐标) / Top edge of the visible area (px, screen coordinates)
     * @param thresholdPx  超过这个高度差才算键盘(躲开状态栏/导航栏的小幅变化) / Above this gap counts as keyboard
     */
    /**
     * 键盘是否弹起(按 IME 顶起来的高度判定): `WindowInsets` 给的那个底边高度 > 阈值就是弹起。
     * 与 {@link #isUp} 一起用(任一为真即视为弹起): `adjustResize` 下窗口被压缩时 insets 可能报 0,
     * 而可见区域那条又依赖屏幕高度, 两条信号互补。
     * Whether the keyboard is up, judged by the height the IME pushes up: the bottom inset height from
     * `WindowInsets` above the threshold means it is up.
     * Used together with {@link #isUp} (either one true means up): under `adjustResize` the insets may
     * report 0 while the window is compressed, and the visible-area signal depends on the screen height,
     * so the two signals complement each other.
     */
    public static boolean isUpFromIme(int imeBottomPx, int thresholdPx) {
        return imeBottomPx > thresholdPx;
    }

    /**
     * 判定阈值: 取"屏幕高度的 1/8"与 80dp 里的较大者(躲开状态栏/导航栏, 又容得下小键盘)。
     * Threshold: the larger of `1/8 of the screen height` and 80dp (clears the status and navigation
     * bars while still accommodating a small keyboard).
     */
    public static int threshold(int screenHeightPx, int dp80Px) {
        int byScreen = (screenHeightPx > 0) ? (screenHeightPx / 8) : 0;
        return Math.max(dp80Px, byScreen);
    }

    public static boolean isUp(int rootHeight, int visibleBottom, int visibleTop, int thresholdPx) {
        if (rootHeight <= 0) return false;
        int visibleHeight = visibleBottom - visibleTop;
        if (visibleHeight <= 0) return false;
        return (rootHeight - visibleHeight) > thresholdPx;
    }
}
