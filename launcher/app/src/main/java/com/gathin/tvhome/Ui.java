package com.gathin.tvhome;

/**
 * The design rules this launcher follows, in one place. See launcher/DESIGN.md for the reasoning.
 *
 * Colour: Apple's system colours in their dark-appearance values, used sparingly. Symbols are white on glass.
 * Colour means one thing: a control is on (its symbol and a little light in its glass), or it has focus (light
 * in the glass). Each colour has one meaning. No coloured badges.
 * Shape: one corner proportion everywhere. A shape that contains another uses the inner radius plus the gap
 * between them, so nested corners stay parallel.
 * Focus: light inside the glass, a lit rim and a slight growth. Never a white fill.
 */
final class Ui {
    private Ui() {
    }

    // Apple system colours, dark appearance.
    static final int RED = 0xFFFF453A, ORANGE = 0xFFFF9F0A, YELLOW = 0xFFFFD60A, GREEN = 0xFF30D158,
            MINT = 0xFF63E6E2, TEAL = 0xFF40C8E0, CYAN = 0xFF64D2FF, BLUE = 0xFF0A84FF, INDIGO = 0xFF5E5CE6,
            PURPLE = 0xFFBF5AF2, PINK = 0xFFFF375F, GREY = 0xFF8E8E93;

    // What each colour means here.
    static final int SLEEP = INDIGO;        // rest, time
    static final int NIGHT = ORANGE;        // warmth (as Night Shift)
    static final int QUIET = PURPLE;        // focus, do not disturb
    static final int WALLPAPER = TEAL;      // appearance
    static final int EDIT = BLUE;           // the home screen itself; also the default focus light
    static final int UTILITIES = GREY;      // general, system
    /** The colour of focus light. Set from the chosen theme when the home screen starts. */
    static int FOCUS = BLUE;

    // Corner radii in dp. Tiles are 14; a container adds its padding to stay concentric.
    static final float TILE = 14, CARD = 13, MODULE = 24;

    // Motion in milliseconds.
    /** The three durations (UPDATE-PROMPT 3.4): a selection changing, something fading into its place, something moving. */
    static final int FOCUS_MS = 140, REVEAL_MS = 220, MOVE_MS = 260, SLIDE_IN_MS = 320, SLIDE_OUT_MS = 240;

    // ---- the selected look: white, with dark words ------------------------------------------------------------

    /** Words on a selected (white) thing, and the quieter words beside them. */
    static final int INK = 0xFF16161A, INK_SOFT = 0xA616161A;

    /** The white background of whatever is selected. Being its own class lets the rule and the checker find it. */
    static final class Lit extends android.graphics.drawable.GradientDrawable {
        Lit(float radiusPx) {
            super(Orientation.TOP_BOTTOM, new int[]{0xFFFFFFFF, 0xFFE6E6EC});
            setCornerRadius(radiusPx);
        }
    }

    /** How light a colour looks, 0 (black) to 1 (white). */
    static float light(int c) {
        return (0.299f * (c >> 16 & 0xff) + 0.587f * (c >> 8 & 0xff) + 0.114f * (c & 0xff)) / 255f;
    }

    /** True when words of this colour can be read on the white of a selected thing. */
    static boolean readsOnWhite(int c) {
        return (c >>> 24) >= 0x90 && light(c) < 0.42f;
    }

    /**
     * The colour words take on a selected (white) thing: near-black for white and grey words (softer for words
     * that were quiet), and a deep shade of its own colour for coloured words (a score, a filter that is on).
     */
    static int inkOf(int c) {
        if (readsOnWhite(c)) return c;
        int r = c >> 16 & 0xff, g = c >> 8 & 0xff, b = c & 0xff;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        if (max - min < 48) return (c >>> 24) < 0xD0 ? INK_SOFT : INK;        // white or grey
        float k = 0.55f;
        int out = 0xFF000000 | (int) (r * k) << 16 | (int) (g * k) << 8 | (int) (b * k);
        while (light(out) >= 0.42f) {
            out = 0xFF000000 | (int) ((out >> 16 & 0xff) * 0.85f) << 16 | (int) ((out >> 8 & 0xff) * 0.85f) << 8 | (int) ((out & 0xff) * 0.85f);
        }
        return out;
    }

    /** A coloured run of words (a score) that turns to its deep shade while it sits on a selected thing. */
    static final class Tint extends android.text.style.CharacterStyle implements android.text.style.UpdateAppearance {
        final int colour;
        boolean onWhite;

        Tint(int colour) {
            this.colour = colour;
        }

        @Override
        public void updateDrawState(android.text.TextPaint tp) {
            tp.setColor(onWhite ? inkOf(colour) : colour);
        }
    }

    // ---- the rule for the selected look, shared by the home screen and IPTV -----------------------------------

    /** Everything that has been given the white background and not yet been seen without it. */
    private static final java.util.ArrayList<java.lang.ref.WeakReference<android.view.View>> litNow = new java.util.ArrayList<>();

    /**
     * The selected look: white, with dark words. Every view given it is remembered; before each frame (keepInk,
     * from each activity's pre-draw) each one still wearing it has its words, marks and scores made dark, whatever
     * coloured them and whenever, and each one that lost it gets its own colours back.
     */
    static Lit select(android.view.View v, float radiusPx) {
        Lit g = new Lit(radiusPx);
        ink(v);
        for (int i = litNow.size() - 1; i >= 0; i--) {
            android.view.View existing = litNow.get(i).get();
            if (existing == null) litNow.remove(i);
            else if (existing == v) return g;
        }
        litNow.add(new java.lang.ref.WeakReference<>(v));
        return g;
    }

    /** Views whose background switches itself with focus (a state list holding the white look): checked every frame. */
    private static final java.util.ArrayList<java.lang.ref.WeakReference<android.view.View>> switching = new java.util.ArrayList<>();

    /** For a view whose background is a state list with the white look in its focused state (the home screen's top pills). */
    static void watch(android.view.View v) {
        for (int i = switching.size() - 1; i >= 0; i--) {
            android.view.View existing = switching.get(i).get();
            if (existing == null) switching.remove(i);
            else if (existing == v) return;
        }
        switching.add(new java.lang.ref.WeakReference<>(v));
    }

    static void keepInk() {
        for (int i = switching.size() - 1; i >= 0; i--) {
            android.view.View v = switching.get(i).get();
            if (v == null) {
                switching.remove(i);
                continue;
            }
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg != null && bg.getCurrent() instanceof Lit) ink(v);
            else calm(v);
        }
        for (int i = litNow.size() - 1; i >= 0; i--) {
            android.view.View v = litNow.get(i).get();
            if (v == null) {
                litNow.remove(i);
                continue;
            }
            if (v.isAttachedToWindow() && v.getBackground() instanceof Lit) ink(v);
            else {
                calm(v);
                litNow.remove(i);
            }
        }
    }

    /** A drawn mark (not a photo or artwork), which turns dark on white. */
    private static boolean mark(android.graphics.drawable.Drawable d) {
        return d instanceof Glyph || d instanceof android.graphics.drawable.VectorDrawable;
    }

    static void ink(android.view.View v) {
        if (v instanceof android.widget.EditText) return;              // a box being typed in keeps its own look
        if (v instanceof android.widget.TextView) {
            android.widget.TextView t = (android.widget.TextView) v;
            int now = t.getCurrentTextColor();
            if (!readsOnWhite(now)) {
                t.setTag(R.id.icon, now);
                t.setTextColor(inkOf(now));
            }
            // Once only (the tag says it is done): colouring a mark asks for a redraw, and this runs before every frame.
            if (t.getTag(R.id.shine) == null) {
                boolean any = false;
                for (android.graphics.drawable.Drawable d : t.getCompoundDrawables()) {
                    if (d == null) continue;
                    d.setColorFilter(INK, android.graphics.PorterDuff.Mode.SRC_IN);
                    any = true;
                }
                if (any) t.setTag(R.id.shine, Boolean.TRUE);
            }
            tints(t, true);
        } else if (v instanceof Line) {
            ((Line) v).setDark(true);
        } else if (v instanceof android.widget.ImageView) {
            android.widget.ImageView im = (android.widget.ImageView) v;
            if (mark(im.getDrawable()) && im.getTag(R.id.shine) == null) {
                im.setColorFilter(INK, android.graphics.PorterDuff.Mode.SRC_IN);
                im.setTag(R.id.shine, Boolean.TRUE);
            }
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) ink(g.getChildAt(i));
        }
    }

    private static void tints(android.widget.TextView t, boolean onWhite) {
        if (!(t.getText() instanceof android.text.Spanned)) return;
        android.text.Spanned sp = (android.text.Spanned) t.getText();
        boolean changed = false;
        for (Tint x : sp.getSpans(0, sp.length(), Tint.class)) {
            if (x.onWhite != onWhite) {
                x.onWhite = onWhite;
                changed = true;
            }
        }
        if (changed) t.invalidate();
    }

    static void calm(android.view.View v) {
        if (v instanceof android.widget.TextView) {
            android.widget.TextView t = (android.widget.TextView) v;
            Object was = t.getTag(R.id.icon);
            if (was instanceof Integer) {
                int now = t.getCurrentTextColor();
                if (now == inkOf((Integer) was) || now == INK || now == INK_SOFT) t.setTextColor((Integer) was);
                t.setTag(R.id.icon, null);
            }
            if (t.getTag(R.id.shine) != null) {
                for (android.graphics.drawable.Drawable d : t.getCompoundDrawables()) if (d != null) d.clearColorFilter();
                t.setTag(R.id.shine, null);
            }
            tints(t, false);
        } else if (v instanceof Line) {
            ((Line) v).setDark(false);
        } else if (v instanceof android.widget.ImageView) {
            if (v.getTag(R.id.shine) != null) {
                ((android.widget.ImageView) v).clearColorFilter();
                v.setTag(R.id.shine, null);
            }
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) calm(g.getChildAt(i));
        }
    }

    // ---- one shared worker for the screens' background jobs ---------------------------------------------------

    /**
     * Background jobs (lookups, pictures, lists) run on a small set of reused, low-priority threads instead of a
     * new thread each time: fewer threads alive at once on this stick, and none competing with the screen.
     */
    private static final java.util.concurrent.ThreadPoolExecutor WORK = createWorkerPool();

    private static java.util.concurrent.ThreadPoolExecutor createWorkerPool() {
        final java.util.concurrent.ThreadPoolExecutor[] ref = new java.util.concurrent.ThreadPoolExecutor[1];
        java.util.concurrent.LinkedBlockingQueue<Runnable> queue = new java.util.concurrent.LinkedBlockingQueue<Runnable>() {
            @Override
            public boolean offer(Runnable r) {
                java.util.concurrent.ThreadPoolExecutor p = ref[0];
                if (p != null && p.getActiveCount() >= p.getPoolSize() && p.getPoolSize() < p.getMaximumPoolSize()) {
                    return false;
                }
                return super.offer(r);
            }
        };
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(
                4, 16, 30L, java.util.concurrent.TimeUnit.SECONDS, queue, r -> {
                    Thread t = new Thread(() -> {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                        r.run();
                    }, "tvhome-work");
                    t.setDaemon(true);
                    return t;
                }, (r, e) -> {
                    if (!e.isShutdown()) e.getQueue().add(r);
                });
        pool.allowCoreThreadTimeOut(true);
        ref[0] = pool;
        return pool;
    }

    static void work(Runnable job) {
        WORK.execute(job);
    }
}
