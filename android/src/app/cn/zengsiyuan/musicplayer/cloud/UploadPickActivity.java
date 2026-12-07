package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.mv.MetaStore;
import cn.zengsiyuan.musicplayer.mv.Prefs;
import cn.zengsiyuan.musicplayer.ui.Controls;
import cn.zengsiyuan.musicplayer.ui.ListRow;
import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * Picks what to back up from the phone's own library instead of asking the
 * system file chooser for one arbitrary document.
 *
 * <p>The list is exactly what the main screen shows: every audio file under
 * {@code Music/} and every video under {@code Movies/} (screen recordings
 * excluded, same rule the automatic backup uses). Choosing from the library
 * means the title the user sees on the home screen is the title that lands in
 * the cloud, and a video can bring its subtitle along.</p>
 *
 * <p>Duplicates are handled before a byte leaves the phone: a file whose
 * size + extension already exists in the account is marked "已在云端" and cannot
 * be selected; the upload loop also de-dupes the selection itself, and the
 * server's SHA-256 check stays as the final guard.</p>
 */
public final class UploadPickActivity extends Activity {

    /** Container the server accepts; anything else is not offered here. */
    private static final Set<String> ALLOWED = new HashSet<String>();

    static {
        Collections.addAll(ALLOWED, "mp3", "flac", "m4a", "m4b", "aac", "ogg", "opus",
                "wav", "ape", "wv", "aiff", "mp4", "m4v", "mov", "mkv", "webm", "avi");
    }

    private static final int PAGE = 100;

    private M3.Palette scheme;
    private int bg;
    private int textColor;
    private int subColor;

    private LinearLayout appBar;
    private TextView selectAll;
    private EditText search;
    private LinearLayout listBox;
    private LinearLayout bottomBar;
    private TextView summary;
    private TextView uploadBtn;
    private TextView hint;

    private FrameLayout overlay;
    private LinearLayout overlayCard;
    private TextView overlayTitle;
    private TextView overlayName;
    private TextView overlayHint;
    private TextView overlayPercent;
    private ProgressBar overlayBar;
    private TextView overlayAction;

    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    private final List<Entry> all = new ArrayList<Entry>();
    private final List<Entry> shown = new ArrayList<Entry>();

    private int kind;          // 0 all, 1 music, 2 video
    private int limit = PAGE;
    private boolean loading = true;
    private boolean uploading;
    private volatile boolean cancelled;
    private int inCloudCount;

    /** One selectable local file plus the row currently showing it. */
    private static final class Entry {
        final LocalMedia.Item item;
        final String title;
        final String subtitle;
        final boolean video;
        boolean inCloud;
        boolean selected;
        ListRow.Item row;

        Entry(LocalMedia.Item item, String title, String subtitle, boolean video) {
            this.item = item;
            this.title = title;
            this.subtitle = subtitle;
            this.video = video;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Prefs.init(this);
            Cloud.init(this);
            MetaStore.init(this);
            scheme = M3.of(this);
            build();
            render();
            load();
        } catch (Throwable t) {
            Toast.makeText(this, "打开选择器失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    // -------------------------------------------------------------------- ui

    private int dp(float value) {
        return M3.dp(this, value);
    }

    private int res(String name) {
        return M3.drawableId(this, name);
    }

    private void build() {
        bg = scheme.surface;
        textColor = scheme.onSurface;
        subColor = scheme.muted();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        appBar = M3.topBar(this, scheme, "选择音乐 / MV", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        page.addView(appBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        selectAll = M3.button(this, scheme, "全选", M3.BUTTON_TEXT);
        selectAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleAll();
            }
        });
        appBar.addView(selectAll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S2));
        page.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        search = M3.textField(this, scheme, "搜索歌曲或 MV", "", android.text.InputType.TYPE_CLASS_TEXT);
        controls.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                limit = PAGE;
                render();
            }
        });

        LinearLayout segments = Controls.segmented(this, scheme,
                new String[]{"全部", "音乐", "MV"}, 0, new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        kind = index;
                        limit = PAGE;
                        render();
                    }
                });
        LinearLayout.LayoutParams segParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segParams.topMargin = dp(M3.S2);
        controls.addView(segments, segParams);

        hint = M3.text(this, scheme, "正在读取本机曲库…", M3.T_LABEL_S, scheme.faint());
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = dp(M3.S2);
        controls.addView(hint, hintParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(M3.S2), 0, dp(M3.S2), dp(M3.S5));
        scroll.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setMinimumHeight(dp(72));
        bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(scheme.surfaceContainerHigh);
        barBg.setCornerRadii(new float[]{dp(M3.R_MD), dp(M3.R_MD), dp(M3.R_MD),
                dp(M3.R_MD), 0, 0, 0, 0});
        bottomBar.setBackground(barBg);

        summary = M3.text(this, scheme, "未选择", M3.T_BODY_M, textColor);
        bottomBar.addView(summary, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        uploadBtn = M3.button(this, scheme, "上传", M3.BUTTON_FILLED);
        uploadBtn.setEnabled(false);
        uploadBtn.setAlpha(scheme.disabled);
        uploadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                beginUpload();
            }
        });
        bottomBar.addView(uploadBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        page.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildOverlay(root);

        page.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                appBar.setPadding(dp(4), dp(4) + top, dp(4), dp(4));
                bottomBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4),
                        dp(M3.S2) + Math.max(0, bottom - dp(8)));
                return insets;
            }
        });

        setContentView(root);
        M3.systemBars(this, scheme);
        page.requestApplyInsets();
    }

    /** Dim, centred card: the only thing that can be touched while uploading. */
    private void buildOverlay(FrameLayout root) {
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xCC000000);
        overlay.setVisibility(View.GONE);
        overlay.setClickable(true);
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlayCard = new LinearLayout(this);
        overlayCard.setOrientation(LinearLayout.VERTICAL);
        overlayCard.setBackground(M3.fill(this, scheme.surfaceContainerHigh, M3.R_LG));
        overlayCard.setPadding(dp(M3.S5), dp(M3.S5), dp(M3.S5), dp(M3.S3));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.leftMargin = dp(M3.S5);
        cardParams.rightMargin = dp(M3.S5);
        cardParams.gravity = Gravity.CENTER;
        overlay.addView(overlayCard, cardParams);

        overlayTitle = M3.text(this, scheme, "正在上传", M3.T_TITLE_M, textColor);
        overlayCard.addView(overlayTitle);

        overlayName = M3.text(this, scheme, "", M3.T_BODY_S, subColor);
        overlayName.setSingleLine(true);
        overlayName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameParams.topMargin = dp(M3.S1);
        overlayCard.addView(overlayName, nameParams);

        overlayHint = M3.text(this, scheme, "", M3.T_LABEL_S, scheme.faint());
        overlayHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = dp(M3.S1);
        overlayCard.addView(overlayHint, hintParams);

        overlayBar = M3.progress(this, scheme);
        overlayBar.setMax(1000);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barParams.topMargin = dp(M3.S3);
        overlayCard.addView(overlayBar, barParams);

        overlayPercent = M3.text(this, scheme, "0%", M3.T_LABEL_M, subColor);
        overlayPercent.setGravity(Gravity.END);
        LinearLayout.LayoutParams percentParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        percentParams.topMargin = dp(M3.S1);
        overlayCard.addView(overlayPercent, percentParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(M3.S2);
        overlayCard.addView(actions, actionParams);

        overlayAction = M3.button(this, scheme, "取消", M3.BUTTON_TEXT);
        overlayAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (uploading) {
                    cancelled = true;
                    overlayAction.setEnabled(false);
                    overlayTitle.setText("正在取消…");
                } else {
                    overlay.setVisibility(View.GONE);
                    finish();
                }
            }
        });
        actions.addView(overlayAction, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ------------------------------------------------------------------ load

    private void load() {
        final Context app = getApplicationContext();
        final String token = Cloud.token();
        final String base = Cloud.server();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                List<LocalMedia.Item> files = new ArrayList<LocalMedia.Item>();
                Map<Long, Set<String>> remote = new HashMap<Long, Set<String>>();
                Map<String, String[]> meta = new HashMap<String, String[]>();
                boolean remoteOk = false;
                try {
                    files = LocalMedia.scan(app);
                } catch (Throwable ignored) {
                    // no storage permission: the list stays empty and says why
                }
                try {
                    meta = metaOf(app);
                } catch (Throwable ignored) {
                    // metadata is a nicety; the file name still identifies a row
                }
                try {
                    if (Cloud.signedIn()) {
                        JSONObject res = CloudApi.tracks(base, token);
                        JSONArray array = res == null ? null : res.optJSONArray("tracks");
                        if (array != null) {
                            for (int i = 0; i < array.length(); i++) {
                                JSONObject t = array.optJSONObject(i);
                                if (t == null) {
                                    continue;
                                }
                                long size = t.optLong("size", 0);
                                String ext = t.optString("ext", "").toLowerCase(Locale.ROOT);
                                if (size <= 0 || ext.isEmpty()) {
                                    continue;
                                }
                                Set<String> exts = remote.get(size);
                                if (exts == null) {
                                    exts = new HashSet<String>();
                                    remote.put(size, exts);
                                }
                                exts.add(ext);
                            }
                            remoteOk = true;
                        }
                    }
                } catch (Throwable ignored) {
                    // offline: still let the user pick, the server de-dupes later
                }

                final List<Entry> built = new ArrayList<Entry>();
                for (LocalMedia.Item item : files) {
                    if (!ALLOWED.contains(item.ext)) {
                        continue;
                    }
                    boolean video = LocalMedia.isVideo(item.ext);
                    String custom = MetaStore.title(item.file == null
                            ? item.name : item.file.getAbsolutePath());
                    String title = !isEmpty(custom) ? custom : item.title();
                    String[] info = meta.get(item.file == null ? "" : item.file.getAbsolutePath());
                    String artist = null;
                    long duration = 0;
                    if (info != null) {
                        artist = info[0];
                        try {
                            duration = Long.parseLong(info[1]);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (isEmpty(artist)) {
                        artist = MetaStore.artist(item.file == null
                                ? item.name : item.file.getAbsolutePath());
                    }
                    StringBuilder sub = new StringBuilder();
                    if (!isEmpty(artist)) {
                        sub.append(artist);
                    } else {
                        sub.append(video ? "MV" : "音乐");
                    }
                    sub.append(" · ").append(Card.size(item.size));
                    if (duration > 0) {
                        sub.append(" · ").append(clock(duration));
                    }
                    Entry entry = new Entry(item, title, sub.toString(), video);
                    // The live account list is authoritative: a file deleted
                    // from the cloud is uploaded again even though this phone
                    // once marked it as backed up. Only when the list could not
                    // be read do we fall back to the local flag.
                    entry.inCloud = LocalMedia.present(remote, item.size, item.ext)
                            || (!remoteOk && Cloud.uploaded(item.key));
                    built.add(entry);
                }
                Collections.sort(built, new Comparator<Entry>() {
                    @Override
                    public int compare(Entry a, Entry b) {
                        if (a.video != b.video) {
                            return a.video ? 1 : -1;
                        }
                        return a.title.compareToIgnoreCase(b.title);
                    }
                });

                final List<Entry> result = built;
                final boolean reachable = remoteOk;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        all.clear();
                        all.addAll(result);
                        loading = false;
                        inCloudCount = 0;
                        for (Entry e : all) {
                            if (e.inCloud) {
                                inCloudCount++;
                            }
                        }
                        hint.setText(hintText(reachable));
                        render();
                    }
                });
            }
        });
    }

    private String hintText(boolean remoteOk) {
        if (all.isEmpty()) {
            return "本机没有可上传的音乐或 MV，请确认已授予存储权限（只读取 Music / Movies）";
        }
        String base = "本机 " + all.size() + " 个文件";
        if (inCloudCount > 0) {
            base += " · " + inCloudCount + " 个已在云端";
        }
        if (!remoteOk) {
            base += " · 未能核对云端，重复文件会在上传时跳过";
        }
        return base;
    }

    /** Artist + duration for every indexed file, keyed by absolute path. */
    private static Map<String, String[]> metaOf(Context context) {
        Map<String, String[]> out = new HashMap<String, String[]>();
        collect(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, out);
        collect(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, out);
        return out;
    }

    private static void collect(Context context, Uri uri, Map<String, String[]> out) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[]{"_data", "artist", "duration"}, null, null, null);
            if (cursor == null) {
                return;
            }
            int pathCol = cursor.getColumnIndex("_data");
            int artistCol = cursor.getColumnIndex("artist");
            int durCol = cursor.getColumnIndex("duration");
            while (cursor.moveToNext()) {
                String path = pathCol < 0 ? null : cursor.getString(pathCol);
                if (path == null || path.isEmpty()) {
                    continue;
                }
                String artist = artistCol < 0 ? null : cursor.getString(artistCol);
                long duration = durCol < 0 ? 0 : cursor.getLong(durCol);
                if (out.containsKey(path)) {
                    continue;
                }
                out.put(path, new String[]{artist == null ? "" : artist,
                        String.valueOf(duration)});
            }
        } catch (Throwable ignored) {
            // providers on some ROMs refuse _data; rows fall back to the file name
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- render

    private void render() {
        if (loading) {
            listBox.removeAllViews();
            listBox.addView(emptyView("正在读取本机曲库…"));
            return;
        }
        shown.clear();
        String query = search == null ? "" : search.getText().toString().trim()
                .toLowerCase(Locale.ROOT);
        for (Entry entry : all) {
            if (kind == 1 && entry.video) {
                continue;
            }
            if (kind == 2 && !entry.video) {
                continue;
            }
            if (!query.isEmpty()
                    && !entry.title.toLowerCase(Locale.ROOT).contains(query)
                    && !entry.item.name.toLowerCase(Locale.ROOT).contains(query)) {
                continue;
            }
            shown.add(entry);
        }

        listBox.removeAllViews();
        if (shown.isEmpty()) {
            listBox.addView(emptyView(all.isEmpty()
                    ? "没有可上传的文件"
                    : "没有匹配的内容"));
            updateSummary();
            return;
        }

        int limitNow = Math.min(shown.size(), limit);
        for (int i = 0; i < limitNow; i++) {
            Entry entry = shown.get(i);
            entry.row = rowOf(entry);
            listBox.addView(entry.row.root);
            listBox.addView(M3.divider(this, scheme), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        }
        if (shown.size() > limitNow) {
            addMore(limitNow);
        }
        updateSummary();
    }

    /** "Show more" appends instead of rebuilding, so the list does not jump. */
    private void addMore(int from) {
        final TextView more = M3.button(this, scheme,
                "显示更多（还有 " + (shown.size() - from) + " 个）", M3.BUTTON_TEXT);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int start = Math.min(limit, shown.size());
                limit += PAGE;
                int end = Math.min(shown.size(), limit);
                int index = listBox.indexOfChild(v);
                if (index >= 0) {
                    listBox.removeViewAt(index);
                }
                for (int i = start; i < end; i++) {
                    Entry entry = shown.get(i);
                    entry.row = rowOf(entry);
                    listBox.addView(entry.row.root);
                    listBox.addView(M3.divider(UploadPickActivity.this, scheme),
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
                }
                if (shown.size() > end) {
                    addMore(end);
                }
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S2);
        listBox.addView(more, params);
    }

    private View emptyView(String text) {
        TextView view = M3.text(this, scheme, text, M3.T_BODY_M, scheme.faint());
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(M3.S4), dp(M3.S6), dp(M3.S4), dp(M3.S6));
        return view;
    }

    private ListRow.Item rowOf(final Entry entry) {
        ListRow.Item row = ListRow.song(this, scheme, entry.title, entry.subtitle,
                res(entry.video ? "mv_ic_movie" : "mv_ic_music"));
        paintTrailing(entry, row);
        row.root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (uploading) {
                    return;
                }
                if (entry.inCloud) {
                    Toast.makeText(UploadPickActivity.this,
                            "已在云端，无需重复上传", Toast.LENGTH_SHORT).show();
                    return;
                }
                entry.selected = !entry.selected;
                paintTrailing(entry, entry.row);
                updateSummary();
            }
        });
        return row;
    }

    private void paintTrailing(Entry entry, ListRow.Item row) {
        if (row == null) {
            return;
        }
        row.trailing.removeAllViews();
        if (entry.inCloud) {
            TextView chip = M3.chip(this, scheme, "已在云端",
                    scheme.surfaceContainerHighest, scheme.muted());
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipParams.rightMargin = dp(M3.S2);
            row.trailing.addView(chip, chipParams);
        }
        row.trailing.addView(checkBox(entry.selected, entry.inCloud),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
    }

    /** Hand-drawn radio-style tick; no platform CheckBox anywhere in this flow. */
    private View checkBox(boolean checked, boolean locked) {
        FrameLayout box = new FrameLayout(this);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        if (checked) {
            shape.setColor(scheme.primary);
        } else {
            shape.setColor(0x00000000);
            shape.setStroke(dp(2), locked ? scheme.outlineVariant : scheme.outline);
        }
        box.setBackground(shape);
        if (checked) {
            ImageView tick = new ImageView(this);
            tick.setImageResource(res("mv_ic_check"));
            tick.setColorFilter(scheme.onPrimary);
            int pad = dp(4);
            tick.setPadding(pad, pad, pad, pad);
            box.addView(tick, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return box;
    }

    private void updateSummary() {
        int count = 0;
        long bytes = 0;
        boolean allSelected = true;
        int selectable = 0;
        for (Entry entry : all) {
            if (entry.selected && !entry.inCloud) {
                count++;
                bytes += entry.item.size;
            }
            if (entry.inCloud) {
                continue;
            }
            if (kind == 1 && entry.video) {
                continue;
            }
            if (kind == 2 && !entry.video) {
                continue;
            }
            selectable++;
            if (!entry.selected) {
                allSelected = false;
            }
        }
        summary.setText(count == 0
                ? "未选择"
                : "已选 " + count + " 个 · " + Card.size(bytes));
        boolean enabled = count > 0 && !uploading;
        uploadBtn.setEnabled(enabled);
        uploadBtn.setAlpha(enabled ? 1f : scheme.disabled);
        uploadBtn.setText(count == 0 ? "上传" : "上传 (" + count + ")");
        if (selectAll != null) {
            selectAll.setText(allSelected && selectable > 0 ? "取消全选" : "全选");
        }
    }

    private void toggleAll() {
        if (loading || uploading) {
            return;
        }
        boolean allSelected = true;
        int selectable = 0;
        for (Entry entry : all) {
            if (entry.inCloud) {
                continue;
            }
            if (kind == 1 && entry.video) {
                continue;
            }
            if (kind == 2 && !entry.video) {
                continue;
            }
            selectable++;
            if (!entry.selected) {
                allSelected = false;
            }
        }
        boolean target = !(allSelected && selectable > 0);
        for (Entry entry : all) {
            if (entry.inCloud) {
                continue;
            }
            if (kind == 1 && entry.video) {
                continue;
            }
            if (kind == 2 && !entry.video) {
                continue;
            }
            entry.selected = target;
        }
        render();
    }

    // ---------------------------------------------------------------- upload

    private void beginUpload() {
        List<Entry> picked = new ArrayList<Entry>();
        Set<String> fingerprints = new HashSet<String>();
        int skipped = 0;
        for (Entry entry : all) {
            if (!entry.selected || entry.inCloud) {
                continue;
            }
            // The same song can sit in Music/ twice under different names.
            String fingerprint = entry.item.size + ":" + entry.item.ext;
            if (!fingerprints.add(fingerprint)) {
                skipped++;
                continue;
            }
            picked.add(entry);
        }
        if (picked.isEmpty()) {
            Toast.makeText(this, skipped > 0 ? "所选文件都已在云端" : "还没有选择文件",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (skipped > 0) {
            Toast.makeText(this, "已合并 " + skipped + " 个重复文件", Toast.LENGTH_SHORT).show();
        }
        uploading = true;
        cancelled = false;
        overlay.setVisibility(View.VISIBLE);
        overlayTitle.setText("正在上传");
        overlayName.setText("");
        overlayPercent.setText("0%");
        overlayPercent.setVisibility(View.VISIBLE);
        overlayBar.setProgress(0);
        overlayBar.setVisibility(View.VISIBLE);
        overlayHint.setVisibility(View.GONE);
        overlayAction.setEnabled(true);
        overlayAction.setText("取消");
        updateSummary();

        final List<Entry> queue = new ArrayList<Entry>(picked);
        final String base = Cloud.server();
        final String token = Cloud.token();
        final int total = queue.size();
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int dup = 0;
                int fail = 0;
                String firstError = null;
                for (int i = 0; i < total; i++) {
                    if (cancelled) {
                        break;
                    }
                    final Entry entry = queue.get(i);
                    final String label = "正在上传 " + (i + 1) + "/" + total;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            overlayTitle.setText(label);
                            overlayName.setText(entry.title);
                            overlayPercent.setText("0%");
                            overlayBar.setProgress(0);
                        }
                    });
                    InputStream in = null;
                    try {
                        in = entry.item.open(UploadPickActivity.this);
                        if (in == null) {
                            throw new Exception("无法读取文件");
                        }
                        final int[] last = {-1};
                        JSONObject res = CloudApi.upload(base, token, in, entry.item.size,
                                "upload." + entry.item.ext, entry.item.mime(), entry.title,
                                new CloudApi.Progress() {
                                    @Override
                                    public void onProgress(long done, long size) {
                                        if (size <= 0) {
                                            return;
                                        }
                                        final int percent = (int) Math.min(100, done * 100 / size);
                                        if (percent == last[0]) {
                                            return;
                                        }
                                        last[0] = percent;
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                overlayPercent.setText(percent + "%");
                                                overlayBar.setProgress(percent * 10);
                                            }
                                        });
                                    }
                                }, "manual");
                        boolean existed = res != null && res.optBoolean("duplicate", false);
                        Cloud.markUploaded(entry.item.key);
                        // A video and its CC track are one unit: pull the text
                        // file next to the picture and send it with the id.
                        if (entry.video && entry.item.file != null) {
                            String id = trackIdOf(res);
                            if (!id.isEmpty()) {
                                CloudSync.uploadSidecar(entry.item.file, id);
                                CloudSync.uploadPoster(UploadPickActivity.this,
                                        entry.item.file, id);
                            }
                        }
                        entry.inCloud = true;
                        entry.selected = false;
                        if (existed) {
                            dup++;
                        } else {
                            ok++;
                        }
                    } catch (CloudApi.ApiException e) {
                        fail++;
                        if (e.status == 401) {
                            Cloud.signOut();
                            firstError = "登录已过期，请重新登录";
                            break;
                        }
                        if (firstError == null) {
                            firstError = e.getMessage();
                        }
                    } catch (Throwable t) {
                        fail++;
                        if (firstError == null) {
                            firstError = t.getMessage() == null ? "上传失败" : t.getMessage();
                        }
                    } finally {
                        if (in != null) {
                            try {
                                in.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }

                final int doneOk = ok;
                final int doneDup = dup;
                final int doneFail = fail;
                final String error = firstError;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        uploading = false;
                        overlayTitle.setText(cancelled ? "已取消" : "上传完成");
                        overlayName.setText("成功 " + doneOk + " · 已存在 " + doneDup
                                + " · 失败 " + doneFail);
                        overlayBar.setVisibility(View.GONE);
                        overlayPercent.setVisibility(View.GONE);
                        if (error != null && doneFail > 0) {
                            overlayHint.setText(error);
                            overlayHint.setVisibility(View.VISIBLE);
                        }
                        overlayAction.setText("完成");
                        overlayAction.setEnabled(true);
                        if (doneOk + doneDup > 0) {
                            setResult(RESULT_OK);
                        }
                        inCloudCount = 0;
                        for (Entry entry : all) {
                            if (entry.inCloud) {
                                inCloudCount++;
                            }
                        }
                        hint.setText(hintText(true));
                        render();
                    }
                });
            }
        }, "melody-upload-pick").start();
    }

    private static String trackIdOf(JSONObject res) {
        if (res == null) {
            return "";
        }
        JSONObject track = res.optJSONObject("track");
        return track == null ? "" : track.optString("id", "");
    }

    @Override
    public void onBackPressed() {
        if (uploading) {
            Toast.makeText(this, "正在上传，请稍候或先取消", Toast.LENGTH_SHORT).show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        cancelled = true;
        pool.shutdownNow();
        super.onDestroy();
    }

    // ----------------------------------------------------------------- utils

    private static boolean isEmpty(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String clock(long millis) {
        long total = Math.max(0, millis) / 1000L;
        long m = total / 60L;
        long s = total % 60L;
        if (m >= 60) {
            return String.format(Locale.US, "%d:%02d:%02d", m / 60, m % 60, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }
}
