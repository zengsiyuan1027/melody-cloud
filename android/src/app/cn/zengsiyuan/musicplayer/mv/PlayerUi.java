package cn.zengsiyuan.musicplayer.mv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;

import java.lang.ref.WeakReference;

import cn.zengsiyuan.musicplayer.video.VideoActivity;
import cn.zengsiyuan.musicplayer.video.VideoHook;

/**
 * Entry point for the now-playing screen.
 *
 * <p>The Compose player could not express the unified mode control, the lyrics
 * or a two-pane tablet layout, so the screen is rendered by
 * {@link PlayerActivity}. This class keeps the original tap target (the mini
 * player) working and forwards videos to the MV screen instead.</p>
 */
public final class PlayerUi {

    private static WeakReference<Activity> host;

    private PlayerUi() {
    }

    public static void attach(Activity activity) {
        host = new WeakReference<>(activity);
        if (activity != null) {
            Prefs.init(activity);
            MetaStore.init(activity);
        }
    }

    public static Activity host() {
        Activity activity = host == null ? null : host.get();
        return activity == null || activity.isFinishing() ? null : activity;
    }

    /** Called from the mini player click. */
    public static void open() {
        Activity activity = host();
        Context context = activity != null ? activity : null;
        if (context == null) {
            return;
        }
        Class<?> target = isVideoPlaying() ? VideoActivity.class : PlayerActivity.class;
        try {
            Intent intent = new Intent(context, target);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            context.startActivity(intent);
            if (activity != null) {
                int enter = activity.getResources()
                        .getIdentifier("mv_slide_up", "anim", activity.getPackageName());
                int exit = activity.getResources()
                        .getIdentifier("mv_fade", "anim", activity.getPackageName());
                activity.overridePendingTransition(enter, exit);
            }
        } catch (Throwable ignored) {
            // activity missing or background launch blocked
        }
    }

    private static boolean isVideoPlaying() {
        ExoPlayer player = VideoHook.player();
        if (player == null) {
            return false;
        }
        try {
            MediaItem item = player.getCurrentMediaItem();
            if (item == null) {
                return false;
            }
            Uri uri = null;
            if (item.localConfiguration != null) {
                uri = item.localConfiguration.uri;
            }
            return uri != null && VideoHook.isVideoUri(uri.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }
}
