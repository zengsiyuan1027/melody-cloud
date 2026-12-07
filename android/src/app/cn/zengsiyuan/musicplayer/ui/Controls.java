package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Small form controls that replace the framework pickers.
 *
 * <p>{@link #stepper} replaces a {@code NumberPicker} for small ranges,
 * {@link #segmented} replaces a radio group for three or four mutually
 * exclusive values, and {@link #formRow} is the tappable line that opens a
 * sheet picker. All three share the 48dp touch target and the M3 corner
 * scale used elsewhere in the app.</p>
 */
public final class Controls {

    public interface OnValue {
        void onValue(int value);
    }

    public interface OnIndex {
        void onIndex(int index);
    }

    private Controls() {
    }

    /**
     * Minus / value / plus in one rounded capsule.
     *
     * @param step how much one press adds or removes
     */
    public static LinearLayout stepper(final Activity activity, final M3.Palette scheme,
                                       int value, final int min, final int max, final int step,
                                       final OnValue onChange) {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(M3.outline(activity, scheme.surfaceContainerHigh,
                scheme.outlineVariant, M3.R_SM));
        box.setMinimumHeight(Sheet.dp(activity, 52));

        final int[] current = {clamp(value, min, max)};

        final TextView minus = M3.text(activity, scheme, "−", M3.T_TITLE_L, scheme.onSurface);
        minus.setGravity(Gravity.CENTER);
        minus.setBackground(M3.rippleTransparent(activity, scheme.onSurface, M3.R_SM));
        box.addView(minus, new LinearLayout.LayoutParams(
                Sheet.dp(activity, 52), Sheet.dp(activity, 52)));

        final TextView valueView = M3.text(activity, scheme,
                String.valueOf(current[0]), M3.T_TITLE_M, scheme.onSurface);
        valueView.setGravity(Gravity.CENTER);
        valueView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        box.addView(valueView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView plus = M3.text(activity, scheme, "+", M3.T_TITLE_L, scheme.onSurface);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(M3.rippleTransparent(activity, scheme.onSurface, M3.R_SM));
        box.addView(plus, new LinearLayout.LayoutParams(
                Sheet.dp(activity, 52), Sheet.dp(activity, 52)));

        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = clamp(current[0] - step, min, max);
                if (next != current[0]) {
                    current[0] = next;
                    valueView.setText(String.valueOf(next));
                    if (onChange != null) {
                        onChange.onValue(next);
                    }
                }
            }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = clamp(current[0] + step, min, max);
                if (next != current[0]) {
                    current[0] = next;
                    valueView.setText(String.valueOf(next));
                    if (onChange != null) {
                        onChange.onValue(next);
                    }
                }
            }
        });
        return box;
    }

    /** Equal-width pills; exactly one is filled at a time. */
    public static LinearLayout segmented(final Activity activity, final M3.Palette scheme,
                                         final String[] labels, int selected,
                                         final OnIndex onSelect) {
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final int[] current = {selected};

        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            final TextView item = new TextView(activity);
            item.setText(labels[i]);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_LABEL_M);
            item.setGravity(Gravity.CENTER);
            item.setMinHeight(Sheet.dp(activity, 44));
            item.setSingleLine(true);
            paintSegment(activity, scheme, item, index == current[0]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (current[0] == index) {
                        return;
                    }
                    current[0] = index;
                    for (int k = 0; k < row.getChildCount(); k++) {
                        TextView child = (TextView) row.getChildAt(k);
                        paintSegment(activity, scheme, child, k == index);
                    }
                    if (onSelect != null) {
                        onSelect.onIndex(index);
                    }
                }
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.leftMargin = Sheet.dp(activity, M3.S1);
            }
            row.addView(item, params);
        }
        return row;
    }

    private static void paintSegment(Activity activity, M3.Palette scheme,
                                     TextView view, boolean active) {
        view.setTextColor(active ? scheme.onPrimaryContainer : scheme.onSurfaceVariant);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setBackground(active
                ? M3.fill(activity, scheme.primaryContainer, M3.R_FULL)
                : M3.outline(activity, 0x00000000, scheme.outlineVariant, M3.R_FULL));
    }

    /**
     * Tappable row: label on the left, current value and a chevron on the
     * right. Used for every "opens a picker" field so the form reads as a
     * list of settings rather than a grid of boxes.
     */
    public static LinearLayout formRow(final Activity activity, final M3.Palette scheme,
                                       String label, String value, final Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Sheet.dp(activity, 56));
        row.setPadding(Sheet.dp(activity, M3.S3), Sheet.dp(activity, M3.S2),
                Sheet.dp(activity, M3.S3), Sheet.dp(activity, M3.S2));
        row.setBackground(M3.ripple(activity, 0x00000000, scheme.onSurface, M3.R_SM));

        TextView name = M3.text(activity, scheme, label, M3.T_BODY_M, scheme.onSurface);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView current = M3.text(activity, scheme,
                value == null ? "" : value, M3.T_BODY_M, scheme.muted());
        current.setSingleLine(true);
        current.setEllipsize(android.text.TextUtils.TruncateAt.END);
        current.setMaxWidth(Sheet.dp(activity, 190));
        current.setGravity(Gravity.END);
        row.addView(current);

        TextView chevron = M3.text(activity, scheme, "›", M3.T_TITLE_M, scheme.faint());
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chevronParams.leftMargin = Sheet.dp(activity, M3.S1);
        row.addView(chevron, chevronParams);

        if (onClick != null) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onClick.run();
                }
            });
        }
        return row;
    }

    /** Updates the value text of a row built by {@link #formRow}. */
    public static void setRowValue(LinearLayout row, String value) {
        if (row == null || row.getChildCount() < 2) {
            return;
        }
        View child = row.getChildAt(1);
        if (child instanceof TextView) {
            ((TextView) child).setText(value == null ? "" : value);
        }
    }

    public static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
