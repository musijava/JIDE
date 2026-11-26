package com.jide.app.ui;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.jide.app.R;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class AppToast {
    public static final int LENGTH_SHORT = 0, LENGTH_LONG = 1;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicLong REQUEST = new AtomicLong();
    // 以下全部状态都限于主线程；生命周期记录从不持有 Activity。
    // All state below is main-thread confined; lifecycle bookkeeping never retains an Activity.
    private static final WeakHashMap<Activity, Boolean> RESUMED = new WeakHashMap<>();
    private static boolean registered;
    private static Message active;

    private AppToast() { }

    /**
     * 在 Application.onCreate 期间注册，早于任何 Activity 暂停或接收异步结果。
     * Register during Application.onCreate, before an Activity can pause or receive async results.
     */
    public static void initialize(Application application) { register(application); }

    public static void show(Context context, int resource, int duration) {
        if (context != null) show(context, context.getText(resource), duration);
    }

    public static void show(Context context, CharSequence text, int duration) {
        Activity activity = activity(context);
        if (activity == null || text == null || text.length() == 0) return;
        final WeakReference<Activity> owner = new WeakReference<>(activity);
        final String value = text.toString();
        final long request = REQUEST.incrementAndGet();
        Runnable display = () -> {
            if (request != REQUEST.get()) return;
            Activity current = owner.get();
            if (current == null || current.isFinishing() || current.isDestroyed()) return;
            register(current.getApplication());
            View host = current.getWindow().getDecorView();
            if (!RESUMED.containsKey(current) || !host.isAttachedToWindow()
                    || host.getWindowVisibility() != View.VISIBLE || !host.isShown()) return;
            if (active != null) active.dismiss();
            Message message = new Message(current, AppDialogs.toastHost(current), value, duration);
            active = message;
            message.show();
        };
        // 结果回调在 onResume 之前执行；下一个 UI 回合看到最终的生命周期状态。
        // Result callbacks run before onResume; the next UI turn sees the final lifecycle state.
        MAIN.post(display);
    }

    /**
     * 模态挂载可能发生在已有消息仍然可见的期间。
     * Modal attachment may happen while a previous message is already visible.
     */
    static void onModalHostChanged(Activity activity) {
        if (active == null || active.owner.get() != activity) return;
        final WeakReference<Activity> owner = new WeakReference<>(activity);
        MAIN.post(() -> {
            Activity current = owner.get();
            if (current != null && active != null && active.owner.get() == current) active.refreshHost();
        });
    }

    private static Activity activity(Context context) {
        // 有界遍历同时拒绝畸形的包装器环，且不保留已访问图。
        // Bound traversal also rejects malformed wrapper cycles without retaining a visited graph.
        for (int depth = 0; context != null && depth < 32; depth++) {
            if (context instanceof Activity) return (Activity) context;
            if (!(context instanceof ContextWrapper)) return null;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) return null;
            context = base;
        }
        return null;
    }

    private static void register(Application application) {
        if (registered) return;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) { RESUMED.put(activity, Boolean.TRUE); }
            @Override public void onActivityPaused(Activity activity) { RESUMED.remove(activity); clear(activity); }
            @Override public void onActivityStopped(Activity activity) { RESUMED.remove(activity); clear(activity); }
            @Override public void onActivityDestroyed(Activity activity) { RESUMED.remove(activity); clear(activity); }
            private void clear(Activity activity) { if (active != null && active.owner.get() == activity) active.dismiss(); }
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
        });
        registered = true;
    }

    private static final class Message implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnGlobalLayoutListener, Runnable {
        final WeakReference<Activity> owner;
        View host;
        final Card card;
        final PopupWindow window;
        final int duration;
        boolean dismissed;
        int x, y, width, height;

        Message(Activity activity, View host, String text, int duration) {
            owner = new WeakReference<>(activity); this.host = host; this.duration = duration;
            boolean dark = activity.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean("set_dark", true);
            card = new Card(activity, text, dark);
            window = new PopupWindow(card, -2, -2, false);
            window.setBackgroundDrawable(surface(activity, dark));
            window.setElevation(dp(activity, 6));
            window.setTouchable(false); window.setFocusable(false); window.setOutsideTouchable(false);
            window.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            if (Build.VERSION.SDK_INT >= 23) window.setIsLaidOutInScreen(true);
            window.setOnDismissListener(this::dismiss);
        }

        void show() {
            if (!openWindow()) return;
            card.setAlpha(0f); card.setTranslationY(dp(card.getContext(), 6));
            card.animate().alpha(1f).translationY(0f).setDuration(140).start();
            card.announceForAccessibility(card.text.getText());
            MAIN.postDelayed(this, timeout());
        }

        private boolean openWindow() {
            resize();
            host.addOnAttachStateChangeListener(this);
            host.getViewTreeObserver().addOnGlobalLayoutListener(this);
            try {
                window.setWidth(width); window.setHeight(height);
                window.showAtLocation(host, Gravity.TOP | Gravity.LEFT, x, y);
                return true;
            } catch (WindowManager.BadTokenException | IllegalStateException error) {
                // 正在关闭或重建的 Activity 可能在初始检查之后丢失窗口 token。
                // A closing/recreated Activity may lose its window token after the initial guard.
                dismiss();
                return false;
            }
        }

        private void unwatchHost() {
            host.removeOnAttachStateChangeListener(this);
            if (host.getViewTreeObserver().isAlive()) host.getViewTreeObserver().removeOnGlobalLayoutListener(this);
        }

        private void refreshHost() {
            if (dismissed) return;
            Activity activity = owner.get();
            View root = activity == null ? null : activity.getWindow().getDecorView();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()
                    || !RESUMED.containsKey(activity) || !root.isAttachedToWindow()
                    || !root.isShown() || root.getWindowVisibility() != View.VISIBLE) { dismiss(); return; }
            View next = AppDialogs.toastHost(activity);
            if (next == host) return;
            unwatchHost();
            window.setOnDismissListener(null);
            if (window.isShowing()) window.dismiss();
            host = next;
            window.setOnDismissListener(this::dismiss);
            // 保留现有的卡片、动画与过期时间；模态不会延长消息寿命。
            // Keep the existing card, animation and expiry; a modal does not extend message lifetime.
            openWindow();
        }

        private int timeout() {
            int value = duration == LENGTH_LONG ? 3500 : 2000;
            AccessibilityManager manager = (AccessibilityManager) card.getContext()
                    .getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (manager != null) {
                if (Build.VERSION.SDK_INT >= 29) value = manager.getRecommendedTimeoutMillis(value,
                        AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_ICONS);
                else if (manager.isTouchExplorationEnabled()) value *= 2;
            }
            return value;
        }

        private void resize() {
            Context context = card.getContext();
            Rect visible = new Rect(); host.getWindowVisibleDisplayFrame(visible);
            int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
            int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
            if (visible.width() <= 0 || visible.height() <= 0) visible.set(0, 0, screenWidth, screenHeight);
            int availableWidth = Math.min(screenWidth, visible.width());
            int availableHeight = visible.height();
            int maxWidth = Math.max(1, Math.min(dp(context, 420), availableWidth - dp(context, 32)));
            int maxHeight = Math.max(1, Math.min(dp(context, 160), availableHeight - dp(context, 48)));
            card.text.setMaxHeight(Math.max(1, maxHeight - dp(context, 20)));
            card.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
            width = card.getMeasuredWidth(); height = card.getMeasuredHeight();
            x = visible.left + (availableWidth - width) / 2;
            y = Math.max(visible.top + dp(context, 16), visible.bottom - height - dp(context, 32));
            if (Build.VERSION.SDK_INT < 23) {
                // 旧版弹窗坐标相对于所属窗口，包括多窗口下的偏移。
                // Legacy popup coordinates are local to the containing window, including multi-window offsets.
                int[] screen = new int[2], inWindow = new int[2];
                host.getLocationOnScreen(screen); host.getLocationInWindow(inWindow);
                x -= screen[0] - inWindow[0]; y -= screen[1] - inWindow[1];
            }
        }

        @Override public void onGlobalLayout() {
            if (dismissed) return;
            if (!host.isShown() || host.getWindowVisibility() != View.VISIBLE) { refreshHost(); return; }
            int oldX = x, oldY = y, oldWidth = width, oldHeight = height;
            resize();
            if (oldX != x || oldY != y || oldWidth != width || oldHeight != height)
                window.update(x, y, width, height);
        }

        @Override public void run() {
            if (!dismissed) card.animate().alpha(0f).setDuration(120).withEndAction(this::dismiss).start();
        }
        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) { refreshHost(); }

        void dismiss() {
            if (dismissed) return;
            dismissed = true;
            MAIN.removeCallbacks(this); card.animate().cancel();
            unwatchHost();
            window.setOnDismissListener(null);
            if (window.isShowing()) window.dismiss();
            if (active == this) active = null;
        }
    }

    private static final class Card extends LinearLayout {
        final TextView text;
        Card(Context context, String value, boolean dark) {
            super(context);
            setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(context, 12), dp(context, 10), dp(context, 14), dp(context, 10));
            int accent = color(context, dark, R.color.database_table_cell_focus, R.color.database_table_cell_focus_dark);
            setBackground(surface(context, dark)); setClipToOutline(true);
            View icon = new InfoIcon(context, accent);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams image = new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18));
            image.rightMargin = dp(context, 10); addView(icon, image);
            text = new TextView(context); text.setText(value); text.setTextSize(12);
            text.setTextColor(color(context, dark, R.color.database_table_text, R.color.database_table_text_dark));
            text.setMaxLines(6); text.setEllipsize(TextUtils.TruncateAt.END);
            addView(text, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    private static final class InfoIcon extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        InfoIcon(Context context, int color) { super(context); paint.setColor(color); paint.setStrokeCap(Paint.Cap.ROUND); }
        @Override protected void onDraw(Canvas canvas) {
            float unit = Math.min(getWidth(), getHeight()) / 18f, x = getWidth() / 2f, y = getHeight() / 2f;
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(unit * 1.3f);
            canvas.drawCircle(x, y, unit * 7.5f, paint);
            canvas.drawLine(x, y - unit * .5f, x, y + unit * 3.5f, paint);
            paint.setStyle(Paint.Style.FILL); canvas.drawCircle(x, y - unit * 3.5f, unit * .85f, paint);
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
    private static int color(Context context, boolean dark, int light, int night) {
        return context.getResources().getColor(dark ? night : light);
    }
    private static GradientDrawable surface(Context context, boolean dark) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color(context, dark, R.color.database_table_surface, R.color.database_table_surface_dark));
        background.setCornerRadius(dp(context, 8));
        background.setStroke(Math.max(1, dp(context, 1)),
                color(context, dark, R.color.database_table_border, R.color.database_table_border_dark));
        return background;
    }
}
