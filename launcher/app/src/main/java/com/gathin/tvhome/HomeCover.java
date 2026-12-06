package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * The instant Home cover, for when the shell helper is not running (after every restart of the stick).
 *
 * Android holds this launcher's return for 5 seconds after a Home press, and Amazon's home screen shows
 * meanwhile. A window drawn over other apps is not held. So at the Home press this puts up a full-screen window
 * that mirrors the launcher's real screen: it is a picture of the launcher's own views, redrawn after every key,
 * and each key is passed to those views. Moving along the dock, opening the Control Center and choosing an app
 * all work during the wait; an app chosen then opens when Android's hold ends. When the real launcher arrives
 * the cover is taken away, and what is underneath is exactly what the cover showed.
 *
 * Needs "draw over other apps", granted once over adb (it survives restarts):
 *   appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow
 * The cover always removes itself after a few seconds, whatever happens.
 */
final class HomeCover {

    private static final String TAG = "HomeCover";
    /** Android's hold on background activity starts after Home, plus a little. */
    private static final int HOLD_MS = 5300;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static View cover;
    private static Bitmap picture;
    private static long drawUntil;
    private static final Runnable DOWN = HomeCover::down;

    private HomeCover() {
    }

    /** True if the cover may be used: the permission is granted and its switch is on. */
    static boolean allowed(Context c) {
        try {
            return Settings.canDrawOverlays(c) && Extras.on(Profiles.prefs(c), "x_cover");
        } catch (Throwable t) {
            return false;
        }
    }

    /** Puts the cover up now. Safe from any thread; does nothing if the launcher is already showing. */
    static void show(final Context app) {
        main.post(() -> {
            try {
                up(app.getApplicationContext());
            } catch (Throwable t) {
                Log.w(TAG, "cover failed: " + t);
                down();
            }
        });
    }

    /** Takes the cover away (the real launcher is on screen, or the hold has ended). */
    static void hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) down();
        else main.post(DOWN);
    }

    private static boolean unusable(MainActivity a) {
        return a == null || a.isFinishing() || a.isDestroyed();
    }

    @SuppressWarnings("deprecation")
    private static void up(Context app) {
        final MainActivity a = MainActivity.instance == null ? null : MainActivity.instance.get();
        if (cover != null || unusable(a) || MainActivity.resumed || !allowed(app)) return;
        View decor = a.getWindow().getDecorView();
        int w = decor.getWidth(), h = decor.getHeight();
        if (w <= 0 || h <= 0) return;
        picture = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        cover = new View(app) {
            @Override
            protected void onDraw(Canvas c) {
                if (picture != null && !picture.isRecycled()) c.drawBitmap(picture, 0, 0, null);
            }

            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                key(e);
                return true;
            }
        };
        cover.setFocusable(true);
        cover.setFocusableInTouchMode(true);
        int windowType = android.os.Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1, windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE);
        lp.windowAnimations = 0;
        draw();
        ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).addView(cover, lp);
        cover.requestFocus();
        keepDrawing(500);
        main.postDelayed(DOWN, HOLD_MS);
        Log.i(TAG, "cover up");
    }

    private static void down() {
        main.removeCallbacks(DOWN);
        main.removeCallbacks(frame);
        drawUntil = 0;
        if (cover == null) return;
        try {
            ((WindowManager) cover.getContext().getSystemService(Context.WINDOW_SERVICE)).removeViewImmediate(cover);
        } catch (Throwable ignored) {
        }
        cover = null;
        if (picture != null) picture.recycle();
        picture = null;
        Log.i(TAG, "cover down");
    }

    /** Passes a key to the launcher's own views, as its window would, then shows the result. */
    private static void key(KeyEvent e) {
        final MainActivity a = MainActivity.instance == null ? null : MainActivity.instance.get();
        if (unusable(a)) {
            down();
            return;
        }
        try {
            boolean handled = a.dispatchKeyEvent(e);
            if (!handled && e.getAction() == KeyEvent.ACTION_DOWN) {
                // What the window does for an arrow nobody handled: move focus that way.
                int k = e.getKeyCode();
                int dir = k == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : k == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                        : k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : k == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
                View decor = a.getWindow().getDecorView(), from = decor.findFocus();
                if (dir != 0) {
                    View next = from != null ? from.focusSearch(dir) : decor.focusSearch(dir);
                    if (next != null && next != from) next.requestFocus(dir);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "key failed: " + t);
        }
        keepDrawing(450);
    }

    /** Redraws the cover for a while, so focus animations play on it as they would on the real screen. */
    private static void keepDrawing(int ms) {
        boolean running = drawUntil > android.os.SystemClock.uptimeMillis();
        drawUntil = android.os.SystemClock.uptimeMillis() + ms;
        if (!running) main.post(frame);
    }

    private static final Runnable frame = new Runnable() {
        @Override
        public void run() {
            if (cover == null) return;
            draw();
            if (cover != null && android.os.SystemClock.uptimeMillis() < drawUntil) main.postDelayed(this, 33);
        }
    };

    /** Draws the launcher's views, laid out afresh if they asked for it, into the cover's picture. */
    private static void draw() {
        final MainActivity a = MainActivity.instance == null ? null : MainActivity.instance.get();
        if (unusable(a)) {
            down();
            return;
        }
        if (picture == null) return;
        try {
            View decor = a.getWindow().getDecorView();
            int w = picture.getWidth(), h = picture.getHeight();
            // A stopped activity is not laid out by the system; do it here so moved or resized views show.
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, w, h);
            decor.draw(new Canvas(picture));
            if (cover != null) cover.invalidate();
        } catch (Throwable t) {
            Log.w(TAG, "draw failed: " + t);
        }
    }
}
