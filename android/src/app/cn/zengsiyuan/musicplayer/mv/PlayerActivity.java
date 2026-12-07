package cn.zengsiyuan.musicplayer.mv;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;

import java.util.List;
import java.util.Locale;

import cn.zengsiyuan.musicplayer.settings.SettingsActivity;
import cn.zengsiyuan.musicplayer.ui.ListRow;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.video.VideoHook;

/**
 * The now-playing screen.
 *
 * <p>Built from plain views on purpose: the Compose screen could not host a
 * lyric strip, one unified play-mode control or a two-pane tablet layout.</p>
 *
 * <p>Play modes are collapsed into a single button that cycles through
 * 顺序 → 列表循环 → 单曲循环 → 随机, mirroring the video screen, instead of the
 * two unrelated shuffle/repeat switches Media3 exposes.</p>
 */
public final class PlayerActivity extends Activity {

    // --------------------------------------------------------------- palette

    /**
     * M3 roles resolved once in {@link #onCreate}. The names are kept from the
     * previous hand-picked scheme so every call site keeps working; only their
     * source changed, from literals to the shared token layer.
     *
     * <p>This screen stays dark in both theme modes: it is an immersive player,
     * and a white surface behind album art reads as a bug rather than a mode.</p>
     */
    private M3.Palette scheme;
    private int COLOR_BG_TOP;
    private int COLOR_BG_BOTTOM;
    private int COLOR_SURFACE;
    private int COLOR_SURFACE_LOW;
    private int COLOR_SURFACE_HIGH;
    private int COLOR_PRIMARY;
    private int COLOR_ACCENT;
    private int COLOR_ON;
    private int COLOR_ON_MEDIUM;
    private int COLOR_ON_LOW;
    private int COLOR_DIVIDER;

    private static final String[] MODE_NAMES = {"顺序播放", "列表循环", "单曲循环", "随机播放"};
    private static final String[] MODE_ICONS = {
            "mv_ic_order", "mv_ic_repeat", "mv_ic_repeat_one", "mv_ic_shuffle"
    };
    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private static final int[] SLEEP_OPTIONS = {0, 15, 30, 45, 60, 90};

    private static final int COMPACT_MAX_WIDTH_DP = 560;
    private static final int TWO_PANE_MIN_WIDTH_DP = 720;

    // ----------------------------------------------------------------- state

    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private LinearLayout body;

    private ImageView artView;
    private TextView titleView;
    private TextView artistView;
    private LinearLayout lyricCard;
    private LyricView lyricView;
    private View recommendPane;
    private LinearLayout recommendList;
    private TabCell tabLyric;
    private TabCell tabRecommend;
    private boolean lyricTab = true;
    private RailBar seek;
    private TextView elapsedView;
    private TextView totalView;
    private ImageView playBtn;
    private ImageView modeBtn;
    private ImageView queueBtn;
    private Labelled favButton;
    private Labelled speedButton;
    private Labelled timerButton;
    private RailBar volumeSeek;
    private LinearLayout queueList;
    private TextView queueHeader;
    private LinearLayout artHolder;

    private long lastMediaId = Long.MIN_VALUE;
    private int lastMode = -1;
    private long duration;
    private boolean dragging;
    private boolean volumeDragging;
    private Lyrics lyrics = Lyrics.EMPTY;
    private boolean twoPane;
    private int columnWidthDp;
    private int token;
    private int lastWidthDp;
    private int lastHeightDp;

    private long sleepAt;
    private int sleepMinutes;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 500L);
        }
    };

    // ------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs.init(this);
        MetaStore.init(this);
        Bridge.init(this);
        resolvePalette();

        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(COLOR_BG_BOTTOM));
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        } catch (Throwable ignored) {
            // older roms
        }

        twoPane = useTwoPane();
        build();
        M3.systemBars(this, scheme);
        edgeToEdge(window);
        applySavedMode(0);
    }

    /** Lets the backdrop reach the system bars instead of stopping at them. */
    private void edgeToEdge(Window window) {
        try {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            View decor = window.getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } catch (Throwable ignored) {
            // ROM left the bars painted; layout still works.
        }
    }

    /** Maps the M3 roles onto the role names this screen already uses. */
    private void resolvePalette() {
        // Always the dark scheme. The sleeve supplies the colour and the scrim
        // guarantees contrast, so a light palette would only put dark type on
        // a dark photograph. Other screens still follow the user's switch.
        scheme = M3.dark(this);
        // Tonal ladder, not two near-black plates: surfaceLowest is the page,
        // surfaceLow is a grouped panel. One step between them is enough to
        // read as a layer without the queue turning into a second screen.
        COLOR_BG_BOTTOM = scheme.surfaceContainerLowest;
        COLOR_BG_TOP = M3.blend(scheme.surfaceContainerHigh, scheme.surfaceContainerLowest, 0.45f);
        COLOR_SURFACE = scheme.surfaceContainerLow;
        COLOR_SURFACE_LOW = scheme.surfaceContainerLow;
        COLOR_SURFACE_HIGH = scheme.surfaceContainerHighest;
        COLOR_PRIMARY = scheme.primary;
        COLOR_ACCENT = scheme.primary;
        COLOR_ON = scheme.onSurface;
        COLOR_ON_MEDIUM = scheme.onSurfaceVariant;
        COLOR_ON_LOW = scheme.faint();
        COLOR_DIVIDER = scheme.divider();
    }

    /** Restores the last mode once the MediaController has connected. */
    private void applySavedMode(final int attempt) {
        final int saved = Prefs.playMode();
        if (saved < 0 || saved > 3) {
            return;
        }
        if (Bridge.applyMode(saved) || attempt >= 5) {
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    applySavedMode(attempt + 1);
                }
            }
        }, 400L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        restoreSystemBars();
        // The player attaches a moment after resume, so give it a beat before
        // deciding whether the current item is a video worth backing up.
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                cn.zengsiyuan.musicplayer.cloud.CloudAuto.maybeUpload(
                        PlayerActivity.this, currentUri(), null);
            }
        }, 900L);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(ticker);
        super.onPause();
    }

    private void restoreSystemBars() {
        M3.systemBars(this, scheme);
    }

    private boolean useTwoPane() {
        Configuration config = getResources().getConfiguration();
        // Two columns need landscape room as well as width. A 777dp-wide
        // portrait tablet passes the width test but only leaves ~278dp for the
        // left column, which is narrower than the sleeve wants and makes the
        // row of controls look detached.
        return config.orientation == Configuration.ORIENTATION_LANDSCAPE
                && config.screenWidthDp >= TWO_PANE_MIN_WIDTH_DP
                && config.screenHeightDp >= 430;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean next = useTwoPane();
        if (next == twoPane && newConfig.screenWidthDp == lastWidthDp
                && newConfig.screenHeightDp == lastHeightDp) {
            return;
        }
        twoPane = next;
        build();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private void build() {
        token++;
        if (root != null) {
            root.removeAllViews();
        } else {
            root = new FrameLayout(this);
            setContentView(root);
        }
        root.setBackground(null);

        Configuration config = getResources().getConfiguration();
        lastWidthDp = config.screenWidthDp;
        lastHeightDp = config.screenHeightDp;

        int top = inset("status_bar_height", 24);
        int bottom = inset("navigation_bar_height", 48);

        // Layer 0 is the sleeve, blurred past recognition. Layer 1 keeps white
        // type legible on top of it. Everything else floats above both.
        root.addView(buildBackdrop(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, top, 0, bottom);
        root.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        body.addView(buildTopBar());

        FrameLayout host = new FrameLayout(this);
        body.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View contentView = twoPane ? buildTwoPane() : buildCompact();
        host.addView(contentView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        lyrics = Lyrics.EMPTY;
        lastMediaId = Long.MIN_VALUE;
        refresh();
    }

    // -------------------------------------------------------------- backdrop

    /**
     * A flat tonal wash, no photograph.
     *
     * <p>The sleeve used to be scaled to 48 px and blown back up behind the
     * whole screen. At 2K that is not a backdrop, it is a smudge: every edge
     * turns into a brown cloud and white type has to fight it. The dark M3
     * ladder is already the right surface for this page, so the backdrop is
     * two stops of it plus one breath of the accent at the very top, where the
     * tabs sit.</p>
     */
    private View buildBackdrop() {
        FrameLayout layer = new FrameLayout(this);

        View base = new View(this);
        base.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{
                        M3.blend(scheme.surfaceContainerHigh, COLOR_BG_BOTTOM, 0.55f),
                        COLOR_BG_BOTTOM,
                        0xFF07070A
                }));
        layer.addView(base, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View glow = new View(this);
        glow.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{M3.withAlpha(COLOR_PRIMARY, 0.12f), 0x00000000, 0x00000000}));
        layer.addView(glow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return layer;
    }


    // --------------------------------------------------------------- top bar

    private View buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        ImageView back = icon("mv_ic_expand", 0xFFFFFFFF);
        back.setContentDescription("收起");
        back.setPadding(dp(12), dp(12), dp(12), dp(12));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close();
            }
        });
        FrameLayout.LayoutParams backParams = new FrameLayout.LayoutParams(dp(48), dp(48));
        backParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        backParams.leftMargin = dp(4);
        bar.addView(back, backParams);

        // Tabs beat a centred "Now playing" label: they say what the pane on
        // the right is, and give the empty half of the header a job.
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setGravity(Gravity.CENTER);
        tabLyric = tabCell("歌词", true);
        tabRecommend = tabCell("推荐", false);
        tabs.addView(tabLyric, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tabs.addView(tabRecommend, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams tabsParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabsParams.gravity = Gravity.CENTER;
        bar.addView(tabs, tabsParams);

        ImageView more = icon("mv_ic_more", 0xFFFFFFFF);
        more.setContentDescription("更多");
        more.setPadding(dp(12), dp(12), dp(12), dp(12));
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMoreSheet();
            }
        });
        FrameLayout.LayoutParams moreParams = new FrameLayout.LayoutParams(dp(48), dp(48));
        moreParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        moreParams.rightMargin = dp(4);
        bar.addView(more, moreParams);
        return bar;
    }

    private TabCell tabCell(String label, boolean selected) {
        TabCell cell = new TabCell(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(18), dp(8), dp(18), dp(6));
        cell.setMinimumWidth(dp(88));

        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(15f);
        text.setGravity(Gravity.CENTER);
        cell.addView(text);

        View bar = new View(this);
        bar.setBackground(rounded(0xFFFFFFFF, 1.5f));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(dp(20), dp(2));
        barParams.topMargin = dp(7);
        barParams.gravity = Gravity.CENTER_HORIZONTAL;
        cell.addView(bar, barParams);

        cell.label = text;
        cell.bar = bar;
        cell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(v == tabLyric);
            }
        });
        paintTab(cell, selected);
        return cell;
    }

    private void paintTab(TabCell cell, boolean selected) {
        cell.label.setTextColor(selected ? 0xFFFFFFFF : 0x8CFFFFFF);
        cell.label.setTypeface(Typeface.create("sans-serif",
                selected ? Typeface.BOLD : Typeface.NORMAL));
        cell.bar.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
    }

    private void switchTab(boolean lyric) {
        lyricTab = lyric;
        paintTab(tabLyric, lyric);
        paintTab(tabRecommend, !lyric);
        if (lyricCard != null) {
            lyricCard.setVisibility(lyric ? View.VISIBLE : View.GONE);
        }
        if (recommendPane != null) {
            if (!lyric) {
                rebuildRecommend();
            }
            recommendPane.setVisibility(lyric ? View.GONE : View.VISIBLE);
        }
        if (lyric) {
            updateLyric(Bridge.state().position);
        }
    }

    // --------------------------------------------------------------- layouts

    private View buildCompact() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(24), dp(6), dp(24), dp(10));
        columnWidthDp = Math.min(getResources().getConfiguration().screenWidthDp,
                COMPACT_MAX_WIDTH_DP) - 48;

        if (contentHeightDp() >= 520) {
            column.addView(buildArt(true, 0));
        }
        column.addView(buildTextBlock());

        FrameLayout stack = new FrameLayout(this);
        stack.setMinimumHeight(dp(120));
        column.addView(stack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        stack.addView(buildLyricCard(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stack.addView(buildRecommend(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        recommendPane.setVisibility(View.GONE);

        column.addView(buildSeek());
        column.addView(buildTransport());
        column.addView(buildSecondary());
        return column;
    }

    private View buildTwoPane() {
        LinearLayout panes = new LinearLayout(this);
        panes.setOrientation(LinearLayout.HORIZONTAL);
        panes.setWeightSum(10f);
        panes.setPadding(dp(40), dp(2), dp(40), dp(18));

        int screenW = getResources().getConfiguration().screenWidthDp;
        columnWidthDp = Math.max(200, (int) ((screenW - 80) * 0.4f));

        // 40 : 60 — the left column owns the song, the right one owns the
        // words. The sleeve sits at the top of its column and the transport is
        // pinned to the bottom; the single flexible gap between them absorbs
        // whatever height the window has, instead of leaving dead space above
        // and below a centred block.
        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setVerticalScrollBarEnabled(false);
        leftScroll.setFillViewport(true);
        leftScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        panes.addView(leftScroll, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 4f));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        leftScroll.addView(left, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout right = new FrameLayout(this);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 6f);
        rightParams.leftMargin = dp(28);
        panes.addView(right, rightParams);

        left.addView(buildArt(false, 0));
        left.addView(buildTextBlock());
        left.addView(spacer(1f));
        left.addView(buildSeek());
        left.addView(buildTransport());
        left.addView(buildSecondary());
        if (contentHeightDp() >= 560) {
            left.addView(buildVolume());
        }

        right.addView(buildLyricCard(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        right.addView(buildRecommend(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        recommendPane.setVisibility(View.GONE);
        return panes;
    }

    /**
     * Height the panes can actually use, in dp.
     *
     * <p>screenHeightDp still counts the system bars, and the top bar sits
     * inside {@code body}, so every budget on this screen has to subtract all
     * three. Getting this wrong is what shrank the sleeve to its 110dp floor on
     * a 640dp-tall tablet.</p>
     */
    private int contentHeightDp() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int top = inset("status_bar_height", 24);
        int bottom = inset("navigation_bar_height", 48);
        int px = dm.heightPixels - top - bottom - dp(56);
        return Math.round(Math.max(0, px) / dm.density);
    }

    /** A zero-height row that takes a share of the leftover space. */
    private View spacer(float weight) {
        View view = new View(this);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, weight));
        return view;
    }


    // --------------------------------------------------------------- artwork

    private View buildArt(boolean fluid, int sizeDp) {
        artHolder = new LinearLayout(this);
        artHolder.setGravity(Gravity.CENTER_HORIZONTAL);
        artHolder.setClipChildren(false);
        artHolder.setClipToPadding(false);
        LinearLayout.LayoutParams holderParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        holderParams.topMargin = dp(8);
        artHolder.setLayoutParams(holderParams);

        SquareImage art = new SquareImage(this);
        artView = art;
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackground(rounded(COLOR_SURFACE_HIGH, M3.R_LG));
        art.setClipToOutline(true);
        // The sleeve is the only element allowed to cast a shadow; it is what
        // makes it read as a physical card instead of a flat square.
        art.setElevation(dp(10));
        art.setImageResource(res("mv_ic_music"));
        art.setColorFilter(COLOR_ON_LOW);

        if (fluid) {
            // Compact (portrait): wide, but capped so the lyric pane below it
            // still gets real estate, and leaving room for title + controls.
            int byWidth = Math.max(140, columnWidthDp);
            int side = dp(Math.max(140, Math.min(Math.min(byWidth, 380),
                    contentHeightDp() - 470)));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(side, side);
            params.gravity = Gravity.CENTER_HORIZONTAL;
            artHolder.addView(art, params);
        } else {
            // Two-pane: the sleeve may use whatever the control stack below it
            // does not need. 360dp covers title + timeline + a real 68dp
            // transport row + actions + volume + margins, measured on the
            // tablet (652dp of usable height, 320dp of controls).
            int byHeight = contentHeightDp() - 360;
            int byWidth = (int) (columnWidthDp * 0.80f);
            int side = Math.max(dp(120), Math.min(dp(Math.max(120, byHeight)),
                    dp(Math.max(120, byWidth))));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(side, side);
            params.gravity = Gravity.CENTER_HORIZONTAL;
            artHolder.addView(art, params);
        }

        return artHolder;
    }

    private View buildTextBlock() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(twoPane ? 12 : 20);
        block.setLayoutParams(params);

        titleView = new TextView(this);
        titleView.setTextColor(COLOR_ON);
        titleView.setTextSize(twoPane ? M3.T_HEAD_S : M3.T_TITLE_L);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(twoPane ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        block.addView(titleView);

        artistView = new TextView(this);
        artistView.setTextColor(COLOR_ON_MEDIUM);
        artistView.setTextSize(M3.T_TITLE_M);
        artistView.setMaxLines(1);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setGravity(twoPane ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        artistParams.topMargin = dp(twoPane ? 6 : 4);
        block.addView(artistView, artistParams);
        return block;
    }

    private View buildLyricCard() {
        lyricCard = new LinearLayout(this);
        lyricCard.setOrientation(LinearLayout.VERTICAL);

        lyricView = new LyricView(this);
        lyricView.setLineColor(0xFFFFFFFF);
        lyricView.setTextScale(prefSubtitleSize() / 15f);
        lyricView.setOnLineTap(new LyricView.OnLineTap() {
            @Override
            public void onLineTap(long atMs, int index) {
                Bridge.seekTo(atMs);
                handler.postDelayed(ticker, 150L);
            }
        });
        lyricCard.addView(lyricView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return lyricCard;
    }

    /** The "recommend" tab: what plays next, tapped straight into the queue. */
    private View buildRecommend() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        recommendPane = pane;

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(8), 0, dp(8));
        pane.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        recommendList = new LinearLayout(this);
        recommendList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(recommendList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuildRecommend();
        return recommendPane;
    }

    private void rebuildRecommend() {
        if (recommendList == null) {
            return;
        }
        recommendList.removeAllViews();
        ExoPlayer player = VideoHook.player();
        int count = player == null ? 0 : player.getMediaItemCount();
        int active = player == null ? -1 : player.getCurrentMediaItemIndex();

        if (count == 0) {
            TextView empty = new TextView(this);
            empty.setText("队列是空的");
            empty.setTextSize(15f);
            empty.setTextColor(0x66FFFFFF);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(40), 0, 0);
            recommendList.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (int i = 0; i < count; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(6), dp(11), dp(6), dp(11));
            row.setBackground(M3.rippleTransparent(this, 0xFFFFFFFF, M3.R_MD));

            TextView label = new TextView(this);
            label.setText(queueTitle(player, i));
            label.setTextSize(15f);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(i == active ? COLOR_ACCENT : 0xE6FFFFFF);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (i == active) {
                TextView tag = new TextView(this);
                tag.setText("播放中");
                tag.setTextSize(11f);
                tag.setTextColor(COLOR_ACCENT);
                row.addView(tag);
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Bridge.seekToQueueItem(index);
                    handler.postDelayed(ticker, 150L);
                    rebuildRecommend();
                }
            });
            recommendList.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private float prefSubtitleSize() {
        int size = Prefs.subtitleSize();
        return size == 0 ? 13f : (size == 2 ? 17f : 15f);
    }

    private View buildSeek() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(twoPane ? 10 : 14);
        block.setLayoutParams(params);

        // A hand-drawn rail, not a SeekBar: the themed progress drawable this
        // replaced collapsed to zero height on a 2K panel and left the handle
        // floating on its own.
        seek = new RailBar(this);
        seek.setMax(1000);
        seek.setTrackColor(M3.withAlpha(0xFFFFFFFF, 0.22f));
        seek.setFillColor(0xFFFFFFFF);
        seek.setThumbColor(0xFFFFFFFF);
        seek.setBarHeightDp(4f);
        seek.setThumbRadiusDp(7f);
        seek.setOnChange(new RailBar.OnChange() {
            @Override
            public void onProgress(RailBar bar, int progress, boolean fromUser) {
                if (!fromUser || duration <= 0) {
                    return;
                }
                dragging = true;
                if (elapsedView != null) {
                    elapsedView.setText(format(duration * progress / 1000L));
                }
            }
        });
        seek.setOnDone(new RailBar.OnDone() {
            @Override
            public void onProgress(RailBar bar, int progress) {
                dragging = false;
                if (duration > 0) {
                    Bridge.seekTo(duration * progress / 1000L);
                }
                handler.postDelayed(ticker, 150L);
            }
        });
        block.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setPadding(dp(7), 0, dp(7), 0);
        elapsedView = new TextView(this);
        elapsedView.setText("0:00");
        elapsedView.setTextColor(COLOR_ON_MEDIUM);
        elapsedView.setTextSize(M3.T_LABEL_M);
        times.addView(elapsedView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        totalView = new TextView(this);
        totalView.setText("0:00");
        totalView.setTextColor(COLOR_ON_MEDIUM);
        totalView.setTextSize(M3.T_LABEL_M);
        totalView.setGravity(Gravity.END);
        times.addView(totalView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        block.addView(times);
        return block;
    }


    private View buildTransport() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(twoPane ? 6 : 8);
        row.setLayoutParams(params);

        // The play button leads, but only by a step: 56dp against 46dp skips.
        // The previous 68dp disc with a 30dp glyph read as a floating badge on
        // a 640dp-tall window, well away from the 24dp toggles either side.
        boolean roomy = columnWidthDp >= 420;
        int main = roomy ? 68 : 56;
        int step = roomy ? 56 : 46;
        int side = roomy ? 40 : 36;
        int inner = roomy ? 10 : 6;

        modeBtn = transportIcon("mv_ic_order", "播放模式", side, 22, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleMode();
            }
        });
        row.addView(cell(modeBtn, side, 2));

        ImageView prev = transportIcon("mv_ic_prev", "上一首", step,
                roomy ? 26 : 22, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.previous();
                handler.postDelayed(ticker, 150L);
            }
        });
        row.addView(cell(prev, step, roomy ? 4 : 2));

        row.addView(cell(buildPlayButton(main), main, inner));

        ImageView next = transportIcon("mv_ic_next", "下一首", step,
                roomy ? 26 : 22, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.next();
                handler.postDelayed(ticker, 150L);
            }
        });
        row.addView(cell(next, step, roomy ? 4 : 2));

        queueBtn = transportIcon("mv_ic_queue", "播放队列", side, 22, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showQueueSheet();
            }
        });
        row.addView(cell(queueBtn, side, 2));
        return row;
    }

    private View buildPlayButton(int size) {
        FrameLayout holder = new FrameLayout(this);
        GradientDrawable filled = new GradientDrawable();
        filled.setShape(GradientDrawable.OVAL);
        filled.setColor(COLOR_PRIMARY);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        holder.setBackground(new RippleDrawable(
                android.content.res.ColorStateList.valueOf(M3.withAlpha(scheme.onSurface, 0.12f)), filled, mask));

        playBtn = new ImageView(this);
        playBtn.setImageResource(res("mv_ic_play"));
        playBtn.setColorFilter(scheme.onPrimary);
        int glyph = size >= 68 ? 30 : (size >= 56 ? 26 : 22);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(dp(glyph), dp(glyph));
        iconParams.gravity = Gravity.CENTER;
        holder.addView(playBtn, iconParams);

        holder.setContentDescription("播放或暂停");
        holder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.toggle();
                handler.postDelayed(ticker, 150L);
            }
        });
        return holder;
    }

    private View buildSecondary() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        // Four actions, not four corners: the row is capped so the icons stay
        // a group. Stretched across the whole 40% column they drifted apart and
        // each one looked lost.
        LinearLayout.LayoutParams params;
        if (twoPane) {
            params = new LinearLayout.LayoutParams(
                    dp(Math.min(columnWidthDp, 304)), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.gravity = Gravity.CENTER_HORIZONTAL;
        } else {
            params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        params.topMargin = dp(twoPane ? 6 : 4);
        row.setLayoutParams(params);

        int cellWidth = columnWidthDp >= 420 ? 72 : 0;

        favButton = labelled("mv_ic_heart", "收藏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long id = Bridge.state().mediaId;
                if (id <= 0) {
                    toast("还没有播放歌曲");
                    return;
                }
                boolean now = Bridge.toggleFavorite(id);
                toast(now ? "已收藏" : "已取消收藏");
                refresh();
            }
        });
        row.addView(favButton, cellWidth > 0
                ? new LinearLayout.LayoutParams(dp(cellWidth), ViewGroup.LayoutParams.WRAP_CONTENT)
                : weight());

        Labelled playlist = labelled("mv_ic_add", "歌单", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPlaylistSheet();
            }
        });
        row.addView(playlist, cellWidth > 0
                ? new LinearLayout.LayoutParams(dp(cellWidth), ViewGroup.LayoutParams.WRAP_CONTENT)
                : weight());

        timerButton = labelled("mv_ic_timer", "定时", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTimerSheet();
            }
        });
        row.addView(timerButton, cellWidth > 0
                ? new LinearLayout.LayoutParams(dp(cellWidth), ViewGroup.LayoutParams.WRAP_CONTENT)
                : weight());

        speedButton = labelled("mv_ic_speed", "倍速", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSpeedSheet();
            }
        });
        row.addView(speedButton, cellWidth > 0
                ? new LinearLayout.LayoutParams(dp(cellWidth), ViewGroup.LayoutParams.WRAP_CONTENT)
                : weight());
        return row;
    }

    private View buildVolume() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                twoPane ? dp(Math.min(360, columnWidthDp))
                        : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        params.topMargin = dp(twoPane ? 8 : 12);
        params.bottomMargin = dp(twoPane ? 0 : 12);
        row.setLayoutParams(params);
        row.setPadding(dp(4), 0, dp(4), 0);

        ImageView icon = icon("mv_ic_volume", COLOR_ON_MEDIUM);
        row.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        volumeSeek = new RailBar(this);
        volumeSeek.setMax(100);
        volumeSeek.setTrackColor(M3.withAlpha(0xFFFFFFFF, 0.18f));
        volumeSeek.setFillColor(M3.withAlpha(0xFFFFFFFF, 0.72f));
        volumeSeek.setThumbColor(0xFFFFFFFF);
        volumeSeek.setBarHeightDp(3f);
        volumeSeek.setThumbRadiusDp(5.5f);
        volumeSeek.setOnChange(new RailBar.OnChange() {
            @Override
            public void onProgress(RailBar bar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                volumeDragging = true;
                AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (audio == null) {
                    return;
                }
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, max * progress / 100, 0);
            }
        });
        volumeSeek.setOnDone(new RailBar.OnDone() {
            @Override
            public void onProgress(RailBar bar, int progress) {
                volumeDragging = false;
            }
        });
        row.addView(volumeSeek, new LinearLayout.LayoutParams(0, dp(26), 1f));
        return row;
    }

    private View buildQueueCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        // Translucent so the sleeve reads through the queue, like a sheet
        // laid over the backdrop rather than a second window.
        card.setBackground(rounded(M3.withAlpha(COLOR_SURFACE, 0.62f), M3.R_LG));
        card.setPadding(dp(8), dp(4), dp(8), dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(twoPane ? 12 : 4);
        params.bottomMargin = dp(twoPane ? 0 : 20);
        card.setLayoutParams(params);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), dp(8), dp(4), dp(4));
        card.addView(head);

        queueHeader = new TextView(this);
        queueHeader.setText("播放队列");
        queueHeader.setTextColor(COLOR_ON);
        queueHeader.setTextSize(M3.T_TITLE_M);
        queueHeader.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        queueHeader.setSingleLine(true);
        queueHeader.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(queueHeader, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView all = M3.text(this, scheme, "全部", M3.T_LABEL_M, scheme.primary);
        all.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        all.setGravity(Gravity.CENTER);
        all.setMinWidth(dp(56));
        all.setMinHeight(dp(36));
        all.setBackground(M3.rippleTransparent(this, scheme.primary, M3.R_FULL));
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showQueueSheet();
            }
        });
        head.addView(all);

        queueList = new LinearLayout(this);
        queueList.setOrientation(LinearLayout.VERTICAL);
        card.addView(queueList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    // ---------------------------------------------------------------- ticker

    private void refresh() {
        if (isFinishing() || token == 0) {
            return;
        }
        Bridge.State state = Bridge.state();
        boolean hasTrack = state.mediaId > 0;

        if (titleView != null) {
            titleView.setText(hasTrack && !isBlank(state.title) ? state.title : "未在播放");
        }
        if (artistView != null) {
            StringBuilder meta = new StringBuilder();
            if (!isBlank(state.artist)) {
                meta.append(state.artist);
            }
            if (!isBlank(state.album) && !state.album.equals(state.artist)) {
                if (meta.length() > 0) {
                    meta.append(" · ");
                }
                meta.append(state.album);
            }
            artistView.setText(meta.length() == 0 ? "未知艺术家" : meta.toString());
        }
        if (playBtn != null) {
            playBtn.setImageResource(res(state.playing ? "mv_ic_pause" : "mv_ic_play"));
        }
        duration = Math.max(0L, state.duration);
        if (totalView != null) {
            totalView.setText(format(duration));
        }
        if (seek != null) {
            if (!dragging) {
                int progress = duration > 0
                        ? (int) Math.min(1000L, Math.max(0L, state.position * 1000L / duration))
                        : 0;
                seek.setProgress(progress);
                if (elapsedView != null) {
                    elapsedView.setText(format(state.position));
                }
            }
        }
        if (favButton != null) {
            boolean favorite = hasTrack && Bridge.isFavorite(state.mediaId);
            favButton.icon.setImageResource(res(favorite ? "mv_ic_heart_on" : "mv_ic_heart"));
            favButton.icon.setColorFilter(favorite ? COLOR_ACCENT : COLOR_ON_MEDIUM);
        }
        updateModeIcon(state);
        updateVolume();
        updateSleep();

        String uri = currentUri();
        if (uri != null && VideoHook.isVideoUri(uri)) {
            lastMediaId = state.mediaId;
            finish();
            return;
        }
        if (state.mediaId != lastMediaId) {
            lastMediaId = state.mediaId;
            loadArtwork(state.albumId);
            loadLyrics();
            rebuildQueueRows();
        }
        updateLyric(state.position);
    }

    private void updateModeIcon(Bridge.State state) {
        int mode = modeOf(state);
        if (mode != lastMode) {
            lastMode = mode;
        }
        if (modeBtn != null) {
            modeBtn.setImageResource(res(MODE_ICONS[mode]));
            modeBtn.setColorFilter(mode == 0 ? COLOR_ON_MEDIUM : COLOR_ACCENT);
        }
    }

    /** Bridge reports the enum ordinal: 0 = off, 1 = all, 2 = one. */
    private int modeOf(Bridge.State state) {
        if (state.shuffle) {
            return 3;
        }
        if (state.repeat == 1) {
            return 1;
        }
        return state.repeat == 2 ? 2 : 0;
    }

    private void updateVolume() {
        if (volumeSeek == null || volumeDragging) {
            return;
        }
        AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        volumeSeek.setProgress(max > 0 ? current * 100 / max : 0);
    }

    private void updateSleep() {
        if (timerButton == null) {
            return;
        }
        if (sleepAt <= 0) {
            timerButton.icon.setColorFilter(COLOR_ON_MEDIUM);
            return;
        }
        if (sleepAt - System.currentTimeMillis() <= 0) {
            sleepAt = 0;
            sleepMinutes = 0;
            timerButton.icon.setColorFilter(COLOR_ON_MEDIUM);
            Bridge.toggle();
            toast("定时关闭：已暂停播放");
            return;
        }
        timerButton.icon.setColorFilter(COLOR_ACCENT);
    }

    // ---------------------------------------------------------------- lyrics

    private void loadLyrics() {
        if (lyricCard == null) {
            return;
        }
        if (!Prefs.subtitle()) {
            showLyricHint("歌词已关闭", "在播放页的更多菜单里重新开启");
            return;
        }
        String uri = currentUri();
        if (uri == null) {
            showLyricHint("暂无歌词", "播放歌曲后可显示歌词");
            return;
        }
        final String source = uri;
        final int ticket = token;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Lyrics loaded = Lyrics.load(PlayerActivity.this, source);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (ticket != token || isFinishing()) {
                            return;
                        }
                        lyrics = loaded;
                        if (lyricView != null) {
                            lyricView.setLyrics(loaded);
                        }
                        if (!loaded.hasText()) {
                            showLyricHint("暂无歌词", "在歌曲旁放同名 .lrc 文件即可显示");
                        } else {
                            updateLyric(Bridge.state().position);
                        }
                    }
                });
            }
        }).start();
    }

    private String currentUri() {
        ExoPlayer player = VideoHook.player();
        if (player == null) {
            return null;
        }
        try {
            MediaItem item = player.getCurrentMediaItem();
            if (item != null && item.localConfiguration != null
                    && item.localConfiguration.uri != null) {
                return item.localConfiguration.uri.toString();
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private void showLyricHint(String main, String next) {
        if (lyricView == null) {
            return;
        }
        lyricView.setEmptyHint(main, next);
    }

    private void updateLyric(long position) {
        if (lyricView == null || lyricCard == null || lyricCard.getVisibility() != View.VISIBLE) {
            return;
        }
        if (!lyrics.hasText()) {
            return;
        }
        lyricView.setPosition(position);
    }

    // ---------------------------------------------------------------- artwork

    private void loadArtwork(long albumId) {
        if (artView == null) {
            return;
        }
        artView.setColorFilter(null);
        boolean loaded = false;
        if (albumId > 0) {
            try {
                artView.setImageURI(Bridge.artwork(albumId));
                loaded = artView.getDrawable() != null;
            } catch (Throwable ignored) {
                loaded = false;
            }
        }
        if (!loaded) {
            artView.setImageResource(res("mv_ic_music"));
            artView.setColorFilter(COLOR_ON_LOW);
        }
    }

    // ----------------------------------------------------------------- queue

    private void rebuildQueueRows() {
        ExoPlayer player = VideoHook.player();
        int count = player == null ? 0 : player.getMediaItemCount();
        int index = player == null ? -1 : player.getCurrentMediaItemIndex();
        if (queueHeader != null) {
            queueHeader.setText(count == 0 ? "播放队列" : "播放队列 · " + count + " 首");
        }
        if (queueList == null) {
            return;
        }
        queueList.removeAllViews();
        if (count == 0) {
            TextView empty = new TextView(this);
            empty.setText("队列是空的");
            empty.setTextColor(COLOR_ON_LOW);
            empty.setTextSize(M3.T_BODY_M);
            empty.setPadding(dp(12), dp(8), dp(12), dp(12));
            queueList.addView(empty);
            return;
        }
        // Row budget from the window height: a 720dp-tall tablet fits four,
        // a 1200dp one six. Anything longer is one tap away in the sheet.
        int limit = Math.min(count, queueRowLimit());
        for (int i = 0; i < limit; i++) {
            View row = queueRow(i, index, player);
            if (i > 0) {
                queueList.addView(ListRow.divider(this, scheme));
            }
            queueList.addView(row);
        }
    }

    private View queueRow(int position, int current, ExoPlayer player) {
        boolean playing = position == current;
        ListRow.Item item = ListRow.indexed(this, scheme, position + 1,
                queueTitle(player, position), playing ? "播放中" : null);
        ListRow.setPlaying(item, scheme, playing);
        item.root.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S1), dp(M3.S1));
        item.root.setMinimumHeight(dp(56));
        if (playing) {
            // One step of primary over the panel, the M3 selected-list recipe,
            // instead of a solid block that fights the artwork for attention.
            item.root.setBackground(M3.ripple(this, M3.withAlpha(scheme.primary, 0.14f),
                    scheme.onSurface, M3.R_SM));
        }

        final int target = position;
        item.root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.seekToQueueItem(target);
                handler.postDelayed(ticker, 150L);
            }
        });
        return item.root;
    }

    private int queueRowLimit() {
        int height = getResources().getDisplayMetrics().heightPixels;
        int rows = (int) ((height * (twoPane ? 0.32f : 0.30f)) / dp(56));
        return Math.max(3, Math.min(6, rows));
    }

    private String queueTitle(ExoPlayer player, int position) {
        if (player == null) {
            return "第 " + (position + 1) + " 项";
        }
        try {
            MediaItem item = player.getMediaItemAt(position);
            if (item != null && item.mediaMetadata != null && item.mediaMetadata.title != null) {
                String title = item.mediaMetadata.title.toString().trim();
                if (!title.isEmpty()) {
                    return title;
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return "第 " + (position + 1) + " 项";
    }

    private final class QueueAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            ExoPlayer player = VideoHook.player();
            return player == null ? 0 : player.getMediaItemCount();
        }

        @Override
        public Object getItem(int position) {
            return null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ExoPlayer player = VideoHook.player();
            int current = player == null ? -1 : player.getCurrentMediaItemIndex();
            return queueRow(position, current, player);
        }
    }

    // ----------------------------------------------------------------- modes

    private void cycleMode() {
        int next = (modeOf(Bridge.state()) + 1) % 4;
        Bridge.applyMode(next);
        Prefs.setPlayMode(next);
        toast(MODE_NAMES[next]);
        refresh();
    }

    // ----------------------------------------------------------------- sheets

    private void showQueueSheet() {
        final android.app.Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetCard(outer);
        ExoPlayer player = VideoHook.player();
        int count = player == null ? 0 : player.getMediaItemCount();
        sheetTitle(card, "播放队列 · 共 " + count + " 首");

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int current = player == null ? -1 : player.getCurrentMediaItemIndex();
        for (int i = 0; i < count; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(12), dp(20), dp(12));
            row.setBackgroundResource(selectableBackground());

            TextView number = new TextView(this);
            number.setText(String.valueOf(i + 1));
            number.setTextSize(M3.T_LABEL_S);
            number.setTextColor(i == current ? COLOR_ACCENT : COLOR_ON_LOW);
            number.setWidth(dp(28));
            row.addView(number);

            TextView label = new TextView(this);
            label.setText(queueTitle(player, i));
            label.setTextSize(M3.T_BODY_M);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(i == current ? COLOR_ACCENT : COLOR_ON);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (i == current) {
                TextView tag = new TextView(this);
                tag.setText("播放中");
                tag.setTextSize(M3.T_LABEL_S);
                tag.setTextColor(COLOR_ACCENT);
                row.addView(tag);
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Bridge.seekToQueueItem(index);
                    dialog.dismiss();
                    handler.postDelayed(ticker, 150L);
                }
            });
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        int listHeight = Math.min(dp(400),
                Math.max(dp(160), getResources().getDisplayMetrics().heightPixels * 45 / 100));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

        addCancelCard(outer, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void showSpeedSheet() {
        final android.app.Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetCard(outer);
        sheetTitle(card, "播放速度");

        android.widget.HorizontalScrollView scroller =
                new android.widget.HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(16), 0, dp(16), dp(4));
        scroller.addView(chips);

        float active = Prefs.speed();
        for (int i = 0; i < SPEEDS.length; i++) {
            final float speed = SPEEDS[i];
            boolean selected = Math.abs(speed - active) < 0.001f;
            TextView chip = new TextView(this);
            chip.setText(SPEED_LABELS[i]);
            chip.setTextSize(M3.T_BODY_M);
            chip.setTextColor(selected ? COLOR_ACCENT : COLOR_ON);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(pill(selected
                ? M3.withAlpha(scheme.primary, 0.20f)
                : M3.withAlpha(scheme.onSurface, 0.10f), M3.R_MD));
            chip.setPadding(dp(16), dp(8), dp(16), dp(8));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    applySpeed(speed);
                }
            });
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipParams.rightMargin = dp(8);
            chips.addView(chip, chipParams);
        }
        card.addView(scroller, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addCancelCard(outer, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void applySpeed(float speed) {
        Prefs.setSpeed(speed);
        ExoPlayer player = VideoHook.player();
        if (player != null) {
            try {
                player.setPlaybackSpeed(speed);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        toast("播放速度 " + label(speed));
        if (speedButton != null) {
            speedButton.icon.setColorFilter(Math.abs(speed - 1f) < 0.001f
                    ? COLOR_ON_MEDIUM : COLOR_ACCENT);
        }
    }

    private String label(float speed) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.001f) {
                return SPEED_LABELS[i];
            }
        }
        return String.format(Locale.US, "%.2fx", speed);
    }

    private void showTimerSheet() {
        final android.app.Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetCard(outer);
        sheetTitle(card, sleepAt > 0
                ? "定时关闭 · 剩余 " + Math.max(1, (sleepAt - System.currentTimeMillis()) / 60000L) + " 分钟"
                : "定时关闭");
        for (int i = 0; i < SLEEP_OPTIONS.length; i++) {
            final int minutes = SLEEP_OPTIONS[i];
            boolean active = minutes > 0 && minutes == sleepMinutes && sleepAt > 0;
            TextView row = sheetRow(minutes == 0 ? "关闭定时" : minutes + " 分钟后暂停", active,
                    new Runnable() {
                        @Override
                        public void run() {
                            dialog.dismiss();
                            applySleep(minutes);
                        }
                    });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        }
        addCancelCard(outer, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void applySleep(int minutes) {
        sleepMinutes = minutes;
        if (minutes <= 0) {
            sleepAt = 0;
            toast("已取消定时关闭");
        } else {
            sleepAt = System.currentTimeMillis() + minutes * 60000L;
            toast(minutes + " 分钟后暂停播放");
        }
        updateSleep();
    }

    private void showPlaylistSheet() {
        final long trackId = Bridge.state().mediaId;
        if (trackId <= 0) {
            toast("还没有播放歌曲");
            return;
        }
        final android.app.Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetCard(outer);
        sheetTitle(card, "加入歌单");

        List<Bridge.PlaylistInfo> playlists = Bridge.playlists();
        for (final Bridge.PlaylistInfo info : playlists) {
            TextView row = sheetRow(info.name + "  ·  " + info.count() + " 首", false,
                    new Runnable() {
                        @Override
                        public void run() {
                            boolean ok = Bridge.addToPlaylist(info.id, trackId);
                            dialog.dismiss();
                            toast(ok ? "已加入「" + info.name + "」" : "加入失败");
                        }
                    });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        }
        if (playlists.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有歌单");
            empty.setTextColor(COLOR_ON_LOW);
            empty.setTextSize(M3.T_BODY_M);
            empty.setPadding(dp(20), dp(4), dp(20), dp(12));
            card.addView(empty);
        }

        TextView create = sheetRow("＋ 新建歌单", false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
                promptCreatePlaylist();
            }
        });
        card.addView(create, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        addCancelCard(outer, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void promptCreatePlaylist() {
        final android.app.Dialog dialog = new android.app.Dialog(this,
                android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                restoreSystemBars();
            }
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.6f);
        }
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        outer.setPadding(dp(24), 0, dp(24), 0);
        LinearLayout card = sheetBody();
        card.setPadding(dp(20), dp(16), dp(20), dp(8));
        outer.addView(card, new LinearLayout.LayoutParams(
                dp(sheetWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView heading = new TextView(this);
        heading.setText("新建歌单");
        heading.setTextColor(COLOR_ON);
        heading.setTextSize(M3.T_TITLE_M);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(heading);

        final EditText input = new EditText(this);
        input.setHint("歌单名称");
        input.setHintTextColor(M3.withAlpha(scheme.onSurface, 0.32f));
        input.setTextColor(COLOR_ON);
        input.setTextSize(M3.T_TITLE_M);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setBackground(pill(M3.withAlpha(scheme.onSurface, 0.12f), M3.R_XS));
        input.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = dp(12);
        card.addView(input, inputParams);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(8), 0, dp(4));
        card.addView(buttons);

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextColor(COLOR_ON_MEDIUM);
        cancel.setTextSize(M3.T_BODY_M);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setBackgroundResource(selectableBackground());
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        buttons.addView(cancel);

        TextView save = new TextView(this);
        save.setText("创建并加入");
        save.setTextColor(COLOR_ACCENT);
        save.setTextSize(M3.T_BODY_M);
        save.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        save.setPadding(dp(16), dp(8), dp(16), dp(8));
        save.setBackgroundResource(selectableBackground());
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) {
                    toast("请输入歌单名称");
                    return;
                }
                Bridge.PlaylistInfo info = Bridge.createPlaylist(name);
                if (info == null) {
                    toast("创建失败");
                    return;
                }
                Bridge.addToPlaylist(info.id, Bridge.state().mediaId);
                dialog.dismiss();
                toast("已加入「" + name + "」");
            }
        });
        buttons.addView(save);

        dialog.setContentView(outer);
        dialog.show();
        Window shown = dialog.getWindow();
        if (shown != null) {
            shown.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            shown.setGravity(Gravity.CENTER);
        }
    }

    private void showMoreSheet() {
        final android.app.Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetCard(outer);
        sheetTitle(card, "更多");

        card.addView(menuRow("mv_ic_queue", "播放队列", null, true, false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
                showQueueSheet();
            }
        }), rowParams());

        boolean timerOn = sleepAt > 0;
        long left = timerOn ? Math.max(1L, (sleepAt - System.currentTimeMillis()) / 60000L) : 0L;
        card.addView(menuRow("mv_ic_timer", "定时关闭", timerOn ? left + " 分钟后" : "未开启",
                true, timerOn, new Runnable() {
                    @Override
                    public void run() {
                        dialog.dismiss();
                        showTimerSheet();
                    }
                }), rowParams());

        card.addView(menuRow("mv_ic_speed", "播放速度", label(Prefs.speed()), true, false,
                new Runnable() {
                    @Override
                    public void run() {
                        dialog.dismiss();
                        showSpeedSheet();
                    }
                }), rowParams());

        sheetDivider(card);

        boolean subtitle = Prefs.subtitle();
        card.addView(menuRow("mv_ic_lyric", "歌词/字幕", subtitle ? "显示中" : "已隐藏", false,
                !subtitle, new Runnable() {
                    @Override
                    public void run() {
                        dialog.dismiss();
                        Prefs.setSubtitle(!Prefs.subtitle());
                        loadLyrics();
                    }
                }), rowParams());

        final String[] names = {"小", "标准", "大"};
        final int current = Math.max(0, Math.min(2, Prefs.subtitleSize()));
        card.addView(menuRow("mv_ic_cc", "字幕字号", names[current], false, false,
                new Runnable() {
                    @Override
                    public void run() {
                        dialog.dismiss();
                        int next = (Prefs.subtitleSize() + 1) % names.length;
                        Prefs.setSubtitleSize(next);
                        if (lyricView != null) {
                            lyricView.setTextScale(prefSubtitleSize() / 15f);
                        }
                        toast("字幕字号：" + names[next]);
                    }
                }), rowParams());

        sheetDivider(card);

        card.addView(menuRow("mv_ic_settings", "播放器设置", null, true, false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
                try {
                    startActivity(new Intent(PlayerActivity.this, SettingsActivity.class));
                } catch (Throwable ignored) {
                    toast("无法打开设置");
                }
            }
        }), rowParams());

        addCancelCard(outer, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    // ------------------------------------------------------------- primitives

    /** 48dp touch target with the shared circular state layer. */
    private ImageView icon(String name, int tint) {
        return M3.iconButton(this, scheme, res(name), null, tint);
    }

    /**
     * Transport glyph sized to its cell.
     *
     * <p>{@code iconButton} always renders a 24dp glyph inside a 48dp target.
     * The play row uses larger targets, and a 24dp icon floating in 72dp reads
     * as a hairline; the padding is recomputed so the glyph keeps the ratio the
     * M3 audio player spec expects (40dp play, 32dp skip, 24dp toggles).</p>
     */
    private ImageView transportIcon(String name, String description, int sizeDp, int glyphDp,
                                    View.OnClickListener click) {
        ImageView view = M3.iconButton(this, scheme, res(name), description, COLOR_ON_MEDIUM);
        int pad = Math.max(0, (dp(sizeDp) - dp(glyphDp)) / 2);
        view.setPadding(pad, pad, pad, pad);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        view.setOnClickListener(click);
        return view;
    }

    /** Icon plus a caption, so every secondary action reads the same way. */
    private Labelled labelled(String name, String text, View.OnClickListener click) {
        Labelled column = new Labelled(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setPadding(dp(4), dp(4), dp(4), dp(4));
        column.setMinimumHeight(dp(52));
        column.setBackgroundResource(selectableBackground());
        column.setOnClickListener(click);

        // A plain ImageView, not iconButton: iconButton pads 12dp on every
        // side for a 24dp glyph, which left barely 8dp of drawable inside a
        // 36dp box — the tiles read as specks next to the transport row.
        ImageView view = new ImageView(this);
        view.setImageResource(res(name));
        view.setColorFilter(COLOR_ON_MEDIUM);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        column.icon = view;
        column.addView(view, new LinearLayout.LayoutParams(dp(28), dp(28)));

        TextView caption = new TextView(this);
        caption.setText(text);
        caption.setTextColor(COLOR_ON_MEDIUM);
        caption.setTextSize(M3.T_LABEL_S);
        caption.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams captionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        captionParams.topMargin = dp(2);
        column.addView(caption, captionParams);
        column.setContentDescription(text);
        return column;
    }

    /** Square hit cell with a symmetric margin, so the row stays centred. */
    /**
     * A fixed square slot around one transport control.
     *
     * <p>{@code size} is dp, like every other dimension in this file, so it has
     * to be converted before it reaches LayoutParams. It used to be passed raw:
     * a "68dp" play button was laid out as 68 pixels, i.e. 25dp on this panel,
     * which is why the 30dp glyph inside it overflowed the disc and the whole
     * row reported 28dp instead of 76dp.</p>
     */
    private View cell(View inner, int size, int marginDp) {
        FrameLayout cell = new FrameLayout(this);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(size), dp(size));
        params.gravity = Gravity.CENTER;
        cell.addView(inner, params);
        cell.setLayoutParams(new LinearLayout.LayoutParams(
                dp(size) + dp(marginDp) * 2, ViewGroup.LayoutParams.WRAP_CONTENT));
        return cell;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        return M3.fill(this, color, radiusDp);
    }

    private GradientDrawable pill(int color, float radiusDp) {
        return rounded(color, radiusDp);
    }

    private int selectableBackground() {
        TypedValue value = new TypedValue();
        if (!getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, value, true)
                || value.resourceId == 0) {
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        }
        return value.resourceId;
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    private Drawable drawable(String name) {
        int id = res(name);
        if (id == 0) {
            return null;
        }
        try {
            return getResources().getDrawable(id, getTheme());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int anim(String name) {
        return getResources().getIdentifier(name, "anim", getPackageName());
    }

    private int res(String name) {
        return M3.drawableId(this, name);
    }

    private int inset(String name, int fallbackDp) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        if (id > 0) {
            int value = getResources().getDimensionPixelSize(id);
            if (value > 0) {
                return value;
            }
        }
        return dp(fallbackDp);
    }

    private void toast(String text) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String format(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long minutes = total / 60L;
        long seconds = total % 60L;
        if (minutes >= 60) {
            return String.format(Locale.US, "%d:%02d:%02d", minutes / 60, minutes % 60, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    // ---------------------------------------------------------------- dialogs

    private android.app.Dialog newSheet() {
        android.app.Dialog dialog = new android.app.Dialog(this,
                android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.6f);
            window.setGravity(Gravity.BOTTOM);
        }
        return dialog;
    }

    /**
     * Sheet width in dp.
     *
     * <p>These menus used to stretch the full window: on a 1000dp-wide tablet a
     * 48dp row with a 20dp left padding leaves the label stranded at the far
     * left of an almost empty slab. Capping the card keeps the rows a group and
     * matches the 420dp content column the rest of the app uses.</p>
     */
    private int sheetWidthDp() {
        int screen = getResources().getConfiguration().screenWidthDp;
        return Math.max(280, Math.min(420, screen - 48));
    }

    /** Bottom-anchored container: one column of cards, centred, 16dp off the edge. */
    private LinearLayout sheetOuter() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        outer.setPadding(dp(24), dp(16), dp(24), dp(16));
        return outer;
    }

    private LinearLayout sheetBody() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(COLOR_SURFACE_HIGH);
        background.setCornerRadius(dp(24));
        card.setBackground(background);
        card.setClipToOutline(true);
        card.setPadding(0, dp(6), 0, dp(6));
        return card;
    }

    /** Creates a card at {@link #sheetWidthDp()} and adds it to the sheet. */
    private LinearLayout sheetCard(LinearLayout outer) {
        LinearLayout card = sheetBody();
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(sheetWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        outer.addView(card, params);
        return card;
    }

    private void sheetTitle(LinearLayout card, String title) {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(M3.T_BODY_M);
        heading.setTextColor(COLOR_ON_MEDIUM);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(22), dp(14), dp(22), dp(8));
        card.addView(heading);
    }

    /** Full-width row parameters; every menu row is the same height. */
    private LinearLayout.LayoutParams rowParams() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
    }

    /** Hairline between two groups, inset so it never touches the card edge. */
    private void sheetDivider(LinearLayout card) {
        View line = new View(this);
        line.setBackgroundColor(COLOR_DIVIDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        params.leftMargin = dp(22);
        params.rightMargin = dp(22);
        params.topMargin = dp(2);
        params.bottomMargin = dp(2);
        card.addView(line, params);
    }

    /** Plain text row, kept for the option lists (timer, speed, playlists). */
    private TextView sheetRow(String text, boolean active, final Runnable action) {
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(M3.T_TITLE_M);
        row.setTextColor(active ? COLOR_ACCENT : COLOR_ON);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(22), 0, dp(18), 0);
        row.setBackgroundResource(selectableBackground());
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return row;
    }

    /**
     * Row with an icon, a label, an optional trailing value and an optional
     * chevron. The chevron means "opens another sheet"; the value is the
     * current state, which is why 字幕字号 no longer hides it inside the label.
     */
    private View menuRow(String icon, String title, String value, boolean chevron,
                         boolean active, final Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(22), 0, dp(16), 0);
        row.setBackgroundResource(selectableBackground());

        if (icon != null) {
            ImageView glyph = new ImageView(this);
            Drawable drawable = drawable(icon);
            if (drawable != null) {
                glyph.setImageDrawable(drawable);
                glyph.setColorFilter(active ? COLOR_ACCENT : COLOR_ON_MEDIUM);
            }
            row.addView(glyph, new LinearLayout.LayoutParams(dp(22), dp(22)));
        }

        TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(M3.T_TITLE_M);
        label.setTextColor(active ? COLOR_ACCENT : COLOR_ON);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelParams =
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (icon != null) {
            labelParams.leftMargin = dp(16);
        }
        row.addView(label, labelParams);

        if (value != null) {
            TextView hint = new TextView(this);
            hint.setText(value);
            hint.setTextSize(13f);
            hint.setSingleLine(true);
            hint.setTextColor(active ? COLOR_ACCENT : COLOR_ON_MEDIUM);
            row.addView(hint);
        }

        if (chevron) {
            ImageView arrow = new ImageView(this);
            Drawable drawable = drawable("mv_ic_chevron");
            if (drawable != null) {
                arrow.setImageDrawable(drawable);
            }
            arrow.setColorFilter(M3.withAlpha(scheme.onSurface, 0.42f));
            LinearLayout.LayoutParams arrowParams = new LinearLayout.LayoutParams(dp(16), dp(16));
            arrowParams.leftMargin = dp(value == null ? 8 : 4);
            row.addView(arrow, arrowParams);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return row;
    }

    /** 取消 lives in its own card, the way a two-button action sheet reads. */
    private void addCancelCard(LinearLayout outer, final android.app.Dialog dialog) {
        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(M3.T_TITLE_M);
        cancel.setGravity(Gravity.CENTER);
        cancel.setTextColor(COLOR_ON_MEDIUM);
        GradientDrawable fill = rounded(COLOR_SURFACE_HIGH, 24);
        GradientDrawable mask = rounded(Color.WHITE, 24);
        cancel.setBackground(new RippleDrawable(
                android.content.res.ColorStateList.valueOf(M3.withAlpha(scheme.onSurface, 0.12f)),
                fill, mask));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(sheetWidthDp()), dp(52));
        params.topMargin = dp(8);
        outer.addView(cancel, params);
    }

    // ---------------------------------------------------------------- helpers

    private void close() {
        finish();
        overridePendingTransition(anim("mv_fade"), anim("mv_slide_down"));
    }

    @Override
    public void onBackPressed() {
        close();
    }

    /** Icon + caption block that exposes its icon for state changes. */
    private static final class Labelled extends LinearLayout {
        ImageView icon;

        Labelled(Context context) {
            super(context);
        }
    }

    /** An always-square image: artwork must never stretch on a tablet. */
    /** Top-bar tab with its own underline so the two halves track separately. */
    private static final class TabCell extends LinearLayout {
        TextView label;
        View bar;

        TabCell(Context context) {
            super(context);
        }
    }

    private static final class SquareImage extends ImageView {
        SquareImage(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            int width = getMeasuredWidth();
            setMeasuredDimension(width, width);
        }
    }

    private static final class MaxWidthLayout extends LinearLayout {
        private int maxWidth;

        MaxWidthLayout(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }

        void setMaxWidth(int px) {
            maxWidth = px;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int size = MeasureSpec.getSize(widthSpec);
            if (maxWidth > 0 && size > maxWidth) {
                widthSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.EXACTLY);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }
}
