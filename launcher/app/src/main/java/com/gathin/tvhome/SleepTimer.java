package com.gathin.tvhome;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Sleep timer for the top bar: Off -> 30 -> 60 -> 90 minutes -> Off.
 * When it fires it pauses whatever is playing (a media Pause key, no permission needed) and asks the shell
 * helper (ShellMain) to put the TV to sleep. If the helper is not running the TV stays on, paused.
 */
final class SleepTimer {

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static long fireAt;          // SystemClock.elapsedRealtime(), 0 = off
    private static Runnable pending;

    private SleepTimer() {
    }

    /** Sets the timer to exactly `minutes` from now; 0 turns it off. */
    static void set(Context ctx, int minutes) {
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
        fireAt = 0;
        if (minutes <= 0) return;
        final Context app = ctx.getApplicationContext();
        pending = () -> fire(app);
        fireAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
        handler.postDelayed(pending, minutes * 60_000L);
    }

    static int minutesLeft() {
        if (fireAt == 0) return 0;
        return (int) Math.max(1, Math.round((fireAt - SystemClock.elapsedRealtime()) / 60000.0));
    }

    /** Sleep right away (the Control Center's "Sleep now"). */
    static void now(Context ctx) {
        if (pending != null) handler.removeCallbacks(pending);
        fire(ctx.getApplicationContext());
    }

    private static void fire(Context app) {
        fireAt = 0;
        pending = null;
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE));
        // The shell helper (ShellMain) watches for this line and sends the Sleep key. Without the helper the TV
        // stays on with playback paused.
        Log.i("TvHomeCmd", "sleep-now");
    }
}
