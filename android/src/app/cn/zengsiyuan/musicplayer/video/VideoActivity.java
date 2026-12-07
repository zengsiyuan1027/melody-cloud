package cn.zengsiyuan.musicplayer.video;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import cn.zengsiyuan.musicplayer.mv.Bridge;
import cn.zengsiyuan.musicplayer.mv.MetaStore;
import cn.zengsiyuan.musicplayer.mv.Prefs;
import cn.zengsiyuan.musicplayer.ui.M3;
import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Full screen MV screen built from stock Android views and the Material
 * design language: system {@link SeekBar}, {@link AlertDialog} sheets, the
 * official Material icon set, ripple feedback and a dark player surface.
 *
 * <p>On tablets the picture is paired with a metadata/queue column. The screen
 * renders the service player through a {@link TextureView}, so playback is
 * never duplicated.</p>
 */
public class VideoActivity extends Activity
        implements TextureView.SurfaceTextureListener, Player.Listener {

    private static final long TICK_MS = 400L;
    private static final long AUTO_HIDE_MS = 3600L;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x"};

    /**
     * M3 roles resolved in {@link #onCreate}. Names are unchanged so the rest of
     * the screen keeps compiling; only the source moved to the shared tokens.
     *
     * <p>Pinned dark on purpose: video is watched on a black stage, and a light
     * surface behind the frame would wash out the picture.</p>
     */
    private M3.Palette scheme;
    private int COLOR_PRIMARY;
    private int BILI_PINK;
    private int COLOR_SURFACE;
    private int COLOR_SHEET;
    private int COLOR_ON_SURFACE;
    private int COLOR_ON_SURFACE_MEDIUM;
    private int COLOR_ON_SURFACE_LOW;
    private int COLOR_FAVORITE;

    private static final int DIALOG_THEME = android.R.style.Theme_Material_Dialog_Alert;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private Player player;
    private FrameLayout root;
    private FrameLayout videoBox;
    private FrameLayout overlay;
    private TextureView texture;

    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout sidePanel;

    private TextView titleView;
    private TextView artistView;
    private TextView barTitleView;
    private TextView barArtistView;
    private TextView noteView;
    private TextView timeNow;
    private TextView timeTotal;
    private TextView subtitleView;
    private TextView hintView;
    private TextView speedChip;
    private ImageView coverView;

    private LinearLayout ccButton;
    private ImageView playButton;
    private ImageView favorButton;
    private ImageView fullscreenButton;
    private SeekBar seek;

    private LinearLayout rail;
    private TextView railSpeedText;
    private ImageView centerPlay;

    private boolean controlsVisible = true;
    private boolean boosting;
    private float baseSpeed = 1f;
    private int videoWidth;
    private int videoHeight;
    private boolean finishing;
    private boolean dragging;

    /** True while the picture covers the whole screen and the side panel is gone. */
    private boolean fullscreen;
    /** Opt-in: crop instead of letterbox, so the picture touches every edge. */
    private boolean fillScreen;
    /** Orientation we had before entering fullscreen, so we can restore it. */
    private int previousOrientation = Configuration.ORIENTATION_UNDEFINED;

    private List<SubtitleLoader.Cue> cues;
    private boolean subtitleOn;
    private boolean subtitleAvailable;
    private String lastSubtitle = "";

    private GestureDetector gestures;

    // -------------------------------------------------------------------- life

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs.init(this);
        MetaStore.init(this);

        resolvePalette();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersive();

        subtitleOn = Prefs.subtitle();
        fillScreen = Prefs.fillScreen();
        buildUi();

        player = VideoHook.player();
        if (player != null) {
            bindPlayer();
        } else {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (finishing || isFinishing()) {
                        return;
                    }
                    player = VideoHook.player();
                    if (player == null) {
                        handler.postDelayed(this, 250L);
                    } else {
                        bindPlayer();
                    }
                }
            }, 150L);
        }

        VideoHook.bind(this);
        handler.post(tickRunnable);
        handler.postDelayed(hideRunnable, AUTO_HIDE_MS);
    }

    /** Maps M3 roles onto the names this screen already uses. */
    private void resolvePalette() {
        // The player chrome (scrim bars, rail, subtitles) sits on top of the
        // picture, so this screen stays on the dark palette in both modes.
        scheme = M3.dark(this);
        COLOR_PRIMARY = scheme.primary;
        BILI_PINK = scheme.primary;
        COLOR_SURFACE = scheme.surface;
        COLOR_SHEET = scheme.surfaceContainerHigh;
        COLOR_ON_SURFACE = scheme.onSurface;
        COLOR_ON_SURFACE_MEDIUM = scheme.muted();
        COLOR_ON_SURFACE_LOW = scheme.faint();
        COLOR_FAVORITE = scheme.primary;
    }

    private void bindPlayer() {
        if (player == null) {
            return;
        }
        try {
            player.addListener(this);
            if (texture != null && texture.isAvailable()) {
                player.setVideoTextureView(texture);
            }
        } catch (Throwable ignored) {
            // released
        }
        onVideoSizeChanged(player.getVideoSize());
        baseSpeed = Prefs.speed();
        syncMeta();
        loadSubtitle();
        updatePlayPause();
        updateSpeedLabel();
        loadCover();
    }

    @Override
    protected void onStart() {
        super.onStart();
        VideoHook.bind(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        VideoHook.unbind(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        finishing = false;
        attachTexture();
        syncMeta();
        updatePlayPause();
        showControls();
    }

    @Override
    protected void onResume() {
        super.onResume();
        player = VideoHook.player();
        if (player != null) {
            try {
                player.addListener(this);
                player.setVideoTextureView(texture);
            } catch (Throwable ignored) {
                // released
            }
        }
        // Settings may have changed while the player sat in the back stack.
        subtitleOn = Prefs.subtitle();
        fillScreen = Prefs.fillScreen();
        if (subtitleView != null) {
            subtitleView.setTextSize(subtitleSp());
        }
        applyVideoBox();
        updateCcButton();
        applySubtitle();
        refreshRail();
        showControls();

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (finishing) {
                    return;
                }
                cn.zengsiyuan.musicplayer.cloud.CloudAuto.maybeUpload(
                        VideoActivity.this, currentUriString(), null);
            }
        }, 900L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopBoost();
    }

    @Override
    protected void onDestroy() {
        finishing = true;
        stopBoost();
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            try {
                player.clearVideoTextureView(texture);
            } catch (Throwable ignored) {
                // ignore
            }
            try {
                player.removeListener(this);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        VideoHook.unbind(this);
        super.onDestroy();
    }

    void finishFromHook() {
        finishing = true;
        if (!isFinishing()) {
            finish();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        rebuildPlayerUi();
    }

    /**
     * Rebuilds the screen for a new layout (rotation or fullscreen toggle)
     * without touching playback: the surface is re-attached to the same
     * session player and the position is restored.
     */
    private void rebuildPlayerUi() {
        handler.removeCallbacks(fullscreenRebuild);
        long position = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
        boolean wasPlaying = player != null && player.isPlaying();
        if (player != null) {
            try {
                player.clearVideoTextureView(texture);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        applyImmersive();
        buildUi();
        attachTexture();
        if (player != null) {
            try {
                player.seekTo(position);
                if (wasPlaying) {
                    player.play();
                }
            } catch (Throwable ignored) {
                // ignore
            }
        }
        updatePlayPause();
        showControls();
    }

    /**
     * Switches between the tablet two-pane layout and a full-bleed picture.
     * On phones the screen also unlocks landscape while fullscreen.
     *
     * <p>The orientation request is only a hint: Android 12+ ignores it on
     * large screens, so a short fallback rebuild runs when the configuration
     * did not change on its own.</p>
     */
    private void toggleFullscreen() {
        Configuration config = getResources().getConfiguration();
        boolean enter = !fullscreen;
        fullscreen = enter;
        if (enter) {
            previousOrientation = config.orientation;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else if (previousOrientation == Configuration.ORIENTATION_PORTRAIT) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        handler.removeCallbacks(fullscreenRebuild);
        handler.postDelayed(fullscreenRebuild, 300L);
    }

    /**
     * Fallback for the orientation request: on Android 12+ large screens the
     * system ignores it, so if no configuration change arrived the layout is
     * rebuilt here instead.
     */
    private final Runnable fullscreenRebuild = new Runnable() {
        @Override
        public void run() {
            if (!finishing && !isFinishing()) {
                rebuildPlayerUi();
            }
        }
    };

    private void exitFullscreen() {
        if (fullscreen) {
            toggleFullscreen();
        }
    }

    private void applyImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private boolean isTabletSplit() {
        if (fullscreen) {
            return false;
        }
        Configuration config = getResources().getConfiguration();
        return config.smallestScreenWidthDp >= 600
                && config.orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    /** Resolves a drawable by name so the injected dex needs no R constants. */
    private int res(String name) {
        return M3.drawableId(this, name);
    }

    // ---------------------------------------------------------------------- ui

    private void buildUi() {
        boolean split = isTabletSplit();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(split ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams videoParams = split
                ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        videoParams.weight = 1f;
        shell.addView(videoBox, videoParams);

        texture = new TextureView(this);
        texture.setSurfaceTextureListener(this);
        videoBox.addView(texture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (split) {
            sidePanel = buildSidePanel();
            shell.addView(sidePanel, new LinearLayout.LayoutParams(
                    dp(360), ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            sidePanel = null;
            coverView = null;
        }

        overlay = new FrameLayout(this);
        videoBox.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        topBar = buildTopBar(split);
        FrameLayout.LayoutParams topParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topParams.gravity = Gravity.TOP;
        overlay.addView(topBar, topParams);

        bottomBar = buildBottomBar();
        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bottomParams.gravity = Gravity.BOTTOM;
        overlay.addView(bottomBar, bottomParams);

        rail = buildActionRail();
        FrameLayout.LayoutParams railParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        railParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        railParams.rightMargin = dp(4);
        overlay.addView(rail, railParams);
        // Lift the rail a little so its last entry clears the bottom control bar.
        rail.setTranslationY(-dp(8));

        centerPlay = new ImageView(this);
        centerPlay.setImageResource(res("mv_ic_play"));
        centerPlay.setColorFilter(Color.WHITE);
        centerPlay.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        centerPlay.setPadding(dp(24), dp(24), dp(24), dp(24));
        centerPlay.setBackground(scrimCircle());
        centerPlay.setContentDescription("播放");
        centerPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (player != null) {
                    player.play();
                }
                updatePlayPause();
                scheduleHide();
            }
        });
        FrameLayout.LayoutParams centerParams = new FrameLayout.LayoutParams(dp(72), dp(72));
        centerParams.gravity = Gravity.CENTER;
        overlay.addView(centerPlay, centerParams);

        subtitleView = new TextView(this);
        subtitleView.setTextColor(COLOR_ON_SURFACE);
        subtitleView.setTextSize(subtitleSp());
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setLineSpacing(dp(4), 1f);
        subtitleView.setShadowLayer(dp(4), 0f, dp(1f), M3.withAlpha(0xFF000000, 0.80f));
        subtitleView.setBackground(pill(M3.withAlpha(0xFF000000, 0.60f), M3.R_XS));
        subtitleView.setPadding(dp(12), dp(4), dp(12), dp(4));
        subtitleView.setVisibility(View.GONE);
        subtitleView.setMaxWidth(Math.max(dp(200),
                getResources().getDisplayMetrics().widthPixels - dp(96)));
        FrameLayout.LayoutParams subParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subParams.bottomMargin = dp(128);
        overlay.addView(subtitleView, subParams);

        hintView = new TextView(this);
        hintView.setTextColor(COLOR_ON_SURFACE);
        hintView.setTextSize(M3.T_BODY_M);
        hintView.setBackground(pill(M3.withAlpha(scheme.surfaceContainerHighest, 0.92f), M3.R_FULL));
        hintView.setPadding(dp(16), dp(8), dp(16), dp(8));
        hintView.setVisibility(View.GONE);
        FrameLayout.LayoutParams hintParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hintParams.topMargin = dp(72);
        overlay.addView(hintView, hintParams);

        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                toggleControls();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                boolean forward = e.getX() > root.getWidth() * 0.5f;
                seekBy(forward ? 10000L : -10000L, forward);
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                startBoost();
            }
        });

        texture.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (boosting) {
                        stopBoost();
                    }
                }
                gestures.onTouchEvent(event);
                return true;
            }
        });

        setContentView(root);
        applyInsets();
        applyVideoBox();
        refreshAll();
    }

    /** Keeps the chrome clear of the status and navigation bars. */
    private void applyInsets() {
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                if (topBar != null) {
                    topBar.setPadding(dp(4), top + dp(8), dp(4), dp(8));
                }
                if (bottomBar != null) {
                    bottomBar.setPadding(dp(16), dp(8), dp(16), bottom + dp(8));
                }
                return insets;
            }
        });
        root.requestApplyInsets();
    }

    private LinearLayout buildTopBar(boolean split) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{M3.withAlpha(0xFF000000, 0.80f), 0x00000000}));
        bar.setPadding(dp(4), dp(4), dp(8), dp(16));

        ImageView back = iconButton(res("mv_ic_back"), COLOR_ON_SURFACE);
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.weight = 1f;
        textParams.leftMargin = dp(4);
        textParams.rightMargin = dp(8);
        bar.addView(texts, textParams);

        barTitleView = new TextView(this);
        barTitleView.setTextColor(COLOR_ON_SURFACE);
        barTitleView.setTextSize(M3.T_BODY_M);
        barTitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        barTitleView.setSingleLine(true);
        barTitleView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(barTitleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        barArtistView = new TextView(this);
        barArtistView.setTextColor(M3.withAlpha(scheme.onSurface, 0.62f));
        barArtistView.setTextSize(M3.T_LABEL_S);
        barArtistView.setSingleLine(true);
        barArtistView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(barArtistView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return bar;
    }

    /**
     * The vertical action rail on the right edge: subtitles, speed, queue,
     * settings and more, each drawn as an icon plus a small label. This is the
     * layout Bilibili uses on phones and tablets, and it keeps the settings
     * entry visible without digging into a menu.
     */
    private LinearLayout buildActionRail() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);

        ccButton = railItem(res("mv_ic_cc"), "字幕", false, new Runnable() {
            @Override
            public void run() {
                if (!subtitleAvailable) {
                    toast("这个视频没有字幕");
                    return;
                }
                subtitleOn = !subtitleOn;
                Prefs.setSubtitle(subtitleOn);
                updateCcButton();
                applySubtitle();
                refreshRail();
            }
        });
        ccButton.setContentDescription("字幕");
        column.addView(ccButton);

        LinearLayout speedItem = railItemRaw(res("mv_ic_speed"), new Runnable() {
            @Override
            public void run() {
                showSpeedSheet();
            }
        });
        railSpeedText = (TextView) speedItem.getChildAt(1);
        column.addView(speedItem);

        column.addView(railItem(res("mv_ic_playlist"), "选集", false, new Runnable() {
            @Override
            public void run() {
                showQueueSheet();
            }
        }));

        column.addView(railItem(res("mv_ic_edit"), "编辑", false, new Runnable() {
            @Override
            public void run() {
                showEditDialog();
            }
        }));

        column.addView(railItem(res("mv_ic_settings"), "设置", false, new Runnable() {
            @Override
            public void run() {
                openSettings();
            }
        }));

        refreshRail();
        return column;
    }

    private LinearLayout railItem(int iconRes, String label, boolean active, final Runnable action) {
        LinearLayout item = railItemRaw(iconRes, action);
        TextView text = (TextView) item.getChildAt(1);
        text.setText(label);
        tintRailItem(item, active);
        return item;
    }

    private LinearLayout railItemRaw(int iconRes, final Runnable action) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(dp(4), dp(8), dp(4), dp(8));
        item.setBackgroundResource(selectableBackground());
        item.setClickable(true);

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(COLOR_ON_SURFACE);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        item.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));

        TextView text = new TextView(this);
        text.setTextSize(M3.T_LABEL_S);
        text.setTextColor(COLOR_ON_SURFACE);
        text.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.topMargin = dp(1);
        item.addView(text, textParams);

        item.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
                showControls();
            }
        });
        item.setTag("rail");
        item.setLayoutParams(new LinearLayout.LayoutParams(dp(48),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return item;
    }

    private void tintRailItem(LinearLayout item, boolean active) {
        if (item == null) {
            return;
        }
        int tint = active ? BILI_PINK : COLOR_ON_SURFACE;
        ((ImageView) item.getChildAt(0)).setColorFilter(tint);
        ((TextView) item.getChildAt(1)).setTextColor(tint);
    }

    /** Re-applies the active tint of every rail entry after a state change. */
    private void refreshRail() {
        if (rail == null) {
            return;
        }
        for (int i = 0; i < rail.getChildCount(); i++) {
            View child = rail.getChildAt(i);
            if (!(child instanceof LinearLayout)) {
                continue;
            }
            LinearLayout item = (LinearLayout) child;
            String label = ((TextView) item.getChildAt(1)).getText().toString();
            boolean active;
            if (label.equals("字幕")) {
                active = subtitleOn && subtitleAvailable;
            } else if (label.endsWith("x")) {
                active = Math.abs(Prefs.speed() - 1f) > 0.001f;
            } else {
                active = false;
            }
            tintRailItem(item, active);
        }
        if (railSpeedText != null) {
            railSpeedText.setText(trim(Prefs.speed()) + "x");
            railSpeedText.setTextColor(Math.abs(Prefs.speed() - 1f) > 0.001f
                    ? BILI_PINK : COLOR_ON_SURFACE);
        }
    }

    private LinearLayout buildBottomBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(8), dp(8), dp(8));
        wrap.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{M3.withAlpha(0xFF000000, 0.90f), 0x00000000}));

        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        wrap.addView(progressRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setProgressDrawable(getResources().getDrawable(res("mv_seek_track"), getTheme()));
        seek.setThumb(getResources().getDrawable(res("mv_seek_thumb"), getTheme()));
        seek.setSplitTrack(false);
        seek.setPadding(dp(8), 0, dp(8), 0);
        seek.setBackground(null);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                long duration = duration();
                if (duration > 0 && timeNow != null) {
                    timeNow.setText(format(duration * progress / 1000L)
                            + " / " + format(duration));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                showControls();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                long duration = duration();
                if (player != null && duration > 0) {
                    player.seekTo(duration * bar.getProgress() / 1000L);
                }
                scheduleHide();
            }
        });
        progressRow.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(4);
        wrap.addView(actions, actionParams);

        playButton = iconButton(res("mv_ic_play"), COLOR_ON_SURFACE);
        playButton.setPadding(dp(8), dp(8), dp(8), dp(8));
        playButton.setContentDescription("播放或暂停");
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (player != null) {
                    if (player.isPlaying()) {
                        player.pause();
                    } else {
                        player.play();
                    }
                }
                updatePlayPause();
                scheduleHide();
            }
        });
        actions.addView(playButton, new LinearLayout.LayoutParams(dp(40), dp(40)));

        ImageView prev = iconButton(res("mv_ic_prev"), COLOR_ON_SURFACE);
        prev.setContentDescription("上一个");
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.previous();
                scheduleHide();
            }
        });
        actions.addView(prev, new LinearLayout.LayoutParams(dp(40), dp(40)));

        ImageView next = iconButton(res("mv_ic_next"), COLOR_ON_SURFACE);
        next.setContentDescription("下一个");
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bridge.next();
                scheduleHide();
            }
        });
        actions.addView(next, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView speedLabel = new TextView(this);
        speedLabel.setText(trim(baseSpeed) + "x");
        speedLabel.setTextColor(COLOR_ON_SURFACE);
        speedLabel.setTextSize(M3.T_LABEL_M);
        speedLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        speedLabel.setGravity(Gravity.CENTER);
        speedLabel.setPadding(dp(8), 0, dp(8), 0);
        speedLabel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSpeedSheet();
            }
        });
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        timeNow = new TextView(this);
        timeNow.setText("0:00 / 0:00");
        timeNow.setTextColor(M3.withAlpha(scheme.onSurface, 0.62f));
        timeNow.setTextSize(M3.T_LABEL_S);
        timeNow.setTypeface(Typeface.MONOSPACE);
        timeNow.setGravity(Gravity.CENTER_VERTICAL);
        timeNow.setPadding(dp(8), 0, dp(8), 0);
        actions.addView(timeNow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

        LinearLayout.LayoutParams speedParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        speedParams.leftMargin = dp(4);
        actions.addView(speedLabel, speedParams);
        speedChip = speedLabel;

        favorButton = iconButton(res("mv_ic_heart"), COLOR_ON_SURFACE_MEDIUM);
        favorButton.setContentDescription("收藏");
        favorButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long id = currentTrackId();
                if (id == 0L) {
                    return;
                }
                boolean now = Bridge.toggleFavorite(id);
                updateFavor();
                toast(now ? "已收藏" : "已取消收藏");
            }
        });
        actions.addView(favorButton, new LinearLayout.LayoutParams(dp(40), dp(40)));

        fullscreenButton = iconButton(
                res(fullscreen ? "mv_ic_fullscreen_exit" : "mv_ic_fullscreen"),
                COLOR_ON_SURFACE);
        fullscreenButton.setContentDescription(fullscreen ? "退出全屏" : "全屏");
        fullscreenButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleFullscreen();
            }
        });
        actions.addView(fullscreenButton, new LinearLayout.LayoutParams(dp(40), dp(40)));

        return wrap;
    }

    private LinearLayout buildSidePanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(COLOR_SURFACE);
        panel.setPadding(dp(24), dp(28), dp(24), dp(16));

        coverView = new ImageView(this);
        coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverView.setBackground(pill(scheme.surfaceContainerHighest, M3.R_SM));
        coverView.setClipToOutline(true);
        LinearLayout.LayoutParams coverParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0);
        coverParams.weight = 0.52f;
        panel.addView(coverView, coverParams);

        TextView overline = new TextView(this);
        overline.setText("正在播放");
        overline.setTextColor(BILI_PINK);
        overline.setTextSize(M3.T_LABEL_S);
        overline.setLetterSpacing(0.12f);
        overline.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams overlineParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        overlineParams.topMargin = dp(24);
        panel.addView(overline, overlineParams);

        titleView = new TextView(this);
        titleView.setTextColor(COLOR_ON_SURFACE);
        titleView.setTextSize(M3.T_TITLE_L);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(8);
        panel.addView(titleView, titleParams);

        artistView = new TextView(this);
        artistView.setTextColor(COLOR_ON_SURFACE_MEDIUM);
        artistView.setTextSize(M3.T_BODY_M);
        artistView.setMaxLines(1);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        artistParams.topMargin = dp(4);
        panel.addView(artistView, artistParams);

        noteView = new TextView(this);
        noteView.setTextColor(COLOR_ON_SURFACE_LOW);
        noteView.setTextSize(M3.T_BODY_M);
        noteView.setMaxLines(4);
        noteView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noteParams.topMargin = dp(8);
        panel.addView(noteView, noteParams);

        View divider = new View(this);
        divider.setBackgroundColor(scheme.divider());
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        dividerParams.topMargin = dp(16);
        panel.addView(divider, dividerParams);

        TextView queueTitle = new TextView(this);
        queueTitle.setText("播放队列");
        queueTitle.setTextColor(COLOR_ON_SURFACE_MEDIUM);
        queueTitle.setTextSize(M3.T_LABEL_M);
        queueTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams queueTitleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        queueTitleParams.topMargin = dp(12);
        queueTitleParams.bottomMargin = dp(4);
        panel.addView(queueTitle, queueTitleParams);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(new QueueAdapter(null));
        list.setTag("sideQueue");
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0);
        listParams.weight = 1f;
        panel.addView(list, listParams);
        return panel;
    }

    // ------------------------------------------------------------ ui primitives

    private ImageView iconButton(int iconRes, int tint) {
        return M3.iconButton(this, scheme, iconRes, null, tint);
    }

    /** Borderless ripple, the Material way to give icon buttons feedback. */
    private int selectableBackground() {
        android.util.TypedValue value = new android.util.TypedValue();
        if (!getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, value, true)
                || value.resourceId == 0) {
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        }
        return value.resourceId;
    }

    /** The white filled round play button used by Google's video players. */
    private RippleDrawable filledCircle() {
        return M3.circle(this, 0xFFFFFFFF, 0xFF000000);
    }

    /** Dark translucent disc behind the centre play button. */
    private RippleDrawable scrimCircle() {
        return M3.circle(this, M3.withAlpha(0xFF000000, 0.40f), scheme.onSurface);
    }

    private float subtitleSp() {
        int size = Prefs.subtitleSize();
        return size == 0 ? 14f : (size == 2 ? 19f : 16.5f);
    }

    private GradientDrawable pill(int color, float radiusDp) {
        return M3.fill(this, color, radiusDp);
    }

    private void applyVideoBox() {
        if (texture == null) {
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) texture.getLayoutParams();
        if (fillScreen) {
            // Edge-to-edge: keep the surface full size and crop the overflow.
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.CENTER;
            texture.setLayoutParams(lp);
            applyFillTransform();
            texture.post(new Runnable() {
                @Override
                public void run() {
                    applyFillTransform();
                }
            });
            return;
        }
        texture.setTransform(null);
        if (videoWidth <= 0 || videoHeight <= 0) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.CENTER;
            texture.setLayoutParams(lp);
            return;
        }
        View parent = (View) texture.getParent();
        int pw = parent.getWidth();
        int ph = parent.getHeight();
        if (pw <= 0 || ph <= 0) {
            texture.post(new Runnable() {
                @Override
                public void run() {
                    applyVideoBox();
                }
            });
            return;
        }
        float videoRatio = videoWidth / (float) videoHeight;
        float boxRatio = pw / (float) ph;
        int w;
        int h;
        if (videoRatio > boxRatio) {
            w = pw;
            h = Math.round(pw / videoRatio);
        } else {
            h = ph;
            w = Math.round(ph * videoRatio);
        }
        lp.width = w;
        lp.height = h;
        lp.gravity = Gravity.CENTER;
        texture.setLayoutParams(lp);
    }

    /**
     * TextureView stretches the decoded frame onto its own bounds, so filling
     * the screen is a matter of undoing that stretch: scale the axis that is
     * short, and let the overflow fall outside the view.
     */
    private void applyFillTransform() {
        if (texture == null) {
            return;
        }
        int viewWidth = texture.getWidth();
        int viewHeight = texture.getHeight();
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            texture.setTransform(null);
            return;
        }
        float videoRatio = videoWidth / (float) videoHeight;
        float viewRatio = viewWidth / (float) viewHeight;
        float scaleX = 1f;
        float scaleY = 1f;
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio;
        } else {
            scaleY = viewRatio / videoRatio;
        }
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f);
        texture.setTransform(matrix);
    }

    private void refreshAll() {
        syncMeta();
        loadCover();
        updatePlayPause();
        updateSpeedLabel();
        updateCcButton();
        updateProgress();
        refreshRail();
    }

    // -------------------------------------------------------------------- meta

    /**
     * Pushes the edited title/artist into the current MediaItem so the system
     * media card and the next entry into this screen use the new values.
     */
    private void applyMetadataToPlayer(String title, String artist) {
        if (player == null) {
            return;
        }
        try {
            MediaItem item = player.getCurrentMediaItem();
            if (item == null || item.localConfiguration == null) {
                return;
            }
            MediaMetadata metadata = item.mediaMetadata;
            String oldTitle = metadata != null && metadata.title != null
                    ? metadata.title.toString() : "";
            String oldArtist = metadata != null && metadata.artist != null
                    ? metadata.artist.toString() : "";
            if (title.equals(oldTitle) && artist.equals(oldArtist)) {
                return;
            }
            MediaMetadata.Builder builder = new MediaMetadata.Builder();
            builder.setTitle(title);
            builder.setArtist(artist);
            if (metadata != null) {
                builder.setAlbumTitle(metadata.albumTitle);
                builder.setArtworkUri(metadata.artworkUri);
                builder.setExtras(metadata.extras);
            }
            MediaItem replacement = new MediaItem.Builder()
                    .setMediaId(item.mediaId)
                    .setUri(item.localConfiguration.uri)
                    .setMediaMetadata(builder.build())
                    .build();
            int index = player.getCurrentMediaItemIndex();
            long position = player.getCurrentPosition();
            boolean wasPlaying = player.isPlaying();
            player.replaceMediaItem(index, replacement);
            player.seekTo(position);
            if (!wasPlaying) {
                player.pause();
            }
        } catch (Throwable ignored) {
            // the card keeps the old label; playback is unaffected
        }
    }

    private void syncMeta() {
        if (player == null) {
            return;
        }
        MediaItem item = player.getCurrentMediaItem();
        if (item == null) {
            return;
        }
        String title = item.mediaMetadata != null && item.mediaMetadata.title != null
                ? item.mediaMetadata.title.toString() : "未命名";
        String artist = item.mediaMetadata != null && item.mediaMetadata.artist != null
                ? item.mediaMetadata.artist.toString() : "";
        String note = "";
        String path = currentPath();
        if (path != null) {
            String override = MetaStore.title(path);
            if (override != null && !override.isEmpty()) {
                title = override;
            }
            String overrideArtist = MetaStore.artist(path);
            if (overrideArtist != null && !overrideArtist.isEmpty()) {
                artist = overrideArtist;
            }
            note = MetaStore.note(path);
        }
        String displayArtist = artist == null || artist.isEmpty() ? "未知艺术家" : artist;
        if (titleView != null) {
            titleView.setText(title);
        }
        if (artistView != null) {
            artistView.setText(displayArtist);
        }
        if (barTitleView != null) {
            barTitleView.setText(title);
        }
        if (barArtistView != null) {
            barArtistView.setText(displayArtist);
        }
        if (noteView != null) {
            noteView.setText(note);
            noteView.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        }
        updateFavor();
    }

    private String currentPath() {
        return MetaStore.resolvePath(this, currentUriString());
    }

    private String currentUriString() {
        if (player == null) {
            return null;
        }
        MediaItem item = player.getCurrentMediaItem();
        if (item == null || item.localConfiguration == null || item.localConfiguration.uri == null) {
            return null;
        }
        return item.localConfiguration.uri.toString();
    }

    private long currentTrackId() {
        String path = currentPath();
        return path == null ? 0L : Bridge.stableId(path);
    }

    private void updatePlayPause() {
        if (playButton == null) {
            return;
        }
        boolean playing = player != null && player.isPlaying();
        playButton.setImageResource(playing ? res("mv_ic_pause") : res("mv_ic_play"));
        if (centerPlay != null) {
            centerPlay.setImageResource(res("mv_ic_play"));
            boolean show = !playing && controlsVisible;
            centerPlay.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void updateFavor() {
        if (favorButton == null) {
            return;
        }
        boolean favorite = Bridge.isFavorite(currentTrackId());
        favorButton.setImageResource(favorite
                ? res("mv_ic_heart_on") : res("mv_ic_heart"));
        favorButton.setColorFilter(favorite ? COLOR_FAVORITE : COLOR_ON_SURFACE_MEDIUM);
    }

    private void updateCcButton() {
        if (ccButton == null) {
            return;
        }
        boolean active = subtitleOn && subtitleAvailable;
        tintRailItem(ccButton, active);
        ccButton.setAlpha(subtitleAvailable ? 1f : 0.45f);
    }

    private void updateSpeedLabel() {
        float speed = Prefs.speed();
        if (speedChip != null) {
            speedChip.setText(trim(speed) + "x");
            speedChip.setTextColor(Math.abs(speed - 1f) < 0.001f
                    ? COLOR_ON_SURFACE : BILI_PINK);
        }
        if (railSpeedText != null) {
            railSpeedText.setText(trim(speed) + "x");
            railSpeedText.setTextColor(Math.abs(speed - 1f) < 0.001f
                    ? COLOR_ON_SURFACE : BILI_PINK);
        }
    }

    private static String trim(float value) {
        if (Math.abs(value - Math.round(value)) < 0.001f) {
            return String.valueOf(Math.round(value));
        }
        String text = String.format(Locale.US, "%.2f", value);
        while (text.endsWith("0")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- cover art

    private void loadCover() {
        if (coverView == null) {
            return;
        }
        final String uri = currentUriString();
        if (uri == null) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bitmap = decodeCover(uri);
                if (bitmap == null) {
                    return;
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (coverView != null && !isFinishing()) {
                            coverView.setImageBitmap(bitmap);
                        }
                    }
                });
            }
        }, "cover").start();
    }

    private Bitmap decodeCover(String uriString) {
        try {
            Uri uri = Uri.parse(uriString);
            Uri artwork = VideoArtwork.ensure(this, uri);
            if (artwork == null) {
                return null;
            }
            String path = artwork.getScheme() != null && artwork.getScheme().startsWith("file")
                    ? artwork.getPath() : null;
            if (path == null) {
                return null;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= 640) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, options);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------------------------------------------------------------- controls

    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            hideControls();
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            updateSubtitle();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private void showControls() {
        controlsVisible = true;
        handler.removeCallbacks(hideRunnable);
        topBar.animate().cancel();
        bottomBar.animate().cancel();
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        topBar.animate().alpha(1f).setDuration(150).start();
        bottomBar.animate().alpha(1f).setDuration(150).start();
        if (rail != null) {
            rail.animate().cancel();
            rail.setVisibility(View.VISIBLE);
            rail.animate().alpha(1f).setDuration(150).start();
        }
        updatePlayPause();
        scheduleHide();
    }

    private void hideControls() {
        if (!controlsVisible) {
            return;
        }
        controlsVisible = false;
        handler.removeCallbacks(hideRunnable);
        topBar.animate().cancel();
        bottomBar.animate().cancel();
        topBar.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (!controlsVisible) {
                    topBar.setVisibility(View.GONE);
                }
            }
        }).start();
        bottomBar.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (!controlsVisible) {
                    bottomBar.setVisibility(View.GONE);
                }
            }
        }).start();
        if (rail != null) {
            rail.animate().cancel();
            rail.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!controlsVisible) {
                        rail.setVisibility(View.GONE);
                    }
                }
            }).start();
        }
        if (centerPlay != null) {
            centerPlay.setVisibility(View.GONE);
        }
    }

    private void toggleControls() {
        if (controlsVisible) {
            hideControls();
        } else {
            showControls();
        }
    }

    private void scheduleHide() {
        if (dragging) {
            return;
        }
        handler.removeCallbacks(hideRunnable);
        handler.postDelayed(hideRunnable, AUTO_HIDE_MS);
    }

    private void updateProgress() {
        long duration = duration();
        if (duration <= 0 || seek == null) {
            return;
        }
        long position = Math.max(0L, player == null ? 0L : player.getCurrentPosition());
        if (!dragging) {
            seek.setProgress((int) Math.min(1000L, position * 1000L / duration));
        }
        if (timeNow != null) {
            timeNow.setText(format(position) + " / " + format(duration));
        }
    }

    private long duration() {
        if (player == null) {
            return 0L;
        }
        try {
            long value = player.getDuration();
            return value > 0 ? value : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String format(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long h = total / 3600L;
        long m = (total % 3600L) / 60L;
        long s = total % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void seekBy(long delta, boolean forward) {
        if (player == null) {
            return;
        }
        long duration = duration();
        long target = Math.max(0L, player.getCurrentPosition() + delta);
        if (duration > 0) {
            target = Math.min(target, duration);
        }
        player.seekTo(target);
        showHint(forward ? "快进 10 秒" : "快退 10 秒");
        updateProgress();
    }

    private void showHint(String text) {
        if (hintView == null) {
            return;
        }
        hintView.setText(text);
        hintView.setVisibility(View.VISIBLE);
        hintView.setAlpha(1f);
        handler.removeCallbacks(hintRunnable);
        handler.postDelayed(hintRunnable, 900L);
    }

    private final Runnable hintRunnable = new Runnable() {
        @Override
        public void run() {
            if (hintView == null) {
                return;
            }
            hintView.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                @Override
                public void run() {
                    hintView.setVisibility(View.GONE);
                }
            }).start();
        }
    };

    // ------------------------------------------------------------------- boost

    private void startBoost() {
        if (player == null || boosting) {
            return;
        }
        boosting = true;
        baseSpeed = Prefs.speed();
        try {
            player.setPlaybackSpeed(Prefs.boost());
        } catch (Throwable ignored) {
            // ignore
        }
        showHint(trim(Prefs.boost()) + "x 倍速播放中");
    }

    private void stopBoost() {
        if (!boosting) {
            return;
        }
        boosting = false;
        try {
            if (player != null) {
                player.setPlaybackSpeed(baseSpeed);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        if (hintView != null) {
            hintView.setVisibility(View.GONE);
        }
    }

    // ---------------------------------------------------------------- subtitle

    private void loadSubtitle() {
        String path = currentPath();
        if (path == null) {
            subtitleAvailable = false;
            updateCcButton();
            return;
        }
        final File video = new File(path);
        new Thread(new Runnable() {
            @Override
            public void run() {
                File file = SubtitleLoader.locate(video);
                final List<SubtitleLoader.Cue> parsed =
                        file == null ? null : SubtitleLoader.parse(file);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        cues = parsed;
                        subtitleAvailable = parsed != null && !parsed.isEmpty();
                        updateCcButton();
                        applySubtitle();
                    }
                });
            }
        }, "subtitle").start();
    }

    private void applySubtitle() {
        if (subtitleView == null) {
            return;
        }
        if (!subtitleOn || !subtitleAvailable) {
            subtitleView.setVisibility(View.GONE);
            lastSubtitle = "";
            return;
        }
        updateSubtitle();
    }

    private void updateSubtitle() {
        if (subtitleView == null || !subtitleOn || cues == null || cues.isEmpty()) {
            return;
        }
        long position = player == null ? 0L : player.getCurrentPosition();
        String text = null;
        for (SubtitleLoader.Cue cue : cues) {
            if (position >= cue.startMs && position <= cue.endMs) {
                text = cue.text;
                break;
            }
            if (cue.startMs > position) {
                break;
            }
        }
        if (text == null || text.isEmpty()) {
            if (subtitleView.getVisibility() != View.GONE) {
                subtitleView.setVisibility(View.GONE);
                lastSubtitle = "";
            }
            return;
        }
        if (!text.equals(lastSubtitle)) {
            lastSubtitle = text;
            subtitleView.setText(text);
        }
        if (subtitleView.getVisibility() != View.VISIBLE) {
            subtitleView.setVisibility(View.VISIBLE);
        }
    }

    // ---------------------------------------------------------------- dialogs

    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this, DIALOG_THEME);
    }

    private void tintDialogButtons(AlertDialog dialog) {
        if (dialog == null) {
            return;
        }
        int[] ids = {DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE,
                DialogInterface.BUTTON_NEUTRAL};
        for (int id : ids) {
            android.widget.Button button = dialog.getButton(id);
            if (button != null) {
                button.setTextColor(COLOR_PRIMARY);
            }
        }
    }

    // ---------------------------------------------------------------- sheets

    private interface SheetPick {
        void onPick(int index);
    }

    /** A rounded dark card anchored to the bottom, the way Bilibili does it. */
    private Dialog newSheet() {
        Dialog dialog = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.6f);
            window.setGravity(Gravity.BOTTOM);
        }
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                restoreImmersive();
            }
        });
        return dialog;
    }

    /** Dialogs drop the sticky immersive flags; put the chrome back. */
    private void restoreImmersive() {
        applyImmersive();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!finishing && !isFinishing()) {
                    applyImmersive();
                }
            }
        }, 400L);
    }

    private LinearLayout sheetBody() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_SHEET);
        bg.setCornerRadius(dp(M3.R_SM));
        card.setBackground(bg);
        card.setClipToOutline(true);
        return card;
    }

    private LinearLayout sheetOuter() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(12), 0, dp(12), dp(12));
        return outer;
    }

    private void sheetTitle(LinearLayout card, String title) {
        if (title == null || title.isEmpty()) {
            return;
        }
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(M3.T_BODY_M);
        heading.setTextColor(M3.withAlpha(scheme.onSurface, 0.62f));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(20), dp(16), dp(20), dp(8));
        card.addView(heading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView sheetRow(String text, boolean active, final Runnable action) {
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(M3.T_TITLE_M);
        row.setTextColor(active ? BILI_PINK : COLOR_ON_SURFACE);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(20), 0);
        row.setBackgroundResource(selectableBackground());
        if (action != null) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    action.run();
                }
            });
        }
        return row;
    }

    private void addCancelRow(LinearLayout card, final Dialog dialog) {
        View divider = new View(this);
        divider.setBackgroundColor(scheme.divider());
        card.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));
        TextView cancel = sheetRow("取消", false, new Runnable() {
            @Override
            public void run() {
                dialog.dismiss();
            }
        });
        cancel.setGravity(Gravity.CENTER);
        cancel.setTextColor(M3.withAlpha(scheme.onSurface, 0.62f));
        card.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
    }

    private void showSheet(String title, String[] items, int checked, final SheetPick pick) {
        final Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetBody();
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheetTitle(card, title);
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            TextView row = sheetRow(items[i], i == checked, new Runnable() {
                @Override
                public void run() {
                    dialog.dismiss();
                    pick.onPick(index);
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        }
        addCancelRow(card, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void toggleFillScreen() {
        fillScreen = !fillScreen;
        Prefs.setFillScreen(fillScreen);
        applyVideoBox();
        toast(fillScreen ? "画面已铺满，边缘会裁切" : "已恢复完整画面");
    }

    private void openSettings() {
        try {
            Intent intent = new Intent();
            intent.setClassName(this, "cn.zengsiyuan.musicplayer.settings.SettingsActivity");
            startActivity(intent);
        } catch (Throwable ignored) {
            toast("找不到设置页面");
        }
    }

    private void showQueueSheet() {
        if (player == null) {
            return;
        }
        final Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetBody();
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheetTitle(card, "选集 · 共 " + player.getMediaItemCount() + " 项");

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int count = player.getMediaItemCount();
        final int current = player.getCurrentMediaItemIndex();
        for (int i = 0; i < count; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(12), dp(20), dp(12));
            row.setBackgroundResource(selectableBackground());

            TextView number = new TextView(this);
            number.setText(String.valueOf(i + 1));
            number.setTextSize(M3.T_LABEL_M);
            number.setTextColor(i == current ? BILI_PINK : COLOR_ON_SURFACE_LOW);
            number.setWidth(dp(32));
            row.addView(number);

            TextView label = new TextView(this);
            String title = "";
            try {
                MediaItem item = player.getMediaItemAt(i);
                if (item != null && item.mediaMetadata != null
                        && item.mediaMetadata.title != null) {
                    title = item.mediaMetadata.title.toString();
                }
            } catch (Throwable ignored) {
                // ignore
            }
            label.setText(title.isEmpty() ? "第 " + (i + 1) + " 项" : title);
            label.setTextSize(M3.T_BODY_M);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(i == current ? BILI_PINK : COLOR_ON_SURFACE);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (i == current) {
                TextView playing = new TextView(this);
                playing.setText("播放中");
                playing.setTextSize(M3.T_LABEL_S);
                playing.setTextColor(BILI_PINK);
                row.addView(playing);
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (player == null) {
                        return;
                    }
                    player.seekToDefaultPosition(index);
                    player.play();
                    dialog.dismiss();
                }
            });
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        addCancelRow(card, dialog);
        dialog.setContentView(outer);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * Speed picker as a single horizontal strip of chips: Bilibili's panel is
     * horizontal too, and it stays inside the screen even on short landscape
     * phones where a six-row sheet would be clipped.
     */
    private void showSpeedSheet() {
        final Dialog dialog = newSheet();
        LinearLayout outer = sheetOuter();
        LinearLayout card = sheetBody();
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheetTitle(card, "播放速度");

        android.widget.HorizontalScrollView scroller =
                new android.widget.HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(16), dp(4), dp(16), dp(12));
        scroller.addView(chips, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < SPEEDS.length; i++) {
            final float speed = SPEEDS[i];
            boolean active = Math.abs(speed - Prefs.speed()) < 0.001f;
            TextView chip = new TextView(this);
            chip.setText(SPEED_LABELS[i]);
            chip.setTextSize(M3.T_BODY_M);
            chip.setTextColor(active ? BILI_PINK : COLOR_ON_SURFACE);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(pill(active
                    ? M3.withAlpha(scheme.primary, 0.22f)
                    : M3.withAlpha(scheme.onSurface, 0.08f), M3.R_MD));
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

        addCancelRow(card, dialog);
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
        baseSpeed = speed;
        try {
            if (player != null) {
                player.setPlaybackSpeed(speed);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        updateSpeedLabel();
        refreshRail();
    }

    private void showEditDialog() {
        final String path = currentPath();
        if (path == null) {
            return;
        }
        String currentTitle = barTitleView == null ? "" : barTitleView.getText().toString();
        String currentArtist = barArtistView == null ? "" : barArtistView.getText().toString();
        if ("未知艺术家".equals(currentArtist)) {
            currentArtist = "";
        }

        final Dialog dialog = new Dialog(this,
                android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                restoreImmersive();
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
        outer.setPadding(dp(24), 0, dp(24), 0);

        LinearLayout card = sheetBody();
        card.setPadding(dp(20), dp(16), dp(20), dp(8));
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView heading = new TextView(this);
        heading.setText("编辑 MV 信息");
        heading.setTextSize(M3.T_TITLE_M);
        heading.setTextColor(COLOR_ON_SURFACE);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(heading);

        final EditText titleInput = editField(card, "名称", currentTitle);
        final EditText artistInput = editField(card, "作者", currentArtist);
        final EditText noteInput = editField(card, "备注", MetaStore.note(path));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(8), 0, dp(8));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(M3.T_BODY_M);
        cancel.setTextColor(M3.withAlpha(scheme.onSurface, 0.62f));
        cancel.setGravity(Gravity.CENTER);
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
        save.setText("保存");
        save.setTextSize(M3.T_BODY_M);
        save.setTextColor(BILI_PINK);
        save.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        save.setGravity(Gravity.CENTER);
        save.setPadding(dp(16), dp(8), dp(16), dp(8));
        save.setBackgroundResource(selectableBackground());
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String newTitle = titleInput.getText().toString().trim();
                String newArtist = artistInput.getText().toString().trim();
                String newNote = noteInput.getText().toString().trim();
                if (newTitle.isEmpty()) {
                    newTitle = "未命名";
                }
                MetaStore.save(path, newTitle, newArtist, newNote);
                // DISPLAY_NAME is not touched: renaming the file changes the
                // path and invalidates the overrides.
                MetaStore.pushToMediaStore(VideoActivity.this, path,
                        currentUriString(), true, newTitle, newArtist);
                syncMeta();
                applyMetadataToPlayer(newTitle, newArtist);
                toast("已保存");
                dialog.dismiss();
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

    private EditText editField(LinearLayout parent, String label, String value) {
        TextView caption = new TextView(this);
        caption.setText(label);
        caption.setTextColor(M3.withAlpha(scheme.onSurface, 0.50f));
        caption.setTextSize(M3.T_LABEL_M);
        LinearLayout.LayoutParams captionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        captionParams.topMargin = dp(12);
        parent.addView(caption, captionParams);

        EditText input = new EditText(this);
        input.setText(value == null ? "" : value);
        input.setTextColor(COLOR_ON_SURFACE);
        input.setHintTextColor(M3.withAlpha(scheme.onSurface, 0.32f));
        input.setTextSize(M3.T_TITLE_M);
        input.setSingleLine(!label.equals("备注"));
        input.setBackground(pill(M3.withAlpha(scheme.onSurface, 0.12f), M3.R_XS));
        input.setPadding(dp(12), dp(8), dp(12), dp(8));
        parent.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (label.equals("备注")) {
            input.setMinLines(2);
            input.setGravity(Gravity.TOP);
        }
        return input;
    }

    // ----------------------------------------------------------------- texture

    @Override
    public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture surface, int width, int height) {
        attachTexture();
    }

    private void attachTexture() {
        if (player == null || texture == null) {
            return;
        }
        try {
            player.setVideoTextureView(texture);
        } catch (Throwable ignored) {
            // ignore
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture surface, int width, int height) {
        applyVideoBox();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture surface) {
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture surface) {
    }

    // ---------------------------------------------------------------- listener

    @Override
    public void onVideoSizeChanged(VideoSize size) {
        if (size == null || size.width <= 0 || size.height <= 0) {
            return;
        }
        videoWidth = size.width;
        videoHeight = size.height;
        applyVideoBox();
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        updatePlayPause();
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        updatePlayPause();
        updateProgress();
    }

    @Override
    public void onMediaItemTransition(MediaItem mediaItem, int reason) {
        // a new item starts with an unknown frame size; keeping the old one
        // letterboxed the next video with the previous aspect ratio
        videoWidth = 0;
        videoHeight = 0;
        player = VideoHook.player();
        if (player != null) {
            onVideoSizeChanged(player.getVideoSize());
        }
        syncMeta();
        loadSubtitle();
        loadCover();
        updateQueue();
        updateProgress();
        refreshRail();
        attachTexture();
        showControls();
    }

    private void updateQueue() {
        View side = root == null ? null : root.findViewWithTag("sideQueue");
        if (side instanceof ListView) {
            ListView list = (ListView) side;
            if (list.getAdapter() instanceof QueueAdapter) {
                ((QueueAdapter) list.getAdapter()).notifyDataSetChanged();
            }
        }
    }

    // ----------------------------------------------------------------- adapter

    private final class QueueAdapter extends BaseAdapter {

        private DialogInterface host;

        QueueAdapter(DialogInterface host) {
            this.host = host;
        }

        @Override
        public int getCount() {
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
        public View getView(final int position, View convertView, ViewGroup parent) {
            LinearLayout row = new LinearLayout(VideoActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackgroundResource(selectableBackground());

            final int index = player == null ? -1 : player.getCurrentMediaItemIndex();
            boolean current = position == index;

            TextView number = new TextView(VideoActivity.this);
            number.setText(String.valueOf(position + 1));
            number.setTextSize(M3.T_LABEL_M);
            number.setTextColor(current ? COLOR_PRIMARY : COLOR_ON_SURFACE_LOW);
            number.setWidth(dp(28));
            row.addView(number);

            TextView label = new TextView(VideoActivity.this);
            String title = "";
            try {
                MediaItem item = player == null ? null : player.getMediaItemAt(position);
                if (item != null && item.mediaMetadata != null && item.mediaMetadata.title != null) {
                    title = item.mediaMetadata.title.toString();
                }
            } catch (Throwable ignored) {
                // ignore
            }
            label.setText(title.isEmpty() ? "第 " + (position + 1) + " 项" : title);
            label.setTextSize(M3.T_BODY_M);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(current ? COLOR_PRIMARY : COLOR_ON_SURFACE);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (current) {
                ImageView playing = new ImageView(VideoActivity.this);
                playing.setImageResource(res("mv_ic_play"));
                playing.setColorFilter(COLOR_PRIMARY);
                playing.setPadding(dp(8), dp(8), dp(8), dp(8));
                row.addView(playing, new LinearLayout.LayoutParams(dp(24), dp(24)));
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (player == null) {
                        return;
                    }
                    player.seekToDefaultPosition(position);
                    player.play();
                    notifyDataSetChanged();
                    if (host != null) {
                        host.dismiss();
                    }
                }
            });
            return row;
        }
    }

    @Override
    public void onBackPressed() {
        if (fullscreen) {
            exitFullscreen();
            return;
        }
        finish();
    }
}
