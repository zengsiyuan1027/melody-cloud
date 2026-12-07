package cn.zengsiyuan.musicplayer.cloud;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;

import org.json.JSONObject;

/**
 * Admin card endpoints.
 *
 * <p>Kept separate from {@link CloudApi} because every call here is
 * admin-only, needs query-string building and one of them returns CSV rather
 * than JSON. The plumbing mirrors CloudApi so error messages stay identical.</p>
 */
public final class CardApi {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int CONNECT_TIMEOUT = 15000;

    private CardApi() {
    }

    // ------------------------------------------------------------- calls

    public static JSONObject list(String base, String token, int page, int size,
                                  String query, String status, String batch)
            throws IOException, CloudApi.ApiException {
        StringBuilder url = new StringBuilder(base)
                .append("/api/admin/cards?page=").append(page)
                .append("&size=").append(size)
                .append("&status=").append(enc(status == null ? "all" : status));
        if (query != null && !query.isEmpty()) {
            url.append("&q=").append(enc(query));
        }
        if (batch != null && !batch.isEmpty()) {
            url.append("&batch=").append(enc(batch));
        }
        return parse(request("GET", url.toString(), token, null));
    }

    public static JSONObject detail(String base, String token, String code)
            throws IOException, CloudApi.ApiException {
        return parse(request("GET",
                base + "/api/admin/cards/" + enc(code), token, null));
    }

    public static JSONObject create(String base, String token, JSONObject body)
            throws IOException, CloudApi.ApiException {
        return parse(request("POST", base + "/api/admin/cards", token,
                body.toString()));
    }

    public static JSONObject bulk(String base, String token, java.util.List<String> codes,
                                  String action, int days)
            throws IOException, CloudApi.ApiException {
        try {
            JSONObject body = new JSONObject();
            body.put("action", action);
            body.put("days", days);
            org.json.JSONArray array = new org.json.JSONArray();
            for (int i = 0; i < codes.size(); i++) {
                array.put(codes.get(i));
            }
            body.put("codes", array);
            return parse(request("POST", base + "/api/admin/cards/bulk", token,
                    body.toString()));
        } catch (org.json.JSONException e) {
            throw new IOException("请求内容无法编码");
        }
    }

    /** CSV text for the current filter, or an IOException with the server's words. */
    public static String exportCsv(String base, String token, String query,
                                   String status, String batch)
            throws IOException, CloudApi.ApiException {
        StringBuilder url = new StringBuilder(base)
                .append("/api/admin/cards/export.csv?status=")
                .append(enc(status == null ? "all" : status));
        if (query != null && !query.isEmpty()) {
            url.append("&q=").append(enc(query));
        }
        if (batch != null && !batch.isEmpty()) {
            url.append("&batch=").append(enc(batch));
        }
        HttpURLConnection conn = open(url.toString(), "GET", token);
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : read(in);
        conn.disconnect();
        if (code >= 400) {
            throw new CloudApi.ApiException(code, explain(body, code));
        }
        return body;
    }

    // ------------------------------------------------------------- plumbing

    private static HttpURLConnection request(String method, String url, String token,
                                              String payload) throws IOException {
        HttpURLConnection conn = open(url, method, token);
        if (payload != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream out = conn.getOutputStream();
            out.write(payload.getBytes(UTF8));
            out.close();
        }
        return conn;
    }

    private static HttpURLConnection open(String url, String method, String token)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(30000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "Melody-Android/1.10");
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

    private static JSONObject parse(HttpURLConnection conn)
            throws IOException, CloudApi.ApiException {
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : read(in);
        conn.disconnect();
        if (status >= 400) {
            throw new CloudApi.ApiException(status, explain(body, status));
        }
        try {
            return body.isEmpty() ? new JSONObject() : new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("返回内容无法解析");
        }
    }

    private static String explain(String body, int status) {
        try {
            JSONObject json = new JSONObject(body);
            if (json.has("error")) {
                return json.optString("error");
            }
            if (json.has("detail")) {
                Object detail = json.get("detail");
                return detail instanceof String ? (String) detail : detail.toString();
            }
        } catch (Exception ignored) {
            // fall through to the status-based text
        }
        if (status == 401) {
            return "登录已失效，请重新登录";
        }
        if (status == 403) {
            return "需要管理员权限";
        }
        if (status == 404) {
            return "卡密不存在";
        }
        if (status >= 500) {
            return "服务器出错了，请稍后再试";
        }
        return "请求失败（" + status + "）";
    }

    private static String enc(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }
}
