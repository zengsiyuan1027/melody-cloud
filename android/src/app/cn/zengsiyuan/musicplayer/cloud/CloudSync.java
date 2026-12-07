package cn.zengsiyuan.musicplayer.cloud;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.mv.Prefs;
import cn.zengsiyuan.musicplayer.ui.AppCtx;
import cn.zengsiyuan.musicplayer.video.VideoArtwork;

/**
 * Background backup of the whole local library — audio and video.
 *
 * <p>Runs when the app comes to the foreground (once every few minutes) and
 * uploads what the account does not have yet — but only from the Music and
 * Movies folders. The camera roll, screen recordings and chat apps' caches are
 * never read: an earlier build indexed the whole MediaStore video collection
 * and would have backed up the user's photos and videos.</p>
 *
 * <p>"Has it" is decided by file size + extension, not by title: the cloud
 * already de-dupes byte-identical uploads, but skipping client-side saves the
 * bandwidth of pushing a 300 MB MV that is already there.</p>
 *
 * <p>A file opened in the player is pushed immediately through
 * {@link #uploadNow} so a freshly recorded clip is backed up without waiting
 * for the next scan.</p>
 */
public final class CloudSync {

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Set<String> INFLIGHT =
            Collections.synchronizedSet(new HashSet<String>());
    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** Foreground scans are cheap but not free; five minutes is plenty. */
    private static final long INTERVAL_MS = 5 * 60 * 1000L;

    private static volatile boolean running;
    private static long lastRun;

    private CloudSync() {
    }

    /** Called from the main screen's onResume. Safe to call often. */
    public static void onForeground(final Context context) {
        if (context == null) {
            return;
        }
        // The library row we patched has no Context of its own; every resume
        // hands us the activity, which is what a delete dialog needs.
        AppCtx.remember(context);
        Cloud.init(context);
        Prefs.init(context);
        // Favourites and playlists travel on their own schedule: a user who
        // turned media backup off still expects their hearts to follow them to
        // the next phone.
        LibrarySync.onForeground(context);
        if (!Cloud.signedIn() || !Prefs.autoBackup()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (running || now - lastRun < INTERVAL_MS) {
            return;
        }
        lastRun = now;
        running = true;

        final Context app = context.getApplicationContext();
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                int uploaded = 0;
                try {
                    uploaded = sync(app);
                } catch (Throwable ignored) {
                    // offline, quota full, permission revoked: try again next time
                } finally {
                    running = false;
                }
                final int count = uploaded;
                if (count > 0) {
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(app, "已自动备份 " + count + " 个文件到云端",
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        });
    }

    /** True while a foreground scan is in progress. */
    public static boolean syncing() {
        return running;
    }

    /**
     * Pushes one file right away — used when the player opens a video or a
     * track, so the most recent file does not wait for the next scan.
     */
    public static void uploadNow(final Context context, final Uri uri, final String title) {
        if (context == null || uri == null) {
            return;
        }
        Cloud.init(context);
        Prefs.init(context);
        if (!Cloud.signedIn() || !Prefs.autoBackup() || !canUpload(context)) {
            return;
        }
        final String key = uri.toString();
        if (Cloud.uploaded(key) || !INFLIGHT.add(key)) {
            return;
        }
        final Context app = context.getApplicationContext();
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String name = nameOf(app, uri);
                    String ext = LocalMedia.extension(name);
                    if (!LocalMedia.isMedia(ext)) {
                        return;
                    }
                    // The player can open any file on the phone. Video is only
                    // backed up from Music/Movies; audio is rejected only for
                    // the private folders (camera roll, recorders, chat caches).
                    String path = pathOf(app, uri);
                    if (LocalMedia.isVideo(ext)) {
                        if (!LocalMedia.isLibraryPath(path)) {
                            return;
                        }
                    } else if (!LocalMedia.isSafeAudioPath(path)) {
                        return;
                    }
                    long size = sizeOf(app, uri);
                    String mime = app.getContentResolver().getType(uri);
                    if (mime == null || mime.isEmpty()) {
                        mime = LocalMedia.mimeOf(ext);
                    }
                    InputStream in = app.getContentResolver().openInputStream(uri);
                    if (in == null) {
                        return;
                    }
                    JSONObject res = CloudApi.upload(Cloud.server(), Cloud.token(), in, size,
                            "upload." + ext, mime, label(title, name), null, "player");
                    Cloud.markUploaded(key);
                    // A video and its subtitle are one unit: send the text
                    // track right after the picture, so a restore on another
                    // device still shows the CC line.
                    if (LocalMedia.isVideo(ext) && path != null) {
                        File file = new File(path);
                        uploadSidecar(file, trackId(res));
                        uploadPoster(app, file, trackId(res));
                    }
                } catch (Throwable ignored) {
                    // keep playing; the next scan retries
                } finally {
                    INFLIGHT.remove(key);
                }
            }
        });
    }

    // ------------------------------------------------------------------ scan

    private static int sync(Context app) {
        if (!canUpload(app)) {
            return 0;
        }
        JSONObject res = null;
        try {
            res = CloudApi.tracks(Cloud.server(), Cloud.token());
        } catch (CloudApi.ApiException e) {
            if (e.status == 401) {
                Cloud.signOut();
            }
            return 0;
        } catch (Exception e) {
            return 0;
        }

        Map<Long, Set<String>> remote = new HashMap<Long, Set<String>>();
        // Videos already in the account that still have no subtitle. Keyed by
        // "size:ext" — the same fingerprint used for de-duplication — so the
        // phone finds its own copy without trusting a title.
        Map<String, String> bare = new HashMap<String, String>();
        // Same idea for the poster image: a video uploaded by an older build
        // has none, and the list looked like a wall of grey icons.
        Map<String, String> noCover = new HashMap<String, String>();
        JSONArray array = res.optJSONArray("tracks");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject track = array.optJSONObject(i);
                if (track == null) {
                    continue;
                }
                long size = track.optLong("size", 0);
                if (size <= 0) {
                    continue;
                }
                String ext = track.optString("ext", "").toLowerCase(java.util.Locale.ROOT);
                Set<String> exts = remote.get(size);
                if (exts == null) {
                    exts = new HashSet<String>();
                    remote.put(size, exts);
                }
                exts.add(ext);
                if (LocalMedia.isVideo(ext)) {
                    String key = size + ":" + ext;
                    if (!track.optBoolean("has_subtitle", false) && !bare.containsKey(key)) {
                        bare.put(key, track.optString("id", ""));
                    }
                    if (!track.optBoolean("has_cover", false) && !noCover.containsKey(key)) {
                        noCover.put(key, track.optString("id", ""));
                    }
                }
            }
        }

        long remaining = remainingQuota();
        if (remaining == 0) {
            return 0;
        }

        List<LocalMedia.Item> local = LocalMedia.scan(app);
        int uploaded = 0;
        for (LocalMedia.Item item : local) {
            if (Cloud.uploaded(item.key)) {
                continue;
            }
            if (remaining > 0 && item.size > remaining) {
                // Does not fit in what is left: do not start a doomed upload.
                continue;
            }
            if (LocalMedia.present(remote, item.size, item.ext)) {
                // Already in the account: remember it so the next scan skips it.
                Cloud.markUploaded(item.key);
                continue;
            }
            if (!INFLIGHT.add(item.key)) {
                continue;
            }
            try {
                InputStream in = item.open(app);
                JSONObject created = CloudApi.upload(Cloud.server(), Cloud.token(), in, item.size,
                        "upload." + item.ext, item.mime(), item.title(), null, "library");
                Cloud.markUploaded(item.key);
                if (LocalMedia.isVideo(item.ext)) {
                    String id = trackId(created);
                    if (uploadSidecar(item.file, id)) {
                        bare.remove(item.size + ":" + item.ext);
                    }
                    if (uploadPoster(app, item.file, id)) {
                        noCover.remove(item.size + ":" + item.ext);
                    }
                }
                Set<String> exts = remote.get(item.size);
                if (exts == null) {
                    exts = new HashSet<String>();
                    remote.put(item.size, exts);
                }
                exts.add(item.ext);
                uploaded++;
                if (remaining > 0) {
                    remaining -= item.size;
                    if (remaining <= 0) {
                        break;
                    }
                }
            } catch (CloudApi.ApiException e) {
                if (e.status == 401) {
                    Cloud.signOut();
                }
                // quota full or a rejected container: leave it for a later run
                break;
            } catch (Throwable ignored) {
                // unreadable file: skip and continue
            } finally {
                INFLIGHT.remove(item.key);
            }
        }

        // Backfill: the video has been in the cloud for a while, and the
        // subtitle is still sitting next to it on the phone. Runs after the
        // upload pass so a brand-new video is handled once, not twice.
        if (!bare.isEmpty() || !noCover.isEmpty()) {
            for (LocalMedia.Item item : local) {
                if (bare.isEmpty() && noCover.isEmpty()) {
                    break;
                }
                if (item.file == null) {
                    continue;
                }
                String key = item.size + ":" + item.ext;
                String subId = bare.get(key);
                if (subId != null && !subId.isEmpty() && uploadSidecar(item.file, subId)) {
                    bare.remove(key);
                }
                String coverId = noCover.get(key);
                if (coverId != null && !coverId.isEmpty()
                        && uploadPoster(app, item.file, coverId)) {
                    noCover.remove(key);
                }
            }
        }
        return uploaded;
    }

    // ----------------------------------------------------------------- utils

    /** Sends the subtitle that sits next to {@code video}, when there is one. */
    static boolean uploadSidecar(File video, String trackId) {
        if (video == null || trackId == null || trackId.isEmpty()) {
            return false;
        }
        File sub = Sidecar.locate(video);
        if (sub == null || !sub.isFile() || sub.length() <= 0) {
            return false;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(sub);
            CloudApi.uploadSubtitle(Cloud.server(), Cloud.token(), trackId, in,
                    sub.length(), sub.getName());
            return true;
        } catch (Throwable ignored) {
            // server rejected the text or the network dropped: retry next scan
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Renders one frame as the poster and sends it up; cached after the first try. */
    static boolean uploadPoster(Context context, File video, String trackId) {
        if (context == null || video == null || trackId == null || trackId.isEmpty()) {
            return false;
        }
        File poster;
        try {
            Uri uri = VideoArtwork.ensure(context, Uri.fromFile(video));
            if (uri == null || uri.getPath() == null) {
                return false;
            }
            poster = new File(uri.getPath());
        } catch (Throwable ignored) {
            return false;
        }
        if (!poster.isFile() || poster.length() <= 0) {
            return false;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(poster);
            CloudApi.uploadCover(Cloud.server(), Cloud.token(), trackId, in,
                    poster.length(), poster.getName());
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String trackId(JSONObject res) {
        if (res == null) {
            return "";
        }
        JSONObject track = res.optJSONObject("track");
        return track == null ? "" : track.optString("id", "");
    }

    /** Bytes left in the account quota, or -1 when it cannot be read. */
    private static long remainingQuota() {
        try {
            JSONObject res = CloudApi.me(Cloud.server(), Cloud.token());
            JSONObject user = res.optJSONObject("user");
            if (user == null) {
                return -1;
            }
            long quota = user.optLong("quota_bytes", 0);
            long used = user.optLong("used_bytes", 0);
            if (quota <= 0) {
                return -1;
            }
            return Math.max(0, quota - used);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static boolean canUpload(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            Network network = cm.getActiveNetwork();
            if (network == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return false;
            }
            if (Prefs.wifiOnly()
                    && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    private static String nameOf(Context context, Uri uri) {
        android.database.Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    String name = cursor.getString(idx);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Throwable ignored) {
            // provider without a display name
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        String last = uri.getLastPathSegment();
        return last == null ? "file.mp4" : last;
    }

    /** Absolute path behind a content uri, or null when the provider hides it. */
    private static String pathOf(Context context, Uri uri) {
        android.database.Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{android.provider.MediaStore.MediaColumns.DATA},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Throwable ignored) {
            // some providers refuse the _data column
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static long sizeOf(Context context, Uri uri) {
        android.database.Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    return cursor.getLong(idx);
                }
            }
        } catch (Throwable ignored) {
            // unknown size: chunked upload
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return 0;
    }

    private static String label(String title, String name) {
        if (title != null && !title.trim().isEmpty()) {
            return title.trim();
        }
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }
}
