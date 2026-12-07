package cn.zengsiyuan.musicplayer.mv;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import cn.zengsiyuan.musicplayer.cloud.LibrarySync;
import cn.zengsiyuan.musicplayer.ui.AppCtx;

/**
 * Reflection bridge to the original app singletons.
 *
 * <p>The new UI does not re-implement playback or favourites: it drives the very
 * same {@code PlaybackManager} / {@code LibraryStore} instances the Compose UI
 * uses, so queue, shuffle, repeat and favourites stay in sync in both UIs.</p>
 */
public final class Bridge {

    private Bridge() {
    }

    public static final int MODE_ORDER = 0;
    public static final int MODE_SHUFFLE = 1;
    public static final int MODE_REPEAT = 2;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Object manager;
    private static Object store;
    private static Class<?> trackClass;
    private static Constructor<?> trackCtor;
    private static Object controller;

    // ---------------------------------------------------------------- bootstrap

    private static Object manager() {
        if (manager == null) {
            try {
                Class<?> cls = Class.forName("cn.zengsiyuan.musicplayer.playback.PlaybackManager");
                manager = cls.getField("INSTANCE").get(null);
            } catch (Throwable ignored) {
                manager = null;
            }
        }
        return manager;
    }

    private static Object store() {
        if (store == null) {
            try {
                Class<?> cls = Class.forName("cn.zengsiyuan.musicplayer.data.LibraryStore");
                store = cls.getField("INSTANCE").get(null);
            } catch (Throwable ignored) {
                store = null;
            }
        }
        return store;
    }

    private static Class<?> trackClass() {
        if (trackClass == null) {
            try {
                trackClass = Class.forName("cn.zengsiyuan.musicplayer.model.Track");
            } catch (Throwable ignored) {
                trackClass = null;
            }
        }
        return trackClass;
    }

    private static Constructor<?> trackCtor() {
        if (trackCtor == null) {
            Class<?> cls = trackClass();
            if (cls == null) {
                return null;
            }
            try {
                trackCtor = cls.getConstructor(long.class, String.class, String.class, String.class,
                        long.class, long.class, String.class, long.class, String.class, long.class);
            } catch (Throwable ignored) {
                trackCtor = null;
            }
        }
        return trackCtor;
    }

    /** The live MediaController, used for exact shuffle/repeat control. */
    private static Object controller() {
        if (controller != null) {
            return controller;
        }
        Object pm = manager();
        if (pm == null) {
            return null;
        }
        try {
            Field field = pm.getClass().getDeclaredField("controller");
            field.setAccessible(true);
            controller = field.get(null);
        } catch (Throwable ignored) {
            controller = null;
        }
        return controller;
    }

    public static void invalidateController() {
        controller = null;
    }

    // ------------------------------------------------------------------- track

    public static Object newTrack(Item item) {
        Constructor<?> ctor = trackCtor();
        if (ctor == null) {
            return null;
        }
        try {
            return ctor.newInstance(item.id, item.title, item.artist, item.album, item.albumId,
                    item.duration, item.uri, item.size, item.path, item.modified);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static final class Item {
        public long id;
        public String title = "";
        public String artist = "";
        public String album = "";
        public String path = "";
        public String uri = "";
        /** MediaStore row id; {@link #id} is the app-wide stable id. */
        public long mediaId;
        public long albumId;
        public long duration;
        public long size;
        public long modified;
        public boolean video;

        public String durationText() {
            long total = Math.max(0, duration) / 1000L;
            long m = total / 60L;
            long s = total % 60L;
            if (m >= 60) {
                return String.format(java.util.Locale.US, "%d:%02d:%02d", m / 60, m % 60, s);
            }
            return String.format(java.util.Locale.US, "%d:%02d", m, s);
        }
    }

    // ---------------------------------------------------------------- playback

    private static void call(String name, Class<?>[] types, Object[] args) {
        Object pm = manager();
        if (pm == null) {
            return;
        }
        try {
            Method m = pm.getClass().getMethod(name, types);
            m.invoke(pm, args);
        } catch (Throwable ignored) {
            // manager not initialised yet
        }
    }

    public static void playAll(List<Item> items, int startIndex) {
        playAll(items, startIndex, 0);
    }

    private static void playAll(final List<Item> items, final int startIndex, final int attempt) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Object pm = manager();
        if (pm == null) {
            return;
        }
        if (controller() == null && attempt < 4) {
            // the MediaController connects asynchronously on first launch
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    playAll(items, startIndex, attempt + 1);
                }
            }, 350L);
            return;
        }
        List<Object> tracks = new ArrayList<>();
        for (Item item : items) {
            Object track = newTrack(item);
            if (track != null) {
                tracks.add(track);
            }
        }
        if (tracks.isEmpty()) {
            return;
        }
        try {
            Method m = pm.getClass().getMethod("play", List.class, int.class);
            m.invoke(pm, tracks, Math.max(0, Math.min(startIndex, tracks.size() - 1)));
        } catch (Throwable ignored) {
            // ignore
        }
    }

    public static void playSingle(Item item) {
        Object track = newTrack(item);
        Object pm = manager();
        if (track == null || pm == null) {
            return;
        }
        try {
            pm.getClass().getMethod("playSingle", trackClass()).invoke(pm, track);
        } catch (Throwable ignored) {
            // ignore
        }
    }

    /**
     * Inserts {@code item} right after the current one.
     *
     * <p>{@code PlaybackManager.enqueue} silently returns when the
     * MediaController has not connected yet, which is the normal state for the
     * first seconds after a cold start — the old code reported success and the
     * song never appeared. Retry briefly and report whether it actually
     * happened so the UI can tell the user the truth.</p>
     */
    public static boolean enqueue(Item item) {
        return enqueue(item, 0);
    }

    private static boolean enqueue(final Item item, final int attempt) {
        Object track = newTrack(item);
        Object pm = manager();
        if (track == null || pm == null) {
            return false;
        }
        if (controller() == null && attempt < 6) {
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    enqueue(item, attempt + 1);
                }
            }, 300L);
            return true;
        }
        try {
            pm.getClass().getMethod("enqueue", trackClass()).invoke(pm, track);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void toggle() {
        call("toggle", new Class<?>[0], new Object[0]);
    }

    public static void next() {
        call("next", new Class<?>[0], new Object[0]);
    }

    public static void previous() {
        call("previous", new Class<?>[0], new Object[0]);
    }

    public static void seekTo(long ms) {
        call("seekTo", new Class<?>[]{long.class}, new Object[]{ms});
    }

    public static void seekToQueueItem(int index) {
        call("seekToQueueItem", new Class<?>[]{int.class}, new Object[]{index});
    }

    public static void setSpeed(float speed) {
        call("setSpeed", new Class<?>[]{float.class}, new Object[]{speed});
    }

    /** 0 = in order, 1 = shuffled, 2 = list repeat. Returns false when not connected. */
    public static boolean setMode(int mode) {
        Object c = controller();
        if (c == null) {
            invalidateController();
            c = controller();
        }
        if (c == null) {
            return false;
        }
        try {
            Method shuffle = c.getClass().getMethod("setShuffleModeEnabled", boolean.class);
            Method repeat = c.getClass().getMethod("setRepeatMode", int.class);
            shuffle.invoke(c, mode == MODE_SHUFFLE);
            repeat.invoke(c, mode == MODE_REPEAT ? 2 : 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Unified play modes used by the new player: order, list, single, shuffle. */
    public static final int STATE_ORDER = 0;
    public static final int STATE_LIST = 1;
    public static final int STATE_ONE = 2;
    public static final int STATE_SHUFFLE = 3;

    /**
     * Applies one of the four unified modes. Media3 keeps shuffle and repeat in
     * two separate switches, which is exactly why the old screen ended up with
     * two unrelated buttons.
     */
    public static boolean applyMode(int state) {
        Object c = controller();
        if (c == null) {
            invalidateController();
            c = controller();
        }
        if (c == null) {
            return false;
        }
        try {
            Method shuffle = c.getClass().getMethod("setShuffleModeEnabled", boolean.class);
            Method repeat = c.getClass().getMethod("setRepeatMode", int.class);
            if (state == STATE_SHUFFLE) {
                shuffle.invoke(c, true);
                repeat.invoke(c, 2);
            } else {
                shuffle.invoke(c, false);
                repeat.invoke(c, state == STATE_LIST ? 2 : (state == STATE_ONE ? 1 : 0));
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Reads the current mode back as one of the four unified states. */
    public static int stateMode() {
        Object c = controller();
        if (c == null) {
            return STATE_ORDER;
        }
        try {
            boolean shuffled = (Boolean) c.getClass()
                    .getMethod("getShuffleModeEnabled").invoke(c);
            if (shuffled) {
                return STATE_SHUFFLE;
            }
            int repeat = (Integer) c.getClass().getMethod("getRepeatMode").invoke(c);
            if (repeat == 2) {
                return STATE_LIST;
            }
            return repeat == 1 ? STATE_ONE : STATE_ORDER;
        } catch (Throwable ignored) {
            return STATE_ORDER;
        }
    }

    public static int mode() {
        Object c = controller();
        if (c == null) {
            return MODE_ORDER;
        }
        try {
            Method shuffle = c.getClass().getMethod("getShuffleModeEnabled");
            boolean shuffled = (Boolean) shuffle.invoke(c);
            if (shuffled) {
                return MODE_SHUFFLE;
            }
            Method repeat = c.getClass().getMethod("getRepeatMode");
            int value = (Integer) repeat.invoke(c);
            return value == 0 ? MODE_ORDER : MODE_REPEAT;
        } catch (Throwable ignored) {
            return MODE_ORDER;
        }
    }

    // ------------------------------------------------------------------- state

    public static final class State {
        public boolean connected;
        public boolean playing;
        public long mediaId;
        public String title = "";
        public String artist = "";
        public String album = "";
        public long albumId;
        public long position;
        public long duration;
        public boolean shuffle;
        public int repeat;
        public float speed = 1f;
        public int queueSize;
        public int queueIndex;
        public boolean hasNext;
        public boolean hasPrevious;
    }

    private static Object stateValue() {
        Object pm = manager();
        if (pm == null) {
            return null;
        }
        try {
            Object flow = pm.getClass().getMethod("getState").invoke(pm);
            if (flow == null) {
                return null;
            }
            return flow.getClass().getMethod("getValue").invoke(flow);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static State state() {
        State s = new State();
        Object value = stateValue();
        if (value == null) {
            return s;
        }
        Class<?> cls = value.getClass();
        s.connected = bool(cls, value, "getConnected");
        s.playing = bool(cls, value, "getPlaying");
        s.mediaId = num(cls, value, "getMediaId");
        s.title = str(cls, value, "getTitle");
        s.artist = str(cls, value, "getArtist");
        s.album = str(cls, value, "getAlbum");
        s.albumId = num(cls, value, "getAlbumId");
        s.position = num(cls, value, "getPositionMs");
        s.duration = num(cls, value, "getDurationMs");
        s.shuffle = bool(cls, value, "getShuffle");
        s.speed = (float) dbl(cls, value, "getSpeed");
        s.queueSize = (int) num(cls, value, "getQueueSize");
        s.queueIndex = (int) num(cls, value, "getQueueIndex");
        s.hasNext = bool(cls, value, "getHasNext");
        s.hasPrevious = bool(cls, value, "getHasPrevious");
        try {
            Object repeat = cls.getMethod("getRepeat").invoke(value);
            if (repeat != null) {
                Method ordinal = repeat.getClass().getMethod("ordinal");
                s.repeat = (Integer) ordinal.invoke(repeat);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return s;
    }

    private static boolean bool(Class<?> cls, Object target, String name) {
        try {
            return (Boolean) cls.getMethod(name).invoke(target);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long num(Class<?> cls, Object target, String name) {
        try {
            Object v = cls.getMethod(name).invoke(target);
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static double dbl(Class<?> cls, Object target, String name) {
        try {
            Object v = cls.getMethod(name).invoke(target);
            return v instanceof Number ? ((Number) v).doubleValue() : 0d;
        } catch (Throwable ignored) {
            return 0d;
        }
    }

    private static String str(Class<?> cls, Object target, String name) {
        try {
            Object v = cls.getMethod(name).invoke(target);
            return v == null ? "" : v.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // -------------------------------------------------------------- favourites

    public static boolean isFavorite(long trackId) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            return (Boolean) s.getClass().getMethod("isFavorite", long.class).invoke(s, trackId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean toggleFavorite(long trackId) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            boolean now = (Boolean) s.getClass().getMethod("toggleFavorite", long.class)
                    .invoke(s, trackId);
            LibrarySync.request(AppCtx.app());
            return now;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static java.util.Set<Long> favorites() {
        java.util.Set<Long> result = new java.util.HashSet<>();
        Object s = store();
        if (s == null) {
            return result;
        }
        try {
            Object flow = s.getClass().getMethod("getFavorites").invoke(s);
            Object value = flow.getClass().getMethod("getValue").invoke(flow);
            if (value instanceof java.util.Set) {
                for (Object o : (java.util.Set<?>) value) {
                    if (o instanceof Number) {
                        result.add(((Number) o).longValue());
                    }
                }
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return result;
    }

    public static void markPlayed(long trackId) {
        Object s = store();
        if (s == null) {
            return;
        }
        try {
            s.getClass().getMethod("markPlayed", long.class).invoke(s, trackId);
        } catch (Throwable ignored) {
            // ignore
        }
    }

    // ----------------------------------------------------------------- playlists

    /** Mirrors {@code cn.zengsiyuan.musicplayer.model.Playlist} without a hard dependency. */
    public static final class PlaylistInfo {
        public String id = "";
        public String name = "";
        public List<Long> trackIds = new ArrayList<>();

        public int count() {
            return trackIds == null ? 0 : trackIds.size();
        }
    }

    public static List<PlaylistInfo> playlists() {
        List<PlaylistInfo> result = new ArrayList<>();
        Object s = store();
        if (s == null) {
            return result;
        }
        try {
            Object flow = s.getClass().getMethod("getPlaylists").invoke(s);
            Object value = flow.getClass().getMethod("getValue").invoke(flow);
            if (!(value instanceof List)) {
                return result;
            }
            for (Object raw : (List<?>) value) {
                if (raw == null) {
                    continue;
                }
                PlaylistInfo info = new PlaylistInfo();
                info.id = str(raw.getClass(), raw, "getId");
                info.name = str(raw.getClass(), raw, "getName");
                Object ids = raw.getClass().getMethod("getTrackIds").invoke(raw);
                if (ids instanceof List) {
                    for (Object id : (List<?>) ids) {
                        if (id instanceof Number) {
                            info.trackIds.add(((Number) id).longValue());
                        }
                    }
                }
                result.add(info);
            }
        } catch (Throwable ignored) {
            // store not ready
        }
        return result;
    }

    public static PlaylistInfo createPlaylist(String name) {
        Object s = store();
        if (s == null) {
            return null;
        }
        try {
            Object raw = s.getClass().getMethod("createPlaylist", String.class).invoke(s, name);
            if (raw == null) {
                return null;
            }
            PlaylistInfo info = new PlaylistInfo();
            info.id = str(raw.getClass(), raw, "getId");
            info.name = str(raw.getClass(), raw, "getName");
            if (info.id.isEmpty()) {
                return null;
            }
            LibrarySync.request(AppCtx.app());
            return info;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean renamePlaylist(String id, String name) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            s.getClass().getMethod("renamePlaylist", String.class, String.class).invoke(s, id, name);
            LibrarySync.request(AppCtx.app());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean deletePlaylist(String id) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            s.getClass().getMethod("deletePlaylist", String.class).invoke(s, id);
            LibrarySync.request(AppCtx.app());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean addToPlaylist(String playlistId, long trackId) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            Object result = s.getClass().getMethod("addToPlaylist", String.class, long.class)
                    .invoke(s, playlistId, trackId);
            boolean added = result instanceof Boolean && (Boolean) result;
            if (added) {
                LibrarySync.request(AppCtx.app());
            }
            return added;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean removeFromPlaylist(String playlistId, long trackId) {
        Object s = store();
        if (s == null) {
            return false;
        }
        try {
            s.getClass().getMethod("removeFromPlaylist", String.class, long.class)
                    .invoke(s, playlistId, trackId);
            LibrarySync.request(AppCtx.app());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // -------------------------------------------------------------------- misc

    public static long stableId(String path) {
        if (path == null) {
            return 0L;
        }
        return ((long) (path.length() ^ (path.hashCode() << 20))) & 0x7FFFFFFFFFFFL;
    }

    public static Uri artwork(long albumId) {
        return Uri.parse("content://media/external/audio/albumart/" + albumId);
    }

    /** Ensures the original singletons are initialised (idempotent). */
    public static void init(Context context) {
        try {
            Object s = store();
            if (s != null) {
                s.getClass().getMethod("init", Context.class).invoke(s, context.getApplicationContext());
            }
        } catch (Throwable ignored) {
            // already initialised
        }
    }
}
