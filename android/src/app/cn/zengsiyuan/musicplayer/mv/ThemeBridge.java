package cn.zengsiyuan.musicplayer.mv;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

/**
 * Applies a theme change made on the settings screen to the Compose shell.
 *
 * The shell keeps its own remembered state for the theme, so writing the
 * preference alone changes nothing until the activity is rebuilt. Two signals
 * are used: an in-process flag set the moment the settings screen changes the
 * theme, and a revision counter persisted with the value (which also covers the
 * case where the process was recreated). Either one triggers a single rebuild.
 */
public final class ThemeBridge {

    private static final String FILE = "melody_settings";
    private static final String KEY_REV = "theme_rev";

    private static int lastRev = Integer.MIN_VALUE;
    private static boolean pending;

    private ThemeBridge() {
    }

    /** Called from the settings screen the moment the theme is changed. */
    public static void markPending() {
        pending = true;
    }

    public static void check(final Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isChangingConfigurations()) {
            return;
        }
        SharedPreferences sp = activity.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        int rev = sp.getInt(KEY_REV, 0);

        boolean coldStart = lastRev == Integer.MIN_VALUE;
        boolean changed = pending || (!coldStart && rev != lastRev);
        pending = false;
        lastRev = rev;

        if (!changed) {
            return;
        }
        activity.getWindow().getDecorView().post(new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing()) {
                    return;
                }
                try {
                    activity.recreate();
                } catch (Throwable ignored) {
                    // very old ROMs refuse; the theme stays as it was
                }
            }
        });
    }
}
