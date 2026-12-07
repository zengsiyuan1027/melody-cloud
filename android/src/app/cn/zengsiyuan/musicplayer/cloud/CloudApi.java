package cn.zengsiyuan.musicplayer.cloud;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONObject;

/**
 * Minimal JSON-over-HTTPS client for the Melody Cloud API.
 * Every call blocks, so it must run off the main thread.
 */
public final class CloudApi {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int CONNECT_TIMEOUT = 15000;

    public interface Progress {
        void onProgress(long done, long total);
    }

    public static class ApiException extends Exception {
        public final int status;
        /** Machine readable reason, e.g. "cloud_expired"; empty when absent. */
        public final String code;

        ApiException(int status, String message) {
            this(status, message, "");
        }

        ApiException(int status, String message, String code) {
            super(message);
            this.status = status;
            this.code = code == null ? "" : code;
        }

        public boolean is(String reason) {
            return reason.equals(code);
        }
    }

    private CloudApi() {
    }

    // ------------------------------------------------------------- plumbing

    private static HttpURLConnection open(String url, String method, String token)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(60000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "Melody-Android/1.7");
        if (token != null && !token.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        return conn;
    }

    private static String read(InputStream in) throws IOException {
        BufferedInputStream buf = new BufferedInputStream(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = buf.read(chunk)) > 0) {
            out.write(chunk, 0, n);
        }
        return new String(out.toByteArray(), UTF8);
    }

    private static JSONObject parse(HttpURLConnection conn) throws IOException, ApiException {
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : read(in);
        conn.disconnect();
        if (status >= 400) {
            String message = null;
            String code = "";
            try {
                JSONObject json = new JSONObject(body);
                code = json.optString("code", "");
                if (json.has("error")) {
                    message = json.optString("error", null);
                } else if (json.has("detail")) {
                    Object detail = json.get("detail");
                    if (detail instanceof String) {
                        message = (String) detail;
                    } else if (detail != null) {
                        message = detail.toString();
                    }
                }
            } catch (Exception ignored) {
                // fall back to a message derived from the status code
            }
            if (message == null || message.trim().isEmpty()) {
                message = explain(status);
            }
            throw new ApiException(status, message, code);
        }
        try {
            return body.isEmpty() ? new JSONObject() : new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("返回内容无法解析");
        }
    }

    private static String explain(int status) {
        switch (status) {
            case 400:
                return "填写的内容不合法";
            case 401:
                return "用户名或密码不对";
            case 403:
                return "邀请码不对，或这个账号已被停用";
            case 404:
                return "服务器上找不到这个接口";
            case 413:
                return "文件太大，服务器拒绝了";
            case 429:
                return "尝试次数太多，请过一会再试";
            default:
                if (status >= 500) {
                    return "服务器出错 (" + status + ")";
                }
                return "请求失败 (" + status + ")";
        }
    }

    private static JSONObject json(String base, String path, String method, String token,
                                   JSONObject body) throws IOException, ApiException {
        HttpURLConnection conn = open(base + path, method, token);
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(UTF8);
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = conn.getOutputStream();
            out.write(bytes);
            out.close();
        }
        return parse(conn);
    }

    // ----------------------------------------------------------------- auth

    public static JSONObject login(String base, String username, String password)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("username", username);
            body.put("password", password);
        } catch (Exception ignored) {
        }
        return json(base, "/api/auth/login", "POST", null, body);
    }

    public static JSONObject register(String base, String username, String password, String code)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("username", username);
            body.put("password", password);
            if (code != null && !code.isEmpty()) {
                body.put("code", code);
            }
        } catch (Exception ignored) {
        }
        return json(base, "/api/auth/register", "POST", null, body);
    }

    /** Cheap reachability probe used by the login screen. */
    public static String health(String base) throws IOException, ApiException {
        HttpURLConnection conn = open(base + "/api/health", "GET", null);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        int status = conn.getResponseCode();
        String body = "";
        try {
            InputStream in = conn.getInputStream();
            if (in != null) {
                body = read(in);
            }
        } catch (Exception ignored) {
        }
        conn.disconnect();
        if (status >= 400) {
            throw new ApiException(status, explain(status));
        }
        return body;
    }

    public static JSONObject me(String base, String token) throws IOException, ApiException {
        return json(base, "/api/me", "GET", token, null);
    }

    public static void logout(String base, String token) {
        try {
            json(base, "/api/auth/logout", "POST", token, new JSONObject());
        } catch (Exception ignored) {
        }
    }

    // --------------------------------------------------------------- tracks

    public static JSONObject tracks(String base, String token) throws IOException, ApiException {
        return json(base, "/api/tracks", "GET", token, null);
    }

    // ---------------------------------------------------------- library sync

    /** Every favourite and playlist for this account, keyed by file hash. */
    public static JSONObject syncLibrary(String base, String token)
            throws IOException, ApiException {
        return json(base, "/api/sync/library", "GET", token, null);
    }

    public static JSONObject syncFavorites(String base, String token,
                                           org.json.JSONArray add,
                                           org.json.JSONArray remove)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("add", add == null ? new org.json.JSONArray() : add);
            body.put("remove", remove == null ? new org.json.JSONArray() : remove);
        } catch (Exception ignored) {
        }
        return json(base, "/api/sync/favorites", "POST", token, body);
    }

    public static JSONObject syncPlaylists(String base, String token,
                                           org.json.JSONArray playlists,
                                           org.json.JSONArray deleted)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("playlists", playlists == null ? new org.json.JSONArray() : playlists);
            body.put("deleted", deleted == null ? new org.json.JSONArray() : deleted);
        } catch (Exception ignored) {
        }
        return json(base, "/api/sync/playlists", "POST", token, body);
    }

    // ---------------------------------------------------------------- admin

    public static JSONObject adminOverview(String base, String token)
            throws IOException, ApiException {
        return json(base, "/api/admin/overview", "GET", token, null);
    }

    public static JSONObject adminUsers(String base, String token)
            throws IOException, ApiException {
        return json(base, "/api/admin/users", "GET", token, null);
    }

    /** PATCH one account: quota_mb, disabled, is_admin, password. */
    public static JSONObject adminUpdate(String base, String token, int uid, JSONObject body)
            throws IOException, ApiException {
        return json(base, "/api/admin/users/" + uid, "PATCH", token, body);
    }

    public static JSONObject adminDelete(String base, String token, int uid)
            throws IOException, ApiException {
        return json(base, "/api/admin/users/" + uid, "DELETE", token, null);
    }

    /** Kicks every session of one account; the account itself stays usable. */
    public static JSONObject adminLogout(String base, String token, int uid)
            throws IOException, ApiException {
        return json(base, "/api/admin/users/" + uid + "/logout", "POST", token,
                new JSONObject());
    }

    public static JSONObject adminAudit(String base, String token, int limit)
            throws IOException, ApiException {
        return json(base, "/api/admin/audit?limit=" + limit, "GET", token, null);
    }

    public static void delete(String base, String token, String id) throws IOException, ApiException {
        json(base, "/api/tracks/" + id, "DELETE", token, null);
    }

    public static String streamUrl(String base, String id) {
        return base + "/api/tracks/" + id + "/stream";
    }

    public static Map<String, String> authHeader(String token) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Authorization", "Bearer " + token);
        return headers;
    }

    /**
     * Streams one file as multipart/form-data. The total length is known up
     * front when the provider reports a size, otherwise chunked encoding is used.
     */

    // ------------------------------------------------------------- card keys

    /**
     * RSA-OAEP over {@code "<code>|<unix>|<nonce>"}.
     *
     * <p>The code never travels in clear text, so it cannot be replayed from an
     * access log or a proxy trace. The private half stays on the server and is
     * only used to decrypt this one field.</p>
     */
    private static String sealCard(String pem, String plain) throws Exception {
        String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        byte[] der = android.util.Base64.decode(body, android.util.Base64.DEFAULT);
        java.security.PublicKey key = java.security.KeyFactory.getInstance("RSA")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(der));
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPPadding");
        javax.crypto.spec.OAEPParameterSpec spec = new javax.crypto.spec.OAEPParameterSpec(
                "SHA-256", "MGF1", java.security.spec.MGF1ParameterSpec.SHA256,
                javax.crypto.spec.PSource.PSpecified.DEFAULT);
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key, spec);
        return android.util.Base64.encodeToString(
                cipher.doFinal(plain.getBytes(UTF8)), android.util.Base64.NO_WRAP);
    }

    public static JSONObject publicKey(String base) throws IOException, ApiException {
        return json(base, "/api/app/pubkey", "GET", null, null);
    }

    /** Redeems one card and returns the new quota in {@code quota_bytes}. */
    public static JSONObject redeemCard(String base, String token, String code)
            throws IOException, ApiException {
        String plain = code + "|" + (System.currentTimeMillis() / 1000L)
                + "|" + Long.toHexString(System.nanoTime());
        JSONObject body = new JSONObject();
        try {
            body.put("blob", sealCard(publicKey(base).optString("key"), plain));
        } catch (Exception e) {
            throw new ApiException(0, "兑换码加密失败");
        }
        return json(base, "/api/cards/redeem", "POST", token, body);
    }

    public static JSONObject adminCardsCreate(String base, String token, JSONObject body)
            throws IOException, ApiException {
        return json(base, "/api/admin/cards", "POST", token, body);
    }

    public static JSONObject adminCardsList(String base, String token)
            throws IOException, ApiException {
        return json(base, "/api/admin/cards", "GET", token, null);
    }

    // --------------------------------------------------------- announcements

    /** Broadcast feed. Works without a token: a notice may need to reach a
     *  client whose session already expired. */
    public static JSONObject appAnnounce(String base) throws IOException, ApiException {
        return json(base, "/api/app/announce", "GET", null, null);
    }

    public static JSONObject adminAnnouncements(String base, String token, String query)
            throws IOException, ApiException {
        String path = "/api/admin/announcements?size=100";
        if (query != null && !query.isEmpty()) {
            path += "&q=" + java.net.URLEncoder.encode(query, "UTF-8");
        }
        return json(base, path, "GET", token, null);
    }

    public static JSONObject adminAnnounceCreate(String base, String token, JSONObject body)
            throws IOException, ApiException {
        return json(base, "/api/admin/announcements", "POST", token, body);
    }

    public static JSONObject adminAnnounceUpdate(String base, String token, int id,
                                                 JSONObject body)
            throws IOException, ApiException {
        return json(base, "/api/admin/announcements/" + id, "PATCH", token, body);
    }

    public static JSONObject adminAnnounceDelete(String base, String token, int id)
            throws IOException, ApiException {
        return json(base, "/api/admin/announcements/" + id, "DELETE", token, null);
    }

    public static JSONObject upload(String base, String token, InputStream source, long size,
                                    String fileName, String mime, String title, Progress progress)
            throws IOException, ApiException {
        return upload(base, token, source, size, fileName, mime, title, progress, "");
    }

    /**
     * @param origin where the file came from — {@code library} (Music/Movies
     *               folder), {@code player} (opened in the player) or
     *               {@code manual} (user picked it). The server refuses video
     *               without one, so a stray scan can never push the camera roll.
     */
    public static JSONObject upload(String base, String token, InputStream source, long size,
                                    String fileName, String mime, String title, Progress progress,
                                    String origin)
            throws IOException, ApiException {
        String boundary = "----MelodyBoundary" + System.currentTimeMillis();
        String safeName = fileName == null || fileName.isEmpty() ? "upload.bin" : fileName;
        safeName = safeName.replace("\"", "").replace("\r", "").replace("\n", "");

        StringBuilder head = new StringBuilder();
        head.append("--").append(boundary).append("\r\n");
        head.append("Content-Disposition: form-data; name=\"title\"\r\n\r\n");
        head.append(title == null ? "" : title).append("\r\n");
        if (origin != null && !origin.isEmpty()) {
            head.append("--").append(boundary).append("\r\n");
            head.append("Content-Disposition: form-data; name=\"source\"\r\n\r\n");
            head.append(origin).append("\r\n");
        }
        head.append("--").append(boundary).append("\r\n");
        head.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                .append(safeName).append("\"\r\n");
        head.append("Content-Type: ").append(mime == null ? "application/octet-stream" : mime)
                .append("\r\n\r\n");
        byte[] headBytes = head.toString().getBytes(UTF8);
        byte[] tailBytes = ("\r\n--" + boundary + "--\r\n").getBytes(UTF8);

        HttpURLConnection conn = open(base + "/api/tracks", "POST", token);
        conn.setDoOutput(true);
        conn.setReadTimeout(180000);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        if (size > 0) {
            conn.setFixedLengthStreamingMode(headBytes.length + size + tailBytes.length);
        } else {
            conn.setChunkedStreamingMode(64 * 1024);
        }

        long done = 0;
        OutputStream out = conn.getOutputStream();
        out.write(headBytes);
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = source.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            done += n;
            if (progress != null) {
                progress.onProgress(done, size);
            }
        }
        out.write(tailBytes);
        out.flush();
        out.close();
        source.close();
        return parse(conn);
    }

    // ------------------------------------------------------------- subtitles

    /**
     * Uploads (or replaces) the sidecar subtitle of one video.
     *
     * <p>Kept separate from {@link #upload} because a subtitle is not a track:
     * it is a few kilobytes of text that belongs to an existing id, does not
     * count against the quota, and is only ever accepted for a video.</p>
     */
    public static JSONObject uploadSubtitle(String base, String token, String trackId,
                                            InputStream source, long size, String fileName)
            throws IOException, ApiException {
        return postFile(base + "/api/tracks/" + trackId + "/subtitle", token, source, size,
                fileName, "text/plain; charset=utf-8");
    }

    /** Uploads (or replaces) the poster image of one track. */
    public static JSONObject uploadCover(String base, String token, String trackId,
                                         InputStream source, long size, String fileName)
            throws IOException, ApiException {
        return postFile(base + "/api/tracks/" + trackId + "/cover", token, source, size,
                fileName, "image/jpeg");
    }

    /** Poster bytes, or {@code null} when the track has no cover yet. */
    public static byte[] cover(String base, String token, String trackId)
            throws IOException, ApiException {
        HttpURLConnection conn = open(base + "/api/tracks/" + trackId + "/cover", "GET", token);
        int status = conn.getResponseCode();
        if (status == 404) {
            conn.disconnect();
            return null;
        }
        if (status >= 400) {
            conn.disconnect();
            throw new ApiException(status, explain(status));
        }
        InputStream in = null;
        try {
            in = new BufferedInputStream(conn.getInputStream());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            conn.disconnect();
        }
    }

    /** One small file in one multipart field — subtitles and posters. */
    private static JSONObject postFile(String url, String token, InputStream source, long size,
                                       String fileName, String mime)
            throws IOException, ApiException {
        String boundary = "----MelodyPart" + System.currentTimeMillis();
        String safeName = fileName == null || fileName.isEmpty() ? "part.bin" : fileName;
        safeName = safeName.replace("\"", "").replace("\r", "").replace("\n", "");
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\""
                + safeName + "\"\r\n"
                + "Content-Type: " + mime + "\r\n\r\n";
        byte[] headBytes = head.getBytes(UTF8);
        byte[] tailBytes = ("\r\n--" + boundary + "--\r\n").getBytes(UTF8);

        HttpURLConnection conn = open(url, "POST", token);
        conn.setDoOutput(true);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        if (size > 0) {
            conn.setFixedLengthStreamingMode(headBytes.length + size + tailBytes.length);
        } else {
            conn.setChunkedStreamingMode(16 * 1024);
        }
        OutputStream out = conn.getOutputStream();
        try {
            out.write(headBytes);
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = source.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            out.write(tailBytes);
            out.flush();
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            try {
                source.close();
            } catch (IOException ignored) {
            }
        }
        return parse(conn);
    }

    /** Copies the subtitle into {@code out}; a 404 means the video has none. */
    public static long downloadSubtitle(String base, String token, String trackId,
                                        OutputStream out) throws IOException, ApiException {
        HttpURLConnection conn = open(base + "/api/tracks/" + trackId + "/subtitle", "GET", token);
        int status = conn.getResponseCode();
        if (status >= 400) {
            conn.disconnect();
            throw new ApiException(status, status == 404 ? "这个视频没有字幕" : explain(status));
        }
        InputStream in = new BufferedInputStream(conn.getInputStream());
        byte[] buffer = new byte[16 * 1024];
        long done = 0;
        int n;
        try {
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done += n;
            }
            out.flush();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            conn.disconnect();
        }
        return done;
    }

    /** Saves a remote track to a local file, reporting byte progress. */
    public static void download(String base, String token, String id, File target, Progress progress)
            throws IOException, ApiException {
        HttpURLConnection conn = open(streamUrl(base, id) + "?download=1", "GET", token);
        int status = conn.getResponseCode();
        if (status >= 400) {
            conn.disconnect();
            throw new ApiException(status, "下载失败 (" + status + ")");
        }
        long total = conn.getContentLength();
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        InputStream in = new BufferedInputStream(conn.getInputStream());
        FileOutputStream out = new FileOutputStream(target);
        byte[] buffer = new byte[64 * 1024];
        long done = 0;
        int n;
        try {
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done += n;
                if (progress != null) {
                    progress.onProgress(done, total);
                }
            }
            out.flush();
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            try {
                in.close();
            } catch (IOException ignored) {
            }
            conn.disconnect();
        }
    }

    /** Streams a remote track into an arbitrary sink (MediaStore, socket, ...). */
    public static long downloadTo(String base, String token, String id, OutputStream out,
                                  Progress progress) throws IOException, ApiException {
        HttpURLConnection conn = open(streamUrl(base, id) + "?download=1", "GET", token);
        int status = conn.getResponseCode();
        if (status >= 400) {
            conn.disconnect();
            throw new ApiException(status, explain(status));
        }
        long total = conn.getContentLength();
        InputStream in = new BufferedInputStream(conn.getInputStream());
        byte[] buffer = new byte[64 * 1024];
        long done = 0;
        int n;
        try {
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done += n;
                if (progress != null) {
                    progress.onProgress(done, total);
                }
            }
            out.flush();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            conn.disconnect();
        }
        return done;
    }
}
