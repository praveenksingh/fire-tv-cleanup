package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * Liquid Glass, drawn cheaply enough for a TV stick.
 *
 * Earlier versions were frosted glass: a heavy blur under a grey fill. This is clear glass:
 *   - the wallpaper shows through only lightly softened, with its colours boosted;
 *   - each piece acts as a lens: the picture inside it is slightly magnified, and magnified more in a band
 *     along its edge, so shapes visibly bend as they pass under the rim;
 *   - the rim is a hairline that is bright only where light would catch it (upper left, lower right);
 *   - there is a little light pooled under the top edge and a little shade at the bottom, for thickness;
 *   - the tint adapts: almost none over a dark photo, more over a bright one, so white text stays readable.
 *
 * Nothing here blurs at draw time. The wallpaper is copied once per change at 480x270; stretching that back up
 * is the softening. Each piece then draws the part of that copy that lies behind it, on every frame it moves.
 */
final class Frost {

    /** The wallpaper, lightly blurred: what clear glass shows. */
    private static Bitmap backdrop;
    /** The wallpaper, heavily blurred: what a reading surface (the Today page) sits on. */
    private static Bitmap deep;
    /** How bright the picture behind the glass is, 0..1; drives the adaptive tint. */
    private static float brightness = 0.3f;

    private Frost() {
    }

    /**
     * Call when the wallpaper (or whatever fills the screen) changes. Any size; it is resampled here and given
     * a proper blur: three passes of a box blur, which is a close and cheap stand-in for a Gaussian and has none
     * of the blockiness of simply stretching a small copy.
     */
    /** Lite mode: no blurred picture behind anything. Glass is drawn as plain dark panes, which costs almost nothing. */
    static boolean flat;

    static void setBackdrop(Bitmap screen) {
        if (screen == null || flat || screen.isRecycled()) {
            backdrop = null;
            deep = null;
            if (flat) {
                brightness = 0.08f;
                sheetBright = 0.08f;
                sheetBusy = 0f;
            }
            return;
        }
        if (isUniformSmall(screen)) {
            int c = screen.getPixel(0, 0), r = c >> 16 & 0xff, g = c >> 8 & 0xff, bl = c & 0xff;
            double l = (0.2126 * r + 0.7152 * g + 0.0722 * bl) / 255.0;
            double colour = (Math.max(r, Math.max(g, bl)) - Math.min(r, Math.min(g, bl))) / 255.0
                    * Math.max(r, Math.max(g, bl)) / 255.0;
            backdrop = screen;
            deep = screen;
            brightness = (float) l;
            sheetBright = (float) Math.max(l, Math.max(0.7 * l, 0.8 * colour));
            sheetBusy = 0f;
            return;
        }
        Bitmap scaledBack = Bitmap.createScaledBitmap(screen, 480, 270, true);
        backdrop = blur(scaledBack, 3, 3);
        if (scaledBack != screen && scaledBack != backdrop) scaledBack.recycle();
        Bitmap scaledDeep = Bitmap.createScaledBitmap(screen, 240, 135, true);
        deep = blur(scaledDeep, 7, 3);
        if (scaledDeep != screen && scaledDeep != deep) scaledDeep.recycle();
        Bitmap tiny = Bitmap.createScaledBitmap(screen, 8, 5, true);
        double sum = 0;
        for (int y = 0; y < 5; y++) {
            for (int x = 0; x < 8; x++) {
                int c = tiny.getPixel(x, y);
                sum += (0.2126 * (c >> 16 & 0xff) + 0.7152 * (c >> 8 & 0xff) + 0.0722 * (c & 0xff)) / 255.0;
            }
        }
        if (tiny != screen) tiny.recycle();
        brightness = (float) (sum / 40);
        // The right-hand part of the picture, where the sheet sits: how bright it is and how busy (how much its
        // brightness varies). A bright or busy picture gets a deeper blur and more shade under the sheet.
        Bitmap part = Bitmap.createScaledBitmap(screen, 40, 22, true);
        double s1 = 0, s2 = 0;
        int n = 0;
        for (int y = 0; y < 22; y++) {
            for (int x = 24; x < 40; x++) {
                int c = part.getPixel(x, y);
                double l = (0.2126 * (c >> 16 & 0xff) + 0.7152 * (c >> 8 & 0xff) + 0.0722 * (c & 0xff)) / 255.0;
                s1 += l;
                s2 += l * l;
                n++;
            }
        }
        double peak = 0, colour = 0;
        for (int y = 0; y < 22; y++) {
            for (int x = 24; x < 40; x++) {
                int c = part.getPixel(x, y), r = c >> 16 & 0xff, g = c >> 8 & 0xff, bl = c & 0xff;
                peak = Math.max(peak, (0.2126 * r + 0.7152 * g + 0.0722 * bl) / 255.0);
                // Strong colour (a saturated orange, say) fights white text as much as brightness does.
                colour = Math.max(colour, (Math.max(r, Math.max(g, bl)) - Math.min(r, Math.min(g, bl))) / 255.0
                        * Math.max(r, Math.max(g, bl)) / 255.0);
            }
        }
        if (part != screen) part.recycle();
        sheetBright = (float) Math.max(s1 / n, Math.max(0.7 * peak, 0.8 * colour));
        sheetBusy = (float) Math.min(1.0, Math.sqrt(Math.max(0, s2 / n - (s1 / n) * (s1 / n))) / 0.22);
    }

    private static boolean isUniformSmall(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        if (w > 16 || h > 9 || w <= 0 || h <= 0) return false;
        int first = b.getPixel(0, 0);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (b.getPixel(x, y) != first) return false;
            }
        }
        return true;
    }

    private static float sheetBright = 0.3f, sheetBusy = 0.3f;

    /** `passes` box blurs of the given radius, horizontally then vertically each time. Returns a new bitmap. */
    static Bitmap blur(Bitmap src, int radius, int passes) {
        int w = src.getWidth(), h = src.getHeight();
        int[] a = new int[w * h], b = new int[w * h];
        src.getPixels(a, 0, w, 0, 0, w, h);
        for (int p = 0; p < passes; p++) {
            boxPass(a, b, w, h, radius, true);
            boxPass(b, a, w, h, radius, false);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(a, 0, w, 0, 0, w, h);
        return out;
    }

    /** One running-sum box blur along rows (or columns), edges clamped. */
    private static void boxPass(int[] in, int[] out, int w, int h, int r, boolean rows) {
        int lines = rows ? h : w, len = rows ? w : h, win = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int i = Math.max(0, Math.min(len - 1, k));
                int c = in[rows ? line * w + i : i * w + line];
                sr += c >> 16 & 0xff;
                sg += c >> 8 & 0xff;
                sb += c & 0xff;
            }
            for (int i = 0; i < len; i++) {
                out[rows ? line * w + i : i * w + line] = 0xFF000000 | (sr / win) << 16 | (sg / win) << 8 | (sb / win);
                int add = Math.min(len - 1, i + r + 1), sub = Math.max(0, i - r);
                int ca = in[rows ? line * w + add : add * w + line], cs = in[rows ? line * w + sub : sub * w + line];
                sr += (ca >> 16 & 0xff) - (cs >> 16 & 0xff);
                sg += (ca >> 8 & 0xff) - (cs >> 8 & 0xff);
                sb += (ca & 0xff) - (cs & 0xff);
            }
        }
    }

    /**
     * A full-screen surface for reading (the Today page): the wallpaper heavily blurred and darkened, so lines of
     * text sit on something calm. No rim.
     */
    static Drawable page(View host) {
        return new Glass(host, 0f, Glass.PAGE);
    }

    /** A free-floating piece of glass behind `host` (a menu, a label, a hint bar). radius < 0 means a capsule. */
    static Drawable panel(View host, float radiusPx) {
        return new Glass(host, radiusPx, Glass.PANEL);
    }

    /** A pane attached to the right edge of the screen: its two left corners rounded, thick along that edge. */
    static Drawable sheet(View host, float leftRadiusPx) {
        Glass g = new Glass(host, leftRadiusPx, Glass.SHEET);
        g.onSheet = true;
        return g;
    }

    /**
     * A piece of glass resting on glass (a module, a round button, an option row). Focus is shown the way the
     * dock tray shows it: the glass stays clear, a pool of `glow`-coloured light gathers inside it, and its whole
     * rim lights up. It is never filled white. radius < 0 means a capsule.
     */
    static Drawable glass(View host, float radiusPx, boolean focused, int glow) {
        return glass(host, radiusPx, focused, glow, false);
    }

    /**
     * The same, for a control that can be switched on: while on (and not focused) a fainter pool of its colour
     * rests in the glass, so its state reads at a glance without a badge.
     */
    static Drawable glass(View host, float radiusPx, boolean focused, int glow, boolean on) {
        // Selected: white with dark words, the same everywhere (Apple TV's convention, the owner's choice).
        if (focused) return Ui.select(host, radiusPx < 0 ? 2000f : radiusPx);
        Glass g = new Glass(host, radiusPx, Glass.TILE);
        g.glow = glow;
        g.on = on;
        g.onSheet = true;
        return g;
    }

    /** While the wallpaper picker is open the sheet drops its tint, so the photo being previewed shows through. */
    static void setSheetClear(boolean clear) {
        sheetClear = clear;
    }

    private static boolean sheetClear;
    /** How much of the usual shade the sheet keeps while the wallpaper picker is showing a photo through it. */
    private static final float CLEAR = 0.7f;

    /** Redraws `v` and everything in it: glass shows what is behind it, so it must repaint whenever it moves. */
    static void refresh(View v) {
        v.invalidate();
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) refresh(g.getChildAt(i));
        }
    }

    /** As refresh, but only the pieces that are glass: plain text and plain cards are left alone. For scrolling. */
    static void refreshGlass(View v) {
        if (v.getBackground() instanceof Glass) v.invalidate();
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) refreshGlass(g.getChildAt(i));
        }
    }

    private static final class Glass extends Drawable {
        static final int PANEL = 0, SHEET = 1, TILE = 2, PAGE = 4;
        private static final float[] POOL_STOPS = {0f, 0.5f, 1f};
        private static final float[] BODY_STOPS = {0f, 0.5f, 1f};
        private static final int[] TILE_BODY_COLORS = {0x3DFFFFFF, 0x14FFFFFF, 0x1F000000};
        private static final int[] PANEL_BODY_COLORS = {0x24FFFFFF, 0x0AFFFFFF, 0x1F000000};
        private static final int[] SHEET_RIM_COLORS = {0xA6FFFFFF, 0x38FFFFFF, 0x38FFFFFF, 0x80FFFFFF};
        private static final float[] SHEET_RIM_STOPS = {0f, 0.25f, 0.8f, 1f};
        private static final int[] SWEEP_COLORS = {0x1AFFFFFF, 0x47FFFFFF, 0x1AFFFFFF, 0x1AFFFFFF, 0x8CFFFFFF, 0x1AFFFFFF, 0x1AFFFFFF};
        private static final float[] SWEEP_STOPS = {0f, 0.125f, 0.27f, 0.48f, 0.625f, 0.78f, 1f};

        private final View host;
        private final float radius, d;
        private final int kind;
        int glow = 0xFFFFFFFF;
        boolean on;
        /** True for the sheet itself and for glass resting on it. */
        boolean onSheet;
        private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] at = new int[2];
        private final float[] sheetRadii = new float[8];
        private final RectF boundsF = new RectF(), innerF = new RectF(), edgeF = new RectF(), arcF = new RectF();
        private final Path shape = new Path(), band = new Path();
        // Gradients depend only on the piece's size, so they are made once per size, not once per frame.
        private Shader sPool, sBody, sEdge, sRim;
        private Path rimLine;

        @Override
        protected void onBoundsChange(Rect bounds) {
            sPool = sBody = sEdge = sRim = null;
            rimLine = null;
        }

        /** Coloured light pooled low inside a piece. On a wide piece it is a low ellipse, not a full-width fill. */
        private Shader pool(RectF r, float lift, float reach, int a0, int a1) {
            int g = glow & 0x00FFFFFF;
            float w = r.width(), h = r.height(), cy = r.bottom - h * lift;
            boolean wide = w > 2.2f * h;
            float rad = wide ? h * 1.05f : Math.max(w, h) * reach;
            if (wide) a0 = a0 * 3 / 4;
            android.graphics.RadialGradient rg = new android.graphics.RadialGradient(r.centerX(), cy, rad,
                    new int[]{a0 << 24 | g, a1 << 24 | g, g}, POOL_STOPS, Shader.TileMode.CLAMP);
            if (wide) {
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(w * 0.56f / rad, 1f, r.centerX(), cy);
                rg.setLocalMatrix(m);
            }
            return rg;
        }

        Glass(View host, float radius, int kind) {
            this.host = host;
            this.radius = radius;
            this.kind = kind;
            this.d = host.getResources().getDisplayMetrics().density;
            ColorMatrix vivid = new ColorMatrix();
            vivid.setSaturation(1.45f);                       // glass intensifies what is behind it
            image.setColorFilter(new ColorMatrixColorFilter(vivid));
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.0f * d);
        }

        private float corner(RectF r) {
            return radius < 0 ? r.height() / 2f : radius;
        }

        private void outline(Path p, RectF r, float rad) {
            p.reset();
            if (kind == SHEET) {
                sheetRadii[0] = sheetRadii[1] = sheetRadii[6] = sheetRadii[7] = rad;
                p.addRoundRect(r, sheetRadii, Path.Direction.CW);
            } else {
                p.addRoundRect(r, rad, rad, Path.Direction.CW);
            }
        }

        /** Draws the wallpaper that lies behind this piece, magnified by `zoom` about the piece's centre. */
        private void lens(Canvas c, Rect b, float zoom) {
            // A reading page always sits on the deep blur; the sheet (and what rests on it) switches to it when the
            // picture behind is busy, unless the wallpaper picker has asked for a clear view.
            boolean calm = kind == PAGE || (kind != PANEL && !sheetClear && onSheet);
            Bitmap bg = calm && deep != null ? deep : backdrop;
            if (bg == null || bg.isRecycled()) {
                c.drawColor(0xFF202024);
                return;
            }
            host.getLocationOnScreen(at);
            // A full-screen page always shows the whole picture, wherever it is in its slide. That lets the
            // page be drawn once and moved as a single layer.
            if (kind == PAGE) at[0] = at[1] = 0;
            float sw = host.getResources().getDisplayMetrics().widthPixels;
            float sh = host.getResources().getDisplayMetrics().heightPixels;
            c.save();
            c.scale(zoom, zoom, b.exactCenterX(), b.exactCenterY());
            c.translate(b.left - at[0], b.top - at[1]);
            c.scale(sw / bg.getWidth(), sh / bg.getHeight());
            c.drawBitmap(bg, 0, 0, image);
            c.restore();
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            boundsF.set(b);
            RectF r = boundsF;
            float rad = corner(r);
            outline(shape, r, rad);

            if (kind == PAGE) {
                lens(c, b, 1.0f);
                paint.setShader(null);
                paint.setColor((int) (0x80 + Math.min(1f, brightness * 1.5f) * 0x40) << 24 | 0x0A0A0E);
                c.drawRect(r, paint);
                return;
            }
            c.save();
            c.clipPath(shape);
            // The body: the picture behind, slightly magnified.
            lens(c, b, kind == SHEET ? 1.03f : 1.10f);
            // The edge band: the same picture magnified more, so shapes bend as they pass under the rim.
            float bandW = (kind == SHEET ? 11f : 7f) * d;
            innerF.set(r);
            if (kind == SHEET) innerF.left += bandW;
            else innerF.inset(bandW, bandW);
            band.reset();
            band.addRoundRect(innerF, Math.max(0, rad - bandW), Math.max(0, rad - bandW), Path.Direction.CW);
            band.op(shape, band, Path.Op.DIFFERENCE);
            c.save();
            c.clipPath(band);
            lens(c, b, kind == SHEET ? 1.16f : 1.34f);
            c.restore();
            // Adaptive tint: nearly clear over a dark picture, deeper over a bright one.
            int dim = kind == TILE ? 0 : (int) (0x1A + Math.min(1f, brightness * 1.6f) * 0x52);
            if (kind == SHEET) {
                // Shade grows with how bright and how busy the picture under the sheet is, up to about 70%.
                dim = (int) Math.min(0xC4, 0x30 + sheetBright * 0x84 + sheetBusy * 0x40);
                // The wallpaper picker asks for a clearer view of the photo, not an unreadable one.
                if (sheetClear) dim = (int) (dim * CLEAR);
            } else if (kind == TILE && onSheet) {
                // Glass resting on the sheet magnifies the picture; shade it too so labels stay readable.
                dim = (int) (Math.min(0x90, 0x18 + sheetBright * 0x70) * (sheetClear ? CLEAR : 1f));
            }
            if (dim > 0) {
                paint.setShader(null);
                paint.setColor(dim << 24 | 0x0B0B10);
                c.drawRect(r, paint);
            }
            // The glass itself: a faint milky body, light pooled under the top edge, shade at the bottom.
            if (sBody == null) sBody = new LinearGradient(0, r.top, 0, r.bottom,
                    kind == TILE ? TILE_BODY_COLORS : PANEL_BODY_COLORS,
                    BODY_STOPS, Shader.TileMode.CLAMP);
            paint.setShader(sBody);
            c.drawRect(r, paint);
            if (kind == TILE && on) {
                if (sPool == null) sPool = pool(r, 0.15f, 0.8f, 0x66, 0x1F);
                paint.setShader(sPool);
                c.drawRect(r, paint);
            }
            if (kind == SHEET) {
                // Thickness along the free edge: a soft glow fading inward.
                if (sEdge == null) sEdge = new LinearGradient(r.left, 0, r.left + 22 * d, 0, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                paint.setShader(sEdge);
                c.drawRect(r.left, r.top, r.left + 22 * d, r.bottom, paint);
            }
            c.restore();

            // The rim: a hairline, bright at the upper left and lower right where light would catch it.
            float half = rim.getStrokeWidth() / 2f;
            if (kind == SHEET) {
                if (rimLine == null) {
                    Path line = rimLine = new Path();
                    line.moveTo(b.left + rad, b.top + half);
                    arcF.set(b.left + half, b.top + half, b.left + 2 * rad, b.top + 2 * rad);
                    line.arcTo(arcF, 270, -90);
                    line.lineTo(b.left + half, b.bottom - rad);
                    arcF.set(b.left + half, b.bottom - 2 * rad, b.left + 2 * rad, b.bottom - half);
                    line.arcTo(arcF, 180, -90);
                    sRim = new LinearGradient(0, b.top, 0, b.bottom,
                            SHEET_RIM_COLORS, SHEET_RIM_STOPS,
                            Shader.TileMode.CLAMP);
                }
                rim.setShader(sRim);
                c.drawPath(rimLine, rim);
                return;
            }
            edgeF.set(r);
            edgeF.inset(half, half);
            float er = Math.max(0, rad - half);
            // Sweep angles run clockwise from 3 o'clock: 0.125 is lower right, 0.625 is upper left.
            if (sRim == null) sRim = new SweepGradient(edgeF.centerX(), edgeF.centerY(), SWEEP_COLORS, SWEEP_STOPS);
            rim.setShader(sRim);
            c.drawRoundRect(edgeF, er, er, rim);
        }

        @Override
        public void getOutline(Outline outline) {
            Rect b = getBounds();
            float rad = radius < 0 ? b.height() / 2f : radius;
            outline.setRoundRect(b, rad);
            outline.setAlpha(0f);          // no cast shadow: a shadow would show through clear glass as a smudge
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
