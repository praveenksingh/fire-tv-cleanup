package com.gathin.tvhome;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Search, as a pane of glass in the middle of the home screen: a box, and under it what matches as it is typed
 * or dictated. It finds films and series, in two short sections: first what is already in Watch Next (the
 * viewer's watchlist, likes and watched titles, then what its page is showing), then the rest of the catalogue.
 *
 * Choosing a result never opens an app. It opens that title's page in Watch Next, and from there the viewer
 * chooses where to watch it: a streaming service, or the IPTV library when it has the title.
 *
 * Opened from Watch Next's own search box, the pane looks only inside Watch Next, with one row to widen the
 * same words to the whole catalogue.
 */
final class SearchOverlay {

    private static final String TAG = "SearchOverlay";
    private final MainActivity a;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** One worker for every search pane (a pane is made per home screen; each used to start a thread of its own). */
    private static final ExecutorService work = Executors.newSingleThreadExecutor();
    private float d = 2f;
    private FrameLayout layer;
    private EditText box;
    private LinearLayout results;
    private TextView hint;
    private int asked;
    /** True while the pane was opened from Watch Next's own search box. */
    private boolean onlyNext;
    /** What matches inside Watch Next: {the title, where it sits there}. Then the rest of the catalogue. */
    private List<Object[]> inNext = new ArrayList<>();
    private List<String[]> elsewhere = new ArrayList<>();
    private boolean looking;

    SearchOverlay(MainActivity a) {
        this.a = a;                     // made with the activity, before it has a screen: sizes are read when it opens
    }

    private int px(float dp) {
        return (int) (dp * d);
    }

    boolean isOpen() {
        return layer != null;
    }

    void show(String words) {
        show(words, false);
    }

    /** Opens the pane; with `words` it searches at once. With `nextOnly` it looks only inside Watch Next. */
    void show(String words, boolean nextOnly) {
        if (layer != null) return;
        onlyNext = nextOnly;
        inNext = new ArrayList<>();
        elsewhere = new ArrayList<>();
        looking = false;
        d = a.getResources().getDisplayMetrics().density;
        layer = new FrameLayout(a);
        layer.setBackgroundColor(0x59050608);                 // the home screen stays in view around the pane
        layer.setClickable(true);
        final LinearLayout pane = new LinearLayout(a);
        pane.setOrientation(LinearLayout.VERTICAL);
        // The home screen's own glass (it shows the wallpaper behind it), under a light veil so words stay clear on any picture.
        GradientDrawable veil = new GradientDrawable();
        veil.setCornerRadius(px(28));
        veil.setColor(0x4D0B0C12);
        pane.setBackground(new LayerDrawable(new Drawable[]{Frost.panel(pane, px(28)), veil}));
        pane.setPadding(px(12), px(8), px(12), px(12));
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(px(16), 0, px(12), 0);
        top.addView(text("⌕", 24, 0xD9FFFFFF));
        box = new EditText(a);
        box.setHint(onlyNext ? "Search Watch Next" : "Search films and series");
        box.setHintTextColor(0x99FFFFFF);
        box.setTextColor(0xFFFFFFFF);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        box.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        box.setSingleLine(true);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setPadding(px(14), 0, px(8), 0);
        box.setBackground(null);
        top.addView(box, new LinearLayout.LayoutParams(0, px(56), 1f));
        // The box being typed in is the selected thing: a brighter field with a white rim (its words stay white).
        final java.util.function.Function<Boolean, Drawable> field = on -> {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setCornerRadius(px(18));
            g.setColor(on ? 0x2EFFFFFF : 0x14FFFFFF);
            g.setStroke(on ? px(2) : Math.max(1, px(0.75f)), on ? 0xF2FFFFFF : 0x33FFFFFF);
            return g;
        };
        top.setBackground(field.apply(true));
        box.setOnFocusChangeListener((v, f) -> top.setBackground(field.apply(f)));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.setMargins(px(4), px(4), px(4), px(6));
        pane.addView(top, tl);
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        results = new LinearLayout(a);
        results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);
        pane.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        hint = text("", 12, 0xB3FFFFFF);
        hint.setPadding(px(16), px(6), px(16), px(4));
        pane.addView(hint);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(px(640), -2, Gravity.CENTER_HORIZONTAL);
        cl.topMargin = px(70);
        cl.bottomMargin = px(48);
        layer.addView(pane, cl);
        layer.setTag(R.id.label, UiAudit.PANE);          // drawn over the home screen: its pictures are not under buttons
        a.addContentView(layer, new ViewGroup.LayoutParams(-1, -1));
        if (!a.today.isOpen() && !a.sheet.isOpen()) a.setHomeHidden(true, 0);
        layer.setAlpha(0f);
        pane.setScaleX(0.97f);
        pane.setScaleY(0.97f);
        layer.animate().alpha(1f).setDuration(Ui.REVEAL_MS).start();
        pane.animate().scaleX(1f).scaleY(1f).setDuration(Ui.MOVE_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                .withEndAction(() -> Frost.refresh(pane)).start();

        box.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                // While the words are still coming only Watch Next is asked (it is on the stick); the catalogue waits for a pause.
                main.removeCallbacksAndMessages(SearchOverlay.this);
                main.postAtTime(() -> look(false), SearchOverlay.this, android.os.SystemClock.uptimeMillis() + 200);
                main.postAtTime(() -> look(true), SearchOverlay.this, android.os.SystemClock.uptimeMillis() + 750);
            }
        });
        box.setOnEditorActionListener((v, action, e) -> {
            main.removeCallbacksAndMessages(SearchOverlay.this);
            look(true);
            InputMethodManager imm = (InputMethodManager) a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(box.getWindowToken(), 0);
            main.postDelayed(() -> {
                if (results != null && results.getChildCount() > 0) focusFirst();
            }, 250);
            return true;
        });
        box.requestFocus();
        draw("");
        if (words != null && !words.trim().isEmpty()) {
            box.setText(words.trim());
            box.setSelection(box.getText().length());
        } else {
            // The keyboard comes up by itself, so the microphone button can dictate straight away.
            main.postDelayed(() -> {
                if (box == null || !box.isAttachedToWindow()) return;
                InputMethodManager imm = (InputMethodManager) a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(box, 0);
            }, 260);
        }
    }

    void close() {
        close(true);
    }

    private void close(boolean restoreHome) {
        if (layer == null) return;
        main.removeCallbacksAndMessages(this);
        asked++;
        final View gone = layer;
        InputMethodManager imm = (InputMethodManager) a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null && box != null) imm.hideSoftInputFromWindow(box.getWindowToken(), 0);
        layer = null;
        box = null;
        results = null;
        if (restoreHome) a.setHomeHidden(false, 0);
        gone.animate().alpha(0f).setDuration(Ui.FOCUS_MS).withEndAction(() -> {
            if (gone.getParent() instanceof ViewGroup) ((ViewGroup) gone.getParent()).removeView(gone);
        }).start();
    }

    private static boolean inside(View root, View v) {
        for (android.view.ViewParent p = v == null ? null : v.getParent(); p != null; p = p.getParent()) {
            if (p == root) return true;
        }
        return v == root;
    }

    /** Back closes the pane; every other key goes on to the box and the results, never escaping behind the pane. */
    boolean onKey(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) close();
            return true;
        }
        if (layer != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            int dir = k == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : k == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : k == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : k == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : 0;
            if (dir != 0) {
                View cur = a.getCurrentFocus();
                if (cur != null && !inside(layer, cur)) {
                    if (box != null) box.requestFocus();
                    return true;
                }
                if (cur != null && !(cur == box && (dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT))) {
                    View next = cur.focusSearch(dir);
                    if (next == null || !inside(layer, next)) return true;
                }
            }
        }
        return a.plainKey(e);
    }

    private void focusFirst() {
        for (int i = 0; i < results.getChildCount(); i++) {
            if (results.getChildAt(i).isFocusable()) {
                results.getChildAt(i).requestFocus();
                return;
            }
        }
    }

    // ---- looking ---------------------------------------------------------------------------------------

    private void look(final boolean catalogue) {
        if (box == null) return;
        final String words = box.getText().toString().trim();
        final int mineAsk = ++asked;
        if (words.length() < 2) {
            inNext = new ArrayList<>();
            elsewhere = new ArrayList<>();
            looking = false;
            draw(words);
            return;
        }
        final boolean wide = catalogue && !onlyNext;
        looking = wide;
        work.execute(() -> {
            // Watch Next first: the viewer's own lists, then what its page is showing. All of it is on the stick.
            final List<Object[]> found = new ArrayList<>();
            try {
                String want = words.toLowerCase(Locale.US);
                int most = onlyNext ? 12 : 4;
                Set<String> seen = new HashSet<>();
                Object[][] own = {{Library.WATCHLIST, "Watchlist"}, {Library.LIKED, "Liked"}, {Library.WATCHED, "Watched"}};
                for (Object[] list : own) {
                    for (String[] t : Library.list(a.prefs(), (Integer) list[0])) {
                        if (t[0].toLowerCase(Locale.US).contains(want) && seen.add(t[3]) && found.size() < most) found.add(new Object[]{t, list[1]});
                    }
                }
                Charts.load(a.prefs());
                for (int pass = 0; pass < 3; pass++) {              // recommendations, then followed people, then the charts
                    for (Object[] e : Charts.shown()) {
                        String key = (String) e[1];
                        int kind = Charts.PICKS.equals(key) ? 0 : Charts.PEOPLE.equals(key) ? 1 : 2;
                        String[] t = (String[]) e[0];
                        if (kind != pass || !t[0].toLowerCase(Locale.US).contains(want) || !seen.add(t[3]) || found.size() >= most) continue;
                        found.add(new Object[]{t, pass == 0 ? "Recommended" : pass == 1 ? "People you follow" : "In the charts"});
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Watch Next search failed: " + e);
            }
            main.post(() -> {
                if (mineAsk != asked || results == null) return;
                inNext = found;
                draw(words);
            });
            if (!wide) return;
            List<String[]> got = new ArrayList<>();
            try {
                got = Charts.search(a.prefs(), words);
            } catch (Exception e) {
                Log.w(TAG, "catalogue search failed: " + e);
            }
            final List<String[]> list = got;
            main.post(() -> {
                if (mineAsk != asked || results == null) return;
                elsewhere = list;
                looking = false;
                draw(words);
            });
        });
    }

    // ---- showing ---------------------------------------------------------------------------------------

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private void caption(String s) {
        TextView c = text(s, 11, 0xA6FFFFFF);
        c.setLetterSpacing(0.14f);
        c.setPadding(px(16), px(12), 0, px(4));
        results.addView(c);
    }

    /**
     * One result: a quiet round mark, the title, a short note. `id` names the row among all rows ("title:tm123"):
     * two films may share a name, and the selector must stay on its own when the list is drawn again.
     */
    private void row(String id, String glyph, String name, String note, final Runnable press) {
        final LinearLayout r = new LinearLayout(a);
        r.setTag(id);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(14), px(9), px(18), px(9));
        r.setFocusable(true);
        r.setClickable(true);
        TextView mark = text(glyph, 13, 0xE6FFFFFF);
        mark.setGravity(Gravity.CENTER);
        GradientDrawable chip = new GradientDrawable();
        chip.setShape(GradientDrawable.OVAL);
        chip.setColor(0x24FFFFFF);
        mark.setBackground(chip);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(px(30), px(30));
        il.setMarginEnd(px(16));
        r.addView(mark, il);
        TextView n = text(name, 17, 0xFFFFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView s = text(note, 12, 0xB8FFFFFF);
        s.setSingleLine(true);
        s.setPadding(px(16), 0, 0, 0);
        r.addView(s);
        // Selected: the home screen's own lit glass, white, as everywhere else on it.
        r.setOnFocusChangeListener((v, f) -> r.setBackground(f ? Frost.glass(r, px(16), true, 0xFFFFFFFF) : null));
        r.setOnClickListener(v -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = px(2);
        results.addView(r, lp);
    }

    /** A title's row. Choosing it opens the title's page in Watch Next; where to watch is chosen there. */
    private void title(final String[] t, String glyph, String where) {
        List<String> notes = new ArrayList<>();
        if (where != null) notes.add(where);
        if (!t[1].isEmpty()) notes.add(t[1]);
        if (where == null && t.length > 5 && !t[5].isEmpty()) notes.add("IMDb " + t[5]);
        row("title:" + t[3], glyph, t[0], TextUtils.join("  ·  ", notes), () -> {
            close(false);
            a.today.openTitleNow(t);
        });
    }

    private void draw(String words) {
        if (results == null) return;
        View had = results.findFocus();
        final Object hadId = had == null ? null : had.getTag();
        results.removeAllViews();
        if (words.length() < 2) {
            hint.setText((onlyNext ? "Looks in your watchlist, likes, watched titles and what Watch Next is showing." : "Type, or hold the microphone button on the remote and say it.")
                    + "   Back closes.");
            return;
        }
        final Set<String> shown = new HashSet<>();
        if (!inNext.isEmpty()) {
            caption("IN WATCH NEXT");
            for (Object[] hit : inNext) {
                String[] t = (String[]) hit[0];
                String where = (String) hit[1];
                shown.add(t[3]);
                title(t, "Watchlist".equals(where) ? "✓" : "Liked".equals(where) ? "♥" : "▶", where);
            }
        }
        if (onlyNext) {
            // Not in Watch Next? One row takes the same words to the whole catalogue.
            row("more:everywhere", "⌕", "Search all films and series for “" + words + "”", "", () -> {
                close(false);
                show(words, false);
            });
        } else {
            int n = 0;
            for (String[] t : elsewhere) {
                if (shown.contains(t[3])) continue;
                if (n == 0) caption(inNext.isEmpty() ? "FILMS AND SERIES" : "MORE FILMS AND SERIES");
                if (n++ >= 6) break;
                title(t, t[3].startsWith("ts") ? "≡" : "▶", null);
            }
            // The same words taken to the two places that have a search of their own. These are named plainly as
            // what they are: the only rows here that leave for an app.
            if (!looking && !Profiles.kid(a)) {          // not in a child's profile: these leave the kid filter
                caption("SEARCH ELSEWHERE");
                row("more:youtube", "▶", "YouTube: “" + words + "”", "Opens YouTube", () -> {
                    close();
                    Charts.openYouTube(a, "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(words));
                });
                if (Xtream.signedIn(a)) {
                    row("more:iptv", "▶", "IPTV: “" + words + "”", "Opens IPTV", () -> {
                        close();
                        a.startActivity(new android.content.Intent(a, IptvActivity.class).putExtra("find", words));
                    });
                }
            }
        }
        boolean any = !inNext.isEmpty() || (!onlyNext && !elsewhere.isEmpty());
        hint.setText(looking ? "Searching…" : !any ? (onlyNext ? "Nothing by that name in Watch Next." : "Nothing by that name.")
                : "OK opens the title's page, where you choose how to watch it.   Back closes.");
        if (hadId != null) {
            View again = results.findViewWithTag(hadId);
            if (again != null) again.requestFocus();
            else focusFirst();
        }
    }
}
