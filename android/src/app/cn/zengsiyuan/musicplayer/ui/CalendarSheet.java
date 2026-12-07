package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.Locale;

/**
 * Month-grid date picker drawn from scratch.
 *
 * <p>Replaces {@code DatePickerDialog}, which cannot be themed and forces a
 * spinner or calendar layout depending on the ROM. The grid here is always
 * Monday-first, six rows, with the selected day filled in the primary colour
 * and the current day ringed in the outline colour.</p>
 */
public final class CalendarSheet {

    public interface OnDate {
        /** @param millis midnight of the chosen day, local time */
        void onDate(long millis, String iso);
    }

    private static final String[] WEEKDAYS = {"一", "二", "三", "四", "五", "六", "日"};

    private CalendarSheet() {
    }

    public static void pick(final Activity activity, final M3.Palette scheme,
                            long initialMillis, final OnDate callback) {
        final long today = truncate(System.currentTimeMillis());
        long start = initialMillis > 0 ? truncate(initialMillis) : today;
        if (start < today) {
            start = today;
        }

        final Sheet sheet = Sheet.create(activity, scheme, "选择日期");
        final Calendar cursor = Calendar.getInstance();
        cursor.setTimeInMillis(start);
        final long[] chosen = {start};

        final TextView summary = M3.text(activity, scheme, format(start),
                M3.T_TITLE_M, scheme.onSurface);
        summary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        summary.setGravity(Gravity.CENTER);
        sheet.body().addView(summary, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // header: <  2026年12月  >
        final LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Sheet.dp(activity, 48));
        headerParams.topMargin = Sheet.dp(activity, M3.S2);
        sheet.body().addView(header, headerParams);

        final TextView monthLabel = M3.text(activity, scheme, "", M3.T_TITLE_S,
                scheme.onSurface);
        monthLabel.setGravity(Gravity.CENTER);
        monthLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(monthLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);

        final Runnable[] paintRef = new Runnable[1];
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                int year = cursor.get(Calendar.YEAR);
                int month = cursor.get(Calendar.MONTH);
                monthLabel.setText(String.format(Locale.CHINA, "%d 年 %d 月",
                        year, month + 1));
                grid.removeAllViews();

                LinearLayout week = new LinearLayout(activity);
                week.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < 7; i++) {
                    TextView day = M3.text(activity, scheme, WEEKDAYS[i],
                            M3.T_LABEL_S, scheme.faint());
                    day.setGravity(Gravity.CENTER);
                    week.addView(day, new LinearLayout.LayoutParams(0,
                            Sheet.dp(activity, 28), 1f));
                }
                grid.addView(week);

                Calendar first = Calendar.getInstance();
                first.set(year, month, 1, 0, 0, 0);
                first.set(Calendar.MILLISECOND, 0);
                int offset = (first.get(Calendar.DAY_OF_WEEK) + 5) % 7; // Monday = 0
                int days = first.getActualMaximum(Calendar.DAY_OF_MONTH);

                int cell = 0;
                LinearLayout row = null;
                for (int i = 0; i < offset + days; i++) {
                    if (cell % 7 == 0) {
                        row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        grid.addView(row);
                    }
                    cell++;
                    final int dayNumber = i - offset + 1;
                    if (dayNumber < 1) {
                        TextView blank = new TextView(activity);
                        row.addView(blank, new LinearLayout.LayoutParams(0,
                                Sheet.dp(activity, 44), 1f));
                        continue;
                    }
                    Calendar dayCal = Calendar.getInstance();
                    dayCal.set(year, month, dayNumber, 0, 0, 0);
                    dayCal.set(Calendar.MILLISECOND, 0);
                    final long millis = dayCal.getTimeInMillis();
                    boolean selected = millis == chosen[0];
                    boolean isToday = millis == today;
                    boolean past = millis < today;

                    TextView cellView = M3.text(activity, scheme,
                            String.valueOf(dayNumber), M3.T_BODY_M,
                            selected ? scheme.onPrimary
                                    : past ? scheme.faint() : scheme.onSurface);
                    cellView.setGravity(Gravity.CENTER);
                    cellView.setTypeface(Typeface.create("sans-serif-medium",
                            Typeface.NORMAL));
                    if (selected) {
                        cellView.setBackground(M3.circle(activity,
                                scheme.primary, scheme.onPrimary));
                    } else if (isToday) {
                        cellView.setBackground(M3.outline(activity, 0x00000000,
                                scheme.primary, 18f));
                    }
                    if (!past) {
                        cellView.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                chosen[0] = millis;
                                summary.setText(format(millis));
                                paintRef[0].run();
                            }
                        });
                    }
                    row.addView(cellView, new LinearLayout.LayoutParams(0,
                            Sheet.dp(activity, 44), 1f));
                }
            }
        };
        paintRef[0] = paint;

        TextView prev = M3.button(activity, scheme, "‹", M3.BUTTON_TEXT);
        prev.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f);
        prev.setMinWidth(Sheet.dp(activity, 48));
        prev.setMinHeight(Sheet.dp(activity, 40));
        prev.setPadding(0, 0, 0, 0);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cursor.add(Calendar.MONTH, -1);
                paint.run();
            }
        });
        header.addView(prev, new LinearLayout.LayoutParams(
                Sheet.dp(activity, 48), Sheet.dp(activity, 40)));

        TextView next = M3.button(activity, scheme, "›", M3.BUTTON_TEXT);
        next.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f);
        next.setMinWidth(Sheet.dp(activity, 48));
        next.setMinHeight(Sheet.dp(activity, 40));
        next.setPadding(0, 0, 0, 0);
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cursor.add(Calendar.MONTH, 1);
                paint.run();
            }
        });
        header.addView(next, new LinearLayout.LayoutParams(
                Sheet.dp(activity, 48), Sheet.dp(activity, 40)));

        sheet.body().addView(grid);
        paint.run();

        sheet.secondary("取消", null);
        sheet.primary("确定", new Runnable() {
            @Override
            public void run() {
                sheet.dismiss();
                if (callback != null) {
                    callback.onDate(chosen[0], iso(chosen[0]));
                }
            }
        });
        sheet.show();
    }

    public static long truncate(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    public static String iso(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH));
    }

    private static String format(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return String.format(Locale.CHINA, "%d 年 %d 月 %d 日 · 周%s",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH),
                WEEKDAYS[(c.get(Calendar.DAY_OF_WEEK) + 5) % 7]);
    }
}
