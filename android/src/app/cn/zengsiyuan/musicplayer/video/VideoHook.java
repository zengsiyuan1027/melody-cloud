package cn.zengsiyuan.musicplayer.video;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bridges the playback service ({@code PlayerService}) with the MV screen.
 *
 * <p>The service publishes its {@link ExoPlayer} instance here, so the video
 * screen can render the very same player (same process) instead of starting a
 * second playback session. Whenever the queue moves to a file whose extension
 * is a video container, the MV screen is opened automatically.</p>
 */
public final class VideoHook {

    private static final String[] VIDEO_EXTENSIONS = {
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "f4v",
            "3gp", "3g2", "ts", "m2ts", "mpg", "mpeg", "wmv", "rmvb",
            "rm", "ogv", "asf", "divx", "vob"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Context appContext;
    private static ExoPlayer player;
    private static MediaSession session;
    private static PendingIntent defaultSessionActivity;
    private static PendingIntent videoSessionActivity;
    private static WeakReference<VideoActivity> activityRef;
    private static long lastOpenAt;

    private static final Set<String> ARTWORK_INJECTED = new HashSet<>();
    private static final ExecutorService ARTWORK_EXECUTOR = Executors.newSingleThreadExecutor();

    private static final Player.Listener PLAYER_LISTENER = new Player.Listener() {
        @Override
        public void onMediaItemTransition(MediaItem mediaItem, int reason) {
            MediaItem item = mediaItem;
            if (item == null && player != null) {
                try {
                    item = player.getCurrentMediaItem();
                } catch (Throwable ignored) {
                    item = null;
                }
            }
            if (item == null) {
                return;
            }
            Uri uri = mediaUri(item);
            if (uri == null) {
                return;
            }
            boolean video = isVideoUri(uri.toString());
            updateSessionActivity(video);
            if (video) {
                scheduleArtwork();
                openVideoScreen();
            } else {
                closeVideoScreen();
            }
        }
    };

    private VideoHook() {
    }

    /** Called from {@code PlayerService#onCreate} once the ExoPlayer exists. */
    public static synchronized void attach(Context context, ExoPlayer exoPlayer) {
        attach(context, exoPlayer, null);
    }

    /**
     * Called from {@code PlayerService#onCreate}. The session is used to point the
     * system media card (lock screen / island) back to the MV screen while a video
     * is playing, and to publish per-video artwork.
     */
    public static synchronized void attach(Context context, ExoPlayer exoPlayer, MediaSession mediaSession) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
        if (mediaSession != null && mediaSession != session) {
            session = mediaSession;
            try {
                defaultSessionActivity = mediaSession.getSessionActivity();
            } catch (Throwable ignored) {
                defaultSessionActivity = null;
            }
            videoSessionActivity = buildVideoPendingIntent();
        }
        if (exoPlayer == null || exoPlayer == player) {
            if (player != null) {
                syncCurrentItem();
            }
            return;
        }
        ExoPlayer previous = player;
        player = exoPlayer;
        if (previous != null) {
            try {
                previous.removeListener(PLAYER_LISTENER);
            } catch (Throwable ignored) {
                // player already released
            }
        }
        exoPlayer.addListener(PLAYER_LISTENER);
        syncCurrentItem();
    }

    private static void syncCurrentItem() {
        if (player == null) {
            return;
        }
        try {
            MediaItem item = player.getCurrentMediaItem();
            Uri uri = item == null ? null : mediaUri(item);
            if (uri == null) {
                return;
            }
            boolean video = isVideoUri(uri.toString());
            updateSessionActivity(video);
            if (video) {
                scheduleArtwork();
            }
        } catch (Throwable ignored) {
            // ignore
        }
    }

    private static PendingIntent buildVideoPendingIntent() {
        if (appContext == null) {
            return null;
        }
        try {
            Intent intent = new Intent(appContext, VideoActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000; // FLAG_IMMUTABLE
            return PendingIntent.getActivity(appContext, 0x4D56, intent, flags);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Switches what the system media card opens: the MV screen or the app. */
    private static void updateSessionActivity(boolean video) {
        MediaSession current = session;
        if (current == null) {
            return;
        }
        PendingIntent target = video ? videoSessionActivity : defaultSessionActivity;
        if (target == null) {
            return;
        }
        try {
            current.setSessionActivity(target);
        } catch (Throwable ignored) {
            // session released or wrong thread
        }
    }

    /** Builds the video thumbnail in the background, then publishes it as artwork. */
    private static void scheduleArtwork() {
        final Context context = appContext;
        final MediaItem item = player == null ? null : player.getCurrentMediaItem();
        if (context == null || item == null) {
            return;
        }
        final Uri uri = mediaUri(item);
        if (uri == null) {
            return;
        }
        final String key = uri.toString();
        synchronized (ARTWORK_INJECTED) {
            if (ARTWORK_INJECTED.contains(key)) {
                return;
            }
        }
        ARTWORK_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final Uri artwork = VideoArtwork.ensure(context, uri);
                if (artwork == null) {
                    return;
                }
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        applyArtwork(key, artwork);
                    }
                });
            }
        });
    }

    private static void applyArtwork(String key, Uri artwork) {
        ExoPlayer current = player;
        if (current == null) {
            return;
        }
        try {
            MediaItem item = current.getCurrentMediaItem();
            Uri uri = item == null ? null : mediaUri(item);
            if (uri == null || !key.equals(uri.toString())) {
                return;
            }
            MediaMetadata metadata = item.mediaMetadata;
            if (metadata != null && artwork.equals(metadata.artworkUri)) {
                return;
            }
            MediaMetadata.Builder builder = new MediaMetadata.Builder();
            if (metadata != null) {
                builder.setTitle(metadata.title)
                        .setArtist(metadata.artist)
                        .setAlbumTitle(metadata.albumTitle)
                        .setExtras(metadata.extras);
            }
            builder.setArtworkUri(artwork);
            MediaItem replacement = new MediaItem.Builder()
                    .setMediaId(item.mediaId)
                    .setUri(item.localConfiguration != null ? item.localConfiguration.uri : uri)
                    .setMediaMetadata(builder.build())
                    .build();
            int index = current.getCurrentMediaItemIndex();
            long position = current.getCurrentPosition();
            synchronized (ARTWORK_INJECTED) {
                if (ARTWORK_INJECTED.contains(key)) {
                    return;
                }
                ARTWORK_INJECTED.add(key);
            }
            current.replaceMediaItem(index, replacement);
            current.seekTo(position);
        } catch (Throwable ignored) {
            // keep playing with the default artwork
        }
    }

    /** The shared player instance, or {@code null} when the service is not up. */
    public static ExoPlayer player() {
        return player;
    }

    public static boolean isVideoUri(String value) {
        if (value == null || value.length() == 0) {
            return false;
        }
        String clean = value;
        int cut = clean.indexOf('?');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        cut = clean.indexOf('#');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        clean = clean.toLowerCase(Locale.ROOT);
        for (String extension : VIDEO_EXTENSIONS) {
            if (clean.endsWith("." + extension)) {
                return true;
            }
        }
        return false;
    }

    static void bind(VideoActivity activity) {
        activityRef = new WeakReference<>(activity);
    }

    static void unbind(VideoActivity activity) {
        VideoActivity current = activityRef != null ? activityRef.get() : null;
        if (current == activity) {
            activityRef = null;
        }
    }

    private static Uri mediaUri(MediaItem mediaItem) {
        try {
            if (mediaItem.localConfiguration != null) {
                return mediaItem.localConfiguration.uri;
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return null;
    }

    private static void openVideoScreen() {
        final Context context = appContext;
        if (context == null) {
            return;
        }
        VideoActivity current = activityRef != null ? activityRef.get() : null;
        if (current != null && !current.isFinishing()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastOpenAt < 700L) {
            return;
        }
        if (!isAppVisible(context)) {
            return;
        }
        lastOpenAt = now;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Context ctx = appContext;
                    if (ctx == null) {
                        return;
                    }
                    Intent intent = new Intent(ctx, VideoActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    ctx.startActivity(intent);
                } catch (Throwable ignored) {
                    // background launch blocked or activity missing
                }
            }
        });
    }

    private static void closeVideoScreen() {
        VideoActivity current = activityRef != null ? activityRef.get() : null;
        if (current == null || current.isFinishing()) {
            return;
        }
        try {
            current.finishFromHook();
        } catch (Throwable ignored) {
            // ignore
        }
    }

    private static boolean isAppVisible(Context context) {
        try {
            ActivityManager manager =
                    (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) {
                return true;
            }
            List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
            if (processes == null) {
                return true;
            }
            String packageName = context.getPackageName();
            for (ActivityManager.RunningAppProcessInfo info : processes) {
                if (packageName.equals(info.processName)) {
                    return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
                }
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return true;
    }
}
