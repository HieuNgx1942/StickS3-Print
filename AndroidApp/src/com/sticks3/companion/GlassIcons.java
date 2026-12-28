package com.sticks3.companion;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

/**
 * Crisp geometric vector-style Canvas icons (16-18dp, round stroke caps/joins).
 * Replaces every emoji across the Android Companion UI.
 */
public class GlassIcons {
    public enum Kind {
        AI, DOC, MIC, SETTINGS, CONNECT, WRENCH,
        SEND, SAVE, FILE, REFRESH, TRASH, OPEN,
        PLAY, TEXT, SEARCH, KEY, UPLOAD, DOWNLOAD, CHIP, IMAGE, SHIELD
    }

    public static Drawable get(Context ctx, Kind kind, int tintColor, int sizeDp) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int px = Math.max(24, Math.round(sizeDp * density));
        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        float s = px / 24f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(tintColor);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.75f * s);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);

        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
        f.setColor(tintColor);
        f.setStyle(Paint.Style.FILL);

        switch (kind) {
            case AI: {
                Path star = new Path();
                star.moveTo(12 * s, 3 * s);
                star.quadTo(12.8f * s, 11.2f * s, 21 * s, 12 * s);
                star.quadTo(12.8f * s, 12.8f * s, 12 * s, 21 * s);
                star.quadTo(11.2f * s, 12.8f * s, 3 * s, 12 * s);
                star.quadTo(11.2f * s, 11.2f * s, 12 * s, 3 * s);
                star.close();
                c.drawPath(star, p);
                break;
            }
            case DOC: {
                Path d = new Path();
                d.moveTo(6 * s, 3 * s);
                d.lineTo(14 * s, 3 * s);
                d.lineTo(18 * s, 7 * s);
                d.lineTo(18 * s, 21 * s);
                d.lineTo(6 * s, 21 * s);
                d.close();
                c.drawPath(d, p);
                c.drawLine(9 * s, 12 * s, 15 * s, 12 * s, p);
                c.drawLine(9 * s, 16 * s, 15 * s, 16 * s, p);
                break;
            }
            case MIC: {
                c.drawRoundRect(new RectF(9 * s, 3 * s, 15 * s, 13 * s), 3 * s, 3 * s, p);
                c.drawArc(new RectF(5.5f * s, 7 * s, 18.5f * s, 16.5f * s), 0, 180, false, p);
                c.drawLine(12 * s, 16.5f * s, 12 * s, 21 * s, p);
                c.drawLine(8.5f * s, 21 * s, 15.5f * s, 21 * s, p);
                break;
            }
            case SETTINGS: {
                c.drawCircle(12 * s, 12 * s, 3.2f * s, p);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4.0;
                    float x1 = 12 * s + (float) Math.cos(a) * 6.2f * s;
                    float y1 = 12 * s + (float) Math.sin(a) * 6.2f * s;
                    float x2 = 12 * s + (float) Math.cos(a) * 9.0f * s;
                    float y2 = 12 * s + (float) Math.sin(a) * 9.0f * s;
                    c.drawLine(x1, y1, x2, y2, p);
                }
                break;
            }
            case CONNECT: {
                Path bt = new Path();
                bt.moveTo(8 * s, 8 * s);
                bt.lineTo(16 * s, 16 * s);
                bt.lineTo(12 * s, 20 * s);
                bt.lineTo(12 * s, 4 * s);
                bt.lineTo(16 * s, 8 * s);
                bt.lineTo(8 * s, 16 * s);
                c.drawPath(bt, p);
                break;
            }
            case WRENCH: {
                c.drawCircle(16 * s, 8 * s, 4 * s, p);
                c.drawLine(13 * s, 11 * s, 5.5f * s, 18.5f * s, p);
                c.drawCircle(16 * s, 8 * s, 1.1f * s, f);
                break;
            }
            case SEND: {
                Path sp = new Path();
                sp.moveTo(4 * s, 12 * s);
                sp.lineTo(20 * s, 5 * s);
                sp.lineTo(15 * s, 20 * s);
                sp.lineTo(11 * s, 13 * s);
                sp.close();
                c.drawPath(sp, p);
                c.drawLine(20 * s, 5 * s, 11 * s, 13 * s, p);
                break;
            }
            case SAVE: {
                c.drawRoundRect(new RectF(4 * s, 4 * s, 20 * s, 20 * s), 2.5f * s, 2.5f * s, p);
                c.drawRect(new RectF(8 * s, 4 * s, 16 * s, 10 * s), p);
                c.drawRect(new RectF(7.5f * s, 14 * s, 16.5f * s, 20 * s), p);
                break;
            }
            case FILE: {
                Path fp = new Path();
                fp.moveTo(3 * s, 7 * s);
                fp.lineTo(9.5f * s, 7 * s);
                fp.lineTo(11.5f * s, 9.5f * s);
                fp.lineTo(21 * s, 9.5f * s);
                fp.lineTo(21 * s, 19 * s);
                fp.lineTo(3 * s, 19 * s);
                fp.close();
                c.drawPath(fp, p);
                break;
            }
            case REFRESH: {
                c.drawArc(new RectF(4.5f * s, 4.5f * s, 19.5f * s, 19.5f * s), -40, 290, false, p);
                Path ar = new Path();
                ar.moveTo(16.5f * s, 4 * s);
                ar.lineTo(19.5f * s, 8.2f * s);
                ar.lineTo(14.8f * s, 8.8f * s);
                c.drawPath(ar, p);
                break;
            }
            case TRASH: {
                c.drawLine(4 * s, 7 * s, 20 * s, 7 * s, p);
                c.drawLine(9 * s, 4 * s, 15 * s, 4 * s, p);
                c.drawRoundRect(new RectF(6.5f * s, 7 * s, 17.5f * s, 20 * s), 2 * s, 2 * s, p);
                c.drawLine(10 * s, 11 * s, 10 * s, 16.5f * s, p);
                c.drawLine(14 * s, 11 * s, 14 * s, 16.5f * s, p);
                break;
            }
            case OPEN: {
                c.drawArc(new RectF(3 * s, 7 * s, 21 * s, 21 * s), 200, 140, false, p);
                c.drawArc(new RectF(3 * s, 3 * s, 21 * s, 17 * s), 20, 140, false, p);
                c.drawCircle(12 * s, 12 * s, 2.5f * s, p);
                break;
            }
            case PLAY: {
                Path pl = new Path();
                pl.moveTo(7 * s, 5 * s);
                pl.lineTo(19 * s, 12 * s);
                pl.lineTo(7 * s, 19 * s);
                pl.close();
                c.drawPath(pl, p);
                break;
            }
            case TEXT: {
                c.drawLine(5 * s, 6 * s, 19 * s, 6 * s, p);
                c.drawLine(12 * s, 6 * s, 12 * s, 19 * s, p);
                c.drawLine(9 * s, 19 * s, 15 * s, 19 * s, p);
                break;
            }
            case SEARCH: {
                c.drawCircle(10.5f * s, 10.5f * s, 6 * s, p);
                c.drawLine(15 * s, 15 * s, 20 * s, 20 * s, p);
                break;
            }
            case KEY: {
                c.drawCircle(8.5f * s, 12 * s, 4 * s, p);
                c.drawLine(12.5f * s, 12 * s, 20 * s, 12 * s, p);
                c.drawLine(17 * s, 12 * s, 17 * s, 15.5f * s, p);
                c.drawLine(20 * s, 12 * s, 20 * s, 15 * s, p);
                break;
            }
            case UPLOAD: {
                c.drawLine(12 * s, 16 * s, 12 * s, 5 * s, p);
                c.drawLine(7.5f * s, 9.5f * s, 12 * s, 5 * s, p);
                c.drawLine(16.5f * s, 9.5f * s, 12 * s, 5 * s, p);
                c.drawLine(5 * s, 19 * s, 19 * s, 19 * s, p);
                break;
            }
            case DOWNLOAD: {
                c.drawLine(12 * s, 5 * s, 12 * s, 16 * s, p);
                c.drawLine(7.5f * s, 11.5f * s, 12 * s, 16 * s, p);
                c.drawLine(16.5f * s, 11.5f * s, 12 * s, 16 * s, p);
                c.drawLine(5 * s, 19 * s, 19 * s, 19 * s, p);
                break;
            }
            case CHIP: {
                c.drawRoundRect(new RectF(7 * s, 7 * s, 17 * s, 17 * s), 2 * s, 2 * s, p);
                c.drawLine(10 * s, 3.5f * s, 10 * s, 7 * s, p);
                c.drawLine(14 * s, 3.5f * s, 14 * s, 7 * s, p);
                c.drawLine(10 * s, 17 * s, 10 * s, 20.5f * s, p);
                c.drawLine(14 * s, 17 * s, 14 * s, 20.5f * s, p);
                c.drawLine(3.5f * s, 10 * s, 7 * s, 10 * s, p);
                c.drawLine(3.5f * s, 14 * s, 7 * s, 14 * s, p);
                c.drawLine(17 * s, 10 * s, 20.5f * s, 10 * s, p);
                c.drawLine(17 * s, 14 * s, 20.5f * s, 14 * s, p);
                break;
            }
            case IMAGE: {
                c.drawRoundRect(new RectF(3.5f * s, 5 * s, 20.5f * s, 19 * s), 2.5f * s, 2.5f * s, p);
                c.drawCircle(8.5f * s, 9.5f * s, 1.6f * s, f);
                Path mt = new Path();
                mt.moveTo(4.5f * s, 17.5f * s);
                mt.lineTo(10 * s, 12.2f * s);
                mt.lineTo(13.5f * s, 15.6f * s);
                mt.lineTo(16.2f * s, 12.8f * s);
                mt.lineTo(19.5f * s, 17.5f * s);
                c.drawPath(mt, p);
                break;
            }
            case SHIELD: {
                Path sh = new Path();
                sh.moveTo(12 * s, 3 * s);
                sh.lineTo(19 * s, 6 * s);
                sh.lineTo(19 * s, 11.5f * s);
                sh.cubicTo(19 * s, 16.2f * s, 15.8f * s, 19.6f * s, 12 * s, 21 * s);
                sh.cubicTo(8.2f * s, 19.6f * s, 5 * s, 16.2f * s, 5 * s, 11.5f * s);
                sh.lineTo(5 * s, 6 * s);
                sh.close();
                c.drawPath(sh, p);
                c.drawLine(9.2f * s, 12 * s, 11.2f * s, 14.2f * s, p);
                c.drawLine(11.2f * s, 14.2f * s, 15.2f * s, 9.8f * s, p);
                break;
            }
        }

        BitmapDrawable bd = new BitmapDrawable(ctx.getResources(), bmp);
        bd.setBounds(0, 0, px, px);
        return bd;
    }
}
