package com.gathin.tvhome;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * Minimal ADB client that talks to the TV's own ADB service on 127.0.0.1:5555, used only to start (or stop) the
 * ShellMain helper. One short connection per call; nothing stays connected.
 *
 * Needs ADB debugging switched on in Developer Options. The first call shows the TV's "Allow USB debugging?"
 * box for this app's key (kept in the app's private storage and deleted with the app); tick "Always allow".
 */
final class LocalAdb {

    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f,
            OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a,
            0x05, 0x00, 0x04, 0x14};

    private LocalAdb() {
    }

    /** Runs one shell command as the adb shell user and returns its output. */
    /** Whether the TV's ADB service accepts this app: 0 not yet known, 1 yes, -1 it hangs up (Fire OS 6.7.1.1). */
    static volatile int state;
    /** When `state` last became -1: a refusal is believed for ten minutes, then a connection is tried again. */
    static volatile long refusedAt;
    /**
     * True once a connection has worked in this process. Only then is a refusal tried again after ten minutes (a
     * computer held the connection, or the approval timed out); a stick that has never let this app in keeps
     * refusing, and each try would hold things up for seconds.
     */
    static volatile boolean everWorked;

    /** True while the last try was refused (recently, on a stick where it has worked before). */
    static boolean refused() {
        if (state < 0 && everWorked && System.currentTimeMillis() - refusedAt > 10 * 60_000L) state = 0;
        return state < 0;
    }

    static String shell(Context ctx, String command, int approvalTimeoutMs) throws Exception {
        Exception last = null;
        // Some Fire OS builds hang up on loopback connections, so the TV's own Wi-Fi address is tried too.
        String wifi = wifiAddress(ctx);
        java.util.List<String> hosts = new java.util.ArrayList<>();
        hosts.add("127.0.0.1");
        if (wifi != null) hosts.add(wifi);
        boolean loopbackRefused = false;
        for (int i = 0; i < hosts.size(); i++) {
            String host = hosts.get(i);
            try {
                String out = shellAt(ctx, host, command, approvalTimeoutMs);
                state = 1;
                everWorked = true;
                return out;
            } catch (Exception e) {
                android.util.Log.i("LocalAdb", host + ": " + e);
                if (i == 0 && e instanceof java.net.ConnectException) loopbackRefused = true;
                last = e;
            }
        }
        // Only try IPv6 when Wi-Fi IPv4 is unavailable and loopback did not immediately refuse port 5555.
        if (!loopbackRefused && wifi == null) {
            java.util.List<String> v6 = new java.util.ArrayList<>();
            v6.add("::1");
            try {
                for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (java.net.InetAddress ad : java.util.Collections.list(ni.getInetAddresses())) {
                        if (ad instanceof java.net.Inet6Address && !ad.isLoopbackAddress() && v6.size() < 3) {
                            v6.add(ad.getHostAddress());
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            for (String host : v6) {
                try {
                    String out = shellAt(ctx, host, command, approvalTimeoutMs);
                    state = 1;
                    everWorked = true;
                    return out;
                } catch (Exception e) {
                    android.util.Log.i("LocalAdb", host + ": " + e);
                    last = e;
                }
            }
        }
        state = -1;
        refusedAt = System.currentTimeMillis();
        throw last;
    }

    static String wifiAddress(Context ctx) {
        try {
            int ip = ((android.net.wifi.WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE))
                    .getConnectionInfo().getIpAddress();
            if (ip == 0) return null;
            return (ip & 0xff) + "." + (ip >> 8 & 0xff) + "." + (ip >> 16 & 0xff) + "." + (ip >> 24 & 0xff);
        } catch (Exception e) {
            return null;
        }
    }

    private static String shellAt(Context ctx, String host, String command, int approvalTimeoutMs) throws Exception {
        KeyPair keys = keys(ctx);
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, 5555), 3000);
            s.setSoTimeout(10_000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            send(out, CNXN, 0x01000000, 4096, "host::\0".getBytes("UTF-8"));
            boolean signed = false;
            int authTries = 0;
            while (true) {
                Msg m = read(in);
                if (m.cmd == CNXN) break;
                if (m.cmd != AUTH || m.arg0 != 1 || ++authTries > 2) throw new IllegalStateException("unexpected adb reply");
                if (!signed) {
                    Signature sig = Signature.getInstance("NONEwithRSA");
                    sig.initSign(keys.getPrivate());
                    sig.update(SHA1_PREFIX);
                    sig.update(m.data);
                    send(out, AUTH, 2, 0, sig.sign());
                    signed = true;
                } else {
                    // Key not known to the TV yet: offer it and wait for the owner to approve on screen.
                    s.setSoTimeout(approvalTimeoutMs);
                    send(out, AUTH, 3, 0, publicKey((RSAPublicKey) keys.getPublic()));
                }
            }
            s.setSoTimeout(15_000);
            send(out, OPEN, 1, 0, ("shell:" + command + "\0").getBytes("UTF-8"));
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            while (true) {
                Msg m = read(in);
                if (m.cmd == WRTE) {
                    result.write(m.data);
                    send(out, OKAY, 1, m.arg0, new byte[0]);
                } else if (m.cmd == CLSE) {
                    send(out, CLSE, 1, m.arg0, new byte[0]);
                    break;
                }
            }
            return result.toString("UTF-8");
        }
    }

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        ByteBuffer h = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd).put(data);
        out.write(h.array());
        out.flush();
    }

    private static Msg read(DataInputStream in) throws Exception {
        byte[] head = new byte[24];
        in.readFully(head);
        ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > 1 << 20) throw new IllegalStateException("bad adb packet");
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    /** One pair, made once: two first callers at the same moment must not save halves of two different pairs. */
    private static synchronized KeyPair keys(Context ctx) throws Exception {
        File priv = new File(ctx.getFilesDir(), "adbkey.pk8"), pub = new File(ctx.getFilesDir(), "adbkey.x509");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            PrivateKey k = kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(priv)));
            return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(readAll(pub))), k);
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        try (FileOutputStream o = new FileOutputStream(priv)) { o.write(kp.getPrivate().getEncoded()); }
        try (FileOutputStream o = new FileOutputStream(pub)) { o.write(kp.getPublic().getEncoded()); }
        return kp;
    }

    private static byte[] readAll(File f) throws Exception {
        byte[] data = new byte[(int) f.length()];
        try (DataInputStream in = new DataInputStream(new java.io.FileInputStream(f))) { in.readFully(data); }
        return data;
    }

    /** The public key in adb's own format: base64 of {len, n0inv, n, rr, e} in little-endian words, plus a name. */
    private static byte[] publicKey(RSAPublicKey key) throws Exception {
        BigInteger n = key.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(n0inv.intValue()).put(littleEndian(n)).put(littleEndian(rr))
                .putInt(key.getPublicExponent().intValue());
        String text = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " tvhome@firetv\0";
        return text.getBytes("UTF-8");
    }

    private static byte[] littleEndian(BigInteger v) {
        byte[] be = v.toByteArray(), le = new byte[256];
        for (int i = 0; i < 256 && i < be.length; i++) le[i] = be[be.length - 1 - i];
        return le;
    }
}
