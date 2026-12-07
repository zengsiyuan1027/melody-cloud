package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.CalendarSheet;
import cn.zengsiyuan.musicplayer.ui.Controls;
import cn.zengsiyuan.musicplayer.ui.Dropdown;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Compose / edit one announcement.
 *
 * <p>Same rules as the card console: no {@code AlertDialog}, no
 * {@code DatePicker}. The level is a segmented control, the expiry is a
 * {@link Dropdown} that hands off to {@link CalendarSheet}, and the whole form
 * lives in a {@link Sheet} so the list behind it keeps its scroll position.</p>
 */
final class AnnounceSheet {

    private static final String[] LEVELS = {"通知", "重要", "警告"};
    private static final String[] LEVEL_KEYS = {"info", "important", "warning"};

    private AnnounceSheet() {
    }

    static void open(final Activity activity, final M3.Palette scheme,
                     final JSONObject existing, final Runnable onChanged) {
        final boolean editing = existing != null;
        final int id = editing ? existing.optInt("id") : 0;

        final Sheet sheet = Sheet.create(activity, scheme,
                editing ? "编辑公告" : "发布公告")
                .subtitle(editing ? "保存后立即同步给所有用户"
                        : "发布后所有已登录用户都能看到");
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        sheet.onDismiss(new Runnable() {
            @Override
            public void run() {
                pool.shutdownNow();
            }
        });

        sheet.label("标题");
        final EditText title = M3.textField(activity, scheme, "一句话说清发生了什么",
                editing ? existing.optString("title") : "", InputType.TYPE_CLASS_TEXT);
        sheet.body().addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sheet.label("内容");
        final EditText body = new EditText(activity);
        body.setText(editing ? existing.optString("body") : "");
        body.setHint("详细说明，可换行");
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_BODY_M);
        body.setTextColor(scheme.onSurface);
        body.setHintTextColor(M3.withAlpha(scheme.onSurfaceVariant, 0.9f));
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setSingleLine(false);
        body.setMinLines(5);
        body.setMaxLines(9);
        body.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setBackground(M3.fill(activity, scheme.surfaceContainerHigh, M3.R_SM));
        body.setPadding(Sheet.dp(activity, M3.S4), Sheet.dp(activity, M3.S3),
                Sheet.dp(activity, M3.S4), Sheet.dp(activity, M3.S3));
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = Sheet.dp(activity, M3.S1);
        sheet.body().addView(body, bodyParams);

        sheet.label("类型");
        final int[] level = {indexOf(editing ? existing.optString("level") : "info")};
        LinearLayout segments = Controls.segmented(activity, scheme, LEVELS, level[0],
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        level[0] = index;
                    }
                });
        sheet.body().addView(segments, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sheet.body().addView(spacer(activity, 8));

        final boolean[] pinned = {editing && existing.optBoolean("pinned")};
        final LinearLayout pinRow = Controls.formRow(activity, scheme, "置顶",
                pinned[0] ? "是" : "否", null);
        pinRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pinned[0] = !pinned[0];
                Controls.setRowValue(pinRow, pinned[0] ? "是" : "否");
            }
        });
        sheet.body().addView(pinRow);

        final long[] expires = {editing ? existing.optLong("expires_at") : 0L};
        final LinearLayout expiryRow = Controls.formRow(activity, scheme, "有效期",
                expiryLabel(expires[0]), null);
        expiryRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<Dropdown.Option> options = new ArrayList<Dropdown.Option>();
                options.add(new Dropdown.Option("0", "长期有效", "不自动下线，手动撤下"));
                options.add(new Dropdown.Option("pick", "选择日期…", "当天 23:59 自动下线"));
                Dropdown.single(activity, scheme, "有效期", options, "0",
                        new Dropdown.OnPick() {
                            @Override
                            public void onPick(String choice) {
                                if (!"pick".equals(choice)) {
                                    expires[0] = 0;
                                    Controls.setRowValue(expiryRow, "长期有效");
                                    return;
                                }
                                CalendarSheet.pick(activity, scheme, expires[0],
                                        new CalendarSheet.OnDate() {
                                            @Override
                                            public void onDate(long millis, String iso) {
                                                // expire at the end of the chosen day
                                                expires[0] = millis / 1000L + 86399L;
                                                Controls.setRowValue(expiryRow, iso);
                                            }
                                        });
                            }
                        });
            }
        });
        sheet.body().addView(expiryRow);

        final boolean[] live = {!editing || existing.optBoolean("active")};
        if (editing) {
            final LinearLayout stateRow = Controls.formRow(activity, scheme, "状态",
                    live[0] ? "生效中" : "已下线", null);
            stateRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    live[0] = !live[0];
                    Controls.setRowValue(stateRow, live[0] ? "生效中" : "已下线");
                }
            });
            sheet.body().addView(stateRow);
        }

        final TextView error = M3.text(activity, scheme, "", M3.T_LABEL_M, scheme.error);
        LinearLayout.LayoutParams errorParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errorParams.topMargin = Sheet.dp(activity, M3.S2);
        sheet.body().addView(error, errorParams);

        if (editing) {
            TextView delete = M3.button(activity, scheme, "删除这条公告", M3.BUTTON_TEXT);
            delete.setTextColor(scheme.error);
            delete.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
            delete.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            delete.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Sheet.confirm(activity, scheme, "删除公告",
                            "删除后无法恢复，客户端也不会再看到它。", "删除", true,
                            new Runnable() {
                                @Override
                                public void run() {
                                    pool.execute(new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                CloudApi.adminAnnounceDelete(Cloud.server(),
                                                        Cloud.token(), id);
                                                activity.runOnUiThread(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        sheet.dismiss();
                                                        Sheet.snack(activity, scheme, "已删除");
                                                        if (onChanged != null) {
                                                            onChanged.run();
                                                        }
                                                    }
                                                });
                                            } catch (final Exception e) {
                                                activity.runOnUiThread(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        error.setText(messageOf(e));
                                                    }
                                                });
                                            }
                                        }
                                    });
                                }
                            });
                }
            });
            LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            deleteParams.topMargin = Sheet.dp(activity, M3.S2);
            sheet.body().addView(delete, deleteParams);
        }

        sheet.secondary("取消", null);
        sheet.primary(editing ? "保存" : "发布", new Runnable() {
            @Override
            public void run() {
                final String titleText = title.getText().toString().trim();
                final String bodyText = body.getText().toString().trim();
                if (titleText.isEmpty()) {
                    error.setText("请填写标题");
                    title.requestFocus();
                    return;
                }
                if (titleText.length() > 80) {
                    error.setText("标题最多 80 个字");
                    title.requestFocus();
                    return;
                }
                if (bodyText.isEmpty()) {
                    error.setText("请填写内容");
                    body.requestFocus();
                    return;
                }
                if (bodyText.length() > 2000) {
                    error.setText("内容最多 2000 个字");
                    return;
                }
                error.setText("");

                final JSONObject payload = new JSONObject();
                try {
                    payload.put("title", titleText);
                    payload.put("body", bodyText);
                    payload.put("level", LEVEL_KEYS[level[0]]);
                    payload.put("pinned", pinned[0]);
                    payload.put("expires_at", expires[0]);
                    if (editing) {
                        payload.put("active", live[0]);
                    }
                } catch (Exception ignored) {
                }

                sheet.setPrimaryEnabled(false);
                sheet.setPrimaryText(editing ? "保存中…" : "发布中…");
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (editing) {
                                CloudApi.adminAnnounceUpdate(Cloud.server(), Cloud.token(),
                                        id, payload);
                            } else {
                                CloudApi.adminAnnounceCreate(Cloud.server(), Cloud.token(),
                                        payload);
                            }
                            activity.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sheet.dismiss();
                                    Sheet.snack(activity, scheme, editing ? "已保存" : "已发布");
                                    if (onChanged != null) {
                                        onChanged.run();
                                    }
                                }
                            });
                        } catch (final Exception e) {
                            activity.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sheet.setPrimaryEnabled(true);
                                    sheet.setPrimaryText(editing ? "保存" : "发布");
                                    error.setText(messageOf(e));
                                }
                            });
                        }
                    }
                });
            }
        });
        sheet.show();
        title.requestFocus();
    }

    private static int indexOf(String level) {
        for (int i = 0; i < LEVEL_KEYS.length; i++) {
            if (LEVEL_KEYS[i].equals(level)) {
                return i;
            }
        }
        return 0;
    }

    private static String expiryLabel(long seconds) {
        if (seconds <= 0) {
            return "长期有效";
        }
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                .format(new Date(seconds * 1000L));
    }

    private static View spacer(Activity activity, int dp) {
        View view = new View(activity);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, Sheet.dp(activity, dp)));
        return view;
    }

    private static String messageOf(Throwable t) {
        String message = t == null ? null : t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "请求失败，请稍后再试";
        }
        return message;
    }
}
