package cn.zengsiyuan.musicplayer.video;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;

/**
 * Builds a small JPEG thumbnail for a video file so the system media card
 * (lock screen / notification island) can show real artwork instead of the
 * generic placeholder.
 */
public final class VideoArtwork {

    private static final int TARGET_WIDTH = 512;
    private static final String CACHE_DIR = "video_art";

    private VideoArtwork() {
    }

    /** Returns a {@code file://} uri for the cached thumbnail, generating it if needed. */
    public static Uri ensure(Context context, Uri videoUri) {
        if (context == null || videoUri == null) {
            return null;
        }
        String path = pathOf(videoUri);
        if (path == null) {
            return null;
        }
        File target = cacheFile(context, path);
        if (target.exists() && target.length() > 0) {
            return Uri.fromFile(target);
        }
        Bitmap frame = null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(path);
            long durationMs = parseLong(safeExtract(retriever,
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            long atMs = durationMs > 12000L ? durationMs / 3L : 2000000L;
            frame = retriever.getFrameAtTime(atMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) {
                frame = retriever.getFrameAtTime(0L);
            }
        } catch (Throwable ignored) {
            // unsupported container / codec, simply no artwork
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignored) {
                // ignore
            }
        }
        if (frame == null) {
            return null;
        }
        Bitmap scaled = scale(frame);
        boolean written = false;
        FileOutputStream out = null;
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            out = new FileOutputStream(target);
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out);
            out.flush();
            written = true;
        } catch (Throwable ignored) {
            written = false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
            if (scaled != frame) {
                scaled.recycle();
            }
            frame.recycle();
        }
        if (!written || target.length() <= 0) {
            return null;
        }
        return Uri.fromFile(target);
    }

    private static String safeExtract(MediaMetadataRetriever retriever, int key) {
        try {
            return retriever.extractMetadata(key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap scale(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        if (width <= 0 || height <= 0) {
            return source;
        }
        if (width <= TARGET_WIDTH) {
            return source;
        }
        float ratio = TARGET_WIDTH / (float) width;
        int targetHeight = Math.max(1, Math.round(height * ratio));
        return Bitmap.createScaledBitmap(source, TARGET_WIDTH, targetHeight, true);
    }

    private static File cacheFile(Context context, String path) {
        File dir = new File(context.getCacheDir(), CACHE_DIR);
        return new File(dir, md5(path) + ".jpg");
    }

    private static String pathOf(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            String raw = uri.toString();
            return raw.length() > 0 ? raw : null;
        }
        if ("file".equalsIgnoreCase(scheme)) {
            return uri.getPath();
        }
        return null;
    }

    private static long parseLong(String value) {
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String md5(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(value.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                String hex = Integer.toHexString(b & 0xFF);
                if (hex.length() == 1) {
                    sb.append('0');
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
