package cn.zengsiyuan.musicplayer.mv;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

/**
 * Stores the user editable metadata of a media file.
 *
 * <p>Lookups are keyed by the real file path, but three aliases are written for
 * every value so the same record is found no matter which handle we hold:</p>
 *
 * <ul>
 *   <li>{@code kind:path} – the real absolute path (written by the scanner)</li>
 *   <li>{@code kind:b:name.ext} – the file name only, survives folder moves and
 *       is the only handle a {@code content://} uri exposes cheaply</li>
 *   <li>{@code kind:h:hex} – the legacy hashed key used before 1.6.0, kept so
 *       previously saved edits are not lost</li>
 * </ul>
 *
 * <p>Title and artist are also written back to MediaStore (title/artist
 * columns only). {@code DISPLAY_NAME} is deliberately left alone: renaming the
 * file would change its path, which invalidated every key and made an edit
 * disappear on the next play.</p>
 */
public final class MetaStore {

    private static final String FILE = "melody_mx_meta";

    private static SharedPreferences prefs;

    private MetaStore() {
    }

    public static void init(Context context) {
        if (prefs == null && context != null) {
            prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
        }
    }

    // ------------------------------------------------------------------- keys

    private static String pathKey(String kind, String path) {
        return kind + ":" + path;
    }

    private static String baseKey(String kind, String path) {
        String name = baseName(path);
        return name == null ? null : kind + ":b:" + name;
    }

    private static String legacyKey(String kind, String path) {
        return kind + ":h:" + Integer.toHexString(path == null ? 0 : path.hashCode());
    }

    /** Keys in priority order; {@code null} entries are skipped. */
    private static String[] readKeys(String kind, String path) {
        if (path == null || path.isEmpty()) {
            return new String[0];
        }
        java.util.List<String> keys = new java.util.ArrayList<>(3);
        keys.add(pathKey(kind, path));
        String base = baseKey(kind, path);
        if (base != null) {
            keys.add(base);
        }
        keys.add(legacyKey(kind, path));
        return keys.toArray(new String[0]);
    }

    private static String baseName(String path) {
        if (path == null) {
            return null;
        }
        int slash = path.lastIndexOf('/');
        int colon = path.lastIndexOf(':');
        int cut = Math.max(slash, colon);
        String name = cut >= 0 ? path.substring(cut + 1) : path;
        return name == null || name.isEmpty() ? null : name;
    }

    private static String read(String kind, String path) {
        if (prefs == null) {
            return null;
        }
        // the old hash key used the bare path hash, before the "h:" prefix
        for (String key : readKeys(kind, path)) {
            String value = prefs.getString(key, null);
            if (value != null) {
                return value;
            }
        }
        return prefs.getString(kind + ":" + Integer.toHexString(path == null ? 0 : path.hashCode()), null);
    }

    // ------------------------------------------------------------------ public

    public static String title(String path) {
        return read("t", path);
    }

    public static String artist(String path) {
        return read("a", path);
    }

    public static String note(String path) {
        String value = read("n", path);
        return value == null ? "" : value;
    }

    public static void save(String path, String title, String artist, String note) {
        if (prefs == null || path == null || path.isEmpty()) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        put(editor, "t", path, title);
        put(editor, "a", path, artist);
        put(editor, "n", path, note);
        editor.apply();
    }

    private static void put(SharedPreferences.Editor editor, String kind, String path, String value) {
        String[] keys = readKeys(kind, path);
        if (value == null || value.trim().isEmpty()) {
            for (String key : keys) {
                editor.remove(key);
            }
            editor.remove(kind + ":" + Integer.toHexString(path.hashCode()));
            return;
        }
        String trimmed = value.trim();
        for (String key : keys) {
            editor.putString(key, trimmed);
        }
        editor.putString(kind + ":" + Integer.toHexString(path.hashCode()), trimmed);
    }

    public static void clear(String path) {
        if (prefs == null || path == null) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (String kind : new String[]{"t", "a", "n"}) {
            for (String key : readKeys(kind, path)) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    // ------------------------------------------------------------------- paths

    /**
     * Turns any media handle into the absolute file path the scanner uses.
     *
     * <p>{@code Uri.getPath()} on a {@code content://} uri returns
     * {@code /external/video/media/123}, which never matches a real file, so
     * content uris are resolved through MediaStore instead.</p>
     */
    public static String resolvePath(Context context, String uriString) {
        if (uriString == null || uriString.isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(uriString);
            String scheme = uri.getScheme();
            if (scheme == null || "file".equalsIgnoreCase(scheme)) {
                return uri.getPath();
            }
            if (!"content".equalsIgnoreCase(scheme)) {
                return uri.getPath();
            }
            if (context == null) {
                return uri.getPath();
            }
            return queryData(context, uri);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String queryData(Context context, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String path = cursor.getString(0);
                if (path != null && !path.isEmpty()) {
                    return path;
                }
            }
        } catch (Throwable ignored) {
            // provider rejected the projection; fall back to a plain lookup
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }
        return null;
    }

    // --------------------------------------------------------------- mediastore

    /**
     * Pushes title/artist into MediaStore so the original UI picks the change up
     * on its next scan. Failures are silent: the local override still applies.
     */
    public static boolean pushToMediaStore(Context context, String path, String uriString,
                                          boolean video, String title, String artist) {
        if (context == null) {
            return false;
        }
        try {
            ContentValues values = new ContentValues();
            if (title != null && !title.trim().isEmpty()) {
                values.put(MediaStore.MediaColumns.TITLE, title.trim());
            }
            if (artist != null && !artist.trim().isEmpty()) {
                values.put(MediaStore.MediaColumns.ARTIST, artist.trim());
            }
            if (values.size() == 0) {
                return true;
            }
            Uri target = null;
            if (uriString != null && uriString.startsWith("content://")) {
                target = Uri.parse(uriString);
            }
            if (target == null) {
                target = lookup(context, path, video);
            }
            if (target == null) {
                return false;
            }
            return context.getContentResolver().update(target, values, null, null) > 0;
        } catch (Throwable ignored) {
            // read-only volume or missing row; the local override still applies
            return false;
        }
    }

    private static Uri lookup(Context context, String path, boolean video) {
        if (path == null) {
            return null;
        }
        Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String column = video ? MediaStore.Video.Media.DATA : MediaStore.Audio.Media.DATA;
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(collection, new String[]{MediaStore.MediaColumns._ID},
                    column + "=?", new String[]{path}, null);
            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                return ContentUris.withAppendedId(collection, id);
            }
        } catch (Throwable ignored) {
            // ignore
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }
        return null;
    }
}
