package cn.zengsiyuan.musicplayer.cloud;

import android.graphics.Typeface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

import cn.zengsiyuan.musicplayer.ui.M3;

/**
 * One card row plus its lifecycle helpers.
 *
 * <p>The server is the source of truth for {@code status}; this class only
 * maps it to Chinese labels and palette roles so the list, the detail sheet
 * and the CSV share one vocabulary.</p>
 */
public final class Card {

    public static final String UNUSED = "unused";
    public static final String USED = "used";
    public static final String EXPIRED = "expired";
    public static final String REVOKED = "revoked";

    /** Redemption behaviour baked into the card, not chosen by the user. */
    public static final String MODE_ADD = "add";
    public static final String MODE_SET = "set";

    public String code = "";
    public String rawCode = "";
    public String prefix = "";
    public String note = "";
    public String batchId = "";
    public String usedBy = "";
    public String status = UNUSED;
    public String mode = MODE_SET;

    public int length = 16;
    public long quotaBytes;
    public long createdAt;
    public long expiresAt;
    public int validDays;
    public long usedAt;
    public long revokedAt;
    public boolean revoked;

    public final List<Event> events = new ArrayList<Event>();

    public static final class Event {
        public long ts;
        public String action = "";
        public String actor = "";
        public String detail = "";
    }

    public static Card from(JSONObject json) {
        Card card = new Card();
        card.code = json.optString("code", "");
        card.rawCode = json.optString("raw_code", card.code);
        card.prefix = json.optString("prefix", "");
        card.note = json.optString("note", "");
        card.batchId = json.optString("batch_id", "");
        card.usedBy = optString(json, "used_by");
        card.status = json.optString("status", UNUSED);
        card.mode = json.optString("mode", MODE_SET);
        card.length = json.optInt("length", 16);
        card.quotaBytes = json.optLong("quota_bytes");
        card.createdAt = json.optLong("created_at");
        card.expiresAt = json.optLong("expires_at");
        card.validDays = json.optInt("valid_days");
        card.usedAt = json.optLong("used_at");
        card.revokedAt = json.optLong("revoked_at");
        card.revoked = json.optBoolean("revoked");
        JSONArray events = json.optJSONArray("events");
        if (events != null) {
            for (int i = 0; i < events.length(); i++) {
                JSONObject item = events.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                Event event = new Event();
                event.ts = item.optLong("ts");
                event.action = item.optString("action", "");
                event.actor = item.optString("actor", "");
                event.detail = item.optString("detail", "");
                card.events.add(event);
            }
        }
        return card;
    }

    /** JSON null arrives as the string "null"; normalise it away. */
    private static String optString(JSONObject json, String key) {
        if (!json.has(key) || json.isNull(key)) {
            return "";
        }
        String value = json.optString(key, "");
        return "null".equals(value) ? "" : value;
    }

    public String statusLabel() {
        if (USED.equals(status)) {
            return "已使用";
        }
        if (EXPIRED.equals(status)) {
            return "已过期";
        }
        if (REVOKED.equals(status)) {
            return "已销毁";
        }
        return "未使用";
    }

    public int statusColor(M3.Palette scheme) {
        if (USED.equals(status)) {
            return scheme.primary;
        }
        if (EXPIRED.equals(status)) {
            return scheme.muted();
        }
        if (REVOKED.equals(status)) {
            return scheme.error;
        }
        return scheme.tertiary;
    }

    public int statusContainer(M3.Palette scheme) {
        if (USED.equals(status)) {
            return scheme.primaryContainer;
        }
        if (EXPIRED.equals(status)) {
            return scheme.surfaceContainerHighest;
        }
        if (REVOKED.equals(status)) {
            return scheme.errorContainer;
        }
        return scheme.tertiaryContainer;
    }

    public boolean redeemable() {
        return UNUSED.equals(status);
    }

    public String modeLabel() {
        return MODE_ADD.equals(mode) ? "叠加" : "覆盖";
    }

    public String modeHint() {
        return MODE_ADD.equals(mode)
                ? "兑换后在当前配额上增加"
                : "兑换后把配额改成卡面值";
    }

    public String quotaText() {
        return size(quotaBytes);
    }

    /** Duration granted to the account at redemption, not a shelf deadline. */
    public String expiryText() {
        if (validDays <= 0) {
            return "不限时长";
        }
        return "激活后 " + validDays + " 天";
    }

    public String remainingText() {
        return validDays <= 0 ? "激活后长期有效" : "兑换时开始计时";
    }

    // ------------------------------------------------------------- formatting

    public static String size(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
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
            return String.format(Locale.US, "%.0f %s", value, units[unit]);
        }
        if (value >= 10) {
            return String.format(Locale.US, "%.1f %s", value, units[unit]);
        }
        return String.format(Locale.US, "%.2f %s", value, units[unit]);
    }

    public static String day(long seconds) {
        if (seconds <= 0) {
            return "—";
        }
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(seconds * 1000L);
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH));
    }

    public static String stamp(long seconds) {
        if (seconds <= 0) {
            return "—";
        }
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(seconds * 1000L);
        return String.format(Locale.US, "%04d-%02d-%02d %02d:%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY),
                c.get(Calendar.MINUTE));
    }

    public static String mediumTypeface() {
        return "sans-serif-medium";
    }

    public static Typeface mono() {
        return Typeface.create("monospace", Typeface.NORMAL);
    }
}
