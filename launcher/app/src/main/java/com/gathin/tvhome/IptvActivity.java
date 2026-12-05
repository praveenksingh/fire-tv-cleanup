package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The IPTV player's browser. A bar of tabs across the top (Home, Live TV, Movies, Series, Search, Settings);
 * under it, the chosen tab. A film's or series' page opens over the tabs and adds what the home screen's Watch
 * Next knows about it (scores, director and cast, a trailer), sharing its watchlist and marks.
 *
 * The look follows Apple TV quietly: artwork carries the screen, text is sparse, the selected thing grows a
 * little, and a selected button turns white. Nothing here reads the whole library: lists come from IptvDb a
 * screenful at a time.
 */
public class IptvActivity extends Activity {

    private static final String TAG = "Iptv";
    private static final String[] TABS = {"Home", "Live TV", "Movies", "Series", "Search", "Settings"};
    private static final int HOME = 0, SEARCH = 4, SETTINGS = 5;
    private FrameLayout root, content;
    private float d;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Screens opened over the tabs (a title's page, a confirmation); Back returns to the one underneath. */
    private final List<Runnable> stack = new ArrayList<>();
    private Runnable current;
    private int tab = HOME;
    private final View[] tabButtons = new View[TABS.length];
    private final Object tabToken = new Object();
    private TextView statusLine, noticeView;
    private LinearLayout statusBar;
    private IptvDb db;
    /** Where each library's screen was left: the category, and the place in its list. */
    private final int[] leftCat = new int[3];
    /** Where in each library's list a title was last opened from; -1 when nowhere (0 is its first title). */
    private final int[] leftPos = {-1, -1, -1};
    private String lastSearch = "";
    private int gen;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        UiAudit.attach(this);
        HomeWatchService.ensureRunning(this);
        d = getResources().getDisplayMetrics().density;
        db = IptvDb.get(this);
        Ui.FOCUS = Extras.themeColor(Profiles.prefs(this));
        root = new FrameLayout(this) {
            /**
             * Left and Right move within the screen under the tabs and stop at its edges. Without this the
             * selector, at the end of a row of posters, jumped up to Search or the profile picture, and landing
             * on a tab shows that tab's screen. The tabs are reached by going Up (or Back).
             */
            @Override
            public View focusSearch(View focused, int direction) {
                View next = super.focusSearch(focused, direction);
                if ((direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) && content != null && focused != null
                        && within(focused, content) && (next == null || !within(next, content))) return focused;
                // Up and Down never fall into a section's categories from its list or buttons: past the last row (or
                // above the first, where nothing of the list is nearer) the categories, slid away but still in their
                // place, were the nearest thing, so the selector jumped into them and they opened by themselves. The
                // search is made again without them; with nothing else that way the selector stays. The categories
                // are reached by Left from a row's first title, or by Back.
                if ((direction == View.FOCUS_UP || direction == View.FOCUS_DOWN) && next != null && focused != null
                        && sideList instanceof ViewGroup && sideList.isAttachedToWindow()
                        && within(next, sideList) && !within(focused, sideList) && focused != sideList) {
                    ViewGroup s = (ViewGroup) sideList;
                    int was = s.getDescendantFocusability();
                    boolean focusable = s.isFocusable(), touch = s.isFocusableInTouchMode();
                    s.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    s.setFocusable(false);
                    try {
                        next = super.focusSearch(focused, direction);
                    } finally {
                        s.setDescendantFocusability(was);
                        s.setFocusable(focusable);
                        s.setFocusableInTouchMode(touch);
                    }
                    return next == null || next == sideList || within(next, sideList) ? focused : next;
                }
                return next;
            }
        };
        root.setBackgroundColor(0xFF0B0B10);
        // Nothing is cut at its own box: a selected piece grows a little and its rim must stay whole.
        root.setClipChildren(false);
        root.setClipToPadding(false);
        setContentView(root);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> free(root));
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((old, now) -> {
            shadeHeads();
            showTip(now);
            // The preview is for the channel the selector is on: anywhere else, it stops.
            if ((preview != null || previewFor != null) && (now == null || previewKeep == null || !within(now, previewKeep))) stopPreview();
            // On Home's picture at the top, the page goes all the way up, so the whole picture shows.
            if (now != null && heroView != null && within(now, heroView)) {
                ScrollView sc = findScroll(content != null ? content : root);
                if (sc != null && sc.getScrollY() != 0) sc.smoothScrollTo(0, 0);
            }
        });
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            Ui.keepInk();                  // the one rule for the selected look: see Ui.select()
            return true;
        });
        testAccount(getIntent());
        final Intent first = getIntent();
        if (Xtream.signedIn(this)) {
            // The welcome is the first thing drawn. The tabs, the database and the first rows are built right after
            // that first frame, behind it, so opening the app shows something at once instead of a dark wait.
            if (saved == null) welcome();
            main.post(() -> {
                go(this::tabs);
                fetchIfDue();
                open(first);
            });
        } else {
            go(this::signIn);
            open(first);
        }
        main.post(watch);
    }

    /**
     * When the screen is no longer in view (the player is up, or another app), the pictures held in memory are let
     * go. While it is in view and the stick runs low, only the least recently used go (half, or three quarters when
     * critical): letting all go made every poster scrolled back to blank and load again, and freed little, since the
     * ones on screen stay held by their views.
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            IptvStore.trimPictures(0f);                     // all of memory; what failed lately stays known
            metaNear.evictAll();
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            IptvStore.trimPictures(0.25f);
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            IptvStore.trimPictures(0.5f);
        }
    }

    /**
     * A moment of welcome while the first screen fills behind it. The app's mark arrives out of the dark, the
     * words rise into place under it, and then the whole thing opens onto the screen. It lies over the screen
     * and takes no keys, so nothing waits for it.
     */
    private void welcome() {
        final FrameLayout over = new FrameLayout(this);
        View picture = new View(this);
        try {
            picture.setBackground(Frost.page(picture));
        } catch (Throwable ignored) {
        }
        over.setBackgroundColor(0xFF08080C);
        over.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shade.setBackgroundColor(0x8C050508);
        over.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        final ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.iptv_icon);
        round(mark, 22);
        mark.setElevation(px(18));
        col.addView(mark, new LinearLayout.LayoutParams(px(92), px(92)));
        final TextView hello = text("Welcome", 34, 0xFFFFFFFF);
        hello.setSingleLine(true);
        hello.setPadding(0, px(26), 0, 0);
        col.addView(hello, new LinearLayout.LayoutParams(-2, -2));
        String who = "";
        try {
            who = Profiles.current(this)[1];
        } catch (Throwable ignored) {
        }
        final TextView name = text(who, 17, 0xB8FFFFFF);
        name.setSingleLine(true);
        name.setLetterSpacing(0.04f);
        name.setPadding(0, px(6), 0, 0);
        col.addView(name, new LinearLayout.LayoutParams(-2, -2));
        over.addView(col, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        addContentView(over, new FrameLayout.LayoutParams(-1, -1));
        // In: slow at the end, each piece a beat after the one above it.
        final android.view.animation.Interpolator settle = new android.view.animation.PathInterpolator(0.16f, 1f, 0.3f, 1f);
        mark.setAlpha(0f);
        mark.setScaleX(0.72f);
        mark.setScaleY(0.72f);
        mark.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(700).setInterpolator(settle).start();
        int beat = 0;
        for (View v : new View[]{hello, name}) {
            v.setAlpha(0f);
            v.setTranslationY(px(16));
            v.animate().alpha(1f).translationY(0f).setStartDelay(260 + 140 * beat++).setDuration(600).setInterpolator(settle).start();
        }
        // Out: the mark and the words come forward and thin away as the screen behind is uncovered.
        main.postDelayed(() -> {
            col.animate().alpha(0f).scaleX(1.14f).scaleY(1.14f).setDuration(420).setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f)).start();
            over.animate().alpha(0f).setStartDelay(120).setDuration(480).withEndAction(() -> {
                if (over.getParent() instanceof ViewGroup) ((ViewGroup) over.getParent()).removeView(over);
                Frost.refreshGlass(root);
            }).start();
        }, 1650);
    }

    /** The account settings a test run may disturb. The account itself (server, name, password) is never among them. */
    private static final String[] KEPT = {"langs", "lang_unknown", "hidden", "auto_days"};

    /**
     * Keeps a copy of the settings a test run may change, or puts that copy back: the language choices, hidden
     * categories, refresh interval, and this profile's IPTV settings (orders, the quick language, favourites,
     * what was watched). The copy lives beside them on the stick; nothing leaves it, and the account is untouched.
     */
    private void snapshot(boolean restore) {
        SharedPreferences account = Xtream.prefs(this), profile = Profiles.prefs(this), copy = getSharedPreferences("iptv_test", 0);
        int n = 0;
        if (!restore) {
            SharedPreferences.Editor e = copy.edit().clear();
            for (String k : KEPT) if (account.contains(k)) n += put(e, "a." + k, account.getAll().get(k));
            for (java.util.Map.Entry<String, ?> en : profile.getAll().entrySet()) {
                if (en.getKey().startsWith("iptv_")) n += put(e, "p." + en.getKey(), en.getValue());
            }
            e.apply();
        } else if (!copy.getAll().isEmpty()) {
            SharedPreferences.Editor a = account.edit(), p = profile.edit();
            for (String k : KEPT) a.remove(k);
            for (String k : profile.getAll().keySet()) if (k.startsWith("iptv_")) p.remove(k);
            for (java.util.Map.Entry<String, ?> en : copy.getAll().entrySet()) {
                n += put(en.getKey().startsWith("a.") ? a : p, en.getKey().substring(2), en.getValue());
            }
            a.apply();
            p.apply();
            for (int k = 0; k < 3; k++) fQuality[k] = fRating[k] = fYears[k] = 0;
            fGenre[0] = fGenre[1] = fGenre[2] = "";
            if (current != null) rebuild();
        }
        Log.i("UiAudit", "settings " + (restore ? "restored" : "saved") + ": " + n);
    }

    private static int put(SharedPreferences.Editor e, String key, Object v) {
        if (v instanceof String) e.putString(key, (String) v);
        else if (v instanceof Boolean) e.putBoolean(key, (Boolean) v);
        else if (v instanceof Integer) e.putInt(key, (Integer) v);
        else if (v instanceof Long) e.putLong(key, (Long) v);
        else if (v instanceof Float) e.putFloat(key, (Float) v);
        else return 0;
        return 1;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        testAccount(intent);
        open(intent);
    }

    /** Fetches the libraries only when one has never been fetched, or they are older than the owner allows. */
    private void fetchIfDue() {
        Ui.work(() -> Xtream.checkAccount(this));
        Ui.work(() -> {
            IptvStore.tidy(this);                 // the saved pictures stay within their allowance
            db.ensureIndexes();                   // once: lets titles be looked up by name and year without a scan
        });
        if (!Xtream.prefs(this).getBoolean("folded_names2", false)) Ui.work(() -> {
            try {
                db.foldLanguageNames();
                db.clearMeta();                  // scores matched under the old rule (a year either side) may belong to another film
                metaNear.evictAll();
                Xtream.prefs(this).edit().putBoolean("folded_names2", true).apply();
            } catch (Exception e) {
                Log.w(TAG, "folding names failed: " + e);
            }
        });
        // A library that is empty on disk (a new version of the app rebuilt its store) counts as never fetched.
        for (int k = 0; k < 3; k++) if (!Xtream.busy && db.count(k) == 0) Xtream.prefs(this).edit().remove("at" + k).apply();
        if (Xtream.busy || !Xtream.due(this)) return;
        boolean first = false;
        for (int k = 0; k < 3; k++) if (Xtream.fetchedAt(this, k) == 0) first = true;
        Xtream.refresh(this, first, null);
    }

    /**
     * For testing against the stand-in provider only: an account passed in when none is saved yet, and a way to
     * sign that stand-in account out. A real account is never added, replaced or removed this way.
     */
    private void testAccount(Intent i) {
        if (i != null && i.getBooleanExtra("test_signout", false) && Xtream.user(this).equals("test")) {
            Xtream.signOut(this);
            stack.clear();
            current = null;
            go(this::signIn);
            return;
        }
        if (i == null || Xtream.signedIn(this) || i.getStringExtra("test_server") == null) return;
        final String server = i.getStringExtra("test_server"), user = i.getStringExtra("test_user"), pass = i.getStringExtra("test_pass");
        Ui.work(() -> {
            final String wrong = Xtream.signIn(this, server, user == null ? "" : user, pass == null ? "" : pass);
            main.post(() -> {
                if (wrong != null) {
                    notice(wrong);
                    return;
                }
                stack.clear();
                current = null;
                go(this::tabs);
                fetchIfDue();
            });
        });
    }

    /** Opened from elsewhere: on a title this account has (the home screen's Watch Next), or on a tab. */
    private void open(Intent i) {
        if (i == null || !Xtream.signedIn(this)) return;
        final String key = i.getStringExtra("item");
        if (key != null) {
            final Xtream.Item x = db.byKey(key);
            // From a channel's tile on the home screen: the player tunes to it, Up and Down step through the
            // other channels on the home screen, and Back from the player goes back to the home screen.
            final boolean tune = i.getBooleanExtra("tune", false);
            List<Xtream.Item> around = null;
            if (tune) {
                around = new ArrayList<>();
                for (String[] ch : HomeChannels.list(this)) {
                    Xtream.Item c = db.byKey(ch[0]);
                    if (c != null) around.add(c);
                }
            }
            final List<Xtream.Item> near = around;
            if (x != null) tunedFromHome = tune;              // only when a channel is actually tuned
            if (x != null) main.post(() -> activate(x, near));
            else if (tune) notice("That channel is no longer in your provider's list");
        }
        // `--ei newest 1` (or 2): what a Home row's See all does for films (or series), for checking from a computer.
        final int newestOf = i.getIntExtra("newest", -1);
        if (newestOf == Xtream.MOVIES || newestOf == Xtream.SERIES) main.postDelayed(() -> {
            if (stack.isEmpty() && content != null) newest(newestOf);
        }, 1500);
        // For test runs from a computer, so that no test needs a guessed key press:
        //   --es snapshot save|restore   keeps the settings a test may disturb, and puts them back (never the account)
        //   --es menu sort|filter|category|version   opens that drop-down on the screen in front
        //   --ei pick N                   chooses row N of the open drop-down;  --ez closemenu true  closes it
        //   --es transfer receive|send            opens that screen
        //   --es transfer receive_test --es code N   waits for a test stand-in only (a real setup is refused)
        //   --es transfer send_test --es code N      sends a test stand-in (nothing of the owner's) to whoever waits with N
        final String move = i.getStringExtra("transfer"), moveCode = i.getStringExtra("code");
        if ("receive".equals(move)) main.post(() -> go(this::receiveSetup));
        if ("send".equals(move)) main.post(() -> go(this::sendSetup));
        if ("receive_test".equals(move) && moveCode != null) {
            boolean on = Transfer.waitFor(moveCode, true, setup -> {
                Log.i("UiAudit", "transfer: test stand-in received and unlocked");
                return true;
            });
            Log.i("UiAudit", "transfer: waiting for a test stand-in: " + on);
        }
        if ("send_test".equals(move) && moveCode != null) Ui.work(() -> {
            try {
                String wrong = Transfer.send(this, moveCode, Transfer.pack(this, true));
                Log.i("UiAudit", "transfer: test stand-in " + (wrong == null ? "accepted by the other side" : "not delivered: " + wrong));
            } catch (Exception e) {
                Log.i("UiAudit", "transfer: test send failed: " + e.getClass().getSimpleName());
            }
        });
        // `--es forget kind:id` takes one title out of Continue Watching (to undo a test's playback).
        if (i.getStringExtra("forget") != null) {
            IptvStore.forget(this, i.getStringExtra("forget"));
            Log.i("UiAudit", "forgotten: " + i.getStringExtra("forget"));
        }
        final String snap = i.getStringExtra("snapshot");
        if (snap != null) snapshot("restore".equals(snap));
        final String which = i.getStringExtra("menu");
        if (which != null) main.postDelayed(() -> {
            Runnable open = "sort".equals(which) ? openSort : "filter".equals(which) ? openFilter : "category".equals(which) ? openCategory
                    : "version".equals(which) ? openVersion : null;
            Log.i("UiAudit", "menu " + which + (open == null ? ": not on this screen" : ": opened"));
            if (open != null) open.run();
        }, 300);
        final int pickRow = i.getIntExtra("pick", -1);
        if (pickRow >= 0) main.postDelayed(() -> {
            boolean can = menuView != null && pickRow < menuRows.size();
            Log.i("UiAudit", "pick " + pickRow + (can ? ": chosen" : ": no such row"));
            if (can) menuRows.get(pickRow).performClick();
        }, 300);
        if (i.getBooleanExtra("closemenu", false)) main.post(this::closeMenu);
        if (i.getBooleanExtra("score_alert", false)) Ui.work(() -> {          // for checking: how an alert looks
            final List<Sports.Game> gs = Sports.load(getApplicationContext());
            if (!gs.isEmpty()) main.postDelayed(() -> scoreAlert(gs.get(0), "Score"), 1500);
        });
        final int section = i.getIntExtra("section", -1);
        final String find = i.getStringExtra("find");
        if (find != null) lastSearch = find;
        if (find != null || (section >= 0 && section <= 4)) {
            main.postDelayed(() -> {
                stack.clear();
                tab = find != null ? SEARCH : section + 1;
                current = this::tabs;
                rebuild();
            }, 600);
        }
    }

    /** Opened by a channel's tile on the home screen: once the player closes, so does this, back to the home screen. */
    private boolean tunedFromHome;

    @Override
    protected void onResume() {
        super.onResume();
        if (tunedFromHome && returning) {
            tunedFromHome = false;
            returning = false;
            finish();
            return;
        }
        if (current != null && root.getChildCount() > 0 && returning) rebuild();       // back from the player: progress has moved
        returning = false;
        fillScores();
        inFront = true;
        main.removeCallbacks(sportsWatch);
        main.postDelayed(sportsWatch, 3000);
    }

    @Override
    protected void onPause() {
        filling = false;
        inFront = false;
        main.removeCallbacks(sportsWatch);
        stopPreview();
        super.onPause();
    }

    private boolean returning;

    // ---- Sport: one watcher for the whole app (never over a video: the player is a screen of its own) ----------

    /** What each tracked game's alert last saw (`Sports.alertKey`), so a change can be told; the first look tells nothing. */
    private final java.util.Map<String, String> alertSeen = new java.util.HashMap<>();
    /** Between onResume and onPause. */
    private boolean inFront;
    private View scoreNote;
    /** Home's two places for games while Home is showing, and the Home they belong to. */
    private LinearLayout homeTrack, homeTeams, homeBig;
    private int homeGen = -1;

    /**
     * Every minute while a followed team's game is on (or about to start), else every five: fetches the games, tells
     * the tracked ones' changes in a small note, and keeps Home's Tracking and Your Teams rows current.
     */
    private final Runnable sportsWatch = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            final SharedPreferences p = Profiles.prefs(IptvActivity.this);
            if (!p.getBoolean("sport_on", true)) {
                main.postDelayed(this, 5 * 60_000L);
                return;
            }
            // One fetch at a time: a Home built (or a return) while one is under way asks again a little later.
            if (sportsBusy) {
                main.postDelayed(this, 5000);
                return;
            }
            sportsBusy = true;
            final Runnable again = this;
            // The big leagues and Formula 1 only for Home, where their row is.
            final boolean wantBig = tab == HOME && stack.isEmpty();
            final long[] next = {5 * 60_000L};
            Ui.work(() -> {
                List<Sports.Game> got;
                try {
                    got = Sports.load(getApplicationContext());
                } catch (Exception e) {
                    Log.w("Sports", "load failed: " + e);
                    got = null;
                }
                final List<Sports.Game> games = got;
                // The followed teams first (their alerts and rows never wait for the big leagues), then the last row.
                main.post(() -> {
                    if (isFinishing() || !inFront) return;
                    if (games != null) {
                        java.util.Set<String> tracked = Sports.trackedIds(p, games);
                        for (Sports.Game g : games) {
                            // Also a game past its listed start but not begun yet (a late kick-off), so its start is told.
                            if (g.live() || Sports.aboutToStart(g.state, g.start, System.currentTimeMillis())) next[0] = 60_000L;
                            // A game that was tracked stays watched until its end, so its Final is told.
                            if (!tracked.contains(g.id) && !(g.done() && alertSeen.containsKey(g.id))) {
                                alertSeen.remove(g.id);
                                continue;
                            }
                            String key = Sports.alertKey(g), was = alertSeen.put(g.id, key);
                            if (was != null && !was.equals(key)) scoreAlert(g, Sports.alertHead(was, key));
                        }
                        showGames(games, tracked);
                    }
                });
                List<Sports.Game> gotBig = null;
                if (wantBig) {
                    try {
                        gotBig = Sports.loadBig(getApplicationContext());
                    } catch (Exception e) {
                        Log.w("Sports", "big load failed: " + e);
                    }
                }
                final List<Sports.Game> big = gotBig;
                main.post(() -> {
                    sportsBusy = false;
                    if (isFinishing() || !inFront) return;          // left meanwhile: onResume starts it again
                    if (big != null) {
                        // A big-league game on now, with Home showing: its score on the last row a minute old at most
                        // (its board is read again only then).
                        if (tab == HOME && stack.isEmpty()) for (Sports.Game g : big) if (g.live()) next[0] = 60_000L;
                        showBig(big);
                    }
                    main.postDelayed(again, next[0]);
                });
            });
        }
    };

    /** A fetch of the games is under way (main thread only). */
    private boolean sportsBusy;

    /** A small note at the lower right for six seconds: "SCORE · Tennessee 21 – 14 Louisville · 2nd 4:12". */
    private void scoreAlert(Sports.Game g, String head) {
        if (scoreNote != null) root.removeView(scoreNote);
        LinearLayout n = new LinearLayout(this);
        n.setOrientation(LinearLayout.VERTICAL);
        n.setPadding(px(20), px(12), px(22), px(12));
        n.setBackground(Frost.panel(n, px(16)));
        TextView k = text((g.live() ? "\u25CF  " : "") + head.toUpperCase(Locale.US) + "   \u00B7   " + g.leagueName.toUpperCase(Locale.US), 10,
                g.live() ? LIVE_RED : 0xB3FFFFFF);
        k.setLetterSpacing(0.1f);
        n.addView(k);
        // The two teams with their logos, as on the game cards: [logo] Away 21 – 14 Home [logo].
        boolean scored = g.live() || g.done();
        LinearLayout m = new LinearLayout(this);
        m.setGravity(Gravity.CENTER_VERTICAL);
        m.setPadding(0, px(6), 0, 0);
        m.addView(teamMark(g.away, 22));
        TextView mid = text(scored ? g.away.name + "  " + g.away.score + "  \u2013  " + g.home.score + "  " + g.home.name
                : g.away.name + "  at  " + g.home.name, 16, 0xFFFFFFFF);
        mid.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mid.setPadding(px(10), 0, px(10), 0);
        m.addView(mid);
        m.addView(teamMark(g.home, 22));
        n.addView(m);
        TextView d = text(Sports.when(g) + (g.channel != null ? "   \u00B7   " + g.channel.name : !g.app.isEmpty() ? "   \u00B7   " + g.app : ""), 12, 0xB3FFFFFF);
        d.setPadding(0, px(2), 0, 0);
        n.addView(d);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, px(40), px(30));
        root.addView(n, lp);
        scoreNote = n;
        n.setAlpha(0f);
        n.setTranslationX(px(30));
        n.animate().alpha(1f).translationX(0f).setDuration(Ui.REVEAL_MS).start();
        main.postDelayed(() -> {
            if (scoreNote == n) n.animate().alpha(0f).setDuration(Ui.REVEAL_MS).withEndAction(() -> root.removeView(n)).start();
        }, 6000);
    }

    /** Every half second while lists are being fetched: how far it has got, and a redraw when it finishes. */
    private boolean wasBusy;
    /** The lists finished while a drop-down was open: drawn again once it closes (the old rows point at deleted ones). */
    private boolean redrawDue;
    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            if (statusLine != null) statusLine.setText(Xtream.busy ? Xtream.status : "");
            if (statusBar != null) {
                ((View) statusBar.getParent()).setVisibility(Xtream.busy ? View.VISIBLE : View.GONE);
                LinearLayout.LayoutParams fl = (LinearLayout.LayoutParams) statusBar.getChildAt(0).getLayoutParams();
                fl.weight = Math.max(0.02f, Math.min(1f, Xtream.progress));
                statusBar.getChildAt(0).setLayoutParams(fl);
            }
            if (wasBusy && !Xtream.busy) {
                notice(Xtream.problem.isEmpty() ? "Your lists are up to date" : Xtream.problem);
                // Drawn again with the new lists, unless a drop-down is open or something is being typed.
                // A drop-down only puts it off until it closes; typing (the Search tab) keeps what is there.
                View f = root.findFocus();
                if (stack.isEmpty() && current != null && !(f instanceof EditText)) {
                    if (menuView == null) rebuild();
                    else redrawDue = true;
                }
            } else if (redrawDue && stack.isEmpty() && current != null && menuView == null && !(root.findFocus() instanceof EditText)) {
                rebuild();
            }
            wasBusy = Xtream.busy;
            main.postDelayed(this, 500);
        }
    };

    @Override
    protected void onDestroy() {
        UiAudit.detach(this);
        lookups.shutdownNow();
        pageReader.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---- the screen stack ------------------------------------------------------------------------------

    /** For each screen left by going deeper: what was selected on it, so Back returns to that very thing. */
    private final java.util.Map<Runnable, String> leftOn = new java.util.IdentityHashMap<>();

    /** A selected thing's identity on its screen: the words it shows (a card's name, a button's label). */
    private static String identity(View v) {
        if (v == null) return null;
        StringBuilder b = new StringBuilder();
        collectWords(v, b);
        return b.length() == 0 ? null : b.toString();
    }

    private static void collectWords(View v, StringBuilder b) {
        if (b.length() > 120) return;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) b.append(t).append('|');
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectWords(g.getChildAt(i), b);
        }
    }

    /** Finds the focusable thing on screen that shows these words. */
    private View findIdentity(View in, String want) {
        if (in == null || want == null || in.getVisibility() != View.VISIBLE) return null;
        if (in.isFocusable() && want.equals(identity(in))) return in;
        if (in instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) in;
            for (int i = 0; i < g.getChildCount(); i++) {
                View got = findIdentity(g.getChildAt(i), want);
                if (got != null) return got;
            }
        }
        return null;
    }

    /**
     * Back returns to exactly what was selected before going deeper. Screens such as Home fill in over a moment,
     * so this looks again a few times, and gives up as soon as the viewer has moved the selector themselves.
     */
    private void returnTo(final String want) {
        if (want == null) return;
        final int mine = gen;
        final boolean[] done = {false};
        for (long wait : new long[]{0, 120, 300, 600, 1000, 1600, 2400}) {
            main.postDelayed(() -> {
                if (done[0] || mine != gen) return;
                View now = root.findFocus();
                if (now != null && want.equals(identity(now))) {
                    done[0] = true;
                    return;
                }
                // Only where the screen put the selector by itself (its first thing, the menu bubble, nowhere):
                // anything else means the viewer has moved on, and is left alone.
                if (now != null && now != capsule && !"first".equals(now.getTag())) {
                    done[0] = true;
                    return;
                }
                View v = findIdentity(root, want);
                if (v != null) {
                    v.requestFocus();
                    done[0] = true;
                }
            }, wait);
        }
    }

    private void go(Runnable screen) {
        if (current != null) {
            stack.add(current);
            leftOn.put(current, identity(root.findFocus()));
        }
        current = screen;
        rebuild();
        arrive(1);
    }

    /**
     * A screen's entrance: it fades in while settling a short way, from the right when going deeper and from
     * the left when coming back, so a change of screen reads as a movement, not a cut.
     */
    private void arrive(int direction) {
        for (int i = 2; i < root.getChildCount(); i++) {              // everything above the picture and its shade
            View v = root.getChildAt(i);
            if ("stage".equals(v.getTag())) continue;
            v.setAlpha(0.25f);                // never fully gone: a change of screen should not blink
            v.setTranslationX(direction * px(28));
            v.animate().alpha(1f).translationX(0f).setDuration(Ui.MOVE_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                    .withEndAction(() -> Frost.refreshGlass(v)).start();
        }
    }

    private void rebuild() {
        redrawDue = false;
        gen++;
        if (menuView != null) {                  // a drop-down of the old screen must not keep taking the keys
            menuView = null;
            menuRows.clear();
        }
        menuBack = null;
        stopPreview();
        previewFrame = null;
        Transfer.stopWaiting();
        sectionBack = null;
        openSort = openFilter = openCategory = openVersion = null;
        titleFill = null;
        titleEpisodes = null;
        titleWide = null;
        heads.clear();
        root.removeAllViews();
        noticeView = null;
        statusLine = null;
        statusBar = null;
        content = null;
        capsule = null;
        navView = null;
        addBackdrop();
        current.run();
        View first = root.findViewWithTag("first");
        if (first != null) first.requestFocus();
        // A screen whose list fills in a moment later: the capsule holds the selection until it has.
        if (root.findFocus() == null && capsule != null) focusFirstSoon();
    }

    /** The home screen's picture, blurred, under a shade deep enough that any wallpaper stays quiet behind text. */
    private void addBackdrop() {
        View picture = new View(this);
        try {
            picture.setBackground(Frost.page(picture));
        } catch (Throwable ignored) {
        }
        root.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shade.setBackgroundColor(0x4D06060A);
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override
    public void onBackPressed() {
        if (menuView != null) {
            Runnable back = menuBack;
            closeMenu();
            if (back != null) back.run();
            return;
        }
        // Deep in a long page (a title, Home, Settings), Back first returns to its top.
        if (!stack.isEmpty() || tab == HOME || tab == SETTINGS || tab == SEARCH) {
            View scope = stack.isEmpty() && content != null ? content : root;
            ScrollView sc = findScroll(scope);
            if (sc != null && sc.getScrollY() > px(80)) {
                sc.smoothScrollTo(0, 0);
                View first = scope.findViewWithTag("first");
                if (first != null) first.requestFocus();
                return;
            }
        }
        if (!stack.isEmpty()) {
            current = stack.remove(stack.size() - 1);
            backing = true;
            rebuild();
            backing = false;
            arrive(-1);
            returnTo(leftOn.remove(current));
            return;
        }
        if (sectionBack != null && sectionBack.getAsBoolean()) return;
        // On a screen's own level, Back opens the menu of screens; Back on the menu goes Home (see dispatchKeyEvent).
        if (navView == null && capsule != null && capsule.isAttachedToWindow()) openNav();
        else finish();
    }

    // ---- small pieces ----------------------------------------------------------------------------------

    private int px(float dp) {
        return (int) (dp * d);
    }

    private TextView text(String s, int sp, int color) {
        return Kit.text(this, s, sp, color);
    }

    private GradientDrawable shape(float radiusDp, int fill, int rim) {
        return Kit.shape(this, radiusDp, fill, rim);
    }

    private static final int INK = Ui.INK, INK_SOFT = Ui.INK_SOFT;

    /**
     * What is selected, as on an Apple TV: it turns white and its words turn dark, so there is never a doubt
     * where the selector is. Everything else stays quiet glass.
     *
     * The rule, kept in one place: every view given this background is remembered, and before each frame is
     * drawn (keepInk) each one still wearing it has all its words, marks and scores made dark, whatever set
     * their colours and whenever; each one that has lost it gets its own colours back. So no order of calls,
     * late arrival or repaint can leave light words on white.
     */
    private android.graphics.drawable.Drawable lit(View v, float radiusDp, int glow) {
        return Ui.select(v, radiusDp < 0 ? px(200) : px(radiusDp));
    }

    // ---- Apple TV pieces: the wide Play, round buttons, badges, faces, still cards, row headings --------------

    /** Time left in the short form Apple uses: 3m, 1h 12m. */
    static String shortLeft(long ms) {
        long min = Math.max(1, Math.round(ms / 60000.0));
        return min >= 60 ? min / 60 + "h" + (min % 60 == 0 ? "" : " " + min % 60 + "m") : min + "m";
    }

    /** The one wide button of a title: a play mark, how far along when begun, and a few words. */
    private LinearLayout playButton(String label, float done, final Runnable press) {
        final LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(px(22), 0, px(26), 0);
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(idle(b, -1));
        setPlay(b, label, done);
        b.setOnFocusChangeListener((v, f) -> {
            b.setBackground(f ? lit(b, -1, Ui.FOCUS) : idle(b, -1));
            b.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        b.setOnClickListener(v -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(46));
        lp.setMarginEnd(px(14));
        b.setLayoutParams(lp);
        return b;
    }

    /** Fills (or refills) the wide Play button's mark, line and words. */
    private void setPlay(LinearLayout b, String label, float done) {
        b.removeAllViews();
        ImageView mark = new ImageView(this);
        mark.setImageDrawable(new Glyph(Glyph.PLAY, 0xFFFFFFFF));
        b.addView(mark, new LinearLayout.LayoutParams(px(18), px(18)));
        if (done > 0f) {
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(px(34), px(4));
            ll.setMarginStart(px(8));
            b.addView(new Line(this, done), ll);
        }
        TextView t = text(label, 15, 0xFFFFFFFF);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setSingleLine(true);
        t.setPadding(px(10), 0, 0, 0);
        b.addView(t);
        if (b.getBackground() instanceof Ui.Lit) Ui.ink(b);
    }

    /** A round button with a drawn mark; its name shows in `hint` while it is selected. */
    private FrameLayout roundButton(int glyph, String name, final TextView hint, final Runnable press) {
        final FrameLayout b = new FrameLayout(this);
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(idle(b, -1));
        ImageView im = new ImageView(this);
        b.addView(im, new FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER));
        setRound(b, glyph, name, hint);
        b.setOnFocusChangeListener((v, f) -> {
            b.setBackground(f ? lit(b, -1, Ui.FOCUS) : idle(b, -1));
            b.animate().scaleX(f ? 1.1f : 1f).scaleY(f ? 1.1f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (hint == null) return;
            if (f) hint.setText(b.getContentDescription());
            else if (TextUtils.equals(hint.getText(), b.getContentDescription())) hint.setText(" ");
        });
        b.setOnClickListener(v -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(46), px(46));
        lp.setMarginEnd(px(12));
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * A round button with its name always written under it (so the marks are seen and used): returns the
     * column to put in a row. The circle inside is what is selected.
     */
    private LinearLayout captioned(final FrameLayout b) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        b.setLayoutParams(new LinearLayout.LayoutParams(px(46), px(46)));
        col.addView(b);
        final TextView caption = text(String.valueOf(b.getContentDescription()), 11, 0x99FFFFFF);
        caption.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);              // never wider than its column
        caption.setPadding(0, px(7), 0, 0);
        col.addView(caption, new LinearLayout.LayoutParams(px(70), -2));
        b.setTag(R.id.label, caption);
        final View.OnFocusChangeListener was = b.getOnFocusChangeListener();
        b.setOnFocusChangeListener((v, f) -> {
            if (was != null) was.onFocusChange(v, f);
            caption.setTextColor(f ? 0xFFFFFFFF : 0x99FFFFFF);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(px(4));
        col.setLayoutParams(lp);
        return col;
    }

    /** Changes a round button's mark and name (a heart filling in, a plus turning into a tick). */
    private void setRound(FrameLayout b, int glyph, String name, TextView hint) {
        if (b == null) return;
        Object cap = b.getTag(R.id.label);
        if (cap instanceof TextView) ((TextView) cap).setText(name);
        ImageView im = (ImageView) b.getChildAt(0);
        im.setImageDrawable(new Glyph(glyph, 0xFFFFFFFF));
        im.clearColorFilter();
        im.setTag(R.id.shine, null);                     // the selected look colours the new mark again
        if (b.getBackground() instanceof Ui.Lit) Ui.ink(b);
        boolean showing = hint != null && TextUtils.equals(hint.getText(), b.getContentDescription());
        b.setContentDescription(name);
        if (showing && b.isFocused()) hint.setText(name);
    }

    /** A person as a round face with their initials, their name under it, and a second line (Director). */
    private View personCircle(String who, String role, final Runnable press) {
        final LinearLayout v = Kit.face(this, who, role);
        final View ring = v.getChildAt(0);
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((x, f) -> {
            ring.setBackground(f ? lit(ring, -1, Ui.FOCUS) : null);      // a white ring round the face
            ring.animate().scaleX(f ? 1.1f : 1f).scaleY(f ? 1.1f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        v.setOnClickListener(x -> press.run());
        return v;
    }

    /** The series whose episodes are on the page, so its name can be taken off the front of each episode's name. */
    private String seriesName = "";


    /** Row headings, each with the row it names: white while the selector is in that row, grey otherwise. */
    private final List<View[]> heads = new ArrayList<>();

    private TextView rowHeading(String words) {
        TextView h = text(words, 17, 0x80FFFFFF);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        h.setPadding(0, px(22), 0, px(6));
        return h;
    }

    private void head(View heading, View row) {
        heads.add(new View[]{heading, row});
        shadeHeads();
    }

    private void shadeHeads() {
        View f = root == null ? null : root.findFocus();
        for (View[] h : heads) {
            boolean in = f != null && (f == h[1] || within(f, h[1]));
            ((TextView) h[0]).setTextColor(in ? 0xFFFFFFFF : 0x80FFFFFF);
        }
    }

    /** The same glass at rest: clear, a little milky, with a fine rim. */
    private android.graphics.drawable.Drawable idle(View v, float radiusDp) {
        // Neutral smoked glass: a little lighter at the top where light falls on it, a fine bright rim. It takes
        // no colour from the wallpaper, so a button reads the same on any picture.
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x30FFFFFF, 0x1CFFFFFF});
        g.setCornerRadius(radiusDp < 0 ? px(200) : px(radiusDp));
        g.setStroke(Math.max(1, px(0.75f)), 0x3DFFFFFF);
        return g;
    }

    // ---- Live TV: a preview, with sound, of the channel the selector rests on ---------------------------------

    private androidx.media3.exoplayer.ExoPlayer preview;
    private FrameLayout previewFrame;
    private android.view.TextureView previewPicture;
    private TextView previewSay;
    /** The list the preview belongs to: while the selector is in it, the preview may run. */
    private View previewKeep;
    private Xtream.Item previewFor;
    private final Runnable previewStart = this::startPreview;
    private final Runnable previewGaveUp = () -> {
        previewSays("Not responding right now");
        if (previewFor != null) markDeadNow(previewFor);
    };

    /** A channel whose preview failed is marked in the list for the rest of the day. */
    private void markDeadNow(Xtream.Item x) {
        if (IptvStore.dead(this, x.id)) return;
        IptvStore.markDead(this, x.id, true);
        refreshChannelRow(x);
    }

    /** Redraws the list row of a channel (its mark changed). */
    private void refreshChannelRow(Xtream.Item x) {
        // The row is rewritten in place (no rebind), so the selector stays where it is.
        for (java.util.Map.Entry<TextView, Xtream.Item> e : rowNames.entrySet()) {
            if (e.getValue() == null || !e.getValue().id.equals(x.id) || !e.getKey().isAttachedToWindow()) continue;
            boolean dead = IptvStore.dead(this, x.id);
            e.getKey().setText(x.name + (IptvStore.favourite(this, x.key()) ? "   ♥" : "") + (dead ? "   \u00B7  not working today" : ""));
            e.getKey().setAlpha(dead ? 0.5f : 1f);
        }
    }

    /** Each channel row's name, with the channel it shows now, for rewriting one in place. */
    private final java.util.WeakHashMap<TextView, Xtream.Item> rowNames = new java.util.WeakHashMap<>();

    /** The box above the schedule where the preview shows: black, rounded, with a line of words over it. */
    private View previewBox() {
        previewFrame = new FrameLayout(this);
        previewFrame.setBackground(shape(14, 0xFF050507, 0x33FFFFFF));
        Kit.clip(previewFrame, px(14));
        previewPicture = new android.view.TextureView(this);
        previewPicture.setAlpha(0f);
        previewFrame.addView(previewPicture, new FrameLayout.LayoutParams(-1, -1));
        previewSay = text("Rest on a channel to see it", 12, 0x99FFFFFF);
        previewSay.setGravity(Gravity.CENTER);
        previewSay.setPadding(px(12), 0, px(12), 0);
        previewFrame.addView(previewSay, new FrameLayout.LayoutParams(-1, -1));
        return previewFrame;
    }

    /** The selector is on a channel: in a second, unless it moves on, the channel plays in the box. */
    private void previewSoon(Xtream.Item x) {
        if (previewFrame == null || !previewFrame.isAttachedToWindow()) return;
        previewKeep = (View) previewFrame.getParent().getParent();             // the whole section, list included
        main.removeCallbacks(previewStart);
        main.removeCallbacks(previewGaveUp);
        if (preview != null && previewFor != null && previewFor.id.equals(x.id)) return;
        releasePreview();
        previewFor = x;
        previewPicture.setAlpha(0f);
        previewSays("");
        main.postDelayed(previewStart, 1000);
    }

    private void startPreview() {
        if (previewFor == null || previewFrame == null || !previewFrame.isAttachedToWindow() || isFinishing()) return;
        previewSays("Tuning in…");
        androidx.media3.datasource.DefaultHttpDataSource.Factory http = new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true).setUserAgent("Mozilla/5.0 (Linux; Android 7.1) tvhome-iptv")
                .setConnectTimeoutMs(8000).setReadTimeoutMs(10000);
        preview = new androidx.media3.exoplayer.ExoPlayer.Builder(this)
                .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                        .setDataSourceFactory(new androidx.media3.datasource.DefaultDataSource.Factory(this, http))).build();
        preview.setVolume(0f);                   // with sound, faded in over a second once the picture shows
        preview.setVideoTextureView(previewPicture);
        final Xtream.Item x = previewFor;
        final boolean[] triedAlt = {false};
        preview.addListener(new androidx.media3.common.Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                main.removeCallbacks(previewGaveUp);
                previewSays("");
                previewPicture.animate().alpha(1f).setDuration(Ui.REVEAL_MS).start();
                if (IptvStore.dead(IptvActivity.this, x.id)) {        // it works again: the mark goes
                    IptvStore.markDead(IptvActivity.this, x.id, false);
                    refreshChannelRow(x);
                }
                final androidx.media3.exoplayer.ExoPlayer pv = preview;
                android.animation.ValueAnimator up = android.animation.ValueAnimator.ofFloat(0f, 0.7f).setDuration(1000);
                up.addUpdateListener(an -> {
                    if (preview == pv && pv != null) pv.setVolume((Float) an.getAnimatedValue());
                });
                up.start();
            }

            @Override
            public void onPlayerError(@NonNull androidx.media3.common.PlaybackException error) {
                if (preview == null || previewFor != x) return;
                String alt = Xtream.url(IptvActivity.this, x, true);
                if (!triedAlt[0] && alt != null && !alt.isEmpty()) {         // the other address the provider gives
                    triedAlt[0] = true;
                    preview.setMediaItem(androidx.media3.common.MediaItem.fromUri(alt));
                    preview.prepare();
                    return;
                }
                main.removeCallbacks(previewGaveUp);
                previewSays("Not working right now");
                markDeadNow(x);
            }
        });
        preview.setMediaItem(androidx.media3.common.MediaItem.fromUri(Xtream.url(this, x, false)));
        preview.prepare();
        preview.play();
        main.postDelayed(previewGaveUp, 8000);
    }

    private void previewSays(String words) {
        if (previewSay == null) return;
        previewSay.setText(words);
        previewSay.setVisibility(words.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void releasePreview() {
        main.removeCallbacks(previewGaveUp);
        if (preview != null) {
            preview.release();
            preview = null;
        }
    }

    /** Stops the preview and lets go of the provider's connection. */
    private void stopPreview() {
        main.removeCallbacks(previewStart);
        releasePreview();
        previewFor = null;
        if (previewPicture != null) previewPicture.setAlpha(0f);
        previewSays(previewFrame != null ? "Rest on a channel to see it" : "");
    }

    // ---- the shortcut line: what the Menu button does on the thing selected, shown small at the bottom -------

    /** What Menu does on each selectable thing that has a shortcut (a favourite, a removal), as words. */
    private final java.util.WeakHashMap<View, java.util.function.Supplier<String>> tips = new java.util.WeakHashMap<>();
    private LinearLayout tipView;
    private final Runnable tipAway = () -> {
        if (tipView != null) tipView.animate().alpha(0f).setDuration(400).start();
    };
    private TextView tipWords;

    /** `v` has a Menu shortcut, described by `words` (asked each time, so it can say Add or Remove). */
    private void tip(View v, java.util.function.Supplier<String> words) {
        tips.put(v, words);
        if (v.isFocused()) showTip(v);
    }

    /** Shows the shortcut of the thing selected, at the bottom right; hides it when that thing has none. */
    private void showTip(View now) {
        java.util.function.Supplier<String> w = now == null || menuView != null || navView != null ? null : tips.get(now);
        if (tipView == null) {
            if (w == null) return;
            tipView = new LinearLayout(this);
            tipView.setGravity(Gravity.CENTER_VERTICAL);
            tipView.setPadding(px(12), px(6), px(16), px(6));
            tipView.setBackground(shape(-1, 0xD91C1C22, 0x33FFFFFF));
            ImageView k = new ImageView(this);
            k.setImageDrawable(new Glyph(Glyph.KEY_MENU, 0xFFFFFFFF));
            tipView.addView(k, new LinearLayout.LayoutParams(px(18), px(18)));
            tipWords = text("", 12, 0xF2FFFFFF);
            tipWords.setPadding(px(8), 0, 0, 0);
            tipView.addView(tipWords);
            // Top centre, level with the menu bubble: empty on every page (at the bottom right it sat over Live
            // TV's schedule card; at the top right over Home's Language button). It fades after a few seconds,
            // so on a scrolled page it does not stay over the titles.
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.setMargins(0, px(26), 0, 0);
            ((FrameLayout) findViewById(android.R.id.content)).addView(tipView, lp);
            tipView.setAlpha(0f);
        }
        if (w != null) tipWords.setText(w.get());
        tipView.animate().cancel();
        tipView.animate().alpha(w == null ? 0f : 1f).setDuration(Ui.FOCUS_MS).start();
        main.removeCallbacks(tipAway);
        if (w != null) main.postDelayed(tipAway, 3000);
    }

    /** The category list at the left of the section in front (Live TV, Movies, Series), if one is showing. */
    private View sideList;

    /** The two overlap in height on the screen: they sit in the same row. Shared rule with Watch Next. */
    static boolean sameRow(View x, View y) {
        int[] a = new int[2], b = new int[2];
        x.getLocationOnScreen(a);
        y.getLocationOnScreen(b);
        return Math.min(a[1] + x.getHeight(), b[1] + y.getHeight()) > Math.max(a[1], b[1]);
    }

    private static boolean within(View v, View of) {
        for (android.view.ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) if (p == of) return true;
        return false;
    }

    /** Nothing in a row is cut at the row's padding: a selected button grows a little past it, and its rim must stay whole. */
    private static void free(View v) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        if (g.getClipToPadding()) g.setClipToPadding(false);
        for (int i = 0; i < g.getChildCount(); i++) free(g.getChildAt(i));
    }

    /**
     * A button: a quiet capsule of glass that fills with the theme's light and grows a touch when selected.
     */
    private TextView button(String label, Runnable press) {
        // A label that starts with the play mark gets it drawn, in the text's colour, so it sits level with the words.
        final boolean play = label.startsWith("\u25B6");
        final TextView b = text(play ? label.substring(1).trim() : label, 14, 0xFFFFFFFF);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(px(18), px(9), px(18), px(9));
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(idle(b, -1));
        final Glyph mark = play ? new Glyph(Glyph.PLAY, 0xFFFFFFFF) : null;
        if (mark != null) {
            mark.setBounds(0, 0, px(15), px(15));
            b.setCompoundDrawables(mark, null, null, null);
            b.setCompoundDrawablePadding(px(7));
        }
        b.setOnFocusChangeListener((v, f) -> {
            b.setBackground(f ? lit(b, -1, Ui.FOCUS) : idle(b, -1));
            b.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        b.setOnClickListener(v -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(px(12));
        b.setLayoutParams(lp);
        return b;
    }

    private TextView caption(String s) {
        TextView t = text(s, 12, 0xB8FFFFFF);
        t.setLetterSpacing(0.12f);
        return t;
    }

    /** A short message in a capsule near the bottom edge. */
    void notice(String message) {
        if (noticeView != null) root.removeView(noticeView);
        final TextView t = text(message, 13, 0xFFFFFFFF);
        t.setPadding(px(22), px(11), px(22), px(11));
        t.setBackground(Frost.panel(t, -1));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = px(30);
        root.addView(t, lp);
        noticeView = t;
        t.setAlpha(0f);
        t.setTranslationY(px(14));
        t.animate().alpha(1f).translationY(0f).setDuration(Ui.REVEAL_MS).start();
        main.postDelayed(() -> {
            if (noticeView == t) t.animate().alpha(0f).setDuration(Ui.REVEAL_MS).withEndAction(() -> root.removeView(t)).start();
        }, 3600);
    }

    // ---- drop-down menus -------------------------------------------------------------------------------

    /** Where Back leads from a menu opened out of another menu (a filter's choices): back to that menu. */
    private Runnable menuBack;
    /** The row of the Filter menu to stand on when it opens again after a choice. */
    private int filterRow = -1;
    private FrameLayout menuView;
    private final List<View> menuRows = new ArrayList<>();
    private int menuAt;
    private View menuFrom;

    /**
     * A drop-down: a short list over the screen's upper right, the current choice ticked. Up and Down move,
     * OK chooses, Back or Left closes without choosing.
     */
    private void menu(String heading, String[] options, int selected, final java.util.function.IntConsumer pick) {
        menu(heading, options, selected, null, pick);
    }

    /** The colour of something switched on (a filter in force): the system blue of Apple's dark interfaces, lightened to read as text. */
    private static final int ACCENT = 0xFF4DA3FF;
    /** The row that removes every filter, and its colour: the red Apple gives an action that takes things away. */
    private static final String CLEAR = "Clear all filters";
    private static final int REMOVE = 0xFFFF6961;

    /** As above; rows flagged in `marked` are drawn in the accent colour: the filters that are in force. */
    private void menu(String heading, String[] options, int selected, boolean[] marked, final java.util.function.IntConsumer pick) {
        closeMenu();
        menuBack = null;
        menuFrom = root.findFocus();
        menuView = new FrameLayout(this);
        menuView.setBackgroundColor(0x4D000000);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(10), px(14), px(10), px(12));
        panel.setBackground(new Behind(blurredScreen(), panel, px(20)));
        TextView h = caption(heading.toUpperCase(Locale.US));
        h.setPadding(px(12), 0, 0, px(8));
        panel.addView(h);
        final ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list);
        panel.addView(sc);
        menuRows.clear();
        for (int i = 0; i < options.length; i++) {
            final int at = i;
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(px(14), px(10), px(14), px(10));
            boolean on = marked != null && i < marked.length && marked[i], clear = CLEAR.equals(options[i]);
            boolean any = false;
            if (clear && marked != null) for (boolean m : marked) any |= m;
            // Clearing is red while there is something to clear, and quiet when there is not.
            TextView n = text((on ? "\u25CF   " : "") + options[i], 15, on ? ACCENT : clear ? (any ? REMOVE : 0x80FFFFFF) : 0xFFFFFFFF);
            n.setSingleLine(true);
            n.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(text(i == selected ? "\u2713" : "", 15, ACCENT));
            r.setOnClickListener(v -> {
                closeMenu();
                pick.accept(at);
            });
            list.addView(r);
            menuRows.add(r);
        }
        // The menu opens beside the button that opened it (below it, or above it when there is no room below).
        final android.graphics.Rect from = new android.graphics.Rect();
        boolean anchored = menuFrom != null && menuFrom.isAttachedToWindow() && root.getWidth() > 0;
        if (anchored) {
            from.set(0, 0, menuFrom.getWidth(), menuFrom.getHeight());
            root.offsetDescendantRectToMyCoords(menuFrom, from);
        }
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(px(330), -2, Gravity.TOP | Gravity.START);
        if (anchored) {
            pl.setMargins(Math.max(px(40), Math.min(root.getWidth() - px(370), from.left)), px(24), 0, px(24));
            panel.setVisibility(View.INVISIBLE);
            panel.post(() -> {
                int tall = panel.getHeight(), below = from.bottom + px(10);
                boolean down = below + tall <= root.getHeight() - px(24);
                panel.setY(down ? below : Math.max(px(24), from.top - px(10) - tall));
                panel.setPivotX(Math.min(panel.getWidth(), Math.max(0, from.centerX() - panel.getLeft())));
                panel.setPivotY(down ? 0 : tall);
                panel.setScaleX(0.94f);
                panel.setScaleY(0.94f);
                panel.setVisibility(View.VISIBLE);
                panel.animate().scaleX(1f).scaleY(1f).setDuration(Ui.MOVE_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
            });
        } else {
            pl.gravity = Gravity.TOP | Gravity.END;
            pl.setMargins(0, px(116), px(60), px(40));
        }
        menuView.addView(panel, pl);
        root.addView(menuView, new FrameLayout.LayoutParams(-1, -1));
        menuView.setAlpha(0f);
        menuView.animate().alpha(1f).setDuration(Ui.FOCUS_MS).start();
        menuAt = Math.max(0, Math.min(options.length - 1, selected));
        paintMenu();
        final View here = menuRows.isEmpty() ? null : menuRows.get(menuAt);
        if (here != null) sc.post(() -> sc.scrollTo(0, Math.max(0, here.getTop() - px(120))));
    }

    /** The screen as it is at this moment, small and blurred: what the glass of a drop-down shows behind it. */
    private android.graphics.Bitmap blurredScreen() {
        try {
            int w = root.getWidth() / 8, h = root.getHeight() / 8;
            if (w <= 0 || h <= 0) return null;
            android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(small);
            c.scale(1 / 8f, 1 / 8f);
            root.draw(c);
            return Frost.blur(small, 4, 2);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Smoked glass over a blurred picture of the screen, cut to a rounded shape, with a fine bright rim. */
    private final class Behind extends android.graphics.drawable.Drawable {
        private final android.graphics.Bitmap shot;
        private final View host;
        private final float r;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();
        private android.graphics.BitmapShader glass;

        Behind(android.graphics.Bitmap shot, View host, float r) {
            this.shot = shot;
            this.host = host;
            this.r = r;
        }

        @Override
        public void draw(@NonNull android.graphics.Canvas c) {
            box.set(getBounds());
            if (shot != null) {
                if (glass == null) {
                    int[] at = new int[2], base = new int[2];
                    host.getLocationInWindow(at);
                    root.getLocationInWindow(base);
                    glass = new android.graphics.BitmapShader(shot, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.setScale(8f, 8f);
                    m.postTranslate(base[0] - at[0], base[1] - at[1]);
                    glass.setLocalMatrix(m);
                }
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                p.setShader(glass);
                c.drawRoundRect(box, r, r, p);
                p.setShader(null);
            }
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(shot == null ? 0xF21A1A20 : 0x9E17171D);
            c.drawRoundRect(box, r, r, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(px(1));
            p.setColor(0x40FFFFFF);
            box.inset(px(0.5f), px(0.5f));
            c.drawRoundRect(box, r, r, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter f) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    private void paintMenu() {
        for (int i = 0; i < menuRows.size(); i++) {
            LinearLayout r = (LinearLayout) menuRows.get(i);
            boolean on = i == menuAt;
            r.setBackground(on ? lit(r, 12, Ui.FOCUS) : Kit.clear());
        }
    }

    private void closeMenu() {
        if (menuView == null) return;
        root.removeView(menuView);
        menuView = null;
        menuRows.clear();
        if (menuFrom != null && menuFrom.isAttachedToWindow()) menuFrom.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (navView != null && menuView == null) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK) {
                // Back on the menu goes to Home, and on Home just closes the menu: only the Home button leaves IPTV.
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    closeNav();
                    if (tab != HOME) {
                        main.removeCallbacksAndMessages(tabToken);
                        showTab(HOME);
                    }
                    focusFirstSoon();
                }
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                View f = root.findFocus();
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT || (f != null && !within(f, navView))) {
                    closeNav();
                    focusFirstSoon();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if ((k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_UP) && f != null
                        && android.view.FocusFinder.getInstance().findNextFocus((ViewGroup) navView, f,
                        k == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : View.FOCUS_UP) == null) return true;
            }
        }
        if (menuView == null && navView == null && e.getAction() == KeyEvent.ACTION_DOWN
                && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            // The rule shared with Watch Next: Left and Right keep to the row. Something further across but in
            // another row is not "to the right", so at the end of a row the key does nothing instead of throwing
            // the selector somewhere else on the screen. The one crossing allowed is a section's categories at
            // the left and its list beside them.
            View f = root.findFocus();
            if (f != null) {
                View next = f.focusSearch(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT);
                boolean sides = sideList != null && sideList.isAttachedToWindow() && (within(f, sideList) || within(next == null ? f : next, sideList));
                if (next != null && next != f && !sides && !sameRow(f, next)) return true;
            }
        }
        if (menuView == null) {
            boolean done = super.dispatchKeyEvent(e);
            if (!done && navView == null && e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP
                    && capsule != null && capsule.isAttachedToWindow() && stack.isEmpty()) {
                View f = root.findFocus();
                if (f != null && f != capsule && android.view.FocusFinder.getInstance().findNextFocus(root, f, View.FOCUS_UP) == null) {
                    capsule.requestFocus();
                    return true;
                }
            }
            return done;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int key = e.getKeyCode();
        if (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_DPAD_UP) {
            menuAt = Math.max(0, Math.min(menuRows.size() - 1, menuAt + (key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1)));
            paintMenu();
            View r = menuRows.get(menuAt);
            ScrollView sc = (ScrollView) r.getParent().getParent();
            if (r.getBottom() > sc.getScrollY() + sc.getHeight()) sc.scrollTo(0, r.getBottom() - sc.getHeight());
            else if (r.getTop() < sc.getScrollY()) sc.scrollTo(0, r.getTop());
        } else if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
            if (e.getRepeatCount() == 0 && !menuRows.isEmpty()) menuRows.get(menuAt).performClick();
        } else if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MENU) {
            if (e.getRepeatCount() == 0) {
                Runnable back = menuBack;
                closeMenu();
                if (back != null) back.run();              // out of a filter's choices: back to the Filter menu
            }
        }
        return true;
    }

    // ---- filters for a library's list ----------------------------------------------------------------

    /** What each library's list is narrowed to: quality, lowest rating, years, genre. Kept while the app is open. */
    private final int[] fQuality = new int[3], fRating = new int[3], fYears = new int[3];
    private final String[] fGenre = {"", "", ""};
    private static final String[] QUALITIES = {"Any quality", "4K", "Full HD", "HD", "No cinema-camera copies"};
    private static final String[] RATINGS = {"Any rating", "IMDb 6 and up", "IMDb 7 and up", "IMDb 8 and up", "Rotten Tomatoes 60% and up", "Rotten Tomatoes 80% and up"};
    private static final String[] YEARS = {"Any year", "This year and last", "2020s", "2010s", "2000s", "Before 2000"};

    /** The filters of one library as a condition for its list, with the values the condition needs. */
    private String filterSql(int kind, List<String> args) {
        List<String> parts = new ArrayList<>();
        if (kind != Xtream.LIVE) {
            String langs = Xtream.languageFilter(this);          // the Settings choice, or the one language picked for now
            if (!langs.isEmpty()) parts.add(langs);
        }
        String[] q = {"", "q=3", "q=2", "q=1", "q<>-1"};
        if (fQuality[kind] > 0) parts.add(q[fQuality[kind]]);
        // IMDb where it has been looked up, the provider's own rating where it has not yet; Rotten Tomatoes only where known.
        if (fRating[kind] >= 1 && fRating[kind] <= 3) parts.add(IptvDb.BEST_SCORE + ">=" + (5 + fRating[kind]));
        if (fRating[kind] >= 4) parts.add("CAST(NULLIF(m.tomato,'') AS INTEGER)>=" + (fRating[kind] == 4 ? 60 : 80));
        int now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        String[] y = {"", "year>=" + (now - 1), "year>=2020", "year BETWEEN 2010 AND 2019", "year BETWEEN 2000 AND 2009", "year>0 AND year<2000"};
        if (fYears[kind] > 0) parts.add(y[fYears[kind]]);
        if (!fGenre[kind].isEmpty()) {
            if (kind == Xtream.MOVIES) {
                // Films: the genres from the score lookups (the provider lists none for films).
                parts.add("m.genres LIKE ?");
                args.add("%" + fGenre[kind] + "%");
            } else {
                parts.add("genre LIKE ?");
                args.add("%" + fGenre[kind] + "%");
            }
        }
        return TextUtils.join(" AND ", parts);
    }

    /** The Language drop-down: the Settings choice, or one language for now. `then` runs after a change. */
    private void pickLanguage(final Runnable then) {
        final List<String[]> found = db.languages();
        String[] tongues = new String[found.size() + 1];
        List<String> usual = Xtream.chosen(this);
        tongues[0] = "As in Settings   \u00B7   " + (usual.isEmpty() ? "all languages" : capitalised(usual));
        int at = 0;
        for (int i = 0; i < found.size(); i++) {
            tongues[i + 1] = capitalised(java.util.Collections.singletonList(found.get(i)[0])) + " only";
            if (found.get(i)[0].equals(Xtream.quick(this))) at = i + 1;
        }
        menu("Language", tongues, at, c -> {
            Xtream.setQuick(this, c == 0 ? "" : found.get(c - 1)[0]);
            then.run();
        });
    }

    /** How many filters narrow one library's list right now. */
    private int filtersOn(int kind) {
        return (fQuality[kind] > 0 ? 1 : 0) + (fRating[kind] > 0 ? 1 : 0) + (fYears[kind] > 0 ? 1 : 0) + (fGenre[kind].isEmpty() ? 0 : 1)
                + (kind != Xtream.LIVE && !Xtream.quick(this).isEmpty() ? 1 : 0);
    }

    /** The filters in words, for the line above the list; empty when none is set. */
    private String filterWords(int kind) {
        List<String> parts = new ArrayList<>();
        if (fQuality[kind] > 0) parts.add(QUALITIES[fQuality[kind]]);
        if (fRating[kind] > 0) parts.add(RATINGS[fRating[kind]]);
        if (fYears[kind] > 0) parts.add(YEARS[fYears[kind]]);
        if (kind != Xtream.LIVE && !Xtream.quick(this).isEmpty()) parts.add(capitalised(java.util.Collections.singletonList(Xtream.quick(this))) + " only");
        if (!fGenre[kind].isEmpty()) parts.add(fGenre[kind]);
        return TextUtils.join(", ", parts);
    }

    /** A screen opened over the tabs: a large heading, a quiet note at the right, the body below. */
    private LinearLayout page(String heading, String note) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(64), px(40), px(64), 0);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.BOTTOM);
        TextView h = text(heading, 32, 0xFFFFFFFF);
        h.setSingleLine(true);
        h.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(h, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView n = text(note, 12, 0x99FFFFFF);
        n.setPadding(px(20), 0, 0, px(7));
        head.addView(n);
        col.addView(head);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        return col;
    }

    private LinearLayout scrolling(ViewGroup into, int topDp) {
        // The list is clipped to its own area (so it never runs over a heading), but that area reaches a little
        // past the column at both sides and the top, so a selected thing can grow and glow without being cut.
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        int spill = px(40);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(spill, px(topDp) + px(14), spill, px(60));
        scroll.addView(body);
        // A view is cut to its own box only when its parent clips its children. The window does that for the
        // scroller, while the things inside stay free to grow past their own boxes.
        FrameLayout window = new FrameLayout(this);
        window.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        if (into instanceof LinearLayout) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1f);
            lp.setMargins(-spill, -px(14), -spill, 0);
            into.addView(window, lp);
        } else {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
            lp.setMargins(-spill, -px(14), -spill, 0);
            into.addView(window, lp);
        }
        return body;
    }

    private void round(View v, final float radiusDp) {
        Kit.clip(v, px(radiusDp));
    }

    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private List<String> favourites(int kind) {
        List<String> out = new ArrayList<>();
        for (String k : Profiles.prefs(this).getString("iptv_fav", "").split(",")) if (k.startsWith(kind + ":")) out.add(k.substring(2));
        return out;
    }

    /** The categories the owner has hidden in one library (their ids). */
    private List<String> hidden(int kind) {
        List<String> out = new ArrayList<>();
        for (String k : Xtream.prefs(this).getString("hidden", "").split(",")) if (k.startsWith(kind + ":")) out.add(k.substring(2));
        return out;
    }

    // ---- OpenSubtitles: the viewer's own key and account, typed here -----------------------------------------

    /**
     * Where the viewer types their OpenSubtitles API key (from their profile on opensubtitles.com, API Consumers)
     * and, for more downloads a day, their username and password. Kept only on this TV; sent only to OpenSubtitles.
     */
    private void openSubsPage() {
        LinearLayout col = page("Subtitles from OpenSubtitles", "Back: done");
        TextView say = text("For films and episodes with no subtitles: Find subtitles in the player's options (Menu) looks them up on OpenSubtitles, "
                + "and asks before each download. Each person sets up their own: make an account at opensubtitles.com, create a key under "
                + "your profile, API Consumers, and type it here while your profile is the one watching. A free key gets "
                + OpenSubs.FREE_A_DAY + " downloads a day; a paid plan on OpenSubtitles gets more with the same key. "
                + "A subtitle is kept on this TV, so the same episode never counts twice.", 13, 0xD9FFFFFF);
        say.setLineSpacing(0f, 1.25f);
        say.setPadding(0, px(14), px(300), px(16));
        col.addView(say);
        final EditText key = field(OpenSubs.ready(this) ? "Your key is saved (type a new one to change it)" : "API key", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        key.setTag("first");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(520), px(48));
        lp.bottomMargin = px(10);
        col.addView(key, lp);
        final TextView state = text(OpenSubs.ready(this) ? OpenSubs.leftWords(this) : "", 13, 0xD9FFFFFF);
        LinearLayout acts = new LinearLayout(this);
        acts.setClipChildren(false);
        acts.setPadding(0, px(10), 0, px(14));
        acts.addView(button("Save and check", () -> {
            String k = key.getText().toString().trim();
            if (k.isEmpty() && !OpenSubs.ready(this)) {
                state.setText("Type the API key first.");
                return;
            }
            OpenSubs.saveTyped(this, k);
            key.setText("");
            key.setHint("Your key is saved (type a new one to change it)");
            state.setText("Checking with OpenSubtitles\u2026");
            Ui.work(() -> {
                final String said = OpenSubs.check(this);
                main.post(() -> state.setText(said));
            });
        }));
        acts.addView(button("Remove my key", () -> {
            OpenSubs.forget(this);
            key.setHint("API key");
            state.setText("Your key is gone from this TV.");
        }));
        col.addView(acts);
        col.addView(state);
        TextView tip = text("Typing is quicker with the Fire TV app on a phone: its keyboard appears when a box here is selected, and it can paste.", 12, 0x99FFFFFF);
        tip.setPadding(0, px(18), px(300), 0);
        col.addView(tip);
    }

    // ---- signing in ------------------------------------------------------------------------------------

    private void signIn() {
        LinearLayout col = page("IPTV", "");
        TextView say = text("Sign in with the details your IPTV provider gave you. They are kept only on this TV and sent only to your provider.", 15, 0xD9FFFFFF);
        say.setPadding(0, px(14), px(300), px(20));
        col.addView(say);
        final EditText server = field("Server address, for example http://example.com:8080", InputType.TYPE_TEXT_VARIATION_URI);
        final EditText user = field("Username", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText pass = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        server.setTag("first");
        for (EditText e : new EditText[]{server, user, pass}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(520), px(48));
            lp.bottomMargin = px(10);
            col.addView(e, lp);
        }
        final TextView problem = text("", 13, 0xFFFFB4A8);
        LinearLayout acts = new LinearLayout(this);
        acts.setClipChildren(false);
        acts.setPadding(0, px(10), 0, px(14));
        acts.addView(button("Sign in", () -> {
            problem.setTextColor(0xD9FFFFFF);
            problem.setText("Checking with your provider…");
            final String s = server.getText().toString(), u = user.getText().toString(), p = pass.getText().toString();
            Ui.work(() -> {
                final String wrong = Xtream.signIn(this, s, u, p);
                main.post(() -> {
                    if (wrong != null) {
                        problem.setTextColor(0xFFFFB4A8);
                        problem.setText(wrong);
                        return;
                    }
                    stack.clear();
                    current = null;
                    tab = HOME;
                    go(this::tabs);
                    fetchIfDue();
                });
            });
        }));
        // A TV in the same home that is already set up can hand everything over: nothing to type here.
        acts.addView(button("Receive from another TV", () -> go(this::receiveSetup)));
        col.addView(acts);
        col.addView(problem);
        TextView tip = text("Typing is quicker with the Fire TV app on a phone: its keyboard appears when a box here is selected, and it can paste.", 12, 0x99FFFFFF);
        tip.setPadding(0, px(18), px(300), 0);
        col.addView(tip);
    }

    private EditText field(String hint, int type) {
        final EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0x80FFFFFF);
        e.setTextColor(0xFFFFFFFF);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setPadding(px(18), 0, px(18), 0);
        e.setBackground(shape(14, 0x33000000, 0x33FFFFFF));
        e.setOnFocusChangeListener((v, f) -> e.setBackground(shape(14, f ? 0x4D000000 : 0x33000000, f ? 0xF2FFFFFF : 0x33FFFFFF)));
        return e;
    }

    // ---- the tabs --------------------------------------------------------------------------------------

    /**
     * The top of every main screen: the four libraries in one strip of glass at the centre, Search in a capsule
     * of its own beside them, and at the far right who is watching, which opens Settings.
     */
    /** The capsule at the top left that names the screen; OK on it opens the menu of screens (as the Apple TV app does). */
    private LinearLayout capsule;
    private TextView capName;
    private ImageView capIcon;
    private View navView;
    private static final int[] TAB_GLYPH = {Glyph.HOME, Glyph.TV, Glyph.FILM, Glyph.STACK, Glyph.SEARCH, Glyph.GEAR};

    private void tabs() {
        final LinearLayout cap = new LinearLayout(this);
        cap.setGravity(Gravity.CENTER_VERTICAL);
        cap.setPadding(px(10), px(6), px(18), px(6));
        cap.setFocusable(true);
        cap.setClickable(true);
        TextView chev = text("‹", 16, 0x99FFFFFF);
        chev.setPadding(0, 0, px(8), px(2));
        cap.addView(chev);
        ImageView ic = new ImageView(this);
        cap.addView(ic, new LinearLayout.LayoutParams(px(16), px(16)));
        TextView name = text(TABS[tab], 14, 0xFFFFFFFF);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setPadding(px(8), 0, 0, 0);
        cap.addView(name);
        capsule = cap;
        capName = name;
        capIcon = ic;
        cap.setBackground(idle(cap, -1));
        cap.setOnFocusChangeListener((v, f) -> {
            if (f) cap.animate().alpha(1f).setDuration(Ui.FOCUS_MS).start();
            cap.setBackground(f ? lit(cap, -1, Ui.FOCUS) : idle(cap, -1));
            cap.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        cap.setOnClickListener(v -> openNav());
        for (int i = 0; i < tabButtons.length; i++) tabButtons[i] = cap;
        paintTab(tab);

        // While the lists are being fetched: which one, and a bar showing how far it has got (top, beside the
        // menu bubble, clear of the Menu shortcut line in the centre).
        LinearLayout statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setPadding(px(12), px(8), px(12), px(9));
        statusBox.setBackground(shape(12, 0xD9101016, 0x26FFFFFF));
        statusLine = text(Xtream.busy ? Xtream.status : "", 12, 0xE6FFFFFF);
        statusBox.addView(statusLine);
        statusBar = (LinearLayout) progress(Xtream.progress);
        LinearLayout.LayoutParams pbl = new LinearLayout.LayoutParams(px(180), px(4));
        pbl.topMargin = px(6);
        statusBox.addView(statusBar, pbl);
        statusBox.setVisibility(Xtream.busy ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        sl.setMargins(px(200), px(20), 0, 0);
        root.addView(statusBox, sl);
        content = new FrameLayout(this);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -1);
        cl.topMargin = tab == HOME ? 0 : px(84);
        root.addView(content, cl);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tl.setMargins(px(40), px(22), 0, 0);
        root.addView(cap, tl);                       // over the screen, so Home's picture runs under it
        fill();
    }

    /** The capsule names the screen now showing. */
    private void paintTab(int ignored) {
        if (capsule == null) return;
        capName.setText(TABS[tab]);
        capIcon.setImageDrawable(new Glyph(TAB_GLYPH[tab], 0xFFFFFFFF));
        capIcon.clearColorFilter();
        capIcon.setTag(R.id.shine, null);
        if (capsule.getBackground() instanceof Ui.Lit) Ui.ink(capsule);
    }

    /** The menu of screens: who is watching and the time at its top, then Search, Home, Live TV, Movies, Series, Settings. */
    private void openNav() {
        if (navView != null || capsule == null) return;
        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(10), px(12), px(10), px(12));
        panel.setBackground(shape(22, 0xFC1E1E24, 0x33FFFFFF));
        panel.setElevation(px(16));
        LinearLayout me = new LinearLayout(this);
        me.setGravity(Gravity.CENTER_VERTICAL);
        me.setPadding(px(8), 0, px(8), px(12));
        String[] who = {"", "", "", ""};
        try {
            who = Profiles.current(this);
        } catch (Throwable ignored) {
        }
        int res = who[3].isEmpty() ? 0 : getResources().getIdentifier(who[3], "drawable", getPackageName());
        if (res != 0) {
            ImageView face = new ImageView(this);
            face.setImageResource(res);
            face.setScaleType(ImageView.ScaleType.CENTER_CROP);
            round(face, 15);
            me.addView(face, new LinearLayout.LayoutParams(px(30), px(30)));
        } else {
            TextView letter = text(who[1].isEmpty() ? "?" : who[1].substring(0, 1), 14, 0xFFFFFFFF);
            letter.setGravity(Gravity.CENTER);
            letter.setBackground(shape(-1, 0xFF5E5CE6, 0));
            me.addView(letter, new LinearLayout.LayoutParams(px(30), px(30)));
        }
        TextView n = text(who[1], 13, 0xFFFFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setPadding(px(10), 0, px(8), 0);
        me.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        me.addView(text(new java.text.SimpleDateFormat("h:mm a", Locale.US).format(new java.util.Date()), 12, 0x99FFFFFF));
        panel.addView(me);
        View here = null;
        for (final int at : new int[]{SEARCH, HOME, 1, 2, 3, SETTINGS}) {
            final LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(px(12), px(9), px(16), px(9));
            r.setFocusable(true);
            r.setClickable(true);
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(new Glyph(TAB_GLYPH[at], 0xFFFFFFFF));
            r.addView(ic, new LinearLayout.LayoutParams(px(17), px(17)));
            TextView t = text(TABS[at], 14, 0xFFFFFFFF);
            t.setPadding(px(12), 0, 0, 0);
            r.addView(t);
            final boolean current = at == tab;
            r.setBackground(current ? shape(-1, 0x2EFFFFFF, 0) : Kit.clear());
            r.setOnFocusChangeListener((v, f) -> r.setBackground(f ? lit(r, -1, Ui.FOCUS) : current ? shape(-1, 0x2EFFFFFF, 0) : Kit.clear()));
            r.setOnClickListener(v -> {
                closeNav();
                if (at != tab) {
                    main.removeCallbacksAndMessages(tabToken);
                    showTab(at);
                }
                focusFirstSoon();
            });
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.bottomMargin = px(2);
            panel.addView(r, rl);
            if (current) here = r;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(232), -2, Gravity.TOP | Gravity.START);
        lp.setMargins(px(26), px(14), 0, 0);
        root.addView(panel, lp);
        navView = panel;
        panel.setPivotX(0f);
        panel.setPivotY(0f);
        panel.setAlpha(0f);
        panel.setScaleX(0.94f);
        panel.setScaleY(0.94f);
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Ui.REVEAL_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
        (here != null ? here : panel.getChildAt(1)).requestFocus();
    }

    private void closeNav() {
        if (navView == null) return;
        root.removeView(navView);
        navView = null;
    }

    /** After choosing a screen: the selector goes to its first thing once it is there (Home fills in a moment later). */
    private void focusFirstSoon() {
        if (capsule != null) capsule.requestFocus();
        final int mine = gen;
        for (long wait : new long[]{0, 250, 600, 1200, 2000, 3200, 4800}) {
            main.postDelayed(() -> {
                if (mine != gen && wait > 0 && gen - mine > 1) return;
                View f = root.findFocus();
                if (f != null && f != capsule) return;
                View first = content == null ? null : content.findViewWithTag("first");
                if (first != null) first.requestFocus();
            }, wait);
        }
    }

    private void showTab(int at) {
        if (tab == at || content == null) return;
        int was = tab;
        tab = at;
        paintTab(at);
        gen++;
        content.removeAllViews();
        fill();
        // The new tab slides in from the side it lies on.
        content.setAlpha(0.25f);
        content.setTranslationX((at > was ? 1 : -1) * px(36));
        final View moved = content;
        content.animate().alpha(1f).translationX(0f).setDuration(Ui.MOVE_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                .withEndAction(() -> Frost.refreshGlass(moved)).start();
    }

    private void fill() {
        heads.clear();
        if (content != null && content.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams cl = (FrameLayout.LayoutParams) content.getLayoutParams();
            int want = tab == HOME ? 0 : px(84);          // Home's picture runs to the top; the other screens start under the capsule
            if (cl.topMargin != want) {
                cl.topMargin = want;
                content.setLayoutParams(cl);
            }
        }
        sectionBack = null;
        openSort = openFilter = openCategory = openVersion = null;
        if (tab == HOME) homeTab();
        else if (tab == SEARCH) searchTab();
        else if (tab == SETTINGS) settingsTab();
        else sectionTab(tab - 1);
    }

    private void empty(String say, String act, Runnable press) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(64), px(40), px(300), 0);
        col.setClipChildren(false);
        TextView t = text(say, 16, 0xE6FFFFFF);
        t.setLineSpacing(0f, 1.3f);
        col.addView(t);
        if (act != null) {
            LinearLayout acts = new LinearLayout(this);
            acts.setClipChildren(false);
            acts.setPadding(0, px(18), 0, 0);
            acts.addView(button(act, press));
            col.addView(acts);
        }
        content.addView(col);
    }

    // ---- Home ------------------------------------------------------------------------------------------

    private void homeTab() {
        final int mine = gen;
        if (db.count(0) + db.count(1) + db.count(2) == 0) {
            empty(Xtream.busy ? "Getting your library from your provider. This happens once; after that the app opens at once.\n\n" + Xtream.status
                    : "Your lists have not been fetched yet.", Xtream.busy ? null : "Fetch them now", () -> {
                Xtream.refresh(this, false, null);
                rebuild();
            });
            if (Xtream.busy) main.postDelayed(() -> {
                if (mine == gen && tab == HOME && stack.isEmpty() && content != null) {
                    content.removeAllViews();
                    homeTab();
                }
            }, 1000);
            return;
        }
        final LinearLayout body = scrolling(content, 6);
        // The capsule belongs to the top of Home: it fades while the rows are scrolled up under it.
        ((ScrollView) body.getParent()).setOnScrollChangeListener((v, sx, sy, ox, oy) -> {
            if (capsule == null) return;
            float want = sy > px(40) ? 0f : 1f;
            if (capsule.getAlpha() != want && !capsule.isFocused()) capsule.animate().alpha(want).setDuration(Ui.FOCUS_MS).start();
        });
        Ui.work(() -> {
            final List<IptvStore.Seen> going = IptvStore.unfinished(this, 10);
            final List<Xtream.Item> goingItems = new ArrayList<>();
            // A title the provider no longer lists is left out of the row (it comes back if the provider adds it again).
            for (java.util.Iterator<IptvStore.Seen> it = going.iterator(); it.hasNext(); ) {
                Xtream.Item x = db.byKey(it.next().itemKey);
                if (x == null) it.remove();
                else goingItems.add(x);
            }
            final List<Xtream.Item> favs = new ArrayList<>(), channels = new ArrayList<>();
            for (String key : Profiles.prefs(this).getString("iptv_fav", "").split(",")) {
                Xtream.Item x = key.isEmpty() ? null : db.byKey(key);
                if (x == null) continue;
                if (x.kind == Xtream.LIVE) {
                    if (channels.size() < 60) channels.add(x);        // all of them, within reason
                } else if (favs.size() < 16) favs.add(x);
            }
            // Channels not working today go to the end of the row (a stable sort: the rest keep their order).
            final java.util.Set<String> deadNow = new java.util.HashSet<>(IptvStore.deadToday(this));
            java.util.Collections.sort(channels, (x, y) -> Boolean.compare(deadNow.contains(x.id), deadNow.contains(y.id)));
            final String langs = Xtream.languageFilter(this), rank = Xtream.rank(this);
            final List<Xtream.Item> films = db.recent(Xtream.MOVIES, 18, hidden(Xtream.MOVIES), langs, rank), shows = db.recent(Xtream.SERIES, 18, hidden(Xtream.SERIES), langs, rank);
            // From the home screen's Watch Next: its watchlist and its recommendations, where this account has the title.
            Charts.load(Profiles.prefs(this));            // the home screen's own lists, if it has not loaded them in this run
            final List<Xtream.Item> saved = matched(Library.list(Profiles.prefs(this), Library.WATCHLIST), 16), picks = playable(Charts.picks(), 16),
                    pickFilms = playable(Charts.picksOf(false), 20), pickShows = playable(Charts.picksOf(true), 20),
                    followed = playable(Charts.cached(Charts.PEOPLE), 16);
            final List<Xtream.Item> topFilms = playable(Charts.top(Profiles.prefs(this), "top_movies"), 10),
                    topShows = playable(Charts.top(Profiles.prefs(this), "top_series"), 10);
            // The picture at the top: recommendations this account has, else the newest films.
            final List<Object[]> heroes = new ArrayList<>();
            List<String[]> pk = Library.unwatched(Profiles.prefs(this), Charts.picks());
            if (pk != null) for (String[] t : pk) {
                if (heroes.size() >= 6) break;
                try {
                    List<Xtream.Item> have = db.matches(t[0], t[1], t[3].startsWith("ts"), rank);
                    if (!have.isEmpty()) heroes.add(new Object[]{have.get(0), t, "Recommended for you"});
                } catch (Exception ignored) {
                }
            }
            for (Xtream.Item f : films) {
                if (heroes.size() >= 5) break;
                heroes.add(new Object[]{f, null, "New on your provider"});
            }
            main.post(() -> {
                if (mine != gen) return;
                boolean first = true;
                FrameLayout heroFrame = null;
                if (!heroes.isEmpty()) {
                    heroFrame = homeHero(body, heroes, mine);
                    first = false;
                }
                // Which language the rows are in: the Settings choice, or one picked here for now.
                LinearLayout pick = new LinearLayout(this);
                pick.setGravity(Gravity.END);
                pick.setClipChildren(false);
                pick.setPadding(0, 0, px(60), 0);
                String now = Xtream.quick(this);
                List<String> usual = Xtream.chosen(this);
                TextView lang = button("Language   \u00B7   " + (!now.isEmpty() ? capitalised(java.util.Collections.singletonList(now)) + " only"
                        : usual.isEmpty() ? "All" : capitalised(usual)) + "   \u25BE", () -> pickLanguage(() -> {
                    wantFocus = "Language";
                    refill();
                }));
                lang.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                lang.setPadding(px(14), px(6), px(14), px(6));
                pick.addView(lang);
                if (heroFrame != null) {
                    // Over the picture, at the top right, level with the capsule. Its words carry a soft dark shadow,
                    // so they read over a bright banner too.
                    pick.setPadding(0, 0, 0, 0);
                    lang.setShadowLayer(px(4), 0, 0, 0xE6000000);
                    FrameLayout.LayoutParams pl2 = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
                    pl2.setMargins(0, px(42), px(60), 0);
                    heroFrame.addView(pick, pl2);
                } else {
                    body.addView(pick);
                    ((LinearLayout.LayoutParams) pick.getLayoutParams()).bottomMargin = -px(30);       // it shares the first heading's line
                }
                // A game the viewer chose to track sits at the top; the followed teams' games at the end of Home.
                // Both arrive after the rest of Home, from the network.
                final LinearLayout trackBox = new LinearLayout(this), teamsBox = new LinearLayout(this), bigBox = new LinearLayout(this);
                trackBox.setOrientation(LinearLayout.VERTICAL);
                trackBox.setClipChildren(false);
                teamsBox.setOrientation(LinearLayout.VERTICAL);
                teamsBox.setClipChildren(false);
                bigBox.setOrientation(LinearLayout.VERTICAL);
                bigBox.setClipChildren(false);
                body.addView(trackBox);
                if (!going.isEmpty()) {
                    LinearLayout row = strip(body, "Continue Watching");
                    for (int i = 0; i < going.size(); i++) {
                        final IptvStore.Seen s = going.get(i);
                        final Xtream.Item x = goingItems.get(i);
                        boolean upNext = s.pos == IptvStore.UP_NEXT;
                        View card = Kit.stillCard(this, s.name, upNext ? upNextLine(s.sub) : episodeLine(s.sub, s.dur - s.pos), s.icon,
                                !upNext && s.dur > 0 ? s.pos / (float) s.dur : 0f, () -> {
                            if (x == null) notice("That title is not in your lists right now");
                            else go(() -> title(x));
                        });
                        if (first) {
                            card.setTag("first");
                            first = false;
                        }
                        // Menu on a card offers to take that title out of the row.
                        tip(card, () -> "Remove from Continue Watching");
                        card.setOnKeyListener((v, code, e) -> {
                            if (code != KeyEvent.KEYCODE_MENU) return false;
                            if (e.getAction() == KeyEvent.ACTION_UP)
                                menu(s.name, new String[]{"Remove from Continue Watching"}, 0, c -> {
                                    IptvStore.forgetTitle(this, s.itemKey);
                                    notice(s.name + " removed from Continue Watching");
                                    rebuild();
                                });
                            return true;
                        });
                        row.addView(card);
                    }
                }
                if (!channels.isEmpty()) {
                    LinearLayout row = strip(body, "Favourite Channels");
                    for (final Xtream.Item x : channels) {
                        View card = wide(x.name, "Channel " + x.num, x.icon, 0f, () -> activate(x, channels));
                        favouriteOnMenu(card, x, null);
                        if (first) {
                            card.setTag("first");
                            first = false;
                        }
                        row.addView(card);
                    }
                }
                // Each row ends in See all: the whole list as a grid, or for the new arrivals the library itself, newest first.
                final java.util.concurrent.Callable<List<Xtream.Item>> allSaved = () -> matched(Library.list(Profiles.prefs(this), Library.WATCHLIST), 200);
                final java.util.concurrent.Callable<List<Xtream.Item>> allFavs = () -> {
                    List<Xtream.Item> out = new ArrayList<>();
                    for (String key : Profiles.prefs(this).getString("iptv_fav", "").split(",")) {
                        Xtream.Item x = key.isEmpty() || key.startsWith("0:") ? null : db.byKey(key);
                        if (x != null) out.add(x);
                    }
                    return out;
                };
                final java.util.concurrent.Callable<List<Xtream.Item>> allFollowed = () -> playable(Charts.cached(Charts.PEOPLE), 200);
                Object[][] rows = {{"Your Watchlist", saved, (Runnable) () -> go(() -> shelf("Your Watchlist", allSaved))},
                        {"Recommended Films", pickFilms, (Runnable) () -> go(() -> shelf("Recommended Films", () -> playable(Charts.picksOf(false), 200)))},
                        {"Recommended Series", pickShows, (Runnable) () -> go(() -> shelf("Recommended Series", () -> playable(Charts.picksOf(true), 200)))},
                        {"Top 10 Films", topFilms, null}, {"Top 10 Series", topShows, null},
                        {"From People You Follow", followed, (Runnable) () -> go(() -> shelf("From People You Follow", allFollowed))},
                        {"Favourites", favs, (Runnable) () -> go(() -> shelf("Favourites", allFavs))},
                        {"New Films", films, (Runnable) () -> newest(Xtream.MOVIES)}, {"New Series", shows, (Runnable) () -> newest(Xtream.SERIES)}};
                for (Object[] r : rows) {
                    @SuppressWarnings("unchecked") List<Xtream.Item> list = (List<Xtream.Item>) r[1];
                    if (list.isEmpty()) continue;
                    LinearLayout row = strip(body, (String) r[0]);
                    final Runnable all = (Runnable) r[2];
                    int rank10 = 0;
                    for (final Xtream.Item x : list) {
                        Cell c = posterCell(px(118));
                        bindPoster(c, x);
                        if (all == null && c.frame instanceof FrameLayout) {
                            // A Top 10 row: the place, large, at the top left of the poster.
                            TextView place = text(String.valueOf(++rank10), 34, 0xF2FFFFFF);
                            place.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
                            place.setShadowLayer(10f, 0f, 2f, 0xB3000000);
                            FrameLayout.LayoutParams ql = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                            ql.setMargins(px(8), 0, 0, 0);
                            ((FrameLayout) c.frame).addView(place, ql);
                        }
                        c.itemView.setOnClickListener(v -> activate(x, null));
                        if (first) {
                            c.itemView.setTag("first");
                            first = false;
                        }
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(130), -2);
                        lp.setMarginEnd(px(8));
                        row.addView(c.itemView, lp);
                    }
                    if (all != null && list.size() >= 6) row.addView(seeAll(all));
                }
                body.addView(teamsBox);
                body.addView(bigBox);           // the last row: every game of the big leagues, and Formula 1
                homeTrack = trackBox;
                homeTeams = teamsBox;
                homeBig = bigBox;
                bigShown = null;                // a new, empty row: built in full
                homeGen = mine;
                if (Profiles.prefs(this).getBoolean("sport_on", true)) {
                    if (lastGames != null) showGames(lastGames, Sports.trackedIds(Profiles.prefs(this), lastGames));
                    if (lastBig != null) showBig(lastBig);
                    main.post(sportsWatch);           // fresh scores now, then on its own timer
                }
                if (heroFrame != null) quickJumps(heroFrame, body);
                if (wantFocus != null) {
                    View again = findButton(content, wantFocus);
                    if (again != null) again.requestFocus();
                    wantFocus = null;
                }
            });
        });
    }

    // ---- Quick jumps: small circles on Home's picture that take the selector to a row ----------------------

    /** At the lower right of Home's picture: Continue Watching, the watchlist, films, series and Your Teams. */
    private void quickJumps(FrameLayout hero, final LinearLayout body) {
        String films = firstHeading(body, "Recommended Films", "Top 10 Films", "New Films");
        String series = firstHeading(body, "Recommended Series", "Top 10 Series", "New Series");
        // In the order of the rows on the page.
        Object[][] want = {{Glyph.PLAY, "Continue \u2193", "Continue Watching"}, {Glyph.TV, "Channels \u2193", "Favourite Channels"},
                {Glyph.PLUS, "Watchlist \u2193", "Your Watchlist"}, {Glyph.FILM, "Films \u2193", films}, {Glyph.STACK, "Series \u2193", series},
                {Glyph.STAR, "Teams \u2193", "Your Teams"}};
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        for (Object[] w : want) {
            final String heading = (String) w[2];
            if (heading == null || (!"Your Teams".equals(heading) && headingView(body, heading) == null)) continue;
            if ("Your Teams".equals(heading) && !Profiles.prefs(this).getBoolean("sport_on", true)) continue;
            FrameLayout b = roundButton((Integer) w[0], (String) w[1], null, () -> jumpTo(body, heading));
            LinearLayout col = captioned(b);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(px(62), -2);
            col.setLayoutParams(cl);
            row.addView(col);
        }
        if (row.getChildCount() == 0) return;
        // A label over the circles says what they are: shortcuts down the page, not things to play.
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setClipChildren(false);
        group.setClipToPadding(false);
        TextView label = text("JUMP TO", 10, 0xB3FFFFFF);
        label.setLetterSpacing(0.15f);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setPadding(px(10), 0, 0, px(8));
        label.setShadowLayer(px(4), 0, 0, 0xE6000000);
        group.addView(label);
        group.addView(row);
        FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        rl.setMargins(0, 0, px(52), px(22));
        hero.addView(group, rl);
        // Right from the last of the picture's own buttons goes to the first circle (not up to Language).
        final View firstCircle = firstFocusable(row);
        final FrameLayout h = hero;
        main.postDelayed(() -> {
            if (firstCircle == null || !firstCircle.isAttachedToWindow()) return;
            int[] c = new int[2];
            firstCircle.getLocationOnScreen(c);
            int mid = c[1] + firstCircle.getHeight() / 2;
            View best = null;
            int bestRight = -1;
            for (View v : h.getFocusables(View.FOCUS_FORWARD)) {
                if (isInside(v, row)) continue;
                int[] o = new int[2];
                v.getLocationOnScreen(o);
                int vm = o[1] + v.getHeight() / 2, right = o[0] + v.getWidth();
                if (Math.abs(vm - mid) < px(40) && right < c[0] && right > bestRight) {
                    best = v;
                    bestRight = right;
                }
            }
            if (best == null) return;
            if (best.getId() == View.NO_ID) best.setId(View.generateViewId());
            if (firstCircle.getId() == View.NO_ID) firstCircle.setId(View.generateViewId());
            best.setNextFocusRightId(firstCircle.getId());
            firstCircle.setNextFocusLeftId(best.getId());
        }, 700);
    }

    private String firstHeading(LinearLayout body, String... names) {
        for (String n : names) if (headingView(body, n) != null) return n;
        return null;
    }

    /** A row's heading on Home (inside the body, or inside the boxes the games fill in later). */
    private TextView headingView(ViewGroup in, String name) {
        for (int i = 0; i < in.getChildCount(); i++) {
            View v = in.getChildAt(i);
            if (v instanceof TextView && name.contentEquals(((TextView) v).getText())) return (TextView) v;
            if (v instanceof LinearLayout && !(v.isFocusable())) {
                TextView t = headingView((ViewGroup) v, name);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** Scrolls Home to a row and puts the selector on its first card. */
    private void jumpTo(LinearLayout body, String heading) {
        TextView h = headingView(body, heading);
        if (h == null) {
            notice("No games of your teams this week");
            return;
        }
        ViewGroup parent = (ViewGroup) h.getParent();
        View row = parent.getChildAt(parent.indexOfChild(h) + 1);
        View first = row == null ? null : firstFocusable(row);
        if (first != null) first.requestFocus();
        android.graphics.Rect r = new android.graphics.Rect(0, 0, h.getWidth(), h.getHeight());
        h.requestRectangleOnScreen(r, false);
        ScrollView sv = (ScrollView) body.getParent();
        int y = 0;
        for (View v = h; v != body && v != null; v = (View) v.getParent()) y += v.getTop();
        sv.smoothScrollTo(0, Math.max(0, y - px(90)));
    }

    private static View firstFocusable(View v) {
        if (v.isFocusable() && v.getVisibility() == View.VISIBLE) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = firstFocusable(g.getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    // ---- Games: the followed teams' games at the end of Home; a tracked game at its top ---------------------

    /** The score and status words of each game card, by game, so a live score changes in place. */
    private final java.util.Map<String, TextView[]> gameWords = new java.util.HashMap<>();
    private static final int LIVE_RED = 0xFFFF5A5F, STAR = 0xFFFFC94D;

    /** The games as last fetched, so a Home built again shows them at once. */
    private List<Sports.Game> lastGames;

    /**
     * Puts the games on Home, if Home is showing. With the selector on a game only the scores and times change. The
     * Tracking row at the top is added or taken away only while the page is at its top, so nothing jumps.
     */
    private void showGames(List<Sports.Game> games, java.util.Set<String> tracked) {
        lastGames = games;
        if (homeGen != gen || tab != HOME || !stack.isEmpty() || homeTrack == null || !homeTrack.isAttachedToWindow()) return;
        View now = getCurrentFocus();
        boolean onGame = now != null && (isInside(now, homeTrack) || isInside(now, homeTeams));
        if (onGame) {
            for (Sports.Game g : games) {
                TextView[] w = gameWords.get(g.id + "@top");
                if (w != null) fillGame(w, g);
                w = gameWords.get(g.id);
                if (w != null) fillGame(w, g);
            }
            return;
        }
        ScrollView sc = homeTrack.getParent() != null && homeTrack.getParent().getParent() instanceof ScrollView ? (ScrollView) homeTrack.getParent().getParent() : null;
        boolean atTop = sc == null || sc.getScrollY() < px(40);
        // The Tracking row is drawn again at the top of the page, or when it neither comes nor goes.
        boolean sameShape = (homeTrack.getChildCount() == 0) == tracked.isEmpty();
        if (atTop || sameShape) {
            for (java.util.Iterator<String> it = gameWords.keySet().iterator(); it.hasNext(); ) if (it.next().endsWith("@top")) it.remove();
            homeTrack.removeAllViews();
            LinearLayout row = null;
            for (Sports.Game g : games) {
                if (!tracked.contains(g.id)) continue;
                if (row == null) row = strip(homeTrack, "Tracking");
                row.addView(gameCard(g, true));
            }
        } else {
            for (Sports.Game g : games) {
                TextView[] w = gameWords.get(g.id + "@top");
                if (w != null) fillGame(w, g);
            }
        }
        for (java.util.Iterator<String> it = gameWords.keySet().iterator(); it.hasNext(); ) {
            String k = it.next();
            if (!k.endsWith("@top") && !k.endsWith("@big")) it.remove();
        }
        homeTeams.removeAllViews();
        LinearLayout row = strip(homeTeams, "Your Teams");
        for (Sports.Game g : games) row.addView(gameCard(g, false));
        row.addView(wide("Edit teams", games.isEmpty() ? "No games this week" : "Add or remove teams", "", 0f, () -> go(this::teamsPage)));
    }

    /** The big leagues' games and Formula 1's sessions as last fetched, so a Home built again shows them at once. */
    private List<Sports.Game> lastBig;

    /**
     * Home's last row: every game on now or still to come today and tomorrow in the big football leagues, and this
     * week's Formula 1 qualifying, sprint and race, each opening its channel. A game of a followed team is left to
     * Your Teams. With the selector on the row only the scores and times change.
     */
    private void showBig(List<Sports.Game> games) {
        lastBig = games;
        if (homeGen != gen || tab != HOME || !stack.isEmpty() || homeBig == null || !homeBig.isAttachedToWindow()) return;
        java.util.Set<String> mine = new java.util.HashSet<>();
        if (lastGames != null) for (Sports.Game g : lastGames) mine.add(g.id.substring(g.id.lastIndexOf(':') + 1));
        // A finished game is not put on the row; one already there is given its Final in place (below).
        List<Sports.Game> show = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (Sports.Game g : games)
            if (!g.done() && !mine.contains(g.id.substring(g.id.lastIndexOf(':') + 1))) {
                show.add(g);
                ids.add(g.id);
            }
        View now = getCurrentFocus();
        // With the selector on the row, or the same games as the row has, only the words change: the row is not
        // built again every minute while a game is on.
        if ((now != null && isInside(now, homeBig)) || ids.equals(bigShown)) {
            for (Sports.Game g : games) {
                TextView[] w = gameWords.get(g.id + "@big");
                if (w != null) fillGame(w, g);
            }
            return;
        }
        bigShown = ids;
        for (java.util.Iterator<String> it = gameWords.keySet().iterator(); it.hasNext(); ) if (it.next().endsWith("@big")) it.remove();
        homeBig.removeAllViews();
        if (show.isEmpty()) return;
        LinearLayout row = strip(homeBig, "Soccer & Formula 1");
        for (Sports.Game g : show) row.addView(gameCard(g, false, true));
    }

    /** The games on the last row as built, in order, so a fetch with the same ones only changes their words. */
    private List<String> bigShown;

    private static boolean isInside(View v, View box) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) if (p == box) return true;
        return false;
    }

    /** A team's logo, `sizeDp` square; its short name shows until the logo arrives (and stays if it has none). */
    private View teamMark(Sports.Team t, int sizeDp) {
        FrameLayout mark = new FrameLayout(this);
        TextView letters = text(t.abbr, 11, 0xB3FFFFFF);
        letters.setGravity(Gravity.CENTER);
        letters.setSingleLine(true);
        mark.addView(letters, new FrameLayout.LayoutParams(-1, -1));
        Art logo = new Art(this);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.shown = () -> letters.setVisibility(View.INVISIBLE);
        mark.addView(logo, new FrameLayout.LayoutParams(-1, -1));
        if (!t.logo.isEmpty()) IptvStore.picture(t.logo, logo, px(sizeDp * 2));
        mark.setLayoutParams(new LinearLayout.LayoutParams(px(sizeDp), px(sizeDp)));
        return mark;
    }

    /** A game: the league, both teams with their logos and scores, when, and where it is on. */
    private View gameCard(final Sports.Game g, final boolean top) {
        return gameCard(g, top, false);
    }

    /**
     * `big`: a card on the last row (a game of the big leagues or an F1 session): OK watches it, Menu only says where;
     * there is no Track, as only followed teams' games are tracked. A race card shows the Grand Prix and the session.
     */
    private View gameCard(final Sports.Game g, final boolean top, final boolean big) {
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(16), px(12), px(16), px(12));
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(idle(card, 16));
        TextView league = text(g.leagueName.toUpperCase(Locale.US), 10, 0x99FFFFFF);
        league.setLetterSpacing(0.08f);
        league.setSingleLine(true);
        card.addView(league);
        TextView[] words = new TextView[6];
        Sports.Team[] both = {g.away, g.home};
        for (int i = 0; i < 2; i++) {
            Sports.Team t = both[i];
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, px(i == 0 ? 8 : 5), 0, 0);
            View mark = teamMark(t, 24);
            ((LinearLayout.LayoutParams) mark.getLayoutParams()).setMarginEnd(px(10));
            line.addView(mark);
            String rank = t.rank <= 25 ? t.rank + "  " : "";
            TextView name = text(rank + t.name + (t.fav ? "  \u2605" : ""), 15, 0xFFFFFFFF);
            if (t.fav) {
                android.text.SpannableString sp = new android.text.SpannableString(name.getText());
                sp.setSpan(new android.text.style.ForegroundColorSpan(STAR), sp.length() - 1, sp.length(), 0);
                name.setText(sp);
            }
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView score = text("", 17, 0xFFFFFFFF);
            score.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            score.setPadding(px(10), 0, 0, 0);
            line.addView(score);
            words[i * 2] = name;
            words[i * 2 + 1] = score;
            card.addView(line);
        }
        TextView status = text("", 12, 0xD9FFFFFF);
        status.setSingleLine(true);
        status.setPadding(0, px(9), 0, 0);
        card.addView(status);
        TextView where = text("", 12, 0x99FFFFFF);
        where.setSingleLine(true);
        where.setEllipsize(TextUtils.TruncateAt.END);
        where.setPadding(0, px(2), 0, 0);
        card.addView(where);
        words[4] = status;
        words[5] = where;
        words[0].setTag(g);
        fillGame(words, g);
        gameWords.put(big ? g.id + "@big" : top ? g.id + "@top" : g.id, words);
        card.setOnFocusChangeListener((v, f) -> {
            card.setBackground(f ? lit(card, 16, Ui.FOCUS) : idle(card, 16));
            // On the light selected card the words turn dark; a live game's time stays red, a deeper red.
            card.setTag(R.id.btnResume, f);
            league.setTextColor(f ? 0x99000000 : 0x99FFFFFF);
            fillGame(words, (Sports.Game) words[0].getTag(), f);
            card.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        card.setOnClickListener(v -> watchGame((Sports.Game) words[0].getTag()));
        boolean tracking = g.id.equals(Sports.tracked(Profiles.prefs(this)));
        if (big) tip(card, () -> "Where to watch");
        else tip(card, () -> tracking ? "Stop tracking" : autoTracked(g) ? "Tracked: Track live games is on" : "Track: pull this game to the top");
        card.setOnKeyListener((v, code, e) -> {
            if (code != KeyEvent.KEYCODE_MENU) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (big) watchMenu((Sports.Game) words[0].getTag());
                else gameMenu(g);
            }
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(290), -2);
        lp.setMarginEnd(px(14));
        card.setLayoutParams(lp);
        return card;
    }

    /** Writes a game's scores, time and channel into its card; a live game's time is red, a beaten team grey. */
    private void fillGame(TextView[] w, Sports.Game g) {
        View card = (View) w[0].getParent().getParent();
        fillGame(w, g, Boolean.TRUE.equals(card.getTag(R.id.btnResume)));
    }

    private void fillGame(TextView[] w, Sports.Game g, boolean lit) {
        w[0].setTag(g);
        int ink = lit ? 0xFF111111 : 0xFFFFFFFF, faint = lit ? 0x80000000 : 0x80FFFFFF;
        w[0].setTextColor(ink);
        w[2].setTextColor(ink);
        w[1].setTextColor(ink);
        w[3].setTextColor(ink);
        boolean scored = (g.live() || g.done()) && !g.race();
        if (g.race()) w[2].setText(g.home.name);          // the session, and the leader while it runs
        w[1].setText(scored ? g.away.score : "");
        w[3].setText(scored ? g.home.score : "");
        if (g.done()) {
            double a = number(g.away.score), h = number(g.home.score);
            w[0].setAlpha(a < h ? 0.55f : 1f);
            w[1].setTextColor(a < h ? faint : ink);
            w[2].setAlpha(h < a ? 0.55f : 1f);
            w[3].setTextColor(h < a ? faint : ink);
        }
        w[4].setText(g.live() ? "\u25CF  LIVE   \u00B7   " + Sports.when(g) : Sports.when(g));
        w[4].setTextColor(g.live() ? (lit ? 0xFFC62828 : LIVE_RED) : lit ? 0xD9000000 : 0xD9FFFFFF);
        w[5].setTextColor(lit ? 0x99000000 : 0x99FFFFFF);
        String on = g.channel != null ? g.channel.name : !g.app.isEmpty() ? g.app + " app" : g.on.isEmpty() ? "No TV listing yet" : g.on.get(0) + " \u00B7 not in your channels";
        w[5].setText("\u25B6  " + on);
    }

    private static double number(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** OK on a game: its channel, else the streaming app (or the app's Appstore page). */
    private void watchGame(Sports.Game g) {
        if (g.channel != null) {
            activate(g.channel, null);
            return;
        }
        if (!g.app.isEmpty()) {
            stopPreview();
            if (Sports.openApp(this, g)) return;
        }
        notice(g.on.isEmpty() ? "No TV listing for this game yet" : "None of your channels shows this game (on " + TextUtils.join(", ", g.on) + ")");
    }

    /** Whether a game is tracked only because "Track live games" is on (not chosen with Track). */
    private boolean autoTracked(Sports.Game g) {
        SharedPreferences p = Profiles.prefs(this);
        if (g.id.equals(Sports.tracked(p)) || lastGames == null) return false;
        return Sports.trackedIds(p, lastGames).contains(g.id);
    }

    /** Menu on a last-row card: its channel and its streaming app, whichever there are. */
    private void watchMenu(final Sports.Game g) {
        final List<String> words = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (g.channel != null) {
            words.add("Watch on " + g.channel.name);
            acts.add(() -> activate(g.channel, null));
        }
        if (!g.app.isEmpty()) {
            words.add("Open " + g.app);
            acts.add(() -> {
                stopPreview();
                Sports.openApp(this, g);
            });
        }
        if (words.isEmpty()) {
            words.add(g.on.isEmpty() ? "No TV listing yet" : "On " + TextUtils.join(", ", g.on) + ", not in your channels");
            acts.add(() -> {
            });
        }
        menu(g.race() ? g.away.name + "   ·   " + g.home.name : g.away.name + " at " + g.home.name,
                words.toArray(new String[0]), 0, c -> acts.get(c).run());
    }

    /** Menu on a game: track it (pull it to the top of Home), where to watch it, edit teams. */
    private void gameMenu(final Sports.Game g) {
        final SharedPreferences p = Profiles.prefs(this);
        final boolean tracking = g.id.equals(Sports.tracked(p));
        final List<String> words = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (!tracking && autoTracked(g)) {
            // Tracked by the setting, not by Track: "Track this game" would change nothing, and Stop could not stop it.
            words.add("Tracked because Track live games is on (IPTV Settings)");
            acts.add(() -> {
            });
        } else {
            words.add(tracking ? "Stop tracking" : "Track this game");
            acts.add(() -> {
                Sports.track(p, tracking ? null : g);
                notice(tracking ? "No longer tracking" : "Tracking " + g.away.name + " at " + g.home.name + ": it is at the top of Home");
                rebuild();
            });
        }
        if (g.channel != null) {
            words.add("Watch on " + g.channel.name);
            acts.add(() -> activate(g.channel, null));
        }
        if (!g.app.isEmpty()) {
            words.add("Open " + g.app);
            acts.add(() -> {
                stopPreview();
                Sports.openApp(this, g);
            });
        }
        words.add("Edit teams");
        acts.add(() -> go(this::teamsPage));
        menu(g.away.name + " at " + g.home.name, words.toArray(new String[0]), 0, c -> acts.get(c).run());
    }

    /** The teams followed: OK removes one; Add a team searches every sport. */
    private void teamsPage() {
        LinearLayout col = page("Your Teams", "OK removes a team   \u00B7   Back: done");
        final LinearLayout body = scrolling(col, 14);
        final SharedPreferences p = Profiles.prefs(this);
        LinearLayout add = setting(body, "Add a team", "Any sport", () -> go(this::addTeam));
        add.setTag("first");
        TextView cap = caption("FOLLOWING");
        cap.setPadding(px(4), px(14), 0, px(8));
        body.addView(cap);
        for (final String[] t : Sports.teams(p)) {
            final LinearLayout[] r = new LinearLayout[1];
            r[0] = setting(body, t[2], t[3], () -> {
                Sports.remove(p, t);
                notice(t[2] + " (" + t[3] + ") removed");
                int at = body.indexOfChild(r[0]);
                body.removeView(r[0]);
                View next = body.getChildAt(Math.min(at, body.getChildCount() - 1));
                if (next != null && next.isFocusable()) next.requestFocus();
                else add.requestFocus();
            });
        }
        TextView note = text("Each team's game on now or next shows in Your Teams at the end of Home. Menu on a game tracks it: that game moves to the top. Scores and fixtures: ESPN.", 12, 0x99FFFFFF);
        note.setLineSpacing(0f, 1.25f);
        note.setPadding(px(4), px(10), px(340), px(18));
        body.addView(note);
    }

    /** A box for words and the teams that match, from every sport ESPN covers. */
    private void addTeam() {
        LinearLayout col = page("Add a team", "Type a team, then pick it   \u00B7   Back: done");
        final LinearLayout body = scrolling(col, 14);
        final EditText box = field("Team or city, for example Knicks, Arsenal, Gonzaga", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(px(640), -2);
        bl.bottomMargin = px(14);
        body.addView(box, bl);
        box.setTag("first");
        final LinearLayout found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        body.addView(found);
        final SharedPreferences p = Profiles.prefs(this);
        final Runnable look = () -> {
            final String q = box.getText().toString().trim();
            if (q.length() < 2) return;
            Ui.work(() -> {
                final List<String[]> teams = Sports.search(q);
                main.post(() -> {
                    if (!q.equals(box.getText().toString().trim())) return;
                    found.removeAllViews();
                    if (teams.isEmpty()) {
                        found.addView(text("No teams found for " + q, 13, 0x99FFFFFF));
                        return;
                    }
                    for (final String[] t : teams) {
                        boolean have = false;
                        for (String[] f : Sports.teams(p)) have |= f[0].equals(t[0]) && f[1].equals(t[1]);
                        final LinearLayout[] r = new LinearLayout[1];
                        r[0] = setting(found, t[2], t[3] + (have ? "   \u00B7   Following" : ""), () -> {
                            Sports.add(p, t);
                            value(r[0], t[3] + "   \u00B7   Following");
                            notice(t[2] + " added to Your Teams");
                        });
                    }
                });
            });
        };
        box.setOnEditorActionListener((v, id, e) -> {
            look.run();
            View first = found.getChildCount() > 0 ? found.getChildAt(0) : null;
            if (first != null) main.postDelayed(() -> {
                if (found.getChildCount() > 0 && found.getChildAt(0).isFocusable()) found.getChildAt(0).requestFocus();
            }, 1200);
            return false;
        });
        box.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(android.text.Editable s) {
                main.removeCallbacks(look);
                main.postDelayed(look, 500);
            }
        });
    }

    /** "S1, E3 · 12m" for an episode, "1h 12m left" for a film: what a Continue Watching card says on its picture. */
    /** "Up next · S1, E3" for the episode after one watched to its end. */
    private static String upNextLine(String sub) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^S(\\d+)\\s*E(\\d+)").matcher(sub == null ? "" : sub);
        return m.find() ? "Up next · S" + m.group(1) + ", E" + m.group(2) : "Up next";
    }

    private static String episodeLine(String sub, long left) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^S(\\d+)\\s*E(\\d+)").matcher(sub == null ? "" : sub);
        return m.find() ? "S" + m.group(1) + ", E" + m.group(2) + " · " + shortLeft(left) : shortLeft(left) + " left";
    }

    /**
     * Home's picture at the top, as on the Apple TV app: a wide still of one title at a time, its name and a line
     * at the lower left, Play and two round buttons, and dots for which one this is. It moves on by itself every
     * few seconds, but never while the selector is on it.
     */
    /** Home's picture at the top, while Home is showing. */
    private View heroView;

    private FrameLayout homeHero(LinearLayout body, final List<Object[]> heroes, final int mine) {
        final FrameLayout hero = new FrameLayout(this);
        heroView = hero;
        hero.setClipChildren(false);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, px(336));
        hl.setMargins(0, -px(20), 0, px(4));
        body.addView(hero, hl);
        final Art still = new Art(this);
        still.cropFromTop(0.2f);                      // as on a title's page: heads stay in the picture
        still.setCropToPadding(true);                 // the picture stays inside its own box
        still.setAlpha(0f);
        hero.addView(still, new FrameLayout.LayoutParams(-1, -1));
        View fromLeft = new View(this);
        fromLeft.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xE6060609, 0x99060609, 0x00060609}));
        hero.addView(fromLeft, new FrameLayout.LayoutParams(px(640), -1));
        View fromBottom = new View(this);
        fromBottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xF2090A0E, 0x8C090A0E, 0x00090A0E}));
        hero.addView(fromBottom, new FrameLayout.LayoutParams(-1, px(170), Gravity.BOTTOM));
        View fromTop = new View(this);
        fromTop.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x99060609, 0x00060609}));
        hero.addView(fromTop, new FrameLayout.LayoutParams(-1, px(90), Gravity.TOP));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.BOTTOM);
        words.setClipChildren(false);
        words.setClipToPadding(false);
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(px(600), -1, Gravity.BOTTOM | Gravity.START);
        wl.setMargins(px(64), 0, 0, px(22));
        hero.addView(words, wl);
        final TextView why = text(" ", 12, 0xB3FFFFFF);
        why.setSingleLine(true);
        words.addView(why);
        final TextView title = text(" ", 30, 0xFFFFFFFF);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setLines(2);
        title.setGravity(Gravity.BOTTOM);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setShadowLayer(12f, 0f, 2f, 0x80000000);
        words.addView(title, new LinearLayout.LayoutParams(px(560), -2));
        final TextView facts = text(" ", 13, 0xD9FFFFFF);
        facts.setSingleLine(true);
        facts.setPadding(0, px(6), 0, 0);
        words.addView(facts, new LinearLayout.LayoutParams(px(560), -2));
        LinearLayout acts = new LinearLayout(this);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        acts.setClipChildren(false);
        acts.setClipToPadding(false);
        acts.setPadding(0, px(16), 0, 0);
        words.addView(acts);
        final TextView hint = text(" ", 12, 0x99FFFFFF);
        hint.setSingleLine(true);
        hint.setPadding(px(2), px(8), 0, 0);
        words.addView(hint, new LinearLayout.LayoutParams(px(300), -2));
        final int[] at = {0};
        final LinearLayout dots = new LinearLayout(this);
        dots.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < heroes.size(); i++) {
            View dot = new View(this);
            dot.setBackground(shape(-1, 0xFFFFFFFF, 0));
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(px(6), px(6));
            dl.setMargins(px(3), 0, px(3), 0);
            dots.addView(dot, dl);
        }
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dlp.bottomMargin = px(14);
        hero.addView(dots, dlp);

        final LinearLayout[] play = new LinearLayout[1];
        final java.util.function.IntConsumer[] show = new java.util.function.IntConsumer[1];
        show[0] = i -> {
            at[0] = (i + heroes.size()) % heroes.size();
            final Object[] h = heroes.get(at[0]);
            final Xtream.Item x = (Xtream.Item) h[0];
            final String[] jw = (String[]) h[1];
            why.setText((String) h[2]);
            title.setText(x.clean);
            List<String> f = new ArrayList<>();
            f.add(x.kind == Xtream.SERIES ? "Series" : "Film");
            String year = jw != null && !jw[1].isEmpty() ? jw[1] : x.year;
            if (!year.isEmpty()) f.add(year);
            if (!x.lang.isEmpty()) f.add(capitalised(java.util.Collections.singletonList(x.lang)));
            android.text.SpannableStringBuilder line = new android.text.SpannableStringBuilder(TextUtils.join("   ·   ", f));
            CharSequence sc = jw == null ? "" : scoreWords(jw.length > 5 ? jw[5] : "", jw[2], 2, "    ");
            if (sc.length() > 0) line.append("      ").append(sc);
            facts.setText(line);
            IptvStore.Seen left = x.kind == Xtream.SERIES ? null : IptvStore.seen(this, x.key());
            boolean resume = left != null && !left.finished() && left.pos > 30_000;
            setPlay(play[0], resume ? shortLeft(left.dur - left.pos) + " left" : x.kind == Xtream.SERIES ? "Episodes" : "Play",
                    resume ? left.pos / (float) left.dur : 0f);
            for (int k = 0; k < dots.getChildCount(); k++) dots.getChildAt(k).setAlpha(k == at[0] ? 1f : 0.35f);
            still.animate().cancel();
            still.setAlpha(0f);
            still.shown = null;
            final int which = at[0];
            Ui.work(() -> {
                String wide = jw != null ? Charts.backdrop(jw) : "";
                if (wide.isEmpty() && Xtream.WIDE.containsKey(x.key())) wide = Xtream.WIDE.get(x.key());
                final String pic = wide.isEmpty() ? x.icon : wide;
                final boolean poster = wide.isEmpty();
                main.post(() -> {
                    if (mine != gen || which != at[0]) return;
                    still.shown = () -> still.post(() -> {
                        still.animate().cancel();
                        still.setAlpha(0f);
                        still.animate().alpha(poster ? 0.4f : 1f).setDuration(Ui.REVEAL_MS).start();
                    });
                    IptvStore.picture(pic, still, px(poster ? 200 : 480));
                });
            });
        };
        play[0] = playButton("Play", 0f, () -> {
            Xtream.Item x = (Xtream.Item) heroes.get(at[0])[0];
            if (x.kind == Xtream.SERIES) go(() -> title(x));
            else playFilm(x, false);
        });
        play[0].setTag("first");
        acts.addView(play[0]);
        acts.addView(roundButton(Glyph.INFO, "About this title", hint, () -> {
            final Xtream.Item x = (Xtream.Item) heroes.get(at[0])[0];
            go(() -> title(x));
        }));
        if (heroes.size() > 1) acts.addView(roundButton(Glyph.CHEVRON, "Next", hint, () -> show[0].accept(at[0] + 1)));
        show[0].accept(0);
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (mine != gen || !hero.isAttachedToWindow()) return;
            View f = root.findFocus();
            // Only while IPTV is in front: behind the player or another app it must not fetch pictures every few seconds.
            if (heroes.size() > 1 && hasWindowFocus() && (f == null || !within(f, hero))) show[0].accept(at[0] + 1);
            main.postDelayed(tick[0], 9000);
        };
        main.postDelayed(tick[0], 9000);
        return hero;
    }

    /** The titles of a Watch Next list that this account has, in the list's order: at most sixteen. */
    /**
     * As below, without the titles marked Watched when Watch Next's "Hide what I've watched" is on: for the
     * recommendation, chart and followed-people rows (never the watchlist, which goes through `matched`).
     */
    private List<Xtream.Item> playable(List<String[]> titles, int most) {
        return matched(Library.unwatched(Profiles.prefs(this), titles), most);
    }

    private List<Xtream.Item> matched(List<String[]> titles, int most) {
        List<Xtream.Item> out = new ArrayList<>();
        if (titles == null) return out;

        for (String[] t : titles) {
            if (out.size() >= most) break;
            try {
                // The account may have the title in several languages and qualities: the best one for this owner stands for it.
                List<Xtream.Item> have = db.matches(t[0], t[1], t[3].startsWith("ts"), Xtream.rank(this));
                if (have.isEmpty()) continue;
                int same = 0;
                for (Xtream.Item v : have) if (v.year.equals(have.get(0).year)) same++;
                have.get(0).versions = Math.max(1, same);
                out.add(have.get(0));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** The card that ends a row: the size of a poster, in glass, opening the whole list. */
    private View seeAll(final Runnable open) {
        final FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(idle(card, 10));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.CENTER);
        TextView arrow = text("\u203A", 30, 0xFFFFFFFF);
        arrow.setGravity(Gravity.CENTER);
        words.addView(arrow);
        TextView say = text("See all", 14, 0xE6FFFFFF);
        say.setGravity(Gravity.CENTER);
        say.setSingleLine(true);
        words.addView(say);
        card.addView(words, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        card.setOnFocusChangeListener((v, f) -> {
            card.setBackground(f ? lit(card, 10, Ui.FOCUS) : idle(card, 10));
            card.animate().scaleX(f ? 1.07f : 1f).scaleY(f ? 1.07f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        card.setOnClickListener(v -> open.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(118), px(177));
        lp.setMargins(px(5), px(5), px(8), 0);
        card.setLayoutParams(lp);
        return card;
    }

    /** Opens a library on everything, newest first, with the selector in its list. */
    private void newest(int kind) {
        Profiles.prefs(this).edit().putInt("iptv_order" + kind, 0).apply();
        leftCat[kind] = 0;
        leftPos[kind] = -1;
        intoList = true;
        // The selector goes to the library's own tab first. Left on a card that is about to vanish, it would fall
        // onto whichever tab is first, and that tab would then show its own screen.
        if (tabButtons[kind + 1] != null) tabButtons[kind + 1].requestFocus();
        main.removeCallbacksAndMessages(tabToken);
        showTab(kind + 1);
    }

    /**
     * Draws the current tab's screen again (a language or a filter changed what belongs on it). The selector
     * waits on the tab's own button meanwhile, so it cannot wander onto another tab and change the screen.
     */
    private void refill() {
        gen++;
        if (tabButtons[tab] != null) tabButtons[tab].requestFocus();
        content.removeAllViews();
        fill();
        main.removeCallbacksAndMessages(tabToken);
    }

    private int shelfAt;

    /** A whole list as a grid on a page of its own: what See all opens. */
    private void shelf(String heading, final java.util.concurrent.Callable<List<Xtream.Item>> source) {
        final int mine = gen;
        final boolean back = backing;
        LinearLayout col = page(heading, "Menu: favourite   \u00B7   Back: return");
        final RecyclerView grid = new RecyclerView(this);
        grid.setLayoutManager(new GridLayoutManager(this, 6));
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(0, px(18), 0, px(60));
        grid.setItemAnimator(null);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, 0, 1f);
        gl.setMargins(-px(8), 0, -px(8), 0);
        col.addView(grid, gl);
        final TextView wait = text("One moment\u2026", 14, 0xB8FFFFFF);
        col.addView(wait, 1);
        Ui.work(() -> {
            List<Xtream.Item> got;
            try {
                got = source.call();
            } catch (Exception e) {
                got = new ArrayList<>();
            }
            final List<Xtream.Item> all = got;
            main.post(() -> {
                if (mine != gen) return;
                wait.setText(all.isEmpty() ? "Nothing here yet." : "");
                wait.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
                grid.setAdapter(new RecyclerView.Adapter<Cell>() {
                    @NonNull
                    @Override
                    public Cell onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                        Cell c = posterCell(-1);
                        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(-1, -2);
                        lp.setMargins(px(4), px(4), px(4), px(10));
                        c.itemView.setLayoutParams(lp);
                        return c;
                    }

                    @Override
                    public void onBindViewHolder(@NonNull final Cell h, int position) {
                        final Xtream.Item x = all.get(position);
                        bindPoster(h, x);
                        h.itemView.setOnClickListener(v -> {
                            shelfAt = h.getBindingAdapterPosition();
                            activate(x, null);
                        });
                        favouriteOnMenu(h.itemView, x, () -> notifyItemChanged(h.getBindingAdapterPosition()));
                    }

                    @Override
                    public int getItemCount() {
                        return all.size();
                    }
                });
                final int at = back ? Math.min(shelfAt, all.size() - 1) : 0;
                if (at > 0) grid.scrollToPosition(at);
                grid.post(() -> {
                    RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(Math.max(0, at));
                    if (h != null) h.itemView.requestFocus();
                });
            });
        });
    }

    /** A titled row that scrolls sideways. Returns the row to put cards in. */
    private LinearLayout strip(LinearLayout body, String heading) {
        TextView h = text(heading, 17, 0x80FFFFFF);
        h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        h.setPadding(px(64), px(body.getChildCount() == 0 ? 4 : 22), 0, px(8));
        h.setTranslationX(0);
        body.addView(h);
        HorizontalScrollView hs = Kit.strip(this);
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(px(58), px(10), px(58), px(12));
        hs.addView(row);
        body.addView(hs);
        head(h, hs);
        return row;
    }

    /** A landscape card for Continue Watching and channels: a small picture, a name, a line, a progress line. */
    private View wide(String name, String sub, String icon, float done, final Runnable press) {
        final LinearLayout t = new LinearLayout(this);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(px(12), px(12), px(18), px(12));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(idle(t, 16));
        // A channel's logo, whole (logos are wide or square, so never cropped), on a soft tile; the channel's
        // initials show until a logo arrives, and stay when it has none.
        FrameLayout tile = new FrameLayout(this);
        tile.setBackgroundColor(0x1FFFFFFF);
        round(tile, 10);
        final TextView letters = text(IptvStore.monogram(name), 18, 0xD9FFFFFF);
        letters.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        letters.setGravity(Gravity.CENTER);
        tile.addView(letters, new FrameLayout.LayoutParams(-1, -1));
        final Art pic = new Art(this);
        pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pic.setPadding(px(6), px(6), px(6), px(6));
        pic.shown = () -> letters.setVisibility(View.INVISIBLE);
        tile.addView(pic, new FrameLayout.LayoutParams(-1, -1));
        IptvStore.picture(icon, pic, px(84));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(px(84), px(64));
        pl.setMarginEnd(px(14));
        t.addView(tile, pl);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        final TextView n = text(name, 15, 0xFFFFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(n);
        final TextView s = text(sub, 12, 0xB8FFFFFF);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, px(3), 0, 0);
        words.addView(s);
        if (done > 0f) {
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, px(3));
            bl.topMargin = px(9);
            words.addView(progress(done), bl);
        }
        t.addView(words, new LinearLayout.LayoutParams(px(200), -2));
        t.setOnFocusChangeListener((v, f) -> {
            t.setBackground(f ? lit(t, 16, Ui.FOCUS) : idle(t, 16));
            t.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        t.setOnClickListener(v -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(px(14));
        t.setLayoutParams(lp);
        return t;
    }

    private View progress(float done) {
        LinearLayout bar = new LinearLayout(this);
        bar.setWeightSum(1f);
        bar.setBackground(shape(2, 0x40808080, 0));
        View fill = new View(this);
        fill.setBackground(shape(2, Ui.FOCUS | 0xFF000000, 0));
        bar.addView(fill, new LinearLayout.LayoutParams(0, -1, Math.max(0.02f, Math.min(1f, done))));
        return bar;
    }

    // ---- a library: categories at the left, its titles at the right --------------------------------------

    /** One row or card in a list, with the parts a binder fills in. */
    private static final class Cell extends RecyclerView.ViewHolder {
        TextView name, sub, number, blank, score;
        ImageView picture;
        View frame;

        Cell(View v) {
            super(v);
        }
    }

    /** A selection held as row numbers, read from the database a screenful at a time. */
    private final class Pager {
        long[] ids = new long[0];
        private final SparseArray<List<Xtream.Item>> pages = new SparseArray<>();

        Xtream.Item at(int position) {
            int page = position / 48;
            List<Xtream.Item> rows = pages.get(page);
            if (rows == null) {
                if (pages.size() > 10) pages.clear();
                rows = read(ids, versions, page);
                pages.put(page, rows);
            }
            ahead(page + 1);
            if (page > 0) ahead(page - 1);
            int i = position % 48;
            return i < rows.size() ? rows.get(i) : null;
        }

        private List<Xtream.Item> read(long[] from, byte[] counts, int page) {
            List<Xtream.Item> rows = db.rows(from, page * 48, 48);
            for (int k = 0; k < rows.size() && counts != null && page * 48 + k < counts.length; k++) rows.get(k).versions = counts[page * 48 + k];
            return rows;
        }

        private final java.util.Set<Integer> coming = new java.util.HashSet<>();

        /** Reads a neighbouring screenful before it is needed, so scrolling into it never waits on the store. */
        private void ahead(final int page) {
            if (page * 48 >= ids.length || pages.get(page) != null || !coming.add(page)) return;
            final long[] from = ids;
            final byte[] counts = versions;
            pageReader.execute(() -> {
                final List<Xtream.Item> rows = read(from, counts, page);
                main.post(() -> {
                    coming.remove(page);
                    if (from == ids && pages.get(page) == null) pages.put(page, rows);
                });
            });
        }

        private byte[] versions;

        void set(IptvDb.Sel now) {
            ids = now.ids;
            versions = now.versions;
            coming.clear();
            pages.clear();
        }
    }

    private int loadGen;
    private final java.util.concurrent.ExecutorService pageReader = java.util.concurrent.Executors.newSingleThreadExecutor();
    /** On a library's screen: Back from the lists returns to the categories first. Null elsewhere. */
    private java.util.function.BooleanSupplier sectionBack;
    /** True while a screen is being rebuilt because Back returned to it. */
    private boolean backing;
    /** Set by See all: the library about to open puts the selector in its list, not on its categories. */
    private boolean intoList;
    /** The drop-down buttons of the screen in front, for opening them from a computer without key presses. */
    private Runnable openSort, openFilter, openCategory, openVersion;
    /** A button (by its first words) to put the selector on once a screen that fills later has filled. */
    private String wantFocus;
    /** True when a list should put the selector back on the title that was opened from it. */
    private boolean restore;

    private void sectionTab(final int kind) {
        final int mine = gen;
        if (db.count(kind) == 0) {
            empty(Xtream.busy ? "Getting " + Xtream.NAMES[kind] + " from your provider…\n\n" + Xtream.status
                    : Xtream.NAMES[kind] + " has not been fetched yet.", Xtream.busy ? null : "Fetch it now", () -> {
                Xtream.refresh(this, true, null);
                rebuild();
            });
            if (Xtream.busy) main.postDelayed(() -> {
                if (mine == gen && tab == kind + 1 && stack.isEmpty() && content != null) {
                    content.removeAllViews();
                    sectionTab(kind);
                }
            }, 1000);
            return;
        }
        final boolean posters = kind != Xtream.LIVE;
        final SharedPreferences store = Profiles.prefs(this);
        final List<Xtream.Cat> cats = db.cats(kind);
        final List<String> hide = hidden(kind);
        final List<String[]> names = new ArrayList<>();           // {category id, name}
        names.add(new String[]{"*", "All"});
        names.add(new String[]{"+", "Favourites"});
        // Live TV: what each entry at the left holds, as the provider's own categories (for the Category button).
        final java.util.Map<String, List<Xtream.Cat>> within = new java.util.HashMap<>();
        if (posters) {
            // Categories in a language the owner has not chosen are left out, like the hidden ones.
            final List<String> want = Xtream.wanted(this);
            for (Xtream.Cat c : cats) {
                boolean wrongLanguage = !want.isEmpty() && (c.lang.isEmpty() ? !(Xtream.quick(this).isEmpty() && Xtream.prefs(this).getBoolean("lang_unknown", false)) : !want.contains(c.lang));
                if (hide.contains(c.id) || wrongLanguage) continue;
                names.add(new String[]{c.id, c.name});
            }
        } else {
            // A provider may have well over a hundred channel categories. They are gathered into a few sections
            // by what they are (sport, news, a country); a section's own categories are one button away.
            final boolean kid = Profiles.kid(this);
            List<Xtream.Cat> shown = new ArrayList<>();
            for (Xtream.Cat c : cats) if (!hide.contains(c.id) && !(kid && ADULT.matcher(c.name).find())) shown.add(c);
            if (kid) names.get(0)[0] = sectionId(shown);
            within.put(names.get(0)[0], shown);
            names.add(new String[]{"~", "Recent"});
            for (Object[] sec : liveSections(shown, Xtream.chosen(this))) {
                @SuppressWarnings("unchecked") List<Xtream.Cat> in = (List<Xtream.Cat>) sec[1];
                String id = sectionId(in);
                names.add(new String[]{id, (String) sec[0]});
                within.put(id, in);
            }
        }
        final String[] sub = {null, ""};                         // Live TV: one category picked inside the section {id, name}
        final int[] picked = {Math.min(leftCat[kind], names.size() - 1)};
        // Which orders this library offers (positions in IptvDb.SORTS): channels have no year, rating or date.
        final int[] orders = posters ? new int[]{0, 1, 2, 3, 4, 5, 6} : new int[]{6, 4, 5};
        final int[] sort = {store.getInt("iptv_order" + kind, posters ? 0 : 6)};
        boolean known = false;
        for (int o : orders) if (o == sort[0]) known = true;
        if (!known) sort[0] = orders[0];
        final Pager pager = new Pager();

        // The lists are laid out across the whole width. While the categories show, the lists are pushed aside
        // to make room; moving into them slides the categories away and the lists take the screen.
        final int sideW = px(posters ? 232 : 214), COLUMNS = 6;
        final FrameLayout row = new FrameLayout(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(px(52), 0, px(52), 0);
        content.addView(row, new FrameLayout.LayoutParams(-1, -1));
        final LinearLayout right = new LinearLayout(this);
        right.setClipChildren(false);
        right.setClipToPadding(false);
        row.addView(right, new FrameLayout.LayoutParams(-1, -1));
        final RecyclerView side = new RecyclerView(this);
        sideList = side;
        side.setLayoutManager(new LinearLayoutManager(this));
        side.setClipToPadding(false);
        side.setPadding(0, px(4), px(10), px(60));
        side.setItemAnimator(null);
        row.addView(side, new FrameLayout.LayoutParams(sideW, -1));

        // The list has the whole height: its first row starts under the line of buttons, and as it scrolls the
        // buttons fade and the rows pass up to the top bar, where the list's window cuts them.
        final FrameLayout mid = new FrameLayout(this);
        mid.setClipChildren(false);
        mid.setClipToPadding(false);
        right.addView(mid, new LinearLayout.LayoutParams(0, -1, 1f));
        final int spill = px(40), headH = px(46);
        final LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        head.setPadding(px(16), px(4), px(8), px(10));
        final TextView count = text("", 13, 0xC7FFFFFF);
        count.setSingleLine(true);
        count.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(count, new LinearLayout.LayoutParams(0, -2, 1f));
        final RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(posters ? new GridLayoutManager(this, COLUMNS) : new LinearLayoutManager(this));
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(px(8) + spill, px(14) + headH, px(8) + spill, px(60));
        list.setItemAnimator(null);
        list.setHasFixedSize(true);                                  // its size never depends on its rows: no extra layout passes
        list.setItemViewCacheSize(posters ? 12 : 8);                 // a row or two kept ready when scrolling back
        FrameLayout window = new FrameLayout(this);
        window.addView(list, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams wl = new FrameLayout.LayoutParams(-1, -1);
        wl.setMargins(-spill, -px(14), -spill, 0);
        mid.addView(window, wl);
        mid.addView(head, new FrameLayout.LayoutParams(-1, -2));
        final Runnable headFade = () -> head.setAlpha(Math.max(0f, 1f - list.computeVerticalScrollOffset() / (float) px(40)));

        // Live TV: the selected channel's schedule, at the right.
        final LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        if (!posters) {
            // Above the schedule: the channel itself, small, with sound, once the selector rests on it a second.
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(px(246), -1);
            cl.setMargins(px(10), px(2), 0, px(26));
            right.addView(col, cl);
            col.addView(previewBox(), new LinearLayout.LayoutParams(-1, px(138)));
            guide.setPadding(px(20), px(16), px(20), px(16));
            guide.setBackground(Frost.glass(guide, px(18), false, Ui.FOCUS));
            LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, 0, 1f);
            gl.topMargin = px(10);
            col.addView(guide, gl);
            guide.addView(text("Select a channel to see what is on.", 13, 0x99FFFFFF));
        }

        final List<View> pinned = new ArrayList<>();             // the buttons above the list: they keep to the screen's right
        final float[] open = {backing && leftPos[kind] >= 0 ? 0f : 1f};   // 1: categories showing, 0: slid away
        final int[] lastAt = {Math.max(0, leftPos[kind])};
        final Runnable place = () -> {
            float f = open[0];
            side.setTranslationX(-(sideW + px(52)) * (1f - f));
            side.setAlpha(f);
            right.setTranslationX(sideW * f);
            if (posters) for (View b : pinned) b.setTranslationX(-sideW * f);
            if (!posters) guide.setAlpha(1f - f);
        };
        final android.animation.ValueAnimator[] slide = new android.animation.ValueAnimator[1];
        final boolean[] wantOpen = {open[0] > 0.5f};
        final java.util.function.Consumer<Boolean> showSide = show -> {
            if (wantOpen[0] == show) return;
            wantOpen[0] = show;
            if (slide[0] != null) slide[0].cancel();
            if (!show) count.setPadding(0, 0, 0, 0);
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(open[0], show ? 1f : 0f);
            a.setDuration(320);
            a.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.8f, 0.2f, 1f));
            a.addUpdateListener(an -> {
                open[0] = (Float) an.getAnimatedValue();
                place.run();
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    if (posters && wantOpen[0] && open[0] > 0.99f) count.setPadding(0, 0, sideW, 0);
                    Frost.refreshGlass(row);
                }
            });
            slide[0] = a;
            a.start();
        };
        // Wherever the selector goes, by any route, the categories follow: in view while it is on them, away while it is in the lists.
        final android.view.ViewTreeObserver.OnGlobalFocusChangeListener follow = (old, now) -> {
            for (View v = now; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                if (v == side) {
                    showSide.accept(true);
                    return;
                }
                if (v.getParent() == list) {
                    int at = list.getChildAdapterPosition(v);
                    if (at >= 0) lastAt[0] = at;
                }
                if (v == right) {
                    showSide.accept(false);
                    return;
                }
            }
        };
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.getViewTreeObserver().addOnGlobalFocusChangeListener(follow);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.getViewTreeObserver().removeOnGlobalFocusChangeListener(follow);
                if (slide[0] != null) slide[0].cancel();
            }
        });
        if (row.isAttachedToWindow()) row.getViewTreeObserver().addOnGlobalFocusChangeListener(follow);
        final int[] picked0 = picked;
        final Runnable toSide = () -> {
            RecyclerView.ViewHolder h = side.findViewHolderForAdapterPosition(picked0[0]);
            if (h == null || !h.itemView.requestFocus()) side.requestFocus();
        };
        sectionBack = () -> {
            if (wantOpen[0] || !right.hasFocus()) return false;
            toSide.run();
            return true;
        };

        final RecyclerView.Adapter<Cell> titles = new RecyclerView.Adapter<Cell>() {
            @NonNull
            @Override
            public Cell onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                if (!posters) return channelCell();
                Cell c = posterCell(-1);
                RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(-1, -2);
                lp.setMargins(px(4), px(4), px(4), px(10));
                c.itemView.setLayoutParams(lp);
                return c;
            }

            @Override
            public void onBindViewHolder(@NonNull final Cell h, int position) {
                final Xtream.Item x = pager.at(position);
                if (x == null) {
                    // Not loaded yet (or gone in a refresh): an empty cell, never a recycled one's title and action.
                    // Its keys, Menu tip, in-place rewrites and late picture or score go with it.
                    h.itemView.setOnClickListener(null);
                    h.itemView.setOnKeyListener(null);
                    tips.remove(h.itemView);
                    if (h.name != null) {
                        rowNames.remove(h.name);
                        h.name.setText("");
                        h.name.setAlpha(1f);
                    }
                    if (h.sub != null) h.sub.setText("");
                    if (h.number != null) h.number.setText("");
                    if (h.blank != null) h.blank.setText("");
                    if (h.score != null) {
                        h.score.setTag(null);
                        h.score.setText("");
                        h.score.setVisibility(View.GONE);
                    }
                    if (h.picture != null) {
                        h.picture.setTag(R.id.icon, null);
                        h.picture.setImageDrawable(null);
                    }
                    // A channel row still shows it is selected, but no longer opens a guide or a preview.
                    if (!posters) h.itemView.setOnFocusChangeListener((v, f) -> v.setBackground(f ? lit(v, 12, Ui.FOCUS) : Kit.clear()));
                    return;
                }
                if (posters) {
                    bindPoster(h, x);
                } else {
                    // A channel whose preview failed today says so, quietly, so it can be skipped.
                    boolean dead = IptvStore.dead(IptvActivity.this, x.id);
                    h.name.setText(x.name + (IptvStore.favourite(IptvActivity.this, x.key()) ? "   ♥" : "") + (dead ? "   \u00B7  not working today" : ""));
                    h.name.setAlpha(dead ? 0.5f : 1f);
                    rowNames.put(h.name, x);
                    h.number.setText(String.valueOf(x.num));
                    if (x.icon == null || !x.icon.startsWith("http")) h.picture.setImageDrawable(HomeChannels.letters(IptvActivity.this, x.name));
                    else {
                        IptvStore.picture(x.icon, h.picture, px(60));
                        // Until (or unless) the logo arrives, the initials: a logo address that does not load left a gap.
                        if (h.picture.getDrawable() == null) {
                            h.picture.setImageDrawable(HomeChannels.letters(IptvActivity.this, x.name));
                            h.picture.setAlpha(1f);
                        }
                    }
                }
                h.itemView.setOnClickListener(v -> {
                    leftPos[kind] = h.getBindingAdapterPosition();
                    if (posters) {
                        activate(x, null);
                    } else {
                        // The channels around this one, so Up and Down in the player change channel.
                        int at = Math.max(0, h.getBindingAdapterPosition());
                        activate(x, db.rows(pager.ids, Math.max(0, at - 100), 200));
                    }
                });
                h.itemView.setOnKeyListener((v, code, e) -> {
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT && (!posters || h.getBindingAdapterPosition() % COLUMNS == 0)) {
                        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) toSide.run();
                        return true;
                    }
                    if (code != KeyEvent.KEYCODE_MENU) return false;
                    if (e.getAction() == KeyEvent.ACTION_UP) {
                        boolean now = IptvStore.toggleFavourite(IptvActivity.this, x.key());
                        notice(x.title() + (now ? " added to favourites" : " removed from favourites"));
                        notifyItemChanged(h.getBindingAdapterPosition());
                        showTip(v);
                    }
                    return true;
                });
                tip(h.itemView, () -> IptvStore.favourite(IptvActivity.this, x.key()) ? "Remove from favourites" : "Add to favourites");
                if (!posters) {
                    h.itemView.setOnFocusChangeListener((v, f) -> {
                        v.setBackground(f ? lit(v, 12, Ui.FOCUS) : Kit.clear());
                        if (f) {
                            showGuide(x, guide);
                            previewSoon(x);
                        }
                    });
                }
            }

            @Override
            public int getItemCount() {
                return pager.ids.length;
            }
        };
        list.setAdapter(titles);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                headFade.run();
            }
        });


        final Runnable load = () -> {
            final int ask = ++loadGen;
            final String section = names.get(picked[0])[0];
            final String id = sub[0] != null ? sub[0] : section, label = names.get(picked[0])[1] + (sub[0] != null ? "   \u00B7   " + sub[1] : "");
            final int order = sort[0];
            final List<String> args = new ArrayList<>();
            final String filter = filterSql(kind, args), words = filterWords(kind), rank = Xtream.rank(this);
            // The scores table is joined for a rating filter, and for films' genres (which come from it).
            final boolean wantScores = fRating[kind] > 0 || (kind == Xtream.MOVIES && !fGenre[kind].isEmpty());
            Ui.work(() -> {
                // Channels not working today go to the end of a Live list; nothing moves until the list is opened again.
                final IptvDb.Sel got = db.select(kind, id, id.equals("+") ? favourites(kind) : id.equals("~") ? IptvStore.recentChannels(this, 40) : null,
                        hide, order, filter, args, rank, posters && (wantScores || order == 3), kind == Xtream.LIVE ? IptvStore.deadToday(this) : null);
                final long[] ids = got.ids;
                main.post(() -> {
                    if (ask != loadGen || mine != gen) return;
                    final boolean held = list.hasFocus() || intoList;
                    intoList = false;
                    pager.set(got);
                    titles.notifyDataSetChanged();
                    count.setText(ids.length == 0 ? (id.equals("+") ? "No favourites yet. Press Menu on a title to add one."
                            : id.equals("~") ? "Channels you watch will be listed here."
                            : words.isEmpty() ? "Nothing here." : "Nothing here matches: " + words)
                            : String.format(Locale.US, "%s   \u00B7   %,d", label, ids.length) + (words.isEmpty() ? "" : "   \u00B7   " + words));
                    if ((leftPos[kind] > 0 || (restore && leftPos[kind] == 0)) && leftPos[kind] < ids.length) {
                        final int at = leftPos[kind];
                        list.scrollToPosition(at);
                        if (restore) list.post(() -> {
                            RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(at);
                            if (h != null) h.itemView.requestFocus();
                        });
                    } else {
                        list.scrollToPosition(0);
                        if (held) list.post(() -> {
                            RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(0);
                            if (h != null) h.itemView.requestFocus();
                            else toSide.run();
                        });
                    }
                    restore = false;
                    list.post(headFade);
                });
            });
        };

        // Search within this section only, as well as the Search screen that looks through everything.
        final TextView findButton = button("Search", () -> go(() -> searchIn(kind)));
        findButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        findButton.setPadding(px(14), px(6), px(14), px(6));
        head.addView(findButton);
        pinned.add(findButton);

        // Sorting, and for Live TV fetching the schedules of the channels in view.
        final TextView[] sortButton = new TextView[1];
        final Runnable[] resetSub = {null};
        if (!posters) {
            // Live TV: the provider's categories inside the section at the left.
            final TextView[] catButton = new TextView[1];
            catButton[0] = button("Category   \u25BE", () -> {
                final List<Xtream.Cat> in = within.get(names.get(picked[0])[0]);
                if (in == null || in.size() < 2) {
                    notice(in == null ? "This list has no categories of its own" : "This section is a single category");
                    return;
                }
                String[] options = new String[in.size() + 1];
                options[0] = "Everything in " + names.get(picked[0])[1];
                int at = 0;
                for (int i = 0; i < in.size(); i++) {
                    options[i + 1] = in.get(i).name + "   \u00B7   " + in.get(i).count;
                    if (in.get(i).id.equals(sub[0])) at = i + 1;
                }
                menu("Category", options, at, c -> {
                    sub[0] = c == 0 ? null : in.get(c - 1).id;
                    sub[1] = c == 0 ? "" : in.get(c - 1).name;
                    catButton[0].setText(c == 0 ? "Category   \u25BE" : "\u2022  " + sub[1] + "   \u25BE");
                    leftPos[kind] = -1;
                    load.run();
                });
            });
            catButton[0].setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            catButton[0].setPadding(px(14), px(6), px(14), px(6));
            catButton[0].setMaxWidth(px(230));
            catButton[0].setEllipsize(TextUtils.TruncateAt.MIDDLE);
            head.addView(catButton[0]);
            openCategory = () -> {            // the menu opens beside its own button, as when pressed
                catButton[0].requestFocus();
                catButton[0].performClick();
            };
            pinned.add(catButton[0]);
            resetSub[0] = () -> {
                sub[0] = null;
                sub[1] = "";
                catButton[0].setText("Category   \u25BE");
            };
        }
        sortButton[0] = button("Sort   \u00B7   " + SHORT_SORTS[sort[0]] + "   \u25BE", () -> {
            String[] options = new String[orders.length];
            int at = 0;
            for (int i = 0; i < orders.length; i++) {
                options[i] = IptvDb.SORTS[orders[i]];
                if (orders[i] == sort[0]) at = i;
            }
            menu("Sort by", options, at, choice -> {
                sort[0] = orders[choice];
                store.edit().putInt("iptv_order" + kind, sort[0]).apply();
                sortButton[0].setText("Sort   \u00B7   " + SHORT_SORTS[sort[0]] + "   \u25BE");
                leftPos[kind] = -1;
                load.run();
            });
        });
        sortButton[0].setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sortButton[0].setPadding(px(14), px(6), px(14), px(6));
        head.addView(sortButton[0]);
        openSort = () -> {
            sortButton[0].requestFocus();
            sortButton[0].performClick();
        };
        pinned.add(sortButton[0]);
        if (posters) {
            // Filter: first what to filter by, then its choices.
            final TextView[] filterB = new TextView[1];
            // A filter that is on shows on the button itself: a mark and how many.
            final Runnable filterLabel = () -> {
                int on = filtersOn(kind);
                filterB[0].setText(on == 0 ? "Filter   \u25BE" : "\u2022  Filter   \u00B7   " + on + " on   \u25BE");
                int quiet = on == 0 ? 0xFFFFFFFF : ACCENT;
                if (filterB[0].isFocused()) {
                    // Selected, the button is white: its words stay dark, and take this colour when the selector leaves.
                    filterB[0].setTag(R.id.icon, quiet);
                    filterB[0].setTextColor(INK);
                } else {
                    filterB[0].setTextColor(quiet);
                }
            };
            TextView filterButton = button("Filter   \u25BE", () -> {
                final List<String> genres = new ArrayList<>();
                int lookedUp = 0;
                if (kind == Xtream.SERIES) genres.addAll(db.genres(kind, 16));
                else if (kind == Xtream.MOVIES) {
                    List<String[]> g = db.lookedUpGenres(kind, 19);
                    lookedUp = Integer.parseInt(g.get(0)[1]);
                    for (int i = 1; i < g.size(); i++) genres.add(g.get(i)[0]);
                }
                final int filmsKnown = lookedUp;
                List<String> rows = new ArrayList<>(Arrays.asList("Quality   \u00B7   " + QUALITIES[fQuality[kind]], "Rating   \u00B7   " + RATINGS[fRating[kind]],
                        "Year   \u00B7   " + YEARS[fYears[kind]],
                        "Language   \u00B7   " + (Xtream.quick(this).isEmpty() ? "As in Settings" : capitalised(java.util.Collections.singletonList(Xtream.quick(this))))));
                if (!genres.isEmpty()) rows.add("Genre   \u00B7   " + (fGenre[kind].isEmpty() ? "Any genre" : fGenre[kind]));
                rows.add(CLEAR);
                final int last = rows.size() - 1, genreRow = genres.isEmpty() ? -1 : 4;
                // The filters in force are picked out in the same colour as the button that reports them.
                boolean[] inForce = new boolean[rows.size()];
                inForce[0] = fQuality[kind] > 0;
                inForce[1] = fRating[kind] > 0;
                inForce[2] = fYears[kind] > 0;
                inForce[3] = !Xtream.quick(this).isEmpty();
                if (genreRow > 0) inForce[genreRow] = !fGenre[kind].isEmpty();
                menu("Filter", rows.toArray(new String[0]), -1, inForce, what -> {
                    // After each choice the Filter menu comes back, standing on the row just set, so several
                    // filters can be set in one visit. Back closes it.
                    final Runnable reopen = () -> {
                        filterRow = what;
                        if (openFilter != null) openFilter.run();
                    };
                    final Runnable done = () -> {
                        leftPos[kind] = -1;
                        filterLabel.run();
                        load.run();
                        reopen.run();
                    };
                    // A change of language changes the categories too: the whole library is drawn again, then the menu returns.
                    final Runnable again = () -> {
                        leftPos[kind] = -1;
                        leftCat[kind] = 0;
                        refill();
                        main.post(reopen);
                    };
                    if (what == last) {
                        fQuality[kind] = fRating[kind] = fYears[kind] = 0;
                        fGenre[kind] = "";
                        boolean had = !Xtream.quick(this).isEmpty();
                        Xtream.setQuick(this, "");
                        if (had) again.run();
                        else done.run();
                        return;
                    } else if (what == 0) {
                        menu("Quality", QUALITIES, fQuality[kind], c -> {
                            fQuality[kind] = c;
                            done.run();
                        });
                    } else if (what == 1) {
                        menu("Rating", RATINGS, fRating[kind], c -> {
                            fRating[kind] = c;
                            done.run();
                        });
                    } else if (what == 2) {
                        menu("Year", YEARS, fYears[kind], c -> {
                            fYears[kind] = c;
                            done.run();
                        });
                    } else if (what == 3) {
                        pickLanguage(again);
                    } else if (what == genreRow) {
                        final List<String> all = new ArrayList<>(genres);
                        all.add(0, "Any genre");
                        // Films' genres are filled in as their scores are looked up: the heading says how far that has got.
                        String genreHead = kind == Xtream.MOVIES ? String.format(Locale.US, "Genre   \u00B7   %,d %s known so far", filmsKnown, filmsKnown == 1 ? "film" : "films") : "Genre";
                        menu(genreHead, all.toArray(new String[0]), Math.max(0, all.indexOf(fGenre[kind])), c -> {
                            fGenre[kind] = c == 0 ? "" : all.get(c);
                            done.run();
                        });
                    }
                    menuBack = reopen;                     // Back out of the choices returns to the Filter menu
                });
                // Closing the Filter menu puts the selector back on its button, wherever it was parked meanwhile.
                menuFrom = filterB[0];
                if (filterRow >= 0 && !menuRows.isEmpty()) {
                    menuAt = Math.min(filterRow, menuRows.size() - 1);
                    paintMenu();
                }
                filterRow = -1;
            });
            filterB[0] = filterButton;
            openFilter = () -> {
                filterButton.requestFocus();
                filterButton.performClick();
            };
            filterLabel.run();
            filterButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            filterButton.setPadding(px(14), px(6), px(14), px(6));
            head.addView(filterButton);
            pinned.add(filterButton);
        }
        if (!posters) {
            TextView get = button("Schedules", () -> fetchGuides(pager.ids));
            get.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            get.setPadding(px(14), px(6), px(14), px(6));
            head.addView(get);
            pinned.add(get);
        }

        // Right at the end of the line of buttons stays there: it does not jump up to the profile picture.
        if (!pinned.isEmpty()) {
            View last = pinned.get(pinned.size() - 1);
            last.setId(View.generateViewId());
            last.setNextFocusRightId(last.getId());
        }
        side.setAdapter(new RecyclerView.Adapter<Cell>() {
            @NonNull
            @Override
            public Cell onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                TextView t = text("", 14, 0xFFFFFFFF);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setPadding(px(14), px(9), px(12), px(9));
                t.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                t.setFocusable(true);
                t.setClickable(true);
                Cell c = new Cell(t);
                c.name = t;
                return c;
            }

            @Override
            public void onBindViewHolder(@NonNull final Cell h, int position) {
                final int at = position;
                h.name.setText(names.get(at)[1]);
                final Runnable paint = () -> {
                    boolean f = h.name.isFocused();
                    h.name.setBackground(f ? lit(h.name, 10, Ui.FOCUS) : at == picked[0] ? shape(10, 0x33FFFFFF, 0) : Kit.clear());
                    h.name.setTextColor(f ? INK : at == picked[0] ? 0xFFFFFFFF : 0xB8FFFFFF);
                };
                paint.run();
                final Runnable choose = () -> {
                    if (picked[0] == at) return;
                    int was = picked[0];
                    if (resetSub[0] != null) resetSub[0].run();
                    picked[0] = at;
                    leftCat[kind] = at;
                    leftPos[kind] = -1;
                    lastAt[0] = 0;
                    load.run();
                    notifyItemChanged(was);
                };
                h.name.setOnFocusChangeListener((v, f) -> {
                    paint.run();
                    if (f && picked[0] != at) {
                        // Moving down the categories fills the list for the one under the selector, after a beat.
                        main.removeCallbacksAndMessages(side);
                        main.postAtTime(choose, side, android.os.SystemClock.uptimeMillis() + 220);
                    }
                });
                final Runnable into = () -> {
                    main.removeCallbacksAndMessages(side);
                    choose.run();
                    if (pager.ids.length == 0 && picked[0] == at && count.getText().length() > 0) {
                        sortButton[0].requestFocus();
                        return;
                    }
                    RecyclerView.ViewHolder to = list.findViewHolderForAdapterPosition(lastAt[0]);
                    if (to == null || !to.itemView.requestFocus()) list.requestFocus();
                };
                h.name.setOnClickListener(v -> into.run());
                h.name.setOnKeyListener((v, code, e) -> {
                    if (code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                    if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) into.run();
                    return true;
                });
                h.name.setTag(at == picked[0] ? "first" : null);
            }

            @Override
            public int getItemCount() {
                return names.size();
            }
        });
        side.scrollToPosition(picked[0]);
        restore = backing && leftPos[kind] >= 0;
        place.run();
        if (posters && wantOpen[0]) count.setPadding(0, 0, sideW, 0);
        load.run();
    }

    /** A poster: the artwork, with the title and a quiet line under it. `widthPx` below zero fills its column. */
    private Cell posterCell(int widthPx) {
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setFocusable(true);
        card.setClickable(true);
        card.setClipChildren(false);
        final FrameLayout frame = new FrameLayout(this);
        frame.setBackground(shape(10, 0x24FFFFFF, 0));
        final ImageView pic = new Art(this);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        round(pic, 10);
        final TextView blank = text("", 13, 0xD9FFFFFF);        // the title, where there is no artwork
        blank.setGravity(Gravity.CENTER);
        blank.setPadding(px(8), 0, px(8), 0);
        blank.setMaxLines(4);
        frame.addView(blank, new FrameLayout.LayoutParams(-1, -1));
        frame.addView(pic, new FrameLayout.LayoutParams(-1, -1));
        // Scores, on a small dark tab at the foot of the artwork.
        final TextView score = text("", 11, 0xFFFFFFFF);
        score.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        score.setSingleLine(true);
        score.setEllipsize(TextUtils.TruncateAt.END);
        score.setPadding(px(6), px(2), px(6), px(2));
        score.setBackground(shape(6, 0xB3101014, 0));
        score.setVisibility(View.GONE);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        sl.setMargins(px(5), 0, px(5), px(5));
        frame.addView(score, sl);
        card.addView(frame, new LinearLayout.LayoutParams(widthPx < 0 ? -1 : widthPx, px(widthPx < 0 ? 186 : 177)));
        final TextView n = text("", 13, 0xD9FFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setPadding(px(2), px(8), px(2), 0);
        card.addView(n);
        final TextView s = text("", 11, 0x99FFFFFF);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(px(2), px(1), px(2), 0);
        card.addView(s);
        card.setPadding(px(5), px(5), px(5), px(4));
        final Cell c = new Cell(card);
        c.name = n;
        c.sub = s;
        c.picture = pic;
        c.blank = blank;
        c.frame = frame;
        c.score = score;
        // The edge and the halo are attached once and shown by their opacity. Attaching a foreground or swapping a
        // background asks Android to lay the whole screen out again; done on every move of the selector, that made
        // nine frames in ten late while scrolling.
        final GradientDrawable edge = shape(10, 0x00000000, 0);
        edge.setStroke(px(2f), 0xE6FFFFFF);
        edge.setAlpha(0);
        frame.setForeground(edge);
        final android.graphics.drawable.BitmapDrawable halo = new android.graphics.drawable.BitmapDrawable(getResources(), haloMask());
        halo.setAlpha(0);
        final android.graphics.drawable.LayerDrawable under = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{halo});
        card.setBackground(under);
        final int[] placedFor = {0, 0};
        card.setOnFocusChangeListener((v, f) -> {
            // Selected: the poster comes forward on a pool of light in its own colour, with a bright edge.
            edge.setAlpha(f ? 255 : 0);
            n.setTextColor(f ? 0xFFFFFFFF : 0xD9FFFFFF);
            card.animate().scaleX(f ? 1.07f : 1f).scaleY(f ? 1.07f : 1f).setDuration(Ui.FOCUS_MS).start();
            card.setElevation(f ? px(12) : 0);
            if (!f) {
                halo.setAlpha(0);
                return;
            }
            // The mask's solid middle is half its width and five eighths of its height: placed so that middle sits on the poster.
            int fw = frame.getWidth(), fh = frame.getHeight();
            if (fw > 0 && (fw != placedFor[0] || fh != placedFor[1])) {
                int ex = Math.round(fw * 0.5f), ey = Math.round(fh * 0.3f);
                under.setLayerInset(0, card.getPaddingLeft() - ex, card.getPaddingTop() - ey, card.getPaddingLeft() - ex,
                        card.getHeight() - card.getPaddingTop() - fh - ey);
                placedFor[0] = fw;
                placedFor[1] = fh;
            }
            halo.setColorFilter(colourOf(pic), android.graphics.PorterDuff.Mode.SRC_IN);
            halo.setAlpha(pic.getDrawable() == null ? 50 : 120);          // no artwork yet: a faint plain light
        });
        return c;
    }

    private static android.graphics.Bitmap halo;

    /**
     * The shape of a poster's glow, made once: a rounded rectangle blurred until its edge fades to nothing well
     * inside the picture's bounds, so the glow never ends in a hard line. Only its transparency is used.
     */
    private static android.graphics.Bitmap haloMask() {
        if (halo == null) {
            halo = android.graphics.Bitmap.createBitmap(160, 216, android.graphics.Bitmap.Config.ALPHA_8);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setMaskFilter(new android.graphics.BlurMaskFilter(22f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            new android.graphics.Canvas(halo).drawRoundRect(new android.graphics.RectF(40, 40.5f, 120, 175.5f), 12, 12, p);
        }
        return halo;
    }

    /** The colour a picture mostly is, made a little more vivid: what its glow is lit with. Theme colour if none yet. */
    private static int colourOf(ImageView pic) {
        try {
            android.graphics.drawable.Drawable dr = pic.getDrawable();
            if (!(dr instanceof android.graphics.drawable.BitmapDrawable)) return 0xFFFFFFFF;
            android.graphics.Bitmap one = android.graphics.Bitmap.createScaledBitmap(((android.graphics.drawable.BitmapDrawable) dr).getBitmap(), 1, 1, true);
            float[] hsv = new float[3];
            android.graphics.Color.colorToHSV(one.getPixel(0, 0), hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.6f + 0.15f);
            hsv[2] = Math.max(0.75f, hsv[2]);
            return android.graphics.Color.HSVToColor(hsv);
        } catch (Throwable t) {
            return 0xFFFFFFFF;
        }
    }

    /** What stands for a title whichever version of it is shown: its kind, name and year. */
    private static String titleKey(Xtream.Item x) {
        return x.kind + "|" + Xtream.identity(x.clean) + "|" + x.year;
    }

    private final android.util.LruCache<String, String[]> metaNear = new android.util.LruCache<>(600);
    private final java.util.concurrent.ExecutorService lookups = java.util.concurrent.Executors.newFixedThreadPool(2);

    /**
     * What Watch Next's source says about a title: {IMDb score, Tomatometer, poster address, genres}, each possibly
     * empty. Looked up once per title and kept on the stick. May use the network: call it off the main thread.
     * Null when the lookup could not be made (offline): nothing is remembered then, so it is tried again.
     */
    private String[] meta(Xtream.Item x) {
        return meta(x, false);
    }

    /**
     * As above. `forGenres` (the background score filler only): a film looked up before genres were kept is asked
     * once more, so it can be found by genre; its saved scores stay if that cannot be done or finds nothing now.
     */
    private String[] meta(Xtream.Item x, boolean forGenres) {
        String key = titleKey(x);
        String[] had = metaNear.get(key);
        if (had == null) had = db.meta(key);
        final String[] old = had;
        if (forGenres && had != null && x.kind == Xtream.MOVIES && had.length > 3 && had[3] == null) had = null;
        if (had == null) {
            try {
                String[] h = pick(x, x.clean, Charts.lookup(Profiles.prefs(this), x.clean));
                if (h == null) {
                    // A name that ends in a language ("Satya Hindi") is asked for again without it.
                    String shorter = withoutLanguage(x.clean);
                    if (shorter != null) h = pick(x, shorter, Charts.lookup(Profiles.prefs(this), shorter));
                }
                if (h != null) had = new String[]{h[5], h[2], h.length > 6 ? h[6] : "", h.length > 7 ? h[7] : ""};
                else if (old != null) had = new String[]{old[0], old[1], old[2], ""};     // no match now: the old scores stay
                else had = new String[]{"", "", "", ""};
                db.saveMeta(key, had[0], had[1], had[2], had[3]);
            } catch (Exception e) {
                // Could not be asked (offline, slowed down): a screen keeps what was known; the filler is told it
                // failed (null), so it backs off instead of asking again at once.
                return forGenres ? null : old;
            }
        }
        metaNear.put(key, had);
        return had;
    }

    /** `name` without a language's name at its end ("Satya Hindi" gives "Satya"), or null if it has none. */
    static String withoutLanguage(String name) {
        String low = name.toLowerCase(Locale.US);
        for (String w : Xtream.languageWords()) {
            if (low.endsWith(" " + w) && low.length() > w.length() + 3) return name.substring(0, name.length() - w.length() - 1).trim();
        }
        return null;
    }

    /**
     * The catalogue's entry for the title `x`, from what a search for `name` returned; null if none fits. The same
     * name and the same year first. Then the same name a year either side or with no year (catalogues disagree by
     * a year; but a film and its remake a year apart are different films, so the exact year always wins). Last,
     * the same year with a name that only adds or drops a subtitle.
     */
    static String[] pick(Xtream.Item x, String name, List<String[]> hits) {
        String want = Xtream.plain(name);
        // The same name: the same year wins outright. A year either side (or no year given) counts only when
        // exactly one entry is that close; between two it would be a guess, and a wrong film is worse than none.
        String[] close = null;
        int closeOnes = 0;
        for (String[] h : hits) {
            if (h[3].startsWith("ts") != (x.kind == Xtream.SERIES) || !Xtream.plain(h[0]).equals(want)) continue;
            if (!x.year.isEmpty() && x.year.equals(h[1])) return h;
            if (x.year.isEmpty() || h[1].isEmpty() || Math.abs(Integer.parseInt(x.year) - Integer.parseInt(h[1])) == 1) {
                close = h;
                closeOnes++;
            }
        }
        if (closeOnes == 1) return close;
        if (closeOnes > 1) return null;
        // A subtitle added or dropped ("Dune" for "Dune: Part One"): only with the same year, only when exactly one
        // entry fits, and never when the difference starts with a number (that is a sequel, a different film).
        String[] only = null;
        int fits = 0;
        for (String[] h : hits) {
            if (h[3].startsWith("ts") != (x.kind == Xtream.SERIES) || x.year.isEmpty() || !x.year.equals(h[1])) continue;
            String theirs = Xtream.plain(h[0]);
            String longer = theirs.length() > want.length() ? theirs : want, shorter = longer == theirs ? want : theirs;
            if (shorter.length() < 4 || longer.length() == shorter.length() || !longer.startsWith(shorter)) continue;
            if (Character.isDigit(longer.charAt(shorter.length()))) continue;
            only = h;
            fits++;
        }
        return fits == 1 ? only : null;
    }

    /** Where the provider gives a title no artwork (or a dead address), the poster Watch Next's source has for it. */
    private java.util.concurrent.Callable<String> art(final Xtream.Item x) {
        return () -> {
            String[] m = meta(x);
            return m == null ? "" : m[2];
        };
    }

    private volatile boolean filling;
    /** Counts searches typed, so only the latest one's answer is drawn. */
    private int searchGen;
    /** Which run of the score filler is the current one: an older run that wakes up stops itself. */
    private final java.util.concurrent.atomic.AtomicInteger fillRun = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long fillNotBefore;

    /**
     * Looks up the scores of the titles that have none yet, newest additions first, about one a second, for as
     * long as this screen is in front (not during playback). With them, lists can be filtered and ordered by
     * IMDb and Rotten Tomatoes across the whole library, not only the titles whose posters have been seen.
     */
    private void fillScores() {
        if (filling || System.currentTimeMillis() < fillNotBefore || !Xtream.signedIn(this)
                || !Profiles.prefs(this).getBoolean("iptv_scores_fill", true)) return;
        filling = true;
        final int run = fillRun.incrementAndGet();
        Ui.work(() -> {
            int failed = 0;
            try {
                Thread.sleep(6000);                                 // the screen settles first
                while (filling && run == fillRun.get() && failed < 3) {
                    List<Xtream.Item> next = db.lacking(40, Xtream.languageFilter(this));
                    if (next.isEmpty()) break;
                    for (Xtream.Item x : next) {
                        if (!filling || run != fillRun.get() || failed >= 3) break;
                        failed = meta(x, true) == null ? failed + 1 : 0;   // null: the lookup could not be made (offline, or asked to slow down)
                        Thread.sleep(1100);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                // Three lookups in a row could not be made (offline, or asked to slow down): leave it for ten minutes.
                if (failed >= 3) fillNotBefore = System.currentTimeMillis() + 10 * 60_000L;
                if (run == fillRun.get()) filling = false;          // a newer run carries on
            }
        });
    }

    private static final String[] QUALITY = {"", "HD", "Full HD", "4K"};
    /** The orders in a word or two, for the Sort button (as IptvDb.SORTS). */
    private static final String[] SHORT_SORTS = {"Newest added", "Newest year", "Oldest year", "Best rated", "A to Z", "Z to A", "Provider's"};

    private static final java.util.regex.Pattern ADULT = java.util.regex.Pattern.compile("adult|xxx|18\\s*\\+", java.util.regex.Pattern.CASE_INSENSITIVE);
    /** Live TV's sections: a name and what a category's name must contain to belong. A category may sit in several. */
    private static final String[][] LIVE_SECTIONS = {
            {"Sports", "sport|\\bepl\\b|\\bnfl\\b|\\bmlb\\b|\\bnba\\b|\\bnhl\\b|ppv|\\bufc\\b|cricket|football|league pass"},
            {"News", "news"},
            {"Kids", "kids|cartoon|children"},
            {"Movies", "movie|cinema|film"},
            {"Music", "music|singers|songs"},
            {"Entertainment", "entertainment|general|web series|drama|bigg boss|\\| tv$"},
            {"Documentary", "documentary|docu"},
            {"4K", "\\b4k\\b|2160|\\buhd\\b"},
            {"India", "^(india|hindi|punjabi|tamil|telugu|malayalam|kannada|marathi|gujarati|bengali|odia|assamese|bhojpuri|bigg boss)\\b|sports \\| india|cricket"},
            {"Pakistan", "^pakistan"},
            {"UK", "^uk\\b|uk sports|uk mix|sky uk|\\bepl\\b|\\buk\\b"},
            {"USA", "^usa\\b|\\bnfl\\b|\\bmlb\\b|\\bnba\\b|espn|^english"},
            {"Canada", "^canada|\\btsn\\b|\\bcbc\\b"},
            {"Europe", "^europe"},
            {"Middle East", "^middle east|arabic"},
            {"Asia & Pacific", "^asia"},
            {"Africa & Americas", "^africa|^south america|caribbean|brasil|latin"},
            {"Religious", "religious|islamic|christian|devotional"},
    };

    /** A set of categories as one selection for the store: "#id,id,id". */
    private static String sectionId(List<Xtream.Cat> in) {
        StringBuilder b = new StringBuilder("#");
        for (Xtream.Cat c : in) b.append(b.length() > 1 ? "," : "").append(c.id);
        return b.toString();
    }

    /**
     * Channel categories gathered into sections: first one for each language the owner chose, then by what the
     * channels are, then by where they are from, and last whatever fits nowhere. Each is {name, its categories}.
     */
    private static List<Object[]> liveSections(List<Xtream.Cat> cats, List<String> languages) {
        List<Object[]> out = new ArrayList<>();
        java.util.Set<String> placed = new java.util.HashSet<>();
        for (String l : languages) {
            List<Xtream.Cat> in = new ArrayList<>();
            for (Xtream.Cat c : cats) if (!ADULT.matcher(c.name).find() && Xtream.language(c.name, true).equals(l)) in.add(c);
            if (in.isEmpty()) continue;
            out.add(new Object[]{capitalised(java.util.Collections.singletonList(l)), in});
            for (Xtream.Cat c : in) placed.add(c.id);
        }
        for (String[] sec : LIVE_SECTIONS) {
            java.util.regex.Pattern want = java.util.regex.Pattern.compile(sec[1], java.util.regex.Pattern.CASE_INSENSITIVE);
            List<Xtream.Cat> in = new ArrayList<>();
            for (Xtream.Cat c : cats) if (!ADULT.matcher(c.name).find() && want.matcher(c.name.trim()).find()) in.add(c);
            if (in.isEmpty()) continue;
            out.add(new Object[]{sec[0], in});
            for (Xtream.Cat c : in) placed.add(c.id);
        }
        List<Xtream.Cat> rest = new ArrayList<>();
        for (Xtream.Cat c : cats) if (!placed.contains(c.id)) rest.add(c);
        if (!rest.isEmpty()) out.add(new Object[]{"Other", rest});
        return out;
    }

    /** One version of a title in a few words: its language and its picture quality. */
    /** The same, short enough to sit under a round button: the language over the quality ("English" / "4K"). */
    private static String versionCaption(Xtream.Item x) {
        String lang = x.lang.isEmpty() ? "" : capitalised(java.util.Collections.singletonList(x.lang));
        String q = x.q < 0 ? "Cinema copy" : x.q > 0 ? QUALITY[x.q] : "";
        if (lang.isEmpty() && q.isEmpty()) return "Version";
        return lang.isEmpty() ? q : q.isEmpty() ? lang : lang + "\n" + q;
    }

    private static String versionLabel(Xtream.Item x) {
        List<String> parts = new ArrayList<>();
        if (!x.lang.isEmpty()) parts.add(capitalised(java.util.Collections.singletonList(x.lang)));
        if (x.q < 0) parts.add("Filmed in a cinema");
        else if (x.q > 0) parts.add(QUALITY[x.q]);
        if (parts.isEmpty()) {
            String notes = Xtream.notes(x.name);
            parts.add(notes.isEmpty() ? "Standard" : notes);
        }
        return TextUtils.join("   \u00B7   ", parts);
    }

    /** IMDb's yellow; Rotten Tomatoes' red for a fresh score (60% and up) and green for a rotten one. */
    private static final int IMDB = 0xFFF5C518, FRESH = 0xFFFF6B5E, ROTTEN = 0xFF8FD16A;

    private static void tint(android.text.SpannableStringBuilder b, String words, int colour) {
        int at = b.length();
        b.append(words);
        b.setSpan(new Ui.Tint(colour), at, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** The two scores as coloured words; `labels` 2 writes the names in full, 1 short, 0 leaves only the numbers. */
    private static CharSequence scoreWords(String imdb, String tomato, int labels, String gap) {
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        if (imdb != null && !imdb.isEmpty()) tint(b, (labels > 0 ? "IMDb" + (labels == 3 ? "  " : " ") : "") + imdb, IMDB);
        if (tomato != null && !tomato.isEmpty()) {
            if (b.length() > 0) b.append(gap);
            int colour = Integer.parseInt(tomato) >= 60 ? FRESH : ROTTEN;
            tint(b, (labels == 3 ? "Rotten Tomatoes  " : labels == 2 ? "RT " : "") + tomato + "%", colour);
        }
        return b;
    }

    private void showScore(Cell h, Xtream.Item x, String[] m) {
        String imdb = m == null ? "" : m[0], tomato = m == null ? "" : m[1];
        CharSequence words = scoreWords(imdb, tomato, 2, "  \u00B7  ");
        if (words.length() == 0 && x.rating > 0) words = "\u2605 " + String.format(Locale.US, "%.1f", x.rating);
        // The tab never runs past the artwork. Where both names do not fit it keeps "IMDb" and lets the percentage
        // speak for Rotten Tomatoes by its colour; on the narrowest posters, the two coloured numbers alone.
        float room = (h.frame != null && h.frame.getWidth() > 0 ? h.frame.getWidth() : px(108)) - px(23);
        for (int labels = 1; labels >= 0 && h.score.getPaint().measureText(words, 0, words.length()) > room; labels--) {
            words = scoreWords(imdb, tomato, labels, labels == 1 ? " \u00B7 " : "  \u00B7  ");
        }
        h.score.setText(words);
        h.score.setVisibility(words.length() == 0 ? View.GONE : View.VISIBLE);
    }

    /**
     * The one Menu shortcut for a title or a channel, wherever it is shown: favourite, or not. Lists that need
     * more (Continue Watching) set their own; the shortcut line at the bottom says what Menu will do.
     */
    private void favouriteOnMenu(final View v, final Xtream.Item x, final Runnable after) {
        v.setOnKeyListener((view, code, e) -> {
            if (code != KeyEvent.KEYCODE_MENU) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) {
                boolean now = IptvStore.toggleFavourite(IptvActivity.this, x.key());
                notice(x.title() + (now ? " added to favourites" : " removed from favourites"));
                if (after != null) after.run();
                showTip(view);
            }
            return true;
        });
        tip(v, () -> IptvStore.favourite(IptvActivity.this, x.key()) ? "Remove from favourites" : "Add to favourites");
    }

    private void bindPoster(final Cell h, final Xtream.Item x) {
        favouriteOnMenu(h.itemView, x, () -> h.name.setText(x.clean + (IptvStore.favourite(this, x.key()) ? "  ♥" : "")));
        h.name.setText(x.clean + (IptvStore.favourite(this, x.key()) ? "  ♥" : ""));
        // Under the name: the year, then either how many versions there are or what this one is.
        String what = x.versions > 1 ? x.versions + " versions" : Xtream.notes(x.name);
        h.sub.setText(x.year + (what.isEmpty() ? "" : (x.year.isEmpty() ? "" : "   ·   ") + what));
        h.blank.setText(x.clean);
        IptvStore.picture(x.icon, h.picture, px(150), titleKey(x), art(x));
        if (h.score == null) return;
        final String key = titleKey(x);
        h.score.setTag(key);
        String[] near = metaNear.get(key);
        showScore(h, x, near);
        if (near != null) return;
        // Scores are asked for only once the poster has stayed on screen for a moment, two at a time.
        main.postDelayed(() -> {
            if (!key.equals(h.score.getTag()) || !h.itemView.isAttachedToWindow()) return;
            lookups.execute(() -> {
                final String[] got = meta(x);
                main.post(() -> {
                    if (got != null && key.equals(h.score.getTag())) showScore(h, x, got);
                });
            });
        }, 400);
    }

    private Cell channelCell() {
        final LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(12), px(8), px(14), px(8));
        r.setFocusable(true);
        r.setClickable(true);
        TextView num = text("", 12, 0x99FFFFFF);
        num.setGravity(Gravity.END);
        r.addView(num, new LinearLayout.LayoutParams(px(44), -2));
        ImageView pic = new ImageView(this);
        pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(px(40), px(28));
        pl.setMargins(px(12), 0, px(12), 0);
        r.addView(pic, pl);
        TextView n = text("", 15, 0xFFFFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        r.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
        Cell c = new Cell(r);
        c.name = n;
        c.number = num;
        c.picture = pic;
        return c;
    }

    /** The selected channel's schedule, once the selector has rested on it for a moment. */
    private void showGuide(final Xtream.Item x, final LinearLayout pane) {
        main.removeCallbacksAndMessages(pane);
        pane.setTag(R.id.still_id, x.id);                 // the channel this card is for now
        main.postAtTime(() -> Ui.work(() -> {
            final List<IptvDb.Show> shows = Xtream.schedule(this, x.id, false);
            main.post(() -> {
                // A slow answer for a channel the selector has left must not cover the one it is on now.
                if (!pane.isAttachedToWindow() || !x.id.equals(pane.getTag(R.id.still_id))) return;
                pane.removeAllViews();
                TextView name = text(x.name, 16, 0xFFFFFFFF);
                name.setMaxLines(2);
                pane.addView(name);
                if (shows.isEmpty()) {
                    TextView none = text("Your provider has no schedule for this channel.", 13, 0x99FFFFFF);
                    none.setPadding(0, px(10), 0, 0);
                    pane.addView(none);
                    return;
                }
                SimpleDateFormat at = new SimpleDateFormat("h:mm a", Locale.US);
                long now = System.currentTimeMillis();
                boolean later = false;
                for (int i = 0; i < Math.min(7, shows.size()); i++) {
                    IptvDb.Show s = shows.get(i);
                    boolean on = s.start <= now;
                    if (on || !later) {
                        TextView cap = caption(on ? "NOW" : "NEXT");
                        cap.setPadding(0, px(i == 0 ? 14 : 16), 0, px(4));
                        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                        pane.addView(cap);
                        if (!on) later = true;
                    }
                    TextView t = text(s.title, on ? 15 : 13, on ? 0xFFFFFFFF : 0xD9FFFFFF);
                    t.setMaxLines(2);
                    t.setPadding(0, on ? 0 : px(6), 0, 0);
                    pane.addView(t);
                    TextView when = text(at.format(new Date(s.start)) + (on ? "  to  " + at.format(new Date(s.stop)) : ""), 11, 0x99FFFFFF);
                    when.setPadding(0, px(2), 0, 0);
                    pane.addView(when);
                    if (on) {
                        if (s.stop > s.start) {
                            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, px(3));
                            bl.topMargin = px(8);
                            pane.addView(progress((now - s.start) / (float) (s.stop - s.start)), bl);
                        }
                        if (!s.about.isEmpty()) {
                            TextView about = text(s.about, 12, 0xB8FFFFFF);
                            about.setMaxLines(4);
                            about.setEllipsize(TextUtils.TruncateAt.END);
                            about.setLineSpacing(0f, 1.2f);
                            about.setPadding(0, px(8), 0, 0);
                            pane.addView(about);
                        }
                    }
                }
            });
        }), pane, android.os.SystemClock.uptimeMillis() + 450);
    }

    /** Downloads the schedules of the channels in the list showing (up to 150), so they are there offline. */
    private void fetchGuides(final long[] ids) {
        if (ids.length == 0) return;
        final int n = Math.min(150, ids.length);
        notice("Downloading schedules for " + n + " channels…");
        Ui.work(() -> {
            final List<Xtream.Item> channels = db.rows(ids, 0, n);
            final java.util.concurrent.atomic.AtomicInteger found = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(3);
            for (final Xtream.Item x : channels) {
                pool.execute(() -> {
                    if (!Xtream.schedule(this, x.id, true).isEmpty()) found.incrementAndGet();
                });
            }
            pool.shutdown();
            try {
                pool.awaitTermination(4, java.util.concurrent.TimeUnit.MINUTES);
            } catch (InterruptedException ignored) {
            }
            main.post(() -> notice(found.get() == 0 ? "Your provider has no schedules for these channels"
                    : "Schedules saved for " + found.get() + " of " + n + " channels"));
        });
    }

    /** OK on something: a channel plays (with its neighbours, for channel up and down); a title opens its page. */
    private void activate(Xtream.Item x, List<Xtream.Item> around) {
        stopPreview();                    // the player needs the provider's connection the preview was using
        if (x.kind != Xtream.LIVE) {
            go(() -> title(x));
            return;
        }
        List<IptvPlayer.Entry> queue = new ArrayList<>();
        int index = 0;
        List<Xtream.Item> channels = around == null || around.isEmpty() ? java.util.Collections.singletonList(x) : around;
        for (Xtream.Item c : channels) {
            if (c.kind != Xtream.LIVE) continue;
            if (c.id.equals(x.id)) index = queue.size();
            queue.add(IptvPlayer.Entry.live(this, c));
        }
        returning = true;
        IptvPlayer.start(this, queue, index);
    }

    // ---- Search ----------------------------------------------------------------------------------------

    private void searchTab() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        content.addView(col, new FrameLayout.LayoutParams(-1, -1));
        searchInto(col, -1, 64);
    }

    /** What was last looked for inside Live TV, Movies and Series (by kind), each kept apart from the Search screen's. */
    private final String[] sectionSearch = {"", "", ""};

    /** Search inside one section (Live TV, Movies or Series), from the Search button on its line of buttons. */
    private void searchIn(int kind) {
        String what = kind == Xtream.LIVE ? "Live TV" : kind == Xtream.MOVIES ? "Movies" : "Series";
        LinearLayout col = page("Search " + what, "Back: return");
        searchInto(col, kind, 0);
        final View box = col.findViewWithTag("first");
        if (box != null) main.post(box::requestFocus);
    }

    /** A search box and its results; `only` is one kind, or -1 for channels, films and series together. */
    private void searchInto(LinearLayout col, final int only, int leftDp) {
        final int mine = gen;
        final boolean all = only < 0;
        final EditText box = field(all ? "Search channels, films and series" : only == Xtream.LIVE ? "Search channels"
                : only == Xtream.MOVIES ? "Search films" : "Search series", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.setText(all ? lastSearch : sectionSearch[only]);
        box.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        box.setTag("first");
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(px(560), px(48));
        bl.setMargins(px(leftDp), px(all ? 4 : 18), 0, 0);
        col.addView(box, bl);
        final TextView tip = text("Press OK to type, or hold the microphone button on the remote and say it.", 12, 0x99FFFFFF);
        tip.setPadding(px(leftDp + 2), px(10), 0, px(4));
        col.addView(tip);
        final FrameLayout results = new FrameLayout(this);
        results.setClipChildren(false);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, 0, 1f);
        rl.setMargins(-px(64 - leftDp), 0, -px(64 - leftDp), 0);        // the rows bring their own left margin
        col.addView(results, rl);
        final Runnable run = () -> {
            final String q = box.getText().toString().trim();
            if (q.length() < 2) return;
            if (all) lastSearch = q;
            else sectionSearch[only] = q;
            tip.setText("Searching…");
            final int asked = ++searchGen;
            Ui.work(() -> {
                // A search looks at the whole library, whatever languages the lists are narrowed to: asking for a
                // title by name is reason enough to show it. The owner's languages still decide which version leads.
                final String rank = Xtream.rank(this);
                final int most = all ? 30 : 60;
                final List<Xtream.Item> none = new ArrayList<>();
                final List<Xtream.Item> films = all || only == Xtream.MOVIES ? db.search(q, Xtream.MOVIES, most, "", rank) : none,
                        shows = all || only == Xtream.SERIES ? db.search(q, Xtream.SERIES, most, "", rank) : none,
                        live = all || only == Xtream.LIVE ? db.search(q, Xtream.LIVE, most) : none;
                main.post(() -> {
                    // Only the latest words: a slower search for "ba" must not cover the one for "batman".
                    if (mine != gen || asked != searchGen || !results.isAttachedToWindow()) return;
                    results.removeAllViews();
                    int total = films.size() + shows.size() + live.size();
                    tip.setText(total == 0 ? "Nothing in your lists matches “" + q + "”." : "Results for “" + q + "”");
                    if (total == 0) return;
                    LinearLayout body = scrolling(results, 0);
                    View firstHit = null;
                    Object[][] rows = {{"Films", films}, {"Series", shows}};
                    for (Object[] r : rows) {
                        @SuppressWarnings("unchecked") List<Xtream.Item> list = (List<Xtream.Item>) r[1];
                        if (list.isEmpty()) continue;
                        LinearLayout strip = strip(body, (String) r[0]);
                        for (final Xtream.Item x : list) {
                            Cell c = posterCell(px(118));
                            bindPoster(c, x);
                            c.itemView.setOnClickListener(v -> activate(x, null));
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(130), -2);
                            lp.setMarginEnd(px(8));
                            strip.addView(c.itemView, lp);
                            if (firstHit == null) firstHit = c.itemView;
                        }
                    }
                    if (!live.isEmpty()) {
                        LinearLayout strip = strip(body, "Channels");
                        for (final Xtream.Item x : live) {
                            View card = wide(x.name, "Channel " + x.num, x.icon, 0f, () -> activate(x, live));
                        favouriteOnMenu(card, x, null);
                            strip.addView(card);
                            if (firstHit == null) firstHit = card;
                        }
                    }
                    if (firstHit != null) firstHit.requestFocus();
                });
            });
        };
        box.setOnEditorActionListener((v, action, e) -> {
            run.run();
            return true;
        });
        if (box.getText().toString().trim().length() >= 2) run.run();
    }

    // ---- Settings --------------------------------------------------------------------------------------

    /** A settings row: its name at the left, its value at the right; white when selected. Not selectable without `press`. */
    private LinearLayout setting(LinearLayout body, String name, String value, final Runnable press) {
        final LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(18), px(13), px(18), px(13));
        final TextView n = text(name, 15, 0xFFFFFFFF);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView v = text(value, 14, 0xB8FFFFFF);
        v.setPadding(px(20), 0, 0, 0);
        r.addView(v);
        if (press != null) {
            TextView arrow = text("›", 18, 0x80FFFFFF);
            arrow.setPadding(px(14), 0, 0, px(2));
            r.addView(arrow);
        }
        r.setBackground(idle(r, 14));
        r.setFocusable(press != null);
        r.setClickable(press != null);
        r.setOnFocusChangeListener((x, f) -> {
            r.setBackground(f ? lit(r, 14, Ui.FOCUS) : idle(r, 14));
        });
        if (press != null) r.setOnClickListener(x -> press.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(640), -2);
        lp.bottomMargin = px(8);
        body.addView(r, lp);
        return r;
    }

    private static void value(LinearLayout row, String s) {
        ((TextView) row.getChildAt(1)).setText(s);
    }

    private void settingsTab() {
        LinearLayout body = scrolling(content, 0);
        body.setPadding(px(64) + px(40), px(18), px(40), px(60));
        final SimpleDateFormat day = new SimpleDateFormat("d MMM, h:mm a", Locale.US);
        long oldest = Long.MAX_VALUE;
        for (int k = 0; k < 3; k++) oldest = Math.min(oldest, Xtream.fetchedAt(this, k));
        TextView cap = caption("YOUR LISTS");
        cap.setPadding(px(4), 0, 0, px(8));
        body.addView(cap);
        LinearLayout first = setting(body, "Refresh lists now", Xtream.busy ? "Working…" : oldest > 0 ? "Last  " + day.format(new Date(oldest)) : "Never fetched", () -> {
            if (Xtream.busy) {
                notice("Already fetching");
                return;
            }
            notice("Fetching your lists. You can keep using the app.");
            Xtream.refresh(this, false, null);
        });
        first.setTag("first");
        final int[] choices = {0, 3, 7};
        final String[] names = {"Never", "Every 3 days", "Every week"};
        final LinearLayout[] auto = new LinearLayout[1];
        int have = Xtream.autoDays(this);
        auto[0] = setting(body, "Refresh by itself", names[have == 0 ? 0 : have <= 3 ? 1 : 2], () -> {
            int now = Xtream.autoDays(this), at = ((now == 0 ? 0 : now <= 3 ? 1 : 2) + 1) % 3;
            Xtream.prefs(this).edit().putInt("auto_days", choices[at]).apply();
            value(auto[0], names[at]);
        });
        List<String> speak = Xtream.chosen(this);
        setting(body, "Languages", speak.isEmpty() ? "All" : speak.size() <= 3 ? capitalised(speak) : speak.size() + " chosen", () -> go(this::languages));
        setting(body, "Hide categories", hidden(0).size() + hidden(1).size() + hidden(2).size() + " hidden", () -> go(this::hideCategories));
        TextView note = text("Lists are fetched when you add the account, when you ask, and at most as often as you choose here. Opening the app never fetches them.", 12, 0x99FFFFFF);
        note.setPadding(px(4), px(4), px(340), px(18));
        body.addView(note);

        cap = caption("SPORT");
        cap.setPadding(px(4), 0, 0, px(8));
        body.addView(cap);
        final LinearLayout[] sportRow = new LinearLayout[1];
        sportRow[0] = setting(body, "Sports scores on Home", Profiles.prefs(this).getBoolean("sport_on", true) ? "On" : "Off", () -> {
            boolean on = !Profiles.prefs(this).getBoolean("sport_on", true);
            Profiles.prefs(this).edit().putBoolean("sport_on", on).apply();
            value(sportRow[0], on ? "On" : "Off");
        });
        final LinearLayout[] autoRow = new LinearLayout[1];
        autoRow[0] = setting(body, "Track live games by themselves", Sports.autoTrack(Profiles.prefs(this)) ? "On" : "Off", () -> {
            boolean on = !Sports.autoTrack(Profiles.prefs(this));
            Profiles.prefs(this).edit().putBoolean("sport_auto", on).apply();
            value(autoRow[0], on ? "On" : "Off");
        });
        setting(body, "Your teams", Sports.teams(Profiles.prefs(this)).size() + " followed", () -> go(this::teamsPage));
        TextView sportNote = text("Your teams' games show at the end of Home. A tracked game moves to the top, and a small note tells its score while you browse. Menu on a game tracks it; with Track live games on, every live game of your teams is tracked.", 12, 0x99FFFFFF);
        sportNote.setPadding(px(4), px(4), px(340), px(18));
        body.addView(sportNote);

        cap = caption("PLAYBACK");
        cap.setPadding(px(4), 0, 0, px(8));
        body.addView(cap);
        final SharedPreferences store = Profiles.prefs(this);
        final boolean can = Xtream.connections(this) >= 2;
        final LinearLayout[] previews = new LinearLayout[1];
        previews[0] = setting(body, "Preview pictures while scrubbing", can ? (store.getBoolean("iptv_previews", true) ? "On" : "Off")
                : store.getBoolean("iptv_previews_try", false) ? "Trying anyway" : "Off: account allows 1 stream", () -> {
            if (!can) {
                // A preview is read over a second connection. On a one-stream account that may fail, or may cut the film.
                boolean on = !store.getBoolean("iptv_previews_try", false);
                store.edit().putBoolean("iptv_previews_try", on).apply();
                value(previews[0], on ? "Trying anyway" : "Off: account allows 1 stream");
                if (on) notice("Previews will be tried. If a film stops while you scrub, switch this off again.");
                return;
            }
            boolean on = !store.getBoolean("iptv_previews", true);
            store.edit().putBoolean("iptv_previews", on).apply();
            value(previews[0], on ? "On" : "Off");
        });
        final LinearLayout[] scoreRow = new LinearLayout[1];
        final java.util.function.Supplier<String> scoreWords = () -> store.getBoolean("iptv_scores_fill", true)
                ? String.format(Locale.US, "On   \u00B7   %,d titles looked up", db.metaCount()) : "Off";
        scoreRow[0] = setting(body, "IMDb and Rotten Tomatoes scores", scoreWords.get(), () -> {
            boolean on = !store.getBoolean("iptv_scores_fill", true);
            store.edit().putBoolean("iptv_scores_fill", on).apply();
            if (on) fillScores();
            else filling = false;
            value(scoreRow[0], scoreWords.get());
        });
        // Which audio and subtitles every title starts with (a title's own choice, once made, still wins).
        final List<String> langNames = new ArrayList<>();
        langNames.add("english");
        for (String l : Xtream.chosen(this)) if (!langNames.contains(l)) langNames.add(l);
        final LinearLayout[] audioRow = new LinearLayout[1], subRow = new LinearLayout[1];
        audioRow[0] = setting(body, "Audio language", langWord(store.getString("iptv_audio_lang", ""), "As the stream says"), () -> {
            final String[] langLabels = new String[langNames.size() + 1];
            final String[] langIsos = new String[langLabels.length];
            langLabels[0] = "As the stream says";
            langIsos[0] = "";
            for (int i = 0; i < langNames.size(); i++) {
                langLabels[i + 1] = capitalised(java.util.Collections.singletonList(langNames.get(i)));
                langIsos[i + 1] = isoOf(langNames.get(i));
            }
            int now = java.util.Arrays.asList(langIsos).indexOf(store.getString("iptv_audio_lang", ""));
            menu("Audio language", langLabels, Math.max(0, now), c -> {
                store.edit().putString("iptv_audio_lang", langIsos[c]).apply();
                value(audioRow[0], langLabels[c]);
            });
        });
        subRow[0] = setting(body, "Subtitles", langWord(store.getString("iptv_sub_lang", ""), "Off"), () -> {
            final String[] langLabels = new String[langNames.size() + 1];
            final String[] langIsos = new String[langLabels.length];
            langLabels[0] = "Off";
            langIsos[0] = "";
            for (int i = 0; i < langNames.size(); i++) {
                langLabels[i + 1] = capitalised(java.util.Collections.singletonList(langNames.get(i))) + ", when there are some";
                langIsos[i + 1] = isoOf(langNames.get(i));
            }
            int now = java.util.Arrays.asList(langIsos).indexOf(store.getString("iptv_sub_lang", ""));
            menu("Subtitles", langLabels, Math.max(0, now), c -> {
                store.edit().putString("iptv_sub_lang", langIsos[c]).apply();
                value(subRow[0], c == 0 ? "Off" : capitalised(java.util.Collections.singletonList(langNames.get(c - 1))));
            });
        });
        setting(body, "Subtitles from OpenSubtitles", OpenSubs.ready(this) ? "Your key is set" : "Not set up",
                () -> go(this::openSubsPage));
        setting(body, "Clear Continue Watching", "", () -> {
            store.edit().remove("iptv_seen").apply();
            notice("Continue Watching is empty");
        });
        setting(body, "Clear saved pictures", "", () -> {
            IptvStore.clearPictureStore(this);
            notice("Saved pictures cleared");
        });

        cap = caption("ACCOUNT");
        cap.setPadding(px(4), px(14), 0, px(8));
        body.addView(cap);
        String until = Xtream.accountLine(this).replace(Xtream.user(this), "").replace("   ·   ", "").trim();
        setting(body, Xtream.user(this), (until.isEmpty() ? "" : until + "   ·   ") + Xtream.connections(this)
                + (Xtream.connections(this) == 1 ? " stream at a time" : " streams at a time"), null);
        setting(body, "Send this setup to another TV", "", () -> go(this::sendSetup));
        setting(body, "Receive a setup from another TV", "", () -> go(this::receiveSetup));
        setting(body, "Sign out", "", this::confirmSignOut);
    }

    /** A language's two-letter code from its English name ("hindi" gives "hi"), or "" when unknown. */
    private static String isoOf(String name) {
        for (Locale l : Locale.getAvailableLocales()) if (l.getDisplayLanguage(Locale.ENGLISH).equalsIgnoreCase(name)) return l.getLanguage();
        return "";
    }

    private static String langWord(String iso, String none) {
        return iso == null || iso.isEmpty() ? none : new Locale(iso).getDisplayLanguage(Locale.ENGLISH);
    }

    private static String capitalised(List<String> keys) {
        List<String> out = new ArrayList<>();
        for (String k : keys) out.add(k.isEmpty() ? k : k.substring(0, 1).toUpperCase(Locale.US) + k.substring(1));
        return TextUtils.join(", ", out);
    }

    /** Which languages of films and series to show. Titles whose language the provider does not say always stay. */
    private void languages() {
        LinearLayout col = page("Languages", "OK chooses   \u00B7   Back: done");
        LinearLayout body = scrolling(col, 14);
        final SharedPreferences p = Xtream.prefs(this);
        TextView say = text("Only films and series in the languages you choose are shown in lists, the Home rows and search. With nothing chosen, "
                + "everything is shown. Some titles and categories do not say their language; the first row decides whether those stay.", 13, 0xB8FFFFFF);
        say.setLineSpacing(0f, 1.25f);
        say.setPadding(px(4), 0, px(300), px(14));
        body.addView(say);
        final List<String[]> found = db.languages();
        boolean first = true;
        final LinearLayout[] unknown = new LinearLayout[1];
        unknown[0] = setting(body, "Titles with no language stated", p.getBoolean("lang_unknown", false) ? "\u2713  Shown" : "Hidden while languages are chosen", () -> {
            boolean now = !p.getBoolean("lang_unknown", false);
            p.edit().putBoolean("lang_unknown", now).apply();
            value(unknown[0], now ? "\u2713  Shown" : "Hidden while languages are chosen");
        });
        unknown[0].setTag("first");
        first = false;
        for (final String[] l : found) {
            final String key = l[0];
            final LinearLayout[] r = new LinearLayout[1];
            final String count = String.format(Locale.US, "%,d titles", Integer.parseInt(l[1]));
            r[0] = setting(body, capitalised(java.util.Collections.singletonList(key)), (Xtream.chosen(this).contains(key) ? "\u2713  Shown   \u00B7   " : "") + count, () -> {
                List<String> all = Xtream.chosen(this);
                boolean now = !all.remove(key);
                if (now) all.add(key);
                p.edit().putString("langs", TextUtils.join(",", all)).apply();
                value(r[0], (now ? "\u2713  Shown   \u00B7   " : "") + count);
            });
            if (first) {
                r[0].setTag("first");
                first = false;
            }
        }
        if (found.isEmpty()) body.addView(text("Your provider's lists do not say what language anything is in.", 14, 0xD9FFFFFF));
    }

    private boolean isHidden(String key) {
        return ("," + Xtream.prefs(this).getString("hidden", "") + ",").contains("," + key + ",");
    }

    private void setHidden(List<String> keys, boolean hide) {
        SharedPreferences p = Xtream.prefs(this);
        List<String> all = new ArrayList<>(Arrays.asList(p.getString("hidden", "").split(",")));
        all.remove("");
        for (String k : keys) {
            all.remove(k);
            if (hide) all.add(k);
        }
        p.edit().putString("hidden", TextUtils.join(",", all)).apply();
    }

    /** The part of a category's name that groups it with its neighbours: what stands before " | ", else its first word. */
    private static String groupOf(String name) {
        String n = name.trim();
        int bar = n.indexOf('|');
        if (bar > 0) return n.substring(0, bar).trim().toUpperCase(Locale.US);
        int colon = n.indexOf(':');
        if (colon > 0 && colon <= 4) return n.substring(0, colon).trim().toUpperCase(Locale.US);
        int space = n.indexOf(' ');
        return (space > 2 ? n.substring(0, space) : n).toUpperCase(Locale.US);
    }

    /** Hide categories, first step: which library. Hundreds of categories are never shown as one list. */
    private void hideCategories() {
        LinearLayout col = page("Hide categories", "Back: done");
        LinearLayout body = scrolling(col, 14);
        TextView say = text("Hidden categories leave the sidebar and the All list. Choose a library, then a group: you can hide a whole group at once or pick inside it.", 13, 0xB8FFFFFF);
        say.setLineSpacing(0f, 1.25f);
        say.setPadding(px(4), 0, px(300), px(14));
        body.addView(say);
        for (int k = 0; k < 3; k++) {
            final int kind = k;
            List<Xtream.Cat> cats = db.cats(k);
            int off = 0;
            for (Xtream.Cat c : cats) if (isHidden(kind + ":" + c.id)) off++;
            LinearLayout r = setting(body, Xtream.NAMES[k], cats.size() + " categories" + (off > 0 ? "   \u00B7   " + off + " hidden" : ""), () -> go(() -> hideGroups(kind)));
            if (k == 0) r.setTag("first");
        }
    }

    /** Second step: the library's categories gathered into groups by the start of their names. */
    private void hideGroups(final int kind) {
        LinearLayout col = page(Xtream.NAMES[kind], "OK opens a group   \u00B7   Back: return");
        LinearLayout body = scrolling(col, 14);
        final java.util.LinkedHashMap<String, List<Xtream.Cat>> groups = new java.util.LinkedHashMap<>();
        for (Xtream.Cat c : db.cats(kind)) {
            String g = groupOf(c.name);
            if (!groups.containsKey(g)) groups.put(g, new ArrayList<Xtream.Cat>());
            groups.get(g).add(c);
        }
        boolean first = true;
        for (final java.util.Map.Entry<String, List<Xtream.Cat>> e : groups.entrySet()) {
            final List<Xtream.Cat> in = e.getValue();
            int off = 0, titles = 0;
            for (Xtream.Cat c : in) {
                if (isHidden(kind + ":" + c.id)) off++;
                titles += c.count;
            }
            String state = off == 0 ? "" : off == in.size() ? "Hidden   \u00B7   " : off + " hidden   \u00B7   ";
            final LinearLayout[] r = new LinearLayout[1];
            if (in.size() == 1) {
                // A group of one is the category itself: OK hides or shows it here.
                final String key = kind + ":" + in.get(0).id;
                final String count = String.format(Locale.US, "%,d", titles);
                r[0] = setting(body, in.get(0).name, state + count, () -> {
                    boolean now = !isHidden(key);
                    setHidden(java.util.Collections.singletonList(key), now);
                    value(r[0], (now ? "Hidden   \u00B7   " : "") + count);
                });
            } else {
                r[0] = setting(body, e.getKey(), state + in.size() + " categories  \u203A", () -> go(() -> hideWithin(kind, e.getKey(), in)));
            }
            if (first) {
                r[0].setTag("first");
                first = false;
            }
        }
    }

    /** Third step: one group. Its first row hides or shows the whole group; the rest are its categories. */
    private void hideWithin(final int kind, final String group, final List<Xtream.Cat> in) {
        LinearLayout col = page(group, "OK hides or shows   \u00B7   Back: return");
        LinearLayout body = scrolling(col, 14);
        final List<String> keys = new ArrayList<>();
        for (Xtream.Cat c : in) keys.add(kind + ":" + c.id);
        int off = 0;
        for (String k : keys) if (isHidden(k)) off++;
        final boolean allOff = off == keys.size();
        LinearLayout whole = setting(body, allOff ? "Show the whole group" : "Hide the whole group", in.size() + " categories", () -> {
            setHidden(keys, !allOff);
            rebuildKeepingFocus();
        });
        whole.setTag("first");
        for (final Xtream.Cat c : in) {
            final String key = kind + ":" + c.id;
            final String count = String.format(Locale.US, "%,d", c.count);
            final LinearLayout[] r = new LinearLayout[1];
            r[0] = setting(body, c.name, (isHidden(key) ? "Hidden   \u00B7   " : "") + count, () -> {
                boolean now = !isHidden(key);
                setHidden(java.util.Collections.singletonList(key), now);
                value(r[0], (now ? "Hidden   \u00B7   " : "") + count);
            });
        }
    }

    // ---- moving the setup between the TVs of one home ---------------------------------------------------

    /** The receiving side: a code to enter on the other TV, and the wait for it. */
    private void receiveSetup() {
        final String code = Transfer.newCode();
        LinearLayout col = page("Receive a setup", "Back cancels");
        TextView say = text("On the TV that already has everything: open IPTV, select the profile picture, choose "
                + "\u201CSend this setup to another TV\u201D and enter this code. Both TVs must be on the same Wi-Fi.", 15, 0xD9FFFFFF);
        say.setLineSpacing(0f, 1.3f);
        say.setPadding(0, px(16), px(260), px(10));
        col.addView(say);
        TextView big = text(Transfer.spaced(code), 58, 0xFFFFFFFF);
        big.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        big.setLetterSpacing(0.06f);
        big.setPadding(0, px(10), 0, px(10));
        col.addView(big);
        final TextView state = text("Waiting for the other TV\u2026", 14, 0xB8FFFFFF);
        state.setPadding(0, 0, 0, px(18));
        col.addView(state);
        TextView what = text("It will replace this TV's IPTV account, language choices, watchlist, marks, favourites and home screen settings "
                + "with the other TV's. Lists of channels and titles are then fetched here (about a minute and a half).", 12, 0x99FFFFFF);
        what.setLineSpacing(0f, 1.25f);
        what.setPadding(0, 0, px(300), px(18));
        col.addView(what);
        LinearLayout acts = new LinearLayout(this);
        acts.setClipChildren(false);
        TextView cancel = button("Cancel", this::onBackPressed);
        cancel.setTag("first");
        acts.addView(cancel);
        col.addView(acts);
        boolean listening = Transfer.waitFor(code, false, setup -> {
            try {
                final String got = Transfer.apply(this, setup);
                main.post(() -> received(got));
                return true;
            } catch (Exception e) {
                Log.w(TAG, "a setup arrived but could not be used: " + e.getClass().getSimpleName());
                return false;
            }
        });
        if (!listening) state.setText("This TV could not start waiting. Close and open this screen again.");
    }

    /** A setup has arrived and is in place: start again from the top with it. */
    private void received(String what) {
        IptvStore.forgetPictures();
        metaNear.evictAll();
        for (int k = 0; k < 3; k++) fQuality[k] = fRating[k] = fYears[k] = leftCat[k] = 0;
        java.util.Arrays.fill(leftPos, -1);
        stack.clear();
        current = null;
        tab = HOME;
        go(Xtream.signedIn(this) ? this::tabs : this::signIn);
        notice("Received " + what + ". Fetching your lists\u2026");
        if (Xtream.signedIn(this)) Xtream.refresh(this, false, null);
        MainActivity home = MainActivity.instance == null ? null : MainActivity.instance.get();
        if (home != null) home.recreate();                             // the home screen takes up its new settings
    }

    /** The sending side: the other TV's code, then the handing over. */
    private void sendSetup() {
        LinearLayout col = page("Send this setup", "");
        TextView say = text("On the other TV open IPTV. If it has no account yet, choose \u201CReceive from another TV\u201D on its sign-in "
                + "screen; otherwise select its profile picture and choose \u201CReceive a setup from another TV\u201D. Then enter the code it shows.", 15, 0xD9FFFFFF);
        say.setLineSpacing(0f, 1.3f);
        say.setPadding(0, px(16), px(260), px(16));
        col.addView(say);
        final EditText code = field("The 8 digits shown on the other TV", InputType.TYPE_CLASS_NUMBER);
        code.setTag("first");
        col.addView(code, new LinearLayout.LayoutParams(px(420), px(48)));
        final TextView state = text(Xtream.connections(this) == 1 ? "Note: this IPTV account plays on one TV at a time." : "", 13, 0xB8FFFFFF);
        LinearLayout acts = new LinearLayout(this);
        acts.setClipChildren(false);
        acts.setPadding(0, px(14), 0, px(14));
        final boolean[] thenLeave = {false};
        final Runnable hand = () -> {
            final String digits = code.getText().toString().replaceAll("\\D", "");
            if (digits.length() != 8) {
                state.setTextColor(0xFFFFB4A8);
                state.setText("The code is eight digits.");
                return;
            }
            state.setTextColor(0xD9FFFFFF);
            state.setText("Looking for the other TV\u2026");
            Ui.work(() -> {
                String wrong;
                try {
                    wrong = Transfer.send(this, digits, Transfer.pack(this, false));
                } catch (Exception e) {
                    wrong = "Could not prepare the setup on this TV.";
                }
                final String said = wrong;
                main.post(() -> {
                    state.setTextColor(said == null ? 0xFF8FD16A : 0xFFFFB4A8);
                    state.setText(said == null ? "Sent. The other TV has this setup now and is fetching its lists. Nothing was removed here." : said);
                    if (said == null && thenLeave[0]) {
                        // Asked for by name: the account leaves this TV now that the other has it. Lists, marks and settings stay.
                        Xtream.signOut(this);
                        IptvStore.forgetPictures();
                        stack.clear();
                        current = null;
                        go(this::signIn);
                        notice("Sent, and this TV is signed out of IPTV");
                    }
                });
            });
        };
        acts.addView(button("Send a copy", () -> {
            thenLeave[0] = false;
            hand.run();
        }));
        acts.addView(button("Send, then sign out here", () -> {
            thenLeave[0] = true;
            hand.run();
        }));
        col.addView(acts);
        col.addView(state);
        TextView what = text("What is sent: the IPTV account, your languages and hidden categories, and each profile's watchlist, marks, "
                + "favourites, followed people and home screen settings. It is locked with the code and goes straight to the other TV "
                + "over your Wi-Fi; it replaces what that TV has. "
                + "This TV keeps everything unless you choose \u201CSend, then sign out here\u201D.", 12, 0x99FFFFFF);
        what.setLineSpacing(0f, 1.25f);
        what.setPadding(0, px(14), px(300), 0);
        col.addView(what);
    }

    private void confirmSignOut() {
        go(() -> {
            LinearLayout col = page("Sign out?", "");
            TextView say = text("This forgets the account and the saved lists on this TV. Your favourites and where you left each title are kept for when you sign in again.", 15, 0xD9FFFFFF);
            say.setLineSpacing(0f, 1.3f);
            say.setPadding(0, px(16), px(300), px(22));
            col.addView(say);
            LinearLayout acts = new LinearLayout(this);
            acts.setClipChildren(false);
            TextView no = button("Cancel", this::onBackPressed);
            no.setTag("first");
            acts.addView(no);
            acts.addView(button("Sign out", () -> {
                Xtream.signOut(this);
                IptvStore.forgetPictures();
                stack.clear();
                current = null;
                go(this::signIn);
            }));
            col.addView(acts);
        });
    }

    // ---- a film's or a series' own page ----------------------------------------------------------------

    /** What Watch Next knows about the title being shown, once found: its list item and its details. */
    private String[] match;
    private Charts.Info matchInfo;
    private String matchFor = "";
    private boolean matchTried;
    private String[] provider;
    private List<Xtream.Episode> episodes;
    private String episodesFor = "";
    private int season = -1;

    /** Set while a title's own page is showing: they fill in what has been looked up, in place. Null on other screens. */
    private Runnable titleFill, titleEpisodes;

    /**
     * A film's or a series' own page. It is built once, with a place kept for everything that is still being
     * looked up; scores, cast and episodes then appear in their places, so nothing on the page jumps.
     */
    private void title(final Xtream.Item x) {
        final boolean series = x.kind == Xtream.SERIES;
        if (!matchFor.equals(titleKey(x))) {
            matchFor = titleKey(x);
            match = null;
            matchInfo = null;
            provider = null;
            matchWide = "";
            lookUp(x);
        }
        if (series && !episodesFor.equals(x.key())) {
            episodesFor = x.key();
            episodes = null;
            season = -1;
            Ui.work(() -> {
                List<Xtream.Episode> got = new ArrayList<>();
                boolean failed = false;
                try {
                    got = Xtream.episodes(this, x.id);
                } catch (Exception e) {
                    Log.w(TAG, "episodes failed: " + e);
                    failed = true;
                }
                final List<Xtream.Episode> list = got;
                final boolean tryAgain = failed;
                main.post(() -> {
                    if (!episodesFor.equals(x.key())) return;
                    if (tryAgain) {
                        episodesFor = "";                       // asked again on the next visit
                        notice("Could not load the episodes. Open the series again to try.");
                    }
                    episodes = list;
                    if (titleFill != null && matchFor.equals(titleKey(x))) titleFill.run();
                    if (titleEpisodes != null && matchFor.equals(titleKey(x))) titleEpisodes.run();
                });
            });
        }
        // As on an Apple TV: the title's own picture fills the screen, its words sit at the lower left with one
        // wide Play and a few round buttons, and the rest of the page (episodes, cast, about) scrolls up over it.
        // The picture and its shades stand still while the page's words slide in (arrive() leaves the stage alone).
        final FrameLayout stage = new FrameLayout(this);
        stage.setTag("stage");
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        final Art poster = new Art(this), wide = new Art(this);
        for (Art v : new Art[]{poster, wide}) {
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setAlpha(0f);
            stage.addView(v, new FrameLayout.LayoutParams(-1, -1));
        }
        poster.shown = () -> poster.post(() -> {
            poster.animate().cancel();
            poster.setAlpha(wide.getDrawable() == null ? 0.45f : 0f);
        });
        wide.shown = () -> {
            wide.animate().alpha(1f).setDuration(Ui.REVEAL_MS).start();
            poster.animate().alpha(0f).setDuration(Ui.REVEAL_MS).start();
        };
        IptvStore.picture(x.icon, poster, px(200), x.key(), art(x));
        wide.cropFromTop(0.2f);                       // heads stay in: the cut comes mostly from the bottom
        titleWide = wide;
        String known = !matchWide.isEmpty() ? matchWide : Xtream.WIDE.get(x.key());
        if (known != null && !known.isEmpty()) IptvStore.picture(known, wide, px(480));
        View fromLeft = new View(this);
        fromLeft.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xF2060609, 0xB3060609, 0x00060609}));
        stage.addView(fromLeft, new FrameLayout.LayoutParams(px(680), -1));
        View fromBottom = new View(this);
        fromBottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xFF060609, 0x99060609, 0x00060609}));
        stage.addView(fromBottom, new FrameLayout.LayoutParams(-1, px(320), Gravity.BOTTOM));
        final View dim = new View(this);
        dim.setBackgroundColor(0xEB08080B);
        dim.setAlpha(0f);
        stage.addView(dim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(64), 0, px(64), 0);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        final LinearLayout body = scrolling(col, 0);
        final ScrollView pageScroll = (ScrollView) body.getParent();
        // Scrolling down darkens the picture, so the rows below read as a page of their own.
        pageScroll.setOnScrollChangeListener((v, sx, sy, ox, oy) -> dim.setAlpha(Math.min(1f, sy / (float) px(300))));

        final LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.BOTTOM);
        hero.setClipChildren(false);
        hero.setClipToPadding(false);
        body.addView(hero, new LinearLayout.LayoutParams(-1, px(404)));
        final LinearLayout info = hero;
        TextView name = text(x.clean, 34, 0xFFFFFFFF);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setShadowLayer(12f, 0f, 2f, 0x80000000);
        hero.addView(name, new LinearLayout.LayoutParams(px(600), -2));
        // Line one: what it is and its genres, with the age rating in a small box. Kept in place while it fills in.
        LinearLayout line1 = new LinearLayout(this);
        line1.setGravity(Gravity.CENTER_VERTICAL);
        line1.setPadding(0, px(8), 0, 0);
        final TextView meta = text(series ? "Series" : "Film", 13, 0xD9FFFFFF);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        line1.addView(meta);
        final LinearLayout ageBox = new LinearLayout(this);
        line1.addView(ageBox);
        hero.addView(line1, new LinearLayout.LayoutParams(px(600), -2));
        final TextView about = text(" ", 14, 0xC7FFFFFF);
        about.setLineSpacing(0f, 1.25f);
        about.setLines(3);
        about.setEllipsize(TextUtils.TruncateAt.END);
        about.setPadding(0, px(10), 0, 0);
        hero.addView(about, new LinearLayout.LayoutParams(px(560), -2));
        // Line two: year and length, the two scores in their colours, then this copy's quality and language as badges.
        LinearLayout line2 = new LinearLayout(this);
        line2.setGravity(Gravity.CENTER_VERTICAL);
        line2.setPadding(0, px(10), 0, 0);
        final TextView facts = text(x.year.isEmpty() ? " " : x.year, 13, 0xD9FFFFFF);
        facts.setSingleLine(true);
        line2.addView(facts);
        final TextView sc = text(" ", 13, 0xD9FFFFFF);
        sc.setSingleLine(true);
        sc.setPadding(px(14), 0, 0, 0);
        line2.addView(sc);
        if (x.q > 0) line2.addView(Kit.badge(this, QUALITY[x.q]));
        else if (x.q < 0) line2.addView(Kit.badge(this, "Cinema copy"));
        if (!x.lang.isEmpty()) line2.addView(Kit.badge(this, capitalised(java.util.Collections.singletonList(x.lang))));
        hero.addView(line2, new LinearLayout.LayoutParams(px(640), -2));

        // One wide Play, then round buttons; the selected round button's name shows under the row.
        final LinearLayout acts = new LinearLayout(this);
        acts.setGravity(Gravity.CENTER_VERTICAL);
        acts.setClipChildren(false);
        acts.setClipToPadding(false);
        acts.setPadding(0, px(20), 0, 0);
        hero.addView(acts);
        final TextView hint = text(" ", 12, 0x99FFFFFF);
        hint.setSingleLine(true);
        hint.setPadding(px(2), px(10), 0, 0);
        hero.addView(hint, new LinearLayout.LayoutParams(px(400), -2));
        final IptvStore.Seen left = series ? null : IptvStore.seen(this, x.key());
        final boolean resume = left != null && !left.finished() && left.pos > 30_000;
        final LinearLayout play = playButton(resume ? shortLeft(left.dur - left.pos) + " left" : "Play", resume ? left.pos / (float) left.dur : 0f, () -> {
            if (!series) {
                playFilm(x, false);
                return;
            }
            Xtream.Episode e = nextEpisode();
            if (e != null) playEpisode(x, e);
            else notice(episodes == null ? "The episodes are still loading" : "Your provider lists no episodes for this series");
        });
        play.setTag("first");
        acts.addView(play);
        acts.setGravity(Gravity.TOP);
        hint.setVisibility(View.GONE);                 // every round button now carries its own name
        acts.addView(captioned(roundButton(Glyph.TRAILER, "Trailer", null,
                () -> trailer(x.clean + " " + (match != null && !match[1].isEmpty() ? match[1] : x.year)))));
        final FrameLayout[] fav = new FrameLayout[1];
        fav[0] = roundButton(IptvStore.favourite(this, x.key()) ? Glyph.STAR_FULL : Glyph.STAR, "Favourite", null, () -> {
                    boolean now = IptvStore.toggleFavourite(this, x.key());
                    setRound(fav[0], now ? Glyph.STAR_FULL : Glyph.STAR, "Favourite", null);
                });
        acts.addView(captioned(fav[0]));
        final SharedPreferences p = Profiles.prefs(this);
        final FrameLayout[] saved = new FrameLayout[1], seenB = new FrameLayout[1], likeB = new FrameLayout[1], dislikeB = new FrameLayout[1];
        final Runnable relabel = () -> {
            String[] m = match;
            int flags = m == null ? 0 : Library.flags(p, m[3]);
            boolean on = (flags & Library.WATCHLIST) != 0, done = (flags & Library.WATCHED) != 0;
            boolean liked = (flags & Library.LIKED) != 0, disliked = (flags & Library.DISLIKED) != 0;
            setRound(saved[0], on ? Glyph.CHECK : Glyph.PLUS, on ? "On watchlist" : "Watchlist", null);
            setRound(likeB[0], liked ? Glyph.HEART_FULL : Glyph.HEART, liked ? "Liked" : "Like", null);
            setRound(dislikeB[0], disliked ? Glyph.DONE : Glyph.CROSS, disliked ? "Disliked" : "Dislike", null);
            setRound(seenB[0], done ? Glyph.DONE : Glyph.EYE, done ? "Watched" : "Mark watched", null);
        };
        // The watchlist and the marks are the home screen's own (Watch Next): they work once the title is found there.
        final java.util.function.IntConsumer markIt = flag -> {
            final String[] m = match;
            if (m == null) {
                notice(matchTried ? "This title was not found in Watch Next's catalogue" : "Still looking this title up");
                return;
            }
            final Charts.Info details = matchInfo;
            String people = "";
            if (details != null) for (String[] who : details.people) people += (people.isEmpty() ? "" : "|") + who[0];
            Library.toggle(p, m, details == null ? "" : details.genreCodes, flag, people, details == null ? 0 : details.minutes);
            relabel.run();
        };
        saved[0] = roundButton(Glyph.PLUS, "Watchlist", null, () -> markIt.accept(Library.WATCHLIST));
        likeB[0] = roundButton(Glyph.HEART, "Like", null, () -> markIt.accept(Library.LIKED));
        dislikeB[0] = roundButton(Glyph.CROSS, "Dislike", null, () -> markIt.accept(Library.DISLIKED));
        // Marking a title watched also takes it out of Continue Watching, even when Watch Next does not know it.
        seenB[0] = roundButton(Glyph.EYE, "Mark watched", null, () -> {
            boolean was = match != null && (Library.flags(p, match[3]) & Library.WATCHED) != 0;
            if (match != null) markIt.accept(Library.WATCHED);
            if (!was && IptvStore.forgetTitle(this, x.key()))
                notice(match == null ? x.title() + " removed from Continue Watching" : "Marked watched and removed from Continue Watching");
            else if (match == null) markIt.accept(Library.WATCHED);
        });
        acts.addView(captioned(saved[0]));
        acts.addView(captioned(likeB[0]));
        acts.addView(captioned(dislikeB[0]));
        acts.addView(captioned(seenB[0]));
        // Other versions of the same title (languages, qualities): one button chooses among them.
        final List<Xtream.Item> every = db.versions(x, Xtream.rank(this)), versions = new ArrayList<>();
        {
            // Copies with the same language and quality cannot be told apart: each kind is offered once.
            List<String> labels = new ArrayList<>();
            int here = -1;
            for (int i = 0; i < every.size(); i++) {
                labels.add(versionLabel(every.get(i)));
                if (every.get(i).key().equals(x.key())) here = i;
            }
            for (int i : IptvStore.once(labels, here)) versions.add(every.get(i));
        }
        final Runnable chooseVersion = () -> {
            String[] names = new String[versions.size()];
            int at = 0;
            for (int i = 0; i < names.length; i++) {
                names[i] = versionLabel(versions.get(i));
                if (versions.get(i).key().equals(x.key())) at = i;
            }
            menu("Version", names, at, c -> {
                final Xtream.Item v = versions.get(c);
                if (v.key().equals(x.key())) return;
                current = () -> title(v);                      // the same page, for the other version
                rebuild();
                View again = root.findViewWithTag("first");
                if (again != null) again.requestFocus();
            });
        };
        if (versions.size() > 1) openVersion = chooseVersion;
        // Everything else, in one short menu: start over, another version, like or dislike.
        // Other copies (languages, qualities): a button of its own, named after the copy that is open.
        if (versions.size() > 1) acts.addView(captioned(roundButton(Glyph.STACK, versionCaption(x), null, chooseVersion)));
        if (resume) acts.addView(captioned(roundButton(Glyph.DOTS, "More", null, () -> {
            final List<String> names = new ArrayList<>();
            final List<Runnable> does = new ArrayList<>();
            if (resume) {
                names.add("Start over");
                does.add(() -> playFilm(x, true));
            }
            menu("More", names.toArray(new String[0]), -1, c -> does.get(c).run());
        })));

        // Below the picture: the episodes of a series, the people in it, and what it is about.
        final LinearLayout below = new LinearLayout(this);
        below.setOrientation(LinearLayout.VERTICAL);
        below.setClipChildren(false);
        below.setClipToPadding(false);
        body.addView(below);
        final LinearLayout peopleBlock = new LinearLayout(this), aboutBlock = new LinearLayout(this);
        for (LinearLayout blk : new LinearLayout[]{peopleBlock, aboutBlock}) {
            blk.setOrientation(LinearLayout.VERTICAL);
            blk.setClipChildren(false);
            blk.setClipToPadding(false);
            blk.setVisibility(View.GONE);
            body.addView(blk);
        }

        final boolean[] built = {false};
        titleFill = () -> {
            final String[] m = match;
            final Charts.Info details = matchInfo;
            String genres = details != null && !details.genres.isEmpty() ? details.genres : provider != null ? provider[3] : "";
            String[] gl = genres.split("\\s*,\\s*");                       // three at most: the line stays on one line
            if (gl.length > 3) genres = gl[0] + ", " + gl[1] + ", " + gl[2];
            // A series says how many seasons it has as soon as its episodes are in: "Series · 9 Seasons · Comedy".
            int nSeasons = 0;
            if (series && episodes != null && episodes.size() > 0 && episodesFor.equals(x.key())) {
                List<Integer> had = new ArrayList<>();
                for (Xtream.Episode e : episodes) if (!had.contains(e.season)) had.add(e.season);
                nSeasons = had.size();
            }
            meta.setText((series ? "Series" : "Film") + (nSeasons > 0 ? "   ·   " + nSeasons + (nSeasons == 1 ? " Season" : " Seasons") : "")
                    + (genres.isEmpty() ? "" : "   ·   " + genres));
            if (details != null && !details.age.isEmpty() && ageBox.getChildCount() == 0) ageBox.addView(Kit.badge(this, details.age));
            List<String> f = new ArrayList<>();
            String year = m != null && !m[1].isEmpty() ? m[1] : x.year;
            if (!year.isEmpty()) f.add(year);
            if (details != null && details.minutes > 0) f.add(details.minutes + " min");
            facts.setText(f.isEmpty() ? " " : TextUtils.join("   ·   ", f));
            CharSequence scores = m == null ? "" : scoreWords(m.length > 5 ? m[5] : "", m[2], 2, "    ");
            if (scores.length() == 0 && x.rating > 0) scores = "Rated " + String.format(Locale.US, "%.1f", x.rating);
            sc.setText(scores.length() == 0 ? " " : scores);
            final String plot = details != null && !details.about.isEmpty() ? details.about : provider != null && !provider[0].isEmpty() ? provider[0] : "";
            boolean waiting = plot.isEmpty() && m == null && !matchTried;
            about.setText(waiting ? "Looking up scores, cast and the story…" : plot.isEmpty() ? " " : plot);
            about.setTextColor(waiting ? 0x80FFFFFF : 0xC7FFFFFF);
            relabel.run();
            if (built[0] || (m == null && !matchTried)) return;
            built[0] = true;
            // Cast and crew as round faces with their initials (the catalogue gives no photos); each opens the person's page.
            if (details != null && !details.people.isEmpty()) {
                TextView h = rowHeading("Cast & Crew");
                peopleBlock.addView(h);
                HorizontalScrollView hs = Kit.strip(this);
                LinearLayout faces = new LinearLayout(this);
                faces.setClipChildren(false);
                faces.setClipToPadding(false);
                faces.setPadding(0, px(6), px(20), px(10));
                hs.addView(faces);
                int n = 0;
                // One circle per person: someone who directs and acts is shown once, as the director.
                List<String> shown = new ArrayList<>();
                for (final String[] who : details.people) {
                    String id = who.length > 2 && who[2] != null && !who[2].isEmpty() ? who[2] : who[0];
                    if (shown.contains(id)) continue;
                    shown.add(id);
                    if (n++ >= 12) break;
                    faces.addView(personCircle(who[0], "Director".equals(who[1]) ? "Director" : "", () -> startActivity(new Intent(this, MainActivity.class)
                            .putExtra("open_person", who).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))));
                }
                peopleBlock.addView(hs);
                head(h, hs);
                peopleBlock.setVisibility(View.VISIBLE);
                // One id per circle, in the circles' own order (a person shown once has one circle).
                final List<String> ids = new ArrayList<>();
                List<String> seenIds = new ArrayList<>();
                for (String[] who : details.people) {
                    String id = who.length > 2 && who[2] != null && !who[2].isEmpty() ? who[2] : who[0];
                    if (seenIds.contains(id)) continue;
                    seenIds.add(id);
                    if (ids.size() >= faces.getChildCount()) break;
                    ids.add(who.length > 2 ? who[2] : "");
                }
                final int pageGen = gen;
                Ui.work(() -> {
                    final java.util.Map<String, String> got = Charts.portraits(Profiles.prefs(this), ids);
                    main.post(() -> {
                        if (pageGen != gen) return;
                        for (int k = 0; k < faces.getChildCount() && k < ids.size(); k++) {
                            String u = got.get(ids.get(k));
                            Object ph = faces.getChildAt(k).getTag(R.id.icon);
                            if (u != null && !u.isEmpty() && ph instanceof Art) IptvStore.picture(u, (Art) ph, px(80));
                        }
                    });
                });
            }
            // About: the whole story (the picture's lines cut it short) and the plain facts beside it.
            if (!plot.isEmpty() || details != null) {
                TextView h = rowHeading("About");
                aboutBlock.addView(h);
                LinearLayout cards = new LinearLayout(this);
                cards.setClipChildren(false);
                cards.setPadding(0, px(6), 0, px(40));
                final LinearLayout story = new LinearLayout(this);
                story.setOrientation(LinearLayout.VERTICAL);
                story.setPadding(px(18), px(14), px(18), px(16));
                story.setFocusable(true);
                story.setBackground(idle(story, 16));
                TextView sn = text(x.clean, 15, 0xFFFFFFFF);
                sn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                sn.setSingleLine(true);
                sn.setEllipsize(TextUtils.TruncateAt.END);
                story.addView(sn);
                TextView st = text(plot.isEmpty() ? "No story was found for this title." : plot, 13, 0xC7FFFFFF);
                st.setLineSpacing(0f, 1.25f);
                st.setMaxLines(6);
                st.setEllipsize(TextUtils.TruncateAt.END);
                st.setPadding(0, px(6), 0, 0);
                story.addView(st);
                story.setOnFocusChangeListener((v, f2) -> story.setBackground(f2 ? lit(story, 16, Ui.FOCUS) : idle(story, 16)));
                LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(px(520), -2);
                stl.setMarginEnd(px(14));
                cards.addView(story, stl);
                List<String> plain = new ArrayList<>();
                if (details != null && !details.age.isEmpty()) plain.add("Rated " + details.age);
                if (details != null && details.minutes > 0) plain.add(details.minutes + " minutes");
                String yr = m != null && !m[1].isEmpty() ? m[1] : x.year;
                if (!yr.isEmpty()) plain.add("Released " + yr);
                if (!x.lang.isEmpty()) plain.add(capitalised(java.util.Collections.singletonList(x.lang)));
                if (details != null) for (String[] who : details.people) if ("Director".equals(who[1])) {
                    plain.add("Directed by " + who[0]);
                    break;
                }
                if (!plain.isEmpty()) {
                    final LinearLayout factsCard = new LinearLayout(this);
                    factsCard.setOrientation(LinearLayout.VERTICAL);
                    factsCard.setPadding(px(18), px(14), px(18), px(16));
                    factsCard.setFocusable(true);
                    factsCard.setBackground(idle(factsCard, 16));
                    for (String line : plain) {
                        TextView t = text(line, 13, 0xD9FFFFFF);
                        t.setPadding(0, px(2), 0, px(2));
                        factsCard.addView(t);
                    }
                    factsCard.setOnFocusChangeListener((v, f2) -> factsCard.setBackground(f2 ? lit(factsCard, 16, Ui.FOCUS) : idle(factsCard, 16)));
                    cards.addView(factsCard, new LinearLayout.LayoutParams(px(240), -2));
                }
                aboutBlock.addView(cards);
                head(h, cards);
                aboutBlock.setVisibility(View.VISIBLE);
            }
        };
        titleFill.run();
        if (!series) return;

        // A series: its seasons, then the chosen season's episodes as wide pictures with their words under them.
        final RecyclerView[] list = new RecyclerView[1];
        seriesName = x.clean;
        titleEpisodes = () -> {
            below.removeAllViews();
            String w2 = Xtream.WIDE.get(x.key());
            if (w2 != null && titleWide == wide && wide.getTag(R.id.icon) == null) IptvStore.picture(w2, wide, px(480));
            if (episodes == null || episodes.isEmpty()) {
                TextView wait = text(episodes == null ? "Loading episodes…" : "Your provider lists no episodes for this series.", 14, 0xC7FFFFFF);
                wait.setPadding(0, px(26), 0, 0);
                below.addView(wait);
                return;
            }
            final java.util.Map<String, IptvStore.Seen> seen = IptvStore.seenAll(this);
            final List<Integer> seasons = new ArrayList<>();
            for (Xtream.Episode e : episodes) if (!seasons.contains(e.season)) seasons.add(e.season);
            final Xtream.Episode next = nextEpisode();
            if (season < 0 || !seasons.contains(season)) season = next != null ? next.season : seasons.get(0);
            if (next != null) {
                IptvStore.Seen s = seen.get("e:" + next.id);
                boolean on = s != null && s.dur > 0 && !s.finished() && s.pos > 30_000;
                setPlay(play, "S" + next.season + " · E" + next.num + (on ? "   ·   " + shortLeft(s.dur - s.pos) + " left" : ""),
                        on ? s.pos / (float) s.dur : 0f);
            }
            TextView h = rowHeading("Season " + season);
            below.addView(h);
            View firstOfRow = null;
            LinearLayout pills = null;
            if (seasons.size() > 1) {
                HorizontalScrollView hs = Kit.strip(this);
                pills = new LinearLayout(this);
                pills.setClipChildren(false);
                pills.setClipToPadding(false);
                pills.setPadding(0, px(4), px(20), px(10));
                hs.addView(pills);
                for (final int sn : seasons) {
                    TextView pill = button((sn == season ? "•  " : "") + "Season " + sn, () -> {
                        if (season == sn) return;
                        season = sn;
                        titleEpisodes.run();
                        View again = below.findViewWithTag("season" + sn);
                        if (again != null) again.requestFocus();
                    });
                    pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    pill.setPadding(px(16), px(7), px(16), px(7));
                    pill.setTag("season" + sn);
                    pills.addView(pill);
                }
                below.addView(hs);
            }
            final List<Xtream.Episode> mine = new ArrayList<>();
            for (Xtream.Episode e : episodes) if (e.season == season) mine.add(e);
            final RecyclerView row = new RecyclerView(this);
            row.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
            row.setClipChildren(false);
            row.setClipToPadding(false);
            row.setPadding(0, px(8), px(20), px(14));
            row.setItemAnimator(null);
            row.setHasFixedSize(true);
            row.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                @NonNull
                @Override
                public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                    return new RecyclerView.ViewHolder(Kit.episodeCard(IptvActivity.this)) {
                    };
                }

                @Override
                public void onBindViewHolder(@NonNull RecyclerView.ViewHolder hold, int position) {
                    final Xtream.Episode e = mine.get(position);
                    Kit.bindEpisode(IptvActivity.this, seriesName, hold.itemView, e, seen.get("e:" + e.id), x.icon, () -> playEpisode(x, e));
                }

                @Override
                public int getItemCount() {
                    return mine.size();
                }
            });
            list[0] = row;
            below.addView(row, new LinearLayout.LayoutParams(-1, -2));
            head(h, below);
            // Open on the episode to watch next.
            int at = 0;
            for (int i = 0; i < mine.size(); i++) if (next != null && mine.get(i).id.equals(next.id)) at = i;
            if (at > 0) row.scrollToPosition(at);
            row.setAlpha(0.2f);
            row.animate().alpha(1f).setDuration(Ui.REVEAL_MS).start();
        };
        titleEpisodes.run();
    }

    /** The wide picture of the title page now showing, for the lookup to fill; and the address the lookup found. */
    private Art titleWide;
    private String matchWide = "";

    /** The episode to watch next: the one left unfinished, else the one after the last finished, else the first. */
    private Xtream.Episode nextEpisode() {
        if (episodes == null || episodes.isEmpty()) return null;
        java.util.Map<String, IptvStore.Seen> seen = IptvStore.seenAll(this);
        int last = -1;
        long newest = 0;
        for (int i = 0; i < episodes.size(); i++) {
            IptvStore.Seen s = seen.get("e:" + episodes.get(i).id);
            if (s != null && s.at > newest) {
                newest = s.at;
                last = i;
            }
        }
        if (last < 0) return episodes.get(0);
        if (!seen.get("e:" + episodes.get(last).id).finished()) return episodes.get(last);
        return episodes.get(Math.min(episodes.size() - 1, last + 1));
    }

    /** Finds the title in Watch Next's source and fetches its details and the provider's own notes. */
    private void lookUp(final Xtream.Item x) {
        matchTried = false;
        Ui.work(() -> {
            String[] found = null;
            Charts.Info details = null;
            String[] own = null;
            try {
                if (x.kind == Xtream.MOVIES) own = Xtream.movieInfo(this, x.id);
            } catch (Exception e) {
                Log.w(TAG, "provider info failed: " + e);
            }
            try {
                found = pick(x, x.clean, Charts.search(Profiles.prefs(this), x.clean));
                if (found == null && withoutLanguage(x.clean) != null) {
                    found = pick(x, withoutLanguage(x.clean), Charts.search(Profiles.prefs(this), withoutLanguage(x.clean)));
                }
                if (found != null) details = Charts.info(found);
            } catch (Exception e) {
                Log.w(TAG, "lookup failed: " + e);
            }
            // The wide picture: the catalogue's own, else the provider's.
            String wideAt = found != null ? Charts.backdrop(found) : "";
            if (wideAt.isEmpty() && Xtream.WIDE.containsKey(x.key())) wideAt = Xtream.WIDE.get(x.key());
            final String wideFinal = wideAt;
            final String[] m = found, o = own;
            final Charts.Info i = details;
            main.post(() -> {
                if (!matchFor.equals(titleKey(x))) return;
                match = m;
                matchInfo = i;
                provider = o;
                matchTried = true;
                matchWide = wideFinal;
                if (titleWide != null && !wideFinal.isEmpty() && titleWide.getTag(R.id.icon) == null) IptvStore.picture(wideFinal, titleWide, px(480));
                if (titleFill != null) titleFill.run();
            });
        });
    }

    /** Redraws the screen with the selector on the same button as before, where it still exists. */
    private void rebuildKeepingFocus() {
        View f = root.findFocus();
        final String was = f instanceof TextView ? label(((TextView) f).getText()) : null;
        ScrollView sc = findScroll(root);
        final int y = sc == null ? 0 : sc.getScrollY();
        rebuild();
        if (was != null) {
            View again = findButton(root, was);
            if (again != null) again.requestFocus();
        }
        final ScrollView now = findScroll(root);
        if (now != null) now.post(() -> now.scrollTo(0, y));
    }

    /** A button's words without the marks that come and go in front of them. */
    private static String label(CharSequence s) {
        return s.toString().replaceAll("^[✓♥♡•]\\s+", "").split("   ·")[0];
    }

    private static ScrollView findScroll(View v) {
        if (v instanceof ScrollView) return (ScrollView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                ScrollView s = findScroll(((ViewGroup) v).getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    private static View findButton(View v, String label) {
        if (v instanceof TextView && v.isFocusable() && label(((TextView) v).getText()).equals(label)) return v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                View s = findButton(((ViewGroup) v).getChildAt(i), label);
                if (s != null) return s;
            }
        }
        return null;
    }

    private void playFilm(Xtream.Item x, boolean fromStart) {
        List<IptvPlayer.Entry> queue = new ArrayList<>();
        IptvPlayer.Entry e = IptvPlayer.Entry.film(this, x);
        e.fromStart = fromStart;
        queue.add(e);
        returning = true;
        IptvPlayer.start(this, queue, 0);
    }

    /** Plays an episode with the rest of the series queued after it, so the next one follows by itself. */
    private void playEpisode(Xtream.Item series, Xtream.Episode chosen) {
        List<IptvPlayer.Entry> queue = new ArrayList<>();
        int index = 0;
        for (Xtream.Episode e : episodes) {
            if (e == chosen) index = queue.size();
            queue.add(IptvPlayer.Entry.episode(this, series, e));
        }
        returning = true;
        IptvPlayer.start(this, queue, index);
    }

    private void trailer(final String words) {
        notice("Finding the trailer…");
        Ui.work(() -> {
            final String address = Charts.youtube(words + " official trailer");
            main.post(() -> {
                if (!Charts.openYouTube(this, address)) notice("YouTube is not installed");
            });
        });
    }
}
