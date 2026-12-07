package cn.zengsiyuan.musicplayer.mv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import cn.zengsiyuan.musicplayer.ui.M3;

import java.util.ArrayList;
import java.util.List;

/**
 * Collection (合集) dialogs that do not depend on Compose.
 *
 * <p>The original screens call {@code MiuixPopupUtils.OverlayDialog}, which only
 * renders when a {@code MiuixPopupHost} is present in the Compose tree. This APK
 * has no such host, so "新建合集" / "重命名合集" / "添加到合集" opened nothing at
 * all. These methods replace only the click handlers and talk to the very same
 * {@code LibraryStore}, so the Compose lists refresh as usual.</p>
 */
public final class PlaylistUi {

    /**
     * Strong reference on purpose. A WeakReference was collected between the
     * moment the row menu opened and the moment the item was tapped on some
     * ROMs, and every dialog then returned silently — the menu item looked
     * like it did nothing at all. The host is the single MainActivity instance,
     * so holding it for the life of the process costs nothing.
     */
    private static Activity host;
    private static android.content.Context appContext;

    private PlaylistUi() {
    }

    public static void attach(Activity activity) {
        if (activity != null) {
            host = activity;
            appContext = activity.getApplicationContext();
        }
    }

    private static Activity activity() {
        Activity a = host;
        if (a == null || a.isFinishing()) {
            return null;
        }
        if (android.os.Build.VERSION.SDK_INT >= 17 && a.isDestroyed()) {
            return null;
        }
        return a;
    }

    private static void toast(String text) {
        Activity a = activity();
        android.content.Context ctx = a != null ? a : appContext;
        if (ctx != null) {
            Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show();
        }
    }

    private interface OnText {
        void onText(String text);
    }

    // ------------------------------------------------------------------ create

    public static void createPlaylist() {
        prompt("新建合集", "", "合集名称", "创建", new OnText() {
            @Override
            public void onText(String text) {
                Bridge.PlaylistInfo created = Bridge.createPlaylist(text);
                toast(created == null ? "创建失败" : "已创建合集");
            }
        });
    }

    public static void renamePlaylist(final String id, String currentName) {
        prompt("重命名合集", currentName, "合集名称", "保存", new OnText() {
            @Override
            public void onText(String text) {
                boolean ok = Bridge.renamePlaylist(id, text);
                toast(ok ? "已重命名" : "重命名失败");
            }
        });
    }

    // ------------------------------------------------------------ add to list

    public static void addToPlaylist(final long trackId) {
        final Activity a = activity();
        if (a == null) {
            toast("请回到主界面后再试");
            return;
        }
        final List<Bridge.PlaylistInfo> lists;
        try {
            lists = Bridge.playlists();
        } catch (Throwable t) {
            toast("读取合集失败");
            return;
        }
        // No collection yet: asking "which one?" would be a dead end, so go
        // straight to the name prompt instead of showing a dialog with a
        // single "new collection" row.
        if (lists.isEmpty()) {
            createAndAdd(trackId);
            return;
        }
        final List<String> names = new ArrayList<>();
        for (Bridge.PlaylistInfo info : lists) {
            names.add(info.name + (info.trackIds.contains(trackId) ? "（已添加）" : ""));
        }
        names.add("＋ 新建合集");
        final AlertDialog dialog = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("添加到合集")
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == lists.size()) {
                            createAndAdd(trackId);
                            return;
                        }
                        Bridge.PlaylistInfo target = lists.get(which);
                        if (target.trackIds.contains(trackId)) {
                            toast("这首歌已在「" + target.name + "」中");
                            return;
                        }
                        boolean ok = Bridge.addToPlaylist(target.id, trackId);
                        toast(ok ? "已添加到「" + target.name + "」" : "添加失败");
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        show(dialog);
    }

    private static void show(AlertDialog dialog) {
        try {
            dialog.show();
        } catch (Throwable t) {
            toast("弹窗打不开：" + t.getClass().getSimpleName());
        }
    }

    private static void createAndAdd(final long trackId) {
        prompt("新建合集", "", "合集名称", "创建并添加", new OnText() {
            @Override
            public void onText(String text) {
                Bridge.PlaylistInfo created = Bridge.createPlaylist(text);
                if (created == null) {
                    toast("创建失败");
                    return;
                }
                boolean ok = Bridge.addToPlaylist(created.id, trackId);
                toast(ok ? "已创建并添加" : "合集已创建，添加失败");
            }
        });
    }

    // ------------------------------------------------------------------ dialog

    private static void prompt(String title, String initial, String hint, String positive,
            final OnText callback) {
        final Activity a = activity();
        if (a == null) {
            return;
        }
        M3.Palette scheme = M3.of(a);
        int textColor = scheme.onSurface;
        int hintColor = M3.withAlpha(scheme.onSurfaceVariant, 0.75f);
        int pad = dp(a, 20);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(a, 8), pad, 0);

        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(initial);
        input.setHint(hint);
        input.setTextColor(textColor);
        input.setHintTextColor(hintColor);
        input.setSelection(input.getText().length());
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton(positive, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        callback.onText(input.getText().toString().trim());
                    }
                })
                .create();
        show(dialog);
    }

    private static int dp(Activity a, int value) {
        return Math.round(value * a.getResources().getDisplayMetrics().density);
    }
}
