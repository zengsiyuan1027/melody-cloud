package cn.zengsiyuan.musicplayer.settings;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.cloud.AdminActivity;
import cn.zengsiyuan.musicplayer.cloud.Cloud;
import cn.zengsiyuan.musicplayer.cloud.CloudActivity;
import cn.zengsiyuan.musicplayer.cloud.CloudApi;
import cn.zengsiyuan.musicplayer.mv.Prefs;
import cn.zengsiyuan.musicplayer.update.Updater;
import cn.zengsiyuan.musicplayer.mv.ThemeBridge;
import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * Settings, rebuilt on the shared M3 tokens.
 *
 * <p>Grouped cards like before, but every measurement now comes from
 * {@link M3}: a 16dp gutter, 56dp rows, one type scale, one shape scale. The
 * first card is the account itself — name, quota and usage are shown natively
 * instead of being buried behind the cloud screen.</p>
 */
public class SettingsActivity extends Activity {

    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x"};
    private static final String[] SIZE_LABELS = {"小", "标准", "大"};
    private static final String[] THEME_LABELS = {"跟随系统", "浅色", "深色"};

    private M3.Palette scheme;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    private LinearLayout content;
    private LinearLayout topBar;
    private boolean cloudSigned;

    private TextView quotaText;
    private ProgressBar quotaBar;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs.init(this);
        scheme = M3.of(this);
        build();
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    private int res(String name) {
        return M3.drawableId(this, name);
    }

    // -------------------------------------------------------------------- ui

    private void build() {
        Cloud.init(this);
        cloudSigned = Cloud.signedIn();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(scheme.surface);

        topBar = M3.topBar(this, scheme, "设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S6));
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        accountCard();

        // ---- 云端
        section("云端");
        LinearLayout cloud = card();
        row(cloud, "云端曲库", Cloud.signedIn()
                        ? "已登录 · " + Cloud.username()
                        : "登录后音乐存在自己的服务器，换设备也能听",
                Cloud.signedIn() ? "已登录" : "未登录", new Runnable() {
                    @Override
                    public void run() {
                        openCloud();
                    }
                });
        toggleRow(cloud, "打开应用后自动备份", "只备份 Music / Movies 文件夹，不碰相册与录音",
                Prefs.autoBackup(), new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Prefs.setAutoBackup(isChecked);
                        rebuild();
                    }
                });
        if (Prefs.autoBackup()) {
            toggleRow(cloud, "仅在 Wi-Fi 下上传", "避免用移动流量上传大文件",
                    Prefs.wifiOnly(), new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            Prefs.setWifiOnly(isChecked);
                        }
                    });
        }
        if (Cloud.signedIn()) {
            row(cloud, "兑换码", "输入卡密，把存储容量提升到卡密额度", null,
                    new Runnable() {
                        @Override
                        public void run() {
                            showRedeem();
                        }
                    });
        }
        if (Cloud.signedIn() && admin) {
            row(cloud, "账号与配额", "管理全部账号的容量、密码与状态",
                    null, new Runnable() {
                        @Override
                        public void run() {
                            startActivity(new Intent(SettingsActivity.this,
                                    AdminActivity.class));
                            overridePendingTransition(0, 0);
                        }
                    });
        }

        // ---- 播放
        section("播放");
        LinearLayout play = card();
        row(play, "默认播放速度", "打开 MV 时的起始倍速", trim(Prefs.speed()) + "x",
                new Runnable() {
                    @Override
                    public void run() {
                        pickSpeed("默认播放速度", Prefs.speed(), new SpeedPick() {
                            @Override
                            public void onPick(float speed) {
                                Prefs.setSpeed(speed);
                                rebuild();
                            }
                        });
                    }
                });
        row(play, "长按倍速", "按住画面临时加速，松手恢复", trim(Prefs.boost()) + "x",
                new Runnable() {
                    @Override
                    public void run() {
                        pickSpeed("长按倍速", Prefs.boost(), new SpeedPick() {
                            @Override
                            public void onPick(float speed) {
                                Prefs.setBoost(speed);
                                rebuild();
                            }
                        });
                    }
                });
        toggleRow(play, "画面铺满屏幕", "按原始比例留边，或裁边铺满", Prefs.fillScreen(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Prefs.setFillScreen(isChecked);
                    }
                });

        // ---- 字幕
        section("字幕");
        LinearLayout subs = card();
        toggleRow(subs, "默认显示字幕", "支持 SRT、ASS、VTT 与 B 站字幕", Prefs.subtitle(),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Prefs.setSubtitle(isChecked);
                    }
                });
        row(subs, "字幕大小", "白字黑底，按喜好调整", SIZE_LABELS[Prefs.subtitleSize()],
                new Runnable() {
                    @Override
                    public void run() {
                        showSheet("字幕大小", SIZE_LABELS, Prefs.subtitleSize(),
                                new SheetPick() {
                                    @Override
                                    public void onPick(int index) {
                                        Prefs.setSubtitleSize(index);
                                        rebuild();
                                    }
                                });
                    }
                });

        // ---- 外观
        section("外观");
        LinearLayout look = card();
        row(look, "主题", "主界面、MV 播放器与本页一起切换", THEME_LABELS[themeIndex()],
                new Runnable() {
                    @Override
                    public void run() {
                        showSheet("主题", THEME_LABELS, themeIndex(),
                                new SheetPick() {
                                    @Override
                                    public void onPick(int index) {
                                        applyTheme(index);
                                    }
                                });
                    }
                });

        // ---- 媒体库
        section("媒体库");
        LinearLayout library = card();
        row(library, "重新扫描", "刷新 Music 与 Movies 目录", null, new Runnable() {
            @Override
            public void run() {
                rescan();
            }
        });
        row(library, "所有文件访问权限", "扫描本地音视频需要此权限", null, new Runnable() {
            @Override
            public void run() {
                openAllFilesAccess();
            }
        });

        // ---- 关于
        section("关于");
        LinearLayout about = card();
        row(about, "版本", null, version(), null);
        row(about, "检查更新", "从服务器获取新版本", null, new Runnable() {
            @Override
            public void run() {
                Updater.checkNow(SettingsActivity.this);
            }
        });

        page.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                topBar.setPadding(dp(4), dp(4) + top, dp(4), dp(4));
                topBar.setMinimumHeight(dp(56) + top);
                content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S6) + bottom);
                return insets;
            }
        });
        setContentView(page);
        M3.systemBars(this, scheme);
        page.requestApplyInsets();

        if (Cloud.signedIn()) {
            loadAccount();
        }
    }

    private boolean admin;

    /** Reads the account once so the header card can show real usage. */
    private void loadAccount() {
        final String base = Cloud.server();
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject user = null;
                try {
                    user = CloudApi.me(base, token).optJSONObject("user");
                } catch (CloudApi.ApiException e) {
                    if (e.status == 401) {
                        // Kicked from the admin console or the password changed:
                        // drop the dead token instead of showing a signed-in shell.
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                Cloud.signOut();
                                rebuild();
                                toast("登录已失效，请重新登录");
                            }
                        });
                        return;
                    }
                } catch (Exception ignored) {
                }
                final JSONObject data = user;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (data == null) {
                            return;
                        }
                        long used = data.optLong("used_bytes");
                        long total = Math.max(1, data.optLong("quota_bytes"));
                        long expires = data.optLong("quota_expires_at");
                        boolean active = data.optBoolean("cloud_active", true);
                        if (quotaText != null) {
                            String line = size(used) + " / " + size(total);
                            if (data.optBoolean("over_quota")) {
                                long left = data.optLong("purge_days_left");
                                line += left > 0
                                        ? " · 超出免费额度 · " + left + " 天后清理"
                                        : " · 超出免费额度";
                                quotaText.setTextColor(scheme.error);
                            } else if (!active) {
                                line += " · 免费额度";
                                quotaText.setTextColor(scheme.error);
                            } else if (expires > 0) {
                                line += " · 剩 " + data.optLong("cloud_days_left") + " 天";
                                quotaText.setTextColor(scheme.muted());
                            } else {
                                quotaText.setTextColor(scheme.muted());
                            }
                            quotaText.setText(line);
                        }
                        if (quotaBar != null) {
                            quotaBar.setProgress((int) Math.min(1000, used * 1000 / total));
                        }
                        boolean isAdmin = data.optBoolean("is_admin");
                        if (isAdmin != admin) {
                            admin = isAdmin;
                            rebuild();
                        }
                    }
                });
            }
        });
    }

    private void openCloud() {
        try {
            startActivity(new Intent(SettingsActivity.this, CloudActivity.class));
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("打不开云端页面：" + t.getClass().getSimpleName());
        }
    }

    private void rebuild() {
        build();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Cloud.signedIn() != cloudSigned) {
            rebuild();
        }
        // Returning from the "install unknown apps" screen lands here.
        Updater.onForeground(this);
    }

    // ------------------------------------------------------------- components

    /** Account header: avatar, name, quota bar. Tapping it opens the cloud screen. */
    private void accountCard() {
        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S4), dp(M3.S4), dp(M3.S4), dp(M3.S4));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(M3.S4);
        content.addView(card, params);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(row);

        boolean signed = Cloud.signedIn();
        String name = signed ? Cloud.username() : "未登录";

        TextView avatar = M3.text(this, scheme,
                signed ? name.substring(0, 1).toUpperCase(java.util.Locale.ROOT) : "?",
                M3.T_TITLE_L, signed ? scheme.onPrimaryContainer : scheme.onSurfaceVariant);
        avatar.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(M3.fill(this,
                signed ? scheme.primaryContainer : scheme.surfaceContainerHighest, M3.R_FULL));
        row.addView(avatar, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(M3.S4);
        row.addView(texts, textParams);

        TextView title = M3.text(this, scheme, name, M3.T_TITLE_L, scheme.onSurface);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        texts.addView(title);

        TextView sub = M3.text(this, scheme,
                signed ? "正在读取用量…" : "登录后开启云端备份与多设备同步",
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(2);
        texts.addView(sub, subParams);

        if (signed) {
            quotaText = sub;
            quotaBar = M3.progress(this, scheme);
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
            barParams.topMargin = dp(M3.S2);
            texts.addView(quotaBar, barParams);
        } else {
            quotaText = null;
            quotaBar = null;
        }

        ImageView arrow = new ImageView(this);
        arrow.setImageResource(res("mv_ic_chevron"));
        arrow.setColorFilter(scheme.muted());
        row.addView(arrow, new LinearLayout.LayoutParams(dp(20), dp(20)));

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCloud();
            }
        });
        card.setBackground(M3.ripple(this, scheme.surfaceContainerLow, scheme.onSurface, M3.R_MD));
    }

    /** Reads the mode the Compose shell persists. */
    private int themeIndex() {
        String value = getSharedPreferences("melody_settings", MODE_PRIVATE)
                .getString("theme_mode", "SYSTEM");
        if ("LIGHT".equals(value)) {
            return 1;
        }
        if ("DARK".equals(value)) {
            return 2;
        }
        return 0;
    }

    /**
     * Writes the choice to both preference files: the original Compose theme
     * reads melody_settings, while the injected screens read Prefs. The dirty
     * flag asks the main screen to rebuild itself on the way back.
     */
    private void applyTheme(int index) {
        Prefs.setDarkMode(index);
        String name = index == 1 ? "LIGHT" : index == 2 ? "DARK" : "SYSTEM";
        android.content.SharedPreferences sp =
                getSharedPreferences("melody_settings", MODE_PRIVATE);
        sp.edit().putString("theme_mode", name)
                .putInt("theme_rev", sp.getInt("theme_rev", 0) + 1)
                .apply();
        Prefs.markThemeDirty();
        ThemeBridge.markPending();
        scheme = M3.of(this);
        rebuild();
        toast("主题已切换，返回主界面后生效");
    }

    private void section(String title) {
        TextView label = M3.sectionHeader(this, scheme, title);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(M3.S1);
        params.topMargin = dp(M3.S5);
        params.bottomMargin = dp(M3.S2);
        content.addView(label, params);
    }

    private LinearLayout card() {
        LinearLayout card = M3.card(this, scheme);
        card.setClipToOutline(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(M3.S1);
        content.addView(card, params);
        return card;
    }

    private void divider(LinearLayout parent) {
        if (parent.getChildCount() == 0) {
            return;
        }
        View line = M3.divider(this, scheme);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        params.leftMargin = dp(M3.S4);
        params.rightMargin = dp(M3.S4);
        parent.addView(line, params);
    }

    private LinearLayout rowShell(LinearLayout parent) {
        divider(parent);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S4), dp(M3.S3));
        row.setBackground(M3.rippleTransparent(this, scheme.onSurface, 0f));
        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private LinearLayout textsColumn(LinearLayout row, String title, String subtitle) {
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = M3.text(this, scheme, title, M3.T_TITLE_M, scheme.onSurface);
        texts.addView(name);

        if (subtitle != null) {
            TextView sub = M3.text(this, scheme, subtitle, M3.T_LABEL_M, scheme.muted());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(2);
            texts.addView(sub, params);
        }
        return texts;
    }

    private void row(LinearLayout parent, String title, String subtitle, String value,
                     final Runnable onClick) {
        LinearLayout row = rowShell(parent);
        textsColumn(row, title, subtitle);

        if (value != null) {
            TextView badge = M3.text(this, scheme, value, M3.T_BODY_M, scheme.muted());
            badge.setSingleLine(true);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.leftMargin = dp(M3.S3);
            row.addView(badge, params);
        }

        if (onClick != null) {
            ImageView chevron = new ImageView(this);
            chevron.setImageResource(res("mv_ic_chevron"));
            chevron.setColorFilter(scheme.muted());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(20), dp(20));
            params.leftMargin = dp(M3.S1);
            row.addView(chevron, params);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onClick.run();
                }
            });
        } else {
            row.setClickable(false);
        }
    }

    private void toggleRow(LinearLayout parent, String title, String subtitle, boolean checked,
                           CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = rowShell(parent);
        textsColumn(row, title, subtitle);

        final Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setShowText(false);
        // M3 switch: track primary / thumb onPrimary when checked, neutral otherwise.
        toggle.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{scheme.onPrimary, scheme.outline}));
        toggle.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{scheme.primary, scheme.surfaceContainerHighest}));
        toggle.setOnCheckedChangeListener(listener);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle.toggle();
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(M3.S3);
        row.addView(toggle, params);
    }

    // ---------------------------------------------------------------- dialogs

    private interface SpeedPick {
        void onPick(float speed);
    }

    private interface SheetPick {
        void onPick(int index);
    }

    private Dialog newSheet() {
        Dialog dialog = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.6f);
            window.setGravity(Gravity.BOTTOM);
        }
        return dialog;
    }

    private void showSheet(String title, String[] items, int checked, final SheetPick pick) {
        final Dialog dialog = newSheet();
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(M3.S2), 0, dp(M3.S2), dp(M3.S2));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setColor(scheme.surfaceContainerLow);
        bgDrawable.setCornerRadii(new float[]{dp(M3.R_XL), dp(M3.R_XL), dp(M3.R_XL),
                dp(M3.R_XL), 0, 0, 0, 0});
        card.setBackground(bgDrawable);
        card.setClipToOutline(true);
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View handle = new View(this);
        handle.setBackground(M3.pill(this, scheme.outlineVariant));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(32), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.topMargin = dp(M3.S3);
        card.addView(handle, handleParams);

        TextView heading = M3.text(this, scheme, title, M3.T_LABEL_M, scheme.muted());
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(M3.S5), dp(M3.S3), dp(M3.S5), dp(M3.S1));
        card.addView(heading);

        for (int i = 0; i < items.length; i++) {
            final int index = i;
            TextView row = M3.text(this, scheme, items[i], M3.T_TITLE_M,
                    i == checked ? scheme.primary : scheme.onSurface);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(M3.S5), 0, dp(M3.S5), 0);
            row.setBackground(M3.rippleTransparent(this, scheme.onSurface, 0f));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    pick.onPick(index);
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        }

        View line = M3.divider(this, scheme);
        card.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        TextView cancel = M3.text(this, scheme, "取消", M3.T_TITLE_M, scheme.muted());
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(M3.rippleTransparent(this, scheme.onSurface, 0f));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        card.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void pickSpeed(String title, float current, final SpeedPick pick) {
        int checked = 2;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - current) < 0.001f) {
                checked = i;
                break;
            }
        }
        showSheet(title, SPEED_LABELS, checked, new SheetPick() {
            @Override
            public void onPick(int index) {
                pick.onPick(SPEEDS[index]);
            }
        });
    }

    private void showRedeem() {
        final EditText input = new EditText(this);
        input.setHint("XXXX-XXXX-XXXX-XXXX");
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        int pad = dp(20);
        input.setPadding(pad, pad, pad, pad);

        // Three actions: store front on the left, cancel, redeem. The store is
        // only offered on the built-in service — a self-hosted deployment has
        // no shop to send people to.
        final boolean shop = Cloud.hasCardShop();
        AlertDialog.Builder builder = new AlertDialog.Builder(this,
                android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("兑换存储空间")
                .setMessage("卡密由管理员发放，一张只能使用一次")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("兑换", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String code = input.getText().toString().trim();
                        if (!code.isEmpty()) {
                            redeem(code);
                        }
                    }
                });
        if (shop) {
            builder.setNeutralButton("购买卡密", null);
        }
        final AlertDialog dialog = builder.create();
        dialog.show();
        if (shop) {
            android.widget.Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (neutral != null) {
                // Re-bound after show(): the default handler dismisses the
                // dialog, which would throw away a half-typed code.
                neutral.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openCardShop();
                    }
                });
            }
        }
    }

    private void openCardShop() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse(Cloud.CARD_SHOP)));
        } catch (Exception e) {
            toast("没有可用的浏览器");
        }
    }

    private void redeem(final String code) {
        final String base = Cloud.server();
        String token = Cloud.token();
        if (base.isEmpty() || token == null) {
            toast("请先登录云端账号");
            return;
        }
        final String session = token;
        toast("正在兑换…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String message;
                long quota = -1;
                try {
                    JSONObject res = CloudApi.redeemCard(base, session, code);
                    quota = res.optLong("quota_bytes");
                    long cardBytes = res.optLong("card_bytes");
                    long daysLeft = res.optLong("days_left");
                    String tail = daysLeft > 0 ? "，有效期剩 " + daysLeft + " 天" : "";
                    if ("add".equals(res.optString("mode"))) {
                        message = "兑换成功，已叠加 " + size(cardBytes)
                                + "，当前容量 " + size(quota) + tail;
                    } else {
                        message = "兑换成功，当前容量 " + size(quota) + tail;
                    }
                } catch (Exception e) {
                    message = e.getMessage() == null ? "兑换失败" : e.getMessage();
                }
                final String text = message;
                final long bytes = quota;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast(text);
                        if (bytes > 0) {
                            rebuild();
                        }
                    }
                });
            }
        }).start();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "未知";
        }
    }

    private static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        if (value >= 100) {
            return String.format(java.util.Locale.US, "%.0f %s", value, units[unit]);
        }
        if (value >= 10) {
            return String.format(java.util.Locale.US, "%.1f %s", value, units[unit]);
        }
        return String.format(java.util.Locale.US, "%.2f %s", value, units[unit]);
    }

    // ---------------------------------------------------------------- actions

    private void openAllFilesAccess() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable ignored) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Throwable second) {
                toast("无法打开权限页面");
            }
        }
    }

    /** Asks the system media scanner to walk Music and Movies again. */
    private void rescan() {
        toast("正在重新扫描…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<String> files = new ArrayList<>();
                File root = Environment.getExternalStorageDirectory();
                for (String dir : new String[]{"Music", "Movies"}) {
                    collect(new File(root, dir), files, 0);
                }
                if (!files.isEmpty()) {
                    android.media.MediaScannerConnection.scanFile(
                            SettingsActivity.this, files.toArray(new String[0]), null, null);
                }
                final int count = files.size();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        toast("已刷新 " + count + " 个文件，回到 App 下拉刷新即可");
                    }
                });
            }
        }, "rescan").start();
    }

    private void collect(File dir, List<String> out, int depth) {
        if (dir == null || depth > 6 || out.size() > 4000) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collect(child, out, depth + 1);
            } else if (child.isFile()) {
                String name = child.getName().toLowerCase(java.util.Locale.ROOT);
                int dot = name.lastIndexOf('.');
                if (dot < 0) {
                    continue;
                }
                String ext = name.substring(dot + 1);
                if (ext.equals("mp3") || ext.equals("flac") || ext.equals("m4a") || ext.equals("wav")
                        || ext.equals("ogg") || ext.equals("aac") || ext.equals("opus")
                        || ext.equals("mp4") || ext.equals("mkv") || ext.equals("webm")
                        || ext.equals("mov") || ext.equals("avi") || ext.equals("ts")
                        || ext.equals("m4v") || ext.equals("flv") || ext.equals("3gp")) {
                    out.add(child.getAbsolutePath());
                }
            }
        }
    }

    private static String trim(float value) {
        if (Math.abs(value - Math.round(value)) < 0.001f) {
            return String.valueOf(Math.round(value));
        }
        String text = String.format(java.util.Locale.US, "%.2f", value);
        while (text.endsWith("0")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }
}
