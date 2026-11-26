package com.jide.app;

import android.app.Application;
import android.app.Activity;
import android.os.Bundle;
import com.jide.app.diagnostics.AppCrashHandler;
import com.jide.app.ui.AppToast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.WeakHashMap;

public final class JideApplication extends Application {
    public interface BackgroundListener {
        default void onAppForegrounded() { }
        void onAppBackgrounded();
    }
    private final Set<Activity> started = Collections.newSetFromMap(new IdentityHashMap<Activity,Boolean>());
    private final Set<BackgroundListener> backgroundListeners =
            Collections.newSetFromMap(new WeakHashMap<BackgroundListener,Boolean>());
    private boolean foreground;

    public void addBackgroundListener(BackgroundListener listener) {
        if (backgroundListeners.add(listener) && foreground) listener.onAppForegrounded();
    }
    public void removeBackgroundListener(BackgroundListener listener) { backgroundListeners.remove(listener); }

    @Override public void onCreate() {
        super.onCreate();
        AppCrashHandler.install(this);
        AppToast.initialize(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityStarted(Activity activity) {
                started.add(activity);
                if (foreground) return;
                foreground=true;
                for (BackgroundListener listener : new ArrayList<>(backgroundListeners))
                    listener.onAppForegrounded();
            }
            @Override public void onActivityStopped(Activity activity) {
                if (!started.remove(activity) || !started.isEmpty()
                        || activity.isChangingConfigurations() || !foreground) return;
                foreground=false;
                // 在最后一次停止回调返回 Android 之前完成写入。
                // Finish the writes before this final stop callback returns to Android.
                for (BackgroundListener listener : new ArrayList<>(backgroundListeners))
                    listener.onAppBackgrounded();
            }
            @Override public void onActivityDestroyed(Activity activity) { started.remove(activity); }
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityResumed(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
        });
    }
}
