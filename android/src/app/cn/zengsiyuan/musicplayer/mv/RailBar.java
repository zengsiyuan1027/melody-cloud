package cn.zengsiyuan.musicplayer.mv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * A progress rail that actually draws its rail.
 *
 * <p>Both sliders on this screen used to be {@code android.widget.SeekBar} fed
 * a hand-built {@code LayerDrawable}. On the 2K tablet that produced a thumb
 * floating in mid-air: the layer insets collapsed the 4dp rail to zero height,
 * so the only visible part of the control was the handle. This view replaces
 * the whole arrangement — rail, played portion and handle are three fills drawn
 * between the handle's own radius, which cannot collapse.</p>
 *
 * <p>Geometry is deliberately simple: the touchable strip is the full view, the
 * rail spans {@code thumbRadius .. width - thumbRadius} so the handle never
 * leaves the track, and every dimension is set in dp by the caller.</p>
 */
public final class RailBar extends View {

    /** Fired continuously, including while the user drags. */
    public interface OnChange {
        void onProgress(RailBar bar, int progress, boolean fromUser);
    }

    /** Fired once, when the finger lifts; this is where the seek belongs. */
    public interface OnDone {
        void onProgress(RailBar bar, int progress);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rail = new RectF();

    private final float density;
    private final int touchSlop;

    private int max = 100;
    private int progress = 0;
    private float barHeightDp = 4f;
    private float thumbRadiusDp = 7f;
    private boolean pressed;

    private float downX;
    private boolean dragged;

    private OnChange change;
    private OnDone done;

    public RailBar(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        trackPaint.setColor(0x33FFFFFF);
        fillPaint.setColor(0xFFFFFFFF);
        thumbPaint.setColor(0xFFFFFFFF);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(2f));
        ringPaint.setColor(0x66000000);
        setWillNotDraw(false);
    }

    // ------------------------------------------------------------------ config

    public void setTrackColor(int color) {
        trackPaint.setColor(color);
        invalidate();
    }

    public void setFillColor(int color) {
        fillPaint.setColor(color);
        invalidate();
    }

    public void setThumbColor(int color) {
        thumbPaint.setColor(color);
        invalidate();
    }

    public void setBarHeightDp(float value) {
        barHeightDp = Math.max(1f, value);
        invalidate();
    }

    public void setThumbRadiusDp(float value) {
        thumbRadiusDp = Math.max(2f, value);
        invalidate();
    }

    public void setMax(int value) {
        max = Math.max(1, value);
        progress = Math.min(progress, max);
        invalidate();
    }

    public int getProgress() {
        return progress;
    }

    public void setProgress(int value) {
        int next = Math.max(0, Math.min(max, value));
        if (next == progress) {
            return;
        }
        progress = next;
        invalidate();
    }

    public void setOnChange(OnChange listener) {
        change = listener;
    }

    public void setOnDone(OnDone listener) {
        done = listener;
    }

    // ------------------------------------------------------------------ measure

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int minHeight = Math.round(dp(thumbRadiusDp * 2f + 8f));
        int height = resolveSize(Math.max(minHeight, getSuggestedMinimumHeight()), heightSpec);
        int width = resolveSize(getSuggestedMinimumWidth(), widthSpec);
        setMeasuredDimension(width, height);
    }

    // --------------------------------------------------------------------- draw

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        float thumb = dp(thumbRadiusDp);
        float bar = dp(barHeightDp);
        float left = thumb;
        float right = width - thumb;
        if (right <= left) {
            return;
        }
        float cy = height / 2f;

        rail.set(left, cy - bar / 2f, right, cy + bar / 2f);
        float radius = bar / 2f;
        canvas.drawRoundRect(rail, radius, radius, trackPaint);

        float ratio = max <= 0 ? 0f : (float) progress / (float) max;
        float head = left + (right - left) * ratio;
        if (head > left) {
            rail.set(left, cy - bar / 2f, head, cy + bar / 2f);
            canvas.drawRoundRect(rail, radius, radius, fillPaint);
        }

        // Handle: a filled dot plus a hairline dark ring, so it stays readable
        // on both the light and the dark half of the rail.
        canvas.drawCircle(head, cy, thumb - dp(1f), ringPaint);
        canvas.drawCircle(head, cy, thumb - dp(1.6f), thumbPaint);
    }

    // -------------------------------------------------------------------- input

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                dragged = false;
                downX = event.getX();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                track(event.getX(), true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragged && Math.abs(event.getX() - downX) > touchSlop) {
                    dragged = true;
                }
                track(event.getX(), true);
                return true;
            case MotionEvent.ACTION_UP:
                pressed = false;
                track(event.getX(), true);
                if (done != null) {
                    done.onProgress(this, progress);
                }
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void track(float x, boolean fromUser) {
        float thumb = dp(thumbRadiusDp);
        float left = thumb;
        float right = getWidth() - thumb;
        if (right <= left) {
            return;
        }
        float ratio = Math.max(0f, Math.min(1f, (x - left) / (right - left)));
        int next = Math.round(ratio * max);
        if (next != progress) {
            progress = next;
            invalidate();
        }
        if (change != null) {
            change.onProgress(this, progress, fromUser);
        }
    }

    private float dp(float value) {
        return value * density;
    }
}
