package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.Controls;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Generate cards: random batch, one hand-written code, or a pasted list.
 *
 * <p>Every choice is a project control: counts and lengths are segmented
 * pills, the redemption mode is a pill pair, capacity is a pill row plus a
 * text prompt, validity is a pill row plus the custom calendar. The live
 * preview shows what a code will look like before anything is written.</p>
 *
 * <p>Custom codes skip the prefix/length rules on the server; the quota,
 * expiry and mode still apply to every code in the batch.</p>
 */
public final class CardCreateSheet {

    public interface OnCreated {
        void onCreated(String batchId, int count);
    }

    private static final String[] COUNT_LABELS = {"1", "10", "50", "自定义"};
    private static final int[] COUNT_VALUES = {1, 10, 50, 0};
    private static final String[] LENGTH_LABELS = {"12", "16", "20"};
    private static final int[] LENGTH_VALUES = {12, 16, 20};
    private static final String[] EXPIRY_LABELS = {"7 天", "30 天", "90 天", "1 年", "不限"};
    private static final int[] EXPIRY_VALUES = {7, 30, 90, 365, 0};
    private static final String[] QUOTA_LABELS = {"16 MB", "512 MB", "2 GB", "自定义"};
    private static final int[] QUOTA_VALUES = {16, 512, 2048, 0};
    private static final String[] MODE_LABELS = {"叠加", "覆盖"};
    private static final String[] MODE_KEYS = {"add", "set"};
    private static final String[] SOURCE_LABELS = {"随机", "自定义", "批量导入"};

    private final Activity activity;
    private final M3.Palette scheme;
    private final OnCreated callback;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Sheet sheet;
    private TextView countHint;
    private TextView importHint;
    private TextView preview;
    private TextView summary;
    private TextView error;

    private LinearLayout randomBox;
    private LinearLayout customBox;
    private LinearLayout importBox;
    private EditText prefixField;
    private EditText noteField;
    private EditText customField;
    private EditText importField;

    private int source;              // 0 random, 1 custom, 2 paste
    private String mode = "add";     // add = stack, set = replace
    private int count = 10;
    private int length = 16;
    private int validDays = 30;
    private int quotaMb = 512;
    private String quotaText = "512 MB";

    public CardCreateSheet(Activity activity, M3.Palette scheme, OnCreated callback) {
        this.activity = activity;
        this.scheme = scheme;
        this.callback = callback;
    }

    private int dp(float value) {
        return M3.dp(activity, value);
    }

    public void show() {
        sheet = Sheet.create(activity, scheme, "生成卡密");
        sheet.subtitle("一次最多 500 张，生成后可复制或导出");

        // ---- what the code does on redemption
        sheet.label("兑换方式");
        sheet.body().addView(Controls.segmented(activity, scheme, MODE_LABELS, 0,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        mode = MODE_KEYS[index];
                        refreshPreview();
                    }
                }), match());
        hint(sheet.body(), "叠加：在用户当前配额上增加；覆盖：直接把配额改成卡面值（可能变小）");

        // ---- where the code text comes from
        sheet.label("卡密来源");
        sheet.body().addView(Controls.segmented(activity, scheme, SOURCE_LABELS, 0,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        source = index;
                        applySource();
                    }
                }), match());

        buildRandomBox();
        buildCustomBox();
        buildImportBox();
        applySource();

        // ---- how long the account keeps the quota once the card is used
        sheet.label("激活后可用");
        sheet.body().addView(Controls.segmented(activity, scheme, EXPIRY_LABELS, 1,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        validDays = EXPIRY_VALUES[index];
                        refreshPreview();
                    }
                }));
        sheet.hint("从用户兑换（激活）那一刻开始计时，卡密本身不会过期。");

        // ---- quota
        sheet.label("存储空间");
        sheet.body().addView(Controls.segmented(activity, scheme, QUOTA_LABELS, 1,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        if (QUOTA_VALUES[index] == 0) {
                            Sheet.prompt(activity, scheme, "自定义容量（MB）", "16 - 131072",
                                    String.valueOf(quotaMb), InputType.TYPE_CLASS_NUMBER,
                                    new Sheet.OnText() {
                                        @Override
                                        public void onText(String value) {
                                            int parsed = parseInt(value, 16);
                                            if (parsed < 16 || parsed > 131072) {
                                                Sheet.snack(activity, scheme,
                                                        "容量需在 16 MB 到 128 GB 之间");
                                                return;
                                            }
                                            quotaMb = parsed;
                                            quotaText = Card.size((long) parsed * 1024 * 1024);
                                            refreshPreview();
                                        }
                                    });
                        } else {
                            quotaMb = QUOTA_VALUES[index];
                            quotaText = QUOTA_LABELS[index];
                            refreshPreview();
                        }
                    }
                }));
        hint(sheet.body(), "每张卡带的容量，按上面的方式叠加或覆盖");

        // ---- note
        sheet.label("备注（可选）");
        noteField = M3.textField(activity, scheme, "例如 双十一活动 / 代理 A", "",
                InputType.TYPE_CLASS_TEXT);
        sheet.body().addView(noteField);

        buildPreview();

        error = M3.text(activity, scheme, "", M3.T_LABEL_M, scheme.error);
        LinearLayout.LayoutParams errorParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errorParams.topMargin = dp(M3.S2);
        sheet.body().addView(error, errorParams);

        refreshPreview();

        sheet.onDismiss(new Runnable() {
            @Override
            public void run() {
                pool.shutdownNow();
            }
        });
        sheet.secondary("取消", null);
        sheet.primary("生成", new Runnable() {
            @Override
            public void run() {
                submit();
            }
        });
        sheet.show();
    }

    // ----------------------------------------------------------------- blocks

    private void buildRandomBox() {
        randomBox = new LinearLayout(activity);
        randomBox.setOrientation(LinearLayout.VERTICAL);

        TextView countLabel = M3.text(activity, scheme, "数量", M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.topMargin = dp(M3.S3);
        randomBox.addView(countLabel, labelParams);

        randomBox.addView(Controls.segmented(activity, scheme, COUNT_LABELS, 1,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        if (COUNT_VALUES[index] == 0) {
                            Sheet.prompt(activity, scheme, "自定义数量", "1 - 500",
                                    String.valueOf(count), InputType.TYPE_CLASS_NUMBER,
                                    new Sheet.OnText() {
                                        @Override
                                        public void onText(String value) {
                                            int parsed = parseInt(value, 10);
                                            if (parsed < 1 || parsed > 500) {
                                                Sheet.snack(activity, scheme, "数量需在 1-500 之间");
                                                return;
                                            }
                                            count = parsed;
                                            refreshPreview();
                                        }
                                    });
                        } else {
                            count = COUNT_VALUES[index];
                            refreshPreview();
                        }
                    }
                }), match());
        countHint = hint(randomBox, "当前 " + count + " 张");

        TextView prefixLabel = M3.text(activity, scheme, "前缀（可选）", M3.T_LABEL_M,
                scheme.muted());
        LinearLayout.LayoutParams prefixLabelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prefixLabelParams.topMargin = dp(M3.S3);
        randomBox.addView(prefixLabel, prefixLabelParams);

        prefixField = M3.textField(activity, scheme, "例如 VIP，只支持字母和数字", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        prefixField.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(8)});
        randomBox.addView(prefixField);
        hint(randomBox, "卡密会以 前缀-XXXX-XXXX 的形式展示，便于区分渠道");

        TextView lengthLabel = M3.text(activity, scheme, "随机位数", M3.T_LABEL_M,
                scheme.muted());
        LinearLayout.LayoutParams lengthLabelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lengthLabelParams.topMargin = dp(M3.S3);
        randomBox.addView(lengthLabel, lengthLabelParams);

        randomBox.addView(Controls.segmented(activity, scheme, LENGTH_LABELS, 1,
                new Controls.OnIndex() {
                    @Override
                    public void onIndex(int index) {
                        length = LENGTH_VALUES[index];
                        refreshPreview();
                    }
                }), match());
        hint(randomBox, "位数越多越难猜，默认 16 位");

        prefixField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refreshPreview();
            }
        });

        sheet.body().addView(randomBox, match());
    }

    private void buildCustomBox() {
        customBox = new LinearLayout(activity);
        customBox.setOrientation(LinearLayout.VERTICAL);

        TextView label = M3.text(activity, scheme, "卡密内容", M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.topMargin = dp(M3.S3);
        customBox.addView(label, labelParams);

        customField = M3.textField(activity, scheme, "例如 VIP2026SPRING", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        customField.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(28)});
        customBox.addView(customField);
        hint(customBox, "8-28 位，只能用 A-Z 和 0-9；会按每 4 位加短横展示");

        customField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refreshPreview();
            }
        });

        sheet.body().addView(customBox, match());
    }

    private void buildImportBox() {
        importBox = new LinearLayout(activity);
        importBox.setOrientation(LinearLayout.VERTICAL);

        TextView label = M3.text(activity, scheme, "粘贴卡密", M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.topMargin = dp(M3.S3);
        importBox.addView(label, labelParams);

        importField = new EditText(activity);
        importField.setHint("每行一个，也可以逗号分隔");
        importField.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_BODY_M);
        importField.setTextColor(scheme.onSurface);
        importField.setHintTextColor(M3.withAlpha(scheme.onSurfaceVariant, 0.9f));
        importField.setGravity(Gravity.TOP | Gravity.START);
        importField.setSingleLine(false);
        importField.setMinLines(5);
        importField.setMaxLines(9);
        importField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        importField.setBackground(M3.fill(activity, scheme.surfaceContainerHigh, M3.R_SM));
        importField.setPadding(dp(M3.S4), dp(M3.S3), dp(M3.S4), dp(M3.S3));
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fieldParams.topMargin = dp(M3.S1);
        importBox.addView(importField, fieldParams);

        importHint = hint(importBox, "格式：8-28 位 A-Z / 0-9；重复与已存在的会自动跳过");

        importField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refreshPreview();
            }
        });

        sheet.body().addView(importBox, match());
    }

    private void buildPreview() {
        LinearLayout card = sheet.card(M3.S4);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(M3.S4);
        sheet.body().addView(card, cardParams);

        card.addView(M3.text(activity, scheme, "预览", M3.T_LABEL_S, scheme.faint()));

        preview = M3.text(activity, scheme, "", M3.T_TITLE_S, scheme.onSurface);
        preview.setTypeface(Card.mono());
        preview.setLetterSpacing(0.02f);
        preview.setSingleLine(true);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        previewParams.topMargin = dp(M3.S1);
        card.addView(preview, previewParams);

        summary = M3.text(activity, scheme, "", M3.T_LABEL_S, scheme.muted());
        LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        summaryParams.topMargin = dp(M3.S1);
        card.addView(summary, summaryParams);
    }

    private void applySource() {
        if (randomBox == null) {
            return;
        }
        randomBox.setVisibility(source == 0 ? View.VISIBLE : View.GONE);
        customBox.setVisibility(source == 1 ? View.VISIBLE : View.GONE);
        importBox.setVisibility(source == 2 ? View.VISIBLE : View.GONE);
        refreshPreview();
    }

    // ------------------------------------------------------------------ state

    private void refreshPreview() {
        if (preview == null) {
            return;
        }
        if (countHint != null) {
            countHint.setText("当前 " + count + " 张");
        }

        String sample;
        int batchCount;
        if (source == 0) {
            String prefix = normalisePrefix(prefixField == null
                    ? "" : prefixField.getText().toString());
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < length; i++) {
                body.append('X');
            }
            sample = format(prefix + body);
            batchCount = count;
        } else if (source == 1) {
            String raw = customField == null ? "" : normaliseCode(customField.getText().toString());
            sample = raw.isEmpty() ? "VIP2-026S-PRIN-GXXX" : format(raw);
            batchCount = 1;
        } else {
            List<String> codes = parseImport();
            sample = codes.isEmpty() ? "每行一个卡密" : format(codes.get(0));
            batchCount = codes.size();
            if (importHint != null) {
                importHint.setText(codes.isEmpty()
                        ? "格式：8-28 位 A-Z / 0-9；重复与已存在的会自动跳过"
                        : "已识别 " + codes.size() + " 个卡密");
            }
        }

        preview.setText(sample);
        String expiry = validDays == 0 ? "不限时长" : "激活后 " + validDays + " 天";
        summary.setText(String.format(Locale.CHINA, "%d 张 · 每张 %s · %s · %s",
                batchCount, quotaText, expiry, "add".equals(mode) ? "叠加" : "覆盖"));

        if (source == 0) {
            int totalLen = normalisePrefix(prefixField.getText().toString()).length() + length;
            error.setText(totalLen > 28 ? "前缀加随机位不能超过 28 位" : "");
        } else if (source == 2) {
            error.setText(importField.getText().toString().trim().isEmpty()
                    ? "" : (parseImport().isEmpty() ? "没有识别到合法卡密" : ""));
        } else {
            error.setText("");
        }
    }

    private void submit() {
        if (quotaMb < 16 || quotaMb > 131072) {
            error.setText("容量需在 16 MB 到 128 GB 之间");
            return;
        }

        final List<String> customCodes;
        if (source == 1) {
            String raw = normaliseCode(customField.getText().toString());
            if (raw.length() < 8 || raw.length() > 28) {
                error.setText("卡密需为 8-28 位字母或数字");
                customField.requestFocus();
                return;
            }
            customCodes = new ArrayList<String>();
            customCodes.add(raw);
        } else if (source == 2) {
            customCodes = parseImport();
            if (customCodes.isEmpty()) {
                error.setText("请至少粘贴一个合法卡密");
                importField.requestFocus();
                return;
            }
            if (customCodes.size() > 500) {
                error.setText("一次最多导入 500 个");
                return;
            }
        } else {
            customCodes = null;
            String prefix = normalisePrefix(prefixField.getText().toString());
            if (prefix.length() + length > 28) {
                error.setText("前缀加随机位不能超过 28 位");
                return;
            }
            if (count < 1 || count > 500) {
                error.setText("数量需在 1-500 之间");
                return;
            }
        }
        error.setText("");
        sheet.setPrimaryEnabled(false);
        sheet.setPrimaryText("生成中…");

        final String base = Cloud.server();
        final String token = Cloud.token();
        final String note = noteField.getText().toString().trim();
        final int days = validDays;
        final String prefix = normalisePrefix(prefixField == null ? ""
                : prefixField.getText().toString());

        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("quota_mb", quotaMb);
                    body.put("valid_days", days);
                    body.put("mode", mode);
                    body.put("note", note);
                    if (customCodes != null) {
                        JSONArray array = new JSONArray();
                        for (String code : customCodes) {
                            array.put(code);
                        }
                        body.put("codes", array);
                        body.put("count", customCodes.size());
                        body.put("prefix", "");
                        body.put("length", 16);
                    } else {
                        body.put("count", count);
                        body.put("prefix", prefix);
                        body.put("length", length);
                    }
                    final JSONObject res = CardApi.create(base, token, body);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) {
                                callback.onCreated(res.optString("batch_id"),
                                        res.optInt("count"));
                            }
                            showResult(res);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            sheet.setPrimaryEnabled(true);
                            sheet.setPrimaryText("生成");
                            error.setText(messageOf(e));
                        }
                    });
                }
            }
        });
    }

    private void showResult(JSONObject res) {
        sheet.dismiss();
        JSONArray codes = res.optJSONArray("codes");
        final List<String> list = new ArrayList<String>();
        if (codes != null) {
            for (int i = 0; i < codes.length(); i++) {
                list.add(codes.optString(i));
            }
        }
        JSONArray skipped = res.optJSONArray("skipped");
        int skippedCount = skipped == null ? 0 : skipped.length();

        final Sheet result = Sheet.create(activity, scheme, "已生成 " + list.size() + " 张");
        result.subtitle("批次 " + CardActivity.formatBatch(res.optString("batch_id"))
                + " · 每张 " + Card.size(res.optLong("quota_bytes"))
                + " · " + ("add".equals(res.optString("mode")) ? "叠加" : "覆盖"));

        LinearLayout box = result.card(M3.S3);
        for (int i = 0; i < list.size(); i++) {
            TextView code = M3.text(activity, scheme, list.get(i), M3.T_BODY_M,
                    scheme.onSurface);
            code.setTypeface(Card.mono());
            code.setLetterSpacing(0.02f);
            code.setPadding(0, dp(M3.S1), 0, dp(M3.S1));
            box.addView(code);
        }
        result.body().addView(box);

        if (skippedCount > 0) {
            result.hint("有 " + skippedCount + " 个卡密已存在，已跳过");
        }
        result.hint("复制后发给用户，对方在「设置 · 云端」里兑换");

        result.secondary("关闭", null);
        result.primary("复制全部", new Runnable() {
            @Override
            public void run() {
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < list.size(); i++) {
                    text.append(list.get(i)).append('\n');
                }
                android.content.ClipboardManager clipboard =
                        (android.content.ClipboardManager) activity
                                .getSystemService(Activity.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(android.content.ClipData
                            .newPlainText("卡密", text.toString().trim()));
                }
                Sheet.snack(activity, scheme, "已复制 " + list.size() + " 个卡密");
            }
        });
        result.show();
    }

    // ----------------------------------------------------------------- helpers

    private LinearLayout.LayoutParams match() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView hint(LinearLayout parent, String text) {
        TextView view = M3.text(activity, scheme, text, M3.T_LABEL_S, scheme.faint());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S1);
        params.bottomMargin = dp(M3.S2);
        parent.addView(view, params);
        return view;
    }

    /** Splits a pasted blob on newlines, commas and semicolons. */
    private List<String> parseImport() {
        List<String> out = new ArrayList<String>();
        if (importField == null) {
            return out;
        }
        String raw = importField.getText().toString();
        Set<String> seen = new LinkedHashSet<String>();
        for (String token : raw.split("[\\s,，;；]+")) {
            String code = normaliseCode(token);
            if (code.length() >= 8 && code.length() <= 28) {
                seen.add(code);
            }
        }
        out.addAll(seen);
        return out;
    }

    private static String normaliseCode(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.US);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String normalisePrefix(String raw) {
        String code = normaliseCode(raw);
        return code.length() > 8 ? code.substring(0, 8) : code;
    }

    /** 4-char groups, same shape the server and the list use. */
    private static String format(String code) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < code.length(); i += 4) {
            if (i > 0) {
                out.append('-');
            }
            out.append(code, i, Math.min(code.length(), i + 4));
        }
        return out.toString();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String messageOf(Exception e) {
        if (e instanceof CloudApi.ApiException) {
            return e.getMessage();
        }
        return "网络不可用，请检查连接";
    }
}
