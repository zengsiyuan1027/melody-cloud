package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.lang.reflect.Method;

import cn.zengsiyuan.musicplayer.model.Track;

/**
 * "Delete from this phone" for a library row.
 *
 * <p>The library list never had a delete action: its long-press menu only
 * offered "play next" and "add to collection", so a song could be added but
 * never taken away. This class backs the extra menu item that fills that gap.
 * Deletion is limited to the local file — a copy already backed up in Melody
 * Cloud is deliberately left alone, because deleting here should not silently
 * wipe the user's off-device backup.</p>
 */
public final class TrackDelete {

    private TrackDelete() {
    }

    public static void ask(Track track) {
        if (track == null) {
            return;
        }
        final Activity activity = AppCtx.activity();
        if (activity == null) {
            // Should not happen while the row menu is open; say so instead of
            // swallowing the tap.
            android.content.Context app = AppCtx.app();
            if (app != null) {
                Toast.makeText(app, "界面已关闭，请重试", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final String title = clean(track.getTitle());
        final String path = pathOf(track);
        final String uri = track.getUri();
        if (path == null && (uri == null || uri.isEmpty())) {
            toast(activity, "这个条目没有对应的文件");
            return;
        }

        AlertDialog dialog = new AlertDialog.Builder(
                activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("删除本机文件")
                .setMessage("「" + (title.isEmpty() ? "未命名" : title)
                        + "」将从手机存储中删除。云端已备份的副本不受影响。")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        remove(activity, path, uri, title);
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        try {
            dialog.show();
        } catch (Throwable t) {
            toast(activity, "弹窗打不开：" + t.getClass().getSimpleName());
        }
    }

    private static void remove(final Activity activity, String path, String uri, String title) {
        boolean deleted = false;
        if (path != null) {
            try {
                File file = new File(path);
                deleted = file.isFile() && file.delete();
            } catch (Throwable ignored) {
                // fall through to the content resolver
            }
        }
        if (!deleted && uri != null && uri.startsWith("content://")) {
            try {
                deleted = activity.getContentResolver().delete(Uri.parse(uri), null, null) > 0;
            } catch (Throwable ignored) {
                // read-only volume, or the provider refuses the delete
            }
        }
        if (!deleted) {
            toast(activity, "删除失败，系统拒绝写入这个位置");
            return;
        }

        // Let MediaStore forget the row as well, otherwise the next scan can
        // still find a stale entry.
        if (path != null) {
            try {
                MediaScannerConnection.scanFile(activity, new String[]{path}, null, null);
            } catch (Throwable ignored) {
                // scanner is a courtesy, not a requirement
            }
        }
        toast(activity, "已删除「" + (title.isEmpty() ? "未命名" : title) + "」");

        // The library list is rebuilt from a scan that only runs at start-up,
        // so recreate the screen to make the row disappear immediately.
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    activity.recreate();
                } catch (Throwable ignored) {
                    // if the activity is already gone the next launch rescans
                }
            }
        }, 400L);
    }

    /**
     * The absolute path of the media file.
     *
     * <p>{@code Track.path} is MediaStore's relative path on Android 10+
     * ("Music/"), so it is only trusted when it is absolute; the uri field is
     * what the scanner actually stored, and may carry a file:// prefix.</p>
     */
    private static String pathOf(Track track) {
        String path = absolute(track.getPath());
        if (path != null) {
            return path;
        }
        return absolute(track.getUri());
    }

    private static String absolute(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.startsWith("file://")) {
            text = text.substring("file://".length());
        }
        return text.startsWith("/") ? text : null;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static void toast(Activity activity, String text) {
        try {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // never let a toast break the click
        }
    }

    /** Reflection helper kept for callers compiled against older builds. */
    static String call(Object target, String method) {
        try {
            Method m = target.getClass().getMethod(method);
            Object value = m.invoke(target);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
