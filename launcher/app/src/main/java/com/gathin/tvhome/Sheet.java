package com.gathin.tvhome;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.Callable;

/**
 * The glass sheet on the right edge of the screen and every page shown in it: the Control Center, the option
 * pages behind its controls (hold OK), the wallpaper picker, Utilities, and the one settings page that holds
 * every adjustable thing for weather, clocks and news.
 *
 * It is part of the home screen, not a separate window: full height, attached on the right, rounded on the
 * left. Opening it slides it in while the apps drift away; Left from a page's first column, or Back, steps back
 * one page and finally slides it out.
 */
final class Sheet {

    private static final int WIDTH_DP = 424, OVERHANG_DP = 36;

    private final MainActivity a;
    private final float d;
    private View panel;
    private LinearLayout rows;
    private TextView help;
    private Runnable back = () -> { };
    private Runnable onClosed;
    private int width;

    Sheet(MainActivity activity) {
        a = activity;
        d = activity.density;
    }

    boolean isOpen() {
        return panel != null;
    }

    void refresh() {
        if (panel != null) Frost.refresh(panel);
    }

    /** Back or Left-from-the-first-column: one step back. */
    void back() {
        up();
    }

    /** Opens the sheet on `firstPage`. `closed` (may be null) runs after it has slid away. */
    void show(Runnable firstPage, Runnable closed) {
        if (panel != null) return;
        Vpn.invalidateCache();
        places.clear();
        onClosed = closed;
        panel = a.getLayoutInflater().inflate(R.layout.popup_inputs, a.root, false);
        final View p = panel;
        p.setBackground(Frost.sheet(p, 34 * d));
        p.animate().setUpdateListener(an -> Frost.refresh(p));
        p.setElevation(0f);
        rows = p.findViewById(R.id.rows);
        rows.getLayoutParams().height = ViewGroup.LayoutParams.MATCH_PARENT;
        int over = px(OVERHANG_DP);
        width = px(WIDTH_DP) + over;
        ((ViewGroup) p).setClipChildren(false);
        ((ViewGroup) p).setClipToPadding(false);
        rows.setClipChildren(false);
        rows.setClipToPadding(false);
        rows.setPadding(px(26), px(26), px(22) + over, px(12));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        lp.rightMargin = -over;                       // the right edge sits off-screen
        p.setTag(R.id.label, UiAudit.PANE);              // drawn over the home screen
        ((ViewGroup) a.findViewById(android.R.id.content)).addView(p, lp);
        if (a.nightVeil != null) a.nightVeil.bringToFront();   // Night dim covers the sheet as well
        a.setHomeHidden(true, -56);
        firstPage.run();
        p.setTranslationX(width);
        p.animate().translationX(0f).setDuration(Ui.SLIDE_IN_MS).setInterpolator(new DecelerateInterpolator(2.2f))
                .withEndAction(() -> {
                    p.animate().setUpdateListener(null);
                    Frost.refresh(p);
                }).start();
    }

    /** Slides the sheet back off the right edge. */
    void close() {
        if (panel == null) return;
        final View p = panel;
        p.animate().setUpdateListener(null);
        p.animate().translationX(width).setDuration(Ui.SLIDE_OUT_MS).setInterpolator(new AccelerateInterpolator(1.3f))
                .withEndAction(this::dismissNow).start();
    }

    /** Removes the sheet at once, for modules that open another screen. */
    void dismissNow() {
        if (panel == null) return;
        if (widening != null) {
            widening.cancel();
            widening = null;
        }
        panel.animate().setUpdateListener(null);
        panel.animate().cancel();
        ((ViewGroup) a.findViewById(android.R.id.content)).removeView(panel);
        panel = null;
        clearThumbs();
        Frost.setSheetClear(false);
        a.endWallpaperPreview();
        a.setHomeHidden(false, 0);
        if (themeChanged) {                  // the colour of focus light is set when the home screen is built
            themeChanged = false;
            a.recreate();
        }
        Runnable r = onClosed;
        onClosed = null;
        if (r != null) r.run();
    }

    // =============================== the Control Center ===============================

    /**
     * Top to bottom: title with two round shortcuts; a weather card; six controls; the apps used most recently;
     * a line of help for whatever has focus; and, at the very bottom, clocks and device status.
     * OK on a control switches it on or off; holding OK opens its options.
     */
    void mainPage() {
        start(this::close);
        wide(false);
        LinearLayout header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        TextView title = new TextView(a);
        title.setText("Control Center");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        // With the VPN tile showing, Night dim sits up here as a round button: lit amber while it is on.
        final boolean vpn = Extras.on(a.prefs(), "x_vpn");
        if (vpn) {
            final ImageView night = (ImageView) round(header, R.drawable.ms_bedtime, "Night dim: a warmer, darker screen. OK: on or off. Hold OK: schedule.", () -> {
            });
            final Runnable tint = () -> night.getDrawable().setTint(a.prefs().getInt("night_hour", 0) != 0 ? Ui.NIGHT | 0xFF000000 : 0xFFFFFFFF);
            tint.run();
            night.setOnClickListener(v -> {
                a.prefs().edit().putInt("night_hour", a.prefs().getInt("night_hour", 0) != 0 ? 0 : MainActivity.NIGHT_NOW).apply();
                a.updateNightVeil();
                tint.run();
                say("Night dim: " + a.nightLabel());
            });
            night.setOnLongClickListener(v -> {
                nightPage();
                return true;
            });
        }
        round(header, R.drawable.ms_wifi, "Wi-Fi: opens network settings.",
                () -> a.open(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        round(header, R.drawable.ms_settings, "Settings: opens Fire TV settings.",
                () -> a.open(new Intent(Settings.ACTION_SETTINGS)));
        rows.addView(header, new LinearLayout.LayoutParams(-1, -2));

        final int gap = 14;                      // the same space between every group on this page
        final boolean lite = MainActivity.lite(a.prefs());
        View first = lite ? null : weatherStrip(gap);     // Lite mode fetches no weather
        spacer();                                // free height is shared equally between the groups

        // Top row: what gets used most (do something now). Second row: how the screen looks (set and forget).
        final int tools = a.adapter.utilities().size(), hiddenN = a.adapter.hiddenCount();
        LinearLayout r1 = row(rows, gap);
        module(r1, R.drawable.ms_timer, Ui.SLEEP, true, "Sleep timer",
                () -> SleepTimer.minutesLeft() == 0 ? "Off" : SleepTimer.minutesLeft() + " min",
                () -> SleepTimer.minutesLeft() > 0,
                "OK: sleep in 30 minutes, or cancel. Hold OK for other times.",
                () -> SleepTimer.set(a, SleepTimer.minutesLeft() > 0 ? 0 : 30), this::sleepPage);
        module(r1, R.drawable.ms_handyman, Ui.UTILITIES, false, "More apps", () -> tools + " apps", () -> true,
                "Every app kept off the home screen. Hold OK on one to move it back.", this::utilitiesPage, null);
        module(r1, R.drawable.ms_apps, Ui.EDIT, false, "Edit apps",
                () -> hiddenN > 0 ? hiddenN + " hidden" : "", () -> true,
                "Move, pin, hide or uninstall apps." + (hiddenN > 0 ? " Hold OK: unhide all." : ""),
                () -> {
                    dismissNow();
                    a.grid.postDelayed(a::startEdit, 380);
                }, hiddenN > 0 ? () -> {
                    dismissNow();
                    a.adapter.unhideAll();
                } : null);

        LinearLayout r2 = row(rows, 10);
        if (vpn) module(r2, R.drawable.ms_vpn, Ui.GREEN, false, "VPN", () -> Vpn.state(a), () -> Vpn.on(a),
                "Surfshark and NordVPN. OK opens the app, or shows how to get it.", () -> {
                    android.content.Intent only = null;
                    int count = 0;
                    for (String[] app : Vpn.APPS) {
                        android.content.Intent intent = Vpn.launch(a, app);
                        if (intent != null) {
                            only = intent;
                            count++;
                        }
                    }
                    if (count == 1 && only != null) {
                        dismissNow();
                        a.open(only);
                    } else {
                        vpnPage();
                    }
                }, null);
        else module(r2, R.drawable.ms_bedtime, Ui.NIGHT, true, "Night dim", a::nightLabel,
                () -> a.prefs().getInt("night_hour", 0) != 0,
                "OK: warmer, darker screen on or off. Hold OK to schedule it.",
                () -> {
                    a.prefs().edit().putInt("night_hour", a.prefs().getInt("night_hour", 0) != 0 ? 0 : MainActivity.NIGHT_NOW).apply();
                    a.updateNightVeil();
                }, this::nightPage);
        module(r2, R.drawable.ms_visibility_off, Ui.QUIET, true, "Quiet", a::quietLabel,
                () -> a.prefs().getBoolean("quiet_mode", true),
                "OK: show only the clock when idle. Hold OK to set the delay.",
                () -> {
                    a.prefs().edit().putBoolean("quiet_mode", !a.prefs().getBoolean("quiet_mode", true)).apply();
                    a.armQuiet();
                }, this::quietPage);
        if (lite) pad(r2, 3);                    // Lite mode has no wallpaper to choose
        else {
            module(r2, R.drawable.ms_wallpaper, Ui.WALLPAPER, false, "Wallpaper", a::wallpaperLabel, () -> true,
                    "Folders, live preview, rotate or pin a photo.",
                    () -> wallpaperPage(a.prefs().getInt("wallpaper_folder", 0)), null);     // range-checked in wallpaperPage
        }

        // What the focused button does, right under the buttons it describes.
        helpLine(1);
        spacer();

        if (first == null) first = r1.getChildAt(0);
        final SharedPreferences p = a.prefs();
        // The two side pages, each with its own switch (not offered in Lite mode, which has neither).
        if (!lite) {
            LinearLayout pages = row(rows, gap);
            toggleChip(pages, Today.NAME_MOVIES, true, () -> Today.moviesOn(p) ? "On" : "Off", () -> Today.moviesOn(p), Ui.GREEN,
                    "Movies and series, left of the apps. OK: on/off. Hold OK: customize.",
                    () -> {
                        p.edit().putBoolean("movies_on", !Today.moviesOn(p)).apply();
                        say(Today.moviesOn(p) ? "Watch Next on: press Left from the first app." : "Watch Next off.");
                    }, () -> settingsPage(this::mainPage));
            toggleChip(pages, Today.NAME_NEWS, true, () -> Today.enabled(p) ? "On" : "Off", () -> Today.enabled(p), Ui.GREEN,
                    "News and weather, left of Watch Next. OK: on/off. Hold OK: customize.",
                    () -> {
                        p.edit().putBoolean("today_on", !Today.enabled(p)).apply();
                        say(Today.enabled(p) ? (Today.moviesOn(p) ? "Daily Brief on: it is left of Watch Next."
                                : "Daily Brief on: press Left from the first app.") : "Daily Brief off.");
                    }, () -> settingsPage(this::mainPage));
        }
        LinearLayout who = row(rows, lite ? gap : 8);
        toggleChip(who, "Profile", false, () -> Profiles.current(a)[1], () -> false, Ui.CYAN,
                "Who is watching. OK switches profile.", () -> {
                    dismissNow();
                    a.picker.show();
                }, null);
        toggleChip(who, "More settings", false, () -> "", () -> false, Ui.CYAN,
                "Kids lock, world clocks, Lite mode, theme, sounds and the extras.", this::extrasPage, null);

        spacer();
        // The foot of the sheet: world clocks, daylight and device status, each on its own labelled line.
        String sun = a.prefs().getString("wx_sun", "");
        footLine("CLOCKS", a.weather.clocksLine(), gap);
        if (lite) footLine("SUN", sun.startsWith("Sun") ? sun.substring(3).trim() : sun, 5);   // room for it only without the page switches
        footLine("DEVICE", a.weather.deviceStatus(), 5);
        focus(first);
    }

    /**
     * The coming hours in evenly spaced columns, with the day's high and low. OK changes the weather place.
     */
    private View weatherStrip(int topDp) {
        Weather w = a.weather;
        LinearLayout card = new LinearLayout(a);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setFocusable(true);
        card.setClickable(true);
        card.setPadding(px(14), px(8), px(8), px(8));
        TextView hl = text(w.hasData() ? "H " + w.high() + "\u00B0\nL " + w.low() + "\u00B0" : "\u2013", 12, 0xFFFFFFFF);
        hl.setLineSpacing(0f, 1.3f);
        card.addView(hl, new LinearLayout.LayoutParams(px(50), -2));
        List<Weather.Slot> hs = w.hours();
        for (int i = 0; i < Math.min(6, hs.size()); i++) {
            Weather.Slot s = hs.get(i);
            LinearLayout cell = new LinearLayout(a);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView t = text(s.label.replace(" ", ""), 11, 0xCCFFFFFF);
            t.setSingleLine(true);
            cell.addView(t);
            // No pictures here: the temperature, and the sky in one word under it.
            TextView deg = text(s.hi + "\u00B0", 13, 0xFFFFFFFF);
            deg.setPadding(0, px(2), 0, 0);
            cell.addView(deg);
            TextView sky = text(skyWord(s.kind), 11, 0xB3FFFFFF);
            sky.setSingleLine(true);
            cell.addView(sky);
            card.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        final Runnable paint = () -> card.setBackground(Frost.glass(card, Ui.MODULE * d, card.isFocused(), Ui.CYAN));
        card.setOnFocusChangeListener((v, f) -> {
            paint.run();
            card.animate().scaleX(f ? 1.03f : 1f).scaleY(f ? 1.03f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (f) say((w.warning().isEmpty() ? "Weather for " + w.place() : w.warning()) + ". OK changes the place.");
        });
        card.setOnClickListener(v -> locationPage(this::mainPage, null));
        card.setOnKeyListener(keys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(topDp);
        lp.setMarginEnd(px(10));                 // lines up with the right edge of the buttons below
        rows.addView(card, lp);
        return card;
    }

    /** The sky in one short word, for the hour-by-hour line. */
    private static String skyWord(int kind) {
        switch (kind % WeatherIcon.NIGHT) {
            case WeatherIcon.PARTLY:
                return "Partly";
            case WeatherIcon.CLOUDY:
                return "Cloudy";
            case WeatherIcon.FOG:
                return "Fog";
            case WeatherIcon.RAIN:
                return "Rain";
            case WeatherIcon.SNOW:
                return "Snow";
            case WeatherIcon.STORM:
                return "Storm";
            default:
                return "Clear";
        }
    }

    private void footLine(String name, String value, int topDp) {
        if (value.isEmpty()) return;
        LinearLayout r = row(rows, topDp);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView n = text(name, 11, 0x99FFFFFF);
        n.setLetterSpacing(0.18f);
        r.addView(n, new LinearLayout.LayoutParams(px(62), -2));
        TextView v = text(value, 11, 0xE6FFFFFF);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(v, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    /** A capsule holding a name and its current value, for the lower section of the Control Center. */
    private View toggleChip(LinearLayout parent, String name, boolean isSwitch, Callable<String> value, Callable<Boolean> on, int color,
                            String helpText, Runnable press, Runnable hold) {
        LinearLayout c = new LinearLayout(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setPadding(px(14), 0, px(14), 0);
        TextView n = text(name, 12, 0xFFFFFFFF);
        n.setSingleLine(true);
        c.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        // A switch shows its state as a small lamp beside a white label, which reads on any wallpaper.
        final GradientDrawable lamp = new GradientDrawable();
        lamp.setShape(GradientDrawable.OVAL);
        if (isSwitch) {
            View dot = new View(a);
            dot.setBackground(lamp);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(px(7), px(7));
            dl.setMarginEnd(px(6));
            c.addView(dot, dl);
        }
        TextView v = text("", 11, 0xF2FFFFFF);
        c.addView(v);
        final Runnable paint = () -> {
            boolean lit = false;
            String val = "";
            try {
                lit = on.call();
                val = value.call();
            } catch (Exception ignored) {
            }
            v.setText(val);
            lamp.setColor(lit ? color : 0x59FFFFFF);
            c.setBackground(Frost.glass(c, -1, c.isFocused(), color, lit));
        };
        c.setOnFocusChangeListener((view, f) -> {
            paint.run();
            c.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (f) say(helpText);
        });
        c.setOnClickListener(view -> {
            press.run();
            if (panel != null && c.getParent() != null) paint.run();
        });
        if (hold != null) {
            c.setOnLongClickListener(view -> {
                hold.run();
                return true;
            });
        }
        c.setOnKeyListener(keys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(36), 1f);
        lp.setMarginEnd(px(10));
        parent.addView(c, lp);
        return c;
    }

    // =============================== option pages (hold OK on a control) ===============================

    /** Everything that is set once: locks and clocks, look and sound, and the extras, each with its own switch. */
    void extrasPage() {
        start(this::mainPage);
        wide(true);
        title("More settings");
        final LinearLayout body = scrollBody();
        final SharedPreferences p = a.prefs();
        final boolean lite = MainActivity.lite(p);

        LinearLayout general = card(body, "GENERAL");
        View first = setting(general, "World clocks", "Up to " + Weather.MAX_CLOCKS + " cities under the Control Center",
                Weather.clockZones(a).size() + " of " + Weather.MAX_CLOCKS, row -> clocksPage(this::extrasPage));
        setting(general, "Lite mode", "Only the clock and your apps, on a plain dark background", lite, row -> {
            if (lite) {
                dismissNow();
                a.setLite(false);
            } else {
                litePage();               // says what it will do, and asks first
            }
        });
        final boolean fast = HomeWatchService.homeFast(a);
        setting(general, "Home button", "How quickly Home brings this screen back",
                !HomeWatchService.homeKnown(a) ? "Not checked" : fast ? "Instant" : HomeCover.allowed(a) ? "Instant cover" : "5 seconds",
                row -> homePage());

        LinearLayout profiles = card(body, "PROFILES");
        setting(profiles, "Kids lock", "A PIN to leave a child's profile", Profiles.pin(a).isEmpty() ? "Off" : "On", row -> {
            dismissNow();
            if (Profiles.pin(a).isEmpty()) a.picker.choosePin(() -> a.notice("Kids lock is on"));
            else a.picker.askPin(() -> {
                Profiles.setPin(a, "");
                a.notice("Kids lock is off");
            });
        });
        switches(profiles, p, "profiles");

        LinearLayout look = card(body, "LOOK AND SOUND");
        setting(look, "Theme", "The colour of the light on whatever is selected", Extras.THEMES[Extras.theme(p)], row -> {
            // Cycles in place. The home screen takes the new colour when this sheet closes.
            p.edit().putInt("x_theme", (Extras.theme(p) + 1) % Extras.THEMES.length).apply();
            Ui.FOCUS = Extras.themeColor(p);
            themeChanged = true;
            row.value(Extras.THEMES[Extras.theme(p)]);
        });
        switches(look, p, "look");

        switches(card(body, "HOME SCREEN"), p, "home");
        switches(card(body, "WATCH NEXT"), p, "watch");
        switches(card(body, "YOUR PAGES"), p, "yours");
        focus(first);
    }

    /** The on/off extras of one group, as rows in its card. Each switches in place. */
    private void switches(LinearLayout card, final SharedPreferences p, String group) {
        for (final String[] x : Extras.ALL) {
            if (!group.equals(x[4])) continue;
            setting(card, x[1], x[2], Extras.on(p, x[0]), row -> {
                p.edit().putBoolean(x[0], !Extras.on(p, x[0])).apply();
                row.on(Extras.on(p, x[0]));
                if (x[0].equals("x_family")) Charts.rebuild(p);
                if (x[0].equals("x_dock")) a.adapter.reload();
            });
        }
    }

    /** The sheet's two widths: the Control Center's, and a broader one for pages of settings with descriptions. */
    private static final int WIDE_DP = 560;
    private android.animation.ValueAnimator widening;

    /** Glides the sheet to its broad or its usual width. */
    private void wide(boolean broad) {
        if (panel == null) return;
        final int to = px(broad ? WIDE_DP : WIDTH_DP) + px(OVERHANG_DP);
        if (to == width && widening == null) return;
        if (widening != null) widening.cancel();
        final View p = panel;
        widening = android.animation.ValueAnimator.ofInt(p.getLayoutParams().width, to).setDuration(Ui.SLIDE_IN_MS);
        widening.setInterpolator(new DecelerateInterpolator(2f));
        widening.addUpdateListener(an -> {
            if (panel != p) return;
            p.getLayoutParams().width = (Integer) an.getAnimatedValue();
            p.requestLayout();
            Frost.refresh(p);
        });
        widening.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                if (widening == an) widening = null;
                if (panel == p) p.post(() -> Frost.refresh(p));
            }
        });
        width = to;
        widening.start();
    }

    /** True once the theme was changed on this visit: the home screen is rebuilt in the new colour on closing. */
    private boolean themeChanged;

    /** A group in a settings list: a quiet heading, then one sheet of glass that holds the group's rows. */
    private LinearLayout card(LinearLayout body, String heading) {
        TextView h = text(heading, 11, 0xC7FFFFFF);
        h.setLetterSpacing(0.14f);
        h.setPadding(px(14), px(body.getChildCount() == 0 ? 4 : 20), 0, px(8));
        body.addView(h);
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(px(3), px(3), px(3), px(3));
        // One even, quiet surface for every group, whatever the picture behind: text on it always reads the same.
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(px(16));
        g.setColor(0x47000000);
        g.setStroke(Math.max(1, px(0.5f)), 0x2EFFFFFF);
        c.setBackground(g);
        body.addView(c, new LinearLayout.LayoutParams(-1, -2));
        return c;
    }

    /** What a settings row can be told after it is pressed: its switch position, or its value text. */
    private static final class Row extends LinearLayout {
        Toggle toggle;
        TextView value;

        Row(android.content.Context c) {
            super(c);
        }

        void on(boolean on) {
            if (toggle != null) toggle.set(on, true);
        }

        void value(String s) {
            if (value != null) value.setText(s);
        }
    }

    /** A switch drawn as a capsule with a knob: green and to the right when on. */
    private static final class Toggle extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float at;                 // 0 off, 1 on

        Toggle(android.content.Context c) {
            super(c);
        }

        void set(boolean on, boolean animate) {
            if (!animate) {
                at = on ? 1f : 0f;
                invalidate();
                return;
            }
            android.animation.ValueAnimator an = android.animation.ValueAnimator.ofFloat(at, on ? 1f : 0f).setDuration(180);
            an.addUpdateListener(v -> {
                at = (Float) v.getAnimatedValue();
                invalidate();
            });
            an.start();
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f, pad = h * 0.1f;
            int green = Ui.GREEN;
            boolean lit = false;               // on a selected row the glass is white: an off switch is drawn dark
            for (int st : getDrawableState()) if (st == android.R.attr.state_focused) lit = true;
            if (lit && at < 1f) {
                paint.setColor(0x40000000);
                c.drawRoundRect(new android.graphics.RectF(0, 0, w, h), r, r, paint);
                paint.setColor(0xFF8A8A92);
                c.drawCircle(r + (w - 2 * r) * at, r, r - pad, paint);
                if (at > 0f) { paint.setColor((int) (0xFF * at) << 24 | (green & 0xFFFFFF)); c.drawRoundRect(new android.graphics.RectF(0, 0, w, h), r, r, paint);
                    paint.setColor(0xFFFFFFFF); c.drawCircle(r + (w - 2 * r) * at, r, r - pad, paint); }
                return;
            }
            int rr = (int) (0xFF * (1 - at) + (green >> 16 & 0xff) * at), gg = (int) (0xFF * (1 - at) + (green >> 8 & 0xff) * at),
                    bb = (int) (0xFF * (1 - at) + (green & 0xff) * at), alpha = (int) (0x38 + (0xFF - 0x38) * at);
            paint.setColor(alpha << 24 | rr << 16 | gg << 8 | bb);
            c.drawRoundRect(new android.graphics.RectF(0, 0, w, h), r, r, paint);
            paint.setColor(0xFFFFFFFF);
            c.drawCircle(r + (w - 2 * r) * at, r, r - pad, paint);
        }
    }

    /**
     * One row in a settings card: its name, a line or two saying what it does, and at the right either a switch
     * (`state` true or false), a value with a chevron (`state` a String), or just a chevron (null). Rows are
     * separated by a hairline; the focused row lights up as glass.
     */
    private View setting(LinearLayout card, String name, String what, Object state, final java.util.function.Consumer<Row> pick) {
        if (card.getChildCount() > 0) {
            View line = new View(a);
            line.setBackgroundColor(0x1FFFFFFF);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, Math.max(1, px(0.5f)));
            ll.setMarginStart(px(13));
            ll.setMarginEnd(px(13));
            card.addView(line, ll);
        }
        final Row r = new Row(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setPadding(px(14), px(10), px(13), px(11));
        r.setMinimumHeight(px(50));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView n = text(name, 15, 0xFFFFFFFF);
        n.setShadowLayer(0f, 0f, 0f, 0);       // on an even dark card text needs no shadow, and shadows slow scrolling
        words.addView(n);
        if (what != null && !what.isEmpty()) {
            TextView w = text(what, 12, 0xC7FFFFFF);
            w.setShadowLayer(0f, 0f, 0f, 0);
            w.setLineSpacing(0f, 1.15f);
            w.setMaxLines(2);
            w.setEllipsize(TextUtils.TruncateAt.END);
            w.setPadding(0, px(2), 0, 0);
            words.addView(w);
        }
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, -2, 1f);
        wl.setMarginEnd(px(12));
        r.addView(words, wl);
        if (state instanceof Boolean) {
            r.toggle = new Toggle(a);
            r.toggle.setDuplicateParentStateEnabled(true);   // knows when its row is selected (white)
            r.toggle.set((Boolean) state, false);
            r.addView(r.toggle, new LinearLayout.LayoutParams(px(38), px(22)));
        } else {
            if (state != null) {
                r.value = text((String) state, 13, 0xD9FFFFFF);
                r.value.setShadowLayer(0f, 0f, 0f, 0);
                r.addView(r.value);
            }
            TextView go = text("\u203A", 17, 0x99FFFFFF);
            go.setPadding(px(7), 0, 0, px(2));
            r.addView(go);
        }
        r.setOnFocusChangeListener((v, f) -> r.setBackground(f ? Frost.glass(r, px(13), true, Ui.FOCUS) : null));
        r.setOnClickListener(v -> {
            pick.accept(r);
            if (r.isFocused() && r.getParent() != null) r.setBackground(Frost.glass(r, px(13), true, Ui.FOCUS));   // a new theme colour shows at once
        });
        r.setOnKeyListener(listKeys);
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    /** Asks before switching Lite mode on: it clears saved data and closes background apps. */
    private void litePage() {
        start(this::mainPage);
        title("Turn on Lite mode?");
        blurb("For the smoothest, lightest home screen: just the clock and your apps on a plain dark background.\n\n"
                + "Turning it on will:\n"
                + "\u2022  remove the wallpaper, glass effects, weather, and the Watch Next and Daily Brief pages\n"
                + "\u2022  delete the saved headlines, charts, logos and posters\n"
                + "\u2022  close apps idling in the background to free memory (they reopen normally; the app on the Resume button is kept)\n"
                + "\u2022  stop all background downloading\n\n"
                + "Your watchlist, likes, dock and settings are kept. Turning Lite mode off brings everything back, "
                + "and the deleted data downloads again over the next minute or so.");
        View yes = option(rows, "Turn on Lite mode", false, Ui.GREEN, () -> {
            dismissNow();
            a.setLite(true);
        });
        option(rows, "Cancel", false, Ui.GREEN, this::mainPage);
        focus(yes);
    }

    /**
     * The quick menu for one app (hold OK on it): open it, move it, send it to More apps, stop it, clear what it
     * has saved, or see the system's page for it. Stopping and clearing use the stick's own debugging service
     * when it is on; otherwise they fall back to what an ordinary app may do.
     */
    /** A TV channel's tile: open it, move it, or take it off the home screen. Nothing about apps applies. */
    private void channelMenu(final String id) {
        start(this::close);
        int at = a.adapter.positionOf(id);
        final String name = at >= 0 ? a.adapter.labelAt(at) : "Channel";
        title(name);
        View first = option(rows, "Watch", false, Ui.GREEN, () -> {
            dismissNow();
            HomeChannels.open(a, id);
        });
        option(rows, "Move on the home screen", false, Ui.GREEN, () -> {
            dismissNow();
            a.grid.postDelayed(a::startEdit, 380);
        });
        option(rows, "Remove from Home Screen", false, Ui.GREEN, () -> {
            dismissNow();
            HomeChannels.remove(a, id);
            a.adapter.reload();
            a.notice(name + " removed from the home screen");
        });
        focus(first);
    }

    void appMenu(final String pkg) {
        if (HomeChannels.is(pkg)) {
            channelMenu(pkg);
            return;
        }
        start(this::close);
        final android.content.pm.PackageManager pm = a.getPackageManager();
        String found = pkg;
        boolean system = true;
        try {
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            found = String.valueOf(pm.getApplicationLabel(ai));
            system = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Exception ignored) {
        }
        final String name = found;
        title(name);
        View first = option(rows, "Open", false, Ui.GREEN, () -> {
            dismissNow();
            a.adapter.launchPackage(pkg);
        });
        option(rows, "Move on the home screen", false, Ui.GREEN, () -> {
            dismissNow();
            a.grid.postDelayed(a::startEdit, 380);
        });
        option(rows, "Send to More apps", false, Ui.GREEN, () -> {
            dismissNow();
            a.adapter.sendToUtilities(pkg);
            a.notice(name + " moved to More apps");
        });
        if (!pkg.equals(a.getPackageName())) {
            // This stick refuses debugging connections from itself, so the launcher works without them: it closes
            // the app the way any app may, and for a full stop or a reset it opens the system's own page.
            final boolean own = !LocalAdb.refused();
            option(rows, own ? "Stop it completely"
                    : "Close it in the background", false, Ui.GREEN, () -> {
                dismissNow();
                a.runShell("am force-stop " + pkg, name + " stopped", () -> {
                    ((android.app.ActivityManager) a.getSystemService(android.content.Context.ACTIVITY_SERVICE)).killBackgroundProcesses(pkg);
                    a.notice(name + " closed in the background");
                });
            });
            if (own) option(rows, "Clear saved data\u2026", false, Ui.GREEN, () -> clearPage(pkg, name));
            if (!system) {
                option(rows, "Uninstall\u2026", false, Ui.GREEN, () -> {
                    dismissNow();
                    try {
                        a.startActivity(new android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg)));
                    } catch (Exception e) {
                        a.notice("Can't open the uninstall page");
                    }
                });
            }
        }
        option(rows, !LocalAdb.refused() ? "App info"
                : "Force stop or clear data\u2026", false, Ui.GREEN, () -> {
            dismissNow();
            a.openAppInfo(pkg);
        });
        focus(first);
    }

    /** Why the Home button is fast or slow, and the one command that makes it fast again after a restart. */
    void homePage() {
        start(this::extrasPage);
        title("The Home button");
        String address = LocalAdb.wifiAddress(a);
        if (address == null) address = "the stick's address";
        blurb("Everything on this home screen works by itself. One thing does not survive a restart of the stick: the "
                + "small helper that makes the Home button open this screen at once. Without it, Home shows Amazon's "
                + "screen for about 5 seconds first. Fire OS on this stick does not let an app start the helper itself.\n\n"
                + (!HomeWatchService.homeKnown(a) ? "Press Home once and this page will say whether the helper is running.\n\n"
                : HomeWatchService.homeFast(a) ? "Right now the helper is running: Home is instant.\n\n"
                : "Right now the helper is not running.\n\n")
                + "To start it after a restart (a power cut, an update), run one command from any phone or computer on the "
                + "same Wi-Fi with an ADB app (on Android phones: Bugjaeger or Remote ADB Shell):\n\n"
                + "    connect to  " + address + ":5555\n"
                + "    run         sh /data/local/tmp/fast-home.sh\n\n"
                + "Leaving the stick plugged into a wall adapter, not the TV's USB port, keeps restarts rare.");
        focus(option(rows, "Done", false, Ui.GREEN, this::extrasPage));
    }

    /** The VPN services this screen knows: open the one that is installed, or go and get one. */
    private void vpnPage() {
        start(this::mainPage);
        title("VPN");
        blurb((Vpn.on(a) ? "A VPN is connected right now." : "No VPN is connected right now.")
                + "\n\nOn a Fire TV a VPN runs inside its provider's own app: you sign in there once and switch it on there. "
                + "This opens the app. If it is not on the stick yet, it opens the app's page in Amazon's Appstore, where you install it.");
        View first = null;
        for (final String[] app : Vpn.APPS) {
            final android.content.Intent open = Vpn.launch(a, app);
            View o = option(rows, open != null ? "Open " + app[0] : "Get " + app[0] + " from the Appstore", false, Ui.GREEN, () -> {
                dismissNow();
                a.open(open != null ? open : Vpn.store(app));
            });
            if (first == null) first = o;
        }
        option(rows, "Done", false, Ui.GREEN, this::mainPage);
        focus(first);
    }

    /** Asks before clearing an app's saved data: it cannot be undone. */
    private void clearPage(final String pkg, final String name) {
        start(() -> appMenu(pkg));
        title("Clear " + name + "'s saved data?");
        blurb("This erases everything " + name + " has saved on this stick: you will be signed out of it, and its settings and "
                + "downloads are removed. The app itself stays installed. This cannot be undone.");
        View no = option(rows, "Cancel", false, Ui.GREEN, () -> appMenu(pkg));
        option(rows, "Clear saved data", false, Ui.GREEN, () -> {
            dismissNow();
            a.runShell("pm clear " + pkg, name + "'s saved data cleared", () -> {
                a.notice("Opening the system's page: choose Clear data there");
                a.openAppInfo(pkg);
            });
        });
        focus(no);
    }

    private void sleepPage() {
        final int[] mins = {0, 15, 30, 60, 90};
        int left = SleepTimer.minutesLeft(), sel = 0;
        for (int i = 1; i < mins.length; i++) if (left > 0 && Math.abs(mins[i] - left) <= 1) sel = i;
        if (left > 0 && sel == 0) sel = -1;
        options("Sleep timer", "Pauses whatever is playing and puts the stick to sleep.", Ui.SLEEP,
                new String[]{"Off", "15 minutes", "30 minutes", "1 hour", "1 hour 30 minutes", "Sleep now"}, sel, i -> {
                    if (i == 5) {
                        dismissNow();
                        SleepTimer.now(a);
                    } else {
                        SleepTimer.set(a, mins[i]);
                        sleepPage();
                    }
                });
    }

    private void nightPage() {
        int h = a.prefs().getInt("night_hour", 0), sel = 0;
        for (int i = 0; i < MainActivity.NIGHT_HOURS.length; i++) if (MainActivity.NIGHT_HOURS[i] == h) sel = i;
        options("Night dim", "A warmer, darker veil over this home screen. Scheduled times run until 6 AM. Other apps are not affected.",
                Ui.NIGHT, new String[]{"Off", "On now", "From 8 PM", "From 9 PM", "From 10 PM", "From 11 PM"}, sel, i -> {
                    a.prefs().edit().putInt("night_hour", MainActivity.NIGHT_HOURS[i]).apply();
                    a.updateNightVeil();
                    nightPage();
                });
    }

    private void quietPage() {
        boolean on = a.prefs().getBoolean("quiet_mode", true);
        int secs = a.prefs().getInt("quiet_seconds", 25), sel = 0;
        for (int i = 0; i < MainActivity.QUIET_SECONDS.length; i++) if (on && MainActivity.QUIET_SECONDS[i] == secs) sel = i + 1;
        options("Quiet", "After the pause you choose with no key press, the apps fade away and only the clock and wallpaper remain. Any key brings everything back.",
                Ui.QUIET, new String[]{"Off", "After 15 seconds", "After 25 seconds", "After 1 minute"}, sel, i -> {
                    SharedPreferences.Editor e = a.prefs().edit().putBoolean("quiet_mode", i != 0);
                    if (i != 0) e.putInt("quiet_seconds", MainActivity.QUIET_SECONDS[i - 1]);
                    e.apply();
                    a.armQuiet();
                    quietPage();
                });
    }

    private void options(String title, String blurb, int color, String[] labels, int selected, java.util.function.IntConsumer pick) {
        start(this::mainPage);
        title(title);
        blurb(blurb);
        View f = null;
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            View o = option(rows, labels[i], i == selected, color, () -> pick.accept(index));
            if (i == selected || f == null) f = o;
        }
        focus(f);
    }

    // =============================== wallpaper picker ===============================

    /**
     * Folders across the top, then the folder's photos. Moving over a photo shows it on the screen straight away,
     * and the sheet turns clear so the preview is not hidden behind tint. OK keeps the photo; leaving without
     * choosing puts the saved wallpaper back.
     */
    /** The wallpapers made small for the picker, kept while the sheet is open. */
    private static final android.graphics.Bitmap[] thumbs = new android.graphics.Bitmap[MainActivity.WALLPAPERS.length];
    private static int thumbGen;

    static synchronized void clearThumbs() {
        thumbGen++;
        java.util.Arrays.fill(thumbs, null);
    }

    private static synchronized android.graphics.Bitmap getThumb(int index) {
        return thumbs[index];
    }

    private static synchronized void putThumb(int gen, int index, android.graphics.Bitmap bmp) {
        if (gen == thumbGen) thumbs[index] = bmp;
    }

    void wallpaperPage(int asked) {
        final int folder = Math.max(0, Math.min(MainActivity.FOLDER_ITEMS.length - 1, asked));   // a saved value from an older layout
        start(() -> {
            Frost.setSheetClear(false);
            a.endWallpaperPreview();
            mainPage();
        });
        Frost.setSheetClear(true);
        a.prefs().edit().putInt("wallpaper_folder", folder).apply();
        title("Wallpaper");
        blurb("Move over a photo to preview it. OK keeps it.");
        final int mode = a.prefs().getInt("wallpaper_mode", MainActivity.WALLPAPER_ROTATE);

        LinearLayout chips = row(rows, 0);
        View current = null;
        for (int i = 0; i < MainActivity.FOLDERS.length; i++) {
            final int index = i;
            View c = chip(chips, MainActivity.FOLDERS[i], i == folder, () -> wallpaperPage(index));
            if (i == folder) current = c;
        }

        boolean rotating = mode == MainActivity.WALLPAPER_ROTATE;
        option(rows, "Rotate " + (folder == 0 ? "all photos" : "this folder") + " every 15 minutes", rotating, Ui.WALLPAPER, () -> {
            a.prefs().edit().putInt("wallpaper_mode", MainActivity.WALLPAPER_ROTATE).apply();
            a.endWallpaperPreview();
            wallpaperPage(folder);
        });
        option(rows, "Plain dark", mode == MainActivity.WALLPAPER_DARK, Ui.WALLPAPER, () -> {
            a.prefs().edit().putInt("wallpaper_mode", MainActivity.WALLPAPER_DARK).apply();
            a.endWallpaperPreview();
            wallpaperPage(folder);
        });

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(px(8), px(8), 0, px(8));
        scroll.addView(grid);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, 0, 1f);
        sl.topMargin = px(8);
        rows.addView(scroll, sl);

        int[] items = MainActivity.FOLDER_ITEMS[folder];
        LinearLayout r = null;
        View picked = null;
        final java.util.List<int[]> pending = new java.util.ArrayList<>();
        final java.util.List<ImageView> pendingViews = new java.util.ArrayList<>();
        final int myGen;
        synchronized (Sheet.class) {
            myGen = thumbGen;
        }
        for (int k = 0; k < items.length; k++) {
            if (k % 3 == 0) {
                if (r != null) pad(r, 3);
                r = row(grid, k == 0 ? 0 : 9);
            }
            final int index = items[k];
            android.graphics.Bitmap cached = getThumb(index);
            Drawable thumb = cached != null
                    ? new android.graphics.drawable.BitmapDrawable(a.getResources(), cached)
                    : new android.graphics.drawable.ColorDrawable(0xFF1C1C22);
            View t = card(r, thumb, true, 0, mode == index, 56, "OK keeps this photo.", () -> a.previewWallpaper(index), () -> {
                a.prefs().edit().putInt("wallpaper_mode", index).apply();
                a.endWallpaperPreview();
                wallpaperPage(folder);
            });
            if (cached == null && t instanceof ViewGroup && ((ViewGroup) t).getChildCount() > 0
                    && ((ViewGroup) t).getChildAt(0) instanceof ImageView) {
                pending.add(new int[]{index});
                pendingViews.add((ImageView) ((ViewGroup) t).getChildAt(0));
            }
            if (mode == index) picked = t;
        }
        if (r != null) pad(r, 3);
        helpLine(1);
        focus(picked != null ? picked : current);

        if (!pending.isEmpty()) {
            final android.content.res.Resources res = a.getResources();
            Ui.work(() -> {
                android.graphics.BitmapFactory.Options small = new android.graphics.BitmapFactory.Options();
                small.inSampleSize = 8;
                small.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
                for (int i = 0; i < pending.size(); i++) {
                    synchronized (Sheet.class) {
                        if (myGen != thumbGen) return;
                    }
                    final int idx = pending.get(i)[0];
                    android.graphics.Bitmap bmp = getThumb(idx);
                    if (bmp == null) {
                        bmp = android.graphics.BitmapFactory.decodeResource(res, MainActivity.WALLPAPERS[idx], small);
                        if (bmp != null) putThumb(myGen, idx, bmp);
                    }
                    final android.graphics.Bitmap ready = bmp;
                    final ImageView target = pendingViews.get(i);
                    if (ready != null) {
                        a.handler.post(() -> {
                            if (panel != null && target.isAttachedToWindow()) {
                                target.setImageDrawable(new android.graphics.drawable.BitmapDrawable(res, ready));
                            }
                        });
                    }
                }
            });
        }
    }

    // =============================== utilities ===============================

    private void utilitiesPage() {
        start(this::mainPage);
        title("More apps");
        blurb("OK opens an app. Hold OK moves it to the home screen.");
        LinearLayout body = scrollBody();          // as many apps as you like: the list scrolls
        LinearLayout r = null;
        View first = null;
        int n = 0;
        for (AppAdapter.Entry e : a.adapter.utilities()) {
            if (n % 3 == 0) {
                if (r != null) pad(r, 3);
                r = row(body, 12);
            }
            n++;
            View t = appCard(r, e, "OK opens " + e.label + ". Hold OK: move it to the home screen.", () -> {
                dismissNow();
                a.adapter.launch(e);
            });
            t.setOnLongClickListener(v -> {
                a.adapter.sendToHome(e.pkg);
                utilitiesPage();                     // the list is one shorter; focus keeps its place
                say(e.label + " is now on the home screen, at the end of the apps.");
                return true;
            });
            if (first == null) first = t;
        }
        if (r != null) pad(r, 3);
        if (n == 0) {
            TextView none = text("Nothing here. In edit mode (hold OK on an app), Fast-forward sends an app here.", 12, 0xB3FFFFFF);
            none.setPadding(px(2), px(10), 0, 0);
            body.addView(none);
        }
        helpLine(1);
        focus(first);
    }

    /**
     * An app as it looks on the home screen: its full banner (or its icon on its own colour) as a rounded
     * tile, with the name underneath. Focus lights the tile's rim and lifts it.
     */
    private View appCard(LinearLayout parent, final AppAdapter.Entry e, String helpText, Runnable press) {
        final LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setPadding(px(4), px(4), px(4), px(6));
        final ImageView art = new ImageView(a);
        boolean banner = e.square != null && e.wide;
        art.setImageDrawable(e.square != null ? e.square : e.icon);
        art.setScaleType(banner ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        if (!banner) {
            int inset = px(e.square != null ? 6 : 12);
            art.setPadding(inset, inset, inset, inset);
        }
        final android.graphics.drawable.GradientDrawable plate = new android.graphics.drawable.GradientDrawable();
        plate.setColor(banner ? 0xFF1C1C1E : e.backing);
        plate.setCornerRadius(Ui.TILE * d);
        art.setBackground(plate);
        Kit.clip(art, Ui.TILE * d);
        tile.addView(art, new LinearLayout.LayoutParams(-1, px(64)));
        TextView name = text(e.label, 11, 0xF2FFFFFF);
        name.setPadding(0, px(8), 0, 0);              // room between the tile and its name
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER);
        tile.addView(name, new LinearLayout.LayoutParams(-1, -2));
        tile.setOnFocusChangeListener((v, f) -> {
            plate.setStroke(f ? px(2) : 0, 0xF2FFFFFF);          // a plain white rim when selected, nothing tinted
            art.setForeground(null);
            tile.animate().scaleX(f ? 1.07f : 1f).scaleY(f ? 1.07f : 1f).setDuration(Ui.FOCUS_MS).start();
            name.setTextColor(f ? 0xFFFFFFFF : 0xCCFFFFFF);
            if (f) say(helpText);
        });
        tile.setOnClickListener(v -> press.run());
        tile.setOnKeyListener(keys);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginEnd(px(10));
        parent.addView(tile, lp);
        return tile;
    }

    // =============================== settings: one page, in sections ===============================

    /**
     * Everything adjustable about the Today page, grouped under headings: the weather place, which countries'
     * news to show, which topics, and which outlet to use for each. `from` is where Back returns.
     */
    void settingsPage(Runnable from) {
        settingsPage(from, null);
    }

    /**
     * Customize: four groups, each row saying how it is set now and opening its own short page. `on` names the group
     * to stand on first (the one the viewer came from: News from the Daily Brief, Watch Next from Watch Next).
     */
    void settingsPage(final Runnable from, String on) {
        start(from);
        title("Customize");
        LinearLayout body = scrollBody();
        SharedPreferences p = a.prefs();
        int countries = 0, topics = 0, wnCountries = 0, services = 0;
        for (int c = 0; c < Today.COUNTRIES.length; c++) if (Today.countryOn(p, c)) countries++;
        for (int t = 0; t < Today.TOPICS.length; t++) if (p.getBoolean("topic_" + Today.TOPIC_IDS[t], true)) topics++;
        java.util.Set<String> counted = new java.util.HashSet<>();      // a service offered in two countries counts once
        for (int c = 0; c < Charts.COUNTRIES.length; c++) {
            if (!Charts.countryOn(p, c)) continue;
            wnCountries++;
            for (String[] sv : Charts.SERVICES[c])
                if (!Charts.CINEMA.equals(sv[1]) && Charts.serviceOn(p, sv) && counted.add(Charts.serviceKey(sv))) services++;
        }
        String sep = "   \u00B7   ";
        View[] rowsOf = {
                option(body, "Weather" + sep + a.weather.place() + (Weather.isAutomatic(a) ? " (automatic)" : ""), false, Ui.CYAN,
                        () -> locationPage(() -> settingsPage(from, "Weather"), null)),
                option(body, "Markets" + sep + (p.getBoolean("topic_markets", true) ? Markets.symbols(p).size() + " on the Daily Brief" : "Off"), false, Ui.CYAN,
                        () -> marketsGroup(from)),
                option(body, "News" + sep + countries + (countries == 1 ? " country" : " countries") + sep + topics + " topics", false, Ui.CYAN,
                        () -> newsGroup(from)),
                option(body, "Watch Next" + sep + wnCountries + (wnCountries == 1 ? " country" : " countries") + sep + services + " services"
                        + (Library.hidesWatched(p) ? sep + "watched hidden" : ""), false, Ui.CYAN, () -> watchGroup(from))};
        String[] names = {"Weather", "Markets", "News", "Watch Next"};
        View first = rowsOf[0];
        for (int i = 0; i < names.length; i++) if (names[i].equals(on)) first = rowsOf[i];
        focus(first);
    }

    /** Customize > Markets: whether the row shows, and what is in it. */
    private void marketsGroup(final Runnable from) {
        start(() -> settingsPage(from, "Markets"));
        title("Markets");
        LinearLayout body = scrollBody();
        final SharedPreferences p = a.prefs();
        final View[] show = new View[1];
        show[0] = option(body, "Show Markets on the Daily Brief", p.getBoolean("topic_markets", true), Ui.GREEN, () -> {
            boolean now = !p.getBoolean("topic_markets", true);
            p.edit().putBoolean("topic_markets", now).apply();
            ((TextView) show[0].getTag()).setText(now ? "\u2713" : "");
        });
        option(body, "Add to Markets\u2026   \u00B7   stocks, indices, crypto, currencies, gold", false, Ui.GREEN, () -> marketsPage(() -> marketsGroup(from)));
        focus(show[0]);
    }

    /** Customize > News: the Daily Brief's countries, keywords, topics, the papers and the outlets. */
    private void newsGroup(final Runnable from) {
        start(() -> settingsPage(from, "News"));
        title("News");
        LinearLayout body = scrollBody();
        SharedPreferences p = a.prefs();
        View first = null;
        label(body, "COUNTRIES");
        for (int c = 0; c < Today.COUNTRIES.length; c++) {
            final int ci = c;
            final String key = "country_" + Today.COUNTRY_IDS[c];
            View o = option(body, Today.COUNTRIES[c], Today.countryOn(p, c), Ui.GREEN, () -> {
                p.edit().putBoolean(key, !Today.countryOn(p, ci)).apply();
                newsGroup(from);
            });
            if (first == null) first = o;
        }

        // The viewer's own subjects: each becomes a button on the Daily Brief listing every headline about it.
        label(body, "MY KEYWORDS");
        final List<String> words = Today.keywords(p);
        for (final String w : words) {
            option(body, w, true, Ui.GREEN, () -> {            // OK removes it
                List<String> left = new java.util.ArrayList<>(words);
                left.remove(w);
                p.edit().putString("news_keywords", TextUtils.join(",", left)).apply();
                newsGroup(from);
            });
        }
        option(body, "Add a keyword\u2026", false, Ui.GREEN, () -> askText("Add a keyword",
                "A name or subject (AI, Tesla, cricket)", () -> newsGroup(from), q -> {
                    List<String> more = new java.util.ArrayList<>(words);
                    if (!more.contains(q)) more.add(q.replace(",", " "));
                    p.edit().putString("news_keywords", TextUtils.join(",", more)).apply();
                    newsGroup(from);
                }));

        label(body, "TOPICS");
        for (int t = 0; t < Today.TOPICS.length; t++) {
            final String key = "topic_" + Today.TOPIC_IDS[t];
            option(body, Today.TOPICS[t], p.getBoolean(key, true), Ui.GREEN, () -> {
                p.edit().putBoolean(key, !p.getBoolean(key, true)).apply();
                newsGroup(from);
            });
        }
        final View[] papers = new View[1];
        papers[0] = option(body, "The papers (NYT, WSJ, FT)", p.getBoolean("topic_papers", true), Ui.GREEN, () -> {
            boolean now = !p.getBoolean("topic_papers", true);
            p.edit().putBoolean("topic_papers", now).apply();
            ((TextView) papers[0].getTag()).setText(now ? "\u2713" : "");
        });

        // One row per country and topic that has a choice of outlets, showing the current outlet's logo.
        for (int c = 0; c < Today.COUNTRIES.length; c++) {
            if (!Today.countryOn(p, c)) continue;
            boolean headed = false;
            for (int t = 0; t < Today.TOPICS.length; t++) {
                final String[][] choices = Today.SOURCES[c][t];
                if (choices.length < 2 || !p.getBoolean("topic_" + Today.TOPIC_IDS[t], true)) continue;
                if (!headed) {
                    label(body, "SOURCES \u00B7 " + Today.COUNTRIES[c].toUpperCase(java.util.Locale.US));
                    headed = true;
                }
                final int ci = c, ti = t;
                String[] src = Today.source(p, c, t);
                iconOption(body, Today.logoView(a, d, src[2], src[0], 22), Today.TOPICS[t] + ":  " + src[0], false, Ui.GREEN,
                        () -> sourcePage(from, ci, ti));
            }
        }
        focus(first);
    }

    /** Customize > Watch Next: hide watched, its countries, the viewer's services, the smart picks and genres. */
    private void watchGroup(final Runnable from) {
        start(() -> settingsPage(from, "Watch Next"));
        title("Watch Next");
        LinearLayout body = scrollBody();
        final SharedPreferences p = a.prefs();
        final View[] hide = new View[1];
        hide[0] = option(body, "Hide what I've watched", Library.hidesWatched(p), Ui.GREEN, () -> {
            boolean now = !Library.hidesWatched(p);
            p.edit().putBoolean("hide_watched", now).apply();
            ((TextView) hide[0].getTag()).setText(now ? "\u2713" : "");
        });
        label(body, "COUNTRIES");
        for (int c = 0; c < Charts.COUNTRIES.length; c++) {
            final int ci = c;
            final String key = "chart_country_" + Charts.COUNTRY_IDS[c];
            option(body, Charts.COUNTRIES[c], Charts.countryOn(p, c), Ui.GREEN, () -> {
                p.edit().putBoolean(key, !Charts.countryOn(p, ci)).apply();
                watchGroup(from);
            });
        }
        // Every service offered in the countries switched on, each listed once.
        List<String> seen = new java.util.ArrayList<>();
        boolean svcHeaded = false;
        for (int c = 0; c < Charts.COUNTRIES.length; c++) {
            if (!Charts.countryOn(p, c)) continue;
            for (final String[] s : Charts.SERVICES[c]) {
                final String key = Charts.serviceKey(s);
                if (Charts.CINEMA.equals(s[1]) || seen.contains(key)) continue;    // cinemas are a list of their own now
                seen.add(key);
                if (!svcHeaded) {
                    label(body, "MY SERVICES");
                    svcHeaded = true;
                }
                View logo = Today.logoView(a, d, s[2], s[2].isEmpty() ? "\u25B6" : s[0], 22);
                final View row = iconOption(body, logo, s[0], Charts.serviceOn(p, s), Ui.GREEN, null);
                row.setOnClickListener(v -> {            // ticks in place: nothing else on the page depends on it
                    p.edit().putBoolean(key, !Charts.serviceOn(p, s)).apply();
                    ((TextView) row.getTag()).setText(Charts.serviceOn(p, s) ? "\u2713" : "");
                });
            }
        }

        // Which lists the Watch Next page shows: the smart picks, then the plain genres. Ticked in place.
        for (String[] group : new String[][]{{"smart", "SMART PICKS"}, {"genre", "GENRES"}}) {
            label(body, group[1]);
            for (final String[] cat : Charts.CATS) {
                if (!group[0].equals(cat[2])) continue;
                final String key = "cat_" + cat[0];
                final View[] row = new View[1];
                String when = cat[6].isEmpty() ? "" : Charts.inSeason(cat) ? "   \u00B7   in season now" : "   \u00B7   seasonal, hidden for now";
                row[0] = option(body, cat[1] + (cat[3].isEmpty() ? "" : "   \u00B7   " + cat[3]) + when, Charts.catOn(p, cat), Ui.GREEN, () -> {
                    p.edit().putBoolean(key, !Charts.catOn(p, cat)).apply();
                    ((TextView) row[0].getTag()).setText(Charts.catOn(p, cat) ? "\u2713" : "");
                });
            }
        }

        focus(hide[0]);
    }

    /** The outlets available for one topic in one country, each with its logo. */
    private void sourcePage(Runnable from, int country, int topic) {
        start(() -> newsGroup(from));
        title(Today.TOPICS[topic]);
        blurb(Today.COUNTRIES[country] + ". Choose where these headlines come from.");
        SharedPreferences p = a.prefs();
        final String key = "src_" + Today.COUNTRY_IDS[country] + "_" + Today.TOPIC_IDS[topic];
        String[][] choices = Today.SOURCES[country][topic];
        int at = Math.min(p.getInt(key, 0), choices.length - 1);
        View f = null;
        for (int i = 0; i < choices.length; i++) {
            final int index = i;
            View o = iconOption(rows, Today.logoView(a, d, choices[i][2], choices[i][0], 24), choices[i][0], i == at, Ui.GREEN, () -> {
                p.edit().putInt(key, index).apply();
                sourcePage(from, country, topic);
            });
            if (i == at) f = o;
        }
        focus(f);
    }

    /** Automatic, or search for a city by name. `results` is null until a search has run. */
    /** A page with one text box. `done` gets what was typed when Next or Search is pressed on the keyboard. */
    void askText(String heading, String hint, Runnable from, final java.util.function.Consumer<String> done) {
        start(from);
        title(heading);
        final EditText box = new EditText(a);
        box.setHint(hint);
        box.setHintTextColor(0x99FFFFFF);
        box.setTextColor(0xFFFFFFFF);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.setSingleLine(true);
        box.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        box.setPadding(px(18), 0, px(16), 0);
        box.setBackground(Frost.glass(box, -1, false, Ui.CYAN));
        // Selected, the box turns white: its words turn dark so they stay readable.
        box.setOnFocusChangeListener((v, f) -> {
            box.setBackground(Frost.glass(box, -1, f, Ui.CYAN));
            box.setTextColor(f ? 0xFF16161C : 0xFFFFFFFF);
            box.setHintTextColor(f ? 0x8C16161C : 0x99FFFFFF);
        });
        box.setOnEditorActionListener((v, action, e) -> {
            String q = box.getText().toString().trim();
            if (!q.isEmpty()) done.accept(q);
            return true;
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, px(42));
        sl.topMargin = px(10);
        rows.addView(box, sl);
        blurb("Type, or hold the microphone button on the remote and say it. Press Next on the keyboard when done.");
        focus(box);
        // The keyboard comes up by itself, so the remote's microphone button can dictate straight away
        // (Fire TV's keyboard takes speech while a text box is being edited).
        box.postDelayed(() -> {
            if (panel == null || !box.isAttachedToWindow()) return;
            box.requestFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(box, 0);
        }, 450);
    }

    private void locationPage(Runnable from, List<Weather.Place> results) {
        start(from);
        title("Weather place");
        blurb("Automatic uses the approximate city of your internet connection. Or search for a city.");
        View first = option(rows, "Automatic", Weather.isAutomatic(a), Ui.CYAN, () -> {
            Weather.useAutomatic(a);
            a.weather.refresh(true);
            from.run();
        });
        EditText search = new EditText(a);
        search.setHint("Search for a city, then press Next");
        search.setHintTextColor(0x99FFFFFF);
        search.setTextColor(0xFFFFFFFF);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setSingleLine(true);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(px(18), 0, px(16), 0);
        search.setBackground(Frost.glass(search, -1, false, Ui.CYAN));
        // Selected, the box turns white: its words turn dark so they stay readable.
        search.setOnFocusChangeListener((v, f) -> {
            search.setBackground(Frost.glass(search, -1, f, Ui.CYAN));
            search.setTextColor(f ? 0xFF16161C : 0xFFFFFFFF);
            search.setHintTextColor(f ? 0x8C16161C : 0x99FFFFFF);
        });
        search.setOnEditorActionListener((v, action, e) -> {
            final String q = search.getText().toString().trim();
            if (q.isEmpty()) return true;
            final int asked = pageGen;
            Ui.work(() -> {
                List<Weather.Place> found;
                try {
                    found = Weather.search(q);
                } catch (Exception ex) {
                    found = new java.util.ArrayList<>();
                }
                final List<Weather.Place> f = found;
                a.runOnUiThread(() -> {
                    if (panel != null && pageGen == asked) locationPage(from, f);     // not over a page opened since
                });
            });
            return true;
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, px(42));
        sl.topMargin = px(7);
        rows.addView(search, sl);
        if (results != null) {
            label(rows, results.isEmpty() ? "NO PLACES FOUND" : "RESULTS");
            for (Weather.Place pl : results) {
                View o = option(rows, pl.full, false, Ui.CYAN, () -> {
                    Weather.usePlace(a, pl);
                    a.weather.refresh(true);
                    from.run();
                });
                if (first == null) first = o;
            }
        }
        focus(first);
    }

    /**
     * "Add to Markets": a search for any stock, fund or currency, then ready lists to switch on (indices, crypto,
     * currencies, commodities). Each row's tick changes in place. Opened from the Daily Brief and from Customize.
     */
    void marketsPage() {
        marketsPage(this::close);
    }

    void marketsPage(final Runnable from) {
        start(from);
        title("Add to Markets");
        blurb("Switch on what to follow in the Daily Brief's markets row. Menu on a card there takes it off.");
        final SharedPreferences p = a.prefs();
        LinearLayout body = scrollBody();
        View first = option(body, "Search for a stock, fund or currency\u2026", false, Ui.GREEN, () -> askText("Search markets",
                "A company, fund, currency or symbol (Apple, NVDA, gold, euro)", () -> marketsPage(from), q -> {
                    blurb("Searching\u2026");
                    final int asked = pageGen;
                    Ui.work(() -> {
                        final List<String[]> found = Markets.search(q);
                        a.runOnUiThread(() -> {
                            if (panel != null && pageGen == asked) stockResults(q, found, from);
                        });
                    });
                }));
        // The viewer's own picks (found by search) first: OK takes one off.
        boolean ownHeading = false;
        for (final String sym : Markets.symbols(p)) {
            if (Markets.readyName(sym) != null) continue;
            if (!ownHeading) {
                label(body, "YOUR STOCKS");
                ownHeading = true;
            }
            Markets.Quote q = Markets.get(sym);
            final View[] r = new View[1];
            r[0] = option(body, (q == null ? sym : Markets.label(q)) + "   \u00B7   " + sym, true, Ui.GREEN, () -> {
                boolean on = !Markets.has(p, sym);
                if (on) Markets.add(p, sym);
                else Markets.remove(p, sym);
                ((TextView) r[0].getTag()).setText(on ? "\u2713" : "");
            });
        }
        String group = "";
        for (final String[] ready : Markets.READY) {
            if (!ready[0].equals(group)) {
                group = ready[0];
                label(body, group);
            }
            final View[] r = new View[1];
            r[0] = option(body, ready[2], Markets.has(p, ready[1]), Ui.GREEN, () -> {
                boolean on = !Markets.has(p, ready[1]);
                if (on) Markets.add(p, ready[1]);
                else Markets.remove(p, ready[1]);
                ((TextView) r[0].getTag()).setText(on ? "\u2713" : "");
            });
        }
        focus(first);
    }

    private void stockResults(String q, List<String[]> found, final Runnable from) {
        start(() -> marketsPage(from));
        title("Search markets");
        blurb(found.isEmpty() ? "Nothing found for \u201C" + q + "\u201D. Try the company's name or its symbol."
                : "OK adds it to the markets row in the Daily Brief.");
        View first = null;
        LinearLayout body = scrollBody();
        for (final String[] x : found) {
            boolean have = Markets.has(a.prefs(), x[0]);
            View o = option(body, x[1] + "   \u00B7   " + x[0] + (x[2].isEmpty() ? "" : "   \u00B7   " + x[2]), have, Ui.GREEN, () -> {
                Markets.add(a.prefs(), x[0]);
                say(x[1] + " added to Markets");
                marketsPage(from);
            });
            if (first == null) first = o;
        }
        if (first == null) first = option(body, "Search again", false, Ui.GREEN, () -> marketsPage(from));
        focus(first);
    }

    private void clocksPage(Runnable from) {
        start(from);
        title("World clocks");
        final TextView note = blurb("");
        LinearLayout body = scrollBody();
        final List<View> items = new java.util.ArrayList<>();
        // Ticks, dimming and the note are updated where they stand: the list never rebuilds or moves.
        final Runnable paint = () -> {
            List<String> on = Weather.clockZones(a);
            boolean full = on.size() >= Weather.MAX_CLOCKS;
            note.setText(full ? on.size() + " of " + Weather.MAX_CLOCKS + " on, which is all the foot of the Control Center "
                    + "has room for. Switch one off to choose another."
                    : on.size() + " of " + Weather.MAX_CLOCKS + " on. They show at the foot of the Control Center.");
            for (int i = 0; i < items.size(); i++) {
                boolean isOn = on.contains(Weather.CLOCKS[i][1]);
                ((TextView) items.get(i).getTag()).setText(isOn ? "\u2713" : "");
                items.get(i).setAlpha(full && !isOn ? 0.38f : 1f);
            }
        };
        for (String[] c : Weather.CLOCKS) {
            items.add(option(body, c[0], false, Ui.CYAN, () -> {
                Weather.toggleClock(a, c[1]);          // does nothing when the limit is reached
                paint.run();
            }));
        }
        paint.run();
        focus(items.get(0));
    }

    // =============================== building blocks ===============================

    /** Where focus and scroll were on each page, so a page that is rebuilt or returned to keeps its place. */
    private final java.util.HashMap<String, int[]> places = new java.util.HashMap<>();
    /** True while stepping back to a parent page: the page being left is then forgotten, not remembered. */
    private boolean leaving;

    /** Counts the pages shown, so an answer that arrives late (a search) is not drawn over a page opened since. */
    private int pageGen;

    private void start(Runnable backTo) {
        pageGen++;
        if (rows.getChildCount() > 0) {
            String key = pageKey();
            java.util.ArrayList<View> fs = new java.util.ArrayList<>();
            collect(rows, fs);
            int at = fs.indexOf(rows.findFocus());
            ScrollView sc = scroller(rows);
            if (leaving || at < 0) places.remove(key);
            else places.put(key, new int[]{at, sc == null ? 0 : sc.getScrollY()});
        }
        rows.removeAllViews();
        back = backTo;
        help = null;
    }

    /** Steps back to the parent page. */
    private void up() {
        leaving = true;
        try {
            back.run();
        } finally {
            leaving = false;
        }
    }

    private String pageKey() {
        View v = rows.getChildAt(0);
        return v instanceof TextView ? ((TextView) v).getText().toString() : "main";
    }

    private void collect(ViewGroup g, List<View> out) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View v = g.getChildAt(i);
            if (v instanceof ScrollView || !(v.isFocusable() && v.isClickable())) {
                if (v instanceof ViewGroup) collect((ViewGroup) v, out);
            } else {
                out.add(v);
            }
        }
    }

    private ScrollView scroller(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i) instanceof ScrollView) return (ScrollView) g.getChildAt(i);
        return null;
    }

    /** Focuses `v`, unless this page was showing a moment ago: then the item that had focus gets it back. */
    private void focus(View v) {
        final int[] place = places.remove(pageKey());
        if (place != null) {
            java.util.ArrayList<View> fs = new java.util.ArrayList<>();
            collect(rows, fs);
            if (place[0] < fs.size()) {
                final View keep = fs.get(place[0]);
                final ScrollView sc = scroller(rows);
                keep.requestFocus();
                if (sc != null) {
                    sc.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            sc.getViewTreeObserver().removeOnPreDrawListener(this);
                            sc.scrollTo(0, place[1]);
                            return true;
                        }
                    });
                }
                return;
            }
        }
        if (v != null) v.post(v::requestFocus);
    }

    private int px(float dpv) {
        return (int) (dpv * d);
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setShadowLayer(6f, 0f, 1f, 0x66000000);
        return t;
    }

    private void title(String s) {
        TextView t = text(s, 21, 0xFFFFFFFF);
        t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        rows.addView(t);
    }

    private TextView blurb(String s) {
        TextView t = text(s, 11, 0xCCFFFFFF);
        t.setLineSpacing(0f, 1.3f);
        t.setPadding(0, px(4), 0, px(8));
        rows.addView(t);
        return t;
    }

    private void label(LinearLayout parent, String s) {
        TextView t = text(s, 11, 0x99FFFFFF);
        t.setLetterSpacing(0.2f);
        t.setPadding(px(2), px(12), 0, px(6));
        parent.addView(t);
    }

    private LinearLayout row(LinearLayout parent, int topDp) {
        LinearLayout r = new LinearLayout(a);
        r.setClipChildren(false);
        r.setClipToPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(topDp);
        parent.addView(r, lp);
        return r;
    }

    /** Takes up the free height, so what follows sits at the bottom of the sheet. */
    private void spacer() {
        rows.addView(new View(a), new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    /** A scrolling area filling the rest of the sheet; returns the column to add to. */
    private LinearLayout scrollBody() {
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        // Keeps scrolled rows inside the list's own area (a little padding switches the clipping on; the sheet
        // itself does not clip, so that focused buttons can grow past their rows), and fades them out at the
        // top and bottom edges instead of running under the heading and the help line.
        scroll.setPadding(0, 1, 0, 1);
        scroll.setClipToPadding(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(22));
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(px(6), px(2), px(6), px(8));
        scroll.addView(body);
        // Glass shows the picture behind it, so every piece must repaint as the list moves under it.
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> Frost.refreshGlass(body));
        rows.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        return body;
    }

    private void helpLine(int lines) {
        help = text("", 11, 0xD9FFFFFF);
        help.setLineSpacing(0f, 1.25f);
        help.setLines(lines);
        help.setEllipsize(TextUtils.TruncateAt.END);
        help.setPadding(px(2), px(8), 0, 0);
        rows.addView(help);
    }

    private void say(String s) {
        if (help != null) help.setText(s);
    }

    /** Left from the first focusable thing in a row, or Back, steps back; Right from the last stays put. */
    private final View.OnKeyListener keys = (v, key, e) -> {
        ViewGroup r = (ViewGroup) v.getParent();
        int at = r.indexOfChild(v);
        boolean leftmost = true;
        for (int i = 0; i < at; i++) if (r.getChildAt(i).isFocusable()) leftmost = false;
        if (key == KeyEvent.KEYCODE_BACK || (key == KeyEvent.KEYCODE_DPAD_LEFT && leftmost)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) up();
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            for (int i = at + 1; i < r.getChildCount(); i++) if (r.getChildAt(i).isFocusable()) return false;
            return true;
        }
        return false;
    };

    /** In a vertical list, Left and Back both step back; Right does nothing. */
    private final View.OnKeyListener listKeys = (v, key, e) -> {
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) up();
            return true;
        }
        return key == KeyEvent.KEYCODE_DPAD_RIGHT;
    };

    /** One choice: a glass capsule with its label, and a tick when it is the current setting. */
    private View option(LinearLayout parent, String labelText, boolean selected, int color, Runnable pick) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setPadding(px(18), 0, px(16), 0);
        TextView t = text(labelText, 14, 0xFFFFFFFF);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView tick = text(selected ? "✓" : "", 15, color);
        r.addView(tick);
        r.setTag(tick);                           // so a list can change the tick without rebuilding the page
        final Runnable paint = () -> r.setBackground(Frost.glass(r, -1, r.isFocused(), color));
        r.setOnFocusChangeListener((v, f) -> {
            paint.run();
            tick.setTextColor(f ? 0xFFFFFFFF : color);
            r.animate().scaleX(f ? 1.03f : 1f).scaleY(f ? 1.03f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        r.setOnClickListener(v -> pick.run());
        r.setOnKeyListener(listKeys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, px(40));
        lp.topMargin = px(6);
        parent.addView(r, lp);
        return r;
    }

    /** An option row with a small picture in front of its label (an outlet's logo). */
    private View iconOption(LinearLayout parent, View icon, String labelText, boolean selected, int color, Runnable pick) {
        LinearLayout r = (LinearLayout) option(parent, labelText, selected, color, pick);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) icon.getLayoutParams();
        lp.setMarginEnd(px(10));
        r.addView(icon, 0, lp);
        r.setPadding(px(12), 0, px(16), 0);
        return r;
    }

    /** A folder chip in the wallpaper picker. */
    private View chip(LinearLayout parent, String name, boolean current, Runnable pick) {
        TextView c = text(name, 12, 0xFFFFFFFF);
        c.setFocusable(true);
        c.setClickable(true);
        c.setGravity(Gravity.CENTER);
        c.setPadding(px(12), 0, px(12), 0);
        final Runnable paint = () -> c.setBackground(Frost.glass(c, -1, c.isFocused() || current, c.isFocused() ? Ui.FOCUS : Ui.WALLPAPER));
        c.setOnFocusChangeListener((v, f) -> {
            paint.run();
            c.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f).setDuration(Ui.FOCUS_MS).start();
        });
        c.setOnClickListener(v -> pick.run());
        c.setOnKeyListener(keys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(30));
        lp.setMarginEnd(px(6));
        parent.addView(c, lp);
        return c;
    }

    /** A small round glass button in the header, for shortcuts that only lead out to system screens. */
    private View round(LinearLayout header, int iconRes, String helpText, Runnable press) {
        ImageView b = new ImageView(a);
        b.setFocusable(true);
        b.setClickable(true);
        Drawable icon = a.getDrawable(iconRes).mutate();
        icon.setTint(0xFFFFFFFF);
        b.setImageDrawable(icon);
        int p = px(9);
        b.setPadding(p, p, p, p);
        final Runnable paint = () -> b.setBackground(Frost.glass(b, -1, b.isFocused(), Ui.FOCUS));
        b.setOnFocusChangeListener((v, f) -> {
            paint.run();
            b.animate().scaleX(f ? 1.12f : 1f).scaleY(f ? 1.12f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (f) say(helpText);
        });
        b.setOnClickListener(v -> {
            dismissNow();
            press.run();
        });
        b.setOnKeyListener(keys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(40), px(40));
        lp.setMarginStart(px(10));
        header.addView(b, lp);
        return b;
    }

    /** A picture card: a recent app's banner or a wallpaper thumbnail. `selected` rings it in blue. */
    private View card(LinearLayout parent, Drawable picture, boolean fill, int backing, boolean selected, int heightDp,
                      String helpText, Runnable onFocus, Runnable press) {
        FrameLayout c = new FrameLayout(a);
        c.setFocusable(true);
        c.setClickable(true);
        ImageView art = new ImageView(a);
        art.setImageDrawable(picture);
        art.setScaleType(fill ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        if (!fill) art.setBackgroundColor(backing);
        c.addView(art, new FrameLayout.LayoutParams(-1, -1));
        final float radius = Ui.CARD * d;
        Kit.clip(c, radius);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(px(2.5f), selected ? Ui.BLUE : 0x33FFFFFF);
        c.setForeground(ring);
        c.setOnFocusChangeListener((v, f) -> {
            ring.setStroke(px(2.5f), f ? 0xFFFFFFFF : selected ? Ui.BLUE : 0x33FFFFFF);
            c.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (f) {
                say(helpText);
                if (onFocus != null) onFocus.run();
            }
        });
        c.setOnClickListener(v -> press.run());
        c.setOnKeyListener(keys);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(heightDp), 1f);
        lp.setMarginEnd(px(10));
        parent.addView(c, lp);
        return c;
    }

    /**
     * A control: a glass module with a symbol, a name and the current value. Following Apple's own controls,
     * the symbol is plain white; only a `toggle` control that is on takes its colour. Focus is coloured light inside the glass and a lit rim; the text stays white.
     * OK runs `press`; holding OK runs `hold` when there is one.
     */
    private View module(LinearLayout parent, int iconRes, int color, boolean toggle, String name, Callable<String> value,
                        Callable<Boolean> on, String helpText, Runnable press, Runnable hold) {
        LinearLayout tile = new LinearLayout(a);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setClickable(true);
        ImageView symbol = new ImageView(a);
        final Drawable glyph = a.getDrawable(iconRes).mutate();
        symbol.setImageDrawable(glyph);
        tile.addView(symbol, new LinearLayout.LayoutParams(px(32), px(32)));
        TextView labelView = text(name, 12, 0xFFFFFFFF);
        labelView.setPadding(px(4), px(6), px(4), 0);
        labelView.setSingleLine(true);
        labelView.setEllipsize(TextUtils.TruncateAt.END);
        labelView.setGravity(Gravity.CENTER);
        tile.addView(labelView, new LinearLayout.LayoutParams(-1, -2));
        TextView state = text("", 11, 0xD9FFFFFF);
        state.setSingleLine(true);
        state.setEllipsize(TextUtils.TruncateAt.END);
        state.setGravity(Gravity.CENTER);
        tile.addView(state, new LinearLayout.LayoutParams(-1, -2));
        final Runnable paint = () -> {
            boolean lit = false;
            String v = "";
            try {
                lit = on.call();
                v = value.call();
            } catch (Exception ignored) {
            }
            state.setText(v);
            state.setVisibility(v.isEmpty() ? View.GONE : View.VISIBLE);
            // The symbol sits straight on the glass, white. A control that is on takes its colour, and a little
            // of that colour rests in the glass under it. Nothing else is coloured, so colour always means "on".
            boolean shows = toggle && lit;
            tile.setBackground(Frost.glass(tile, Ui.MODULE * d, tile.isFocused(), toggle ? color : Ui.FOCUS, shows));
            glyph.setTint(shows ? brighten(color) : 0xFFFFFFFF);
            symbol.invalidate();
        };
        tile.setOnFocusChangeListener((v, f) -> {
            paint.run();
            tile.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f).setDuration(Ui.FOCUS_MS).start();
            if (f) say(helpText);
        });
        tile.setOnClickListener(v -> {
            press.run();
            if (panel != null && tile.getParent() != null) paint.run();
        });
        if (hold != null) {
            tile.setOnLongClickListener(v -> {
                hold.run();
                return true;
            });
        }
        tile.setOnKeyListener(keys);
        paint.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(88), 1f);
        lp.setMarginEnd(px(10));
        parent.addView(tile, lp);
        return tile;
    }

    /** A system colour lifted a little, so a coloured symbol stays clear on dark glass. */
    private static int brighten(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] *= 0.80f;
        hsv[2] = 1f;
        return Color.HSVToColor(hsv);
    }

    /** Pads a row to `columns` equal cells, so every item in the sheet is the same size. */
    private void pad(LinearLayout r, int columns) {
        for (int i = r.getChildCount(); i < columns; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.setMarginEnd(px(10));
            r.addView(new View(a), lp);
        }
    }
}
