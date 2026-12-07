package cn.zengsiyuan.musicplayer.data;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

/**
 * Pulls a poster frame out of a video.
 *
 * <p>The library list asks {@link ArtworkLoader} for a 48 dp square. Music
 * files answer with embedded album art or a MediaStore thumbnail, but a video
 * has neither — which is why an MV showed a grey note icon on the home screen
 * while the player itself drew a real frame. This class fills that gap: when
 * the retriever has no embedded picture, a frame from the first seconds is
 * used as the artwork instead.</p>
 *
 * <p>Called from a patched branch of {@code ArtworkLoader.decode}; never
 * throws, and returns {@code null} for audio files so the caller keeps its
 * existing fallback.</p>
 */
public final class ArtworkFallback {

    private static final int MAX_SIDE = 512;
    private static final long AT_US = 1000000L;

    private ArtworkFallback() {
    }

    public static Bitmap frame(MediaMetadataRetriever retriever) {
        if (retriever == null) {
            return null;
        }
        Bitmap frame = null;
        try {
            frame = retriever.getFrameAtTime(AT_US,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } catch (Throwable ignored) {
            // container without a video track, or a codec the phone cannot open
        }
        if (frame == null) {
            try {
                frame = retriever.getFrameAtTime(0L);
            } catch (Throwable ignored) {
                // still nothing: treat it as audio
            }
        }
        if (frame == null) {
            return null;
        }
        return scale(frame);
    }

    private static Bitmap scale(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= MAX_SIDE) {
            return source;
        }
        float ratio = (float) MAX_SIDE / (float) longest;
        int targetW = Math.max(1, Math.round(width * ratio));
        int targetH = Math.max(1, Math.round(height * ratio));
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true);
            if (scaled != source) {
                source.recycle();
            }
            return scaled;
        } catch (Throwable ignored) {
            return source;
        }
    }
}
