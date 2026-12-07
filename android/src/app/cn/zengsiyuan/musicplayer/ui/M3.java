package cn.zengsiyuan.musicplayer.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import cn.zengsiyuan.musicplayer.mv.Prefs;

/**
 * Material 3 design tokens for the native (non-Compose) screens.
 *
 * <p>This package has no dependency on {@code com.google.android.material}: the APK
 * is an apktool rebuild and cannot resolve new Gradle artifacts. Instead the same
 * M3 semantics that {@code androidx.compose.material3} already uses on the Compose
 * side are reproduced here as plain constants and small factory helpers, so all
 * screens share one palette, one shape scale, one spacing grid and one type scale.</p>
 *
 * <p>Colour resolution order:</p>
 * <ol>
 *   <li>Android 12+ — read the wallpaper-derived system palette
 *       ({@code android.R.color.system_accent1_*}), i.e. real Material You.</li>
 *   <li>Anything older, or a ROM that hides the palette — a fixed violet scheme
 *       that matches the Compose fallback seed.</li>
 * </ol>
 */
public final class M3 {

    // ------------------------------------------------------------- spacing (4dp grid)

    /** 4dp — hairline gaps, icon-to-label. */
    public static final int S1 = 4;
    /** 8dp — inside a chip, between tightly related lines. */
    public static final int S2 = 8;
    /** 12dp — list item inner padding. */
    public static final int S3 = 12;
    /** 16dp — screen gutter, card padding. */
    public static final int S4 = 16;
    /** 24dp — between sections. */
    public static final int S5 = 24;
    /** 32dp — page top/bottom breathing room. */
    public static final int S6 = 32;
    /** 48dp — minimum touch target. */
    public static final int TOUCH = 48;

    // ------------------------------------------------------------- shape (dp radius)

    public static final int R_XS = 8;
    public static final int R_SM = 12;
    public static final int R_MD = 16;
    public static final int R_LG = 24;
    public static final int R_XL = 28;
    /** Fully rounded (pill) — pass to {@link #pill}. */
    public static final int R_FULL = 1000;

    // ------------------------------------------------------------- type scale (sp)

    public static final float T_LABEL_S = 11f;
    public static final float T_LABEL_M = 12f;
    public static final float T_BODY_S = 12f;
    public static final float T_BODY_M = 14f;
    public static final float T_TITLE_S = 14f;
    public static final float T_TITLE_M = 16f;
    public static final float T_TITLE_L = 22f;
    public static final float T_HEAD_S = 24f;
    public static final float T_DISPLAY_S = 36f;

    private M3() {
    }

    // ------------------------------------------------------------- palette

    /** Resolved M3 colour roles. Immutable; build one per screen. */
    public static final class Palette {
        public final boolean dark;

        public final int primary;
        public final int onPrimary;
        public final int primaryContainer;
        public final int onPrimaryContainer;

        public final int secondary;
        public final int onSecondary;
        public final int secondaryContainer;
        public final int onSecondaryContainer;

        public final int tertiary;
        public final int tertiaryContainer;
        public final int onTertiaryContainer;

        public final int surface;
        public final int onSurface;
        public final int surfaceVariant;
        public final int onSurfaceVariant;

        public final int surfaceContainerLowest;
        public final int surfaceContainerLow;
        public final int surfaceContainer;
        public final int surfaceContainerHigh;
        public final int surfaceContainerHighest;

        public final int outline;
        public final int outlineVariant;

        public final int error;
        public final int onError;
        public final int errorContainer;

        /** Default state-layer opacity for pressed/hovered surfaces. */
        public final float stateLayer = 0.12f;
        /** Disabled content, per M3 spec (38 %). */
        public final float disabled = 0.38f;

        Palette(boolean dark, int primary, int onPrimary, int primaryContainer,
                int onPrimaryContainer, int secondary, int onSecondary,
                int secondaryContainer, int onSecondaryContainer, int tertiary,
                int tertiaryContainer, int onTertiaryContainer, int surface,
                int onSurface, int surfaceVariant, int onSurfaceVariant,
                int containerLowest, int containerLow, int container,
                int containerHigh, int containerHighest, int outline,
                int outlineVariant, int error, int onError, int errorContainer) {
            this.dark = dark;
            this.primary = primary;
            this.onPrimary = onPrimary;
            this.primaryContainer = primaryContainer;
            this.onPrimaryContainer = onPrimaryContainer;
            this.secondary = secondary;
            this.onSecondary = onSecondary;
            this.secondaryContainer = secondaryContainer;
            this.onSecondaryContainer = onSecondaryContainer;
            this.tertiary = tertiary;
            this.tertiaryContainer = tertiaryContainer;
            this.onTertiaryContainer = onTertiaryContainer;
            this.surface = surface;
            this.onSurface = onSurface;
            this.surfaceVariant = surfaceVariant;
            this.onSurfaceVariant = onSurfaceVariant;
            this.surfaceContainerLowest = containerLowest;
            this.surfaceContainerLow = containerLow;
            this.surfaceContainer = container;
            this.surfaceContainerHigh = containerHigh;
            this.surfaceContainerHighest = containerHighest;
            this.outline = outline;
            this.outlineVariant = outlineVariant;
            this.error = error;
            this.onError = onError;
            this.errorContainer = errorContainer;
        }

        /** M3 "onSurface at 60 %" — secondary text such as artist names. */
        public int muted() {
            return withAlpha(onSurface, 0.70f);
        }

        /** M3 "onSurface at 38 %" — timestamps, hints. */
        public int faint() {
            return withAlpha(onSurface, 0.50f);
        }

        /** Divider line between list rows. */
        public int divider() {
            return outlineVariant;
        }

        /** Background of a pressed row / button state layer. */
        public int stateLayerOf(int contentColor) {
            return withAlpha(contentColor, stateLayer);
        }
    }

    /** Palette honouring the in-app theme switch. */
    public static Palette of(Context context) {
        return build(context, Prefs.resolveDark(context));
    }

    /** Palette pinned to dark — used by the immersive player and video screens. */
    public static Palette dark(Context context) {
        return build(context, true);
    }

    /** Palette pinned to light. */
    public static Palette light(Context context) {
        return build(context, false);
    }

    /** True when the palette is the wallpaper-derived Material You one. */
    public static boolean isDynamic(Context context) {
        return Build.VERSION.SDK_INT >= 31 && tone(context, "accent1", 40) != 0;
    }

    private static Palette build(Context context, boolean dark) {
        int accent = tone(context, "accent1", dark ? 80 : 40);
        if (accent != 0) {
            return dynamic(context, dark);
        }
        return fixed(dark);
    }

    // ------------------------------------------------------------- dynamic (Android 12+)

    private static Palette dynamic(Context context, boolean dark) {
        if (dark) {
            int surface = toneAt(context, "neutral1", 6);
            return new Palette(true,
                    tone(context, "accent1", 80),      // primary
                    tone(context, "accent1", 20),      // onPrimary
                    tone(context, "accent1", 30),      // primaryContainer
                    tone(context, "accent1", 90),      // onPrimaryContainer
                    tone(context, "accent2", 80),
                    tone(context, "accent2", 20),
                    tone(context, "accent2", 30),
                    tone(context, "accent2", 90),
                    tone(context, "accent3", 80),
                    tone(context, "accent3", 30),
                    tone(context, "accent3", 90),
                    surface,
                    toneAt(context, "neutral1", 90),   // onSurface
                    toneAt(context, "neutral2", 30),   // surfaceVariant
                    toneAt(context, "neutral2", 80),   // onSurfaceVariant
                    toneAt(context, "neutral1", 4),    // surfaceContainerLowest
                    toneAt(context, "neutral1", 10),   // surfaceContainerLow
                    toneAt(context, "neutral1", 12),   // surfaceContainer
                    toneAt(context, "neutral1", 17),   // surfaceContainerHigh
                    toneAt(context, "neutral1", 22),   // surfaceContainerHighest
                    tone(context, "neutral2", 60),     // outline
                    toneAt(context, "neutral2", 30),   // outlineVariant
                    0xFFF2B8B5,                        // error — semantic, never tinted
                    0xFF601410,                        // onError
                    0xFF8C1D18);                       // errorContainer
        }
        int surface = toneAt(context, "neutral1", 98);
        return new Palette(false,
                tone(context, "accent1", 40),
                tone(context, "accent1", 100),
                tone(context, "accent1", 90),
                tone(context, "accent1", 10),
                tone(context, "accent2", 40),
                tone(context, "accent2", 100),
                tone(context, "accent2", 90),
                tone(context, "accent2", 10),
                tone(context, "accent3", 40),
                tone(context, "accent3", 90),
                tone(context, "accent3", 10),
                surface,
                toneAt(context, "neutral1", 10),
                toneAt(context, "neutral2", 90),
                toneAt(context, "neutral2", 30),
                toneAt(context, "neutral1", 100),
                toneAt(context, "neutral1", 96),
                toneAt(context, "neutral1", 94),
                toneAt(context, "neutral1", 92),
                toneAt(context, "neutral1", 90),
                tone(context, "neutral2", 50),
                toneAt(context, "neutral2", 80),
                0xFFB3261E,                        // error — semantic, never tinted
                0xFFFFFFFF,                        // onError
                0xFFF9DEDC);                       // errorContainer
    }

    /**
     * Reads one step of the system Material You palette.
     *
     * @param family {@code accent1} / {@code accent2} / {@code accent3} / {@code neutral1} / {@code neutral2}
     * @param tone   M3 tone 0..100 (must land on a published step)
     * @return ARGB, or 0 when the platform does not expose the palette
     */
    private static int tone(Context context, String family, int t) {        if (Build.VERSION.SDK_INT < 31) {
            return 0;
        }
        int key = 1000 - t * 10;
        try {
            int id = context.getResources()
                    .getIdentifier("system_" + family + "_" + key, "color", "android");
            if (id == 0) {
                return 0;
            }
            return context.getResources().getColor(id, context.getTheme());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    // ------------------------------------------------------------- fixed fallback

    /**
     * One tone between two published steps of the system palette.
     *
     * <p>The platform only exposes every tenth tone ({@code system_neutral1_90}
     * and so on), while the M3 role table asks for 4, 6, 12, 17, 22, 92, 94,
     * 96 and 98. Reading the two neighbours and interpolating in L* keeps the
     * native screens on the same ladder as {@code dynamicColorScheme()}, so a
     * panel and a Compose card sitting side by side get the same fill.</p>
     */
    private static int toneAt(Context context, String family, int target) {
        int lo = (target / 10) * 10;
        if (lo < 0) {
            lo = 0;
        }
        int hi = lo + 10 > 100 ? 100 : lo + 10;
        int a = tone(context, family, lo);
        int b = tone(context, family, hi);
        if (a == 0) {
            return b;
        }
        if (b == 0 || target <= lo) {
            return a;
        }
        if (target >= hi) {
            return b;
        }
        float t = (target - lo) / (float) (hi - lo);
        float la = lightness(a);
        float lb = lightness(b);
        float want = la + (lb - la) * t;
        float have = luminance(a);
        if (have <= 0.00001f) {
            return a;
        }
        return scale(a, luminanceFromLightness(want) / have);
    }

    private static float lightness(int color) {
        return lightnessOf(luminance(color));
    }

    private static float lightnessOf(float y) {
        return y > 0.008856f ? 116f * (float) Math.cbrt(y) - 16f : 903.3f * y;
    }

    private static float luminanceFromLightness(float l) {
        return l > 8f ? (float) Math.pow((l + 16f) / 116f, 3) : l / 903.3f;
    }

    private static float luminance(int color) {
        return 0.2126f * toLinear(((color >> 16) & 0xFF) / 255f)
                + 0.7152f * toLinear(((color >> 8) & 0xFF) / 255f)
                + 0.0722f * toLinear((color & 0xFF) / 255f);
    }

    private static float toLinear(float v) {
        return v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4);
    }

    private static float toGamma(float v) {
        return v <= 0.0031308f ? v * 12.92f : 1.055f * (float) Math.pow(v, 1 / 2.4) - 0.055f;
    }

    /** Scales a colour's luminance by {@code k}, keeping its hue and chroma. */
    private static int scale(int color, float k) {
        int r = Math.round(toGamma(toLinear(((color >> 16) & 0xFF) / 255f) * k) * 255f);
        int g = Math.round(toGamma(toLinear(((color >> 8) & 0xFF) / 255f) * k) * 255f);
        int b = Math.round(toGamma(toLinear((color & 0xFF) / 255f) * k) * 255f);
        return 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    /** Violet scheme used below Android 12 and when the system palette is hidden. */
    private static Palette fixed(boolean dark) {
        if (dark) {
            return new Palette(true,
                    0xFFC9BFFF, 0xFF2E1A85, 0xFF4630B8, 0xFFE7DEFF,
                    0xFFC9C2DC, 0xFF332D41, 0xFF474455, 0xFFE5DFF9,
                    0xFFEFB8CE, 0xFF62384C, 0xFFFFD9E5,
                    0xFF131218, 0xFFE5E1E9, 0xFF47464F, 0xFFC8C5D0,
                    0xFF0D0C11, 0xFF1B1A20, 0xFF1F1E24, 0xFF2A282F, 0xFF35333A,
                    0xFF928F9A, 0xFF47464F,
                    0xFFF2B8B5, 0xFF601410, 0xFF8C1D18);
        }
        return new Palette(false,
                0xFF6A4EF6, 0xFFFFFFFF, 0xFFE7DEFF, 0xFF1E0A66,
                0xFF5F5B71, 0xFFFFFFFF, 0xFFE5DFF9, 0xFF1B1A2C,
                0xFF7C5265, 0xFFFFD9E5, 0xFF31101E,
                0xFFFCFAFF, 0xFF1B1B21, 0xFFE6E0F0, 0xFF47464F,
                0xFFFFFFFF, 0xFFF6F3FC, 0xFFF0EDF7, 0xFFEAE7F1, 0xFFE4E1EB,
                0xFF787680, 0xFFC8C5D0,
                0xFFB3261E, 0xFFFFFFFF, 0xFFF9DEDC);
    }

    // ------------------------------------------------------------- colour maths

    public static int withAlpha(int color, float alpha) {
        int a = Math.round(255f * Math.max(0f, Math.min(1f, alpha)));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** Linear blend of {@code over} onto {@code base} at {@code ratio} (0..1). */
    public static int blend(int base, int over, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        int br = (base >> 16) & 0xFF;
        int bg = (base >> 8) & 0xFF;
        int bb = base & 0xFF;
        int or = (over >> 16) & 0xFF;
        int og = (over >> 8) & 0xFF;
        int ob = over & 0xFF;
        int cr = Math.round(br + (or - br) * r);
        int cg = Math.round(bg + (og - bg) * r);
        int cb = Math.round(bb + (ob - bb) * r);
        return 0xFF000000 | (cr << 16) | (cg << 8) | cb;
    }

    // ------------------------------------------------------------- sizing helpers

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                value, context.getResources().getDisplayMetrics()));
    }

    public static float sp(Context context, float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                value, context.getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------- drawable factories

    /** Solid rounded rectangle — the M3 "filled surface". */
    public static GradientDrawable fill(Context context, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(context, radiusDp));
        return d;
    }

    /** Outlined rounded rectangle — M3 "outlined" surfaces and text fields. */
    public static GradientDrawable outline(Context context, int fillColor,
                                           int strokeColor, float radiusDp) {
        GradientDrawable d = fill(context, fillColor, radiusDp);
        d.setStroke(dp(context, 1f), strokeColor);
        return d;
    }

    /** Fully rounded pill — chips, badges. */
    public static GradientDrawable pill(Context context, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(context, 1000f));
        return d;
    }

    /**
     * Rounded background with an M3 state layer on top.
     *
     * @param contentColor colour of the ripple, normally the text/icon colour
     */
    public static RippleDrawable ripple(Context context, int backgroundColor,
                                        int contentColor, float radiusDp) {
        GradientDrawable mask = fill(context, 0xFFFFFFFF, radiusDp);
        return new RippleDrawable(
                ColorStateList.valueOf(withAlpha(contentColor, 0.12f)),
                fill(context, backgroundColor, radiusDp),
                mask);
    }

    /** Ripple over a transparent background — icon buttons. */
    public static RippleDrawable rippleTransparent(Context context, int contentColor,
                                                   float radiusDp) {
        GradientDrawable mask = fill(context, 0xFFFFFFFF, radiusDp);
        return new RippleDrawable(
                ColorStateList.valueOf(withAlpha(contentColor, 0.12f)),
                null, mask);
    }

    // ------------------------------------------------------------- component factories

    /** Filled button — one high-emphasis action per screen. */
    public static final int BUTTON_FILLED = 0;
    /** Tonal button — secondary actions. */
    public static final int BUTTON_TONAL = 1;
    /** Outlined button — neutral actions. */
    public static final int BUTTON_OUTLINED = 2;
    /** Text button — lowest emphasis, dialogs. */
    public static final int BUTTON_TEXT = 3;

    /**
     * M3 icon button: 48dp touch target, 24dp glyph, circular state layer.
     * Every icon-only action in the app goes through here so hit areas match.
     */
    public static ImageView iconButton(Context context, Palette palette, int iconRes,
                                       String description, int tint) {
        ImageView view = new ImageView(context);
        view.setImageResource(iconRes);
        view.setColorFilter(tint);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(context, 12);
        view.setPadding(pad, pad, pad, pad);
        view.setBackground(rippleTransparent(context, tint, TOUCH / 2f));
        view.setMinimumWidth(dp(context, TOUCH));
        view.setMinimumHeight(dp(context, TOUCH));
        if (description != null) {
            view.setContentDescription(description);
        }
        return view;
    }

    /** M3 button — capsule shape, 48dp tall, one shared set of paddings. */
    public static TextView button(Context context, Palette palette, String text, int style) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, T_TITLE_S);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, TOUCH));
        view.setPadding(dp(context, S5), dp(context, S3), dp(context, S5), dp(context, S3));

        int background;
        int content;
        switch (style) {
            case BUTTON_TONAL:
                background = palette.secondaryContainer;
                content = palette.onSecondaryContainer;
                break;
            case BUTTON_OUTLINED:
                background = palette.surface;
                content = palette.primary;
                break;
            case BUTTON_TEXT:
                background = 0x00000000;
                content = palette.primary;
                break;
            case BUTTON_FILLED:
            default:
                background = palette.primary;
                content = palette.onPrimary;
                break;
        }
        view.setTextColor(content);
        view.setBackground(style == BUTTON_OUTLINED
                ? outline(context, background, palette.outline, R_FULL)
                : ripple(context, background, content, R_FULL));
        return view;
    }

    /** M3 card surface — filled with surfaceContainerLow, 16dp corners. */
    public static LinearLayout card(Context context, Palette palette) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(fill(context, palette.surfaceContainerLow, R_MD));
        card.setClipToOutline(true);
        return card;
    }

    /** Small caps-ish section label above a card group. */
    public static TextView sectionHeader(Context context, Palette palette, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, T_LABEL_M);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(palette.onSurfaceVariant);
        view.setLetterSpacing(0.02f);
        return view;
    }

    /** Filled text field — 48dp tall, 12dp corners, no floating label. */
    public static EditText textField(Context context, Palette palette, String hint,
                                     String value, int inputType) {
        EditText field = new EditText(context);
        field.setHint(hint);
        field.setText(value == null ? "" : value);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, T_BODY_M);
        field.setTextColor(palette.onSurface);
        field.setHintTextColor(withAlpha(palette.onSurfaceVariant, 0.90f));
        field.setInputType(inputType);
        field.setSingleLine(true);
        field.setMinHeight(dp(context, TOUCH));
        field.setBackground(fill(context, palette.surfaceContainerHigh, R_SM));
        field.setPadding(dp(context, S4), dp(context, S3), dp(context, S4), dp(context, S3));
        return field;
    }

    /** 1dp divider inset by the M3 list gutter. */
    public static View divider(Context context, Palette palette) {
        View line = new View(context);
        line.setBackgroundColor(palette.divider());
        return line;
    }

    /**
     * M3 small top app bar: 56dp tall, 48dp navigation icon, 22sp title aligned
     * to the start of the content column. Callers append their own trailing
     * actions; the title takes the remaining width.
     */
    public static LinearLayout topBar(Context context, Palette palette, String title,
                                      View.OnClickListener back) {
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4));
        bar.setMinimumHeight(dp(context, 56));

        if (back != null) {
            ImageView nav = iconButton(context, palette,
                    drawableId(context, "mv_ic_back"), "返回", palette.onSurface);
            nav.setOnClickListener(back);
            bar.addView(nav, new LinearLayout.LayoutParams(dp(context, TOUCH), dp(context, TOUCH)));
        }

        TextView heading = new TextView(context);
        heading.setText(title);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, T_TITLE_L);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setTextColor(palette.onSurface);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.leftMargin = dp(context, back == null ? S4 : S1);
        bar.addView(heading, params);
        return bar;
    }

    /** M3 linear progress indicator — 4dp tall, primary on surfaceContainerHighest. */
    public static ProgressBar progress(Context context, Palette palette) {
        ProgressBar bar = new ProgressBar(context, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(palette.primary));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(palette.surfaceContainerHighest));
        return bar;
    }

    /** Small pill label — "管理员", "已停用", counts. */
    public static TextView chip(Context context, Palette palette, String text, int background,
                                int content) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, T_LABEL_S);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(content);
        view.setBackground(pill(context, background));
        view.setPadding(dp(context, S2), dp(context, 2), dp(context, S2), dp(context, 2));
        view.setSingleLine(true);
        return view;
    }

    /** Body text — the workhorse label used by rows and cards. */
    public static TextView text(Context context, Palette palette, String text, float size,
                                int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        view.setTextColor(color);
        return view;
    }

    /** Round filled surface — video play button, avatars. */
    public static RippleDrawable circle(Context context, int backgroundColor, int contentColor) {
        GradientDrawable body = new GradientDrawable();
        body.setShape(GradientDrawable.OVAL);
        body.setColor(backgroundColor);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(0xFFFFFFFF);
        return new RippleDrawable(
                ColorStateList.valueOf(withAlpha(contentColor, 0.16f)), body, mask);
    }

    /** Resolves a drawable by name through the app's own resources. */
    public static int drawableId(Context context, String name) {
        return context.getResources().getIdentifier(name, "drawable", context.getPackageName());
    }

    // ------------------------------------------------------------- system bars

    /**
     * Paints the status/navigation bars with the palette and flips the icon
     * tint. Call this <em>after</em> {@code setContentView}: several ROMs throw
     * from {@code Window.getInsetsController()} while the decor view is absent.
     */
    public static void systemBars(Activity activity, Palette palette) {
        Window window = activity.getWindow();
        try {
            window.setStatusBarColor(palette.surface);
            window.setNavigationBarColor(palette.surface);
        } catch (Throwable ignored) {
            return;
        }
        boolean lightIcons = palette.dark;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = window.getInsetsController();
                if (c != null) {
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(lightIcons ? 0 : mask, mask);
                }
            } else if (Build.VERSION.SDK_INT >= 23) {
                View decor = window.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (lightIcons) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    if (lightIcons) {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    } else {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
            // ROM refused the call; bar colour alone is good enough.
        }
    }
}
