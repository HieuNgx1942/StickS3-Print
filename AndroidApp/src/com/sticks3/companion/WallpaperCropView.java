package com.sticks3.companion;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Aspect-ratio locked wallpaper crop editor for StickS3 (240x135 landscape / 135x240 portrait).
 * Supports 1-finger drag + 2-finger pinch zoom with strict bounds clamping so there are zero gaps.
 */
public class WallpaperCropView extends View {
    private Bitmap bitmap;
    private int targetW = 240;
    private int targetH = 135;

    private final RectF cropRect = new RectF();
    private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint scrimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float scale = 1f;
    private float minScale = 1f;
    private float maxScale = 5f;
    private float offsetX = 0f;
    private float offsetY = 0f;

    private float lastX = 0f;
    private float lastY = 0f;
    private boolean dragging = false;
    private final ScaleGestureDetector scaleDetector;

    public WallpaperCropView(Context ctx) {
        super(ctx);
        scrimPaint.setColor(0xB8000000);
        scrimPaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(0xCCFFFFFF);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1.5f));

        cornerPaint.setColor(0xFFFFFFFF);
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(dp(3f));
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);

        gridPaint.setColor(0x40FFFFFF);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(0.8f));

        scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float factor = d.getScaleFactor();
                float prev = scale;
                scale = Math.max(minScale, Math.min(maxScale, scale * factor));
                float ratio = (prev > 0f) ? (scale / prev) : 1f;
                offsetX = d.getFocusX() - (d.getFocusX() - offsetX) * ratio;
                offsetY = d.getFocusY() - (d.getFocusY() - offsetY) * ratio;
                clampOffsets();
                invalidate();
                return true;
            }
        });
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setBitmap(Bitmap bmp) {
        this.bitmap = bmp;
        recomputeCropAndFit();
    }

    public void setAspectRatio(int w, int h) {
        this.targetW = Math.max(16, w);
        this.targetH = Math.max(16, h);
        recomputeCropAndFit();
    }

    public int getTargetWidth() { return targetW; }
    public int getTargetHeight() { return targetH; }

    public void zoomBy(float factor) {
        if (bitmap == null || cropRect.isEmpty()) return;
        float prev = scale;
        scale = Math.max(minScale, Math.min(maxScale, scale * factor));
        float ratio = (prev > 0f) ? (scale / prev) : 1f;
        float cx = cropRect.centerX();
        float cy = cropRect.centerY();
        offsetX = cx - (cx - offsetX) * ratio;
        offsetY = cy - (cy - offsetY) * ratio;
        clampOffsets();
        invalidate();
    }

    public void resetFit() {
        recomputeCropAndFit();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeCropAndFit();
    }

    private void recomputeCropAndFit() {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        float pad = dp(16);
        float availW = Math.max(20f, vw - pad * 2f);
        float availH = Math.max(20f, vh - pad * 2f);
        float ratio = (float) targetW / (float) targetH;

        float cw = availW;
        float ch = cw / ratio;
        if (ch > availH) {
            ch = availH;
            cw = ch * ratio;
        }
        float left = (vw - cw) * 0.5f;
        float top = (vh - ch) * 0.5f;
        cropRect.set(left, top, left + cw, top + ch);

        if (bitmap != null && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
            float sx = cw / bitmap.getWidth();
            float sy = ch / bitmap.getHeight();
            minScale = Math.max(sx, sy);
            maxScale = minScale * 5f;
            scale = minScale;
            offsetX = cropRect.centerX() - bitmap.getWidth() * scale * 0.5f;
            offsetY = cropRect.centerY() - bitmap.getHeight() * scale * 0.5f;
            clampOffsets();
        }
        invalidate();
    }

    private void clampOffsets() {
        if (bitmap == null || cropRect.isEmpty()) return;
        float drawW = bitmap.getWidth() * scale;
        float drawH = bitmap.getHeight() * scale;
        float minX = cropRect.right - drawW;
        float maxX = cropRect.left;
        float minY = cropRect.bottom - drawH;
        float maxY = cropRect.top;
        offsetX = Math.max(minX, Math.min(maxX, offsetX));
        offsetY = Math.max(minY, Math.min(maxY, offsetY));
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (bitmap == null) return false;
        scaleDetector.onTouchEvent(ev);
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);

        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            lastX = ev.getX();
            lastY = ev.getY();
            dragging = true;
        } else if (action == MotionEvent.ACTION_MOVE && dragging && !scaleDetector.isInProgress()) {
            float dx = ev.getX() - lastX;
            float dy = ev.getY() - lastY;
            offsetX += dx;
            offsetY += dy;
            clampOffsets();
            lastX = ev.getX();
            lastY = ev.getY();
            invalidate();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false;
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        c.drawColor(0xFF06080C);
        if (bitmap != null && !bitmap.isRecycled()) {
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            m.postTranslate(offsetX, offsetY);
            c.drawBitmap(bitmap, m, imgPaint);
        }

        if (cropRect.isEmpty()) return;

        // Darken outside the locked crop box
        c.drawRect(0, 0, getWidth(), cropRect.top, scrimPaint);
        c.drawRect(0, cropRect.bottom, getWidth(), getHeight(), scrimPaint);
        c.drawRect(0, cropRect.top, cropRect.left, cropRect.bottom, scrimPaint);
        c.drawRect(cropRect.right, cropRect.top, getWidth(), cropRect.bottom, scrimPaint);

        // Rule-of-thirds guides
        float thirdW = cropRect.width() / 3f;
        float thirdH = cropRect.height() / 3f;
        c.drawLine(cropRect.left + thirdW, cropRect.top, cropRect.left + thirdW, cropRect.bottom, gridPaint);
        c.drawLine(cropRect.left + thirdW * 2f, cropRect.top, cropRect.left + thirdW * 2f, cropRect.bottom, gridPaint);
        c.drawLine(cropRect.left, cropRect.top + thirdH, cropRect.right, cropRect.top + thirdH, gridPaint);
        c.drawLine(cropRect.left, cropRect.top + thirdH * 2f, cropRect.right, cropRect.top + thirdH * 2f, gridPaint);

        // Crop frame border
        c.drawRect(cropRect, borderPaint);

        // Crisp corner brackets
        float len = Math.min(dp(14), Math.min(cropRect.width(), cropRect.height()) * 0.25f);
        float l = cropRect.left, t = cropRect.top, r = cropRect.right, b = cropRect.bottom;
        c.drawLine(l, t, l + len, t, cornerPaint);
        c.drawLine(l, t, l, t + len, cornerPaint);
        c.drawLine(r - len, t, r, t, cornerPaint);
        c.drawLine(r, t, r, t + len, cornerPaint);
        c.drawLine(l, b, l + len, b, cornerPaint);
        c.drawLine(l, b - len, l, b, cornerPaint);
        c.drawLine(r - len, b, r, b, cornerPaint);
        c.drawLine(r, b - len, r, b, cornerPaint);
    }

    public byte[] exportCroppedJpeg() {
        if (bitmap == null || bitmap.isRecycled() || cropRect.isEmpty()) return null;
        Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFF000000);
        float k = (float) targetW / cropRect.width();
        Matrix m = new Matrix();
        m.postScale(scale, scale);
        m.postTranslate(offsetX - cropRect.left, offsetY - cropRect.top);
        m.postScale(k, k);
        c.drawBitmap(bitmap, m, imgPaint);

        int[] qualities = new int[]{85, 76, 68, 58, 45, 35};
        byte[] best = null;
        for (int q : qualities) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
            out.compress(Bitmap.CompressFormat.JPEG, q, baos);
            best = baos.toByteArray();
            if (best.length <= 60 * 1024) break;
        }
        out.recycle();
        return best;
    }

    public static Bitmap decodeSampledFromUri(Context ctx, Uri uri, int maxDim) throws Exception {
        if (maxDim <= 0) maxDim = 1024;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            BitmapFactory.decodeStream(is, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            return BitmapFactory.decodeStream(is, null, opts);
        }
    }
}
