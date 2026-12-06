package com.gathin.tvhome;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * The one place the app talks HTTP. Every reply is read with a size limit (a stick has little memory and a bad
 * server can send anything), the connection is always closed, an error reply's body is drained so the socket can
 * be reused, and a redirect between http and https is followed (HttpURLConnection will not do that by itself).
 */
final class Net {

    static final String UA = "Mozilla/5.0 (Linux; Android TV) tvhome";
    /** Ordinary replies (JSON, RSS, pages): far more than any of them needs. */
    static final int TEXT_CAP = 8 << 20;
    /** Pictures. */
    static final int IMAGE_CAP = 3 << 20;

    private Net() {
    }

    /** Thrown for a reply that is not 2xx; carries the status. */
    static final class HttpError extends IOException {
        final int code;

        HttpError(int code, String address) {
            super("HTTP " + code + " for " + address);
            this.code = code;
        }
    }

    static String get(String address) throws IOException {
        return get(address, 10_000, 10_000, UA);
    }

    static String get(String address, int connectMs, int readMs, String userAgent) throws IOException {
        return new String(bytes(address, connectMs, readMs, userAgent, null, null, TEXT_CAP), "UTF-8");
    }

    /** A POST with a body (JSON etc.); the reply as text. */
    static String post(String address, String contentType, String body, Map<String, String> headers, int timeoutMs)
            throws IOException {
        return new String(bytes(address, timeoutMs, timeoutMs, UA, headers, new String[]{contentType, body}, TEXT_CAP), "UTF-8");
    }

    /**
     * The whole reply as bytes, at most {@code cap} of them (more is an error rather than a silently cut reply).
     * {@code post} is {contentType, body} or null for a GET.
     */
    static byte[] bytes(String address, int connectMs, int readMs, String userAgent, Map<String, String> headers,
                        String[] post, int cap) throws IOException {
        HttpURLConnection c = open(address, connectMs, readMs, userAgent, headers, post);
        try (InputStream in = c.getInputStream()) {
            return read(in, cap);
        } finally {
            c.disconnect();
        }
    }

    /** Saves a reply straight to disk (provider lists can be many megabytes). */
    static void save(String address, File to, int connectMs, int readMs, String userAgent) throws IOException {
        HttpURLConnection c = open(address, connectMs, readMs, userAgent, null, null);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        } finally {
            c.disconnect();
        }
    }

    /**
     * An open connection whose status is already known to be 2xx (redirects across http/https followed, at most
     * five). The caller reads {@code getInputStream()} and must {@code disconnect()}.
     */
    static HttpURLConnection open(String address, int connectMs, int readMs, String userAgent,
                                  Map<String, String> headers, String[] post) throws IOException {
        String at = address;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(at).openConnection();
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(true);
            if (userAgent != null) c.setRequestProperty("User-Agent", userAgent);
            if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            try {
                if (post != null) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    if (post[0] != null) c.setRequestProperty("Content-Type", post[0]);
                    byte[] body = post[1] == null ? new byte[0] : post[1].getBytes("UTF-8");
                    c.setFixedLengthStreamingMode(body.length);
                    try (OutputStream out = c.getOutputStream()) {
                        out.write(body);
                    }
                }
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String next = c.getHeaderField("Location");
                    drain(c);
                    c.disconnect();
                    if (next == null) throw new HttpError(code, at);
                    at = new URL(new URL(at), next).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    drain(c);
                    c.disconnect();
                    throw new HttpError(code, at);
                }
                return c;
            } catch (IOException e) {
                c.disconnect();
                throw e;
            }
        }
        throw new IOException("too many redirects for " + address);
    }

    /** Reads at most {@code cap} bytes; a longer reply is an error. */
    static byte[] read(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) {
            if (out.size() + n > cap) throw new IOException("reply larger than " + cap + " bytes");
            out.write(b, 0, n);
        }
        return out.toByteArray();
    }

    private static void drain(HttpURLConnection c) {
        try (InputStream err = c.getErrorStream()) {
            if (err == null) return;
            byte[] b = new byte[4096];
            int total = 0;
            for (int n; total < 65536 && (n = err.read(b)) > 0; ) total += n;
        } catch (Throwable ignored) {
        }
    }
}
