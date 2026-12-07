package cn.zengsiyuan.musicplayer.cloud;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.zengsiyuan.musicplayer.ui.Dropdown;
import cn.zengsiyuan.musicplayer.ui.M3;
import cn.zengsiyuan.musicplayer.ui.Sheet;

/**
 * Single-card detail: credentials, lifecycle facts and the event history.
 *
 * <p>Reads the card from the list row immediately so opening is instant, then
 * refreshes with the server's event log. Actions stay hidden for cards that
 * can no longer change state, which is cheaper to explain than a disabled
 * button.</p>
 */
public final class CardDetailSheet {

    public interface OnChanged {
        void onChanged();
    }

    private final Activity activity;
    private final M3.Palette scheme;
    private final Card seed;
    private final OnChanged callback;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Sheet sheet;
    private Card card;

    public CardDetailSheet(Activity activity, M3.Palette scheme, Card card,
                           OnChanged callback) {
        this.activity = activity;
        this.scheme = scheme;
        this.seed = card;
        this.card = card;
        this.callback = callback;
    }

    private int dp(float value) {
        return M3.dp(activity, value);
    }

    public void show() {
        sheet = Sheet.create(activity, scheme, "卡密详情");
        render();
        sheet.secondary("关闭", null);
        sheet.primary("复制卡密", new Runnable() {
            @Override
            public void run() {
                ClipboardManager clipboard =
                        (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("卡密", card.code));
                }
                Sheet.snack(activity, scheme, "已复制");
            }
        });
        sheet.onDismiss(new Runnable() {
            @Override
            public void run() {
                pool.shutdownNow();
            }
        });
        sheet.show();
        loadDetail();
    }

    private void loadDetail() {
        final String base = Cloud.server();
        final String token = Cloud.token();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = CardApi.detail(base, token, card.rawCode);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            card = Card.from(res);
                            render();
                        }
                    });
                } catch (Exception ignored) {
                    // keep the seed row; the list data is still accurate
                }
            }
        });
    }

    private void render() {
        if (sheet == null) {
            return;
        }
        sheet.clearBody();

        // ---- code block
        LinearLayout block = sheet.card(M3.S4);
        TextView code = M3.text(activity, scheme, card.code, M3.T_TITLE_L, scheme.onSurface);
        code.setTypeface(Card.mono());
        code.setLetterSpacing(0.04f);
        code.setGravity(Gravity.CENTER);
        block.addView(code);

        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.topMargin = dp(M3.S2);
        block.addView(chips, chipParams);
        chips.addView(M3.chip(activity, scheme, card.statusLabel(),
                card.statusContainer(scheme), card.statusColor(scheme)));
        TextView quotaChip = M3.chip(activity, scheme, card.quotaText(),
                scheme.surfaceContainerHighest, scheme.muted());
        LinearLayout.LayoutParams quotaChipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quotaChipParams.leftMargin = dp(M3.S1);
        chips.addView(quotaChip, quotaChipParams);

        TextView copy = M3.button(activity, scheme, "复制卡密", M3.BUTTON_TONAL);
        copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager clipboard =
                        (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("卡密", card.code));
                }
                Sheet.snack(activity, scheme, "已复制");
            }
        });
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        copyParams.topMargin = dp(M3.S3);
        copyParams.gravity = Gravity.CENTER_HORIZONTAL;
        block.addView(copy, copyParams);

        LinearLayout.LayoutParams blockParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blockParams.bottomMargin = dp(M3.S3);
        sheet.body().addView(block, blockParams);

        // ---- facts
        facts();

        // ---- actions: extend only while unused, destroy in any live state
        if (!Card.REVOKED.equals(card.status)) {
            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actionsParams.topMargin = dp(M3.S3);
            sheet.body().addView(actions, actionsParams);

            if (card.redeemable()) {
                TextView extend = M3.button(activity, scheme, "延期", M3.BUTTON_OUTLINED);
                extend.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pickExtension();
                    }
                });
                actions.addView(extend, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }

            TextView destroy = M3.button(activity, scheme, "销毁", M3.BUTTON_OUTLINED);
            destroy.setTextColor(scheme.error);
            destroy.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDestroy();
                }
            });
            LinearLayout.LayoutParams destroyParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (card.redeemable()) {
                destroyParams.leftMargin = dp(M3.S2);
            }
            actions.addView(destroy, destroyParams);
        }

        // ---- event log
        sheet.label("使用记录");
        if (card.events.isEmpty()) {
            TextView empty = M3.text(activity, scheme,
                    "服务器还没有返回记录", M3.T_LABEL_M, scheme.faint());
            empty.setPadding(0, dp(M3.S1), 0, dp(M3.S2));
            sheet.body().addView(empty);
        } else {
            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setBackground(M3.fill(activity, scheme.surfaceContainerLow, M3.R_MD));
            list.setPadding(dp(M3.S3), dp(M3.S2), dp(M3.S3), dp(M3.S2));
            sheet.body().addView(list);

            for (int i = 0; i < card.events.size(); i++) {
                Card.Event event = card.events.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.TOP);
                row.setPadding(0, dp(M3.S1), 0, dp(M3.S1));

                View dot = new View(activity);
                dot.setBackground(M3.pill(activity, i == 0 ? scheme.primary
                        : scheme.outlineVariant));
                LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(
                        dp(8), dp(8));
                dotParams.topMargin = dp(6);
                dotParams.rightMargin = dp(M3.S2);
                row.addView(dot, dotParams);

                LinearLayout texts = new LinearLayout(activity);
                texts.setOrientation(LinearLayout.VERTICAL);
                row.addView(texts, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView title = M3.text(activity, scheme,
                        actionLabel(event.action)
                                + (event.actor.isEmpty() ? "" : " · " + event.actor),
                        M3.T_BODY_S, scheme.onSurface);
                texts.addView(title);

                TextView time = M3.text(activity, scheme,
                        Card.stamp(event.ts) + (event.detail.isEmpty()
                                ? "" : " · " + event.detail),
                        M3.T_LABEL_S, scheme.faint());
                texts.addView(time);

                list.addView(row);
            }
        }
    }

    private void facts() {
        String[][] rows = new String[][]{
                {"容量", card.quotaText()},
                {"兑换方式", card.modeLabel() + " · " + card.modeHint()},
                {"有效时长", card.expiryText() + "（" + card.remainingText() + "）"},
                {"批次", card.batchId.isEmpty() ? "—" : CardActivity.formatBatch(card.batchId)},
                {"备注", card.note.isEmpty() ? "—" : card.note},
                {"创建", Card.stamp(card.createdAt)},
                {"使用者", card.usedBy.isEmpty() ? "—" : card.usedBy},
                {"兑换", card.usedAt <= 0 ? "—" : Card.stamp(card.usedAt)},
        };
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < rows.length; i++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(M3.S1), 0, dp(M3.S1));

            TextView key = M3.text(activity, scheme, rows[i][0], M3.T_LABEL_M, scheme.muted());
            row.addView(key, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView value = M3.text(activity, scheme, rows[i][1], M3.T_BODY_S,
                    scheme.onSurface);
            value.setGravity(Gravity.END);
            value.setMaxWidth(dp(230));
            row.addView(value);

            box.addView(row);
        }
        sheet.body().addView(box);
    }

    private void pickExtension() {
        final List<Dropdown.Option> options = new ArrayList<Dropdown.Option>();
        options.add(new Dropdown.Option("7", "7 天"));
        options.add(new Dropdown.Option("30", "30 天", "常用"));
        options.add(new Dropdown.Option("90", "90 天"));
        options.add(new Dropdown.Option("365", "1 年"));
        Dropdown.single(activity, scheme, "延期时长", options, "30",
                new Dropdown.OnPick() {
                    @Override
                    public void onPick(String id) {
                        int days;
                        try {
                            days = Integer.parseInt(id);
                        } catch (Exception e) {
                            days = 30;
                        }
                        apply("extend", days);
                    }
                });
    }

    private void confirmDestroy() {
        Sheet.confirm(activity, scheme, "销毁这张卡密",
                "销毁后不能再被兑换，已使用过的也会一起销毁。记录会保留在「已销毁」里。",
                "销毁", true, new Runnable() {
                    @Override
                    public void run() {
                        apply("destroy", 0);
                    }
                });
    }

    private void apply(final String action, final int days) {
        final String base = Cloud.server();
        final String token = Cloud.token();
        final List<String> codes = new ArrayList<String>();
        codes.add(card.rawCode);
        Sheet.snack(activity, scheme, "处理中…");
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = CardApi.bulk(base, token, codes, action, days);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) {
                                callback.onChanged();
                            }
                            sheet.dismiss();
                            Sheet.snack(activity, scheme,
                                    "extend".equals(action) ? "已延期 " + days + " 天" : "已销毁");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Sheet.snack(activity, scheme, messageOf(e));
                        }
                    });
                }
            }
        });
    }

    private static String actionLabel(String action) {
        if ("create".equals(action)) {
            return "生成";
        }
        if ("redeem".equals(action)) {
            return "兑换";
        }
        if ("revoke".equals(action) || "destroy".equals(action)) {
            return "销毁";
        }
        if ("extend".equals(action)) {
            return "延期";
        }
        return action;
    }

    private String messageOf(Exception e) {
        if (e instanceof CloudApi.ApiException) {
            return e.getMessage();
        }
        return "网络不可用，请检查连接";
    }
}
