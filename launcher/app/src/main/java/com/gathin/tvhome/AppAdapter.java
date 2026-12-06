package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * App tiles. The first {@link #dockCount()} positions are the pinned dock, in the order the user set; the rest
 * is alphabetical. The pinned list is saved on the device and starts from res/values/config.xml (dock_apps).
 */
public class AppAdapter extends RecyclerView.Adapter<AppAdapter.Holder> {

    interface TileListener {
        void onTileFocused(int position, View card);

        /** Called for D-pad Up/Down on a tile. Return true when handled. */
        boolean onTileVerticalKey(int position, int keyCode);

        /** Hold OK on a tile: pin, unpin, reorder, app info. */
        void onTileMenu(int position, View card);

        /** Every key on a tile, before anything else. Return true to consume it (edit mode does). */
        boolean onTileKey(int position, KeyEvent event);

        /** Called on the main thread when an asynchronous reload updates the tile list. */
        default void onTilesReloaded(boolean wasEmpty) {
        }
    }

    // Optional square icons, drawn locally by tools/make_dock_icons.py and kept out of git (they are trademarked
    // logos). Looked up by name so the app builds without them; missing ones fall back to the app's own icon.
    private static final Map<String, String> DOCK_ICONS = new HashMap<>();
    static {
        DOCK_ICONS.put("com.amazon.firetv.youtube", "dock_youtube");
        DOCK_ICONS.put("com.netflix.ninja", "dock_netflix");
        DOCK_ICONS.put("com.amazon.firebat", "dock_prime");
        DOCK_ICONS.put("com.apple.airplay.amazon.airplay", "dock_airplay");
    }

    static final class Entry {
        final String label;
        final ComponentName component;
        final String pkg;
        /** Square dock art, or null: then the app's own icon sits on a graphite tile. */
        final Drawable square;
        final Drawable icon;
        int ambient;
        int[] tileColors;
        /** Preinstalled (system) app: sorted after downloaded apps. */
        boolean system;
        /** True when `square` is a wide TV banner (fills the tile); false for square art (centred on its colour). */
        boolean wide;
        /** Tile background behind centred square art: the art's own edge colour. */
        int backing = 0xFF1C1C1E;
        /** The package's last update time when this entry was built; a newer one rebuilds it. */
        long stamp;
        /** A TV channel tile: what is on now, shown after the name when the tile is selected; else null. */
        String sub;

        Entry(String label, ComponentName component, Drawable square, Drawable icon) {
            this(component.getPackageName(), label, component, square, icon);
        }

        /** An entry that is not an app of its own (a TV channel's tile): `id` stands where the package would. */
        Entry(String id, String label, ComponentName component, Drawable square, Drawable icon) {
            this.label = label;
            this.component = component;
            this.pkg = id;
            this.square = square;
            this.icon = icon != null ? icon : square;
        }
    }

    static final float FOCUS_SCALE = 1.10f;
    static final float CORNER_RATIO = 0.225f;

    private final Context ctx;
    private final TileListener listener;
    private static final String PREF_DOCK = "dock";
    private static final String PREF_ORDER = "grid_order";
    private static final String PREF_HIDDEN = "hidden_extra";
    /** Edit mode (hold OK): every tile wobbles and the focused one can be moved or removed. */
    boolean editMode;
    /** The user's own order for the grid below the dock; apps not in it follow, alphabetically. */
    private final List<String> order = new ArrayList<>();
    /** Apps hidden from the TV in edit mode (on top of config.xml's hidden_apps). */
    private final Set<String> hiddenExtra = new HashSet<>();
    private final int maxDock;
    private int dockCount;
    /** Pinned packages in dock order, including any that are not installed right now. */
    private final List<String> pinned = new ArrayList<>();
    /** Never shown as tiles (res/values/config.xml, hidden_apps). */
    private final Set<String> hidden;
    private final List<Entry> items = new ArrayList<>();
    /** Entries (with their banner art already loaded) kept between reloads, so coming home never re-decodes them. */
    private final Map<String, Entry> cache = new HashMap<>();
    private final List<Entry> utilities = new ArrayList<>();
    /** The viewer's own sorting: apps sent to Utilities, and built-in tools brought out onto the home screen. */
    private final Set<String> toUtilities = new HashSet<>(), toHome = new HashSet<>();
    private String shown = "";
    /** Position of the tile focused before the current one, for the direction of the focus tilt. */
    int lastFocusPos = -1;
    /** Set when a reload redrew the tiles; the home screen clears it and re-dresses the selected tile. */
    boolean rebound;

    AppAdapter(Context ctx, TileListener listener, int maxDock) {
        this.ctx = ctx;
        this.listener = listener;
        this.maxDock = maxDock;
        String saved = Profiles.prefs(ctx).getString(PREF_DOCK, null);
        pinned.addAll(saved != null
                ? (saved.isEmpty() ? Collections.emptyList() : Arrays.asList(saved.split(",")))
                : Arrays.asList(ctx.getResources().getStringArray(R.array.dock_apps)));
        this.hidden = new HashSet<>(Arrays.asList(ctx.getResources().getStringArray(R.array.hidden_apps)));
        android.content.SharedPreferences sp = Profiles.prefs(ctx);
        String o = sp.getString(PREF_ORDER, ""), hx = sp.getString(PREF_HIDDEN, "");
        if (!o.isEmpty()) order.addAll(Arrays.asList(o.split(",")));
        if (!hx.isEmpty()) hiddenExtra.addAll(Arrays.asList(hx.split(",")));
        String tu = sp.getString("to_utilities", ""), th = sp.getString("to_home", "");
        if (!tu.isEmpty()) toUtilities.addAll(Arrays.asList(tu.split(",")));
        if (!th.isEmpty()) toHome.addAll(Arrays.asList(th.split(",")));
        // Each app keeps its own tile when the order changes, so the selected tile stays selected while it moves.
        setHasStableIds(true);
    }

    private final Map<String, Long> ids = new HashMap<>();
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private final List<Entry> installedApps = new ArrayList<>();
    private final List<Entry> channelEntries = new ArrayList<>();
    private int reloadGen;

    @Override
    public long getItemId(int position) {
        String pkg = items.get(position).pkg;
        Long id = ids.get(pkg);
        if (id == null) ids.put(pkg, id = (long) ids.size() + 1);
        return id;
    }

    void reload() {
        // When cached entries already exist, apply any immediate state changes (like channel removal or smart dock)
        // synchronously, then refresh installed apps and HomeChannels off the main thread.
        if (!installedApps.isEmpty()) {
            Set<String> keptCh = new HashSet<>();
            for (String[] ch : HomeChannels.list(ctx)) keptCh.add(HomeChannels.PREFIX + ch[0]);
            channelEntries.removeIf(e -> !keptCh.contains(e.pkg));
            rebuild();
        }
        final int gen = ++reloadGen;
        final boolean kid = Profiles.kid(ctx);
        Ui.work(() -> {
            PackageManager pm = ctx.getPackageManager();
            // TV apps first, then apps that only have a regular launcher entry, so every installed app shows.
            List<ResolveInfo> found = new ArrayList<>(pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0));
            found.addAll(pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
            List<Entry> loadedApps = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            Set<String> installed = new HashSet<>();
            for (ResolveInfo ri : found) {
                if (ri.activityInfo == null) continue;
                if (MainActivity.class.getName().equals(ri.activityInfo.name)) continue;
                String pkg = ri.activityInfo.packageName;
                installed.add(pkg);
                // Only the IPTV activity of this app gets a tile inside the home screen (not the home screen itself).
                if (hidden.contains(pkg)) continue;
                // One tile per app: skip extra launcher entries (AirPlay registers three).
                if (!pkg.equals(ctx.getPackageName())) {
                    Intent main = pm.getLeanbackLaunchIntentForPackage(pkg);
                    if (main == null) main = pm.getLaunchIntentForPackage(pkg);
                    ComponentName mainComponent = main != null ? main.getComponent() : null;
                    if (mainComponent != null && !mainComponent.getClassName().equals(ri.activityInfo.name)) continue;
                }
                if (!seen.add(pkg)) continue;
                long stamp = 0;
                try {
                    stamp = pm.getPackageInfo(pkg, 0).lastUpdateTime;
                } catch (Exception ignored) {
                }
                Entry kept;
                synchronized (cache) {
                    kept = cache.get(pkg);
                }
                if (kept != null && kept.stamp == stamp && kept.component.getClassName().equals(ri.activityInfo.name)) {
                    loadedApps.add(kept);
                    continue;
                }
                Drawable icon = ri.loadIcon(pm);
                String label = String.valueOf(ri.loadLabel(pm));
                // Art for the 16:9 tile: the app's own TV banner when it ships one (all the streaming apps do);
                // otherwise square art or a filled square icon, centred on its own edge colour; otherwise the
                // plain icon on a graphite tile.
                Drawable banner = ri.activityInfo.loadBanner(pm);
                if (banner == null) banner = ri.activityInfo.applicationInfo.loadBanner(pm);
                String squareName = DOCK_ICONS.get(pkg);
                int square = squareName == null ? 0
                        : ctx.getResources().getIdentifier(squareName, "drawable", ctx.getPackageName());
                Drawable art = banner != null ? banner
                        : square != 0 ? ctx.getDrawable(square) : (fillsItsSquare(icon) ? icon : null);
                boolean wide = banner != null;
                int backing = art != null && !wide ? edgeColor(art) : 0xFF1C1C1E;
                // Keep a tile-sized copy only. Apps ship banners up to 1280x720 (3.6 MB each once decoded); ten of
                // those cost more memory than the rest of the launcher put together.
                if (art != null) art = shrink(art, wide ? 320 : 180, 180);
                Drawable shrunkIcon = shrink(icon, 96, 96);
                Entry entry = new Entry(label, new ComponentName(pkg, ri.activityInfo.name), art, shrunkIcon);
                entry.wide = wide;
                entry.backing = backing;
                entry.system = (ri.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
                entry.stamp = stamp;
                if (art == null) {
                    entry.ambient = vividColor(entry.icon);
                    entry.tileColors = new int[]{mix(entry.ambient, 0xFFFFFFFF, 0.10f), mix(entry.ambient, 0xFF000000, 0.35f), mix(entry.ambient, 0xFF000000, 0.62f)};
                }
                synchronized (cache) {
                    cache.put(pkg, entry);
                }
                loadedApps.add(entry);
            }
            synchronized (cache) {
                cache.keySet().retainAll(installed);
            }
            final List<Entry> loadedChannels = kid ? Collections.emptyList() : HomeChannels.entries(ctx, this::reload);
            MAIN.post(() -> {
                if (gen != reloadGen) return;
                boolean wasEmpty = items.isEmpty();
                installedApps.clear();
                installedApps.addAll(loadedApps);
                channelEntries.clear();
                channelEntries.addAll(loadedChannels);
                boolean changed = rebuild();
                if ((wasEmpty && !items.isEmpty()) || changed) {
                    if (listener != null) listener.onTilesReloaded(wasEmpty);
                }
            });
        });
    }

    private boolean rebuild() {
        List<Entry> fresh = new ArrayList<>();
        for (Entry e : installedApps) {
            if (!hiddenExtra.contains(e.pkg)) fresh.add(e);
        }
        // System tools that are not pinned go into one "Utilities" folder at the end, so the grid is what you watch.
        List<Entry> tools = new ArrayList<>();
        for (java.util.Iterator<Entry> it = fresh.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            // Built-in tools by default; the viewer's own choice either way comes first.
            // In a child's profile it is the other way round: nothing is on the home screen unless it was put there.
            boolean tool = Profiles.kid(ctx) ? !toHome.contains(e.pkg)
                    : toUtilities.contains(e.pkg)
                    || (!toHome.contains(e.pkg) && ((e.system && !KEEP_IN_GRID.contains(e.pkg)) || ALWAYS_UTILITY.contains(e.pkg)));
            if (tool && !pinned.contains(e.pkg)) {
                tools.add(e);
                it.remove();
            }
        }
        // TV channels put on the home screen sit among the apps, moved and docked like them.
        if (!Profiles.kid(ctx)) fresh.addAll(channelEntries);
        // They are listed in the Control Center's Utilities section rather than as a tile.
        Collections.sort(tools, (a, b) -> a.label.compareToIgnoreCase(b.label));
        utilities.clear();
        utilities.addAll(tools);
        // Smart dock order (an extra): the dock's apps sorted by how often each is opened at this time of day.
        // The saved order is not changed; switch the extra off and the dock is as it was arranged.
        final List<String> dockOrder = new ArrayList<>(pinned);
        final android.content.SharedPreferences habits = Profiles.prefs(ctx);
        if (!editMode && Extras.on(habits, "x_dock")) {   // while editing, the dock is as it was arranged
            final String part = "habit" + Extras.dayPart() + "_";
            Collections.sort(dockOrder, (x, y) -> habits.getInt(part + y, 0) - habits.getInt(part + x, 0));
        }
        final List<String> chOrder = new ArrayList<>();
        for (Entry e : fresh) if (HomeChannels.is(e.pkg)) chOrder.add(e.pkg);   // most watched first
        Collections.sort(fresh, (a, b) -> {
            int fa = dockOrder.indexOf(a.pkg), fb = dockOrder.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            int oa = order.indexOf(a.pkg), ob = order.indexOf(b.pkg);
            if (oa >= 0 || ob >= 0) {                              // the user's own grid order comes first
                if (oa < 0) return 1;
                if (ob < 0) return -1;
                return Integer.compare(oa, ob);
            }
            // Unordered channel tiles fall back to how much each is watched.
            if (HomeChannels.is(a.pkg) && HomeChannels.is(b.pkg)) return Integer.compare(chOrder.indexOf(a.pkg), chOrder.indexOf(b.pkg));
            if (a.system != b.system) return a.system ? 1 : -1;   // downloaded apps first, system apps last
            return a.label.compareToIgnoreCase(b.label);
        });
        items.clear();
        items.addAll(fresh);
        int docked = 0;
        while (docked < items.size() && pinned.contains(items.get(docked).pkg)) docked++;
        dockCount = Math.min(docked, maxDock);
        // Rebind only when the tiles actually changed: returning from an app leaves the grid exactly as it was.
        StringBuilder sig = new StringBuilder().append(dockCount).append('|');
        for (Entry e : items) sig.append(e.pkg).append(e.stamp).append(e.sub == null ? "" : e.sub).append(',');
        if (!sig.toString().equals(shown)) {
            shown = sig.toString();
            rebound = true;
            notifyDataSetChanged();
            return true;
        }
        return false;
    }

    /**
     * Apps that belong in Utilities even though they are not flagged as system. com.amazon.avod is Prime Video's
     * internal player ("FireTV Player"): it carries Prime Video's banner, so as a tile it looked like a second
     * Prime Video.
     */
    private static final Set<String> ALWAYS_UTILITY = new HashSet<>(Arrays.asList("com.amazon.avod"));

    /** Renders a private copy of `live` into an offscreen `w` x `h` bitmap without disturbing any live view bounds. */
    private static Bitmap renderBitmap(Drawable live, int w, int h) {
        if (live == null) return null;
        try {
            Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
            Rect saved = new Rect(d.getBounds());
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, w, h);
            d.draw(new Canvas(b));
            d.setBounds(saved);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /** A copy of the drawable at exactly w x h pixels, so the original (often far larger) can be let go. */
    private Drawable shrink(Drawable live, int w, int h) {
        if (live == null) return null;
        Bitmap b = renderBitmap(live, w, h);
        return b != null ? new android.graphics.drawable.BitmapDrawable(ctx.getResources(), b) : live;
    }

    /** System apps that stay in the grid rather than the Utilities folder. */
    private static final Set<String> KEEP_IN_GRID = new HashSet<>(Arrays.asList(
            "com.amazon.firebat"));

    /** The colour at the middle of the art's left edge, used to extend square art across a wide tile. */
    private static int edgeColor(Drawable live) {
        Bitmap b = renderBitmap(live, 24, 24);
        if (b == null) return 0xFF1C1C1E;
        int color = b.getPixel(1, 12);
        b.recycle();
        return (color >>> 24) < 200 ? 0xFF1C1C1E : color | 0xFF000000;
    }

    /** True when the icon is opaque at the middle of all four edges, i.e. it has its own square background. */
    private static boolean fillsItsSquare(Drawable icon) {
        int n = 48;
        Bitmap b = renderBitmap(icon, n, n);
        if (b == null) return false;
        int[][] pts = {{n / 2, 2}, {n / 2, n - 3}, {2, n / 2}, {n - 3, n / 2}};
        boolean filled = true;
        for (int[] p : pts) if ((b.getPixel(p[0], p[1]) >>> 24) < 230) filled = false;
        b.recycle();
        return filled;
    }

    // ---- dock editing ----------------------------------------------------------------------------

    int dockCount() {
        return dockCount;
    }

    boolean isDocked(int position) {
        return position >= 0 && position < dockCount;
    }

    /** True if `position` is a valid app tile. */
    boolean isApp(int position) {
        return position >= 0 && position < items.size();
    }

    /** Opens an app that is on the home screen, counting it as used. */
    void launchPackage(String pkg) {
        int at = positionOf(pkg);
        if (at >= 0) launch(items.get(at));
    }

    String pkgAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).pkg : "";
    }

    int positionOf(String pkg) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).pkg.equals(pkg)) return i;
        return -1;
    }

    /**
     * Edit mode: put the app at `index` of the dock (toDock) or of the grid below it. False when it cannot go
     * there (dock full, or a folder heading for the dock).
     */
    boolean place(String pkg, boolean toDock, int index) {
        List<String> dockL = new ArrayList<>(), gridL = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) (i < dockCount ? dockL : gridL).add(items.get(i).pkg);
        if (!Order.place(pinned, order, dockL, gridL, pkg, toDock, index, maxDock)) return false;
        if (!toDock) {
            // Out of the dock it stays on the home screen. Without this a built-in app (or, in a child's
            // profile, any app) left the screen for More apps the moment it was unpinned.
            toUtilities.remove(pkg);
            toHome.add(pkg);
        }
        saveAndReload();
        return true;
    }

    /** Edit mode: take the app off the home screen without uninstalling it. */
    void hide(String pkg) {
        hiddenExtra.add(pkg);          // its place in the dock or grid is kept for when it is brought back
        saveAndReload();
    }

    /** Edit mode: moves an app off the home screen into the Control Center's Utilities section. */
    void sendToUtilities(String pkg) {
        toHome.remove(pkg);
        toUtilities.add(pkg);
        pinned.remove(pkg);
        order.remove(pkg);
        saveAndReload();
    }

    /** Utilities: brings an app out onto the home screen, at the end of the grid. */
    void sendToHome(String pkg) {
        toUtilities.remove(pkg);
        toHome.add(pkg);
        saveAndReload();
    }

    int hiddenCount() {
        return hiddenExtra.size();
    }

    void unhideAll() {
        hiddenExtra.clear();
        saveAndReload();
    }

    /** Installed apps in most-recently-used order (only ones opened from this home screen), newest first. */
    List<Entry> recents(int max) {
        List<Entry> out = new ArrayList<>();
        String saved = Profiles.prefs(ctx).getString("recents", "");
        synchronized (cache) {
            for (String pkg : saved.split(",")) {
                Entry e = cache.get(pkg);
                if (e != null && out.size() < max) out.add(e);
            }
        }
        return out;
    }

    /** System tools kept off the grid; shown in the Control Center. */
    List<Entry> utilities() {
        return utilities;
    }

    boolean isSystemAt(int position) {
        return position >= 0 && position < items.size() && items.get(position).system;
    }

    void setEditMode(boolean on) {
        if (editMode == on) return;
        editMode = on;
        if (Extras.on(Profiles.prefs(ctx), "x_dock")) {     // the dock changes between the smart and the saved order
            shown = "";
            if (!installedApps.isEmpty()) rebuild();
            else reload();
        } else notifyDataSetChanged();
    }

    private void saveAndReload() {
        Profiles.prefs(ctx).edit()
                .putString(PREF_DOCK, String.join(",", pinned))
                .putString(PREF_ORDER, String.join(",", order))
                .putString(PREF_HIDDEN, String.join(",", hiddenExtra))
                .putString("to_utilities", String.join(",", toUtilities))
                .putString("to_home", String.join(",", toHome)).apply();
        if (!installedApps.isEmpty()) rebuild();
        else reload();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        return new Holder(v, listener, this);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Entry e = items.get(position);
        boolean onNow = e.sub != null && !e.sub.isEmpty();
        h.name.setText(onNow ? e.label + "  \u00B7  " + e.sub : e.label);
        // A channel's label with what is on is wider than the tile; only the selected tile's label shows.
        ViewGroup.LayoutParams nl = h.name.getLayoutParams();
        int nw = (int) (h.name.getResources().getDisplayMetrics().density * (onNow ? 300 : 124));
        if (nl.width != nw) {
            nl.width = nw;
            h.name.setLayoutParams(nl);
        }
        boolean docked = isDocked(position);
        h.name.setVisibility(docked ? View.INVISIBLE : View.VISIBLE);   // the dock uses the tooltip instead
        // The selected tile is bound again in place when the order changes: it keeps its selected look.
        boolean lit = h.card.isFocused() && !docked;
        h.name.setAlpha(lit ? 1f : 0f);
        h.card.animate().cancel();
        h.card.setScaleX(lit ? FOCUS_SCALE : 1f);
        h.card.setScaleY(lit ? FOCUS_SCALE : 1f);
        h.card.setTranslationY(0f);
        h.shadow.setVisibility(View.VISIBLE);
        h.shadow.setScaleX(1f);
        h.shadow.setScaleY(1f);
        h.shadow.setTranslationY(0f);
        h.label.setVisibility(View.GONE);
        boolean art = e.square != null;
        if (!art) {
            // An app with no artwork of its own (anything newly installed) gets a tile in its icon's own
            // colour, lit from the upper left like the drawn ones, instead of plain graphite.
            if (e.ambient == 0) e.ambient = vividColor(e.icon);
            if (e.tileColors == null) {
                e.tileColors = new int[]{mix(e.ambient, 0xFFFFFFFF, 0.10f), mix(e.ambient, 0xFF000000, 0.35f), mix(e.ambient, 0xFF000000, 0.62f)};
            }
            h.iconTile.setColors(e.tileColors);
            h.card.setBackground(h.iconTile);
        }
        else if (e.wide) h.card.setBackground(null);
        else h.card.setBackgroundColor(e.backing);
        h.banner.setImageDrawable(e.square);
        h.banner.setScaleType(e.wide ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        h.banner.setVisibility(art ? View.VISIBLE : View.GONE);
        h.icon.setImageDrawable(art ? null : e.icon);
        h.icon.setVisibility(art ? View.GONE : View.VISIBLE);
        h.shine.setAlpha(0f);
        h.card.setRotationX(0f);
        h.card.setRotationY(0f);
        // Edit mode: a slow, barely-there sway (about half a degree, ~1.4 s per cycle, each tile slightly out of
        // step) so the screen feels afloat rather than shaken.
        if (h.wobble != null) h.wobble.cancel();
        h.wobble = null;
        h.itemView.setRotation(0f);
        if (editMode) {
            float tilt = 0.45f + (position % 3) * 0.08f;
            android.animation.ObjectAnimator a = android.animation.ObjectAnimator.ofFloat(
                    h.itemView, View.ROTATION, position % 2 == 0 ? -tilt : tilt, position % 2 == 0 ? tilt : -tilt);
            a.setDuration(680 + (position % 4) * 45);
            a.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            a.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            a.start();
            a.setCurrentPlayTime((position * 137L) % 680);
            h.wobble = a;
        }
        h.card.setOnClickListener(v -> {
            if (!editMode) launch(e);
        });
        h.card.setOnLongClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) listener.onTileMenu(pos, v);
            return true;
        });
    }

    void launch(final Entry e) {
        // Netflix (and any app in NEEDS_VPN) asks first while the VPN is off.
        if (ctx instanceof MainActivity) ((MainActivity) ctx).vpnGate(e.pkg, e.label, () -> start(e));
        else start(e);
    }

    private void start(Entry e) {
        if (HomeChannels.is(e.pkg)) {            // a TV channel's tile: straight into the player on that channel
            HomeChannels.open(ctx, e.pkg);
            return;
        }
        Intent i = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            ctx.startActivity(i);
            // Most recently used first, for the Recent row (the app switcher) and the Resume button.
            android.content.SharedPreferences sp = Profiles.prefs(ctx);
            String habit = "habit" + Extras.dayPart() + "_" + e.pkg;       // for the smart dock order
            sp.edit().putInt(habit, sp.getInt(habit, 0) + 1).apply();
            List<String> recent = new ArrayList<>(Arrays.asList(sp.getString("recents", "").split(",")));
            recent.remove(e.pkg);
            recent.remove("");
            recent.add(0, e.pkg);
            while (recent.size() > 6) recent.remove(recent.size() - 1);
            sp.edit().putString("last_app", e.pkg).putString("last_app_label", e.label)
                    .putString("recents", String.join(",", recent)).apply();
            MainActivity.launchedApp = true;
        } catch (Exception ex) {
            if (ctx instanceof MainActivity) ((MainActivity) ctx).notice("Can't open " + e.label);
            else Toast.makeText(ctx, "Can't open " + e.label, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onViewRecycled(@NonNull Holder h) {
        if (h.wobble != null) h.wobble.cancel();
        h.wobble = null;
        h.itemView.setRotation(0f);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    String labelAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).label : "";
    }

    /** A vivid colour sampled from the app's banner (or icon), cached per entry. */
    int ambientColorAt(int position) {
        if (position < 0 || position >= items.size()) return 0xFF444444;
        Entry e = items.get(position);
        if (e.ambient == 0) e.ambient = vividColor(e.square != null ? e.square : e.icon);
        return e.ambient;
    }

    /** `a` moved `t` of the way towards `b`, opaque. */
    private static int mix(int a, int b, float t) {
        int r = (int) ((a >> 16 & 0xff) * (1 - t) + (b >> 16 & 0xff) * t), g = (int) ((a >> 8 & 0xff) * (1 - t) + (b >> 8 & 0xff) * t),
                bl = (int) ((a & 0xff) * (1 - t) + (b & 0xff) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private static int vividColor(Drawable live) {
        int n = 12;
        Bitmap bmp = renderBitmap(live, n, n);
        if (bmp == null) return 0xFF444444;
        float[] hsv = new float[3];
        int best = 0xFF444444;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int p = bmp.getPixel(x, y);
                r += Color.red(p);
                g += Color.green(p);
                b += Color.blue(p);
                Color.colorToHSV(p, hsv);
                float score = hsv[1] * Math.min(1f, hsv[2] * 1.4f);   // saturated and not too dark
                if (score > bestScore) {
                    bestScore = score;
                    best = p;
                }
            }
        }
        bmp.recycle();
        if (bestScore < 0.25f) {   // nearly monochrome banner (e.g. white): use its average, lifted
            int avg = Color.rgb((int) (r / (n * n)), (int) (g / (n * n)), (int) (b / (n * n)));
            Color.colorToHSV(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return Color.HSVToColor(hsv);
        }
        Color.colorToHSV(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View card;
        final View shadow;
        final ImageView banner;
        final ImageView icon;
        final TextView label;
        final TextView name;
        final View shine;
        final android.graphics.drawable.GradientDrawable iconTile = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF28282C, 0xFF1A1A1E, 0xFF101014});
        android.animation.ObjectAnimator wobble;

        Holder(View v, TileListener listener, AppAdapter owner) {
            super(v);
            card = v.findViewById(R.id.card);
            shadow = v.findViewById(R.id.shadow);
            banner = v.findViewById(R.id.banner);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);
            name = v.findViewById(R.id.name);
            shine = v.findViewById(R.id.shine);

            final float density = v.getResources().getDisplayMetrics().density;
            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // Squircle-ish corners: 22.5% of the short side, matching the dock icon artwork.
                    float radius = Math.min(view.getWidth(), view.getHeight()) * CORNER_RATIO;
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                }
            });
            card.setClipToOutline(true);

            card.setOnKeyListener((view, keyCode, event) -> {
                int pos = getBindingAdapterPosition();
                if (listener == null || pos == RecyclerView.NO_POSITION) return false;
                if (listener.onTileKey(pos, event)) return true;
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                return listener.onTileVerticalKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                // Dock icons are magnified as a group by MainActivity; grid tiles scale themselves.
                boolean inDock = owner.isDocked(getBindingAdapterPosition());
                float s = focused ? FOCUS_SCALE : 1.0f;
                if (!inDock) {
                    view.animate().scaleX(s).scaleY(s)
                            .setDuration(focused ? 180 : 130)
                            .setInterpolator(new OvershootInterpolator(focused ? 1.6f : 0f))
                            .start();
                }
                if (focused) {
                    // tvOS-style arrival: the tile tips toward where focus came from and settles flat, while a
                    // highlight sweeps across it.
                    int pos0 = getBindingAdapterPosition();
                    float from = pos0 > owner.lastFocusPos ? 1f : pos0 < owner.lastFocusPos ? -1f : 0f;
                    owner.lastFocusPos = pos0;
                    view.setCameraDistance(8000 * density);
                    view.setRotationY(-9f * from);
                    view.setRotationX(4f);
                    // Drawn once into a layer while it tips and settles, instead of redrawing the banner every frame.
                    view.animate().rotationY(0f).rotationX(0f).setDuration(240)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f)).withLayer().start();
                    shine.animate().cancel();
                    shine.setTranslationX(-view.getWidth() * from - (from == 0f ? view.getWidth() : 0f));
                    shine.setAlpha(1f);
                    shine.animate().translationX(view.getWidth() * (from == 0f ? 1f : from)).setDuration(300)
                            .withEndAction(() -> shine.setAlpha(0f)).start();
                } else {
                    view.animate().rotationY(0f).rotationX(0f).setDuration(150).start();
                    shine.setAlpha(0f);
                }
                name.animate().alpha(focused ? 1f : 0f)
                        .translationY(focused ? density * 4f : -density * 6f)
                        .setDuration(220).start();
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos, view);
                }
            });
        }
    }
}
