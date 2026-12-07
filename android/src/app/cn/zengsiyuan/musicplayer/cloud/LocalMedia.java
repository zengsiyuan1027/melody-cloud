package cn.zengsiyuan.musicplayer.cloud;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local audio/video inventory used for two things:
 *
 * <ul>
 *   <li>deciding which cloud files are already on this phone, so "download all"
 *       does not pull duplicates;</li>
 *   <li>feeding the background backup, which uploads what the account is
 *       missing.</li>
 * </ul>
 *
 * <p>Matching is by <b>byte size + extension</b>, never by title. Two different
 * songs can share a name ("01.mp3"), and the same song can be renamed on either
 * side, so a title comparison is both false-positive and false-negative prone.
 * File size survives renames and is exact for a byte-identical copy.</p>
 */
final class LocalMedia {

    private static final String[] AUDIO_EXT = {
            "mp3", "flac", "m4a", "m4b", "aac", "ogg", "opus", "wav", "ape", "wv", "aiff", "aif"
    };
    private static final String[] VIDEO_EXT = {
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "ts", "flv", "3gp"
    };

    /** The only folders the backup may read from. */
    private static final String[] LIBRARY_DIRS = {"Music", "Movies"};
    /** Extra folders used solely to answer "is this already on the phone?". */
    private static final String[] SCAN_DIRS = {"Music", "Movies", "Download"};

    private static final int MAX_FILES = 3000;
    private static final int MAX_DEPTH = 5;

    private LocalMedia() {
    }

    /** One local file, addressed either by path or by a content URI. */
    static final class Item {
        final String key;
        final String name;
        final String ext;
        final long size;
        final File file;
        final Uri uri;

        Item(String key, String name, String ext, long size, File file, Uri uri) {
            this.key = key;
            this.name = name;
            this.ext = ext;
            this.size = size;
            this.file = file;
            this.uri = uri;
        }

        InputStream open(Context context) throws Exception {
            if (file != null) {
                return new FileInputStream(file);
            }
            ContentResolver resolver = context.getContentResolver();
            InputStream in = resolver.openInputStream(uri);
            if (in == null) {
                throw new Exception("无法读取文件");
            }
            return in;
        }

        String title() {
            int dot = name.lastIndexOf('.');
            return dot <= 0 ? name : name.substring(0, dot);
        }

        String mime() {
            return mimeOf(ext);
        }
    }

    /**
     * Files the backup is allowed to touch: <b>only</b> the Music and Movies
     * folders of each storage volume.
     *
     * <p>An earlier build indexed the whole MediaStore video collection here,
     * which meant DCIM/Camera, screen recordings and chat apps' video caches
     * were all treated as "the library" and pushed to the cloud. The upload
     * source and the de-duplication index are two different questions and now
     * have two different methods: this one is the narrow upload source,
     * {@link #scanAll(Context)} is the read-only index.</p>
     */
    static List<Item> scan(Context context) {
        List<Item> out = new ArrayList<Item>();
        Set<String> seen = new HashSet<String>();
        for (File root : roots(context)) {
            for (String dir : LIBRARY_DIRS) {
                List<Item> found = new ArrayList<Item>();
                collect(new File(root, dir), found, 0);
                for (Item item : found) {
                    // A phone recorder writes into Movies; those clips are not
                    // library content and are never backed up.
                    if (isScreenRecording(item.name)) {
                        continue;
                    }
                    if (seen.add(item.size + ":" + item.ext + ":" + item.name)) {
                        out.add(item);
                    }
                }
            }
        }
        return out;
    }

    /** Read-only inventory of everything already on the phone, for de-dupe. */
    static List<Item> scanAll(Context context) {
        List<Item> out = new ArrayList<Item>();
        queryStore(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, out);
        queryStore(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, out);

        List<Item> extra = new ArrayList<Item>();
        for (File root : roots(context)) {
            for (String dir : SCAN_DIRS) {
                collect(new File(root, dir), extra, 0);
            }
        }
        Set<String> seen = new HashSet<String>();
        for (Item item : out) {
            seen.add(item.size + ":" + item.ext);
        }
        for (Item item : extra) {
            if (seen.add(item.size + ":" + item.ext)) {
                out.add(item);
            }
        }
        return out;
    }

    /** Every storage volume's root, primary first. */
    private static List<File> roots(Context context) {
        List<File> out = new ArrayList<File>();
        try {
            File primary = Environment.getExternalStorageDirectory();
            if (primary != null) {
                out.add(primary);
            }
        } catch (Throwable ignored) {
            // no shared storage
        }
        try {
            File[] dirs = context.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File dir : dirs) {
                    if (dir == null) {
                        continue;
                    }
                    File walk = dir;
                    while (walk != null && !"Android".equals(walk.getName())) {
                        walk = walk.getParentFile();
                    }
                    File root = walk == null ? null : walk.getParentFile();
                    if (root == null) {
                        continue;
                    }
                    boolean known = false;
                    for (File existing : out) {
                        if (existing.getAbsolutePath().equals(root.getAbsolutePath())) {
                            known = true;
                            break;
                        }
                    }
                    if (!known) {
                        out.add(root);
                    }
                }
            }
        } catch (Throwable ignored) {
            // secondary volumes are optional
        }
        return out;
    }

    /**
     * True when a file is in one of the folders this app treats as its library.
     * Used as a second gate for files opened straight from the player.
     */
    static boolean isLibraryPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String value = "/" + path.replace('\\', '/');
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.contains("/dcim/") || lower.contains("/pictures/")
                || lower.contains("/android/") || lower.contains("/recordings/")
                || lower.contains("/screenrecord")) {
            return false;
        }
        return value.contains("/Music/") || value.contains("/Movies/");
    }

    /** Audio from a download folder is still the user's music; video is not. */
    static boolean isSafeAudioPath(String path) {
        if (path == null || path.isEmpty()) {
            return true;
        }
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        return !(lower.contains("/dcim/") || lower.contains("/pictures/")
                || lower.contains("/android/") || lower.contains("/recordings/")
                || lower.contains("/screenrecord") || lower.contains("/weixin/")
                || lower.contains("/tencent/"));
    }

    private static void collect(File dir, List<Item> out, int depth) {
        if (dir == null || depth > MAX_DEPTH || out.size() >= MAX_FILES) {
            return;
        }
        File[] children;
        try {
            children = dir.listFiles();
        } catch (Throwable t) {
            return;
        }
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (out.size() >= MAX_FILES) {
                return;
            }
            if (child.isDirectory()) {
                collect(child, out, depth + 1);
                continue;
            }
            if (!child.isFile()) {
                continue;
            }
            String ext = extension(child.getName());
            if (!isMedia(ext)) {
                continue;
            }
            long size = child.length();
            if (size <= 0) {
                continue;
            }
            out.add(new Item(child.getAbsolutePath(), child.getName(), ext, size, child, null));
        }
    }

    /** Screen recorders drop their output into Movies; never back those up. */
    private static boolean isScreenRecording(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("screenrecord") || lower.contains("screen-record")
                || lower.contains("screen_record") || lower.contains("screencast")
                || name.contains("录屏") || name.contains("屏幕录制");
    }

    private static void queryStore(Context context, Uri collection, List<Item> out) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(collection,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.SIZE},
                    null, null, null);
            if (cursor == null) {
                return;
            }
            int idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID);
            int nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE);
            while (cursor.moveToNext() && out.size() < MAX_FILES) {
                long id = idCol < 0 ? 0 : cursor.getLong(idCol);
                String name = nameCol < 0 ? "" : cursor.getString(nameCol);
                long size = sizeCol < 0 ? 0 : cursor.getLong(sizeCol);
                if (name == null || name.isEmpty() || size <= 0) {
                    continue;
                }
                String ext = extension(name);
                if (!isMedia(ext)) {
                    continue;
                }
                Uri uri = Uri.withAppendedPath(collection, String.valueOf(id));
                out.add(new Item("ms:" + collection + ":" + id, name, ext, size, null, uri));
            }
        } catch (Throwable ignored) {
            // no media permission; the caller simply sees an empty index
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** size + extension → nothing else. Used to skip files that already exist. */
    static Map<Long, Set<String>> fingerprints(List<Item> items) {
        Map<Long, Set<String>> map = new HashMap<Long, Set<String>>();
        for (Item item : items) {
            if (item.size <= 0) {
                continue;
            }
            Set<String> exts = map.get(item.size);
            if (exts == null) {
                exts = new HashSet<String>();
                map.put(item.size, exts);
            }
            exts.add(item.ext);
        }
        return map;
    }

    static boolean present(Map<Long, Set<String>> index, long size, String ext) {
        if (size <= 0) {
            return false;
        }
        Set<String> exts = index.get(size);
        return exts != null && exts.contains(normalize(ext));
    }

    static String extension(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || name.length() - dot > 6) {
            return "";
        }
        return normalize(name.substring(dot + 1));
    }

    private static String normalize(String ext) {
        return ext == null ? "" : ext.toLowerCase(Locale.ROOT).trim();
    }

    static boolean isMedia(String ext) {
        String value = normalize(ext);
        for (String e : AUDIO_EXT) {
            if (e.equals(value)) {
                return true;
            }
        }
        for (String e : VIDEO_EXT) {
            if (e.equals(value)) {
                return true;
            }
        }
        return false;
    }

    static boolean isVideo(String ext) {
        String value = normalize(ext);
        for (String e : VIDEO_EXT) {
            if (e.equals(value)) {
                return true;
            }
        }
        return false;
    }

    static String mimeOf(String ext) {
        String value = normalize(ext);
        if ("mp3".equals(value)) return "audio/mpeg";
        if ("flac".equals(value)) return "audio/flac";
        if ("m4a".equals(value) || "m4b".equals(value)) return "audio/mp4";
        if ("aac".equals(value)) return "audio/aac";
        if ("ogg".equals(value) || "opus".equals(value)) return "audio/ogg";
        if ("wav".equals(value)) return "audio/wav";
        if ("ape".equals(value)) return "audio/x-ape";
        if ("wv".equals(value)) return "audio/x-wavpack";
        if ("aiff".equals(value) || "aif".equals(value)) return "audio/aiff";
        if ("mp4".equals(value) || "m4v".equals(value)) return "video/mp4";
        if ("mkv".equals(value)) return "video/x-matroska";
        if ("webm".equals(value)) return "video/webm";
        if ("mov".equals(value)) return "video/quicktime";
        if ("avi".equals(value)) return "video/x-msvideo";
        if ("ts".equals(value)) return "video/mp2t";
        if ("flv".equals(value)) return "video/x-flv";
        if ("3gp".equals(value)) return "video/3gpp";
        return "application/octet-stream";
    }
}
