package cn.zengsiyuan.musicplayer.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import cn.zengsiyuan.musicplayer.cloud.Cloud;

/**
 * Checks the server for a newer build, downloads it and hands it to the
 * installer.
 *
 * <p>Everything here is intentionally dependency free: the app is a repackaged
 * APK with a small injected dex, so pulling in Retrofit or WorkManager is not
 * an option. One silent check per six hours on foreground, plus a manual check
 * from Settings.</p>
 */
public final class Updater {

    public static final String PREFS = "melody_update";
    public static final String AUTHORITY = "cn.zengsiyuan.musicplayer.update";

    private static final long CHECK_GAP = 6L * 60 * 60 * 1000;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static volatile boolean checking;

    private Updater() {
    }

    /** Called from MainActivity.onResume; cheap and self-throttling. */
    public static void onForeground(Context context) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        Cloud.init(app);
        final SharedPreferences prefs = prefs(app);

        // The user was sent to "install unknown apps" and came back: finish the
        // install they already agreed to instead of asking again.
        String pending = prefs.getString("pending", null);
        if (pending != null) {
            File apk = new File(pending);
            if (!apk.isFile() || apk.length() <= 0) {
                prefs.edit().remove("pending").apply();
            } else if (canInstall(app) && context instanceof Activity) {
                prefs.edit().remove("pending").apply();
                install((Activity) context, apk);
                return;
            }
        }

        if (checking) {
            return;
        }
        long last = prefs.getLong("last_check", 0);
        if (System.currentTimeMillis() - last < CHECK_GAP) {
            return;
        }
        check((Activity) (context instanceof Activity ? context : null), false);
    }

    /** Settings → "检查更新". Always hits the network and always answers. */
    public static void checkNow(Activity activity) {
        if (activity == null) {
            return;
        }
        Cloud.init(activity);
        check(activity, true);
    }

    // ------------------------------------------------------------------ check

    private static void check(final Activity activity, final boolean manual) {
        if (checking) {
            if (manual && activity != null) {
                toast(activity, "正在检查更新…");
            }
            return;
        }
        checking = true;
        final Context app = activity != null
                ? activity.getApplicationContext() : null;
        if (app == null) {
            checking = false;
            return;
        }
        final SharedPreferences prefs = prefs(app);
        final int current = versionCode(app);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String url = Cloud.server() + "/api/app/update?version_code="
                            + current + "&platform=android";
                    JSONObject res = get(url);
                    prefs.edit().putLong("last_check", System.currentTimeMillis()).apply();

                    final JSONObject latest = res.optJSONObject("latest");
                    if (latest == null || !res.optBoolean("update", false)
                            || latest.optInt("version_code", 0) <= current) {
                        if (manual && activity != null) {
                            final String name = versionName(app);
                            UI.post(new Runnable() {
                                @Override
                                public void run() {
                                    toast(activity, "已是最新版本 " + name);
                                }
                            });
                        }
                        return;
                    }
                    final boolean force = res.optBoolean("force",
                            latest.optBoolean("mandatory", false));
                    // "Later" is remembered per version so a silent check does
                    // not nag on every cold start. A forced release ignores it.
                    if (!manual && !force
                            && prefs.getInt("skipped", 0) == latest.optInt("version_code")) {
                        return;
                    }
                    if (activity == null || activity.isFinishing()) {
                        return;
                    }
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            UpdateDialog.show(activity, latest, force);
                        }
                    });
                } catch (final Throwable error) {
                    if (manual && activity != null) {
                        UI.post(new Runnable() {
                            @Override
                            public void run() {
                                toast(activity, "检查失败：" + readable(error));
                            }
                        });
                    }
                } finally {
                    checking = false;
                }
            }
        }, "update-check").start();
    }

    // --------------------------------------------------------------- download

    /** Hard ceiling on parallel ranges. Widening this is easy to write and rude
     *  to a shared origin: three sockets already hide most of the loss on this
     *  link, and more would just turn one install into a small flood. */
    private static final int MAX_PARTS = 3;
    private static final long SPLIT_FROM = 4L * 1024 * 1024;
    private static final long SPLIT_WIDE = 12L * 1024 * 1024;
    private static final int BUFFER = 64 * 1024;
    private static final long TICK_MS = 150;

    /** One in-flight download; {@link #cancel()} aborts it and closes the sockets. */
    public static final class Task {
        private volatile boolean cancelled;
        private volatile boolean failed;
        private volatile boolean rangeRefused;
        private volatile String error;
        private final List<HttpURLConnection> conns =
                Collections.synchronizedList(new ArrayList<HttpURLConnection>());
        private final AtomicLong loaded = new AtomicLong();
        private volatile long lastTick;

        void register(HttpURLConnection conn) {
            conns.add(conn);
            if (cancelled) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }

        public void cancel() {
            cancelled = true;
            synchronized (conns) {
                for (HttpURLConnection conn : conns) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
                conns.clear();
            }
        }

        public boolean cancelled() {
            return cancelled;
        }

        /** Coalesces the range threads into one UI callback per tick. */
        void progress(Listener listener, long total) {
            long now = System.currentTimeMillis();
            if (now - lastTick < TICK_MS) {
                return;
            }
            lastTick = now;
            final long done = loaded.get();
            final int percent = total > 0 ? (int) Math.min(100L, done * 100 / total) : 0;
            UI.post(new Runnable() {
                @Override
                public void run() {
                    listener.onProgress(percent, done, total);
                }
            });
        }
    }

    public interface Listener {
        void onProgress(int percent, long done, long total);

        void onDone(File apk);

        void onError(String message);
    }

    public static Task download(final Context context, final JSONObject latest,
                                final Listener listener) {
        final Task task = new Task();
        final Context app = context.getApplicationContext();
        final int version = latest.optInt("version_code", 0);
        final String expected = latest.optString("sha256", "");
        final long expectedSize = latest.optLong("size", 0);
        String path = latest.optString("download_url", "");
        final String url = path.startsWith("http") ? path : Cloud.server() + path;

        new Thread(new Runnable() {
            @Override
            public void run() {
                File part = new File(app.getCacheDir(), "update-" + version + ".apk.part");
                File target = new File(app.getCacheDir(), "update-" + version + ".apk");
                try {
                    cleanCache(app, version);
                    if (target.isFile() && target.length() > 0
                            && (expectedSize <= 0 || target.length() == expectedSize)
                            && (expected.isEmpty() || expected.equalsIgnoreCase(sha256(target)))) {
                        // Already fetched in an earlier session; install straight away.
                        finish(listener, target);
                        return;
                    }

                    boolean ok;
                    if (expectedSize >= SPLIT_FROM) {
                        ok = fetchParts(task, url, part, expectedSize, listener, app);
                        if (!ok && task.rangeRefused) {
                            // The origin answered 200 to a Range request, so the
                            // file on disk is not what we asked for. Start over.
                            task.rangeRefused = false;
                            task.failed = false;
                            task.error = null;
                            task.loaded.set(0);
                            task.lastTick = 0;
                            //noinspection ResultOfMethodCallIgnored
                            part.delete();
                            ok = fetchSingle(task, url, part, expectedSize, listener, app);
                        }
                    } else {
                        ok = fetchSingle(task, url, part, expectedSize, listener, app);
                    }
                    if (!ok) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        if (!task.cancelled) {
                            fail(listener, task.error != null ? task.error : "下载失败，请重试");
                        }
                        return;
                    }
                    if (task.cancelled) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        return;
                    }
                    if (expectedSize > 0 && part.length() != expectedSize) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        fail(listener, "安装包不完整，请重试");
                        return;
                    }
                    String actual = sha256(part);
                    if (!expected.isEmpty() && !expected.equalsIgnoreCase(actual)) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        fail(listener, "安装包校验失败，请重试");
                        return;
                    }
                    if (target.exists() && !target.delete()) {
                        fail(listener, "无法写入缓存目录");
                        return;
                    }
                    if (!part.renameTo(target)) {
                        fail(listener, "无法保存安装包");
                        return;
                    }
                    finish(listener, target);
                } catch (final Throwable error) {
                    try {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                    } catch (Throwable ignored) {
                    }
                    if (!task.cancelled) {
                        fail(listener, readable(error));
                    }
                }
            }
        }, "update-download").start();
        return task;
    }

    /** Splits the file into a handful of ranges. Returns false when the caller
     *  must fall back to a single socket, or when the transfer failed. */
    private static boolean fetchParts(Task task, String url, File part, long total,
                                      Listener listener, Context app) {
        if (part.exists() && !part.delete()) {
            task.error = "无法写入缓存目录";
            task.failed = true;
            return false;
        }
        int parts = total >= SPLIT_WIDE ? MAX_PARTS : 2;
        long chunk = total / parts;
        Thread[] workers = new Thread[parts];
        for (int i = 0; i < parts; i++) {
            long start = i * chunk;
            long end = (i == parts - 1) ? total - 1 : start + chunk - 1;
            workers[i] = new Thread(
                    new PartFetcher(task, url, part, start, end, total, listener, app),
                    "update-part-" + i);
        }
        for (int i = 0; i < parts; i++) {
            workers[i].start();
            if (i > 0) {
                // Stagger the handshakes so the origin never sees a burst.
                try {
                    Thread.sleep(120);
                } catch (InterruptedException ignored) {
                }
            }
        }
        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException ignored) {
            }
        }
        return !task.cancelled && !task.failed && !task.rangeRefused;
    }

    /** One range of the APK, written straight into its own slice of the file. */
    private static final class PartFetcher implements Runnable {
        private final Task task;
        private final String url;
        private final File part;
        private final long start;
        private final long end;
        private final long total;
        private final Listener listener;
        private final Context app;

        PartFetcher(Task task, String url, File part, long start, long end,
                    long total, Listener listener, Context app) {
            this.task = task;
            this.url = url;
            this.part = part;
            this.start = start;
            this.end = end;
            this.total = total;
            this.listener = listener;
            this.app = app;
        }

        @Override
        public void run() {
            HttpURLConnection conn = null;
            InputStream in = null;
            RandomAccessFile out = null;
            try {
                conn = open(url, task, app, start, end);
                int code = conn.getResponseCode();
                if (code == 200) {
                    // Range ignored: the whole body would land in our slice.
                    task.rangeRefused = true;
                    return;
                }
                if (code != 206) {
                    task.error = code == 429
                            ? "下载次数已达上限，请稍后再试" : "服务器返回 " + code;
                    task.failed = true;
                    return;
                }
                long want = end - start + 1;
                out = new RandomAccessFile(part, "rw");
                out.seek(start);
                in = conn.getInputStream();
                byte[] buffer = new byte[BUFFER];
                long written = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    if (task.cancelled || task.failed || task.rangeRefused) {
                        return;
                    }
                    out.write(buffer, 0, n);
                    written += n;
                    task.loaded.addAndGet(n);
                    task.progress(listener, total);
                }
                if (written != want && !task.cancelled) {
                    task.error = "分段数据不完整，请重试";
                    task.failed = true;
                }
            } catch (Throwable error) {
                if (!task.cancelled) {
                    task.failed = true;
                }
            } finally {
                close(in, out, conn);
            }
        }
    }

    /** Whole file over one connection; also the fallback when ranges are refused. */
    private static boolean fetchSingle(Task task, String url, File part, long expectedSize,
                                       Listener listener, Context app) {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            conn = open(url, task, app, -1, -1);
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                task.error = code == 429
                        ? "下载次数已达上限，请稍后再试" : "服务器返回 " + code;
                task.failed = true;
                return false;
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = expectedSize;
            }
            in = conn.getInputStream();
            out = new FileOutputStream(part);
            byte[] buffer = new byte[BUFFER];
            long done = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (task.cancelled) {
                    return false;
                }
                out.write(buffer, 0, n);
                done += n;
                task.loaded.set(done);
                task.progress(listener, total);
            }
            if (total > 0 && done != total) {
                task.error = "安装包不完整，请重试";
                task.failed = true;
                return false;
            }
            return true;
        } catch (Throwable error) {
            if (!task.cancelled) {
                task.failed = true;
            }
            return false;
        } finally {
            close(in, out, conn);
        }
    }

    private static HttpURLConnection open(String url, Task task, Context app,
                                          long start, long end) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Melody/" + versionName(app));
        conn.setRequestProperty("Accept", "application/vnd.android.package-archive");
        // Ranges and transfer encoding do not mix: ask for the stored bytes.
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (start >= 0) {
            conn.setRequestProperty("Range",
                    "bytes=" + start + "-" + (end >= 0 ? String.valueOf(end) : ""));
        }
        task.register(conn);
        return conn;
    }

    private static void close(InputStream in, Closeable out, HttpURLConnection conn) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void finish(final Listener listener, final File apk) {
        UI.post(new Runnable() {
            @Override
            public void run() {
                listener.onDone(apk);
            }
        });
    }

    private static void fail(final Listener listener, final String message) {
        UI.post(new Runnable() {
            @Override
            public void run() {
                listener.onError(message);
            }
        });
    }

    // ---------------------------------------------------------------- install

    public static boolean canInstall(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return true;
        }
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Opens the system installer. Returns false when the user must grant permission first. */
    public static boolean install(Activity activity, File apk) {
        Context app = activity.getApplicationContext();
        if (!canInstall(app)) {
            prefs(app).edit().putString("pending", apk.getAbsolutePath()).apply();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(intent);
                toast(activity, "请允许安装未知应用，返回后会自动继续");
            } catch (Throwable error) {
                toast(activity, "无法打开安装权限设置");
            }
            return false;
        }
        try {
            Uri uri = FileProvider.getUriForFile(app, AUTHORITY, apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(intent);
            return true;
        } catch (Throwable error) {
            toast(activity, "无法启动安装程序：" + readable(error));
            return false;
        }
    }

    // ------------------------------------------------------------------ utils

    public static void skip(Context context, int versionCode) {
        prefs(context).edit().putInt("skipped", versionCode).apply();
    }

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static int versionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) {
                return (int) info.getLongVersionCode();
            }
            return info.versionCode;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static String versionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionName == null ? "未知" : info.versionName;
        } catch (Throwable ignored) {
            return "未知";
        }
    }

    private static void cleanCache(Context context, int keepVersion) {
        File[] files = context.getCacheDir().listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            if (!name.startsWith("update-")) {
                continue;
            }
            if (name.startsWith("update-" + keepVersion + ".apk")) {
                continue;
            }
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static JSONObject get(String url) throws IOException, org.json.JSONException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "Melody-Update");
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readAll(in);
            if (code == 429) {
                throw new IOException("请求过于频繁，请稍后再试");
            }
            if (code != 200) {
                throw new IOException("服务器返回 " + code);
            }
            return new JSONObject(body);
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    static String sha256(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                digest.update(buffer, 0, n);
            }
            in.close();
            return hex(digest.digest());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String readable(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "网络不可用";
        }
        return message;
    }

    private static void toast(Context context, String text) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
    }
}
