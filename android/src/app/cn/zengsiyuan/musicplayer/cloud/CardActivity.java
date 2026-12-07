package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.CalendarSheet;
import cn.zengsiyuan.musicplayer.ui.Controls;
import cn.zengsiyuan.musicplayer.ui.Dropdown;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Card key console.
 *
 * <p>Replaces the old "print a wall of text into an AlertDialog" screen with a
 * real list: counters that double as filters, a search box, batch scoping,
 * paging, multi-select and per-card lifecycle actions. Generation and detail
 * live in their own sheets so the list never loses scroll position.</p>
 *
 * <p>No framework pickers are used. Status is a chip row, the batch is a
 * {@link Dropdown}, dates come from {@link CalendarSheet}, and every
 * confirmation is a {@link Sheet}.</p>
 */
public final class CardActivity extends Activity {

    private static final String PROVIDER = "cn.zengsiyuan.musicplayer.update";

    private static final String[] STATUS_KEYS = {"all", "unused", "used", "revoked"};
    private static final String[] STATUS_LABELS = {"全部", "未使用", "已使用", "已销毁"};

    private M3.Palette scheme;
    private LinearLayout content;
    private LinearLayout listBox;
    private LinearLayout statRow;
    private LinearLayout bottomBar;
    private LinearLayout batchBar;
    private TextView pageLabel;
    private TextView prev;
    private TextView next;
    private TextView batchButton;
    private TextView selectionLabel;
    private EditText search;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final List<Card> items = new ArrayList<Card>();
    private final Set<String> selected = new HashSet<String>();
    private final List<String> batches = new ArrayList<String>();

    private String status = "all";
    private String batch = "";
    private String query = "";
    private int page = 1;
    private int pages = 1;
    private int total = 0;
    private boolean loading;
    private boolean selecting;
    private long reloadToken;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        cn.zengsiyuan.musicplayer.mv.Prefs.init(this);
        Cloud.init(this);
        scheme = M3.of(this);
        build();
        reload(1);
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    // ------------------------------------------------------------------ shell

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(scheme.surface);

        final LinearLayout topBar = M3.topBar(this, scheme, "卡密管理", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selecting) {
                    exitSelection();
                } else {
                    finish();
                }
            }
        });
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.ImageView more = M3.iconButton(this, scheme,
                M3.drawableId(this, "mv_ic_more"), "更多", scheme.onSurfaceVariant);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openMenu();
            }
        });
        topBar.addView(more, new LinearLayout.LayoutParams(dp(M3.TOUCH), dp(M3.TOUCH)));

        // ---- stat + filter chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setFillViewport(false);
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.leftMargin = dp(M3.S4);
        chipParams.rightMargin = dp(M3.S4);
        root.addView(chipScroll, chipParams);
        statRow = new LinearLayout(this);
        statRow.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(statRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- search + batch
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchParams.leftMargin = dp(M3.S4);
        searchParams.rightMargin = dp(M3.S4);
        searchParams.topMargin = dp(M3.S2);
        root.addView(searchRow, searchParams);

        search = M3.textField(this, scheme, "搜索卡密、备注、使用者", "",
                android.text.InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        searchRow.addView(search, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        batchButton = M3.button(this, scheme, "批次", M3.BUTTON_TEXT);
        batchButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        batchButton.setMinHeight(dp(44));
        batchButton.setPadding(dp(M3.S3), dp(M3.S1), dp(M3.S3), dp(M3.S1));
        batchButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBatchPicker();
            }
        });
        LinearLayout.LayoutParams batchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batchParams.leftMargin = dp(M3.S1);
        searchRow.addView(batchButton, batchParams);

        search.addTextChangedListener(new TextWatcher() {
            private Runnable pending;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (pending != null) {
                    ui.removeCallbacks(pending);
                }
                pending = new Runnable() {
                    @Override
                    public void run() {
                        query = search.getText().toString().trim();
                        reload(1);
                    }
                };
                ui.postDelayed(pending, 320);
            }
        });

        // ---- list
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S4));
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout pager = new LinearLayout(this);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pagerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pagerParams.topMargin = dp(M3.S3);
        content.addView(pager, pagerParams);

        prev = M3.button(this, scheme, "上一页", M3.BUTTON_TEXT);
        prev.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (page > 1 && !loading) {
                    reload(page - 1);
                }
            }
        });
        pager.addView(prev, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pageLabel = M3.text(this, scheme, "", M3.T_LABEL_M, scheme.muted());
        pageLabel.setGravity(Gravity.CENTER);
        pager.addView(pageLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        next = M3.button(this, scheme, "下一页", M3.BUTTON_TEXT);
        next.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (page < pages && !loading) {
                    reload(page + 1);
                }
            }
        });
        pager.addView(next, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- bottom: generate button, swapped for the batch bar
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2));
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView create = M3.button(this, scheme, "生成卡密", M3.BUTTON_FILLED);
        create.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCreate();
            }
        });
        bottomBar.addView(create, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        // Selection bar. Built once and only toggled: rebuilding it on every
        // tap used to re-parent selectionLabel and blow up with
        // "child already has a parent".
        batchBar = new LinearLayout(this);
        batchBar.setOrientation(LinearLayout.VERTICAL);
        batchBar.setBackgroundColor(scheme.surfaceContainerLow);
        batchBar.setVisibility(View.GONE);
        root.addView(batchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout selectHead = new LinearLayout(this);
        selectHead.setOrientation(LinearLayout.HORIZONTAL);
        selectHead.setGravity(Gravity.CENTER_VERTICAL);
        batchBar.addView(selectHead, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        selectionLabel = M3.text(this, scheme, "", M3.T_TITLE_S, scheme.onSurface);
        selectHead.addView(selectionLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView done = M3.button(this, scheme, "完成", M3.BUTTON_TEXT);
        done.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitSelection();
            }
        });
        selectHead.addView(done);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionRowParams.bottomMargin = dp(M3.S1);
        batchBar.addView(actionRow, actionRowParams);

        actionRow.addView(actionCell("复制", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copySelected(false);
            }
        }), cellParams());
        actionRow.addView(actionCell("延期", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                extendSelected();
            }
        }), cellParams());
        actionRow.addView(actionCell("销毁", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                destroySelected();
            }
        }), cellParams());

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                topBar.setPadding(dp(4), dp(4) + top, dp(4), dp(4));
                topBar.setMinimumHeight(dp(56) + top);
                bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2) + bottom);
                batchBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2) + bottom);
                content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S4));
                return insets;
            }
        });

        setContentView(root);
        M3.systemBars(this, scheme);
        root.requestApplyInsets();
    }

    // ------------------------------------------------------------------ data

    private void reload(final int target) {
        if (loading) {
            return;
        }
        loading = true;
        final long token = ++reloadToken;
        renderLoading();
        final String base = Cloud.server();
        final String auth = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = CardApi.list(base, auth, target, 20,
                            query, status, batch);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (token != reloadToken) {
                                return;
                            }
                            loading = false;
                            render(res);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (token != reloadToken) {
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

    private void render(JSONObject res) {
        page = res.optInt("page", 1);
        pages = Math.max(1, res.optInt("pages", 1));
        total = res.optInt("total", 0);

        JSONArray array = res.optJSONArray("items");
        items.clear();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null) {
                    items.add(Card.from(item));
                }
            }
        }

        // Destroying cards shrinks the result set; when the last page empties
        // out, step back instead of showing a blank list under "2 / 1".
        if (items.isEmpty() && page > pages) {
            reload(pages);
            return;
        }

        batches.clear();
        JSONArray batchArray = res.optJSONArray("batches");        if (batchArray != null) {
            for (int i = 0; i < batchArray.length(); i++) {
                batches.add(batchArray.optString(i, ""));
            }
        }

        JSONObject stats = res.optJSONObject("stats");
        renderStats(stats);
        renderList();
        renderPager();

        // drop selections that scrolled out of the current page
        Set<String> valid = new HashSet<String>();
        for (int i = 0; i < items.size(); i++) {
            valid.add(items.get(i).code);
        }
        selected.retainAll(valid);
        if (selecting) {
            updateBatchBar();
        }
    }

    private void renderStats(JSONObject stats) {
        statRow.removeAllViews();
        for (int i = 0; i < STATUS_KEYS.length; i++) {
            final String key = STATUS_KEYS[i];
            int count = stats == null ? 0 : stats.optInt(key, 0);
            boolean active = key.equals(status);
            TextView chip = new TextView(this);
            chip.setText(STATUS_LABELS[i] + " " + count);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setMinHeight(dp(36));
            chip.setPadding(dp(M3.S3), dp(M3.S1), dp(M3.S3), dp(M3.S1));
            chip.setTextColor(active ? scheme.onPrimary : scheme.onSurfaceVariant);
            chip.setBackground(active ? M3.pill(this, scheme.primary)
                    : M3.pill(this, scheme.surfaceContainerHigh));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (key.equals(status)) {
                        return;
                    }
                    status = key;
                    reload(1);
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                params.leftMargin = dp(M3.S1);
            }
            statRow.addView(chip, params);
        }
    }

    private void renderList() {
        listBox.removeAllViews();
        if (items.isEmpty()) {
            listBox.addView(emptyState(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(M3.S2);
            listBox.addView(cardRow(items.get(i)), params);
        }
    }

    private View emptyState() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(M3.S5), dp(56), dp(M3.S5), dp(56));

        TextView title = M3.text(this, scheme,
                total == 0 && query.isEmpty() && "all".equals(status) && batch.isEmpty()
                        ? "还没有卡密" : "没有符合条件的卡密",
                M3.T_TITLE_M, scheme.onSurface);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView hint = M3.text(this, scheme,
                total == 0 ? "生成一批卡密，分给需要更多空间的用户"
                        : "换个关键词或清除筛选试试",
                M3.T_LABEL_M, scheme.muted());
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = dp(M3.S1);
        box.addView(hint, hintParams);

        if (!(total == 0 && query.isEmpty() && "all".equals(status) && batch.isEmpty())) {
            TextView clear = M3.button(this, scheme, "清除筛选", M3.BUTTON_OUTLINED);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    status = "all";
                    batch = "";
                    query = "";
                    search.setText("");
                    reload(1);
                }
            });
            LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clearParams.topMargin = dp(M3.S3);
            box.addView(clear, clearParams);
        }
        return box;
    }

    /** One list row: code + meta on the left, status chip and chevron right. */
    private View cardRow(final Card card) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        boolean chosen = selected.contains(card.code);
        row.setBackground(M3.ripple(this,
                chosen ? M3.blend(scheme.surfaceContainerLow, scheme.primaryContainer, 0.45f)
                        : scheme.surfaceContainerLow,
                scheme.onSurface, M3.R_MD));
        row.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S3), dp(M3.S2));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView code = M3.text(this, scheme, card.code, M3.T_TITLE_S, scheme.onSurface);
        code.setTypeface(Card.mono());
        code.setLetterSpacing(0.02f);
        code.setSingleLine(true);
        code.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        texts.addView(code);

        StringBuilder meta = new StringBuilder();
        meta.append(card.quotaText()).append(" · ").append(card.modeLabel());
        if (!card.note.isEmpty()) {
            meta.append(" · ").append(card.note);
        }
        meta.append(" · ").append(card.expiryText());
        TextView sub = M3.text(this, scheme, meta.toString(), M3.T_LABEL_S, scheme.muted());
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(2);
        texts.addView(sub, subParams);

        if (selecting) {
            View dot = new View(this);
            dot.setBackground(chosen
                    ? M3.fill(this, scheme.primary, M3.R_FULL)
                    : M3.outline(this, 0x00000000, scheme.outline, M3.R_FULL));
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(20), dp(20));
            dotParams.rightMargin = dp(M3.S2);
            row.addView(dot, dotParams);
        } else {
            TextView badge = M3.chip(this, scheme, card.statusLabel(),
                    card.statusContainer(scheme), card.statusColor(scheme));
            row.addView(badge);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selecting) {
                    toggle(card);
                } else {
                    openDetail(card);
                }
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (!selecting) {
                    selecting = true;
                    selected.clear();
                    selected.add(card.code);
                    renderList();
                    updateBatchBar();
                }
                return true;
            }
        });
        return row;
    }

    private void renderPager() {
        pageLabel.setText(page + " / " + pages + " · 共 " + total + " 条");
        prev.setEnabled(page > 1);
        prev.setAlpha(page > 1 ? 1f : 0.38f);
        next.setEnabled(page < pages);
        next.setAlpha(page < pages ? 1f : 0.38f);
    }

    private void renderLoading() {
        if (!items.isEmpty()) {
            pageLabel.setText("加载中…");
            return;
        }
        listBox.removeAllViews();
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(scheme.primary));
        listBox.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));
        pageLabel.setText("加载中…");
    }

    private void renderError(String message) {
        listBox.removeAllViews();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(M3.S5), dp(48), dp(M3.S5), dp(48));

        TextView title = M3.text(this, scheme, message, M3.T_BODY_M, scheme.error);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView retry = M3.button(this, scheme, "重试", M3.BUTTON_OUTLINED);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload(page);
            }
        });
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(M3.S4);
        box.addView(retry, retryParams);

        listBox.addView(box);
        pageLabel.setText("—");
    }

    // ------------------------------------------------------------------ select

    private void toggle(Card card) {
        if (selected.contains(card.code)) {
            selected.remove(card.code);
        } else {
            selected.add(card.code);
        }
        if (selected.isEmpty()) {
            exitSelection();
            return;
        }
        renderList();
        updateBatchBar();
    }

    private void exitSelection() {
        selecting = false;
        selected.clear();
        batchBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.VISIBLE);
        renderList();
    }

    private void updateBatchBar() {
        if (selected.isEmpty()) {
            exitSelection();
            return;
        }
        selectionLabel.setText("已选 " + selected.size() + " 项");
        batchBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.GONE);
    }

    private LinearLayout.LayoutParams cellParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1f);
        params.leftMargin = dp(M3.S1);
        params.rightMargin = dp(M3.S1);
        return params;
    }

    private TextView actionCell(String label, boolean danger, View.OnClickListener click) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setGravity(Gravity.CENTER);
        view.setTextColor(danger ? scheme.error : scheme.onSurface);
        view.setBackground(M3.ripple(this, danger ? scheme.errorContainer
                : scheme.surfaceContainerHigh, danger ? scheme.error : scheme.onSurface, M3.R_MD));
        view.setOnClickListener(click);
        return view;
    }

    // ------------------------------------------------------------------ actions

    private void copySelected(boolean everything) {
        List<String> codes = new ArrayList<String>();
        if (everything) {
            for (int i = 0; i < items.size(); i++) {
                codes.add(items.get(i).code);
            }
        } else {
            for (int i = 0; i < items.size(); i++) {
                if (selected.contains(items.get(i).code)) {
                    codes.add(items.get(i).code);
                }
            }
        }
        if (codes.isEmpty()) {
            Sheet.snack(this, scheme, "没有可复制的卡密");
            return;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < codes.size(); i++) {
            text.append(codes.get(i)).append('\n');
        }
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("卡密", text.toString().trim()));
        }
        Sheet.snack(this, scheme, "已复制 " + codes.size() + " 个卡密");
    }

    private void destroySelected() {
        if (selected.isEmpty()) {
            return;
        }
        final List<String> codes = new ArrayList<String>(selected);
        Sheet.confirm(this, scheme, "销毁 " + codes.size() + " 个卡密",
                "销毁后不能再被兑换，已使用的卡也会一起销毁。"
                        + "记录会保留在「已销毁」里，不再出现在「全部」。",
                "销毁", true, new Runnable() {
                    @Override
                    public void run() {
                        runBulk(codes, "destroy", 0);
                    }
                });
    }

    private void extendSelected() {
        if (selected.isEmpty()) {
            return;
        }
        final List<Dropdown.Option> options = new ArrayList<Dropdown.Option>();
        options.add(new Dropdown.Option("7", "7 天"));
        options.add(new Dropdown.Option("30", "30 天"));
        options.add(new Dropdown.Option("90", "90 天"));
        options.add(new Dropdown.Option("180", "180 天"));
        options.add(new Dropdown.Option("365", "1 年"));
        Dropdown.single(this, scheme, "延期时长", options, "30",
                new Dropdown.OnPick() {
                    @Override
                    public void onPick(String id) {
                        int days;
                        try {
                            days = Integer.parseInt(id);
                        } catch (Exception e) {
                            days = 30;
                        }
                        runBulk(new ArrayList<String>(selected), "extend", days);
                    }
                });
    }

    private void runBulk(final List<String> codes, final String action, final int days) {
        final String base = Cloud.server();
        final String auth = Cloud.token();
        final boolean[] busy = {true};
        Sheet.snack(this, scheme, "处理中…");
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = CardApi.bulk(base, auth, codes, action, days);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busy[0] = false;
                            int done = res.optInt("done");
                            JSONArray failed = res.optJSONArray("failed");
                            int skipped = failed == null ? 0 : failed.length();
                            String label = "destroy".equals(action) ? "销毁"
                                    : ("extend".equals(action) ? "延期" : "处理");
                            Sheet.snack(CardActivity.this, scheme,
                                    skipped == 0 ? label + "成功 " + done + " 个"
                                            : label + " " + done + " 个，" + skipped + " 个跳过");
                            exitSelection();
                            reload(page);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busy[0] = false;
                            Sheet.snack(CardActivity.this, scheme, messageOf(e));
                        }
                    });
                }
            }
        });
    }

    private void exportCsv(final boolean onlySelected) {
        if (onlySelected) {
            copySelected(false);
            return;
        }
        final String base = Cloud.server();
        final String auth = Cloud.token();
        Sheet.snack(this, scheme, "正在生成导出文件…");
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String csv = CardApi.exportCsv(base, auth, query, status, batch);
                    final File dir = getExternalCacheDir() != null
                            ? getExternalCacheDir() : getCacheDir();
                    final File file = new File(dir, "melody-cards-"
                            + System.currentTimeMillis() + ".csv");
                    FileOutputStream out = new FileOutputStream(file);
                    out.write(csv.getBytes("UTF-8"));
                    out.close();
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            share(file);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Sheet.snack(CardActivity.this, scheme, messageOf(e));
                        }
                    });
                }
            }
        });
    }

    private void share(File file) {
        try {
            Uri uri = androidx.core.content.FileProvider.getUriForFile(this, PROVIDER, file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/csv");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "卡密导出");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "导出卡密"));
        } catch (Exception e) {
            Sheet.snack(this, scheme, "导出失败：没有可用的分享目标");
        }
    }

    private void openMenu() {
        final Sheet sheet = Sheet.create(this, scheme, "更多操作");
        menuRow(sheet, "刷新列表", new Runnable() {
            @Override
            public void run() {
                reload(page);
            }
        });
        menuRow(sheet, "导出当前筛选（CSV）", new Runnable() {
            @Override
            public void run() {
                exportCsv(false);
            }
        });
        menuRow(sheet, "复制本页卡密", new Runnable() {
            @Override
            public void run() {
                copySelected(true);
            }
        });
        menuRow(sheet, "全选本页", new Runnable() {
            @Override
            public void run() {
                if (items.isEmpty()) {
                    return;
                }
                selecting = true;
                selected.clear();
                for (int i = 0; i < items.size(); i++) {
                    selected.add(items.get(i).code);
                }
                renderList();
                updateBatchBar();
            }
        });
        sheet.secondary("关闭", null);
        sheet.show();
    }

    private void menuRow(Sheet sheet, String label, final Runnable action) {
        TextView row = M3.text(this, scheme, label, M3.T_BODY_M, scheme.onSurface);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinHeight(dp(52));
        row.setPadding(dp(M3.S4), 0, dp(M3.S4), 0);
        row.setBackground(M3.ripple(this, 0x00000000, scheme.onSurface, M3.R_SM));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sheet.dismiss();
                action.run();
            }
        });
        sheet.body().addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void openBatchPicker() {
        final List<Dropdown.Option> options = new ArrayList<Dropdown.Option>();
        options.add(new Dropdown.Option("", "全部批次", "不按批次的生成本筛选"));
        for (int i = 0; i < batches.size(); i++) {
            String id = batches.get(i);
            options.add(new Dropdown.Option(id, formatBatch(id), id));
        }
        Dropdown.single(this, scheme, "按批次筛选", options, batch,
                new Dropdown.OnPick() {
                    @Override
                    public void onPick(String id) {
                        batch = id == null ? "" : id;
                        batchButton.setText(batch.isEmpty() ? "批次" : formatBatch(batch));
                        batchButton.setTextColor(batch.isEmpty()
                                ? scheme.primary : scheme.onSurface);
                        reload(1);
                    }
                });
    }

    private void openCreate() {
        new CardCreateSheet(this, scheme, new CardCreateSheet.OnCreated() {
            @Override
            public void onCreated(String batchId, int count) {
                page = 1;
                reload(1);
            }
        }).show();
    }

    private void openDetail(Card card) {
        new CardDetailSheet(this, scheme, card, new CardDetailSheet.OnChanged() {
            @Override
            public void onChanged() {
                reload(page);
            }
        }).show();
    }

    /** B20261206133943-7ZN9 -> 12-06 13:39 · 7ZN9 */
    public static String formatBatch(String id) {
        if (id == null || id.length() < 16) {
            return id == null ? "" : id;
        }
        try {
            String month = id.substring(5, 7);
            String day = id.substring(7, 9);
            String hour = id.substring(9, 11);
            String minute = id.substring(11, 13);
            String tail = id.length() > 16 ? id.substring(16) : "";
            return month + "-" + day + " " + hour + ":" + minute
                    + (tail.isEmpty() ? "" : " · " + tail.replace("-", ""));
        } catch (Exception e) {
            return id;
        }
    }

    private String messageOf(Exception e) {
        if (e instanceof CloudApi.ApiException) {
            return e.getMessage();
        }
        return "网络不可用，请检查连接";
    }

    @Override
    public void onBackPressed() {
        if (selecting) {
            exitSelection();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }
}
