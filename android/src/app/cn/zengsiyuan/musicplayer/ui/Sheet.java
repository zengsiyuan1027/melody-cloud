package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Bottom sheet host, built from scratch.
 *
 * <p>The app deliberately avoids {@code android.app.AlertDialog} and the
 * framework's bottom sheet: both ignore the M3 tokens this project uses and
 * look foreign next to the Compose screens. Everything modal in the admin
 * area — forms, confirmations, pickers — is assembled here so the corner
 * radius, dim level, type scale and button order stay identical.</p>
 *
 * <p>Layout contract:</p>
 * <ul>
 *   <li>Full-bleed width up to 560dp, then centred — tablets and landscape
 *       get a dialog-shaped sheet instead of a stretched strip.</li>
 *   <li>Body scrolls; the action row never scrolls away.</li>
 *   <li>Bottom navigation inset is added to the action row.</li>
 * </ul>
 */
public final class Sheet {

    /** Callback for {@link #prompt}. */
    public interface OnText {
        void onText(String value);
    }

    private final Activity activity;
    private final M3.Palette scheme;
    private final Dialog dialog;

    private final LinearLayout root;
    private final LinearLayout header;
    private final LinearLayout body;
    private final LinearLayout actions;
    private final ScrollView scroll;
    private final TextView title;
    private final TextView subtitle;

    private TextView secondaryView;
    private TextView primaryView;
    private Runnable onDismiss;

    private int dp(float value) {
        return M3.dp(activity, value);
    }

    private Sheet(Activity activity, M3.Palette scheme, String heading) {
        this.activity = activity;
        this.scheme = scheme;
        this.dialog = new Dialog(activity,
                android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(scheme.surfaceContainerLow);
        bg.setCornerRadii(new float[]{dp(M3.R_XL), dp(M3.R_XL), dp(M3.R_XL),
                dp(M3.R_XL), 0, 0, 0, 0});
        root.setBackground(bg);
        root.setClipToOutline(true);

        View handle = new View(activity);
        handle.setBackground(M3.pill(activity, scheme.outlineVariant));
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(32), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.topMargin = dp(M3.S3);
        root.addView(handle, handleParams);

        header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(M3.S5), dp(M3.S3), dp(M3.S5), 0);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        title = M3.text(activity, scheme, heading == null ? "" : heading,
                M3.T_TITLE_L, scheme.onSurface);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title);

        subtitle = M3.text(activity, scheme, "", M3.T_LABEL_M, scheme.muted());
        subtitle.setVisibility(View.GONE);
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(M3.S1);
        header.addView(subtitle, subParams);

        scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(scroll, scrollParams);

        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(M3.S5), dp(M3.S3), dp(M3.S5), dp(M3.S2));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4), dp(M3.S3));
        root.addView(actions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public static Sheet create(Activity activity, M3.Palette scheme, String heading) {
        return new Sheet(activity, scheme, heading);
    }

    /** Same sheet, but the body is already scrolled to a given section. */
    public Sheet subtitle(String text) {
        subtitle.setText(text == null ? "" : text);
        subtitle.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
        return this;
    }

    public LinearLayout body() {
        return body;
    }

    public Activity activity() {
        return activity;
    }

    public M3.Palette palette() {
        return scheme;
    }

    /** Adds a section label inside the body, with the shared top spacing. */
    public TextView label(String text) {
        TextView view = M3.text(activity, scheme, text, M3.T_LABEL_M, scheme.muted());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S4);
        params.bottomMargin = dp(M3.S1);
        body.addView(view, params);
        return view;
    }

    /** One line of explanatory text under a control. */
    public TextView hint(String text) {
        TextView view = M3.text(activity, scheme, text, M3.T_LABEL_S, scheme.faint());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(M3.S1);
        params.bottomMargin = dp(M3.S2);
        body.addView(view, params);
        return view;
    }

    /** Low-emphasis footer action on the left. */
    public Sheet secondary(String text, final Runnable action) {
        if (secondaryView == null) {
            secondaryView = M3.button(activity, scheme, text, M3.BUTTON_TEXT);
            secondaryView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismiss();
                    if (action != null) {
                        action.run();
                    }
                }
            });
            actions.addView(secondaryView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return this;
    }

    /** High-emphasis action pinned to the right; spans the row when alone. */
    public Sheet primary(String text, final Runnable action) {
        primaryView = M3.button(activity, scheme, text, M3.BUTTON_FILLED);
        primaryView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (action != null) {
                    action.run();
                }
            }
        });
        actions.addView(primaryView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return this;
    }

    /** Disables the primary button while a request is in flight. */
    public void setPrimaryEnabled(boolean enabled) {
        if (primaryView != null) {
            primaryView.setEnabled(enabled);
            primaryView.setAlpha(enabled ? 1f : 0.5f);
        }
    }

    public void setPrimaryText(String text) {
        if (primaryView != null) {
            primaryView.setText(text);
        }
    }

    public void setTitle(String text) {
        title.setText(text);
    }

    public void clearBody() {
        body.removeAllViews();
    }

    public void onDismiss(Runnable runnable) {
        onDismiss = runnable;
    }

    public void show() {
        FrameLayout frame = new FrameLayout(activity);
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        int width = Math.min(screen - dp(16), dp(560));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        frame.addView(root, params);

        final int baseBottom = actions.getPaddingBottom();
        frame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int bottom = insets.getSystemWindowInsetBottom();
                actions.setPadding(dp(M3.S4), dp(M3.S2), dp(M3.S4),
                        baseBottom + Math.max(0, bottom - dp(8)));
                return insets;
            }
        });

        dialog.setContentView(frame);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                if (onDismiss != null) {
                    onDismiss.run();
                }
            }
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.6f);
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
        Window shown = dialog.getWindow();
        if (shown != null) {
            // some ROMs ignore setLayout before the window exists
            shown.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        frame.requestApplyInsets();

        // keep the sheet usable on short screens: body scrolls, chrome stays
        int maxBody = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.62f);
        if (body.getHeight() > maxBody) {
            scroll.getLayoutParams().height = maxBody;
            scroll.requestLayout();
        } else {
            body.post(new Runnable() {
                @Override
                public void run() {
                    int max = (int) (activity.getResources()
                            .getDisplayMetrics().heightPixels * 0.62f);
                    if (body.getHeight() > max) {
                        ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                        lp.height = max;
                        scroll.setLayoutParams(lp);
                    }
                }
            });
        }
    }

    public void dismiss() {
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    public boolean showing() {
        return dialog.isShowing();
    }

    // ------------------------------------------------------------- primitives

    /** Confirmation with two buttons, no framework AlertDialog. */
    public static void confirm(Activity activity, M3.Palette scheme, String heading,
                               String message, String confirmLabel, boolean danger,
                               final Runnable onConfirm) {
        final Sheet sheet = create(activity, scheme, heading).subtitle(message);
        TextView bodyText = M3.text(activity, scheme, "", M3.T_BODY_M, scheme.muted());
        bodyText.setVisibility(View.GONE);
        sheet.secondary("取消", null);
        if (danger) {
            // danger confirmations still use the filled shape, tinted by error
            final Sheet target = sheet;
            target.primary(confirmLabel, new Runnable() {
                @Override
                public void run() {
                    target.dismiss();
                    if (onConfirm != null) {
                        onConfirm.run();
                    }
                }
            });
            if (sheet.primaryView != null) {
                sheet.primaryView.setBackground(M3.ripple(activity,
                        scheme.error, scheme.onError, M3.R_FULL));
                sheet.primaryView.setTextColor(scheme.onError);
            }
        } else {
            sheet.primary(confirmLabel, new Runnable() {
                @Override
                public void run() {
                    sheet.dismiss();
                    if (onConfirm != null) {
                        onConfirm.run();
                    }
                }
            });
        }
        sheet.show();
    }

    /** Single-line text prompt with inline validation. */
    public static void prompt(Activity activity, M3.Palette scheme, String heading,
                              String hint, String value, int inputType,
                              final OnText onDone) {
        final Sheet sheet = create(activity, scheme, heading);
        final EditText field = M3.textField(activity, scheme, hint, value, inputType);
        sheet.body().addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView error = M3.text(activity, scheme, "", M3.T_LABEL_M, scheme.error);
        LinearLayout.LayoutParams errorParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errorParams.topMargin = dp(activity, M3.S1);
        sheet.body().addView(error, errorParams);

        sheet.secondary("取消", null);
        sheet.primary("确定", new Runnable() {
            @Override
            public void run() {
                String text = field.getText().toString().trim();
                if (text.isEmpty()) {
                    error.setText("不能为空");
                    return;
                }
                sheet.dismiss();
                if (onDone != null) {
                    onDone.onText(text);
                }
            }
        });
        sheet.show();
        field.requestFocus();
    }

    /**
     * Transient message pinned under the status bar.
     *
     * <p>A Dialog rather than a Toast so it follows the theme, and
     * non-touchable so it never blocks the control the user just pressed.</p>
     */
    public static void snack(Activity activity, M3.Palette scheme, String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        final Dialog dialog = new Dialog(activity,
                android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        TextView view = new TextView(activity);
        view.setText(message);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3.T_BODY_M);
        view.setTextColor(scheme.onSurface);
        view.setBackground(M3.fill(activity, scheme.surfaceContainerHighest, M3.R_SM));
        int padH = M3.dp(activity, M3.S4);
        int padV = M3.dp(activity, M3.S3);
        view.setPadding(padH, padV, padH, padV);
        view.setElevation(M3.dp(activity, 3));

        FrameLayout frame = new FrameLayout(activity);
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                Math.min(screen - M3.dp(activity, 32), M3.dp(activity, 480)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        int statusBar = 0;
        try {
            WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
            if (insets != null) {
                statusBar = insets.getSystemWindowInsetTop();
            }
        } catch (Throwable ignored) {
        }
        params.topMargin = statusBar + M3.dp(activity, 10);
        frame.addView(view, params);
        dialog.setContentView(frame);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            window.setDimAmount(0f);
            window.setGravity(Gravity.TOP);
        }
        try {
            dialog.show();
        } catch (Throwable ignored) {
            return;
        }
        view.setAlpha(0f);
        view.animate().alpha(1f).setDuration(140).start();
        view.postDelayed(new Runnable() {
            @Override
            public void run() {
                view.animate().alpha(0f).setDuration(180)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    dialog.dismiss();
                                } catch (Throwable ignored) {
                                }
                            }
                        }).start();
            }
        }, 2200);
    }

    /** Solid card used inside a sheet body. */
    public LinearLayout card(int paddingDp) {
        LinearLayout card = M3.card(activity, scheme);
        card.setBackground(M3.fill(activity, scheme.surfaceContainerHigh, M3.R_SM));
        int p = dp(paddingDp);
        card.setPadding(p, p, p, p);
        return card;
    }

    public static int dp(Context context, float value) {
        return M3.dp(context, value);
    }
}
