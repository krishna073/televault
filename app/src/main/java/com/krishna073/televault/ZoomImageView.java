package com.krishna073.televault;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** Full-screen image with pinch-to-zoom, double-tap zoom and drag pan. */
public final class ZoomImageView extends ImageView {
    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private float baseScale = 1f;
    private float zoom = 1f; // relative to baseScale, 1..5
    private float lastX, lastY;
    private boolean dragging = false;

    public ZoomImageView(Context ctx) {
        super(ctx);
        setScaleType(ScaleType.MATRIX);
        setBackgroundColor(0xFF000000);
        scaleDetector = new ScaleGestureDetector(ctx,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(ScaleGestureDetector d) {
                        float next = clamp(zoom * d.getScaleFactor(), 1f, 5f);
                        float factor = next / zoom;
                        zoom = next;
                        matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                        clampPan();
                        setImageMatrix(matrix);
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(ctx,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDoubleTap(MotionEvent e) {
                        float target = zoom > 1.05f ? 1f : 2.5f;
                        float factor = target / zoom;
                        zoom = target;
                        if (zoom == 1f) resetMatrix();
                        else {
                            matrix.postScale(factor, factor, e.getX(), e.getY());
                            clampPan();
                            setImageMatrix(matrix);
                        }
                        return true;
                    }
                });
    }

    @Override public void setImageBitmap(Bitmap bmp) {
        super.setImageBitmap(bmp);
        zoom = 1f;
        resetMatrix();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (zoom == 1f) resetMatrix();
    }

    private void resetMatrix() {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || getHeight() == 0
                || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return;
        float scale = Math.min((float) getWidth() / d.getIntrinsicWidth(),
                (float) getHeight() / d.getIntrinsicHeight());
        baseScale = scale;
        float dx = (getWidth() - d.getIntrinsicWidth() * scale) / 2f;
        float dy = (getHeight() - d.getIntrinsicHeight() * scale) / 2f;
        matrix.reset();
        matrix.postScale(scale, scale);
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }

    private void clampPan() {
        Drawable d = getDrawable();
        if (d == null) return;
        float[] v = new float[9];
        matrix.getValues(v);
        float scale = v[Matrix.MSCALE_X];
        float imgW = d.getIntrinsicWidth() * scale;
        float imgH = d.getIntrinsicHeight() * scale;
        float tx = v[Matrix.MTRANS_X];
        float ty = v[Matrix.MTRANS_Y];
        float nextTx = imgW <= getWidth() ? (getWidth() - imgW) / 2f
                : clamp(tx, getWidth() - imgW, 0f);
        float nextTy = imgH <= getHeight() ? (getHeight() - imgH) / 2f
                : clamp(ty, getHeight() - imgH, 0f);
        matrix.postTranslate(nextTx - tx, nextTy - ty);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        gestureDetector.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX(); lastY = e.getY(); dragging = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && !scaleDetector.isInProgress() && zoom > 1f
                        && e.getPointerCount() == 1) {
                    matrix.postTranslate(e.getX() - lastX, e.getY() - lastY);
                    clampPan();
                    setImageMatrix(matrix);
                }
                lastX = e.getX(); lastY = e.getY();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
        }
        return true;
    }
}
