package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Selection panel used everywhere in place of {@code Spinner}.
 *
 * <p>Slides up as a sheet rather than a floating popup: on a phone the index
 * list would otherwise cover the control it belongs to, and on a tablet a
 * bottom sheet keeps the same reachability. Supports single and multi select,
 * an optional search field and per-row detail lines.</p>
 */
public final class Dropdown {

    /** One choice. {@code detail} is the grey second line. */
    public static final class Option {
        public final String id;
        public final String label;
        public final String detail;

        public Option(String id, String label) {
            this(id, label, null);
        }

        public Option(String id, String label, String detail) {
            this.id = id;
            this.label = label;
            this.detail = detail;
        }
    }

    public interface OnPick {
        void onPick(String id);
    }

    public interface OnMulti {
        void onDone(Set<String> ids);
    }

    private Dropdown() {
    }

    public static void single(Activity activity, M3.Palette scheme, String heading,
                              List<Option> options, String selected, final OnPick callback) {
        final Sheet sheet = Sheet.create(activity, scheme, heading);
        final List<Option> source = new ArrayList<Option>(options);
        final List<Option> visible = new ArrayList<Option>(options);
        final String[] current = {selected};

        final LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);

        final Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                rows.removeAllViews();
                if (visible.isEmpty()) {
                    TextView empty = M3.text(activity, scheme, "没有匹配的选项",
                            M3.T_BODY_M, scheme.faint());
                    empty.setPadding(0, Sheet.dp(activity, M3.S4), 0, Sheet.dp(activity, M3.S4));
                    rows.addView(empty);
                    return;
                }
                for (int i = 0; i < visible.size(); i++) {
                    final Option option = visible.get(i);
                    final boolean active = option.id.equals(current[0]);
                    rows.addView(row(activity, scheme, option, active, false,
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    current[0] = option.id;
                                    sheet.dismiss();
                                    if (callback != null) {
                                        callback.onPick(option.id);
                                    }
                                }
                            }), rowParams(activity));
                }
            }
        };

        searchIfLong(activity, scheme, sheet.body(), source, visible, rebuild);
        sheet.body().addView(rows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuild.run();

        sheet.secondary("取消", null);
        sheet.show();
    }

    public static void multi(Activity activity, M3.Palette scheme, String heading,
                             List<Option> options, Set<String> selected,
                             final OnMulti callback) {
        final Sheet sheet = Sheet.create(activity, scheme, heading);
        final List<Option> source = new ArrayList<Option>(options);
        final List<Option> visible = new ArrayList<Option>(options);
        final Set<String> picked = new HashSet<String>(selected == null
                ? new HashSet<String>() : selected);

        final LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);

        final Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                rows.removeAllViews();
                if (visible.isEmpty()) {
                    TextView empty = M3.text(activity, scheme, "没有匹配的选项",
                            M3.T_BODY_M, scheme.faint());
                    empty.setPadding(0, Sheet.dp(activity, M3.S4), 0, Sheet.dp(activity, M3.S4));
                    rows.addView(empty);
                    return;
                }
                for (int i = 0; i < visible.size(); i++) {
                    final Option option = visible.get(i);
                    final LinearLayout row = row(activity, scheme, option,
                            picked.contains(option.id), true,
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    if (picked.contains(option.id)) {
                                        picked.remove(option.id);
                                    } else {
                                        picked.add(option.id);
                                    }
                                    LinearLayout target = (LinearLayout) v;
                                    target.removeAllViews();
                                    bindRow(target, activity, scheme, option,
                                            picked.contains(option.id), true);
                                }
                            });
                    rows.addView(row, rowParams(activity));
                }
            }
        };

        searchIfLong(activity, scheme, sheet.body(), source, visible, rebuild);
        sheet.body().addView(rows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuild.run();

        sheet.secondary("取消", null);
        sheet.primary("确定", new Runnable() {
            @Override
            public void run() {
                sheet.dismiss();
                if (callback != null) {
                    callback.onDone(picked);
                }
            }
        });
        sheet.show();
    }

    // ------------------------------------------------------------- internals

    private static LinearLayout.LayoutParams rowParams(Activity activity) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Sheet.dp(activity, 52));
    }

    private static LinearLayout row(Activity activity, M3.Palette scheme, Option option,
                                    boolean active, boolean multi, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(M3.ripple(activity, 0x00000000, scheme.onSurface, M3.R_SM));
        row.setPadding(Sheet.dp(activity, M3.S3), 0, Sheet.dp(activity, M3.S3), 0);
        bindRow(row, activity, scheme, option, active, multi);
        row.setOnClickListener(click);
        return row;
    }

    private static void bindRow(LinearLayout row, Activity activity, M3.Palette scheme,
                                Option option, boolean active, boolean multi) {
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView label = M3.text(activity, scheme, option.label,
                M3.T_TITLE_S, active ? scheme.primary : scheme.onSurface);
        if (active) {
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        texts.addView(label);

        if (option.detail != null && !option.detail.isEmpty()) {
            TextView detail = M3.text(activity, scheme, option.detail,
                    M3.T_LABEL_S, scheme.faint());
            texts.addView(detail);
        }

        if (active) {
            TextView tick = M3.text(activity, scheme, "✓", M3.T_TITLE_M, scheme.primary);
            tick.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tick.setGravity(Gravity.CENTER);
            row.addView(tick, new LinearLayout.LayoutParams(
                    Sheet.dp(activity, 28), Sheet.dp(activity, 28)));
        } else if (multi) {
            View box = new View(activity);
            box.setBackground(M3.outline(activity, 0x00000000,
                    scheme.outline, M3.R_XS / 2f));
            row.addView(box, new LinearLayout.LayoutParams(
                    Sheet.dp(activity, 18), Sheet.dp(activity, 18)));
        }
    }

    /**
     * Adds a filter field above the list when the option set is long. The
     * field mutates {@code visible} only, so clearing it restores everything.
     */
    private static void searchIfLong(final Activity activity, final M3.Palette scheme,
                                     LinearLayout container, final List<Option> source,
                                     final List<Option> visible, final Runnable rebuild) {
        if (source.size() <= 8) {
            return;
        }
        final EditText search = M3.textField(activity, scheme, "搜索", "",
                android.text.InputType.TYPE_CLASS_TEXT);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_BODY_M);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = Sheet.dp(activity, M3.S2);
        container.addView(search, params);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String term = s.toString().trim().toLowerCase();
                visible.clear();
                for (int i = 0; i < source.size(); i++) {
                    Option o = source.get(i);
                    if (term.isEmpty()
                            || o.label.toLowerCase().contains(term)
                            || (o.detail != null && o.detail.toLowerCase().contains(term))) {
                        visible.add(o);
                    }
                }
                rebuild.run();
            }
        });
    }
}
