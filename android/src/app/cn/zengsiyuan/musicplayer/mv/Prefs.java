package cn.zengsiyuan.musicplayer.mv;

import android.content.Context;
import android.content.SharedPreferences;

/** Local preferences for the Miuix layer. Never touches the original app data. */
public final class Prefs {

    private static final String FILE = "melody_mx";

    public static final String KEY_UI = "ui_style";          // 0 = Miuix, 1 = original
    public static final String KEY_NAV = "nav_style";        // 0 = liquid glass, 1 = classic
    public static final String KEY_DARK = "dark_mode";       // 0 = follow system, 1 = light, 2 = dark
    public static final String KEY_SPEED = "default_speed";  // float
    public static final String KEY_BOOST = "boost_speed";    // float
    public static final String KEY_SUB = "subtitle_on";       // boolean
    public static final String KEY_SUB_SIZE = "subtitle_size"; // 0 small, 1 normal, 2 large
    public static final String KEY_FILL = "fill_screen";      // boolean
    public static final String KEY_AUTOPLAY = "auto_play";   // boolean
    public static final String KEY_MODE = "play_mode";       // 0 order, 1 list, 2 single, 3 shuffle
    public static final String KEY_THEME_DIRTY = "theme_dirty"; // set when the theme changed elsewhere
    public static final String KEY_UP_VIDEO = "cloud_upload_video"; // legacy: video-only backup
    public static final String KEY_AUTO_BACKUP = "cloud_auto_backup"; // upload audio + video in background
    public static final String KEY_WIFI_ONLY = "cloud_wifi_only";     // skip metered networks

    private static SharedPreferences prefs;

    private Prefs() {
    }

    public static void init(Context context) {
        if (prefs == null && context != null) {
            prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
        }
    }

    private static SharedPreferences p() {
        return prefs;
    }

    public static int uiStyle() {
        return p() == null ? 0 : p().getInt(KEY_UI, 0);
    }

    public static void setUiStyle(int value) {
        if (p() != null) {
            p().edit().putInt(KEY_UI, value).apply();
        }
    }

    public static int navStyle() {
        return p() == null ? 0 : p().getInt(KEY_NAV, 0);
    }

    public static void setNavStyle(int value) {
        if (p() != null) {
            p().edit().putInt(KEY_NAV, value).apply();
        }
    }

    public static int darkMode() {
        return p() == null ? 0 : p().getInt(KEY_DARK, 0);
    }

    public static void setDarkMode(int value) {
        if (p() != null) {
            p().edit().putInt(KEY_DARK, value).apply();
        }
    }

    public static float speed() {
        return p() == null ? 1f : p().getFloat(KEY_SPEED, 1f);
    }

    public static void setSpeed(float value) {
        if (p() != null) {
            p().edit().putFloat(KEY_SPEED, value).apply();
        }
    }

    public static float boost() {
        return p() == null ? 2f : p().getFloat(KEY_BOOST, 2f);
    }

    public static void setBoost(float value) {
        if (p() != null) {
            p().edit().putFloat(KEY_BOOST, value).apply();
        }
    }

    public static boolean subtitle() {
        return p() == null || p().getBoolean(KEY_SUB, true);
    }

    public static void setSubtitle(boolean value) {
        if (p() != null) {
            p().edit().putBoolean(KEY_SUB, value).apply();
        }
    }

    /** 0 = small, 1 = normal, 2 = large. */
    public static int subtitleSize() {
        return p() == null ? 1 : p().getInt(KEY_SUB_SIZE, 1);
    }

    public static void setSubtitleSize(int value) {
        if (p() != null) {
            p().edit().putInt(KEY_SUB_SIZE, value).apply();
        }
    }

    public static boolean fillScreen() {
        return p() != null && p().getBoolean(KEY_FILL, false);
    }

    public static void setFillScreen(boolean value) {
        if (p() != null) {
            p().edit().putBoolean(KEY_FILL, value).apply();
        }
    }

    public static boolean autoPlay() {
        return p() == null || p().getBoolean(KEY_AUTOPLAY, true);
    }

    public static void setAutoPlay(boolean value) {
        if (p() != null) {
            p().edit().putBoolean(KEY_AUTOPLAY, value).apply();
        }
    }

    /**
     * Back up the whole local library (audio and video) in the background once
     * the app is open. Defaults on; the old video-only flag is honoured when the
     * new key has never been written, so an existing choice is not lost.
     */
    public static boolean autoBackup() {
        if (p() == null) {
            return true;
        }
        return p().getBoolean(KEY_AUTO_BACKUP, p().getBoolean(KEY_UP_VIDEO, true));
    }

    public static void setAutoBackup(boolean value) {
        if (p() != null) {
            p().edit().putBoolean(KEY_AUTO_BACKUP, value).apply();
        }
    }

    /** Keep bulk uploads off mobile data unless the user opts in. */
    public static boolean wifiOnly() {
        return p() == null || p().getBoolean(KEY_WIFI_ONLY, true);
    }

    public static void setWifiOnly(boolean value) {
        if (p() != null) {
            p().edit().putBoolean(KEY_WIFI_ONLY, value).apply();
        }
    }

    /** 0 order, 1 list repeat, 2 single repeat, 3 shuffle. */
    public static int playMode() {
        return p() == null ? -1 : p().getInt(KEY_MODE, -1);
    }

    public static void setPlayMode(int value) {
        if (p() != null) {
            p().edit().putInt(KEY_MODE, value).apply();
        }
    }

    public static void markThemeDirty() {
        if (p() != null) {
            p().edit().putBoolean(KEY_THEME_DIRTY, true).apply();
        }
    }

    /** Returns true once, then clears the flag. */
    public static boolean consumeThemeDirty() {
        if (p() == null || !p().getBoolean(KEY_THEME_DIRTY, false)) {
            return false;
        }
        p().edit().putBoolean(KEY_THEME_DIRTY, false).apply();
        return true;
    }

    /** Resolves the effective dark flag from the user choice and system state. */
    public static boolean resolveDark(Context context) {
        int mode = darkMode();
        if (mode == 1) {
            return false;
        }
        if (mode == 2) {
            return true;
        }
        int night = context.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }
}
