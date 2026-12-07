package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Build;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Keeps a handle on whatever activity is currently on screen.
 *
 * <p>The library screen is Compose code that we only touch through small
 * patches, so the "delete this song" menu item we add there has no Context to
 * pass along. MainActivity.onResume already calls {@code CloudSync.onForeground}
 * with itself, which gives us the activity for free; the reflection fallback
 * covers the case where that hook has not run yet.</p>
 */
public final class AppCtx {

    private static WeakReference<Activity> ref;
    private static Context app;

    private AppCtx() {
    }

    /** Called from the injected onResume hook. */
    public static void remember(Context context) {
        if (context == null) {
            return;
        }
        try {
            app = context.getApplicationContext();
        } catch (Throwable ignored) {
            // getApplicationContext is always available, but never worth a crash
        }
        if (context instanceof Activity) {
            ref = new WeakReference<Activity>((Activity) context);
        }
    }

    public static Context app() {
        return app;
    }

    /** The resumed activity, or {@code null} when nothing usable is on screen. */
    public static Activity activity() {
        Activity a = ref == null ? null : ref.get();
        if (usable(a)) {
            return a;
        }
        a = topActivity();
        if (usable(a)) {
            ref = new WeakReference<Activity>(a);
            return a;
        }
        return null;
    }

    private static boolean usable(Activity a) {
        if (a == null) {
            return false;
        }
        if (a.isFinishing()) {
            return false;
        }
        return Build.VERSION.SDK_INT < 17 || !a.isDestroyed();
    }

    /**
     * Walks ActivityThread's record map. Hidden API policy may refuse the
     * reflection on some ROMs; the caller simply falls back to a toast then.
     */
    private static Activity topActivity() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Method current = threadClass.getMethod("currentActivityThread");
            Object thread = current.invoke(null);
            Field field = threadClass.getDeclaredField("mActivities");
            field.setAccessible(true);
            Object value = field.get(thread);
            if (!(value instanceof Map)) {
                return null;
            }
            Activity found = null;
            for (Object record : ((Map<?, ?>) value).values()) {
                if (record == null) {
                    continue;
                }
                Field activity = record.getClass().getDeclaredField("activity");
                activity.setAccessible(true);
                Object candidate = activity.get(record);
                if (candidate instanceof Activity) {
                    found = (Activity) candidate;
                }
            }
            return found;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
