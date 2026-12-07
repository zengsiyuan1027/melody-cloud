package cn.zengsiyuan.musicplayer.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One song row, used everywhere the app lists tracks by hand.
 *
 * <p>Before this class the cloud library, the playback queue and the collection
 * picker each built their own row: 40dp vs 48dp artwork, 11sp vs 12sp subtitles,
 * three different left paddings, and only some of them had a trailing menu. The
 * spec below follows the M3 list item so every list reads the same:</p>
 *
 * <pre>
 * 16dp | 48dp leading | 12dp | title 16sp / subtitle 12sp | 12dp | 48dp action | 4dp
 * </pre>
 */
public final class ListRow {

    private ListRow() {
    }

    /** Handles to the parts that change while a row is on screen. */
    public static final class Item {
        public final LinearLayout root;
        public final TextView title;
        public final TextView subtitle;
        public final FrameLayout leading;
        public final LinearLayout trailing;
        public final ImageView icon;
        public final TextView index;

        Item(LinearLayout root, TextView title, TextView subtitle, FrameLayout leading,
             LinearLayout trailing, ImageView icon, TextView index) {
            this.root = root;
            this.title = title;
            this.subtitle = subtitle;
            this.leading = leading;
            this.trailing = trailing;
            this.icon = icon;
            this.index = index;
        }
    }

    /** Row with a rounded artwork placeholder and an optional subtitle. */
    public static Item song(Context context, M3.Palette palette, String title,
                            String subtitle, int iconRes) {
        return build(context, palette, title, subtitle, iconRes, -1);
    }

    /** Row numbered from the queue, so the order stays readable. */
    public static Item indexed(Context context, M3.Palette palette, int number,
                               String title, String subtitle) {
        return build(context, palette, title, subtitle, 0, number);
    }

    private static Item build(Context context, M3.Palette palette, String title,
                              String subtitle, int iconRes, int number) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setMinimumHeight(M3.dp(context, 64));
        root.setPadding(M3.dp(context, M3.S4), M3.dp(context, M3.S2),
                M3.dp(context, M3.S1), M3.dp(context, M3.S2));
        root.setBackground(M3.rippleTransparent(context, palette.onSurface, 0f));

        FrameLayout leading = new FrameLayout(context);
        if (number >= 0) {
            leading.setLayoutParams(new LinearLayout.LayoutParams(
                    M3.dp(context, 48), M3.dp(context, 48)));
        } else {
            leading.setBackground(M3.fill(context, palette.surfaceContainerHigh, M3.R_SM));
            leading.setLayoutParams(new LinearLayout.LayoutParams(
                    M3.dp(context, 48), M3.dp(context, 48)));
        }
        root.addView(leading);

        ImageView icon = null;
        TextView index = null;
        if (number >= 0) {
            index = new TextView(context);
            index.setText(String.valueOf(number));
            index.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
            index.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            index.setTextColor(palette.onSurfaceVariant);
            index.setGravity(Gravity.CENTER);
            leading.addView(index, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (iconRes != 0) {
            icon = new ImageView(context);
            icon.setImageResource(iconRes);
            icon.setColorFilter(palette.onSurfaceVariant);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = M3.dp(context, 12);
            icon.setPadding(pad, pad, pad, pad);
            leading.addView(icon, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = M3.dp(context, M3.S3);
        root.addView(texts, textParams);

        TextView name = new TextView(context);
        name.setText(title == null ? "" : title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_TITLE_M);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setTextColor(palette.onSurface);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);

        TextView sub = null;
        if (subtitle != null && !subtitle.isEmpty()) {
            sub = new TextView(context);
            sub.setText(subtitle);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
            sub.setTextColor(palette.muted());
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subParams.topMargin = M3.dp(context, 2);
            texts.addView(sub, subParams);
        }

        LinearLayout trailing = new LinearLayout(context);
        trailing.setOrientation(LinearLayout.HORIZONTAL);
        trailing.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(trailing, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return new Item(root, name, sub, leading, trailing, icon, index);
    }

    /** Trailing 48dp icon action (the "more" menu, a play button, ...). */
    public static ImageView action(Context context, M3.Palette palette, int iconRes,
                                   String description, View.OnClickListener click) {
        ImageView view = M3.iconButton(context, palette, iconRes, description,
                palette.onSurfaceVariant);
        if (click != null) {
            view.setOnClickListener(click);
        }
        return view;
    }

    /** Current-track emphasis: primary title, tinted artwork, primary index. */
    public static void setPlaying(Item item, M3.Palette palette, boolean playing) {
        if (item == null) {
            return;
        }
        item.title.setTextColor(playing ? palette.primary : palette.onSurface);
        if (item.subtitle != null) {
            item.subtitle.setTextColor(playing ? palette.primary : palette.muted());
        }
        if (item.index != null) {
            item.index.setTextColor(playing ? palette.primary : palette.onSurfaceVariant);
        }
        if (item.icon != null) {
            item.icon.setColorFilter(playing ? palette.primary : palette.onSurfaceVariant);
        }
    }

    /** 1dp divider, inset to the text column so it lines up under the title. */
    public static View divider(Context context, M3.Palette palette) {
        View line = new View(context);
        line.setBackgroundColor(palette.divider());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, M3.dp(context, 0.5f)));
        params.leftMargin = M3.dp(context, M3.S4);
        params.rightMargin = M3.dp(context, M3.S4);
        line.setLayoutParams(params);
        return line;
    }
}
