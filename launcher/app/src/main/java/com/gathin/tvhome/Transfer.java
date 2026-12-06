package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Moves this home screen's setup from one TV to another in the same home: the IPTV account, the language and
 * category choices, and each profile's own things (watchlist and marks, followed people, favourites, where each
 * title was left, the home screen's settings and layout).
 *
 * The TV that is to receive shows a code of eight digits and waits. On the TV that has the setup, the owner
 * enters that code; the setup is locked with a key made from the code and delivered straight to the waiting TV
 * over the home network. Without the code what travels cannot be read, and a TV accepts nothing unless its
 * receive screen is open. Nothing is sent anywhere else, and nothing is written to the log.
 *
 * Not carried: saved lists of channels and titles (the receiving TV fetches its own), pictures, weather and
 * news, and anything about which apps were used on the sending TV.
 */
final class Transfer {

    private static final String TAG = "Transfer";
    static final int PORT = 47815;
    private static final int ROUNDS = 40000;
    /** Profile settings that describe the sending TV's moment, not its owner: left behind. */
    private static final String[] LEAVE = {"wx_", "weather_", "news_cache", "news_at", "news_in", "charts_cache", "charts_at", "habit",
            "home_fast", "home_watch", "info_at", "markets_text", "picks_why", "recents", "last_app", "ep_counts", "ep_new"};
    /** Of the account's own file, what is carried. The saved lists' dates are not: the receiving TV has no lists yet. */
    private static final String[] ACCOUNT = {"server", "user", "pass", "expires", "connections", "langs", "lang_unknown", "hidden", "auto_days"};

    private Transfer() {
    }

    // ---- locking and unlocking -------------------------------------------------------------------------

    private static SecretKeySpec key(String code, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256);
        return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded(), "AES");
    }

    /** `plain` locked with a key made from `code`: 16 bytes of salt, 12 of nonce, then the sealed bytes. */
    static byte[] seal(String code, byte[] plain) throws Exception {
        SecureRandom r = new SecureRandom();
        byte[] salt = new byte[16], iv = new byte[12];
        r.nextBytes(salt);
        r.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(code, salt), new GCMParameterSpec(128, iv));
        byte[] sealed = c.doFinal(plain), out = new byte[28 + sealed.length];
        System.arraycopy(salt, 0, out, 0, 16);
        System.arraycopy(iv, 0, out, 16, 12);
        System.arraycopy(sealed, 0, out, 28, sealed.length);
        return out;
    }

    /** The bytes that were sealed, or null when the code is not the one they were sealed with (or they were altered). */
    static byte[] open(String code, byte[] sealed) {
        try {
            if (sealed == null || sealed.length < 45) return null;
            byte[] salt = new byte[16], iv = new byte[12];
            System.arraycopy(sealed, 0, salt, 0, 16);
            System.arraycopy(sealed, 16, iv, 0, 12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(code, salt), new GCMParameterSpec(128, iv));
            return c.doFinal(sealed, 28, sealed.length - 28);
        } catch (Exception e) {
            return null;
        }
    }

    /** A fresh code of eight digits. */
    static String newCode() {
        return String.format(java.util.Locale.US, "%08d", new SecureRandom().nextInt(100_000_000));
    }

    /** Eight digits as people read them: "1234 5678". */
    static String spaced(String code) {
        return code.length() == 8 ? code.substring(0, 4) + " " + code.substring(4) : code;
    }

    // ---- what is carried ---------------------------------------------------------------------------------

    private static boolean left(String key) {
        for (String l : LEAVE) if (key.startsWith(l)) return true;
        return false;
    }

    private static JSONObject values(Map<String, ?> all, java.util.function.Predicate<String> take) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (!take.test(e.getKey())) continue;
            Object v = e.getValue();
            String type = v instanceof String ? "s" : v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l"
                    : v instanceof Float ? "f" : v instanceof Set ? "S" : null;
            if (type == null) continue;
            out.put(e.getKey(), new JSONArray().put(type).put(v instanceof Set ? new JSONArray((Set<?>) v) : v));
        }
        return out;
    }

    private static String file(String[] profile) {
        return profile == Profiles.ALL[0] ? "tvhome" : "tvhome_" + profile[0];
    }

    /** This TV's setup as one piece of text. With `test`, an empty stand-in that carries nothing of the owner's. */
    static byte[] pack(Context c, boolean test) throws Exception {
        JSONObject all = new JSONObject().put("v", 1).put("test", test);
        if (!test) {
            final java.util.List<String> account = java.util.Arrays.asList(ACCOUNT);
            all.put("iptv", values(Xtream.prefs(c).getAll(), account::contains));
            JSONObject profiles = new JSONObject();
            for (String[] p : Profiles.ALL) {
                if ("guest".equals(p[0])) continue;                    // a visitor keeps nothing
                profiles.put(file(p), values(c.getSharedPreferences(file(p), Context.MODE_PRIVATE).getAll(), k -> !left(k)));
            }
            all.put("profiles", profiles);
        }
        return all.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static int put(SharedPreferences.Editor e, JSONObject values) throws Exception {
        int n = 0;
        for (java.util.Iterator<String> it = values.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONArray tv = values.getJSONArray(k);
            String t = tv.getString(0);
            if ("s".equals(t)) e.putString(k, tv.getString(1));
            else if ("b".equals(t)) e.putBoolean(k, tv.getBoolean(1));
            else if ("i".equals(t)) e.putInt(k, tv.getInt(1));
            else if ("l".equals(t)) e.putLong(k, tv.getLong(1));
            else if ("f".equals(t)) e.putFloat(k, (float) tv.getDouble(1));
            else if ("S".equals(t)) {
                Set<String> set = new java.util.HashSet<>();
                for (int i = 0; i < tv.getJSONArray(1).length(); i++) set.add(tv.getJSONArray(1).getString(i));
                e.putStringSet(k, set);
            } else continue;
            n++;
        }
        return n;
    }

    /**
     * Puts a received setup in place of this TV's own. Returns what arrived, in a line for the owner; the
     * caller then has the lists fetched and the screens drawn again. A test stand-in changes nothing.
     */
    static String apply(Context c, JSONObject all) throws Exception {
        if (all.optInt("v") != 1) throw new IllegalArgumentException("another version");
        if (all.optBoolean("test")) return "test";
        boolean account = all.has("iptv") && all.getJSONObject("iptv").has("server");
        if (account) {
            Xtream.signOut(c);                                         // the old account's lists go with it
            SharedPreferences.Editor e = Xtream.prefs(c).edit();
            put(e, all.getJSONObject("iptv"));
            e.apply();
        }
        JSONObject profiles = all.optJSONObject("profiles");
        int settings = 0;
        if (profiles != null) {
            for (String[] p : Profiles.ALL) {
                JSONObject values = profiles.optJSONObject(file(p));
                if (values == null) continue;
                SharedPreferences.Editor e = c.getSharedPreferences(file(p), Context.MODE_PRIVATE).edit();
                settings += put(e, values);
                e.apply();
            }
        }
        Library.reset();
        Charts.reset();
        Today.reset();
        return (account ? "the IPTV account and " : "") + settings + " settings, with the watchlist, marks and favourites";
    }

    // ---- receiving ---------------------------------------------------------------------------------------

    /** What the receive screen is told. */
    interface Arrived {
        /** A setup arrived and was unlocked. Return false to refuse it (then the sender is told so). */
        boolean take(JSONObject setup);
    }

    private static ServerSocket waiting;

    /**
     * Waits for a setup locked with `code` until stopWaiting() or one arrives. With `testOnly`, only a test
     * stand-in is accepted (for checking the wiring from a computer): a real setup is refused.
     */
    static synchronized boolean waitFor(final String code, final boolean testOnly, final Arrived then) {
        stopWaiting();
        try {
            final ServerSocket server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
            waiting = server;
            new Thread(() -> {
                int wrong = 0;
                while (!server.isClosed() && wrong < 20) {             // a guesser gets twenty tries, then the door shuts
                    try (Socket s = server.accept()) {
                        s.setSoTimeout(15000);
                        DataInputStream in = new DataInputStream(s.getInputStream());
                        DataOutputStream out = new DataOutputStream(s.getOutputStream());
                        int n = in.readInt();
                        if (n < 45 || n > 4_000_000) {
                            wrong++;
                            out.writeBytes("NO");
                            continue;
                        }
                        byte[] sealed = new byte[n];
                        in.readFully(sealed);
                        byte[] plain = open(code, sealed);
                        if (plain == null) {
                            wrong++;
                            out.writeBytes("NO");
                            continue;
                        }
                        JSONObject setup = new JSONObject(new String(plain, StandardCharsets.UTF_8));
                        boolean ok = (!testOnly || setup.optBoolean("test")) && then.take(setup);
                        out.writeBytes(ok ? "OK" : "NO");
                        out.flush();
                        if (ok) break;
                    } catch (Exception e) {
                        if (server.isClosed()) break;
                        Log.w(TAG, "receive: " + e.getClass().getSimpleName());
                    }
                }
                stopWaiting(server);              // only this wait's door: a newer one may be open by now
            }, "transfer-receive").start();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "cannot wait: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static synchronized void stopWaiting(ServerSocket mine) {
        try {
            mine.close();
        } catch (Exception ignored) {
        }
        if (waiting == mine) waiting = null;
    }

    static synchronized void stopWaiting() {
        try {
            if (waiting != null) waiting.close();
        } catch (Exception ignored) {
        }
        waiting = null;
    }

    // ---- sending -----------------------------------------------------------------------------------------

    /**
     * Looks for a TV on this network that is waiting and hands it `payload` locked with `code`. Returns null
     * when a TV took it, else a line saying what went wrong. Blocks for a few seconds: call it off the main thread.
     */
    static String send(Context c, String code, byte[] payload) {
        final String mine = LocalAdb.wifiAddress(c);
        if (mine == null || mine.lastIndexOf('.') < 0) return "This TV is not on Wi-Fi.";
        final byte[] sealed;
        try {
            sealed = seal(code, payload);
        } catch (Exception e) {
            return "Could not prepare the setup on this TV.";
        }
        final String net = mine.substring(0, mine.lastIndexOf('.') + 1);
        final AtomicReference<String> result = new AtomicReference<>("none");
        final ExecutorService pool = Executors.newFixedThreadPool(32);
        for (int h = 1; h < 255; h++) {
            final String host = net + h;
            if (host.equals(mine)) continue;
            pool.execute(() -> {
                if ("OK".equals(result.get())) return;
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(host, PORT), 350);
                    s.setSoTimeout(20000);
                    // Buffered, so the length and the setup leave as one piece, not a byte at a time.
                    DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(s.getOutputStream(), 65536));
                    out.writeInt(sealed.length);
                    out.write(sealed);
                    out.flush();
                    byte[] reply = new byte[2];
                    new DataInputStream(s.getInputStream()).readFully(reply);
                    String said = new String(reply, StandardCharsets.US_ASCII);
                    if ("OK".equals(said)) {
                        result.set("OK");
                        pool.shutdownNow();
                    } else if (!"OK".equals(result.get())) {
                        result.set("NO");
                    }
                } catch (Exception ignored) {                          // nothing is waiting at this address
                }
            });
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(40, TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        String r = result.get();
        return "OK".equals(r) ? null : "NO".equals(r) ? "The other TV did not accept it. Check the code and try again."
                : "No TV on this Wi-Fi is waiting to receive. Open its receive screen first.";
    }
}
