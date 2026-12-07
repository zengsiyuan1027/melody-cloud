package cn.zengsiyuan.musicplayer.update;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;

import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * M3 dialog for a pending update: release notes, then a live download progress
 * and a hand-off to the system installer.
 */
public final class UpdateDialog {

    private final Activity activity;
    private final JSONObject latest;
    private final boolean force;
    private final M3.Palette scheme;

    private Dialog dialog;
    private TextView primary;
    private TextView secondary;
    private ProgressBar bar;
    private LinearLayout actions;
    private TextView updateButton;
    private TextView laterButton;
    private Updater.Task task;
    private boolean downloading;
    private File downloaded;

    private UpdateDialog(Activity activity, JSONObject latest, boolean force) {
        this.activity = activity;
        this.latest = latest;
        this.force = force;
        this.scheme = M3.of(activity);
    }

    public static void show(Activity activity, JSONObject latest, boolean force) {
        if (activity == null || activity.isFinishing()
                || (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())
                || latest == null) {
            return;
        }
        try {
            new UpdateDialog(activity, latest, force).build().show();
        } catch (Throwable ignored) {
            // A dialog is never worth crashing the player for.
        }
    }

    private int dp(float value) {
        return M3.dp(activity, value);
    }

    private UpdateDialog build() {
        dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.55f);
            // Not a floating window: Theme_Translucent_NoTitleBar makes the decor
            // fill the screen, so Window.setGravity() has nothing to act on and the
            // content ends up in the top-left corner. Centering is done by the view
            // tree below instead.
        }
        dialog.setCancelable(!force);
        dialog.setCanceledOnTouchOutside(!force);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(24), dp(24), dp(24), dp(20));
        card.setBackground(M3.fill(activity, scheme.surfaceContainerHigh, M3.R_XL));

        TextView title = M3.text(activity, scheme, force ? "需要更新" : "发现新版本",
                M3.T_HEAD_S, scheme.onSurface);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(title);

        String version = latest.optString("version_name", "");
        long size = latest.optLong("size", 0);
        String meta = version;
        if (size > 0) {
            meta = meta + " · " + megabytes(size) + " MB";
        }
        TextView subtitle = M3.text(activity, scheme, meta, M3.T_BODY_M, scheme.muted());
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleParams.topMargin = dp(4);
        card.addView(subtitle, subtitleParams);

        TextView current = M3.text(activity, scheme,
                "当前版本 " + Updater.versionName(activity), M3.T_LABEL_M, scheme.faint());
        LinearLayout.LayoutParams currentParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        currentParams.topMargin = dp(2);
        card.addView(current, currentParams);

        String notes = latest.optString("notes", "").trim();
        if (!notes.isEmpty()) {
            final ScrollView scroll = new ScrollView(activity);
            scroll.setVerticalScrollBarEnabled(false);
            TextView body = M3.text(activity, scheme, notes, M3.T_BODY_M, scheme.onSurfaceVariant);
            body.setLineSpacing(dp(4), 1f);
            scroll.addView(body);
            LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            scrollParams.topMargin = dp(16);
            card.addView(scroll, scrollParams);
            // Let short changelogs size themselves; only cap long ones.
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    if (scroll.getHeight() > dp(160)) {
                        ViewGroup.LayoutParams params = scroll.getLayoutParams();
                        params.height = dp(160);
                        scroll.setLayoutParams(params);
                    }
                }
            });
        }

        bar = M3.progress(activity, scheme);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        barParams.topMargin = dp(16);
        card.addView(bar, barParams);

        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(20);
        card.addView(actions, actionParams);

        if (!force) {
            laterButton = M3.button(activity, scheme, "稍后", M3.BUTTON_TEXT);
            laterButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (downloading) {
                        cancelDownload();
                        return;
                    }
                    Updater.skip(activity, latest.optInt("version_code", 0));
                    dismiss();
                }
            });
            actions.addView(laterButton);
        }

        updateButton = M3.button(activity, scheme, force ? "立即更新" : "更新",
                M3.BUTTON_FILLED);
        updateButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (downloading) {
                    return;
                }
                if (downloaded != null) {
                    Updater.install(activity, downloaded);
                    return;
                }
                startDownload();
            }
        });
        LinearLayout.LayoutParams updateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        updateParams.leftMargin = dp(8);
        actions.addView(updateButton, updateParams);

        int width = Math.min(dp(440), (int) (activity.getResources()
                .getDisplayMetrics().widthPixels * 0.90f));
        FrameLayout shell = new FrameLayout(activity);
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.gravity = Gravity.CENTER;
        shell.addView(card, cardParams);
        // Eat taps on the card so only the surrounding scrim closes the dialog.
        card.setClickable(true);
        if (!force) {
            shell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismiss();
                }
            });
        }
        dialog.setContentView(shell, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                if (downloading) {
                    cancelDownload();
                }
            }
        });
        return this;
    }

    private void show() {
        dialog.show();
    }

    private void dismiss() {
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    // -------------------------------------------------------------- download

    private void startDownload() {
        downloading = true;
        updateButton.setEnabled(false);
        updateButton.setText("准备中…");
        if (laterButton != null) {
            laterButton.setText("取消");
        }
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        task = Updater.download(activity, latest, new Updater.Listener() {
            @Override
            public void onProgress(int percent, long done, long total) {
                bar.setProgress(percent * 10);
                updateButton.setText(percent + "%");
            }

            @Override
            public void onDone(File apk) {
                downloading = false;
                downloaded = apk;
                updateButton.setText("安装");
                updateButton.setEnabled(true);
                if (laterButton != null) {
                    laterButton.setText("关闭");
                }
                if (!Updater.install(activity, apk)) {
                    dismiss();
                }
            }

            @Override
            public void onError(String message) {
                downloading = false;
                bar.setVisibility(View.GONE);
                updateButton.setText("重试");
                updateButton.setEnabled(true);
                if (laterButton != null) {
                    laterButton.setText("稍后");
                }
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void cancelDownload() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        downloading = false;
    }

    private static String megabytes(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        return mb >= 10 ? String.valueOf(Math.round(mb)) : String.format("%.1f", mb);
    }
}
