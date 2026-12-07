package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * Native admin console: accounts, quota, storage.
 *
 * <p>This screen used to be a WebView around the server's web console, which
 * meant a second UI, a second theme and a white flash on every open. The API
 * behind it is a handful of JSON endpoints, so the same operations are rendered
 * here with the app's own design tokens. The web console is still reachable
 * from the footer for the rare operation that has no native equivalent.</p>
 */
public final class AdminActivity extends Activity {

    private M3.Palette scheme;
    private LinearLayout content;
    private LinearLayout topBar;
    private boolean loading;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        cn.zengsiyuan.musicplayer.mv.Prefs.init(this);
        Cloud.init(this);
        scheme = M3.of(this);
        build();
        reload();
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    // ------------------------------------------------------------------ shell

    private void build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(scheme.surface);

        topBar = M3.topBar(this, scheme, "账号与配额", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        final TextView refresh = M3.button(this, scheme, "刷新", M3.BUTTON_TEXT);
        refresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_TITLE_S);
        refresh.setMinHeight(dp(40));
        refresh.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S1));
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload();
            }
        });
        topBar.addView(refresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
    }

    // ------------------------------------------------------------------- data

    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        renderLoading();
        final String base = Cloud.server();
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject overview = null;
                List<JSONObject> users = new ArrayList<JSONObject>();
                String failure = null;
                boolean expired = false;
                try {
                    overview = CloudApi.adminOverview(base, token);
                    JSONObject res = CloudApi.adminUsers(base, token);
                    JSONArray array = res.optJSONArray("users");
                    if (array != null) {
                        for (int i = 0; i < array.length(); i++) {
                            users.add(array.getJSONObject(i));
                        }
                    }
                } catch (CloudApi.ApiException e) {
                    failure = e.getMessage();
                    expired = e.status == 401;
                } catch (Exception e) {
                    failure = "网络不可用，请检查连接";
                }
                final JSONObject data = overview;
                final List<JSONObject> rows = users;
                final String error = failure;
                final boolean dead = expired;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        loading = false;
                        if (dead) {
                            Cloud.signOut();
                            toast("登录已失效，请重新登录");
                            finish();
                            return;
                        }
                        if (error != null) {
                            renderError(error);
                            return;
                        }
                        render(data, rows);
                    }
                });
            }
        });
    }

    private void renderLoading() {
        content.removeAllViews();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, dp(96), 0, dp(96));

        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(scheme.primary));
        box.addView(spinner, new LinearLayout.LayoutParams(dp(36), dp(36)));

        TextView hint = M3.text(this, scheme, "正在读取账号…", M3.T_BODY_M, scheme.muted());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S4);
        box.addView(hint, params);
        content.addView(box);
    }

    private void renderError(String message) {
        content.removeAllViews();
        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S5), dp(M3.S5), dp(M3.S5), dp(M3.S5));

        TextView head = M3.text(this, scheme, "没有读到账号数据", M3.T_TITLE_M, scheme.onSurface);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(head);

        TextView sub = M3.text(this, scheme, message, M3.T_BODY_M, scheme.muted());
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(M3.S2);
        card.addView(sub, subParams);

        TextView retry = M3.button(this, scheme, "重试", M3.BUTTON_TONAL);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload();
            }
        });
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(M3.S4);
        card.addView(retry, retryParams);

        content.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ----------------------------------------------------------------- render

    private long usedBytes;
    private long quotaBytes;

    private void render(JSONObject overview, List<JSONObject> users) {
        content.removeAllViews();
        if (overview == null) {
            renderError("服务器没有返回概览数据");
            return;
        }

        usedBytes = 0;
        quotaBytes = 0;
        int disabled = 0;
        for (JSONObject user : users) {
            usedBytes += user.optLong("used_bytes");
            quotaBytes += user.optLong("quota_bytes");
            if (user.optBoolean("disabled")) {
                disabled++;
            }
        }

        content.addView(hero(overview, users.size(), disabled), matchWrap(0));

        // ---- stats
        section("服务器");
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        content.addView(grid, matchWrap(dp(M3.S2)));
        grid.addView(stat("曲目", String.valueOf(overview.optLong("tracks")), "首"),
                weighted(M3.S2));
        grid.addView(stat("会话", String.valueOf(overview.optLong("sessions")), "个在线"),
                weighted(0));

        LinearLayout grid2 = new LinearLayout(this);
        grid2.setOrientation(LinearLayout.HORIZONTAL);
        content.addView(grid2, matchWrap(dp(M3.S2)));
        grid2.addView(stat("磁盘剩余", size(overview.optLong("disk_free")), null),
                weighted(M3.S2));
        grid2.addView(stat("注册", registerMode(overview), null), weighted(0));

        // ---- cards
        section("卡密");
        LinearLayout cardEntry = M3.card(this, scheme);
        cardEntry.setPadding(dp(M3.S4), dp(M3.S4), dp(M3.S4), dp(M3.S4));
        cardEntry.setBackground(M3.ripple(this, scheme.surfaceContainerLow,
                scheme.onSurface, M3.R_MD));
        content.addView(cardEntry, matchWrap(dp(M3.S2)));

        LinearLayout entryRow = new LinearLayout(this);
        entryRow.setOrientation(LinearLayout.HORIZONTAL);
        entryRow.setGravity(Gravity.CENTER_VERTICAL);
        cardEntry.addView(entryRow);

        LinearLayout entryTexts = new LinearLayout(this);
        entryTexts.setOrientation(LinearLayout.VERTICAL);
        entryRow.addView(entryTexts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView entryTitle = M3.text(this, scheme, "卡密管理", M3.T_TITLE_M, scheme.onSurface);
        entryTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        entryTexts.addView(entryTitle);

        TextView entrySub = M3.text(this, scheme, "生成、搜索、销毁、延期与导出",
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams entrySubParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        entrySubParams.topMargin = dp(2);
        entryTexts.addView(entrySub, entrySubParams);

        TextView entryChevron = M3.text(this, scheme, "›", M3.T_TITLE_L, scheme.faint());
        entryRow.addView(entryChevron);

        cardEntry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(AdminActivity.this, CardActivity.class));
            }
        });

        // ---- announcements
        section("公告");
        LinearLayout annEntry = M3.card(this, scheme);
        annEntry.setPadding(dp(M3.S4), dp(M3.S4), dp(M3.S4), dp(M3.S4));
        annEntry.setBackground(M3.ripple(this, scheme.surfaceContainerLow,
                scheme.onSurface, M3.R_MD));
        content.addView(annEntry, matchWrap(dp(M3.S2)));

        LinearLayout annRow = new LinearLayout(this);
        annRow.setOrientation(LinearLayout.HORIZONTAL);
        annRow.setGravity(Gravity.CENTER_VERTICAL);
        annEntry.addView(annRow);

        LinearLayout annTexts = new LinearLayout(this);
        annTexts.setOrientation(LinearLayout.VERTICAL);
        annRow.addView(annTexts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView annTitle = M3.text(this, scheme, "公告管理", M3.T_TITLE_M, scheme.onSurface);
        annTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        annTexts.addView(annTitle);

        TextView annSub = M3.text(this, scheme, "发布、置顶、下线与到期",
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams annSubParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        annSubParams.topMargin = dp(2);
        annTexts.addView(annSub, annSubParams);

        TextView annChevron = M3.text(this, scheme, "›", M3.T_TITLE_L, scheme.faint());
        annRow.addView(annChevron);

        annEntry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(AdminActivity.this, AnnounceActivity.class));
            }
        });

        // ---- accounts
        section("账号 · " + users.size() + " 个");
        if (users.isEmpty()) {
            LinearLayout empty = M3.card(this, scheme);
            empty.setPadding(dp(M3.S5), dp(M3.S5), dp(M3.S5), dp(M3.S5));
            empty.addView(M3.text(this, scheme, "还没有其它账号", M3.T_BODY_M, scheme.muted()));
            content.addView(empty, matchWrap(0));
        }
        for (JSONObject user : users) {
            content.addView(userCard(user), matchWrap(dp(M3.S2)));
        }

        // ---- footer
        TextView web = M3.button(this, scheme, "在网页后台打开 · 审计日志与高级操作",
                M3.BUTTON_TEXT);
        web.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        web.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(AdminActivity.this, AdminWebActivity.class));
            }
        });
        LinearLayout.LayoutParams webParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        webParams.topMargin = dp(M3.S4);
        content.addView(web, webParams);

    }

    /** Quota summary card: total used against total granted, plus user count. */
    private View hero(JSONObject overview, int users, int disabled) {
        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S5), dp(M3.S5), dp(M3.S5), dp(M3.S5));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, matchWrap(0));

        TextView label = M3.text(this, scheme, "账号与容量", M3.T_TITLE_S, scheme.muted());
        head.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView count = M3.text(this, scheme,
                users + " / " + overview.optInt("users_max"), M3.T_TITLE_M, scheme.primary);
        count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(count);

        TextView amount = M3.text(this, scheme,
                size(usedBytes) + " / " + size(quotaBytes), M3.T_HEAD_S, scheme.onSurface);
        amount.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams amountParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        amountParams.topMargin = dp(M3.S3);
        card.addView(amount, amountParams);

        ProgressBar bar = M3.progress(this, scheme);
        int percent = quotaBytes <= 0 ? 0
                : (int) Math.min(1000, usedBytes * 1000 / quotaBytes);
        bar.setProgress(percent);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barParams.topMargin = dp(M3.S3);
        card.addView(bar, barParams);

        StringBuilder meta = new StringBuilder();
        meta.append("已用 ").append(percent / 10).append(" %");
        if (disabled > 0) {
            meta.append(" · ").append(disabled).append(" 个已停用");
        }
        meta.append(" · 默认配额 ").append(size(overview.optLong("quota_default")));
        TextView foot = M3.text(this, scheme, meta.toString(), M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams footParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footParams.topMargin = dp(M3.S2);
        card.addView(foot, footParams);
        return card;
    }

    private View stat(String label, String value, String unit) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(M3.fill(this, scheme.surfaceContainer, M3.R_MD));
        tile.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S4), dp(M3.S3));

        TextView number = M3.text(this, scheme, value, M3.T_TITLE_L, scheme.onSurface);
        number.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        number.setSingleLine(true);
        tile.addView(number);

        TextView name = M3.text(this, scheme, unit == null ? label : label + " · " + unit,
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(2);
        tile.addView(name, params);
        return tile;
    }

    private View userCard(final JSONObject user) {
        final int uid = user.optInt("id");
        String name = user.optString("username", "");
        if (name.isEmpty()) {
            name = "未命名";
        }
        boolean admin = user.optBoolean("is_admin");
        boolean off = user.optBoolean("disabled");
        long used = user.optLong("used_bytes");
        long quota = Math.max(1, user.optLong("quota_bytes"));

        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S1), dp(M3.S3));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(row, matchWrap(0));

        TextView avatar = M3.text(this, scheme,
                name.substring(0, 1).toUpperCase(java.util.Locale.ROOT), M3.T_TITLE_M,
                off ? scheme.error : scheme.onPrimaryContainer);
        avatar.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(M3.fill(this,
                off ? scheme.errorContainer : scheme.primaryContainer, M3.R_FULL));
        row.addView(avatar, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(M3.S3);
        row.addView(texts, textParams);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        texts.addView(nameRow);

        TextView title = M3.text(this, scheme, name, M3.T_TITLE_M, scheme.onSurface);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        nameRow.addView(title);

        if (admin) {
            TextView badge = M3.chip(this, scheme, "管理员", scheme.secondaryContainer,
                    scheme.onSecondaryContainer);
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeParams.leftMargin = dp(M3.S2);
            nameRow.addView(badge, badgeParams);
        }
        if (off) {
            TextView badge = M3.chip(this, scheme, "已停用", scheme.errorContainer,
                    scheme.error);
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeParams.leftMargin = dp(M3.S2);
            nameRow.addView(badge, badgeParams);
        }

        int percent = (int) Math.min(1000, used * 1000 / quota);
        String meta = user.optInt("track_count") + " 首 · " + size(used) + " / " + size(quota)
                + " · " + percent / 10 + "%";
        TextView sub = M3.text(this, scheme, meta, M3.T_LABEL_M,
                off ? scheme.error : scheme.muted());
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(2);
        texts.addView(sub, subParams);

        ProgressBar bar = M3.progress(this, scheme);
        bar.setProgress(percent);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        barParams.topMargin = dp(M3.S2);
        texts.addView(bar, barParams);

        ImageView more = moreButton();
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openActions(user);
            }
        });
        row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openActions(user);
            }
        });
        return card;
    }

    private ImageView moreButton() {
        return M3.iconButton(this, scheme, M3.drawableId(this, "mv_ic_more"), "账号操作",
                scheme.onSurfaceVariant);
    }

    // ---------------------------------------------------------------- actions

    private void openActions(final JSONObject user) {
        final int uid = user.optInt("id");
        final String name = user.optString("username", "");
        final boolean admin = user.optBoolean("is_admin");
        final boolean off = user.optBoolean("disabled");
        boolean self = name.equals(Cloud.username());

        final Dialog dialog = new Dialog(this,
                android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.5f);
            window.setGravity(Gravity.BOTTOM);
        }

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(M3.S2), 0, dp(M3.S2), dp(M3.S2));

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(scheme.surfaceContainerLow);
        bg.setCornerRadii(new float[]{dp(M3.R_XL), dp(M3.R_XL), dp(M3.R_XL),
                dp(M3.R_XL), 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setClipToOutline(true);
        outer.addView(sheet, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View handle = new View(this);
        handle.setBackground(M3.pill(this, scheme.outlineVariant));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(32), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.topMargin = dp(M3.S3);
        sheet.addView(handle, handleParams);

        TextView heading = M3.text(this, scheme, name, M3.T_TITLE_L, scheme.onSurface);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(M3.S5), dp(M3.S3), dp(M3.S5), dp(M3.S1));
        sheet.addView(heading);

        TextView sub = M3.text(this, scheme,
                "ID " + uid + (admin ? " · 管理员" : " · 普通账号") + (off ? " · 已停用" : ""),
                M3.T_LABEL_M, scheme.muted());
        sub.setPadding(dp(M3.S5), 0, dp(M3.S5), dp(M3.S2));
        sheet.addView(sub);

        sheetRow(sheet, "调整配额", false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
                promptQuota(user);
            }
        });
        sheetRow(sheet, "重置密码", false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
                promptPassword(user);
            }
        });
        if (!self) {
            sheetRow(sheet, "强制退出登录", false, new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                    confirmKick(user);
                }
            });
            sheetRow(sheet, off ? "启用账号" : "停用账号", false, new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                    confirmToggle(user, "disabled", !off,
                            off ? "启用后可以重新登录。" : "停用后该账号的登录状态会立即失效。");
                }
            });
            sheetRow(sheet, admin ? "取消管理员" : "设为管理员", false, new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                    confirmToggle(user, "is_admin", !admin,
                            admin ? "将失去管理后台的访问权限。" : "将可以管理全部账号与配额。");
                }
            });
            sheetRow(sheet, "删除账号", true, new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                    confirmDelete(user);
                }
            });
        }

        View line = M3.divider(this, scheme);
        sheet.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        sheetRow(sheet, "取消", false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
            }
        });

        dialog.setContentView(outer);
        dialog.show();
        Window shown = dialog.getWindow();
        if (shown != null) {
            shown.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void sheetRow(LinearLayout sheet, String label, boolean danger, final Runnable click) {
        TextView row = M3.text(this, scheme, label, M3.T_TITLE_M,
                danger ? scheme.error : scheme.onSurface);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(M3.S5), 0, dp(M3.S5), 0);
        row.setBackground(M3.rippleTransparent(this, danger ? scheme.error : scheme.onSurface, 0f));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                click.run();
            }
        });
        sheet.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
    }

    private void promptQuota(final JSONObject user) {
        long quota = user.optLong("quota_bytes");
        final EditText input = M3.textField(this, scheme, "配额（MB）",
                String.valueOf(quota / (1024 * 1024)), InputType.TYPE_CLASS_NUMBER);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(M3.S5), dp(M3.S2), dp(M3.S5), 0);
        box.addView(input);

        TextView hint = M3.text(this, scheme,
                "范围 100 MB – 128 GB，当前 " + size(quota), M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S2);
        box.addView(hint, params);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("调整配额 · " + user.optString("username"))
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        int mb;
                        try {
                            mb = Integer.parseInt(input.getText().toString().trim());
                        } catch (Exception e) {
                            toast("请填入整数 MB");
                            return;
                        }
                        JSONObject body = new JSONObject();
                        try {
                            body.put("quota_mb", mb);
                        } catch (Exception ignored) {
                        }
                        patch(user.optInt("id"), body, "配额已更新");
                    }
                })
                .show();
    }

    private void promptPassword(final JSONObject user) {
        final EditText input = M3.textField(this, scheme, "新密码（至少 8 位）", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(M3.S5), dp(M3.S2), dp(M3.S5), 0);
        box.addView(input);

        TextView hint = M3.text(this, scheme, "保存后该账号的登录状态会全部失效",
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S2);
        box.addView(hint, params);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("重置密码 · " + user.optString("username"))
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("重置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String value = input.getText().toString();
                        if (value.length() < 8) {
                            toast("密码至少 8 位");
                            return;
                        }
                        JSONObject body = new JSONObject();
                        try {
                            body.put("password", value);
                        } catch (Exception ignored) {
                        }
                        patch(user.optInt("id"), body, "密码已重置");
                    }
                })
                .show();
    }

    private void confirmToggle(final JSONObject user, final String field, final boolean value,
                               String message) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(user.optString("username"))
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        JSONObject body = new JSONObject();
                        try {
                            body.put(field, value);
                        } catch (Exception ignored) {
                        }
                        patch(user.optInt("id"), body, "已更新");
                    }
                })
                .show();
    }

    /** Ends every session of the account but leaves the account itself intact. */
    private void confirmKick(final JSONObject user) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("让 " + user.optString("username") + " 退出登录？")
                .setMessage("该账号在所有设备上的登录都会立即失效，需要重新输入密码。"
                        + "账号、配额和云端文件都不受影响。")
                .setNegativeButton("取消", null)
                .setPositiveButton("退出登录", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final int id = user.optInt("id");
                        final String base = Cloud.server();
                        final String token = Cloud.token();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                String error = null;
                                int kicked = 0;
                                try {
                                    JSONObject res = CloudApi.adminLogout(base, token, id);
                                    kicked = res.optInt("kicked");
                                } catch (Exception e) {
                                    error = messageOf(e);
                                }
                                final String failure = error;
                                final int count = kicked;
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (failure != null) {
                                            toast(failure);
                                            return;
                                        }
                                        toast(count > 0
                                                ? "已退出 " + count + " 个登录"
                                                : "该账号当前没有登录");
                                        reload();
                                    }
                                });
                            }
                        });
                    }
                })
                .show();
    }

    private void confirmDelete(final JSONObject user) {
        int uid = user.optInt("id");
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("删除 " + user.optString("username") + "？")
                .setMessage("账号和它在服务器上的 " + user.optInt("track_count")
                        + " 首音乐都会被删除，无法恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final int id = user.optInt("id");
                        final String base = Cloud.server();
                        final String token = Cloud.token();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                String error = null;
                                try {
                                    CloudApi.adminDelete(base, token, id);
                                } catch (Exception e) {
                                    error = messageOf(e);
                                }
                                final String failure = error;
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (failure != null) {
                                            toast(failure);
                                        } else {
                                            toast("账号已删除");
                                            reload();
                                        }
                                    }
                                });
                            }
                        });
                    }
                })
                .show();
    }

    private void patch(final int uid, final JSONObject body, final String okMessage) {
        final String base = Cloud.server();
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                String error = null;
                try {
                    CloudApi.adminUpdate(base, token, uid, body);
                } catch (Exception e) {
                    error = messageOf(e);
                }
                final String failure = error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (failure != null) {
                            toast(failure);
                            return;
                        }
                        toast(okMessage);
                        reload();
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ utils

    private void section(String title) {
        TextView label = M3.sectionHeader(this, scheme, title);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(M3.S1);
        params.topMargin = dp(M3.S5);
        params.bottomMargin = dp(M3.S2);
        content.addView(label, params);
    }

    private LinearLayout.LayoutParams matchWrap(int bottomMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = bottomMargin;
        return params;
    }

    private LinearLayout.LayoutParams weighted(int rightMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.rightMargin = dp(rightMargin);
        return params;
    }

    private String registerMode(JSONObject overview) {
        String mode = overview.optString("register_mode", "open");
        if ("open".equals(mode)) {
            return "开放";
        }
        if ("invite".equals(mode)) {
            return "邀请码";
        }
        return "关闭";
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

    private static String messageOf(Exception e) {
        if (e instanceof CloudApi.ApiException) {
            return e.getMessage();
        }
        return "网络不可用，请检查连接";
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }
}
