package com.aqualight.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/** R/G/B channel dial: value 0..255, 0 at 12 o'clock, increasing clockwise. */
public final class RgbDialView extends View {

    public interface Listener {
        void onValueChanged(int value);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialFacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();

    private int value;
    private Listener listener;

    public RgbDialView(Context context) {
        super(context);
        init();
    }

    public RgbDialView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(0x34355777);
        dialFacePaint.setColor(0x8CFFFFFF);
        fillPaint.setStyle(Paint.Style.STROKE);
        fillPaint.setStrokeCap(Paint.Cap.ROUND);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(Color.rgb(0x14, 0x2D, 0x48));
        textPaint.setFakeBoldText(true);
    }

    public void setChannelColor(int color) {
        fillPaint.setColor(color);
        invalidate();
    }

    public void setValue(int v) {
        int clamped = Math.max(0, Math.min(255, v));
        if (this.value == clamped) return;
        this.value = clamped;
        invalidate();
    }

    public int getValue() {
        return value;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setEnabledControl(boolean on) {
        setEnabled(on);
        setAlpha(on ? 1f : 0.6f);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float diameter = Math.min(w, h);
        float stroke = Math.min(dp(8), diameter * 0.057f);
        float radius = diameter * 0.422f;
        trackPaint.setStrokeWidth(stroke);
        fillPaint.setStrokeWidth(stroke);
        arc.set(cx - radius, cy - radius, cx + radius, cy + radius);

        canvas.drawCircle(cx, cy, radius, dialFacePaint);
        canvas.drawArc(arc, 0, 360, false, trackPaint);

        // fill: 0 at top, clockwise. Android angles: 0=3 o'clock, clockwise positive.
        // Start at -90 (12 o'clock). Sweep = value/255*360.
        float sweep = (value / 255f) * 360f;
        if (sweep > 0.5f) {
            canvas.drawArc(arc, -90f, sweep, false, fillPaint);
        }

        // center number
        textPaint.setTextSize(Math.min(dp(32), Math.min(w, h) * 0.235f));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(String.valueOf(value), cx, baseline, textPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (listener == null) return super.onTouchEvent(event);
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                double degrees = Math.toDegrees(Math.atan2(event.getX() - getWidth() / 2f,
                        -(event.getY() - getHeight() / 2f)));
                if (degrees < 0) degrees += 360;
                int newValue = (int) Math.round(degrees / 360.0 * 255.0);
                setValue(newValue);
                listener.onValueChanged(newValue);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private int dp(int value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
