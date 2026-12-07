package cn.zengsiyuan.musicplayer.mv;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

/**
 * Scrolling lyric pane for the now-playing screen.
 *
 * <p>This is a self-drawn view rather than a RecyclerView: the build has no
 * recyclerview artifact on the classpath, and the centring rule here needs an
 * exact pixel offset anyway.  Every line sits in a fixed-height slot, so the
 * scroll target for line {@code i} is simply
 * {@code i * slot + slot / 2 - height / 2} â€” the same result
 * LinearSmoothScroller's SNAP_TO_START + calculateDyToMakeVisible produces,
 * without the adapter round-trip.</p>
 */
public final class LyricView extends View {

    /** Called when the listener taps a line; the player should seek there. */
    public interface OnLineTap {
        void onLineTap(long atMs, int index);
    }

    private static final long SCROLL_MS = 340L;
    /** Slot height in dp. Fixed so a line never shoves its neighbours around. */
    private static final float SLOT_DP = 46f;
    private static final float CURRENT_SP = 20f;
    private static final float IDLE_SP = 15f;
    private static final long HOLD_AFTER_DRAG_MS = 4000L;

    private final Paint currentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint idlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptySubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    private long[] times = new long[0];
    private String[] texts = new String[0];
    private int current = -1;

    /** Pixels scrolled. Line i's centre renders at i*slot + slot/2 - scroll. */
    private float scroll;
    private boolean placed;

    private ValueAnimator animator;
    private OnLineTap tapListener;

    private final int touchSlop;
    private float downY;
    private float dragOriginScroll;
    private boolean dragging;
    private long holdUntil;

    private float textScale = 1f;

    private String emptyMain = "暂无歌词";
    private String emptySub = "在歌曲同目录放一个同名 .lrc 文件";

    public LyricView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        currentPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        currentPaint.setTextAlign(Paint.Align.CENTER);
        currentPaint.setColor(Color.WHITE);
        currentPaint.setTextSize(CURRENT_SP * sp());

        idlePaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        idlePaint.setTextAlign(Paint.Align.CENTER);
        idlePaint.setColor(Color.WHITE);
        idlePaint.setTextSize(IDLE_SP * sp());

        emptyPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        emptyPaint.setTextAlign(Paint.Align.CENTER);
        emptyPaint.setColor(Color.WHITE);
        emptyPaint.setTextSize(17f * sp());

        emptySubPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        emptySubPaint.setTextAlign(Paint.Align.CENTER);
        emptySubPaint.setColor(Color.WHITE);
        emptySubPaint.setTextSize(13f * sp());

        setWillNotDraw(false);
    }

    /** sp -> px, honouring the user's font scale. */
    private float sp() {
        return getResources().getDisplayMetrics().scaledDensity;
    }

    private float slot() {
        return SLOT_DP * density;
    }

    // ------------------------------------------------------------------ input

    /** Replaces the lyric data; a new song always jumps straight to its line. */
    public void setLyrics(Lyrics value) {
        cancelAnim();
        if (value == null || !value.hasText()) {
            times = new long[0];
            texts = new String[0];
            current = -1;
            placed = false;
            scroll = 0f;
            invalidate();
            return;
        }
        times = value.times;
        texts = value.texts;
        current = -1;
        if (getHeight() > 0) {
            // Start on the first line, centred, before the song reaches it.
            scroll = scrollFor(0);
            placed = true;
        } else {
            placed = false;
            scroll = 0f;
        }
        invalidate();
    }

    public void setEmptyHint(String main, String sub) {
        emptyMain = main == null ? "" : main;
        emptySub = sub == null ? "" : sub;
        invalidate();
    }

    /** 1.0 is the standard size; the settings row feeds 0.87 / 1.0 / 1.13. */
    public void setTextScale(float scale) {
        textScale = Math.max(0.7f, Math.min(1.6f, scale));
        currentPaint.setTextSize(CURRENT_SP * sp() * textScale);
        idlePaint.setTextSize(IDLE_SP * sp() * textScale);
        invalidate();
    }

    public void setLineColor(int color) {
        currentPaint.setColor(color);
        idlePaint.setColor(color);
        emptyPaint.setColor(color);
        emptySubPaint.setColor(color);
        invalidate();
    }

    public void setOnLineTap(OnLineTap listener) {
        tapListener = listener;
    }

    public int currentIndex() {
        return current;
    }

    /**
     * Moves the highlight to whatever line covers {@code positionMs}. The
     * binary search is the same one Lyrics.index() performs; kept inline so a
     * 500 ms tick costs two comparisons instead of a virtual call.
     */
    public void setPosition(long positionMs) {
        if (times.length == 0) {
            return;
        }
        if (SystemClock.uptimeMillis() < holdUntil) {
            return;
        }
        int index = indexAt(positionMs);
        if (index == current) {
            return;
        }
        current = index;
        if (index < 0) {
            invalidate();
            return;
        }
        animateTo(index);
    }

    private int indexAt(long positionMs) {
        int low = 0;
        int high = times.length - 1;
        int found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (times[mid] <= positionMs) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return found;
    }

    /** Scroll offset that puts line {@code index} exactly on the centre line. */
    private float scrollFor(int index) {
        return index * slot() + slot() / 2f - getHeight() / 2f;
    }

    private void animateTo(final int index) {
        if (getHeight() == 0) {
            placed = false;
            return;
        }
        cancelAnim();
        float from = scroll;
        float to = scrollFor(index);
        if (!placed) {
            // First line of a song: no glide from wherever the old one stopped.
            scroll = to;
            placed = true;
            invalidate();
            return;
        }
        if (Math.abs(to - from) < 1f) {
            scroll = to;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(from, to);
        animator.setDuration(SCROLL_MS);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                scroll = (Float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnim();
        super.onDetachedFromWindow();
    }

    private void cancelAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    // ------------------------------------------------------------------ draw

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!placed && current >= 0) {
            scroll = scrollFor(current);
            placed = true;
        }
        if (!placed && times.length > 0) {
            scroll = scrollFor(0);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int height = getHeight();
        int width = getWidth();
        if (height <= 0 || width <= 0) {
            return;
        }
        if (times.length == 0) {
            drawEmpty(canvas, width, height);
            return;
        }

        float slot = slot();
        float centerY = height / 2f;
        float maxWidth = width - dp(48);

        int first = Math.max(0, (int) Math.floor((scroll - centerY) / slot) - 1);
        int last = Math.min(times.length - 1, (int) Math.ceil((scroll + centerY * 2f) / slot) + 1);

        for (int i = first; i <= last; i++) {
            String text = texts[i];
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            text = text.trim();

            float y = i * slot + slot / 2f - scroll;
            float distance = Math.abs(y - centerY);

            // Parabolic falloff: full opacity on the centre line, gone before
            // the text reaches the top or bottom edge. This is the fade mask,
            // done per line instead of a gradient layer so it never needs a
            // saveLayer (which costs a full-size offscreen buffer each frame).
            float fade = 1f - (distance / centerY);
            if (fade <= 0.02f) {
                continue;
            }
            fade = fade * fade * (3f - 2f * fade);

            boolean isCurrent = i == current;
            Paint paint = isCurrent ? currentPaint : idlePaint;
            float baseAlpha = isCurrent ? 1f : 0.38f;

            String shown = text;
            float size = paint.getTextSize();
            if (isCurrent) {
                float measured = paint.measureText(shown);
                if (measured > maxWidth) {
                    float scaled = size * maxWidth / measured;
                    paint.setTextSize(Math.max(13f * sp() * textScale, scaled));
                }
            } else {
                shown = ellipsize(paint, text, maxWidth);
            }

            int alpha = (int) (255f * baseAlpha * fade);
            paint.setAlpha(Math.max(0, Math.min(255, alpha)));
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseline = y - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(shown, width / 2f, baseline, paint);

            if (isCurrent) {
                paint.setTextSize(CURRENT_SP * sp() * textScale);
            }
        }
    }

    private void drawEmpty(Canvas canvas, int width, int height) {
        float centerY = height / 2f;
        emptyPaint.setAlpha(200);
        emptySubPaint.setAlpha(110);
        canvas.drawText(emptyMain, width / 2f, centerY, emptyPaint);
        if (!TextUtils.isEmpty(emptySub)) {
            canvas.drawText(emptySub, width / 2f,
                    centerY + emptySubPaint.getTextSize() * 1.9f, emptySubPaint);
        }
    }

    /** Centred single line: clip with an ellipsis rather than wrap and overlap. */
    private static String ellipsize(Paint paint, String text, float maxWidth) {
        if (paint.measureText(text) <= maxWidth) {
            return text;
        }
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (paint.measureText(text, 0, mid) <= maxWidth - paint.measureText("…")) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo <= 0 ? "…" : text.substring(0, lo).trim() + "…";
    }

    // ----------------------------------------------------------------- touch

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (times.length == 0) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelAnim();
                downY = event.getY();
                dragOriginScroll = scroll;
                dragging = false;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = event.getY() - downY;
                if (!dragging && Math.abs(dy) > touchSlop) {
                    dragging = true;
                }
                if (dragging) {
                    float min = scrollFor(0);
                    float max = scrollFor(times.length - 1);
                    scroll = Math.max(min, Math.min(max, dragOriginScroll - dy));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    // Snap to the nearest slot and keep the timer off this pane
                    // for a moment, otherwise the next tick yanks it back.
                    int nearest = Math.max(0, Math.min(times.length - 1,
                            Math.round((scroll + getHeight() / 2f - slot() / 2f) / slot())));
                    current = nearest;
                    holdUntil = SystemClock.uptimeMillis() + HOLD_AFTER_DRAG_MS;
                    animateTo(nearest);
                } else {
                    int index = lineAt(event.getY());
                    if (index >= 0) {
                        current = index;
                        placed = true;
                        animateTo(index);
                        holdUntil = SystemClock.uptimeMillis() + HOLD_AFTER_DRAG_MS;
                        if (tapListener != null) {
                            tapListener.onLineTap(times[index], index);
                        }
                    }
                }
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private int lineAt(float y) {
        float slot = slot();
        int index = (int) Math.floor((y + scroll) / slot);
        return index >= 0 && index < times.length ? index : -1;
    }

    private float dp(float value) {
        return value * density;
    }
}
