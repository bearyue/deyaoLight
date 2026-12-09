package com.aqualight.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.MotionEvent;
import android.view.View;

/** Selects hue by angle and saturation by distance from the white center. */
final class ColorWheelView extends View {
    interface Listener {
        void onColorChanged(int color, boolean committed);
    }

    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint detail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] hsv = new float[3];
    private Bitmap colorMap;
    private Listener listener;
    private float centerX, centerY, radius;
    private int color = Color.WHITE;
    private int deviceColor = Color.WHITE;
    private boolean selecting;

    ColorWheelView(Context context) {
        super(context);
        setClickable(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setColor(int color) {
        deviceColor = color;
        if (!selecting && this.color != color) {
            this.color = color;
            invalidate();
        }
    }

    boolean isSelecting() {
        return selecting;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.56f);
        if (!enabled && selecting) finishSelection(false);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int desired = Math.round(dp(320));
        int width = resolveSize(desired, widthSpec);
        setMeasuredDimension(width, resolveSize(Math.min(width, desired), heightSpec));
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        centerX = width / 2f;
        centerY = height / 2f;
        radius = Math.min(centerX, centerY) - dp(15);
        if (radius <= 0) return;
        Shader hue = new SweepGradient(centerX, centerY, new int[]{
                Color.CYAN, Color.GREEN, Color.YELLOW, Color.RED,
                Color.MAGENTA, Color.BLUE, Color.CYAN
        }, null);
        Shader saturation = new RadialGradient(centerX, centerY, radius,
                Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP);
        disc.setShader(new ComposeShader(hue, saturation, PorterDuff.Mode.SRC_OVER));
        if (colorMap != null) colorMap.recycle();
        colorMap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(colorMap).drawCircle(centerX, centerY, radius, disc);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (radius <= 0) return;
        detail.setColor(0xDCFFFFFF);
        canvas.drawCircle(centerX, centerY, radius + dp(5), detail);
        canvas.drawBitmap(colorMap, 0, 0, null);

        Color.colorToHSV(color, hsv);
        double angle = Math.toRadians(180 - hsv[0]);
        float distance = hsv[1] * radius;
        float x = centerX + (float) Math.cos(angle) * distance;
        float y = centerY + (float) Math.sin(angle) * distance;
        detail.setColor(0x70233C56);
        canvas.drawCircle(x, y, dp(10), detail);
        detail.setColor(Color.WHITE);
        canvas.drawCircle(x, y, dp(9), detail);
        detail.setColor(color);
        canvas.drawCircle(x, y, dp(7), detail);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || radius <= 0) return false;
        float dx = event.getX() - centerX;
        float dy = event.getY() - centerY;
        float distance = (float) Math.hypot(dx, dy);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (distance > radius) return false;
                selecting = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                select(dx, dy, distance);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!selecting) return false;
                select(dx, dy, distance);
                return true;
            case MotionEvent.ACTION_UP:
                if (!selecting) return false;
                select(dx, dy, distance);
                performClick();
                finishSelection(true);
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (selecting) finishSelection(false);
                return true;
            default:
                return selecting;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private void select(float dx, float dy, float distance) {
        if (distance >= radius) {
            float scale = Math.max(0, radius - dp(1)) / distance;
            dx *= scale;
            dy *= scale;
        }
        int x = Math.max(0, Math.min(colorMap.getWidth() - 1, (int) (centerX + dx)));
        int y = Math.max(0, Math.min(colorMap.getHeight() - 1, (int) (centerY + dy)));
        color = colorMap.getPixel(x, y) | 0xFF000000;
        invalidate();
        if (listener != null) listener.onColorChanged(color, false);
    }

    private void finishSelection(boolean committed) {
        selecting = false;
        getParent().requestDisallowInterceptTouchEvent(false);
        if (!committed) color = deviceColor;
        invalidate();
        if (listener != null) listener.onColorChanged(color, committed);
    }

    private float dp(int value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
