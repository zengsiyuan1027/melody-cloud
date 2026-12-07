package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Announcement console: the admin side of the broadcast feed.
 *
 * <p>Lists every notice — live, taken down and expired — newest first, and
 * opens {@link AnnounceSheet} for both composing and editing. Publishing is
 * one tap from the bottom bar; taking a notice down, extending it or deleting
 * it happens inside the editor so the list stays a list.</p>
 */
public final class AnnounceActivity extends Activity {

    private M3.Palette scheme;
    private LinearLayout listBox;
    private TextView statLine;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<JSONObject> items = new ArrayList<JSONObject>();

    private boolean loading;
    private long reloadToken;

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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(scheme.surface);

        final LinearLayout topBar = M3.topBar(this, scheme, "公告",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        finish();
                    }
                });
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView add = M3.iconButton(this, scheme, M3.drawableId(this, "mv_ic_add"),
                "发布公告", scheme.onSurfaceVariant);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                compose();
            }
        });
        topBar.addView(add, new LinearLayout.LayoutParams(dp(M3.TOUCH), dp(M3.TOUCH)));

        statLine = M3.text(this, scheme, "正在读取…", M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams statParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statParams.leftMargin = dp(M3.S4);
        statParams.rightMargin = dp(M3.S4);
        statParams.topMargin = dp(M3.S1);
        root.addView(statLine, statParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S4));
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2));
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView create = M3.button(this, scheme, "发布公告", M3.BUTTON_FILLED);
        create.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                compose();
            }
        });
        bottomBar.addView(create, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                topBar.setPadding(dp(4), dp(4) + top, dp(4), dp(4));
                topBar.setMinimumHeight(dp(56) + top);
                bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2) + bottom);
                return insets;
            }
        });
        root.requestApplyInsets();

        setContentView(root);
    }

    // ------------------------------------------------------------------ data

    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        final long mine = ++reloadToken;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = CloudApi.adminAnnouncements(Cloud.server(),
                            Cloud.token(), "");
                    final List<JSONObject> list = new ArrayList<JSONObject>();
                    JSONArray array = res.optJSONArray("items");
                    for (int i = 0; array != null && i < array.length(); i++) {
                        JSONObject item = array.optJSONObject(i);
                        if (item != null) {
                            list.add(item);
                        }
                    }
                    final JSONObject stats = res.optJSONObject("stats");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mine != reloadToken) {
                                return;
                            }
                            loading = false;
                            items.clear();
                            items.addAll(list);
                            render(stats);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mine != reloadToken) {
                                return;
                            }
                            loading = false;
                            renderError(messageOf(e));
                        }
                    });
                }
            }
        });
    }

    private void render(JSONObject stats) {
        listBox.removeAllViews();
        if (stats != null) {
            statLine.setText("全部 " + stats.optInt("total")
                    + " · 生效 " + stats.optInt("active")
                    + " · 置顶 " + stats.optInt("pinned"));
        } else {
            statLine.setText(items.size() + " 条");
        }

        if (items.isEmpty()) {
            LinearLayout empty = M3.card(this, scheme);
            empty.setPadding(dp(M3.S5), dp(M3.S6), dp(M3.S5), dp(M3.S6));
            TextView hint = M3.text(this, scheme,
                    "还没有公告\n发布一条，所有用户下次打开云盘就能看到",
                    M3.T_BODY_M, scheme.muted());
            hint.setGravity(Gravity.CENTER);
            hint.setLineSpacing(dp(4), 1f);
            empty.addView(hint);
            listBox.addView(empty, wrap(0));
            return;
        }

        for (JSONObject item : items) {
            listBox.addView(card(item), wrap(M3.S2));
        }
    }

    private void renderError(String message) {
        listBox.removeAllViews();
        statLine.setText("读取失败");

        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S5), dp(M3.S5), dp(M3.S5), dp(M3.S5));
        card.addView(M3.text(this, scheme, message, M3.T_BODY_M, scheme.error));

        TextView retry = M3.button(this, scheme, "重试", M3.BUTTON_TEXT);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload();
            }
        });
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(M3.S2);
        card.addView(retry, retryParams);
        listBox.addView(card, wrap(0));
    }

    // ------------------------------------------------------------------ cards

    private View card(final JSONObject item) {
        LinearLayout card = M3.card(this, scheme);
        card.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S4), dp(M3.S3));
        card.setBackground(M3.ripple(this, scheme.surfaceContainerLow,
                scheme.onSurface, M3.R_MD));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top, wrap(0));

        String level = item.optString("level", "info");
        top.addView(M3.chip(this, scheme, levelLabel(level),
                levelBackground(level), levelContent(level)));

        if (item.optBoolean("pinned")) {
            TextView pin = M3.chip(this, scheme, "置顶", scheme.surfaceContainerHighest,
                    scheme.onSurfaceVariant);
            LinearLayout.LayoutParams pinParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pinParams.leftMargin = dp(M3.S1);
            top.addView(pin, pinParams);
        }

        TextView status = M3.text(this, scheme, statusLabel(item), M3.T_LABEL_S,
                statusColor(item));
        status.setGravity(Gravity.END);
        top.addView(status, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = M3.text(this, scheme, item.optString("title"), M3.T_TITLE_M,
                item.optBoolean("active") ? scheme.onSurface : scheme.muted());
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(M3.S2);
        card.addView(title, titleParams);

        String body = item.optString("body", "").replace("\n", "  ");
        TextView preview = M3.text(this, scheme, body, M3.T_BODY_M, scheme.muted());
        preview.setMaxLines(3);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        preview.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        previewParams.topMargin = dp(M3.S1);
        card.addView(preview, previewParams);

        String meta = time(item.optLong("created_at"));
        String author = item.optString("created_by", "");
        if (!author.isEmpty()) {
            meta += " · " + author;
        }
        if (item.optLong("expires_at") > 0) {
            meta += " · " + date(item.optLong("expires_at")) + " 到期";
        }
        TextView footer = M3.text(this, scheme, meta, M3.T_LABEL_S, scheme.faint());
        LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerParams.topMargin = dp(M3.S2);
        card.addView(footer, footerParams);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                edit(item);
            }
        });
        return card;
    }

    private void compose() {
        AnnounceSheet.open(this, scheme, null, new Runnable() {
            @Override
            public void run() {
                reload();
            }
        });
    }

    private void edit(JSONObject item) {
        AnnounceSheet.open(this, scheme, item, new Runnable() {
            @Override
            public void run() {
                reload();
            }
        });
    }

    // ----------------------------------------------------------------- labels

    private static String levelLabel(String level) {
        if ("important".equals(level)) {
            return "重要";
        }
        if ("warning".equals(level)) {
            return "警告";
        }
        return "通知";
    }

    private int levelBackground(String level) {
        if ("important".equals(level)) {
            return scheme.primaryContainer;
        }
        if ("warning".equals(level)) {
            return scheme.errorContainer;
        }
        return scheme.secondaryContainer;
    }

    private int levelContent(String level) {
        if ("important".equals(level)) {
            return scheme.onPrimaryContainer;
        }
        if ("warning".equals(level)) {
            return scheme.error;
        }
        return scheme.onSecondaryContainer;
    }

    private static String statusLabel(JSONObject item) {
        if (!item.optBoolean("active")) {
            return "已下线";
        }
        if (item.optBoolean("expired")) {
            return "已过期";
        }
        return "生效中";
    }

    private int statusColor(JSONObject item) {
        if (!item.optBoolean("active")) {
            return scheme.error;
        }
        if (item.optBoolean("expired")) {
            return scheme.faint();
        }
        return scheme.muted();
    }

    private static String time(long seconds) {
        if (seconds <= 0) {
            return "";
        }
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                .format(new Date(seconds * 1000L));
    }

    private static String date(long seconds) {
        if (seconds <= 0) {
            return "";
        }
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                .format(new Date(seconds * 1000L));
    }

    private LinearLayout.LayoutParams wrap(int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMarginDp);
        return params;
    }

    private static String messageOf(Throwable t) {
        String message = t == null ? null : t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "读取失败，请检查网络";
        }
        return message;
    }
}
