package cn.zengsiyuan.musicplayer.ui;

import cn.zengsiyuan.musicplayer.model.Track;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * The click handler behind the extra "从列表删除" row in the library menu.
 *
 * <p>TrackRow already accepts an optional third menu entry (used by the
 * playlist screen for "从当前合集移除"). The library passed {@code null} there,
 * which is why a song could not be removed from the main list at all. This
 * class fills that slot: it keeps the row's track and routes the click to
 * {@link TrackDelete}.</p>
 */
public final class DeleteTrackAction implements Function0<Unit> {

    private final Track track;

    public DeleteTrackAction(Track track) {
        this.track = track;
    }

    @Override
    public Unit invoke() {
        TrackDelete.ask(track);
        return Unit.INSTANCE;
    }
}
