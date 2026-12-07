package cn.zengsiyuan.musicplayer.cloud;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.mv.Bridge;

/**
 * Carries favourites and playlists between devices.
 *
 * <p>The original player keeps both in SharedPreferences against
 * {@code stableId(path)}. Those numbers are local, so nothing was ever sent
 * anywhere — this class is the missing half. Everything travels as sha256, and
 * {@link SyncIndex} translates in both directions.</p>
 *
 * <p>Sync runs on the foreground of the library screen, throttled, and is
 * entirely best effort: a failure leaves the snapshots untouched so the next
 * run retries the same difference instead of silently dropping it.</p>
 */
public final class LibrarySync {

    private static final String PREFS = "melody_sync";
    private static final String KEY_FAV = "fav";
    private static final String KEY_PL = "pl";
    private static final String KEY_AT = "at";

    /**
     * Tracks a playlist holds that this device has no file for. They must be
     * carried back on the next push, otherwise a phone that owns only half of
     * a shared list would overwrite the other half on the server.
     */
    private static final String KEY_PEND = "pend";

    private static final long INTERVAL_MS = 15 * 1000L;

    /**
     * Hashing reads a whole file. A first sync on a large library would block
     * for minutes, so each run stops after this many unhashed tracks and the
     * rest is picked up next time — the cloud-side match usually covers most
     * of them anyway.
     */
    private static final int MAX_HASH_PER_RUN = 80;

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static volatile boolean running;
    private static long lastRun;

    private LibrarySync() {
    }

    /** Called from {@code CloudSync.onForeground}; safe to call often. */
    public static void onForeground(final Context context) {
        if (context == null) {
            return;
        }
        Cloud.init(context);
        if (!Cloud.signedIn()) {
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
                try {
                    sync(app);
                } catch (Throwable ignored) {
                    // offline or server down: try again on the next foreground
                } finally {
                    running = false;
                }
            }
        });
    }

    /**
     * Asks for a sync right away — a heart was tapped or a playlist edited.
     * The throttle is skipped, but a run already in flight still wins.
     */
    public static void request(Context context) {
        if (context == null) {
            return;
        }
        lastRun = 0L;
        onForeground(context);
    }

    // ------------------------------------------------------------------- sync

    private static void sync(Context app) {
        // org.json on Android does not declare JSONException; the compile-time
        // stub does. One wrapper keeps the body readable.
        try {
            run(app);
        } catch (Throwable ignored) {
            // offline, bad payload, revoked token: retried on the next resume
        }
    }

    private static void run(Context app) throws Exception {
        String server = Cloud.server();
        String token = Cloud.token();
        if (server == null || server.isEmpty() || token == null || token.isEmpty()) {
            return;
        }
        Bridge.init(app);

        JSONObject lib;
        try {
            lib = CloudApi.syncLibrary(server, token);
        } catch (CloudApi.ApiException e) {
            if (e.status == 401) {
                Cloud.signOut();
            }
            return;
        } catch (Throwable t) {
            return;
        }

        JSONObject cloudTracks = null;
        try {
            cloudTracks = CloudApi.tracks(server, token);
        } catch (Throwable ignored) {
            // the hash match is an optimisation; without it files are read
        }

        SyncIndex index = new SyncIndex(app);
        if (cloudTracks != null) {
            index.bindCloud(cloudTracks.optJSONArray("tracks"));
        }

        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long lastAt = prefs.getLong(KEY_AT, 0L);
        long now = System.currentTimeMillis() / 1000L;

        // ---- 1. local favourites, as hashes
        Set<Long> localIds = new HashSet<Long>(Bridge.favorites());
        Set<String> localSha = new HashSet<String>();
        List<Long> unknown = new ArrayList<Long>();
        for (Long id : localIds) {
            String sha = index.knownSha(id);
            if (sha != null) {
                localSha.add(sha);
            } else {
                unknown.add(id);
            }
        }
        boolean complete = true;
        int budget = MAX_HASH_PER_RUN;
        for (Long id : unknown) {
            if (budget <= 0) {
                complete = false;
                break;
            }
            budget--;
            String sha = index.shaOf(id);
            if (sha == null) {
                complete = false;
            } else {
                localSha.add(sha);
            }
        }

        // ---- 2. push the difference since the last successful run
        Set<String> lastFav = split(prefs.getString(KEY_FAV, ""));
        JSONArray add = new JSONArray();
        JSONArray remove = new JSONArray();
        for (String sha : localSha) {
            if (!lastFav.contains(sha)) {
                add.put(sha);
            }
        }
        if (complete) {
            // Never trust a partial hash set for deletions: a track we could
            // not read this round is not a track the user un-favourited.
            for (String sha : lastFav) {
                if (!localSha.contains(sha)) {
                    remove.put(sha);
                }
            }
        }
        boolean favSynced = true;
        if (add.length() > 0 || remove.length() > 0) {
            try {
                CloudApi.syncFavorites(server, token, add, remove);
            } catch (CloudApi.ApiException e) {
                if (e.status == 401) {
                    Cloud.signOut();
                    return;
                }
                favSynced = false;
            } catch (Throwable ignored) {
                // keep going: the playlists may still sync, but the snapshot
                // must not claim these favourites are on the server
                favSynced = false;
            }
        }

        // ---- 3. playlists: local snapshot
        JSONArray snap = array(prefs.getString(KEY_PL, ""));
        Map<String, String> cidByLid = new HashMap<String, String>();
        Map<String, String> lidByCid = new HashMap<String, String>();
        Map<String, String> sigByLid = new HashMap<String, String>();
        for (int i = 0; i < snap.length(); i++) {
            JSONObject item = snap.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String cid = item.optString("cid", "");
            String lid = item.optString("lid", "");
            if (cid.isEmpty() || lid.isEmpty()) {
                continue;
            }
            cidByLid.put(lid, cid);
            lidByCid.put(cid, lid);
            sigByLid.put(lid, item.optString("sig", ""));
        }

        Map<String, List<JSONObject>> pendingByCid = readPending(prefs.getString(KEY_PEND, ""));

        List<Bridge.PlaylistInfo> lists = Bridge.playlists();
        JSONArray push = new JSONArray();
        Map<String, String> syncedSig = new HashMap<String, String>(sigByLid);
        Map<String, String> pendingSig = new HashMap<String, String>();
        for (Bridge.PlaylistInfo info : lists) {
            if (info.id == null || info.id.isEmpty()) {
                continue;
            }
            String cid = cidByLid.get(info.id);
            if (cid == null) {
                cid = UUID.randomUUID().toString();
                cidByLid.put(info.id, cid);
                lidByCid.put(cid, info.id);
            }
            List<JSONObject> pending = pendingByCid.get(cid);
            String sig = signature(info, pending);
            if (sig.equals(sigByLid.get(info.id))) {
                continue;
            }
            JSONArray tracks = new JSONArray();
            boolean ok = true;
            for (Long tid : info.trackIds) {
                String sha = index.shaOf(tid);
                if (sha == null) {
                    ok = false;
                    break;
                }
                SyncIndex.Entry entry = index.entry(tid);
                JSONObject t = new JSONObject();
                t.put("sha256", sha);
                t.put("title", entry == null ? "" : entry.title);
                t.put("artist", entry == null ? "" : entry.artist);
                tracks.put(t);
            }
            if (!ok) {
                continue;   // an unreadable track: send the list next time, whole
            }
            if (pending != null) {
                for (JSONObject carried : pending) {
                    tracks.put(carried);
                }
            }
            JSONObject body = new JSONObject();
            body.put("id", cid);
            body.put("name", info.name == null ? "" : info.name);
            body.put("at", now);
            body.put("tracks", tracks);
            push.put(body);
            pendingSig.put(info.id, sig);
        }

        JSONArray deleted = new JSONArray();
        for (String lid : new ArrayList<String>(cidByLid.keySet())) {
            if (hasList(lists, lid)) {
                continue;
            }
            String cid = cidByLid.get(lid);
            if (cid != null) {
                deleted.put(cid);
                lidByCid.remove(cid);
            }
            cidByLid.remove(lid);
        }
        boolean plSynced = true;
        if (push.length() > 0 || deleted.length() > 0) {
            try {
                CloudApi.syncPlaylists(server, token, push, deleted);
                syncedSig.putAll(pendingSig);
            } catch (CloudApi.ApiException e) {
                if (e.status == 401) {
                    Cloud.signOut();
                    return;
                }
                plSynced = false;
            } catch (Throwable ignored) {
                // next foreground retries with the same push
                plSynced = false;
            }
        }
        if (!plSynced) {
            // keep the old signatures so every skipped list looks dirty again
            syncedSig = new HashMap<String, String>(sigByLid);
        }

        // ---- 4. pull: favourites the other device added
        JSONArray remoteFav = lib.optJSONArray("favorites");
        if (remoteFav != null) {
            for (int i = 0; i < remoteFav.length(); i++) {
                JSONObject item = remoteFav.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String sha = item.optString("sha256", "");
                long id = index.idOf(sha);
                if (id <= 0 || localIds.contains(id)) {
                    continue;
                }
                if (Bridge.toggleFavorite(id)) {
                    localIds.add(id);
                    localSha.add(sha);
                }
            }
        }

        // ---- 5. pull: playlists
        Map<String, Bridge.PlaylistInfo> byLid = new HashMap<String, Bridge.PlaylistInfo>();
        for (Bridge.PlaylistInfo info : lists) {
            byLid.put(info.id, info);
        }
        JSONArray remoteLists = lib.optJSONArray("playlists");
        if (remoteLists != null) {
            for (int i = 0; i < remoteLists.length(); i++) {
                JSONObject remote = remoteLists.optJSONObject(i);
                if (remote == null) {
                    continue;
                }
                String cid = remote.optString("id", "");
                String name = remote.optString("name", "");
                if (cid.isEmpty()) {
                    continue;
                }
                String known = lidByCid.get(cid);
                Bridge.PlaylistInfo info = known == null ? null : byLid.get(known);
                if (info == null) {
                    // Adopt a same-named local list instead of creating a twin.
                    for (Bridge.PlaylistInfo candidate : lists) {
                        if (candidate.name != null && candidate.name.equals(name)) {
                            info = candidate;
                            break;
                        }
                    }
                }
                if (info == null) {
                    info = Bridge.createPlaylist(name.isEmpty() ? "未命名歌单" : name);
                    if (info == null) {
                        continue;
                    }
                    lists.add(info);
                    byLid.put(info.id, info);
                } else if (!name.isEmpty() && !name.equals(info.name)) {
                    Bridge.renamePlaylist(info.id, name);
                    info.name = name;
                }
                cidByLid.put(info.id, cid);
                lidByCid.put(cid, info.id);

                List<JSONObject> pending = pendingByCid.get(cid);
                if (pending == null) {
                    pending = new ArrayList<JSONObject>();
                    pendingByCid.put(cid, pending);
                }
                JSONArray tracks = remote.optJSONArray("tracks");
                if (tracks == null) {
                    continue;
                }
                for (int j = 0; j < tracks.length(); j++) {
                    JSONObject t = tracks.optJSONObject(j);
                    if (t == null) {
                        continue;
                    }
                    String sha = t.optString("sha256", "");
                    long id = index.idOf(sha);
                    if (id > 0) {
                        int at = findPending(pending, sha);
                        if (at >= 0) {
                            pending.remove(at);
                        }
                        if (!info.trackIds.contains(id)) {
                            Bridge.addToPlaylist(info.id, id);
                            info.trackIds.add(id);
                        }
                    } else if (!sha.isEmpty() && findPending(pending, sha) < 0) {
                        JSONObject carried = new JSONObject();
                        carried.put("sha256", sha);
                        carried.put("title", t.optString("title", ""));
                        carried.put("artist", t.optString("artist", ""));
                        pending.add(carried);
                    }
                }
            }
        }

        // ---- 6. pull: deletions made elsewhere, but only when newer than our
        //         last successful run and only for lists we have not touched
        JSONArray removedLists = lib.optJSONArray("removed_playlists");
        if (removedLists != null) {
            for (int i = 0; i < removedLists.length(); i++) {
                JSONObject item = removedLists.optJSONObject(i);
                if (item == null || item.optLong("at", 0) <= lastAt) {
                    continue;
                }
                String cid = item.optString("id", "");
                String lid = lidByCid.get(cid);
                Bridge.PlaylistInfo info = lid == null ? null : byLid.get(lid);
                if (info == null) {
                    continue;
                }
                if (signature(info, pendingByCid.get(cid)).equals(sigByLid.get(lid))) {
                    Bridge.deletePlaylist(lid);
                    byLid.remove(lid);
                    cidByLid.remove(lid);
                }
            }
        }

        JSONArray removedFav = lib.optJSONArray("removed_favorites");
        if (removedFav != null) {
            for (int i = 0; i < removedFav.length(); i++) {
                JSONObject item = removedFav.optJSONObject(i);
                if (item == null || item.optLong("at", 0) <= lastAt) {
                    continue;
                }
                String sha = item.optString("sha256", "");
                long id = index.idOf(sha);
                if (id > 0 && localIds.contains(id) && Bridge.isFavorite(id)) {
                    Bridge.toggleFavorite(id);
                    localIds.remove(id);
                    localSha.remove(sha);
                }
            }
        }

        // ---- 7. remember what both sides agree on
        StringBuilder fav = new StringBuilder();
        for (String sha : localSha) {
            if (fav.length() > 0) {
                fav.append(',');
            }
            fav.append(sha);
        }

        JSONArray next = new JSONArray();
        for (Bridge.PlaylistInfo info : Bridge.playlists()) {
            String cid = cidByLid.get(info.id);
            if (cid == null) {
                continue;
            }
            JSONObject item = new JSONObject();
            item.put("cid", cid);
            item.put("lid", info.id);
            String synced = syncedSig.get(info.id);
            item.put("sig", synced == null ? "" : synced);
            next.put(item);
        }
        JSONObject pendJson = new JSONObject();
        for (Map.Entry<String, List<JSONObject>> entry : pendingByCid.entrySet()) {
            if (!lidByCid.containsKey(entry.getKey())) {
                continue;   // the list is gone; its leftovers are meaningless
            }
            JSONArray arr = new JSONArray();
            for (JSONObject o : entry.getValue()) {
                arr.put(o);
            }
            pendJson.put(entry.getKey(), arr);
        }
        prefs.edit()
                .putString(KEY_PEND, pendJson.toString())
                .putString(KEY_FAV, favSynced ? fav.toString() : prefs.getString(KEY_FAV, ""))
                .putString(KEY_PL, next.toString())
                .putLong(KEY_AT, complete && favSynced && plSynced ? now : lastAt)
                .apply();
    }

    // ---------------------------------------------------------------- helpers

    private static boolean hasList(List<Bridge.PlaylistInfo> lists, String id) {
        for (Bridge.PlaylistInfo info : lists) {
            if (info.id != null && info.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** Name plus ordered track ids; changes whenever the list is edited. */
    private static String signature(Bridge.PlaylistInfo info) {
        return signature(info, null);
    }

    private static String signature(Bridge.PlaylistInfo info, List<JSONObject> pending) {
        StringBuilder sb = new StringBuilder(info.name == null ? "" : info.name);
        if (info.trackIds != null) {
            for (Long id : info.trackIds) {
                sb.append(',').append(id);
            }
        }
        if (pending != null) {
            for (JSONObject item : pending) {
                sb.append('|').append(item.optString("sha256", ""));
            }
        }
        return md5(sb.toString());
    }

    private static int findPending(List<JSONObject> pending, String sha) {
        for (int i = 0; i < pending.size(); i++) {
            if (sha.equals(pending.get(i).optString("sha256", ""))) {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, List<JSONObject>> readPending(String raw) {
        Map<String, List<JSONObject>> out = new HashMap<String, List<JSONObject>>();
        JSONObject json;
        try {
            json = new JSONObject(raw == null || raw.isEmpty() ? "{}" : raw);
        } catch (Throwable ignored) {
            return out;
        }
        java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONArray arr = json.optJSONArray(key);
            if (arr == null) {
                continue;
            }
            List<JSONObject> list = new ArrayList<JSONObject>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && !item.optString("sha256", "").isEmpty()) {
                    list.add(item);
                }
            }
            if (!list.isEmpty()) {
                out.put(key, list);
            }
        }
        return out;
    }

    private static String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] sum = digest.digest(text.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : sum) {
                sb.append(Character.forDigit((b >> 4) & 0x0f, 16));
                sb.append(Character.forDigit(b & 0x0f, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private static Set<String> split(String raw) {
        Set<String> out = new HashSet<String>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String value = part.trim();
            if (!value.isEmpty()) {
                out.add(value);
            }
        }
        return out;
    }

    private static JSONArray array(String raw) {
        if (raw == null || raw.isEmpty()) {
            return new JSONArray();
        }
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }
}
