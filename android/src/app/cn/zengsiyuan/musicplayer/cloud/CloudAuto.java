package cn.zengsiyuan.musicplayer.cloud;

import android.content.Context;
import android.net.Uri;

/**
 * Immediate backup hook for the player.
 *
 * <p>The actual upload lives in {@link CloudSync}, which also owns the
 * foreground scan, so there is a single in-flight set and a single ledger.
 * This class only keeps the call sites in the player and the video screen
 * unchanged.</p>
 */
public final class CloudAuto {

    private CloudAuto() {
    }

    /**
     * Fire-and-forget upload of the file that was just opened. Does nothing
     * when signed out, when automatic backup is off, or when it is already in
     * the cloud.
     */
    public static void maybeUpload(Context context, String uriString, String title) {
        if (context == null || uriString == null || uriString.isEmpty()) {
            return;
        }
        try {
            CloudSync.uploadNow(context, Uri.parse(uriString), title);
        } catch (Throwable ignored) {
            // malformed URI: nothing to back up
        }
    }
}
