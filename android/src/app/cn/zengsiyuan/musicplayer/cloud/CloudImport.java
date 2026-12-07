package cn.zengsiyuan.musicplayer.cloud;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pulls every cloud track down into the phone's public music folder so the
 * files show up in the system library and in other players.
 *
 * <p>On Android 10+ writes go through MediaStore (no storage permission
 * needed); older releases write the file directly into Music/Melody.
 */
public final class CloudImport {

    public interface Listener {
        void onStart(int total, int skip);

        void onProgress(int done, int total, String name);

        void onDone(int ok, int fail, int skipped, String folder);
    }

    private CloudImport() {
    }

    public static List<JSONObject> parse(JSONObject res) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        JSONArray array = res == null ? null : res.optJSONArray("tracks");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    public static void start(final Context context, final List<JSONObject> tracks,
                             final Listener listener) {
        final Context app = context.getApplicationContext();
        final String token = Cloud.token();
        final String base = Cloud.DEFAULT_SERVER;
        final int total = tracks.size();

        new Thread(new Runnable() {
            @Override
            public void run() {
                // Index what is already on the phone first: size + extension,
                // never the title. A file that already exists is skipped instead
                // of downloaded again under a second name.
                Map<Long, Set<String>> local = LocalMedia.fingerprints(LocalMedia.scanAll(app));
                int skip = 0;
                for (JSONObject track : tracks) {
                    if (LocalMedia.present(local, track.optLong("size", 0),
                            track.optString("ext", ""))) {
                        skip++;
                    }
                }
                if (listener != null) {
                    listener.onStart(total, skip);
                }
                int ok = 0;
                int fail = 0;
                int skipped = 0;
                for (int i = 0; i < total; i++) {
                    JSONObject track = tracks.get(i);
                    String ext = track.optString("ext", "mp3");
                    String name = safeName(track.optString("title", ""), ext);
                    if (LocalMedia.present(local, track.optLong("size", 0), ext)) {
                        skipped++;
                        if (listener != null) {
                            listener.onProgress(ok + fail + skipped, total, name);
                        }
                        continue;
                    }
                    try {
                        saveOne(app, base, token, track, name, ext);
                        ok++;
                    } catch (Throwable e) {
                        fail++;
                    }
                    if (listener != null) {
                        listener.onProgress(ok + fail + skipped, total, name);
                    }
                }
                if (listener != null) {
                    listener.onDone(ok, fail, skipped, "Music/Melody");
                }
            }
        }, "melody-import").start();
    }

    private static void saveOne(Context ctx, String base, String token, JSONObject track,
                                String name, String ext) throws Exception {
        String id = track.optString("id");
        if (id.isEmpty()) {
            throw new Exception("缺少曲目 id");
        }
        String mime = mimeOf(ext);
        boolean video = isVideoExt(ext);

        if (Build.VERSION.SDK_INT >= 29) {
            Uri collection = video
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC)
                            + "/Melody");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri item = ctx.getContentResolver().insert(collection, values);
            if (item == null) {
                throw new Exception("无法创建文件");
            }
            OutputStream out = null;
            try {
                out = ctx.getContentResolver().openOutputStream(item);
                if (out == null) {
                    throw new Exception("无法写入文件");
                }
                CloudApi.downloadTo(base, token, id, out, null);
                out.flush();
            } catch (Exception e) {
                try {
                    ctx.getContentResolver().delete(item, null, null);
                } catch (Exception ignored) {
                }
                throw e;
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(item, ready, null, null);
            saveSubtitle(ctx, base, token, track, name, video);
            return;
        }

        File root = Environment.getExternalStoragePublicDirectory(
                video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC);
        File dir = new File(root, "Melody");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("无法创建目录");
        }
        File target = new File(dir, name);
        FileOutputStream out = new FileOutputStream(target);
        try {
            CloudApi.downloadTo(base, token, id, out, null);
            out.flush();
        } catch (Exception e) {
            try {
                out.close();
            } catch (Exception ignored) {
            }
            target.delete();
            throw e;
        }
        out.close();
        saveSubtitle(ctx, base, token, track, name, video);
    }

    /**
     * Brings the CC track down next to the picture.
     *
     * <p>Named after the video ({@code MV.mp4} → {@code MV.srt}) so every
     * player that auto-loads sidecar subtitles — this app included — finds it
     * without asking. A missing subtitle must never fail the video download,
     * so every error is swallowed here.</p>
     */
    private static void saveSubtitle(Context ctx, String base, String token,
                                     JSONObject track, String name, boolean video) {
        if (!video || !track.optBoolean("has_subtitle", false)) {
            return;
        }
        String ext = track.optString("subtitle_ext", "");
        if (ext.isEmpty()) {
            ext = "srt";
        }
        int dot = name.lastIndexOf('.');
        String stem = dot <= 0 ? name : name.substring(0, dot);
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_MOVIES), "Melody");
        FileOutputStream out = null;
        File target = null;
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            target = new File(dir, stem + "." + ext);
            out = new FileOutputStream(target);
            CloudApi.downloadSubtitle(base, token, track.optString("id"), out);
            out.flush();
        } catch (Throwable ignored) {
            if (target != null) {
                target.delete();
            }
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String safeName(String title, String ext) {
        String base = title == null ? "" : title.trim();
        if (base.isEmpty()) {
            base = "未命名";
        }
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        if (base.length() > 80) {
            base = base.substring(0, 80);
        }
        if (ext == null || ext.trim().isEmpty()) {
            ext = "mp3";
        }
        return base + "." + ext.toLowerCase();
    }

    private static boolean isVideoExt(String ext) {
        return "mp4".equals(ext) || "m4v".equals(ext) || "mkv".equals(ext)
                || "webm".equals(ext) || "mov".equals(ext) || "avi".equals(ext);
    }

    private static String mimeOf(String ext) {
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("flac".equals(ext)) return "audio/flac";
        if ("m4a".equals(ext) || "m4b".equals(ext)) return "audio/mp4";
        if ("aac".equals(ext)) return "audio/aac";
        if ("ogg".equals(ext) || "opus".equals(ext)) return "audio/ogg";
        if ("wav".equals(ext)) return "audio/wav";
        if ("ape".equals(ext)) return "audio/x-ape";
        if ("wv".equals(ext)) return "audio/x-wavpack";
        if ("aiff".equals(ext)) return "audio/aiff";
        if ("mp4".equals(ext) || "m4v".equals(ext)) return "video/mp4";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("webm".equals(ext)) return "video/webm";
        if ("mov".equals(ext)) return "video/quicktime";
        if ("avi".equals(ext)) return "video/x-msvideo";
        return "application/octet-stream";
    }
}
