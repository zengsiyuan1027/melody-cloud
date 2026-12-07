package cn.zengsiyuan.musicplayer.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import cn.zengsiyuan.musicplayer.mv.Bridge;

/**
 * Ties the ids the local library uses to a file hash the server understands.
 *
 * <p>The original player gives every track {@code stableId(path)} — a hash of
 * the absolute file path. Those ids are stable across re-installs on one phone
 * and meaningless on any other device, which is exactly why favourites never
 * travelled. The cloud, in contrast, already knows each file's sha256 because
 * it computed one on upload.</p>
 *
 * <p>So before hashing anything this class tries to match a local file to a
 * cloud row on (size, title). Only what cannot be matched is read end to end.
 * Digests are cached per track id + size, so the expensive path happens once
 * per file, not once per sync.</p>
 */
final class SyncIndex {

    static final class Entry {
        long id;
        String path = "";
        String title = "";
        String artist = "";
        long size;
    }

    private static final String CACHE = "melody_sync_sha";

    private final SharedPreferences cache;
    private final Map<Long, Entry> byId = new HashMap<Long, Entry>();
    private final Map<Long, String> shaById = new HashMap<Long, String>();
    private final Map<String, Long> idBySha = new HashMap<String, Long>();
    private final Map<Long, List<Entry>> bySize = new HashMap<Long, List<Entry>>();

    SyncIndex(Context context) {
        cache = context.getApplicationContext()
                .getSharedPreferences(CACHE, Context.MODE_PRIVATE);
        scan(context);
        loadCached();
    }

    // ------------------------------------------------------------------ build

    private void scan(Context context) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{
                            MediaStore.Audio.Media.DATA,
                            MediaStore.Audio.Media.SIZE,
                            MediaStore.Audio.Media.TITLE,
                            MediaStore.Audio.Media.ARTIST},
                    null, null, null);
            if (cursor == null) {
                return;
            }
            int iPath = cursor.getColumnIndex(MediaStore.Audio.Media.DATA);
            int iSize = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE);
            int iTitle = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int iArtist = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST);
            while (cursor.moveToNext()) {
                String path = iPath < 0 ? null : cursor.getString(iPath);
                if (path == null || path.isEmpty()) {
                    continue;
                }
                Entry entry = new Entry();
                entry.path = path;
                entry.id = Bridge.stableId(path);
                entry.size = iSize < 0 ? 0 : cursor.getLong(iSize);
                entry.title = iTitle < 0 || cursor.isNull(iTitle) ? "" : cursor.getString(iTitle);
                entry.artist = iArtist < 0 || cursor.isNull(iArtist) ? "" : cursor.getString(iArtist);
                byId.put(entry.id, entry);
                List<Entry> bucket = bySize.get(entry.size);
                if (bucket == null) {
                    bucket = new ArrayList<Entry>();
                    bySize.put(entry.size, bucket);
                }
                bucket.add(entry);
            }
        } catch (Throwable ignored) {
            // permission revoked or provider busy: the sync simply does nothing
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void loadCached() {
        for (Map.Entry<String, ?> item : cache.getAll().entrySet()) {
            String key = item.getKey();
            if (!key.startsWith("h") || !(item.getValue() instanceof String)) {
                continue;
            }
            try {
                long id = Long.parseLong(key.substring(1));
                String raw = (String) item.getValue();
                int cut = raw.indexOf(':');
                if (cut <= 0 || cut >= raw.length() - 1) {
                    continue;
                }
                long size = Long.parseLong(raw.substring(0, cut));
                String sha = raw.substring(cut + 1);
                Entry entry = byId.get(id);
                if (entry == null || entry.size != size || sha.length() != 64) {
                    continue;
                }
                remember(id, sha);
            } catch (Throwable ignored) {
                // a corrupted entry is simply recomputed later
            }
        }
    }

    /** Matches cloud tracks to local files on size + title; no file is read. */
    void bindCloud(JSONArray tracks) {
        if (tracks == null) {
            return;
        }
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject track = tracks.optJSONObject(i);
            if (track == null) {
                continue;
            }
            String sha = track.optString("sha256", "");
            if (sha.length() != 64) {
                continue;
            }
            List<Entry> bucket = bySize.get(track.optLong("size", 0));
            if (bucket == null || bucket.isEmpty()) {
                continue;
            }
            String title = norm(track.optString("title", ""));
            Entry hit = null;
            for (Entry candidate : bucket) {
                if (norm(candidate.title).equals(title)) {
                    if (hit != null) {
                        hit = null;   // two files with the same title: ambiguous
                        break;
                    }
                    hit = candidate;
                }
            }
            if (hit == null && bucket.size() == 1) {
                hit = bucket.get(0);
            }
            if (hit != null) {
                remember(hit.id, sha);
            }
        }
    }

    // ------------------------------------------------------------------ query

    /** Hash already known for this track, without touching the file. */
    String knownSha(long id) {
        return shaById.get(id);
    }

    /** Hash for a local track id, reading the file only when nothing is known. */
    String shaOf(long id) {
        String known = shaById.get(id);
        if (known != null) {
            return known;
        }
        Entry entry = byId.get(id);
        if (entry == null) {
            return null;
        }
        String sha = hash(new File(entry.path));
        if (sha != null) {
            remember(id, sha);
            cache.edit().putString("h" + id, entry.size + ":" + sha).apply();
        }
        return sha;
    }

    long idOf(String sha) {
        Long id = sha == null ? null : idBySha.get(sha.toLowerCase(Locale.ROOT));
        return id == null ? 0L : id.longValue();
    }

    Entry entry(long id) {
        return byId.get(id);
    }

    // ---------------------------------------------------------------- internals

    private void remember(long id, String sha) {
        shaById.put(id, sha);
        if (!idBySha.containsKey(sha)) {
            idBySha.put(sha, id);
        }
    }

    private static String norm(String value) {
        if (value == null) {
            return "";
        }
        String text = value.trim().toLowerCase(Locale.ROOT);
        int dot = text.lastIndexOf('.');
        if (dot > 0 && text.length() - dot <= 6) {
            text = text.substring(0, dot);
        }
        return text;
    }

    private static String hash(File file) {
        if (file == null || !file.isFile() || file.length() <= 0) {
            return null;
        }
        FileInputStream in = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(file);
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                digest.update(buffer, 0, n);
            }
            byte[] sum = digest.digest();
            char[] hex = new char[64];
            for (int i = 0; i < sum.length; i++) {
                int value = sum[i] & 0xff;
                hex[i * 2] = Character.forDigit(value >>> 4, 16);
                hex[i * 2 + 1] = Character.forDigit(value & 0x0f, 16);
            }
            return new String(hex);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
