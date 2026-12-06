package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * Small line icons drawn in code, in one weight, so the Control Center and the edit popover read as one set.
 * Two families: controls (timer, moon, quiet, picture, edit, play, home) and Fire TV remote buttons (the round
 * OK button, the three-line Menu button, Play/Pause, and the direction ring).
 */
final class Glyph extends Drawable {

    static final int PLAY = 5, HOME = 6, EYE = 7,
            KEY_OK = 10, KEY_MENU = 11, KEY_PLAY_PAUSE = 12, KEY_DPAD = 13, KEY_FORWARD = 14,
            HEART = 15, HEART_FULL = 16, PLUS = 17, CHECK = 18, DOTS = 19, TRAILER = 20, INFO = 21, CHEVRON = 22,
            TV = 23, FILM = 24, STACK = 25, SEARCH = 26, GEAR = 27, DONE = 28, CROSS = 29, STAR = 30, STAR_FULL = 31;

    private final int kind;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);

    Glyph(int kind, int color) {
        this.kind = kind;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(color);
        fill.setColor(color);
    }

    @Override
    public void draw(Canvas c) {
        float s = Math.min(getBounds().width(), getBounds().height());
        float ox = getBounds().left + (getBounds().width() - s) / 2f, oy = getBounds().top + (getBounds().height() - s) / 2f;
        line.setStrokeWidth(s * 0.085f);
        c.save();
        c.translate(ox, oy);
        float m = s * 0.5f;
        switch (kind) {
            case PLAY: {
                Path p = new Path();
                p.moveTo(s * 0.36f, s * 0.26f);
                p.lineTo(s * 0.74f, m);
                p.lineTo(s * 0.36f, s * 0.74f);
                p.close();
                c.drawPath(p, fill);
                break;
            }
            case HOME: {
                Path p = new Path();
                p.moveTo(s * 0.18f, s * 0.50f);
                p.lineTo(m, s * 0.20f);
                p.lineTo(s * 0.82f, s * 0.50f);
                c.drawPath(p, line);
                c.drawRoundRect(new RectF(s * 0.28f, s * 0.48f, s * 0.72f, s * 0.80f), s * 0.04f, s * 0.04f, line);
                break;
            }
            case EYE: {
                Path p = new Path();
                p.moveTo(s * 0.14f, m);
                p.quadTo(m, s * 0.18f, s * 0.86f, m);
                p.quadTo(m, s * 0.82f, s * 0.14f, m);
                c.drawPath(p, line);
                c.drawCircle(m, m, s * 0.10f, fill);
                break;
            }
            case HEART:
            case HEART_FULL: {
                Path p = new Path();
                p.moveTo(m, s * 0.80f);
                p.cubicTo(s * 0.16f, s * 0.54f, s * 0.14f, s * 0.22f, s * 0.35f, s * 0.21f);
                p.cubicTo(s * 0.45f, s * 0.21f, m, s * 0.28f, m, s * 0.35f);
                p.cubicTo(m, s * 0.28f, s * 0.55f, s * 0.21f, s * 0.65f, s * 0.21f);
                p.cubicTo(s * 0.86f, s * 0.22f, s * 0.84f, s * 0.54f, m, s * 0.80f);
                p.close();
                c.drawPath(p, kind == HEART_FULL ? fill : line);
                break;
            }
            case PLUS:
                c.drawLine(m, s * 0.24f, m, s * 0.76f, line);
                c.drawLine(s * 0.24f, m, s * 0.76f, m, line);
                break;
            case CHECK: {
                Path p = new Path();
                p.moveTo(s * 0.22f, s * 0.52f);
                p.lineTo(s * 0.42f, s * 0.72f);
                p.lineTo(s * 0.80f, s * 0.30f);
                c.drawPath(p, line);
                break;
            }
            case DONE: {
                c.drawCircle(m, m, s * 0.38f, line);
                Path p = new Path();
                p.moveTo(s * 0.32f, s * 0.51f);
                p.lineTo(s * 0.45f, s * 0.64f);
                p.lineTo(s * 0.69f, s * 0.38f);
                c.drawPath(p, line);
                break;
            }
            case STAR:
            case STAR_FULL: {
                Path p = new Path();
                for (int i = 0; i < 10; i++) {
                    double ang = -Math.PI / 2 + i * Math.PI / 5;
                    float r = s * (i % 2 == 0 ? 0.36f : 0.15f);
                    float x = m + (float) Math.cos(ang) * r, y = s * 0.53f + (float) Math.sin(ang) * r;
                    if (i == 0) p.moveTo(x, y);
                    else p.lineTo(x, y);
                }
                p.close();
                c.drawPath(p, kind == STAR_FULL ? fill : line);
                break;
            }
            case CROSS:
                c.drawLine(s * 0.28f, s * 0.28f, s * 0.72f, s * 0.72f, line);
                c.drawLine(s * 0.72f, s * 0.28f, s * 0.28f, s * 0.72f, line);
                break;
            case DOTS:
                for (float x : new float[]{0.26f, 0.50f, 0.74f}) c.drawCircle(s * x, m, s * 0.075f, fill);
                break;
            case TRAILER: {
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.24f, s * 0.86f, s * 0.76f), s * 0.10f, s * 0.10f, line);
                Path p = new Path();
                p.moveTo(s * 0.43f, s * 0.38f);
                p.lineTo(s * 0.62f, m);
                p.lineTo(s * 0.43f, s * 0.62f);
                p.close();
                c.drawPath(p, fill);
                break;
            }
            case INFO:
                c.drawCircle(m, m, s * 0.38f, line);
                c.drawCircle(m, s * 0.32f, s * 0.055f, fill);
                c.drawLine(m, s * 0.45f, m, s * 0.70f, line);
                break;
            case CHEVRON: {
                Path p = new Path();
                p.moveTo(s * 0.40f, s * 0.24f);
                p.lineTo(s * 0.64f, m);
                p.lineTo(s * 0.40f, s * 0.76f);
                c.drawPath(p, line);
                break;
            }
            case TV:
                c.drawRoundRect(new RectF(s * 0.12f, s * 0.22f, s * 0.88f, s * 0.70f), s * 0.07f, s * 0.07f, line);
                c.drawLine(s * 0.36f, s * 0.82f, s * 0.64f, s * 0.82f, line);
                break;
            case FILM:
                c.drawRoundRect(new RectF(s * 0.20f, s * 0.16f, s * 0.80f, s * 0.84f), s * 0.07f, s * 0.07f, line);
                c.drawLine(s * 0.36f, s * 0.16f, s * 0.36f, s * 0.84f, line);
                c.drawLine(s * 0.64f, s * 0.16f, s * 0.64f, s * 0.84f, line);
                break;
            case STACK:
                c.drawRoundRect(new RectF(s * 0.16f, s * 0.36f, s * 0.84f, s * 0.82f), s * 0.07f, s * 0.07f, line);
                c.drawLine(s * 0.26f, s * 0.24f, s * 0.74f, s * 0.24f, line);
                break;
            case SEARCH:
                c.drawCircle(s * 0.44f, s * 0.44f, s * 0.24f, line);
                c.drawLine(s * 0.62f, s * 0.62f, s * 0.80f, s * 0.80f, line);
                break;
            case GEAR:
                c.drawCircle(m, m, s * 0.15f, line);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    c.drawLine(m + (float) Math.cos(a) * s * 0.27f, m + (float) Math.sin(a) * s * 0.27f,
                            m + (float) Math.cos(a) * s * 0.37f, m + (float) Math.sin(a) * s * 0.37f, line);
                }
                break;
            case KEY_OK:     // the round select button in the middle of the direction ring
                c.drawCircle(m, m, s * 0.36f, line);
                c.drawCircle(m, m, s * 0.15f, fill);
                break;
            case KEY_MENU:   // the three-line button
                c.drawCircle(m, m, s * 0.38f, line);
                for (float y : new float[]{0.38f, 0.50f, 0.62f}) c.drawLine(s * 0.34f, s * y, s * 0.66f, s * y, line);
                break;
            case KEY_PLAY_PAUSE: {
                c.drawCircle(m, m, s * 0.38f, line);
                Path p = new Path();
                p.moveTo(s * 0.32f, s * 0.36f);
                p.lineTo(s * 0.50f, m);
                p.lineTo(s * 0.32f, s * 0.64f);
                p.close();
                c.drawPath(p, fill);
                c.drawLine(s * 0.58f, s * 0.38f, s * 0.58f, s * 0.62f, line);
                c.drawLine(s * 0.68f, s * 0.38f, s * 0.68f, s * 0.62f, line);
                break;
            }
            case KEY_FORWARD: {   // the fast-forward button: two arrowheads
                c.drawCircle(m, m, s * 0.38f, line);
                for (float x : new float[]{0.30f, 0.50f}) {
                    Path p = new Path();
                    p.moveTo(s * x, s * 0.38f);
                    p.lineTo(s * (x + 0.18f), m);
                    p.lineTo(s * x, s * 0.62f);
                    p.close();
                    c.drawPath(p, fill);
                }
                break;
            }
            case KEY_DPAD: { // the direction ring: four small arrowheads around a dot
                c.drawCircle(m, m, s * 0.38f, line);
                float a = s * 0.09f, r = s * 0.24f;
                for (int i = 0; i < 4; i++) {
                    c.save();
                    c.rotate(i * 90, m, m);
                    Path p = new Path();
                    p.moveTo(m - a, m - r + a);
                    p.lineTo(m, m - r);
                    p.lineTo(m + a, m - r + a);
                    c.drawPath(p, line);
                    c.restore();
                }
                break;
            }
        }
        c.restore();
    }

    @Override public void setAlpha(int alpha) { }
    /** Lets the mark be recoloured from outside (dark on a white, selected button) and given back its own colour. */
    @Override public void setColorFilter(ColorFilter cf) {
        line.setColorFilter(cf);
        fill.setColorFilter(cf);
        invalidateSelf();
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
