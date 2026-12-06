package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LayoutAnimationController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * tvOS style home: black, a pinned dock row, an app grid, and one glass highlight that springs between tiles.
 */
public class MainActivity extends Activity implements AppAdapter.TileListener {

    /** Tiles per row and dock slots (res/values/config.xml, columns). Set in onCreate. */
    static int COLUMNS = 4;
    /** True while the home screen is in front; read by HomeWatchService. */
    static volatile boolean resumed;
    /** The launcher's one screen, for the instant Home cover (HomeCover) to mirror while it is off screen. */
    static java.lang.ref.WeakReference<MainActivity> instance;
    /** Set when an app is opened from here, so coming back lands on the Resume button. */
    static boolean launchedApp;
    private static final long MINUTE_MS = 60_000L;

    AppAdapter adapter;
    RecyclerView grid;
    FrameLayout root;
    private GlassView glass;
    private View ambient;
    private TextView heroName;
    private View dockDot;
    // macOS dock magnification: focused icon and its neighbours grow from their bottom edge and lift.
    private static final float DOCK_MAGNIFY = 1.20f;
    private static final float DOCK_NEIGHBOUR = 1.05f;
    private static final float DOCK_LIFT_DP = 10f;
    private static final float DOCK_NEIGHBOUR_LIFT_DP = 4f;
    private GradientDrawable ambientGlow;
    private int ambientColor;
    private boolean heroShown;
    private TextView greeting;
    Weather weather;
    /** When the home screen went behind an app that Watch Next (or the Daily Brief) opened; 0 if it did not. */
    private long leftForApp;
    TextView btnResume, btnSearch;
    /** One search for apps, the IPTV library, films and series: a clear layer over the home screen. */
    final SearchOverlay search = new SearchOverlay(this);

    /** The home screen is out of view (an app is in front): pictures the IPTV screens were holding are let go. */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) IptvStore.trimPictures(0f);
        // Watch Next and the Brief keep a little when the home screen just goes behind an app (that happens every
        // time one opens), so their pictures need not all load again on the way back; all go when memory is short.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) Today.trimPictures(true);
        else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) Today.trimPictures(false);
    }

    /** A key handled the ordinary way, for a layer that takes only some keys itself. */
    boolean plainKey(KeyEvent e) {
        return super.dispatchKeyEvent(e);
    }

    /** The glass tray the dock rests on; the focused app's colour shows as light inside it. */
    View dockTray;
    private int trayColor;
    private boolean freshStart = true;
    // Edit mode: hold OK on a tile; arrows move it, Play/Pause removes it, Menu shows app info, OK or Back ends it.
    private boolean editMode, editArmed;
    private View editHint;
    // Wallpaper choice: -1 rotate through all, 0..n-1 one pinned photo, WALLPAPER_DARK plain dark.
    static final int WALLPAPER_ROTATE = -1, WALLPAPER_DARK = 99;
    // Night dim: a warm, darker veil over the home screen from the chosen hour until 6 AM. 0 = off.
    View nightVeil;
    // Quiet mode: after a pause with no key press everything but the clock fades off the wallpaper.
    static final int[] QUIET_SECONDS = {15, 25, 60};
    private boolean quietNow;
    final Runnable goQuiet = () -> setQuiet(true);
    private ImageView bgPhoto;
    private int bgRes;
    private SpringAnimation springX, springY;
    private float glassTargetX, glassTargetY;
    private boolean glassShown;
    int lastFocused = 0;
    float density;

    final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updateBackground();
            updateNightVeil();
            Today.update(MainActivity.this, false);     // refreshes the headlines when they are over an hour old
            if (glance != null) showGlance(true);         // the idle board turns to its next headline
            handler.postDelayed(this, MINUTE_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (!watchingScreen) {
            watchingScreen = true;
            getApplicationContext().registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    // Only noted here: the IPTV screens may be in front with the guest's library still in memory,
                    // and ending the visit under them could save it over the main profile's. It ends when the
                    // home screen shows next (onResume), where those are cleared and the home screen rebuilt.
                    slept = true;
                    screenWentOff = true;
                }
            }, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF));
        }
        super.onCreate(savedInstanceState);
        UiAudit.attach(this);
        HomeWatchService.setEnabled(this, true);   // Home always opens this launcher
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;
        sheet = new Sheet(this);      // both need the density, so they are made after it is known
        today = new Today(this);
        picker = new Profiles.Picker(this);
        Charts.kid = Profiles.kid(this);
        Charts.rebuild(Profiles.prefs(this));
        Ui.FOCUS = Extras.themeColor(Profiles.prefs(this));        // the theme's colour of focus light
        COLUMNS = Math.max(1, getResources().getInteger(R.integer.columns));

        root = findViewById(R.id.root);
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            Ui.keepInk();                  // selected things stay white with dark words (Ui.select)
            return true;
        });
        glass = findViewById(R.id.glass);
        ambient = findViewById(R.id.ambient);
        heroName = findViewById(R.id.heroName);
        dockDot = findViewById(R.id.dockDot);
        ambientGlow = new GradientDrawable();
        ambientGlow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        ambientGlow.setGradientCenter(0.5f, 1.05f);   // rises from the dock
        ambient.setBackground(ambientGlow);
        ambient.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                ambientGlow.setGradientRadius((r - l) * 0.46f));
        greeting = findViewById(R.id.greeting);
        // Weather, forecast, second clock and status are overlays, so they never push the top bar or grid around.
        weather = new Weather(this, (android.widget.FrameLayout) findViewById(android.R.id.content));
        Frost.flat = lite(prefs());
        weather.setLite(Frost.flat);
        bgPhoto = findViewById(R.id.bgPhoto);
        if (Extras.on(Profiles.prefs(this), "x_season") && !lite(Profiles.prefs(this))) {
            // Seasonal dress (an extra): over the wallpaper, under everything else.
            SeasonView season = new SeasonView(this);
            ViewGroup under = (ViewGroup) bgPhoto.getParent();
            if (season.inSeason()) under.addView(season, under.indexOfChild(bgPhoto) + 1, new ViewGroup.LayoutParams(-1, -1));
        }
        weather.setOnUpdate(() -> {
            if (today.isOpen()) today.render();
        });

        grid = findViewById(R.id.grid);
        dockTray = new View(this);
        dockTray.setBackground(Frost.panel(dockTray, 27 * density));
        dockTray.setAlpha(0f);
        root.addView(dockTray, 3, new FrameLayout.LayoutParams(10, 10));   // above the wallpaper, behind the apps
        // One span unit per cell of any dock size 1..COLUMNS: the dock row splits evenly, grid rows are COLUMNS wide.
        final int spans = lcmUpTo(COLUMNS);
        GridLayoutManager glm = new GridLayoutManager(this, spans);
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return adapter.isDocked(position) ? spans / adapter.dockCount() : spans / COLUMNS;
            }
        });
        grid.setLayoutManager(glm);
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);

        grid.setLayoutAnimation(new LayoutAnimationController(
                AnimationUtils.loadAnimation(this, R.anim.tile_enter), 0.06f));
        adapter = new AppAdapter(this, this, COLUMNS);
        grid.addItemDecoration(new DockDecoration(adapter, COLUMNS, density));
        grid.setAdapter(adapter);

        // tvOS layout: push the dock row to the bottom of the screen; the grid hides below until you press Down.
        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            int dockRow = (int) ((109 + 6 + 12) * density);   // item height plus DockDecoration offsets
            int want = Math.max(0, h - dockRow + (int) (8 * density));
            if (grid.getPaddingTop() != want) {
                grid.setPadding(grid.getPaddingLeft(), want, grid.getPaddingRight(), grid.getPaddingBottom());
            }
        });

        // Keep the glass glued to its tile while the grid scrolls.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                updateTray();
                if (!glassShown) return;
                glassTargetY -= dy;
                if (springY.isRunning()) springY.animateToFinalPosition(glassTargetY);
                else glass.setTranslationY(glassTargetY);
            }
        });

        // Liquid feel: soft springs on the highlight's position.
        springX = new SpringAnimation(glass, DynamicAnimation.TRANSLATION_X);
        springY = new SpringAnimation(glass, DynamicAnimation.TRANSLATION_Y);
        for (SpringAnimation s : new SpringAnimation[]{springX, springY}) {
            s.setSpring(new SpringForce().setStiffness(260f).setDampingRatio(0.58f));
        }

        View btnSettings = findViewById(R.id.btnSettings);
        // The gear opens the Control Center (so does Menu).
        btnSettings.setOnClickListener(v -> showControlCenter());

        // Keep focus on the top bar at its ends and at the top: Android's focus finder would otherwise
        // jump to a tile far below when there is nothing in that direction.
        View.OnKeyListener pillKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && isLeftmostPill(v)) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v.getId() == R.id.btnSettings) {
                showControlCenter();          // Right past the gear slides the Control Center in
                return true;
            }
            return false;
        };
        btnSettings.setOnKeyListener(pillKeys);

        // Extra pill left of the gear: reopen the last app.
        ViewGroup bar = (ViewGroup) btnSettings.getParent();
        btnResume = (TextView) getLayoutInflater().inflate(R.layout.pill_button, bar, false);
        btnResume.setId(R.id.btnResume);
        bar.addView(btnResume, 0);
        btnResume.setOnKeyListener(pillKeys);
        btnResume.setOnClickListener(v -> {
            String pkg = Profiles.prefs(this).getString("last_app", "");
            Intent last = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (last == null) last = getPackageManager().getLaunchIntentForPackage(pkg);
            if (last != null) {
                final Intent go = last;
                vpnGate(pkg, Profiles.prefs(this).getString("last_app_label", ""), () -> {
                    launchedApp = true;
                    open(go);
                });
            }
        });
        // Search (an extra): one search for apps, the IPTV library, films and series.
        btnSearch = (TextView) getLayoutInflater().inflate(R.layout.pill_button, bar, false);
        btnSearch.setId(View.generateViewId());
        btnSearch.setText("\u2315   Search");
        btnSearch.setOnKeyListener(pillKeys);
        btnSearch.setNextFocusDownId(R.id.grid);
        btnSearch.setOnClickListener(v -> search.show(null));
        bar.addView(btnSearch, 0);
        // Tonight (an extra): from 6 PM, one thing to watch, a press away. Filled in on every return home.
        btnTonight = (TextView) getLayoutInflater().inflate(R.layout.pill_button, bar, false);
        btnTonight.setId(View.generateViewId());
        btnTonight.setVisibility(View.GONE);
        btnTonight.setOnKeyListener(pillKeys);
        btnTonight.setNextFocusDownId(R.id.grid);
        btnTonight.setTextColor(0xFFFFFFFF);
        btnTonight.setShadowLayer(7f, 0f, 1f, 0x80000000);
        btnTonight.setMaxWidth((int) (205 * density));     // short enough to clear the date beside the clock
        btnTonight.setSingleLine(true);
        btnTonight.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(btnTonight, bar.indexOfChild(btnResume) + 1);
        // The pill takes only the room left between the date and the other buttons (the weekday, the Resume
        // button and Search all change how much that is); with too little room it steps aside rather than overlap.
        final View dateBlock = findViewById(R.id.leftBlock);
        final ViewGroup topRow = (ViewGroup) bar.getParent();
        topRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitTonight(dateBlock, bar));

        // Who is watching: the active profile's picture, between Resume and the gear. OK changes profile.
        final FrameLayout who = new FrameLayout(this);
        btnProfile = who;
        who.setId(View.generateViewId());
        who.setFocusable(true);
        who.setClickable(true);
        who.setContentDescription("Change profile");
        int ring = (int) (3 * density);
        who.setPadding(ring, ring, ring, ring);
        String[] me = Profiles.current(this);
        int pic = me[3].isEmpty() ? 0 : getResources().getIdentifier(me[3], "drawable", getPackageName());
        View face;
        if (pic != 0) {
            ImageView img = new ImageView(this);
            img.setImageResource(pic);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            face = img;
        } else {
            TextView letter = new TextView(this);
            letter.setText(me[1].substring(0, 1));
            letter.setTextColor(0xFFFFFFFF);
            letter.setGravity(Gravity.CENTER);
            letter.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
            letter.setBackgroundColor(0xFF5E5CE6);
            face = letter;
        }
        Kit.oval(face);
        FrameLayout.LayoutParams faceAt = new FrameLayout.LayoutParams(-1, -1);
        int inset = (int) (3.5f * density);          // inside the ring, so the ring is never drawn over
        faceAt.setMargins(inset, inset, inset, inset);
        who.addView(face, faceAt);
        for (ViewParent up = bar; up instanceof ViewGroup; up = up.getParent()) {
            ((ViewGroup) up).setClipChildren(false);  // the focused picture grows a little past the bar
            ((ViewGroup) up).setClipToPadding(false);
        }
        final Runnable paintWho = () -> {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(0x00000000);
            g.setStroke((int) (2 * density), who.isFocused() ? 0xFFFFFFFF : 0x59FFFFFF);
            who.setBackground(g);
            who.animate().scaleX(who.isFocused() ? 1.12f : 1f).scaleY(who.isFocused() ? 1.12f : 1f).setDuration(Ui.FOCUS_MS).start();
        };
        who.setOnFocusChangeListener((v, f) -> paintWho.run());
        paintWho.run();
        who.setOnClickListener(v -> picker.show());
        who.setOnKeyListener(pillKeys);
        who.setNextFocusDownId(R.id.grid);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams((int) (42 * density), (int) (42 * density));
        wl.setMarginStart((int) (10 * density));
        bar.addView(who, bar.indexOfChild(btnSettings), wl);

        btnResume.setCompoundDrawablePadding((int) (8 * density));
// On clear glass the label and the gear stay white whether or not they have focus.
        btnResume.setTextColor(0xFFFFFFFF);
        btnResume.setShadowLayer(7f, 0f, 1f, 0x80000000);
        ((TextView) btnSettings).setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        for (View pill : new View[]{btnResume, btnSettings, btnTonight}) {
            android.graphics.drawable.StateListDrawable st = new android.graphics.drawable.StateListDrawable();
            st.addState(new int[]{android.R.attr.state_focused}, Frost.glass(pill, -1, true, Ui.FOCUS));
            st.addState(new int[]{}, Frost.glass(pill, -1, false, Ui.FOCUS));
            pill.setBackground(st);
            Ui.watch(pill);                // selected: white with dark words (the state list alone left the words white)
        }
        heroName.setBackground(Frost.panel(heroName, -1));

        // Hide the glass when focus leaves the tiles.
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> {
            boolean onTile = newF != null && newF.getId() == R.id.card;
            if (!onTile) {
                hideGlass();
                hideHero();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        instance = new java.lang.ref.WeakReference<>(this);
        HomeCover.hide();
        weather.refresh(false);
        Today.update(this, false);
        today.stayOpen = false;
        leftForApp = 0;
        if (screenWentOff) {                 // the TV slept, perhaps inside another app: a guest's visit ends now
            screenWentOff = false;
            if (Profiles.endGuest(this)) guestEnded = true;
        }
        if (guestEnded) {                    // the guest's visit ended with the sleep: back to the main profile
            guestEnded = false;
            Library.reset();
            Charts.reset();
            Today.reset();
            recreate();
            return;
        }
        updateTonight();
        if (slept && Extras.on(prefs(), "x_morning")
                && java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) < 10) morning = true;
        // Started by the IPTV player for one person's page (the home screen itself had been closed meanwhile):
        // whoever is watching is already known, so the page opens without "Who's watching?" in between.
        final Intent started = getIntent();
        if (firstShow && started != null && started.getStringArrayExtra("open_person") != null) {
            firstShow = false;
            final String[] who = started.getStringArrayExtra("open_person");
            started.removeExtra("open_person");
            grid.postDelayed(() -> today.openPersonFromOutside(who), 500);
        }
        // Started by `--ez closepicker true` (testing from a computer): no "Who's watching?" this time.
        if (started != null && started.getBooleanExtra("closepicker", false)) {
            started.removeExtra("closepicker");
            slept = false;
            firstShow = false;
        }
        if (slept || firstShow) {            // just started, or back from sleep: who is watching?
            slept = false;
            firstShow = false;
            if (!picker.isOpen()) picker.show();
        }
        resumed = true;
        if (Profiles.entering) {             // a profile was just chosen: arrive, do not just appear
            Profiles.entering = false;
            arrive(true);
        }
        applyContrast();
        String lastPkg = Profiles.prefs(this).getString("last_app", "");
        boolean canResume = !lastPkg.isEmpty() && (getPackageManager().getLeanbackLaunchIntentForPackage(lastPkg) != null
                || getPackageManager().getLaunchIntentForPackage(lastPkg) != null);
        btnResume.setText((tonightShort && tonightWanted ? "\u25B6  " : "Resume ") + Profiles.prefs(this).getString("last_app_label", ""));
        btnResume.setVisibility(canResume ? View.VISIBLE : View.GONE);
        btnSearch.setVisibility(Extras.on(prefs(), "x_search") ? View.VISIBLE : View.GONE);
        glassShown = false;
        glass.setAlpha(0f);
        heroShown = false;
        heroName.setAlpha(0f);
        dockDot.setAlpha(0f);
        ambient.setAlpha(0f);
        adapter.rebound = false;
        adapter.reload();
        if (freshStart) grid.scheduleLayoutAnimation();   // the entrance animation plays once, not on every return
        updateNightVeil();
        armQuiet();
        updateGreeting();
        updateBackground();
        handler.postDelayed(minuteTick, MINUTE_MS);

        // Return to the tile we left from, or the first one.
        grid.post(() -> {
            if (freshStart) {            // first show: the app used last, else the first dock app
                if (adapter.getItemCount() == 0) return;  // async reload will focus once ready
                freshStart = false;
                lastFocused = Math.max(0, adapter.positionOf(prefs().getString("last_app", "")));
                focusTile(lastFocused);
                return;
            }
            if (launchedApp && btnResume.getVisibility() == View.VISIBLE) {
                // Back from an app: land on Resume, so one press of OK returns to it.
                launchedApp = false;
                btnResume.requestFocus();
                return;
            }
            launchedApp = false;
            View focused = getCurrentFocus();
            RecyclerView.ViewHolder fh = focused != null ? grid.findContainingViewHolder(focused) : null;
            if (fh != null) {
                // The tiles were redrawn under a tile that kept the selection: give it its selected look again.
                if (adapter.rebound && focused.getId() == R.id.card && fh.getBindingAdapterPosition() >= 0)
                    onTileFocused(fh.getBindingAdapterPosition(), focused);
                return;
            }
            focusTile(lastFocused);
        });
    }

    @Override
    public void onTilesReloaded(boolean wasEmpty) {
        if (!resumed || sheet.isOpen() || today.isOpen() || search.isOpen() || picker.isOpen()) return;
        if (freshStart && adapter.getItemCount() > 0) {
            freshStart = false;
            grid.scheduleLayoutAnimation();
            lastFocused = Math.max(0, adapter.positionOf(prefs().getString("last_app", "")));
            focusTile(lastFocused);
        } else if (wasEmpty && getCurrentFocus() == null) {
            focusTile(lastFocused);
        }
    }

    /** Off screen: side pages and their views are dropped, so the launcher idles as small as it can. */
    @Override
    protected void onStop() {
        super.onStop();
        sheet.dismissNow();
        closeVpnAsk();
        if (!today.stayOpen) today.dismissNow();
        else leftForApp = System.currentTimeMillis();   // an app opened from Watch Next is in front now
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) {
            slept = true;
            if (Profiles.endGuest(this)) guestEnded = true;
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (grid != null && grid.getHandler() != null) grid.getHandler().removeCallbacksAndMessages(null);
        if (noticeView != null) {
            noticeView.animate().cancel();
            noticeView = null;
        }
        UiAudit.detach(this);
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(goQuiet);
        if (quietNow) {
            quietNow = false;
            grid.setAlpha(1f);
            ((View) findViewById(R.id.btnSettings).getParent()).setAlpha(1f);
            weather.setHidden(false, 0);
        }
        if (editMode) {
            editMode = false;
            adapter.setEditMode(false);
            if (editHint != null) editHint.setAlpha(0f);
        }
        handler.removeCallbacks(minuteTick);
    }

    /** `am start ... --ez edit true` opens the home screen straight into edit mode (handy from a computer). */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Started again with nothing attached: that is the Home button (or this app's own tile). Home means the
        // home screen itself, so whatever page or panel is open slides away.
        if (intent != null && (intent.getExtras() == null || intent.getExtras().isEmpty())) {
            // Except once: Home pressed in an app that Watch Next (or the Daily Brief) opened comes back to that
            // page, where the viewer left it. Home pressed again, with the page in front, goes to the home screen.
            boolean backToPage = !resumed && today != null && today.isOpen() && today.stayOpen
                    && leftForApp > 0 && System.currentTimeMillis() - leftForApp < 6 * 3600_000L;
            if (search.isOpen()) search.close();
            closeVpnAsk();
            if (sheet != null && sheet.isOpen()) sheet.close();
            if (today != null && today.isOpen() && !backToPage) today.close();
            if (editMode) stopEdit();
        }
        if (intent != null && intent.getBooleanExtra("edit", false)) grid.postDelayed(this::startEdit, 400);
        // `--ei trywp N` shows wallpaper N until the launcher restarts (for checking glass against any picture).
        if (intent != null && intent.getIntExtra("trywp", -1) >= 0) previewWallpaper(intent.getIntExtra("trywp", -1));
        if (intent != null && intent.getBooleanExtra("panel", false)) grid.postDelayed(this::showControlCenter, 400);
        if (intent != null && intent.getBooleanExtra("today", false)) grid.postDelayed(today::show, 400);
        // `--ei setlite 1` (or 0) switches Lite mode, as the Control Center switch does.
        if (intent != null && intent.getIntExtra("setlite", -1) >= 0) {
            setLite(intent.getIntExtra("setlite", 0) == 1);
        }
        // `--ez closepicker true` dismisses the "Who's watching?" screen (for checking the home screen from a computer).
        if (intent != null && intent.getBooleanExtra("closepicker", false)) picker.close();
        if (intent != null && intent.getBooleanExtra("person", false)) grid.postDelayed(today::showFirstPerson, 400);
        if (intent != null && intent.getIntExtra("own", 0) < 0) {
            final int which = intent.getIntExtra("own", 0), part = intent.getIntExtra("part", 0);
            grid.postDelayed(() -> today.showOwn(which, part), 400);
        }
        if (intent != null && intent.getBooleanExtra("appmenu", false)) grid.postDelayed(() -> {
            final String pkg = adapter.pkgAt(Math.max(0, lastFocused));
            if (!sheet.isOpen() && !pkg.isEmpty()) sheet.show(() -> sheet.appMenu(pkg), null);
        }, 400);
        if (intent != null && intent.getBooleanExtra("homehelp", false)) grid.postDelayed(() -> {
            if (!sheet.isOpen()) sheet.show(sheet::homePage, null);
        }, 400);
        if (intent != null && intent.getStringArrayExtra("open_person") != null) {
            final String[] who = intent.getStringArrayExtra("open_person");
            if (picker.isOpen()) picker.close();
            grid.postDelayed(() -> today.openPersonFromOutside(who), 300);
        }
        // `--es searchnext "words"`: the search as Watch Next's own box opens it (Watch Next only).
        if (intent != null && intent.getStringExtra("searchnext") != null) {
            final String words = intent.getStringExtra("searchnext");
            if (picker.isOpen()) picker.close();
            grid.postDelayed(() -> search.show(words, true), 400);
        }
        if (intent != null && intent.getStringExtra("search") != null) {
            final String words = intent.getStringExtra("search");
            if (picker.isOpen()) picker.close();
            grid.postDelayed(() -> search.show(words), 400);
        }
        if (intent != null && intent.getBooleanExtra("match", false)) grid.postDelayed(today::showMatch, 400);
        if (intent != null && intent.getBooleanExtra("glance", false)) grid.postDelayed(() -> setQuiet(true), 400);
        if (intent != null && intent.getBooleanExtra("extras", false)) grid.postDelayed(() -> {
            if (!sheet.isOpen()) sheet.show(sheet::extrasPage, null);
        }, 400);
        if (intent != null && intent.getIntExtra("mood", -1) >= 0) {
            final int which = intent.getIntExtra("mood", 0);
            grid.postDelayed(() -> today.showMood(which), 400);
        }
        if (intent != null && intent.getBooleanExtra("news", false)) grid.postDelayed(() -> today.show(Today.NEWS, false), 400);
        if (intent != null && intent.getBooleanExtra("seeall", false)) grid.postDelayed(today::showFirstDetail, 400);
        if (intent != null && intent.getBooleanExtra("title", false)) grid.postDelayed(today::showFirstTitle, 400);
        if (intent != null && intent.getBooleanExtra("wallpapers", false)) grid.postDelayed(() -> {
            if (!sheet.isOpen()) sheet.show(() -> sheet.wallpaperPage(prefs().getInt("wallpaper_folder", 0)), null);
        }, 400);
        if (intent != null && intent.getBooleanExtra("customize", false)) grid.postDelayed(() -> {
            if (!sheet.isOpen()) sheet.show(() -> sheet.settingsPage(sheet::close), null);
        }, 400);
    }

    @Override
    public void onBackPressed() {
        if (sheet.isOpen()) sheet.back();        // Back steps out of a sheet page, then out of the sheet
        else if (today.isOpen()) today.close();
        // Home screen: Back goes nowhere.
    }

    // ---- glass highlight -------------------------------------------------------------------------

    @Override
    public void onTileFocused(int position, View card) {
        lastFocused = position;
        grid.post(this::updateTray);
        if (editMode) card.post(() -> placeEditHint(card));
        if (adapter.isDocked(position)) {
            onDockFocused(position, card);
            return;
        }
        magnifyDock(-1);
        // Tile rect in root coordinates, using layout positions (ignores the scale animation).
        Rect r = new Rect(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        float pad = 6f * density;        // matches GlassView's glow inset
        float w = card.getWidth() * AppAdapter.FOCUS_SCALE + 2 * pad;
        float h = card.getHeight() * AppAdapter.FOCUS_SCALE + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        float y = r.exactCenterY() - h / 2f;

        ViewGroup.LayoutParams lp = glass.getLayoutParams();
        if (lp.width != (int) w || lp.height != (int) h) {
            lp.width = (int) w;
            lp.height = (int) h;
            glass.setLayoutParams(lp);
            glass.setRadius(Math.min(card.getWidth(), card.getHeight()) * AppAdapter.CORNER_RATIO * AppAdapter.FOCUS_SCALE + pad);
        }
        glassTargetX = x;
        glassTargetY = y;
        if (!glassShown) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
            glass.animate().alpha(1f).setDuration(180).start();
            glassShown = true;
        } else {
            springX.animateToFinalPosition(x);
            springY.animateToFinalPosition(y);
        }
        View item = (View) card.getParent();
        hideHero();
        // Scroll just enough so the whole glass (not only the tile) is visible.
        Rect want = new Rect(0, -(int) pad * 2, item.getWidth(), item.getHeight() + (int) pad);
        grid.requestChildRectangleOnScreen(item, want, false);
    }

    // ---- top shelf -------------------------------------------------------------------------------

    private void onDockFocused(int position, View card) {
        hideGlass();
        View item = (View) card.getParent();
        int decoratedTop = item.getTop() - (int) (6 * density);
        int dy = decoratedTop - grid.getPaddingTop();
        if (Math.abs(dy) > 1) grid.smoothScrollBy(0, dy);
        magnifyDock(position);
        Rect r = new Rect(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        r.offset(0, -dy);
        showHero(position, r);
    }

    /** Scale dock icons by distance from the focused one; focused < 0 resets them all. */
    private void magnifyDock(int focused) {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm == null) return;
        for (int i = 0; i < adapter.dockCount(); i++) {
            View item = lm.findViewByPosition(i);
            View card = item != null ? item.findViewById(R.id.card) : null;
            if (card == null) continue;
            int d = focused < 0 ? Integer.MAX_VALUE : Math.abs(i - focused);
            float s = d == 0 ? DOCK_MAGNIFY : d == 1 ? DOCK_NEIGHBOUR : 1f;
            float lift = d == 0 ? DOCK_LIFT_DP : d == 1 ? DOCK_NEIGHBOUR_LIFT_DP : 0f;
            card.setPivotX(card.getWidth() / 2f);
            card.setPivotY(card.getHeight());
            card.animate().scaleX(s).scaleY(s).translationY(-lift * density)
                    .setDuration(160).setInterpolator(new DecelerateInterpolator()).withLayer().start();
            // The shadow grows from the same point (the icon's bottom centre) so it stays under the icon.
            View shadow = item.findViewById(R.id.shadow);
            shadow.setPivotX(shadow.getWidth() / 2f);
            shadow.setPivotY(card.getBottom() - shadow.getTop());
            shadow.animate().scaleX(s).scaleY(s).translationY(-lift * density)
                    .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    // Name tooltip above the magnified icon, dot below it, and a soft glow in the app's colour.
    private void showHero(int position, Rect card) {
        if (heroName instanceof QuietText) ((QuietText) heroName).setTextInPlace(adapter.labelAt(position));
        else heroName.setText(adapter.labelAt(position));
        heroName.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        float iconTop = card.bottom - card.height() * DOCK_MAGNIFY - DOCK_LIFT_DP * density;
        heroName.setX(card.exactCenterX() - heroName.getMeasuredWidth() / 2f);
        heroName.setY(iconTop - 8 * density - heroName.getMeasuredHeight());
        dockDot.setX(card.exactCenterX() - dockDot.getWidth() / 2f);
        dockDot.setY(card.bottom + 3 * density);
        heroName.animate().alpha(editMode ? 0f : 1f).setDuration(160).start();   // the edit popover sits there
        dockDot.animate().alpha(1f).setDuration(160).start();
        if (lite(prefs())) return;                 // no coloured glow behind the dock in Lite mode
        int color = adapter.ambientColorAt(position);
        if (!heroShown) {
            setAmbient(color);
            ambient.animate().alpha(1f).setDuration(600).start();
            heroShown = true;
        } else if (color != ambientColor) {
            ambient.animate().alpha(0.35f).setDuration(200).withEndAction(() -> {
                setAmbient(color);
                ambient.animate().alpha(1f).setDuration(500).start();
            }).start();
        }
    }

    /**
     * Sizes and places the glass tray under the dock row, and puts the focused app's colour inside it as a pool
     * of light under that app. Called whenever the dock moves or focus changes.
     */
    private android.graphics.drawable.GradientDrawable trayGlow;
    private int trayGlowColor = -1;

    void updateTray() {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        int n = adapter == null ? 0 : adapter.dockCount();
        View a = lm == null || n == 0 ? null : lm.findViewByPosition(0), z = n == 0 || lm == null ? null : lm.findViewByPosition(n - 1);
        View ca = a == null ? null : a.findViewById(R.id.card), cz = z == null ? null : z.findViewById(R.id.card);
        if (ca == null || cz == null || ca.getWidth() == 0) {
            dockTray.setAlpha(0f);
            return;
        }
        Rect ra = new Rect(0, 0, ca.getWidth(), ca.getHeight()), rz = new Rect(0, 0, cz.getWidth(), cz.getHeight());
        root.offsetDescendantRectToMyCoords(ca, ra);
        root.offsetDescendantRectToMyCoords(cz, rz);
        int padX = (int) (18 * density), padY = (int) (13 * density);
        int w = rz.right - ra.left + 2 * padX, h = ra.height() + 2 * padY;
        ViewGroup.LayoutParams lp = dockTray.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            dockTray.setLayoutParams(lp);
        }
        dockTray.setX(ra.left - padX + grid.getTranslationX());
        dockTray.setY(ra.top - padY);
        dockTray.setAlpha(grid.getAlpha());
        // Coloured light inside the glass, pooled under the focused dock app.
        View f = getCurrentFocus();
        boolean onDock = f != null && f.getId() == R.id.card && adapter.isDocked(lastFocused) && !quietNow;
        // One glow, attached once and changed in place: giving the tray a new foreground on every move asked for a
        // layout of the whole home screen each time (measured: 32 ms a frame with 150 ms hitches along the dock).
        if (trayGlow == null) {
            trayGlow = new android.graphics.drawable.GradientDrawable();
            trayGlow.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
            trayGlow.setCornerRadius(27 * density);
            trayGlow.setAlpha(0);
            dockTray.setForeground(trayGlow);
        }
        if (onDock && trayColor != 0) {
            Rect rf = new Rect(0, 0, f.getWidth(), f.getHeight());
            root.offsetDescendantRectToMyCoords(f, rf);
            int c = trayColor & 0x00FFFFFF;
            if (c != trayGlowColor) {
                trayGlowColor = c;
                trayGlow.setColors(new int[]{0x8C000000 | c, 0x33000000 | c, 0x00000000 | c});
            }
            trayGlow.setGradientCenter((rf.exactCenterX() - (ra.left - padX)) / (float) w, 0.62f);
            trayGlow.setGradientRadius(h * 1.9f);
            trayGlow.setAlpha(255);
        } else {
            trayGlow.setAlpha(0);
        }
        dockTray.invalidate();
    }

    private void setAmbient(int color) {
        ambientColor = color;
        trayColor = color;
        int c = color & 0x00FFFFFF;
        // A quiet hint of the focused app's colour: muted, low opacity, pooled under the dock only, so the
        // wallpaper stays the picture and the focused tile (scale, lift, shine) carries the emphasis.
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] *= 0.55f;
        hsv[2] = Math.min(hsv[2], 0.80f);
        c = Color.HSVToColor(hsv) & 0x00FFFFFF;
        ambientGlow.setColors(new int[]{0x00000000 | c, 0x00000000 | c, 0x00000000 | c});   // colour lives in the dock tray now
        grid.post(this::updateTray);
    }

    void hideHero() {
        if (!heroShown) return;
        heroShown = false;
        heroName.animate().alpha(0f).setDuration(160).start();
        dockDot.animate().alpha(0f).setDuration(160).start();
        ambient.animate().alpha(0f).setDuration(300).start();
        magnifyDock(-1);
    }

    void hideGlass() {
        if (!glassShown) return;
        glassShown = false;
        glass.animate().alpha(0f).setDuration(160).start();
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        int count = adapter.getItemCount();
        int dock = adapter.dockCount();
        int target;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position < dock) return false;             // dock row: let focus move to the top bar
            int col = (position - dock) % COLUMNS;
            if (position - dock < COLUMNS) {
                if (dock == 0) return false;
                target = Math.min(col, dock - 1);          // first grid row: up to the dock
            } else {
                target = position - COLUMNS;
            }
        } else {
            if (position < dock) {
                if (count == dock) return true;            // nothing below the dock
                target = Math.min(dock + position, count - 1);
            } else {
                int lastRowStart = dock + ((count - 1 - dock) / COLUMNS) * COLUMNS;
                if (position >= lastRowStart) return true; // already on the last row: stay put
                target = Math.min(position + COLUMNS, count - 1);
            }
        }
        focusTile(target);
        return true;
    }

    private static int lcmUpTo(int n) {
        int l = 1;
        for (int i = 2; i <= n; i++) {
            int a = l, b = i;
            while (b != 0) { int t = a % b; a = b; b = t; }
            l = l / a * i;
        }
        return l;
    }

    // ---- dock editing ----------------------------------------------------------------------------

    @Override
    public void onTileMenu(int position, View card) {
        final String pkg = adapter.pkgAt(position);
        // Hold OK: the quick menu for that app (an extra). Folders, and a child's profile, go straight to moving.
        if (!editMode && pkg != null && !pkg.isEmpty() && Extras.on(prefs(), "x_menu") && !Profiles.kid(this)
                && adapter.isApp(position)) {
            sheet.show(() -> sheet.appMenu(pkg), null);
            return;
        }
        startEdit(true);
    }

    /** The system's own page for an app: storage, permissions, clear data. */
    void openAppInfo(String pkg) {
        try {
            launchedApp = true;
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + pkg))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            notice("Can't open the system's page for this app");
        }
    }

    /**
     * Runs one command through the stick's own debugging service (as HomeWatchService does), off the main
     * thread. Says `done` when it worked; runs `otherwise` on the main thread when the service is off or refuses.
     */
    void runShell(final String command, final String done, final Runnable otherwise) {
        if (LocalAdb.refused()) {               // this stick refused its own debugging connection just now: no point waiting
            otherwise.run();
            return;
        }
        Ui.work(() -> {
            boolean ok = false;
            try {
                String out = LocalAdb.shell(getApplicationContext(), command + "; echo rc=$?", 8_000);
                ok = out != null && out.contains("rc=0");
            } catch (Throwable t) {
                android.util.Log.i("tvhome", "shell not available: " + t);
            }
            final boolean worked = ok;
            runOnUiThread(() -> {
                if (worked) notice(done);
                else otherwise.run();
            });
        });
    }

    void startEdit() {
        startEdit(false);
    }

    /** okHeld: entered by holding OK, so that OK must be let go before OK means Done. */
    void startEdit(boolean okHeld) {
        if (editMode) return;
        // Only on the home screen itself: never under "Who's watching?", a page or a pane (its hint showed over them).
        if (picker.isOpen() || sheet.isOpen() || today.isOpen() || search.isOpen()) return;
        editMode = true;
        editArmed = !okHeld;
        String pkg = adapter.pkgAt(lastFocused);
        adapter.setEditMode(true);
        focusAfterLayout(pkg);
        if (editHint == null) {
            // A compact glass popover that sits just above the app being moved, with the Fire TV remote's own
            // buttons drawn next to what each one does.
            LinearLayout bar = new LinearLayout(this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding((int) (18 * density), (int) (10 * density), (int) (20 * density), (int) (10 * density));
            final boolean kid = Profiles.kid(this);       // a child's profile: moving only
            int[] keys = kid ? new int[]{Glyph.KEY_DPAD, Glyph.KEY_OK}
                    : new int[]{Glyph.KEY_DPAD, Glyph.KEY_PLAY_PAUSE, Glyph.KEY_FORWARD, Glyph.KEY_MENU, Glyph.KEY_OK};
            String[] what = kid ? new String[]{"Move", "Done"} : new String[]{"Move", "Remove", "To More apps", "Info", "Done"};
            for (int i = 0; i < keys.length; i++) {
                ImageView key = new ImageView(this);
                key.setImageDrawable(new Glyph(keys[i], 0xFFFFFFFF));
                LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams((int) (20 * density), (int) (20 * density));
                kl.setMarginStart(i == 0 ? 0 : (int) (16 * density));
                bar.addView(key, kl);
                TextView t = new TextView(this);
                t.setText(what[i]);
                t.setTextColor(0xF2FFFFFF);
                t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
                t.setPadding((int) (6 * density), 0, 0, 0);
                bar.addView(t);
            }
            bar.setBackground(Frost.panel(bar, -1));       // a capsule of clear glass
            bar.animate().setUpdateListener(a -> bar.invalidate());
            ((ViewGroup) findViewById(android.R.id.content)).addView(bar, new FrameLayout.LayoutParams(-2, -2));
            bar.setAlpha(0f);
            editHint = bar;
        }
        editHint.animate().alpha(1f).setDuration(220).start();
    }

    /** Keeps the edit popover centred just above the tile being moved. */
    private void placeEditHint(View card) {
        if (editHint == null) return;
        editHint.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        Rect r = new Rect(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        boolean docked = adapter.isDocked(lastFocused);
        float top = docked ? r.bottom - r.height() * DOCK_MAGNIFY - DOCK_LIFT_DP * density
                : r.exactCenterY() - r.height() * AppAdapter.FOCUS_SCALE / 2f;
        float w = editHint.getMeasuredWidth(), h = editHint.getMeasuredHeight();
        float x = Math.max(16 * density, Math.min(root.getWidth() - w - 16 * density, r.exactCenterX() - w / 2f));
        float y = Math.max(16 * density, top - h - 14 * density);
        if (editHint.getAlpha() == 0f || editHint.getX() == 0f) {
            editHint.setX(x);
            editHint.setY(y);
        } else {
            editHint.animate().x(x).y(y).setDuration(200).start();
        }
    }

    private void stopEdit() {
        if (!editMode) return;
        editMode = false;
        String pkg = adapter.pkgAt(lastFocused);
        adapter.setEditMode(false);
        focusAfterLayout(pkg);
        if (editHint != null) editHint.animate().alpha(0f).setDuration(180).start();
    }

    @Override
    public boolean onTileKey(int position, KeyEvent event) {
        if (!editMode) {
            int dockN0 = adapter.dockCount();
            // Left past the first app in a row slides the Today page in from that side.
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) {
                boolean firstInRow = position < dockN0 ? position == 0 : (position - dockN0) % COLUMNS == 0;
                if (!firstInRow) return false;
                if (!Today.enabled(prefs()) && !Today.moviesOn(prefs())) return true;   // both pages are switched off
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) today.show();
                return true;
            }
            // Right past the last app in a row slides the Control Center in from that side.
            if (event.getKeyCode() != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            int dockN = adapter.dockCount(), total = adapter.getItemCount();
            boolean last = position < dockN ? position == dockN - 1
                    : (position - dockN) % COLUMNS == COLUMNS - 1 || position == total - 1;
            if (!last) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) showControlCenter();
            return true;
        }
        int key = event.getKeyCode();
        boolean ok = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (ok) editArmed = true;
            return true;
        }
        if (event.getRepeatCount() > 0) return true;
        String pkg = adapter.pkgAt(position);
        int dock = adapter.dockCount(), count = adapter.getItemCount();
        boolean docked = position < dock;
        boolean moved = false, tried = false;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (editArmed) stopEdit();
                return true;
            case KeyEvent.KEYCODE_BACK:
                stopEdit();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                int dir = key == KeyEvent.KEYCODE_DPAD_LEFT ? Order.LEFT : key == KeyEvent.KEYCODE_DPAD_RIGHT ? Order.RIGHT
                        : key == KeyEvent.KEYCODE_DPAD_UP ? Order.UP : Order.DOWN;
                int[] to = Order.step(dir, docked, docked ? position : position - dock, dock, count - dock, COLUMNS);
                if (to == null) break;
                tried = to[0] == 1 && !docked;          // heading into the dock: it may be full
                moved = adapter.place(pkg, to[0] == 1, to[1]);
                break;
            }
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MENU:
                if (Profiles.kid(this)) return true;       // a child may move apps, never remove, hide or open their settings
                if (key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) return toMoreApps(position, pkg);
                if (key == KeyEvent.KEYCODE_MENU) {
                    stopEdit();
                    open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
                    return true;
                }
                removeApp(position, pkg);
                return true;
            default:
                return true;
        }
        if (moved) focusAfterLayout(pkg);
        else if (tried) notice(getString(R.string.dock_full));
        return true;
    }

    /** Edit mode, Fast forward: off the home screen and into More apps (Control Center). Hold OK on it there to bring it back. */
    private boolean toMoreApps(final int position, String pkg) {
        String name = adapter.labelAt(position);
        stopEdit();
        adapter.sendToUtilities(pkg);
        notice(name + " moved to More apps, in the Control Center");
        grid.post(() -> focusTile(Math.min(position, adapter.getItemCount() - 1)));
        return true;
    }

    private View noticeView;

    /**
     * A short message in a capsule of glass that drops in under the top edge and lifts away again: the
     * launcher's own notice, in place of Android's grey toast.
     */
    void notice(String message) {
        if (isFinishing() || isDestroyed()) return;
        final ViewGroup content = findViewById(android.R.id.content);
        if (noticeView != null) content.removeView(noticeView);
        final TextView t = new TextView(this);
        t.setText(message);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        t.setShadowLayer(6f, 0f, 1f, 0x80000000);
        t.setPadding((int) (22 * density), (int) (11 * density), (int) (22 * density), (int) (11 * density));
        t.setBackground(Frost.panel(t, -1));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = (int) (26 * density);
        content.addView(t, lp);
        noticeView = t;
        t.setAlpha(0f);
        t.setTranslationY(-18 * density);
        t.animate().alpha(1f).translationY(0f).setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
        handler.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || t.getParent() == null) return;
            t.animate().alpha(0f).translationY(-12 * density).setDuration(320).withEndAction(() -> {
                content.removeView(t);
                if (noticeView == t) noticeView = null;
            }).start();
        }, 3200);
    }

    /** Edit mode, Play/Pause: uninstall a downloaded app (Android asks to confirm) or hide a built-in one. */
    private void removeApp(int position, String pkg) {
        boolean system = adapter.isSystemAt(position);
        String name = adapter.labelAt(position);
        stopEdit();
        if (system) {
            adapter.hide(pkg);
            notice(name + " hidden. Bring it back from Edit apps in the Control Center");
            grid.post(() -> focusTile(Math.min(position, adapter.getItemCount() - 1)));
        } else {
            open(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
        }
    }


    /** After the dock changes, focus the app's new tile once the grid has re-laid out. */
    private void focusAfterLayout(String pkg) {
        hideHero();
        ((GridLayoutManager) grid.getLayoutManager()).getSpanSizeLookup().invalidateSpanIndexCache();
        grid.invalidateItemDecorations();
        grid.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                grid.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                int pos = adapter.positionOf(pkg);
                RecyclerView.ViewHolder vh = pos >= 0 ? grid.findViewHolderForAdapterPosition(pos) : null;
                if (vh == null) {
                    focusTile(Math.max(pos, 0));
                    return;
                }
                View c = vh.itemView.findViewById(R.id.card);
                // The tile usually kept the selection while it moved; then only its surroundings need telling.
                if (!c.isFocused()) c.requestFocus();
                else onTileFocused(pos, c);
            }
        });
    }

    void focusTile(int position) {
        if (adapter.getItemCount() == 0) return;
        final int pos = Math.max(0, Math.min(position, adapter.getItemCount() - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            vh.itemView.findViewById(R.id.card).requestFocus();
            return;
        }
        // Not laid out yet: scroll there, then focus once the scroll settles.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(pos);
                View target = h != null ? h.itemView.findViewById(R.id.card) : rv.getChildAt(0);
                if (target != null) target.requestFocus();
            }
        });
        grid.smoothScrollToPosition(pos);
    }

    // ---- top bar ---------------------------------------------------------------------------------

    // Morning 5-12, afternoon 12-17, evening 17-22, night 22-5. Indexes GREETINGS.
    private static final int[] GREETINGS = {
            R.string.good_morning, R.string.good_afternoon, R.string.good_evening, R.string.good_night};

    private static int dayPart() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hour < 5) return 3;
        if (hour < 12) return 0;
        if (hour < 17) return 1;
        if (hour < 22) return 2;
        return 3;
    }

    private void updateGreeting() {
        String text = getString(GREETINGS[dayPart()]);
        String name = Profiles.current(this)[1];
        greeting.setText(name.isEmpty() ? text : text + ", " + name);
    }

    /**
     * The wallpapers. The first fourteen keep their original positions (a pinned photo is saved by position);
     * the fifteen added later follow. Credits and licences are in CREDITS.md.
     */
    static final int[] WALLPAPERS = {
            R.drawable.bg_morning, R.drawable.wp_01, R.drawable.wp_02, R.drawable.bg_afternoon, R.drawable.wp_03,
            R.drawable.wp_04, R.drawable.wp_05, R.drawable.bg_evening, R.drawable.wp_06, R.drawable.wp_07,
            R.drawable.wp_08, R.drawable.bg_night, R.drawable.wp_09, R.drawable.wp_10,
            R.drawable.wp_11, R.drawable.wp_12, R.drawable.wp_13, R.drawable.wp_14, R.drawable.wp_15,
            R.drawable.wp_16, R.drawable.wp_17, R.drawable.wp_18, R.drawable.wp_19, R.drawable.wp_20,
            R.drawable.wp_21, R.drawable.wp_22, R.drawable.wp_23, R.drawable.wp_24, R.drawable.wp_25};
    /** Folders in the wallpaper picker, and the positions in WALLPAPERS that belong to each. */
    static final String[] FOLDERS = {"All", "Nature", "City", "Vibrant", "Dark"};
    static final int[][] FOLDER_ITEMS = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28},
            {1, 2, 6, 8, 9, 10, 12, 13, 20},                       // canyon, peaks, pier, fern, meadow, valley, ...
            {0, 3, 7, 11},                                         // the four skylines
            {14, 15, 16, 17, 18, 21, 22, 23, 24, 25, 26, 27, 28},  // illustrated and colourful
            {4, 5, 11, 12, 19, 20}};                               // easy on the eyes at night
    private static final long WALLPAPER_EVERY_MS = 15 * 60_000;
    /** Position being previewed in the picker, or -1. */
    private int previewing = -1;

    android.content.SharedPreferences prefs() {
        return Profiles.prefs(this);
    }

    /**
     * Lite mode (a switch in the Control Center): only the clock and the apps. No wallpaper photo, no glass
     * effects, no weather, no Movies or News pages and nothing fetched in the background.
     */
    static boolean lite(android.content.SharedPreferences p) {
        return p.getBoolean("lite", false);
    }

    /**
     * Switches Lite mode. On: saved headlines, charts, logos and posters are deleted, apps idling in the
     * background are closed to free memory (not the one on the Resume button), and the home screen is rebuilt
     * bare. Off: the home screen is rebuilt in full and fetches its data again.
     */
    void setLite(boolean on) {
        prefs().edit().putBoolean("lite", on).apply();
        if (on) {
            Today.purge(this);
            Charts.purge(prefs());
            String keep = prefs().getString("last_app", "");
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            for (android.content.pm.ApplicationInfo app : getPackageManager().getInstalledApplications(0)) {
                if (app.packageName.equals(getPackageName()) || app.packageName.equals(keep)) continue;
                try {
                    am.killBackgroundProcesses(app.packageName);     // only processes Android itself counts as idle
                } catch (Exception ignored) {
                }
            }
        }
        recreate();
        System.gc();
    }

    /**
     * Living wallpaper (an extra): the skyline at the matching time of day, and a darker, moodier photo while
     * it is raining, snowing, stormy or foggy by day. Overrides the pinned or rotating wallpaper while on.
     */
    private int livingWallpaper() {
        int part = Extras.dayPart(), kind = weather == null ? 0 : weather.kind() % WeatherIcon.NIGHT;
        boolean grey = kind == WeatherIcon.RAIN || kind == WeatherIcon.STORM || kind == WeatherIcon.SNOW || kind == WeatherIcon.FOG;
        if (grey && part != 3) return 12;
        return part == 0 ? 0 : part == 1 ? 3 : part == 2 ? 7 : 11;      // morning, afternoon, evening, night skyline
    }

    void updateBackground() {
        int mode = prefs().getInt("wallpaper_mode", WALLPAPER_ROTATE);
        int[] pool = FOLDER_ITEMS[Math.max(0, Math.min(FOLDER_ITEMS.length - 1, prefs().getInt("wallpaper_folder", 0)))];
        boolean living = previewing < 0 && !lite(prefs()) && Extras.on(prefs(), "x_living");
        int res = living ? WALLPAPERS[livingWallpaper()]
                : previewing >= 0 ? WALLPAPERS[previewing]
                : mode == WALLPAPER_DARK || lite(prefs()) ? -1
                : mode >= 0 && mode < WALLPAPERS.length ? WALLPAPERS[mode]
                : WALLPAPERS[pool[(int) (System.currentTimeMillis() / WALLPAPER_EVERY_MS % pool.length)]];
        if (res == bgRes) return;
        boolean first = bgRes == 0;
        bgRes = res;
        if (first) {
            showWallpaper(res);
            return;
        }
        // Fade through black so the swap isn't a jump cut.
        bgPhoto.animate().alpha(0f).setDuration(350).withEndAction(() -> {
            showWallpaper(res);
            bgPhoto.animate().alpha(1f).setDuration(600);
        });
    }

    private static volatile android.graphics.Bitmap cachedLiteTexture;

    private void showWallpaper(int res) {
        if (res == -1) {
            // Plain dark: a tiny near-black bitmap immediately, and Lite's matte grain built off the main thread.
            android.graphics.Bitmap dark = android.graphics.Bitmap.createBitmap(16, 9, android.graphics.Bitmap.Config.RGB_565);
            dark.eraseColor(0xFF0C0C0F);
            if (lite(prefs())) {
                android.graphics.Bitmap ready = cachedLiteTexture;
                if (ready != null && !ready.isRecycled()) {
                    bgPhoto.setImageDrawable(new android.graphics.drawable.BitmapDrawable(getResources(), ready));
                } else {
                    bgPhoto.setImageDrawable(new android.graphics.drawable.BitmapDrawable(getResources(), dark));
                    Ui.work(() -> {
                        final android.graphics.Bitmap tex = liteTexture();
                        cachedLiteTexture = tex;
                        handler.post(() -> {
                            if (isFinishing() || isDestroyed() || bgRes != -1 || !lite(prefs())) return;
                            bgPhoto.setImageDrawable(new android.graphics.drawable.BitmapDrawable(getResources(), tex));
                        });
                    });
                }
            } else {
                bgPhoto.setImageDrawable(new android.graphics.drawable.BitmapDrawable(getResources(), dark));
            }
        } else {
            bgPhoto.setImageResource(res);
        }
        applyContrast();
    }

    /**
     * Lite mode's background: black with a little texture, made in code (no image file, about 1 MB in RGB_565).
     * A fine grain like matte paper, slightly lifted toward the upper left as if lit from there, so the screen
     * reads as a surface and not as a switched-off panel.
     */
    private static android.graphics.Bitmap liteTexture() {
        final int w = 960, h = 540;
        int[] px = new int[w * h];
        java.util.Random r = new java.util.Random(7);          // the same grain every time
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double dx = (x - w * 0.28) / w, dy = (y - h * 0.22) / h;
                double lift = Math.max(0, 1 - Math.sqrt(dx * dx + dy * dy) * 1.25) * 9;   // soft light, upper left
                int grain = r.nextInt(9) - 4;                                             // the texture
                int fibre = (x * 3 + y * 5) % 23 == 0 ? 2 : 0;                            // faint diagonal weave
                int v = Math.max(0, Math.min(255, (int) (7 + lift) + grain + fibre));
                px[y * w + x] = 0xFF000000 | v << 16 | v << 8 | Math.min(255, v + 2);     // a hint of cool blue
            }
        }
        android.graphics.Bitmap full = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Bitmap compact = full.copy(android.graphics.Bitmap.Config.RGB_565, false);
        if (compact != null) {
            full.recycle();
            return compact;
        }
        return full;
    }

    String wallpaperLabel() {
        int mode = prefs().getInt("wallpaper_mode", WALLPAPER_ROTATE);
        return mode == WALLPAPER_DARK ? "Dark" : mode >= 0 ? "Pinned"
                : "Rotate " + FOLDERS[Math.max(0, Math.min(FOLDERS.length - 1, prefs().getInt("wallpaper_folder", 0)))];
    }

    /** Wallpaper picker: show this photo on the screen now, without saving it. */
    void previewWallpaper(int index) {
        previewing = index;
        updateBackground();
    }

    /** Wallpaper picker closed or a choice was made: back to whatever is saved. */
    void endWallpaperPreview() {
        if (previewing < 0) {
            updateBackground();
            return;
        }
        previewing = -1;
        updateBackground();
    }

    // ---- night dim -------------------------------------------------------------------------------

    static final int NIGHT_NOW = -1;
    static final int[] NIGHT_HOURS = {0, NIGHT_NOW, 20, 21, 22, 23};

    String nightLabel() {
        int h = prefs().getInt("night_hour", 0);
        return h == 0 ? "Off" : h == NIGHT_NOW ? "On" : (h - 12) + " PM";
    }

    /** Between the chosen hour and 6 AM the home screen gets a warm, darker veil. Other apps are not affected. */
    void updateNightVeil() {
        int from = prefs().getInt("night_hour", 0), hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean on = from == NIGHT_NOW || (from != 0 && (hour >= from || hour < 6));
        if (nightVeil == null) {
            if (!on) return;
            nightVeil = new View(this);
            nightVeil.setBackgroundColor(0x66160A00);
            nightVeil.setAlpha(0f);
            ((ViewGroup) findViewById(android.R.id.content)).addView(nightVeil, new FrameLayout.LayoutParams(-1, -1));
            nightVeil.bringToFront();
        }
        nightVeil.animate().alpha(on ? 1f : 0f).setDuration(800).start();
    }

    // ---- quiet mode ------------------------------------------------------------------------------

    String quietLabel() {
        return prefs().getBoolean("quiet_mode", true) ? "On" : "Off";
    }

    void armQuiet() {
        handler.removeCallbacks(goQuiet);
        if (!resumed) return;                    // not while an app is in front: onResume arms it again
        if (prefs().getBoolean("quiet_mode", true)) handler.postDelayed(goQuiet, prefs().getInt("quiet_seconds", 25) * 1000L);
    }

    /** Quiet: only the clock and the wallpaper stay. Any key brings the home screen back. */
    private void setQuiet(boolean quiet) {
        if (quiet && (!resumed || editMode || sheet.isOpen() || today.isOpen() || picker.isOpen())) {
            armQuiet();
            return;
        }
        if (quiet == quietNow) return;
        quietNow = quiet;
        long ms = quiet ? 900 : 220;
        float a = quiet ? 0f : 1f;
        grid.animate().alpha(a).setDuration(ms).withEndAction(this::updateTray).start();
        if (quiet) dockTray.animate().alpha(0f).setDuration(ms).start();
        ((View) findViewById(R.id.btnSettings).getParent()).animate().alpha(a).setDuration(ms).start();
        weather.setHidden(quiet, quiet ? 900 : 220);
        showGlance(quiet && Extras.on(prefs(), "x_glance") && !lite(prefs()));
        if (quiet) {
            hideGlass();
            hideHero();
        } else {
            View f = getCurrentFocus();
            if (f != null && f.getId() == R.id.card) onTileFocused(lastFocused, f);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && Extras.on(prefs(), "x_sounds")) {
            // Sounds (an extra): a soft system click for a move, a slightly fuller one for a press.
            int k = event.getKeyCode();
            int fx = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER ? android.media.AudioManager.FX_KEY_CLICK
                    : k == KeyEvent.KEYCODE_DPAD_UP ? android.media.AudioManager.FX_FOCUS_NAVIGATION_UP
                    : k == KeyEvent.KEYCODE_DPAD_DOWN ? android.media.AudioManager.FX_FOCUS_NAVIGATION_DOWN
                    : k == KeyEvent.KEYCODE_DPAD_LEFT ? android.media.AudioManager.FX_FOCUS_NAVIGATION_LEFT
                    : k == KeyEvent.KEYCODE_DPAD_RIGHT ? android.media.AudioManager.FX_FOCUS_NAVIGATION_RIGHT : -1;
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (fx >= 0 && am != null) am.playSoundEffect(fx, 0.5f);
        }
        if (vpnAsk != null) return vpnKey(event);
        if (search.isOpen()) return search.onKey(event);
        if (picker.isOpen()) return picker.onKey(event);
        if (today.isOpen() && !sheet.isOpen()) return today.onKey(event);
        if (quietNow) {
            // The first press only wakes the screen; it does not also act on a tile nobody could see.
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                setQuiet(false);
                armQuiet();
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) armQuiet();
        return super.dispatchKeyEvent(event);
    }

    // ---- apps that should only be used with the VPN on --------------------------------------------------------

    /** The owner does not want these used without the VPN: opening one while it is off asks first. */
    static final java.util.Set<String> NEEDS_VPN = new java.util.HashSet<>(java.util.Arrays.asList("com.netflix.ninja"));

    private View vpnAsk;
    private final java.util.List<TextView> vpnButtons = new java.util.ArrayList<>();
    private int vpnAt;
    private Runnable vpnGo;

    /** Runs `go` at once, or, for an app in NEEDS_VPN while no VPN is connected, asks first. */
    void vpnGate(String pkg, String name, Runnable go) {
        if (pkg == null || !NEEDS_VPN.contains(pkg) || Vpn.on(this)) {
            go.run();
            return;
        }
        showVpnAsk(name == null || name.isEmpty() ? "this app" : name, go);
    }

    /** The package an intent would open, or null. */
    String packageOf(Intent i) {
        if (i == null) return null;
        if (i.getComponent() != null) return i.getComponent().getPackageName();
        if (i.getPackage() != null) return i.getPackage();
        android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(i, 0);
        return r == null || r.activityInfo == null ? null : r.activityInfo.packageName;
    }

    private void showVpnAsk(String name, Runnable go) {
        final ViewGroup content = findViewById(android.R.id.content);
        FrameLayout layer = new FrameLayout(this);
        layer.setBackgroundColor(0xB3050608);
        layer.setClickable(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding((int) (34 * density), (int) (28 * density), (int) (34 * density), (int) (28 * density));
        panel.setBackground(Frost.panel(panel, 28 * density));
        ImageView shield = new ImageView(this);
        shield.setImageResource(R.drawable.ms_vpn);
        shield.setColorFilter(0xFFFF6961);
        panel.addView(shield, new LinearLayout.LayoutParams((int) (40 * density), (int) (40 * density)));
        TextView title = new TextView(this);
        title.setText("The VPN is off");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setPadding(0, (int) (14 * density), 0, 0);
        panel.addView(title);
        TextView say = new TextView(this);
        say.setText("Are you sure you want to open " + name + " without it? Turn the VPN on first to watch with it.");
        say.setTextColor(0xD9FFFFFF);
        say.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        say.setLineSpacing(0f, 1.25f);
        say.setPadding(0, (int) (8 * density), 0, (int) (22 * density));
        panel.addView(say, new LinearLayout.LayoutParams((int) (470 * density), -2));
        LinearLayout row = new LinearLayout(this);
        vpnButtons.clear();
        String[] words = {"Turn on the VPN", "Open " + name + " anyway", "Cancel"};
        for (int i = 0; i < words.length; i++) {
            TextView b = new TextView(this);
            b.setText(words[i]);
            b.setTextColor(i == 1 ? 0xFFFF8A80 : 0xFFFFFFFF);         // going on without it is the one in red
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            b.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            b.setSingleLine(true);
            b.setGravity(Gravity.CENTER);
            b.setPadding((int) (22 * density), (int) (11 * density), (int) (22 * density), (int) (11 * density));
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
            bl.setMarginEnd((int) (12 * density));
            row.addView(b, bl);
            vpnButtons.add(b);
        }
        panel.addView(row);
        layer.addView(panel, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        content.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        vpnAsk = layer;
        vpnGo = go;
        vpnAt = 0;                                   // the safe choice first
        paintVpnAsk();
        layer.setAlpha(0f);
        panel.setScaleX(0.96f);
        panel.setScaleY(0.96f);
        layer.animate().alpha(1f).setDuration(Ui.REVEAL_MS).start();
        panel.animate().scaleX(1f).scaleY(1f).setDuration(Ui.MOVE_MS).setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    private void paintVpnAsk() {
        for (int i = 0; i < vpnButtons.size(); i++) {
            TextView b = vpnButtons.get(i);
            b.setBackground(Frost.glass(b, -1, i == vpnAt, Ui.FOCUS));
            b.animate().scaleX(i == vpnAt ? 1.05f : 1f).scaleY(i == vpnAt ? 1.05f : 1f).setDuration(Ui.FOCUS_MS).start();
        }
    }

    private void closeVpnAsk() {
        if (vpnAsk == null) return;
        ((ViewGroup) findViewById(android.R.id.content)).removeView(vpnAsk);
        vpnAsk = null;
        vpnButtons.clear();
        vpnGo = null;
    }

    /** Every key while the VPN question is up: Left and Right choose, OK does it, Back cancels. */
    private boolean vpnKey(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() > 0) return true;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                vpnAt = Math.max(0, vpnAt - 1);
                paintVpnAsk();
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                vpnAt = Math.min(vpnButtons.size() - 1, vpnAt + 1);
                paintVpnAsk();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER: {
                int at = vpnAt;
                Runnable go = vpnGo;
                closeVpnAsk();
                if (at == 0) {
                    Intent vpn = null;
                    for (String[] app : Vpn.APPS) if (vpn == null) vpn = Vpn.launch(this, app);
                    if (vpn != null) open(vpn);
                    else notice("No VPN app is on this TV");
                } else if (at == 1 && go != null) go.run();
                break;
            }
            case KeyEvent.KEYCODE_BACK:
                closeVpnAsk();
                break;
            default:
                break;
        }
        return true;
    }

    /** Re-picks text colours and the frosted-glass backdrop for whatever fills the screen now. */
    private void applyContrast() {
        bgPhoto.post(() -> {
            android.graphics.drawable.Drawable d = bgPhoto.getDrawable();
            if (!(d instanceof android.graphics.drawable.BitmapDrawable) || weather == null) return;
            android.graphics.Bitmap src = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
            if (src == null || src.isRecycled()) return;
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(src, 96, 54, true);
            Frost.setBackdrop(src);
            sheet.refresh();
            today.refresh();
            dockTray.invalidate();
            findViewById(R.id.btnSettings).invalidate();
            btnResume.invalidate();
            weather.applyContrast(small, bgPhoto, greeting, findViewById(R.id.clock), findViewById(R.id.ampm),
                    findViewById(R.id.date));
            if (small != src) small.recycle();
        });
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (sheet.isOpen()) sheet.close();
            else showControlCenter();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---- side pages ------------------------------------------------------------------------------

    /** The glass sheet on the right (Control Center and its pages) and the Today page on the left. */
    Sheet sheet;
    Today today;

    void showControlCenter() {
        if (editMode || today.isOpen()) return;
        // In a child's profile the Control Center (apps, settings, switching profile) is for a grown-up.
        if (Profiles.kid(this)) picker.askPin(() -> sheet.show(sheet::mainPage, null));
        else sheet.show(sheet::mainPage, null);
    }

    private TextView btnTonight;
    private LinearLayout glance;
    private int glanceTurn;

    /**
     * Glance board (an extra): while the home screen is idle, three quiet lines sit under the clock: the
     * coming hours, one headline (a different one each minute), and tonight's pick.
     */
    private void showGlance(boolean show) {
        ViewGroup content = findViewById(android.R.id.content);
        if (!show) {
            if (glance != null) {
                final View old = glance;
                glance = null;
                old.animate().alpha(0f).setDuration(200).withEndAction(() -> content.removeView(old)).start();
            }
            return;
        }
        if (picker.isOpen()) return;         // nothing is drawn over "Who's watching?"
        if (glance == null) {
            glance = new LinearLayout(this);
            glance.setOrientation(LinearLayout.VERTICAL);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (470 * density), -2, Gravity.TOP | Gravity.START);
            lp.leftMargin = (int) (60 * density);
            lp.topMargin = (int) (142 * density);       // clear of the weather line under the clock
            content.addView(glance, lp);
            if (nightVeil != null) nightVeil.bringToFront();
            glance.setAlpha(0f);
            glance.animate().alpha(1f).setDuration(900).start();
        }
        glance.removeAllViews();
        StringBuilder hours = new StringBuilder();
        java.util.List<Weather.Slot> hs = weather.hours();
        for (int i = 0; i < Math.min(5, hs.size()); i++) {
            hours.append(i > 0 ? "     " : "").append(hs.get(i).label.replace(" ", "")).append("  ").append(hs.get(i).hi).append("\u00B0");
        }
        if (weather.hasData()) glanceLine(hours + "     H " + weather.high() + "\u00B0  L " + weather.low() + "\u00B0", 13, 0xE6FFFFFF, 0);
        String[] news = Today.enabled(prefs()) ? Today.headline(prefs(), glanceTurn++) : null;
        if (news != null) {
            glanceLine(news[0], 17, 0xFFFFFFFF, 18);
            glanceLine(news[1], 11, 0xB3FFFFFF, 3);
        }
        if (btnTonight.getVisibility() == View.VISIBLE) glanceLine(String.valueOf(btnTonight.getText()), 13, 0xE6FFFFFF, 18);
    }

    private void glanceLine(String s, int sp, int color, int topDp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
        t.setMaxLines(3);
        t.setLineSpacing(0f, 1.2f);
        t.setShadowLayer(8f, 0f, 1f, 0x99000000);
        t.setPadding(0, (int) (topDp * density), 0, 0);
        glance.addView(t);
    }
    /** Set on a morning wake when the Morning screen extra is on: the Daily Brief opens once the picker is done. */
    private static boolean morning;
    /** Set when a guest was active as the TV went to sleep: the home screen is rebuilt for the main profile. */
    private static boolean guestEnded;
    /** Set by the screen going off anywhere; the home screen ends a guest's visit when it next shows. */
    private static boolean screenWentOff;
    /** The screen going off anywhere (also inside another app) counts as sleep: "Who's watching?" next time, a guest's visit ends. */
    private static boolean watchingScreen;

    /** The "Who's watching?" screen was dismissed without changing profile. */
    /** The home screen's entrance after a profile is chosen: it comes forward out of the dark and settles. */
    void arrive(boolean fromDark) {
        final View all = root;                  // the home screen itself; "Who's watching?" sits above it and fades away
        all.animate().cancel();
        if (fromDark) all.setAlpha(0f);
        all.setScaleX(1.07f);
        all.setScaleY(1.07f);
        all.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(fromDark ? 460 : 620)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
    }

    void afterPicker() {
        if (!morning) return;
        morning = false;
        if (Today.enabled(prefs())) today.show(Today.NEWS, false);
    }

    /**
     * The Tonight button: after 6 PM (until 2 AM) it names one thing to watch: a series with new episodes
     * first, then the top of the watchlist that is not yet watched, then the first recommendation.
     */
    private boolean tonightWanted;
    /** While Tonight is up, Resume says only the app's name (after a play mark), to leave Tonight its words. */
    private boolean tonightShort;

    /** Gives the Tonight pill the width left beside the date, or hides it when that is too little. */
    private void fitTonight(View dateBlock, View bar) {
        if (btnTonight == null || !tonightWanted) return;
        int others = bar.getWidth() - (btnTonight.getVisibility() == View.VISIBLE ? btnTonight.getWidth() : 0);
        int room = bar.getRight() - others - dateBlock.getRight() - (int) (28 * density);
        int most = Math.min(room, (int) (300 * density));
        boolean fits = most >= (int) (110 * density);
        if (fits && btnTonight.getMaxWidth() != most) btnTonight.setMaxWidth(most);
        int want = fits ? View.VISIBLE : View.GONE;
        if (btnTonight.getVisibility() != want) btnTonight.post(() -> btnTonight.setVisibility(want));
    }

    private void updateTonight() {
        android.content.SharedPreferences p = prefs();
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String[] pick = null;
        String lead = "Tonight: ";
        if (Extras.on(p, "x_tonight") && !lite(p) && !Profiles.kid(this) && (h >= 18 || h < 2)) {
            java.util.List<String[]> fresh = Extras.on(p, "x_episodes") ? Charts.newEpisodes(p) : new java.util.ArrayList<String[]>();
            if (!fresh.isEmpty()) {
                pick = fresh.get(0);
                lead = "New episodes: ";
            }
            for (String[] t : Library.list(p, Library.WATCHLIST)) {
                if (pick == null && (Library.flags(p, t[3]) & Library.WATCHED) == 0) pick = t;
            }
            java.util.List<String[]> picks = Charts.picks();
            if (pick == null && picks != null && !picks.isEmpty()) pick = picks.get(0);
        }
        if (pick == null) {
            tonightWanted = false;
            tonightShort = false;
            btnTonight.setVisibility(View.GONE);
            if (btnSearch != null && !"\u2315   Search".contentEquals(btnSearch.getText())) btnSearch.setText("\u2315   Search");
            return;
        }
        // Tonight needs room beside the date: Search gives up its word and keeps its mark meanwhile.
        if (btnSearch != null) {
            btnSearch.setText("\u2315");
            btnSearch.setContentDescription("Search");
        }
        tonightShort = true;
        final String[] item = pick;
        tonightWanted = true;
        btnTonight.setText(lead + item[0]);
        btnTonight.setVisibility(View.VISIBLE);
        btnTonight.setOnClickListener(v -> today.openTitleNow(item));
    }

    Profiles.Picker picker;
    /** The round profile picture on the home screen's top bar. */
    private View btnProfile;
    /** True until the home screen has been shown once in this process (not after a rebuild for a profile switch). */
    private static boolean firstShow = true;
    /** Set when the stick went to sleep with the launcher up: the next time it shows, it asks who is watching. */
    private static boolean slept;           // kept across recreate() (the end of a guest's visit)

    /**
     * Clears the home screen for a side page (or brings it back): apps, tray, top-bar buttons and the weather
     * line fade, and the apps drift `shiftDp` toward the side they are making room on. While hidden, the home
     * screen cannot take focus.
     */
    void setHomeHidden(boolean hidden, float shiftDp) {
        View bar = (View) findViewById(R.id.btnSettings).getParent();
        handler.removeCallbacks(goQuiet);
        if (hidden) {
            hideGlass();
            hideHero();
            grid.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            findViewById(R.id.btnSettings).setFocusable(false);
            btnResume.setFocusable(false);
            btnProfile.setFocusable(false);
            btnTonight.setFocusable(false);
            if (btnSearch != null) btnSearch.setFocusable(false);
            grid.animate().alpha(0f).translationX(shiftDp * density).setDuration(260)
                    .setInterpolator(new DecelerateInterpolator(1.6f)).start();
            dockTray.animate().alpha(0f).setDuration(200).start();
            bar.animate().alpha(0f).setDuration(200).start();
            weather.setHidden(today != null && today.isOpen(), 200);
        } else {
            if (sheet.isOpen() || today.isOpen()) return;      // another side page is still up
            grid.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            findViewById(R.id.btnSettings).setFocusable(true);
            btnResume.setFocusable(true);
            btnProfile.setFocusable(true);
            btnTonight.setFocusable(true);
            if (btnSearch != null) btnSearch.setFocusable(true);
            grid.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(new DecelerateInterpolator(1.6f))
                    .withEndAction(this::updateTray).start();
            bar.animate().alpha(1f).setDuration(220).start();
            weather.setHidden(false, 220);
            armQuiet();
            focusTile(lastFocused);
        }
    }

    void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            notice("Not available on this TV");
        }
    }

    /** True for the first visible pill in the top bar: Left stops there. */
    private static boolean isLeftmostPill(View v) {
        ViewGroup bar = (ViewGroup) v.getParent();
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE) return c == v;
        }
        return false;
    }
}
