package cn.zengsiyuan.musicplayer.cloud;

import android.content.Context;
import android.content.SharedPreferences;

/** Session and endpoint storage for the cloud account. */
public final class Cloud {

    /**
     * Built-in endpoint the app talks to when the user has not pointed it
     * anywhere else. Encoded so the host is not a plain string in the binary;
     * the UI never prints it either.
     *
     * <p>The value below is a placeholder. Replace it with your own server
     * (base64 of the full origin, e.g. {@code https://music.example.com})
     * before building.</p>
     */
    public static final String DEFAULT_SERVER = baked(
            "aHR0cHM6Ly9tdXNpYy5leGFtcGxlLmNvbQ==");

    /**
     * Store front where cards are sold. Only shown while the app talks to the
     * built-in endpoint — self-hosted deployments have no store to point at.
     * Encoded for the same reason as the endpoint above.
     */
    public static final String CARD_SHOP = baked(
            "aHR0cHM6Ly9leGFtcGxlLmNvbS9zaG9wL21lbG9keQ==");

    private static SharedPreferences prefs;

    private Cloud() {
    }

    private static String baked(String encoded) {
        try {
            byte[] raw = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP);
            return new String(raw, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** True when the card store front belongs to this build's own service. */
    public static boolean hasCardShop() {
        return usingBuiltin() && !CARD_SHOP.isEmpty();
    }

    /** True when the running endpoint is the one shipped with the app. */
    public static boolean usingBuiltin() {
        return DEFAULT_SERVER.equals(server());
    }

    public static void init(Context context) {
        if (prefs == null) {
            prefs = context.getApplicationContext()
                    .getSharedPreferences("melody_cloud", Context.MODE_PRIVATE);
        }
    }

    public static String server() {
        String value = prefs == null ? null : prefs.getString("server", null);
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_SERVER;
        }
        return value.trim();
    }

    public static void setServer(String server) {
        String value = server == null ? "" : server.trim();
        if (value.isEmpty()) {
            // clear the override and fall back to the built-in endpoint
            prefs.edit().remove("server").apply();
            return;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            value = "https://" + value;
        }
        prefs.edit().putString("server", value).apply();
    }

    public static String token() {
        return prefs == null ? null : prefs.getString("token", null);
    }

    public static String username() {
        return prefs == null ? "" : prefs.getString("username", "");
    }

    public static boolean signedIn() {
        String token = token();
        return token != null && !token.isEmpty();
    }

    public static void setSession(String token, String username) {
        prefs.edit().putString("token", token).putString("username", username).apply();
    }

    public static void signOut() {
        prefs.edit().remove("token").remove("username").apply();
    }

    // ---------------------------------------------------------- sync flags

    /** True once the "download everything to Music" prompt has been shown. */
    public static boolean askedImport() {
        return prefs != null && prefs.getBoolean("asked_import", false);
    }

    public static void markAskedImport() {
        if (prefs != null) {
            prefs.edit().putBoolean("asked_import", true).apply();
        }
    }

    /** Remembers which local files already went up, so a replay does not re-upload. */
    public static boolean uploaded(String key) {
        if (prefs == null || key == null) {
            return false;
        }
        try {
            java.util.Set<String> done = prefs.getStringSet("uploaded", null);
            return done != null && done.contains(key);
        } catch (Exception ignored) {
            return false;
        }
    }

    // -------------------------------------------------------- announcements

    /**
     * Highest announcement id the user has dismissed.
     *
     * <p>Read state stays on the device: the server broadcasts to everyone and
     * never records who saw what, which keeps the table O(number of notices)
     * instead of O(users × notices).</p>
     */
    public static int announceSeen() {
        return prefs == null ? 0 : prefs.getInt(announceKey(), 0);
    }

    public static void markAnnounceSeen(int id) {
        if (prefs != null && id > announceSeen()) {
            prefs.edit().putInt(announceKey(), id).apply();
        }
    }

    /** Per account: two people sharing a tablet each get the banner once. */
    private static String announceKey() {
        String name = username();
        return name == null || name.isEmpty() ? "announce_seen" : "announce_seen_" + name;
    }

    public static void markUploaded(String key) {
        if (prefs == null || key == null) {
            return;
        }
        try {
            java.util.Set<String> done = prefs.getStringSet("uploaded", null);
            java.util.HashSet<String> next = done == null
                    ? new java.util.HashSet<String>()
                    : new java.util.HashSet<String>(done);
            if (next.size() > 240) {
                next.clear();
            }
            next.add(key);
            prefs.edit().putStringSet("uploaded", next).apply();
        } catch (Exception ignored) {
            // non-fatal: worst case the file is uploaded twice
        }
    }
}
