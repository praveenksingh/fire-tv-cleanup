package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * TV channels put on the home screen as tiles of their own, beside the apps (each profile has its own). A tile
 * is an ordinary home screen entry whose id is "ch:" and the channel's key, so it can be moved, docked and
 * removed like an app; opening it tunes the IPTV player straight to that channel.
 */
final class HomeChannels {
    private HomeChannels() {
    }

    static final String PREFIX = "ch:";
    private static final String PREF = "home_channels";
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());

    static boolean is(String id) {
        return id != null && id.startsWith(PREFIX);
    }

    /** {key, name, logo address} for each channel on the home screen, in the order they were added. */
    static List<String[]> list(Context c) {
        List<String[]> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Profiles.prefs(c).getString(PREF, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new String[]{o.optString("k"), o.optString("n"), o.optString("i")});
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static boolean has(Context c, String key) {
        for (String[] ch : list(c)) if (ch[0].equals(key)) return true;
        return false;
    }

    /** Adds the channel, or takes it off if it is there; true if it is on the home screen now. */
    static boolean toggle(Context c, String key, String name, String logo) {
        List<String[]> all = list(c);
        boolean had = false;
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i)[0].equals(key)) {
            all.remove(i);
            had = true;
        }
        if (!had) all.add(new String[]{key, name == null ? "" : name, logo == null ? "" : logo});
        save(c, all);
        return !had;
    }

    static void remove(Context c, String id) {
        String key = is(id) ? id.substring(PREFIX.length()) : id;
        List<String[]> all = list(c);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i)[0].equals(key)) all.remove(i);
        save(c, all);
    }

    private static void save(Context c, List<String[]> all) {
        try {
            JSONArray a = new JSONArray();
            for (String[] ch : all) a.put(new JSONObject().put("k", ch[0]).put("n", ch[1]).put("i", ch[2]));
            Profiles.prefs(c).edit().putString(PREF, a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** The name without the provider's country and quality marks: "IN: COLORS (4K)." gives "COLORS". */
    static String shortName(String name) {
        if (name == null) return "";
        String s = name.replaceAll("\\[[^\\]]*\\]|\\([^)]*\\)", " ");
        int cut = Math.max(s.lastIndexOf(':'), s.lastIndexOf('|'));
        if (cut >= 0 && cut < s.length() - 1 && s.substring(cut + 1).trim().length() > 0) s = s.substring(cut + 1);
        s = s.replaceAll("(?i)\\b(FHD|UHD|HD|SD|4K|HEVC)\\b", " ").replaceAll("[.\\s]+$", "").replaceAll("\\s+", " ").trim();
        s = s.replaceFirst("^[A-Z]{2} (?=\\S)", "");            // a country code in front: "CA CNBC" is CNBC
        return s.isEmpty() ? name.trim() : s;
    }

    /** Counts one more watch of a channel on the home screen: its tile moves towards the front. */
    static void played(Context c, String key) {
        if (key == null || !has(c, key)) return;
        SharedPreferences p = Profiles.prefs(c);
        p.edit().putInt("ch_plays_" + key, p.getInt("ch_plays_" + key, 0) + 1).apply();
    }

    /** The stream id inside a channel key ("0:787056" gives "787056"). */
    private static String sid(String key) {
        return key.substring(key.indexOf(':') + 1);
    }

    /** What is on the channel now, from the schedule kept on the stick; "" if not known. */
    static String nowOn(Context c, String key) {
        try {
            long t = System.currentTimeMillis();
            for (IptvDb.Show s : IptvDb.get(c).guide(sid(key), 3)) if (s.start <= t && s.stop > t) return s.title;
        } catch (Exception ignored) {
        }
        return "";
    }

    /** The home screen entries for the channels: the logo when it is stored, else the channel's initials. */
    static List<AppAdapter.Entry> entries(Context c, Runnable logosArrived) {
        List<AppAdapter.Entry> out = new ArrayList<>();
        final List<String[]> missing = new ArrayList<>();
        // The channels watched most come first (each tile counts its watches); ties keep the order they were added.
        final List<String[]> chans = list(c);
        final SharedPreferences pp = Profiles.prefs(c);
        java.util.Collections.sort(chans, (x, y) -> pp.getInt("ch_plays_" + y[0], 0) - pp.getInt("ch_plays_" + x[0], 0));
        final List<String[]> stale = new ArrayList<>();
        for (String[] ch : chans) {
            Bitmap logo = IptvStore.stored(c, ch[2], 240);
            if (logo == null && ch[2].startsWith("http")) missing.add(ch);
            AppAdapter.Entry e = new AppAdapter.Entry(PREFIX + ch[0], shortName(ch[1]),
                    new ComponentName(c, IptvActivity.class), tile(c, logo, ch[1]), null);
            e.backing = 0xFF24242A;
            e.stamp = logo != null ? 1 : 0;           // the tile is drawn again once its logo arrives
            e.sub = nowOn(c, ch[0]);                  // shown with the name when the tile is selected
            if (e.sub.isEmpty()) stale.add(ch);
            out.add(e);
        }
        // Schedules not on the stick (or run out) are asked for once; the tiles are drawn again if anything came.
        if (!stale.isEmpty() && logosArrived != null) {
            final Context app = c.getApplicationContext();
            Ui.work(() -> {
                boolean any = false;
                for (String[] ch : stale) {
                    Xtream.schedule(app, sid(ch[0]), false);
                    any |= !nowOn(app, ch[0]).isEmpty();
                }
                if (any) MAIN.post(logosArrived);
            });
        }
        // Logos not on the stick yet are fetched once, then the tiles are drawn again with them.
        if (!missing.isEmpty() && logosArrived != null) {
            final Context app = c.getApplicationContext();
            Ui.work(() -> {
                boolean any = false;
                // Only a logo now kept on the stick counts: one too large to keep would be fetched again forever.
                for (String[] ch : missing) {
                    IptvStore.fetch(app, ch[2], 240);
                    any |= IptvStore.stored(app, ch[2], 240) != null;
                }
                if (any) MAIN.post(logosArrived);
            });
        }
        return out;
    }

    /** The channel's initials on a graphite square, for a list row with no logo. */
    static Drawable letters(Context c, String name) {
        return tile(c, null, name);
    }

    /** A square for the tile: the logo whole on a graphite square, or the channel's initials. */
    private static Drawable tile(Context c, Bitmap logo, String name) {
        int s = 180;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas k = new Canvas(b);
        k.drawColor(0xFF24242A);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (logo != null) {
            float room = s * 0.72f, scale = Math.min(room / logo.getWidth(), room / logo.getHeight());
            float w = logo.getWidth() * scale, h = logo.getHeight() * scale;
            k.drawBitmap(logo, null, new RectF((s - w) / 2f, (s - h) / 2f, (s + w) / 2f, (s + h) / 2f), p);
        } else {
            String letters = IptvStore.monogram(name);
            p.setColor(0xF2FFFFFF);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(letters.length() > 2 ? s * 0.26f : s * 0.34f);
            Paint.FontMetrics fm = p.getFontMetrics();
            k.drawText(letters, s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, p);
        }
        return new BitmapDrawable(c.getResources(), b);
    }

    /** Opens the IPTV player on this channel. */
    static void open(Context c, String id) {
        String key = is(id) ? id.substring(PREFIX.length()) : id;
        c.startActivity(new Intent(c, IptvActivity.class).putExtra("item", key).putExtra("tune", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }
}
