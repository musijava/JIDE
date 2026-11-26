package com.jide.app.ui;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.view.Menu;
import android.widget.Toolbar;
import com.jide.app.R;

public final class ToolbarTheme {

    /**
     * 禁用态口径：置灰用同一个 alpha —— 工具栏图标（撤销/重做）与右上角自绘弹窗里的
     * 禁用项走同一处，免得“按钮看着能点、其实点不动”。
     * Disabled state uses one alpha for every greyed item: toolbar icons (undo/redo) and the
     * disabled entries of the top-right popup share it, so nothing looks clickable while it is not.
     */
    public static final float DISABLED_ALPHA = 0.4f;

    private ToolbarTheme() { }

    /**
     * 工具栏菜单项的启用态：禁用时图标置灰（{@link #DISABLED_ALPHA}），
     * 启用时恢复主题图标色。只 `setEnabled` 是不够的 —— 平台菜单项不会自己改图标颜色，
     * 看上去跟可点的一模一样。
     * Enabled state of a toolbar menu item: a disabled icon is greyed with {@link #DISABLED_ALPHA},
     * an enabled one returns to the theme icon color. `setEnabled` alone is not enough: platform
     * menu items keep their icon color and then look exactly like clickable ones.
     */
    public static void applyItemState(Activity act, android.view.MenuItem item, boolean enabled, boolean dark) {
        if (item == null) return;
        item.setEnabled(enabled);
        Drawable d = item.getIcon();
        if (d == null) return;
        // 旧平台的矢量图会在菜单实例间共享 alpha 与 tint。
        // Older platform vectors can share alpha and tint across menu instances.
        d.mutate();
        d.setTint(act.getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light));
        d.setAlpha(enabled ? 255 : (int) (255 * DISABLED_ALPHA));
    }

    /**
     * @param dark 深色（true）还是浅色（false） / Whether the theme is dark (true) or light (false).
     */
    public static void apply(Activity act, Toolbar tb, boolean dark) {
        apply(act, tb, dark, false);
    }

    /**
     * 编辑器把内容绘制在透明的导航区之后。
     * The editor draws its content behind the transparent navigation area.
     */
    public static void applyEditor(Activity act, Toolbar tb, boolean dark) {
        apply(act, tb, dark, true);
    }

    private static void apply(Activity act, Toolbar tb, boolean dark, boolean transparentNavigation) {
        applyStatusBar(act, dark);
        applyNavigationBar(act, dark, transparentNavigation);
        if (tb == null) return;
        android.content.res.Resources res = act.getResources();
        tb.setBackgroundColor(res.getColor(dark ? R.color.toolbar_bg_dark : R.color.toolbar_bg_light));
        tb.setTitleTextAppearance(act, R.style.ToolbarTitleText);
        int fg = res.getColor(dark ? R.color.icon_dark : R.color.icon_light);
        tb.setTitleTextColor(fg);
        tb.setSubtitleTextColor(fg);
        tint(tb.getNavigationIcon(), fg);
        Menu menu = tb.getMenu();
        for (int i = 0; i < menu.size(); i++) tint(menu.getItem(i).getIcon(), fg);
        // 溢出（三点）弹窗的主题。
        // Theme of the overflow (three-dot) popup.
        tb.setPopupTheme(dark ? R.style.PopupThemeDark : 0);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            // 用自己的三点图标才能着色。
            // Own three-dot icon, which can be tinted.
            tb.setOverflowIcon(act.getDrawable(R.drawable.ic_more));
            tint(tb.getOverflowIcon(), fg);
        }
        IconButtonStyle.bindToolbar(tb, dark);
    }

    /**
     * 控制台沿用 Android 原生的标题/副标题字号与副标题次要色。
     * Console retains Android's native title/subtitle sizes and secondary subtitle color.
     */
    public static void applyConsole(Activity act, Toolbar tb, boolean dark) {
        apply(act, tb, dark);
        if (tb == null) return;
        tb.setTitleTextAppearance(act, android.R.style.TextAppearance_Material_Widget_ActionBar_Title);
        tb.setSubtitleTextAppearance(act, android.R.style.TextAppearance_Material_Widget_ActionBar_Subtitle);
        // TextAppearance 也会重置已有的文字颜色，所以最后再设回所选主题的颜色。
        // TextAppearance also resets existing text colors; restore the selected theme last.
        tb.setTitleTextColor(act.getResources().getColor(dark ? R.color.icon_dark : R.color.icon_light));
        tb.setSubtitleTextColor(act.getResources().getColor(
                dark ? R.color.settings_desc_dark : R.color.settings_desc));
    }

    /**
     * 状态栏与工具栏同色，其余系统界面标志保持不变。
     * The status bar matches the toolbar; other system UI flags are left as they are.
     */
    public static void applyStatusBar(Activity act, boolean dark) {
        android.view.Window window = act.getWindow();
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(act.getResources().getColor(
                dark ? R.color.toolbar_bg_dark : R.color.toolbar_bg_light));
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            android.view.View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(dark
                    ? flags & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    : flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setStatusBarContrastEnforced(false);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) controller.setSystemBarsAppearance(dark ? 0
                    : android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
        }
    }

    /**
     * 侧边栏与 Activity 窗口共用，导航背景与图标要一起更新。
     * Sidebars share the activity window; update its navigation background and icons together.
     */
    public static void applyNavigationBar(Activity act, boolean dark) {
        applyNavigationBar(act, dark, false);
    }

    public static void applyNavigationBar(Activity act, boolean dark, boolean transparent) {
        android.view.Window window = act.getWindow();
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        // 不透明窗口在 API 26 之前需要深色背景，因为该版本只支持浅色图标。
        // Opaque windows need a dark background before API 26, which only supports light icons.
        boolean light = !dark && android.os.Build.VERSION.SDK_INT >= 26;
        int color = transparent ? android.graphics.Color.TRANSPARENT
                : act.getResources().getColor(light ? R.color.window_bg : R.color.window_bg_dark);
        window.setNavigationBarColor(color);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            android.view.View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(light
                    ? flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    : flags & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) window.setNavigationBarDividerColor(color);
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) controller.setSystemBarsAppearance(light
                    ? android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
    }

    private static void tint(Drawable d, int color) {
        if (d != null) d.setTint(color);
    }
}
