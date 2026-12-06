package com.gathin.tvhome;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Screensaver: the Manhattan photos full screen, each slowly zooming in, crossfading every SLIDE_MS, with a
 * small clock in the corner. Chosen with:
 *   settings put secure screensaver_components com.gathin.tvhome/com.gathin.tvhome.PhotoDream
 * and Amazon's back with:
 *   settings put secure screensaver_components com.amazon.ftv.screensaver/.app.services.ScreensaverService
 */
public class PhotoDream extends DreamService {

    // The rotating home wallpapers plus the original slideshow photos, each with a short caption.
    private static final int[] PHOTOS = {
            R.drawable.wp_01, R.drawable.wp_02, R.drawable.wp_03, R.drawable.wp_04, R.drawable.wp_05,
            R.drawable.wp_06, R.drawable.wp_07, R.drawable.wp_08, R.drawable.wp_09, R.drawable.wp_10,
            R.drawable.bg_morning, R.drawable.bg_afternoon, R.drawable.bg_evening, R.drawable.bg_night,
            R.drawable.saver_01, R.drawable.bg_morning, R.drawable.saver_03, R.drawable.saver_04,
            R.drawable.saver_05, R.drawable.bg_afternoon, R.drawable.bg_evening, R.drawable.saver_08,
            R.drawable.saver_09, R.drawable.saver_10, R.drawable.saver_11, R.drawable.bg_night};
    private static final String[] CAPTIONS = {
            "Photo by Ashim D’Silva", "Canazei, Dolomites", "Photo by Mr. Lee", "Photo by SpaceX",
            "Sunset by the Pier", "Morskie Oko, Tatra Mountains", "Photo by Peter Thomas", "Photo by Aniket Doele",
            "Snow-capped mountain", "Photo by Nattu Adnan"};
    private static final String DEFAULT_CAPTION = "New York";
    private static final long SLIDE_MS = 24_000;
    private static final long FADE_MS = 2_500;
    private final java.util.Random random = new java.util.Random();
    private android.widget.TextView caption;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Integer> order = new ArrayList<>();
    private ImageView front, back;
    private TextClock clock;
    private int next;

    private final Runnable advance = new Runnable() {
        @Override
        public void run() {
            showNext();
            handler.postDelayed(this, SLIDE_MS);
        }
    };

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        setScreenBright(true);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        front = photoView();
        back = photoView();
        root.addView(back);
        root.addView(front);
        clock = clock();
        root.addView(clock);
        caption = new android.widget.TextView(this);
        caption.setTextColor(0xCCFFFFFF);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        caption.setLetterSpacing(0.06f);
        caption.setShadowLayer(10f, 0f, 1f, 0x99000000);
        float cdp = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        clp.setMargins((int) (48 * cdp), 0, 0, (int) (40 * cdp));
        root.addView(caption, clp);
        setContentView(root);

        for (int p : PHOTOS) order.add(p);
        Collections.shuffle(order);
        front.setAlpha(0f);
        back.setAlpha(0f);
    }

    private android.view.View.OnLayoutChangeListener startAfterLayout;

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        if (front != null && (front.getWidth() == 0 || front.getHeight() == 0)) {
            startAfterLayout = new android.view.View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(android.view.View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (r - l > 0 && b - t > 0) {
                        front.removeOnLayoutChangeListener(this);
                        startAfterLayout = null;
                        handler.removeCallbacks(advance);
                        handler.post(advance);
                    }
                }
            };
            front.addOnLayoutChangeListener(startAfterLayout);
        } else {
            handler.post(advance);
        }
    }

    @Override
    public void onDreamingStopped() {
        handler.removeCallbacksAndMessages(null);
        if (front != null) {
            if (startAfterLayout != null) {
                front.removeOnLayoutChangeListener(startAfterLayout);
                startAfterLayout = null;
            }
            front.animate().cancel();
            front.setImageDrawable(null);
        }
        if (back != null) {
            back.animate().cancel();
            back.setImageDrawable(null);
        }
        if (caption != null) caption.animate().cancel();
        super.onDreamingStopped();
    }

    /** Fade the next photo in over the current one and start a slow drift across it (pan plus zoom). */
    private void showNext() {
        ImageView incoming = back, outgoing = front;
        int res = order.get(next);
        next = (next + 1) % order.size();
        incoming.setImageResource(res);
        incoming.animate().cancel();
        // Start and end a little zoomed in, at two different offsets, so the picture glides rather than sits.
        float s0 = 1.10f + random.nextFloat() * 0.06f, s1 = 1.10f + random.nextFloat() * 0.10f;
        float w = incoming.getWidth() > 0 ? incoming.getWidth() : getResources().getDisplayMetrics().widthPixels;
        float h = incoming.getHeight() > 0 ? incoming.getHeight() : getResources().getDisplayMetrics().heightPixels;
        float room0 = (s0 - 1f) / 2f, room1 = (s1 - 1f) / 2f;
        incoming.setScaleX(s0);
        incoming.setScaleY(s0);
        incoming.setTranslationX((random.nextFloat() * 2 - 1) * room0 * w);
        incoming.setTranslationY((random.nextFloat() * 2 - 1) * room0 * h);
        incoming.setAlpha(0f);
        incoming.bringToFront();
        incoming.animate().setStartDelay(0).alpha(1f).setDuration(FADE_MS).start();   // the delay sticks from its last turn as outgoing
        incoming.animate().scaleX(s1).scaleY(s1)
                .translationX((random.nextFloat() * 2 - 1) * room1 * w)
                .translationY((random.nextFloat() * 2 - 1) * room1 * h)
                .setInterpolator(new android.view.animation.LinearInterpolator())
                .setDuration(SLIDE_MS + FADE_MS).start();
        outgoing.animate().alpha(0f).setStartDelay(FADE_MS).setDuration(1).start();
        front = incoming;
        back = outgoing;
        clock.bringToFront();
        String text = DEFAULT_CAPTION;
        for (int i = 0; i < CAPTIONS.length; i++) if (PHOTOS[i] == res) text = CAPTIONS[i];
        final String label = text;
        caption.bringToFront();
        caption.animate().alpha(0f).setDuration(600).withEndAction(() -> {
            caption.setText(label);
            caption.animate().alpha(1f).setDuration(1200).start();
        }).start();
    }

    private ImageView photoView() {
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        return v;
    }

    private TextClock clock() {
        TextClock c = new TextClock(this);
        c.setFormat12Hour("h:mm");
        c.setFormat24Hour("HH:mm");
        c.setTextColor(0xE6FFFFFF);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        try {
            c.setTypeface(androidx.core.content.res.ResourcesCompat.getFont(this, R.font.open_sans));
        } catch (Exception noFont) {
            // The bundled font could not be loaded on this firmware: the system's light face stands in.
            c.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) c.setFontVariationSettings("'wght' 300");
        c.setShadowLayer(12f, 0f, 2f, 0x99000000);
        float dp = getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, (int) (48 * dp), (int) (36 * dp));
        c.setLayoutParams(lp);
        return c;
    }
}
