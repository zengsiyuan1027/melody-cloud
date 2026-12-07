package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.mv.Prefs;
import cn.zengsiyuan.musicplayer.ui.ListRow;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Cloud account screen: sign in, browse the remote library, upload local files
 * and stream tracks. Styled after the rest of the app (dark cards, pink accent).
 */
public class CloudActivity extends Activity {

    private int PINK;
    private M3.Palette scheme;
    private static final int REQ_PICK_UPLOAD = 4101;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    /** Posters are small; 4 MB holds a few hundred rows at 48 dp. */
    private final LruCache<String, Bitmap> covers =
            new LruCache<String, Bitmap>(4 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private final ExecutorService coverPool = Executors.newFixedThreadPool(2);

    private boolean dark;
    private int bg;
    private int cardColor;
    private int fieldColor;
    private int textColor;
    private int subColor;
    private int dividerColor;
    private int rippleColor;

    private LinearLayout content;
    private LinearLayout appBar;
    private LinearLayout playerBar;
    private TextView playerTitle;
    private TextView playerToggle;
    private SeekBar playerSeek;

    private MediaPlayer player;
    private String playingId;
    private final List<JSONObject> tracks = new ArrayList<JSONObject>();
    private final List<JSONObject> announces = new ArrayList<JSONObject>();
    private LinearLayout announceBox;
    private boolean announcesLoaded;
    private boolean loading;
    private boolean loaded;
    /** True once the server says the paid period ran out. */
    private boolean expired;
    /** Expired and still above the free allowance: no uploads, no downloads. */
    private boolean locked;
    private long cloudQuota;
    private long cloudUsed;
    private long purgeDays;
    private boolean importAsked;
    private boolean ticking;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Prefs.init(this);
            Cloud.init(this);
            palette();
            build();
            render();
        } catch (Throwable t) {
            // A single bad resource or ROM quirk must not kick the user back to
            // the library with no explanation. Show what happened instead.
            showStartupError(t);
        }
    }

    private void showStartupError(Throwable t) {
        String trace;
        try {
            java.io.StringWriter buffer = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(buffer));
            trace = buffer.toString();
        } catch (Throwable ignored) {
            trace = String.valueOf(t);
        }
        android.util.Log.e("MelodyCloud", "cloud screen failed to start", t);
        try {
            java.io.File file = new java.io.File(getFilesDir(), "cloud_crash.txt");
            java.io.FileOutputStream out = new java.io.FileOutputStream(file);
            out.write(trace.getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {
            // storage not writable; the screen below still helps
        }
        try {
            final M3.Palette crash = M3.light(this);
            ScrollView scroll = new ScrollView(this);
            scroll.setBackgroundColor(crash.surface);
            TextView text = new TextView(this);
            text.setText("云端页面没能打开\n\n" + trace
                    + "\n\n把这段文字发给开发者即可定位问题。");
            text.setTextSize(M3.T_LABEL_S);
            text.setTextColor(crash.onSurface);
            text.setTextIsSelectable(true);
            text.setPadding(dp(16), dp(64), dp(16), dp(32));
            scroll.addView(text);
            setContentView(scroll);
        } catch (Throwable ignored) {
            finish();
        }
    }

    // ------------------------------------------------------------------ theme

    private void palette() {
        scheme = M3.of(this);
        dark = scheme.dark;
        PINK = scheme.primary;
        bg = scheme.surface;
        cardColor = scheme.surfaceContainerLow;
        fieldColor = scheme.surfaceContainerHigh;
        textColor = scheme.onSurface;
        subColor = scheme.muted();
        dividerColor = scheme.divider();
        rippleColor = scheme.stateLayerOf(scheme.onSurface);
    }

    /**
     * Light or dark system-bar icons.
     *
     * <p>Must run <em>after</em> {@code setContentView()}. Some ROMs implement
     * {@code PhoneWindow.getInsetsController()} as
     * {@code mDecor.getWindowInsetsController()} without installing the decor
     * view first, so calling it from {@code onCreate} throws a
     * NullPointerException and the whole screen dies. Costing a few pixels of
     * icon contrast is fine; crashing is not.</p>
     */
    /** Delegates to the shared token layer; safe only after setContentView(). */
    private void applySystemBars() {
        M3.systemBars(this, scheme);
    }

    private int dp(float value) {
        return M3.dp(this, value);
    }

    private int res(String name) {
        return M3.drawableId(this, name);
    }

    // -------------------------------------------------------------------- ui

    private void build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(bg);
        page.setFitsSystemWindows(true);

        appBar = M3.topBar(this, scheme, "云端音乐", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        page.addView(appBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ImageView upload = M3.iconButton(this, scheme, res("mv_ic_cloud_upload"),
                "选择上传内容", textColor);
        upload.setVisibility(View.GONE);
        upload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickForUpload();
            }
        });
        appBar.addView(upload, new LinearLayout.LayoutParams(dp(48), dp(48)));
        appBar.setTag(upload);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S5));
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // bottom mini player, hidden until something is playing
        playerBar = new LinearLayout(this);
        playerBar.setOrientation(LinearLayout.HORIZONTAL);
        playerBar.setGravity(Gravity.CENTER_VERTICAL);
        playerBar.setMinimumHeight(dp(64));
        playerBar.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S2));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(scheme.surfaceContainerHigh);
        barBg.setCornerRadii(new float[]{dp(M3.R_MD), dp(M3.R_MD), dp(M3.R_MD),
                dp(M3.R_MD), 0, 0, 0, 0});
        playerBar.setBackground(barBg);
        playerBar.setVisibility(View.GONE);

        playerToggle = new TextView(this);
        playerToggle.setText("❚❚");
        playerToggle.setTextSize(M3.T_LABEL_M);
        playerToggle.setTextColor(scheme.onPrimary);
        playerToggle.setGravity(Gravity.CENTER);
        playerToggle.setBackground(pink(M3.R_FULL));
        playerToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        playerBar.addView(playerToggle, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout playerTexts = new LinearLayout(this);
        playerTexts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        playerBar.addView(playerTexts, textParams);

        playerTitle = new TextView(this);
        playerTitle.setTextSize(M3.T_BODY_M);
        playerTitle.setTextColor(textColor);
        playerTitle.setSingleLine(true);
        playerTitle.setEllipsize(TextUtils.TruncateAt.END);
        playerTexts.addView(playerTitle);

        playerSeek = new SeekBar(this);
        playerSeek.setMax(1000);
        playerSeek.setPadding(0, dp(4), 0, 0);
        playerSeek.setProgressTintList(ColorStateList.valueOf(PINK));
        playerSeek.setThumbTintList(ColorStateList.valueOf(PINK));
        playerSeek.setBackgroundColor(Color.TRANSPARENT);
        playerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && player != null) {
                    try {
                        player.seekTo(player.getDuration() * progress / 1000);
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        playerTexts.addView(playerSeek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        page.addView(playerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        page.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                appBar.setPadding(dp(4), dp(4) + top, dp(4), dp(4));
                content.setPadding(dp(M3.S4), dp(M3.S1), dp(M3.S4), dp(M3.S5) + bottom);
                return insets;
            }
        });
        setContentView(page);
        applySystemBars();
        page.requestApplyInsets();
    }

    // ------------------------------------------------------------- components

    private GradientDrawable rounded(int color, float radiusDp) {
        return M3.fill(this, color, radiusDp);
    }

    private GradientDrawable pink(float radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{scheme.primary, scheme.primaryContainer});
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private RippleDrawable ripple(float radiusDp) {
        return M3.rippleTransparent(this, scheme.onSurface, radiusDp);
    }

    private LinearLayout card() {
        LinearLayout card = M3.card(this, scheme);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(M3.S3);
        content.addView(card, params);
        return card;
    }

    private void section(String text) {
        TextView label = M3.sectionHeader(this, scheme, text);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(M3.S2);
        params.topMargin = dp(M3.S5);
        params.bottomMargin = dp(M3.S2);
        content.addView(label, params);
    }

    private EditText field(String hint, String value, int inputType) {
        EditText edit = M3.textField(this, scheme, hint, value, inputType);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(M3.S3);
        content.addView(edit, params);
        return edit;
    }

    private TextView button(String text, boolean primary) {
        return M3.button(this, scheme, text,
                primary ? M3.BUTTON_FILLED : M3.BUTTON_TONAL);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- render

    private void render() {
        content.removeAllViews();
        ImageView upload = (ImageView) appBar.getTag();
        upload.setVisibility(Cloud.signedIn() ? View.VISIBLE : View.GONE);
        if (Cloud.signedIn()) {
            renderLibrary();
            if (!loaded && !loading) {
                loadTracks();
            }
        } else {
            renderLogin();
        }
    }

    /**
     * Lets the user point the app at their own deployment.
     *
     * <p>The field is prefilled only when a custom host is already saved; the
     * built-in endpoint is never printed anywhere in the UI.</p>
     */
    private void editServer() {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("留空则使用官方服务器");
        input.setText(Cloud.usingBuiltin() ? "" : Cloud.server());
        input.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        int pad = dp(20);
        input.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("服务器地址")
                .setMessage("自建服务器填完整地址；留空则继续使用官方服务器")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String value = input.getText().toString().trim();
                        Cloud.setServer(value);
                        toast(value.isEmpty() ? "已使用官方服务器" : "地址已保存");
                        render();
                    }
                })
                .show();
    }

    private void renderLogin() {
        section("登录");
        LinearLayout card = card();
        card.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView head = new TextView(this);
        head.setText("Melody Cloud");
        head.setTextSize(M3.T_TITLE_L);
        head.setTextColor(textColor);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(head);

        TextView sub = new TextView(this);
        sub.setText("登录后，音乐存在你自己的服务器上，换设备也能听");
        sub.setTextSize(M3.T_LABEL_M);
        sub.setTextColor(subColor);
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(4);
        subParams.bottomMargin = dp(8);
        card.addView(sub, subParams);

        TextView endpoint = new TextView(this);
        endpoint.setText(Cloud.usingBuiltin() ? "已连接官方服务器 · 点此修改" : "已连接自建服务器 · 点此修改");
        endpoint.setTextSize(M3.T_LABEL_S);
        endpoint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editServer();
            }
        });
        endpoint.setTextColor(subColor);
        LinearLayout.LayoutParams endpointParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        endpointParams.bottomMargin = dp(12);
        card.addView(endpoint, endpointParams);

        final EditText user = field("用户名", "", InputType.TYPE_CLASS_TEXT);
        final EditText pass = field("密码", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        // the fields were appended to the page, move them into the card
        content.removeView(user);
        content.removeView(pass);
        card.addView(user);
        card.addView(pass);

        final TextView status = new TextView(this);
        status.setTextSize(M3.T_LABEL_M);
        status.setTextColor(scheme.error);
        status.setVisibility(View.GONE);
        card.addView(status);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonRow = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonRow.topMargin = dp(4);
        card.addView(buttons, buttonRow);

        final TextView login = button("登录", true);
        LinearLayout.LayoutParams loginParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        loginParams.rightMargin = dp(8);
        buttons.addView(login, loginParams);

        final TextView register = button("注册", false);
        buttons.addView(register, new LinearLayout.LayoutParams(0, dp(48), 1f));

        final TextView probe = new TextView(this);
        probe.setText("测试服务器连接");
        probe.setTextSize(M3.T_LABEL_M);
        probe.setTextColor(PINK);
        probe.setGravity(Gravity.CENTER);
        probe.setPadding(0, dp(12), 0, 0);
        probe.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                probe.setText("正在连接…");
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        String result;
                        try {
                            CloudApi.health(Cloud.server());
                            result = "服务器可用";
                        } catch (Exception e) {
                            result = "连不上，请检查网络";
                        }
                        final String message = result;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                probe.setText("测试服务器连接");
                                toast(message);
                            }
                        });
                    }
                });
            }
        });
        card.addView(probe, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final View.OnClickListener submit = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final boolean isRegister = v == register;
                final String name = user.getText().toString().trim();
                final String password = pass.getText().toString();
                if (name.isEmpty() || password.isEmpty()) {
                    status.setTextColor(scheme.error);
                    status.setText("请填写用户名和密码");
                    status.setVisibility(View.VISIBLE);
                    return;
                }
                status.setTextColor(PINK);
                status.setText(isRegister ? "正在注册…" : "正在登录…");
                status.setVisibility(View.VISIBLE);
                login.setEnabled(false);
                register.setEnabled(false);
                login.setAlpha(0.6f);
                register.setAlpha(0.6f);
                loading = true;

                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        String error = null;
                        try {
                            String base = Cloud.DEFAULT_SERVER;
                            JSONObject res = isRegister
                                    ? CloudApi.register(base, name, password, "")
                                    : CloudApi.login(base, name, password);
                            JSONObject account = res.getJSONObject("user");
                            Cloud.setSession(res.getString("token"),
                                    account.optString("username", name));
                        } catch (Exception e) {
                            error = messageOf(e);
                        }
                        final String failure = error;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                loading = false;
                                if (failure == null) {
                                    try {
                                        render();
                                        toast("已登录");
                                    } catch (Throwable t) {
                                        showStartupError(t);
                                    }
                                    if (!isRegister) {
                                        askImportIfNeeded();
                                    }
                                } else {
                                    login.setEnabled(true);
                                    register.setEnabled(true);
                                    login.setAlpha(1f);
                                    register.setAlpha(1f);
                                    status.setTextColor(scheme.error);
                                    status.setText(failure);
                                    status.setVisibility(View.VISIBLE);
                                    toast(failure);
                                }
                            }
                        });
                    }
                });
            }
        };
        login.setOnClickListener(submit);
        register.setOnClickListener(submit);

        section("说明");
        LinearLayout tips = card();
        tips.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView tip = new TextView(this);
        tip.setText("· 默认使用官方服务器，也可点上方换成自建\n"
                + "· 用户名 3-32 位字母、数字或 _ . -\n"
                + "· 密码至少 8 位\n"
                + "· 第一次用先点「注册」，不需要邀请码\n"
                + "· 登录状态会保存在本机，下次打开直接进曲库");
        tip.setTextSize(M3.T_LABEL_M);
        tip.setTextColor(subColor);
        tip.setLineSpacing(dp(4), 1f);
        tips.addView(tip);
    }

    private void renderLibrary() {
        renderAnnounceBox();
        renderCloudState();
        section("账号");
        LinearLayout card = card();
        card.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(row);

        TextView name = new TextView(this);
        name.setText(Cloud.username());
        name.setTextSize(M3.T_TITLE_M);
        name.setTextColor(textColor);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView out = new TextView(this);
        out.setText("退出");
        out.setTextSize(M3.T_BODY_M);
        out.setTextColor(subColor);
        out.setPadding(dp(8), dp(4), dp(4), dp(4));
        out.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmSignOut();
            }
        });
        row.addView(out);

        TextView server = new TextView(this);
        server.setText(Cloud.usingBuiltin() ? "官方服务器" : "自建服务器");
        server.setTextSize(M3.T_LABEL_S);
        server.setTextColor(subColor);
        LinearLayout.LayoutParams serverParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        serverParams.topMargin = dp(4);
        card.addView(server, serverParams);

        final TextView quota = new TextView(this);
        quota.setText("正在读取用量…");
        quota.setTextSize(M3.T_LABEL_S);
        quota.setTextColor(subColor);
        LinearLayout.LayoutParams quotaParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quotaParams.topMargin = dp(8);
        card.addView(quota, quotaParams);

        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(PINK));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(fieldColor));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        barParams.topMargin = dp(8);
        card.addView(bar, barParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(12);
        content.addView(actions, actionParams);

        TextView upload = button("选择音乐 / MV 上传", true);
        LinearLayout.LayoutParams uploadParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        uploadParams.rightMargin = dp(8);
        actions.addView(upload, uploadParams);
        upload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickForUpload();
            }
        });

        TextView refresh = button("刷新", false);
        actions.addView(refresh, new LinearLayout.LayoutParams(dp(88),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadTracks();
            }
        });

        TextView pull = new TextView(this);
        pull.setText("下载全部到本机 · Music/Melody");
        pull.setTextSize(M3.T_LABEL_M);
        pull.setTextColor(PINK);
        pull.setGravity(Gravity.CENTER);
        pull.setPadding(0, dp(12), 0, dp(4));
        pull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startImport(new ArrayList<JSONObject>(tracks));
            }
        });
        content.addView(pull, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout admin = adminRow();
        admin.setVisibility(View.GONE);
        loadProfile(quota, bar, admin);

        section("云端曲库");
        if (loading) {
            TextView hint = new TextView(this);
            hint.setText("正在加载…");
            hint.setTextSize(M3.T_BODY_M);
            hint.setTextColor(subColor);
            hint.setPadding(dp(8), dp(8), dp(8), dp(8));
            content.addView(hint);
            return;
        }
        if (tracks.isEmpty()) {
            LinearLayout empty = card();
            empty.setPadding(dp(16), dp(24), dp(16), dp(24));
            TextView hint = new TextView(this);
            hint.setText(locked
                    ? "容量已超出免费额度\n删除文件后才能继续使用"
                    : (expired
                    ? "云端还没有音乐\n当前可用的是免费额度"
                    : "云端还没有音乐\n点上面的「选择音乐 / MV 上传」，从本机曲库挑几个传上来"));
            hint.setTextSize(M3.T_BODY_M);
            hint.setTextColor(subColor);
            hint.setGravity(Gravity.CENTER);
            hint.setLineSpacing(dp(4), 1f);
            empty.addView(hint);
            return;
        }

        LinearLayout list = card();
        list.setPadding(0, dp(4), 0, dp(4));
        for (int i = 0; i < tracks.size(); i++) {
            final JSONObject track = tracks.get(i);
            if (i > 0) {
                list.addView(ListRow.divider(this, scheme));
            }
            list.addView(trackRow(track));
        }
    }

    /**
     * Banner that explains a lapsed account.
     *
     * <p>Expiry no longer shuts the door: the account drops to the free
     * allowance and keeps working until it grows past it. Only above that line
     * do uploads and downloads stop, and then the copy says how much has to go
     * and how many days are left before the account is removed.</p>
     */
    private void renderCloudState() {
        if (!expired) {
            return;
        }
        LinearLayout box = card();
        box.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView title = new TextView(this);
        title.setTextSize(M3.T_TITLE_S);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(locked ? scheme.error : textColor);
        title.setText(locked ? "容量已超出免费额度" : "云盘已到期");
        box.addView(title);

        StringBuilder body = new StringBuilder();
        if (locked) {
            body.append("当前 ").append(size(cloudUsed)).append(" / ")
                    .append(size(cloudQuota));
            if (cloudUsed > cloudQuota) {
                body.append("，超出 ").append(size(cloudUsed - cloudQuota));
            }
            body.append("\n删除文件到 ").append(size(cloudQuota))
                    .append(" 以下，才能继续上传和下载");
        } else {
            body.append("当前按免费额度 ").append(size(cloudQuota)).append(" 使用");
            body.append("\n兑换卡密可恢复原来的容量");
        }
        if (purgeDays > 0) {
            body.append("\n").append(purgeDays)
                    .append(" 天后仍未降到额度内，账号会被自动删除");
        }
        TextView text = new TextView(this);
        text.setTextSize(M3.T_LABEL_M);
        text.setTextColor(subColor);
        text.setLineSpacing(dp(3), 1f);
        text.setText(body.toString());
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.topMargin = dp(6);
        box.addView(text, textParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = dp(10);
        box.addView(actions, actionParams);

        TextView redeem = M3.button(this, scheme, "兑换卡密", M3.BUTTON_FILLED);
        redeem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRedeem();
            }
        });
        actions.addView(redeem, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (Cloud.hasCardShop()) {
            TextView shop = M3.button(this, scheme, "购买卡密", M3.BUTTON_TEXT);
            shop.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openCardShop();
                }
            });
            LinearLayout.LayoutParams shopParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            shopParams.leftMargin = dp(M3.S2);
            actions.addView(shop, shopParams);
        }
    }

    // ---------------------------------------------------------- announcements

    /**
     * One banner for the newest unseen notice.
     *
     * <p>The server keeps no read state — it broadcasts, the device remembers
     * the highest id it dismissed. That keeps the table the same size whether
     * there are two accounts or two thousand.</p>
     */
    private void renderAnnounceBox() {
        announceBox = new LinearLayout(this);
        announceBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(announceBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        drawAnnounces();
        if (!announcesLoaded) {
            loadAnnounces();
        }
    }

    private void loadAnnounces() {
        announcesLoaded = true;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject res = CloudApi.appAnnounce(Cloud.server());
                    JSONArray array = res.optJSONArray("items");
                    final List<JSONObject> list = new ArrayList<JSONObject>();
                    for (int i = 0; array != null && i < array.length(); i++) {
                        JSONObject item = array.optJSONObject(i);
                        if (item != null) {
                            list.add(item);
                        }
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            announces.clear();
                            announces.addAll(list);
                            drawAnnounces();
                        }
                    });
                } catch (Exception ignored) {
                    // A missing notice must never interrupt the library; try
                    // again on the next render instead of caching the failure.
                    announcesLoaded = false;
                }
            }
        });
    }

    private void drawAnnounces() {
        if (announceBox == null) {
            return;
        }
        announceBox.removeAllViews();
        final List<JSONObject> unseen = new ArrayList<JSONObject>();
        for (JSONObject item : announces) {
            if (item.optInt("id") > Cloud.announceSeen()) {
                unseen.add(item);
            }
        }
        if (unseen.isEmpty()) {
            return;
        }

        final JSONObject first = unseen.get(0);
        String level = first.optString("level", "info");
        LinearLayout card = M3.card(this, scheme);
        card.setBackground(M3.ripple(this,
                M3.blend(scheme.surfaceContainerLow, announceBackground(level), 0.42f),
                scheme.onSurface, M3.R_MD));
        card.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S2), dp(M3.S3));
        announceBox.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        head.addView(M3.chip(this, scheme, announceLabel(level),
                announceBackground(level), announceContent(level)));

        TextView title = new TextView(this);
        title.setText(first.optString("title"));
        title.setTextSize(M3.T_TITLE_S);
        title.setTextColor(textColor);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = dp(M3.S2);
        head.addView(title, titleParams);

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(20f);
        close.setTextColor(subColor);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(M3.S2), 0, dp(M3.S2), 0);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cloud.markAnnounceSeen(first.optInt("id"));
                drawAnnounces();
            }
        });
        head.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));

        String body = first.optString("body", "");
        if (!body.isEmpty()) {
            TextView preview = new TextView(this);
            preview.setText(body);
            preview.setTextSize(M3.T_BODY_S);
            preview.setTextColor(subColor);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            previewParams.topMargin = dp(M3.S1);
            card.addView(preview, previewParams);
        }

        if (unseen.size() > 1) {
            TextView more = new TextView(this);
            more.setText("共 " + unseen.size() + " 条公告 · 点击查看全部");
            more.setTextSize(M3.T_LABEL_S);
            more.setTextColor(PINK);
            LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            moreParams.topMargin = dp(M3.S2);
            card.addView(more, moreParams);
        }

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAnnounces(unseen);
            }
        });
    }

    /** Full text of every unseen notice, in the same sheet style as the admin area. */
    private void showAnnounces(final List<JSONObject> list) {
        final Sheet sheet = Sheet.create(this, scheme, "公告");
        int maxId = 0;
        for (int i = 0; i < list.size(); i++) {
            JSONObject item = list.get(i);
            maxId = Math.max(maxId, item.optInt("id"));
            if (i > 0) {
                View line = M3.divider(this, scheme);
                LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                lineParams.topMargin = dp(M3.S3);
                lineParams.bottomMargin = dp(M3.S3);
                sheet.body().addView(line, lineParams);
            }

            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            meta.addView(M3.chip(this, scheme, announceLabel(item.optString("level", "info")),
                    announceBackground(item.optString("level", "info")),
                    announceContent(item.optString("level", "info"))));

            TextView time = new TextView(this);
            time.setText(android.text.format.DateFormat.format("MM-dd HH:mm",
                    item.optLong("created_at") * 1000L));
            time.setTextSize(M3.T_LABEL_S);
            time.setTextColor(subColor);
            LinearLayout.LayoutParams timeParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            timeParams.leftMargin = dp(M3.S2);
            meta.addView(time, timeParams);
            sheet.body().addView(meta);

            TextView title = new TextView(this);
            title.setText(item.optString("title"));
            title.setTextSize(M3.T_TITLE_M);
            title.setTextColor(textColor);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleParams.topMargin = dp(M3.S2);
            sheet.body().addView(title, titleParams);

            TextView body = new TextView(this);
            body.setText(item.optString("body", ""));
            body.setTextSize(M3.T_BODY_M);
            body.setTextColor(subColor);
            body.setLineSpacing(dp(4), 1f);
            LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bodyParams.topMargin = dp(M3.S1);
            sheet.body().addView(body, bodyParams);
        }

        final int seen = maxId;
        sheet.secondary("知道了", new Runnable() {
            @Override
            public void run() {
                Cloud.markAnnounceSeen(seen);
                drawAnnounces();
            }
        });
        sheet.show();
    }

    private static String announceLabel(String level) {
        if ("important".equals(level)) {
            return "重要";
        }
        if ("warning".equals(level)) {
            return "警告";
        }
        return "公告";
    }

    private int announceBackground(String level) {
        if ("important".equals(level)) {
            return scheme.primaryContainer;
        }
        if ("warning".equals(level)) {
            return scheme.errorContainer;
        }
        return scheme.secondaryContainer;
    }

    private int announceContent(String level) {
        if ("important".equals(level)) {
            return scheme.onPrimaryContainer;
        }
        if ("warning".equals(level)) {
            return scheme.error;
        }
        return scheme.onSecondaryContainer;
    }

    /** Admin entry: a normal M3 row instead of the old full-width text link. */
    private LinearLayout adminRow() {
        LinearLayout card = M3.card(this, scheme);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(M3.S3);
        content.addView(card, cardParams);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S4), dp(M3.S3));
        row.setBackground(M3.rippleTransparent(this, scheme.primary, 0f));
        card.addView(row);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = M3.text(this, scheme, "账号与配额", M3.T_TITLE_M, scheme.onSurface);
        texts.addView(title);

        TextView sub = M3.text(this, scheme, "管理全部账号的容量、密码与状态",
                M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(2);
        texts.addView(sub, subParams);

        ImageView chevron = new ImageView(this);
        chevron.setImageResource(res("mv_ic_chevron"));
        chevron.setColorFilter(scheme.muted());
        row.addView(chevron, new LinearLayout.LayoutParams(dp(20), dp(20)));

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(CloudActivity.this, AdminActivity.class));
                } catch (Exception e) {
                    toast("打不开管理页：" + e.getClass().getSimpleName());
                }
            }
        });
        return card;
    }

    private View trackRow(final JSONObject track) {
        final String id = track.optString("id");
        String artist = track.optString("artist", "");
        if (artist.isEmpty()) {
            artist = "未知歌手";
        }
        String ext = track.optString("ext", "").toUpperCase(java.util.Locale.ROOT);
        String subtitle = artist + " · " + size(track.optLong("size", 0))
                + (ext.isEmpty() ? "" : " · " + ext);

        boolean video = ext.equals("MP4") || ext.equals("MKV") || ext.equals("WEBM")
                || ext.equals("MOV") || ext.equals("AVI") || ext.equals("TS")
                || ext.equals("M4V") || ext.equals("FLV") || ext.equals("3GP");
        if (video && track.optBoolean("has_subtitle", false)) {
            // The text track travels with the picture now; say so in the row
            // instead of leaving the user to guess whether CC survived.
            subtitle += " · CC";
        }
        final ListRow.Item item = ListRow.song(this, scheme,
                track.optString("title", "未命名"), subtitle,
                res(video ? "mv_ic_movie" : "mv_ic_music"));
        ListRow.setPlaying(item, scheme, id.equals(playingId));
        if (track.optBoolean("has_cover", false)) {
            loadCover(item.leading, id);
        }

        ImageView more = ListRow.action(this, scheme, res("mv_ic_more"), "更多操作",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        trackMenu(track);
                    }
                });
        item.trailing.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));

        item.root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (locked) {
                    toast("容量已超出免费额度，删除文件后才能播放");
                    return;
                }
                playTrack(track);
            }
        });
        item.root.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                trackMenu(track);
                return true;
            }
        });
        return item.root;
    }

    // --------------------------------------------------------------- import

    /** Offered once per login: pull the whole cloud library onto this phone. */
    private void askImportIfNeeded() {
        if (importAsked) {
            return;
        }
        importAsked = true;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("同步云端音乐")
                .setMessage("要把云端账号里的音乐全部下载到本机吗？\n\n"
                        + "会保存到 Music/Melody 文件夹，系统音乐库和其他播放器都能直接看到。\n"
                        + "本机已有相同文件会自动跳过，不会重复下载。")
                .setPositiveButton("下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        fetchAndImport();
                    }
                })
                .setNegativeButton("以后再说", null)
                .show();
    }

    /** Pulls the remote list first, so the prompt already knows the count. */
    private void fetchAndImport() {
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject res = CloudApi.tracks(Cloud.server(), token);
                    final List<JSONObject> list = CloudImport.parse(res);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (list.isEmpty()) {
                                toast("云端还没有音乐");
                                return;
                            }
                            runImport(list);
                        }
                    });
                } catch (Exception e) {
                    final String message = messageOf(e);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("读取云端曲库失败：" + message);
                        }
                    });
                }
            }
        });
    }

    /** Entry point for the button on the library page. */
    private void startImport(final List<JSONObject> source) {
        if (locked) {
            toast("容量已超出免费额度，删除文件后才能下载");
            return;
        }
        if (source == null || source.isEmpty()) {
            toast("云端还没有音乐");
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("下载到本机")
                .setMessage("把云端 " + source.size() + " 个文件下载到 Music/Melody？\n\n"
                        + "本机已有相同文件时会自动跳过（按文件大小与格式比对，不只看标题）。")
                .setPositiveButton("开始下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        runImport(new ArrayList<JSONObject>(source));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void runImport(final List<JSONObject> list) {
        final TextView progress = new TextView(this);
        progress.setTextSize(M3.T_LABEL_M);
        progress.setTextColor(subColor);
        progress.setPadding(dp(8), dp(8), dp(8), dp(8));
        progress.setText("正在比对本地文件…");
        content.addView(progress, 0);

        CloudImport.start(this, list, new CloudImport.Listener() {
            @Override
            public void onStart(final int total, final int skip) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        progress.setText("正在下载 0/" + total
                                + (skip > 0 ? " · 本地已有 " + skip + " 个，将跳过" : ""));
                    }
                });
            }

            @Override
            public void onProgress(final int done, final int total, final String name) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        progress.setText("正在处理 " + done + "/" + total + " · " + name);
                    }
                });
            }

            @Override
            public void onDone(final int ok, final int fail, final int skipped,
                               final String folder) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        progress.setTextColor(fail == 0 ? subColor : scheme.error);
                        String extra = skipped > 0 ? "，跳过 " + skipped + " 个本地已有" : "";
                        progress.setText(fail == 0
                                ? "已下载 " + ok + " 个文件到 " + folder + extra
                                : "下载完成：成功 " + ok + "，失败 " + fail + extra);
                        toast(fail == 0
                                ? "已保存到 " + folder + extra
                                : "部分文件下载失败" + extra);
                    }
                });
            }
        });
    }

    private void loadProfile(final TextView quota, final ProgressBar bar,
                             final View admin) {
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject res = CloudApi.me(Cloud.server(), token);
                    final JSONObject user = res.getJSONObject("user");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            long used = user.optLong("used_bytes");
                            long total = Math.max(1, user.optLong("quota_bytes"));
                            String line = size(used) + " / " + size(total);
                            if (user.optBoolean("over_quota")) {
                                line += " · 超出免费额度";
                                quota.setTextColor(scheme.error);
                            } else if (user.optBoolean("cloud_expired")) {
                                long left = user.optLong("purge_days_left");
                                line += left > 0 ? " · 免费额度 · " + left + " 天后清理"
                                                 : " · 免费额度";
                                quota.setTextColor(scheme.error);
                            }
                            quota.setText(line);
                            bar.setProgress((int) Math.min(1000, used * 1000 / total));
                            admin.setVisibility(user.optBoolean("is_admin")
                                    ? View.VISIBLE : View.GONE);
                        }
                    });
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void loadTracks() {
        if (!Cloud.signedIn() || loading) {
            return;
        }
        loading = true;
        final String token = Cloud.token();
        final String base = Cloud.server();
        render();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                String error = null;
                boolean expiredNow = false;
                boolean lockedNow = false;
                long quotaNow = 0;
                long usedNow = 0;
                long purgeNow = 0;
                final List<JSONObject> found = new ArrayList<JSONObject>();
                try {
                    JSONObject res = CloudApi.tracks(base, token);
                    JSONArray array = res.optJSONArray("tracks");
                    if (array != null) {
                        for (int i = 0; i < array.length(); i++) {
                            found.add(array.getJSONObject(i));
                        }
                    }
                    JSONObject cloud = res.optJSONObject("cloud");
                    if (cloud != null) {
                        expiredNow = cloud.optBoolean("expired");
                        lockedNow = cloud.optBoolean("locked");
                        quotaNow = cloud.optLong("quota_bytes");
                        usedNow = cloud.optLong("used_bytes");
                        purgeNow = cloud.optLong("purge_days_left");
                    }
                } catch (CloudApi.ApiException e) {
                    if (e.is("cloud_expired")) {
                        expiredNow = true;
                    } else {
                        error = e.getMessage();
                    }
                    if (e.status == 401) {
                        Cloud.signOut();
                    }
                } catch (Exception e) {
                    error = "网络不可用，请检查连接";
                }
                final String failure = error;
                final boolean lapsed = expiredNow;
                final boolean lockedFlag = lockedNow;
                final long quotaValue = quotaNow;
                final long usedValue = usedNow;
                final long purgeValue = purgeNow;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        loading = false;
                        loaded = true;
                        expired = lapsed;
                        locked = lockedFlag;
                        cloudQuota = quotaValue;
                        cloudUsed = usedValue;
                        purgeDays = purgeValue;
                        tracks.clear();
                        tracks.addAll(found);
                        try {
                            render();
                        } catch (Throwable t) {
                            showStartupError(t);
                            return;
                        }
                        if (failure != null) {
                            toast(failure);
                        }
                    }
                });
            }
        });
    }

    // ----------------------------------------------------------------- player

    private void playTrack(JSONObject track) {
        final String id = track.optString("id");
        if (id.equals(playingId) && player != null) {
            togglePlay();
            return;
        }
        stopPlayer();
        playingId = id;
        playerTitle.setText(track.optString("title", ""));
        playerBar.setVisibility(View.VISIBLE);
        playerToggle.setText("…");

        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(this,
                    Uri.parse(CloudApi.streamUrl(Cloud.server(), id)),
                    CloudApi.authHeader(Cloud.token()));
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mediaPlayer) {
                    mediaPlayer.start();
                    playerToggle.setText("❚❚");
                    tick();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mediaPlayer) {
                    playerToggle.setText("▶");
                    playerSeek.setProgress(1000);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                    toast("这个格式无法直接播放，可长按下载到本地");
                    playerToggle.setText("▶");
                    return true;
                }
            });
            mp.prepareAsync();
            player = mp;
            render();
        } catch (Exception e) {
            toast("无法播放：" + messageOf(e));
            playingId = null;
            playerBar.setVisibility(View.GONE);
        }
    }

    private void togglePlay() {
        if (player == null) {
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                playerToggle.setText("▶");
            } else {
                player.start();
                playerToggle.setText("❚❚");
                tick();
            }
        } catch (Exception ignored) {
        }
    }

    private void tick() {
        if (ticking) {
            return;
        }
        ticking = true;
        scheduleTick();
    }

    private void scheduleTick() {
        if (player == null) {
            ticking = false;
            return;
        }
        try {
            if (player.isPlaying() && player.getDuration() > 0) {
                playerSeek.setProgress(player.getCurrentPosition() * 1000 / player.getDuration());
            }
        } catch (Exception ignored) {
        }
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                scheduleTick();
            }
        }, 500);
    }

    private void stopPlayer() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        ticking = false;
        playingId = null;
    }

    // ---------------------------------------------------------------- covers

    /** Loads one poster into the row's leading square, from cache when possible. */
    private void loadCover(final FrameLayout host, final String id) {
        Bitmap cached = covers.get(id);
        if (cached != null) {
            attachCover(host, cached);
            return;
        }
        coverPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final byte[] data = CloudApi.cover(Cloud.server(), Cloud.token(), id);
                    if (data == null || data.length == 0) {
                        return;
                    }
                    final Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bitmap == null) {
                        return;
                    }
                    covers.put(id, bitmap);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            attachCover(host, bitmap);
                        }
                    });
                } catch (Throwable ignored) {
                    // no cover: the icon placeholder stays
                }
            }
        });
    }

    private void attachCover(FrameLayout host, Bitmap bitmap) {
        if (host == null || bitmap == null || bitmap.isRecycled()) {
            return;
        }
        host.removeAllViews();
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageBitmap(bitmap);
        host.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        host.setClipToOutline(true);
    }

    @Override
    protected void onDestroy() {
        stopPlayer();
        pool.shutdownNow();
        coverPool.shutdownNow();
        super.onDestroy();
    }

    // ----------------------------------------------------------------- upload

    /** Inline redemption, so a lapsed account can recover in one step. */
    private void showRedeem() {
        final Sheet sheet = Sheet.create(this, scheme, "兑换存储空间")
                .subtitle("卡密由管理员发放，一张只能使用一次");
        final EditText field = M3.textField(this, scheme, "XXXX-XXXX-XXXX-XXXX", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        sheet.body().addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView error = M3.text(this, scheme, "", M3.T_LABEL_M, scheme.error);
        LinearLayout.LayoutParams errorParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errorParams.topMargin = dp(M3.S1);
        sheet.body().addView(error, errorParams);

        sheet.secondary("取消", null);
        final Sheet panel = sheet;
        sheet.primary("兑换", new Runnable() {
            @Override
            public void run() {
                final String code = field.getText().toString().trim();
                if (code.isEmpty()) {
                    error.setText("请输入卡密");
                    return;
                }
                panel.setPrimaryEnabled(false);
                panel.setPrimaryText("兑换中…");
                final String base = Cloud.server();
                final String token = Cloud.token();
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        String message;
                        long days = 0;
                        boolean ok = false;
                        try {
                            JSONObject res = CloudApi.redeemCard(base, token, code);
                            ok = true;
                            days = res.optLong("days_left");
                            message = days > 0
                                    ? "兑换成功，云盘已恢复，还剩 " + days + " 天"
                                    : "兑换成功，云盘已恢复";
                        } catch (Exception e) {
                            message = e.getMessage() == null ? "兑换失败" : e.getMessage();
                        }
                        final String text = message;
                        final boolean done = ok;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!done) {
                                    panel.setPrimaryEnabled(true);
                                    panel.setPrimaryText("兑换");
                                    error.setText(text);
                                    return;
                                }
                                panel.dismiss();
                                expired = false;
                                toast(text);
                                loadTracks();
                            }
                        });
                    }
                });
            }
        });
        sheet.show();
    }

    private void openCardShop() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse(Cloud.CARD_SHOP)));
        } catch (Exception e) {
            toast("没有可用的浏览器");
        }
    }

    /** Opens the library picker: what the home screen shows, not a file browser. */
    private void pickForUpload() {
        if (!Cloud.signedIn()) {
            toast("请先登录云账号");
            return;
        }
        if (locked) {
            toast("容量已超出免费额度，请先删除文件");
            return;
        }
        try {
            startActivityForResult(new Intent(this, UploadPickActivity.class),
                    REQ_PICK_UPLOAD);
        } catch (Throwable t) {
            toast("无法打开选择器：" + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_UPLOAD && resultCode == RESULT_OK) {
            // Rows were uploaded with posters and CC tracks already; just read
            // the list again so the screen reflects what is now in the account.
            loadTracks();
        }
    }

    // ------------------------------------------------------------------- menu

    private void trackMenu(final JSONObject track) {
        final String[] items = {"下载到本地", "从云端删除"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(track.optString("title", ""))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            download(track);
                        } else {
                            confirmDelete(track);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void download(final JSONObject track) {
        final String id = track.optString("id");
        final String name = safeFileName(track.optString("title", "audio")) + "."
                + track.optString("ext", "mp3");
        toast("开始下载…");
        final String token = Cloud.token();
        final String base = Cloud.server();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                String error = null;
                File target = null;
                try {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_MUSIC), "Melody Cloud");
                    if (!dir.exists() && !dir.mkdirs()) {
                        dir = new File(getExternalFilesDir(null), "cloud");
                        dir.mkdirs();
                    }
                    target = new File(dir, name);
                    CloudApi.download(base, token, id, target, null);
                    if (track.optBoolean("has_subtitle", false)) {
                        // Keep the pair together: the player looks for the
                        // subtitle by file name, not by database row.
                        String subExt = track.optString("subtitle_ext", "srt");
                        int dot = name.lastIndexOf('.');
                        String stem = dot <= 0 ? name : name.substring(0, dot);
                        File subFile = new File(dir, stem + "." + subExt);
                        FileOutputStream subOut = null;
                        try {
                            subOut = new FileOutputStream(subFile);
                            CloudApi.downloadSubtitle(base, token, id, subOut);
                            subOut.flush();
                        } catch (Throwable ignored) {
                            subFile.delete();
                        } finally {
                            if (subOut != null) {
                                try {
                                    subOut.close();
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    error = messageOf(e);
                }
                final String failure = error;
                final File saved = target;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (failure == null) {
                            toast("已保存到 " + saved.getParentFile().getName() + "/" + saved.getName());
                        } else {
                            toast("下载失败：" + failure);
                        }
                    }
                });
            }
        });
    }

    private void confirmDelete(final JSONObject track) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("从云端删除《" + track.optString("title") + "》？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        remove(track.optString("id"));
                    }
                })
                .show();
    }

    private void remove(final String id) {
        final String token = Cloud.token();
        final String base = Cloud.server();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                String error = null;
                try {
                    CloudApi.delete(base, token, id);
                } catch (Exception e) {
                    error = messageOf(e);
                }
                final String failure = error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (failure == null) {
                            if (id.equals(playingId)) {
                                stopPlayer();
                                playerBar.setVisibility(View.GONE);
                            }
                            toast("已删除");
                            loadTracks();
                        } else {
                            toast(failure);
                        }
                    }
                });
            }
        });
    }

    private void confirmSignOut() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("退出当前账号？本机不再保存登录状态。")
                .setNegativeButton("取消", null)
                .setPositiveButton("退出", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String token = Cloud.token();
                        final String base = Cloud.server();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                CloudApi.logout(base, token);
                            }
                        });
                        Cloud.signOut();
                        tracks.clear();
                        announces.clear();
                        announcesLoaded = false;
                        stopPlayer();
                        playerBar.setVisibility(View.GONE);
                        render();
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- helpers

    private String safeFileName(String name) {
        String value = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (value.isEmpty()) {
            value = "audio";
        }
        return value.length() > 60 ? value.substring(0, 60) : value;
    }

    private static String size(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        String[] units = {"B", "KB", "MB", "GB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return (unit == 0 ? String.valueOf((int) value)
                : String.format(java.util.Locale.US, value < 10 ? "%.1f" : "%.0f", value))
                + " " + units[unit];
    }

    private static String messageOf(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "网络异常，请稍后再试";
        }
        return message;
    }
}
