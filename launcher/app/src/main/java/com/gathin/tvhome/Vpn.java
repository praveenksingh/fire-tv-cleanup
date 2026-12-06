package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;

/**
 * The two VPN services this home screen knows how to reach. A VPN on a Fire TV runs inside its provider's own
 * app (Android lets only an app the owner has approved carry the stick's traffic), so this opens that app, or
 * its page in Amazon's Appstore when it is not installed, and reports whether a VPN is connected right now.
 */
final class Vpn {

    /** {name, the app's package in Amazon's Appstore, a word its package always contains}. */
    static final String[][] APPS = {
            {"Surfshark", "com.surfshark.vpnclient.android", "surfshark"},
            {"NordVPN", "com.nordvpn.android", "nordvpn"},
    };

    private static Intent[] cachedLaunch;
    private static boolean cacheValid;

    private Vpn() {
    }

    /** Clears the per-session package lookup cache (e.g. when returning to Home or opening Control Center). */
    static void invalidateCache() {
        cacheValid = false;
        cachedLaunch = null;
    }

    /** True while the stick's traffic goes through a VPN, whichever app made it. */
    static boolean on(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Intent[] ensureCache(Context c) {
        if (cacheValid && cachedLaunch != null) return cachedLaunch;
        PackageManager pm = c.getPackageManager();
        Intent[] resolved = new Intent[APPS.length];
        boolean needScan = false;
        for (int i = 0; i < APPS.length; i++) {
            Intent known = pm.getLeanbackLaunchIntentForPackage(APPS[i][1]);
            if (known == null) known = pm.getLaunchIntentForPackage(APPS[i][1]);
            resolved[i] = known;
            if (known == null) needScan = true;
        }
        if (needScan) {
            try {
                java.util.List<PackageInfo> pkgs = pm.getInstalledPackages(0);
                for (int i = 0; i < APPS.length; i++) {
                    if (resolved[i] != null) continue;
                    for (PackageInfo p : pkgs) {
                        if (!p.packageName.contains(APPS[i][2])) continue;
                        Intent intent = pm.getLeanbackLaunchIntentForPackage(p.packageName);
                        if (intent == null) intent = pm.getLaunchIntentForPackage(p.packageName);
                        if (intent != null) {
                            resolved[i] = intent;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        cachedLaunch = resolved;
        cacheValid = true;
        return resolved;
    }

    /** What opens the app, or null when it is not on the stick. */
    static Intent launch(Context c, String[] app) {
        Intent[] all = ensureCache(c);
        for (int i = 0; i < APPS.length; i++) {
            if (APPS[i] == app || APPS[i][1].equals(app[1])) return all[i];
        }
        PackageManager pm = c.getPackageManager();
        Intent known = pm.getLeanbackLaunchIntentForPackage(app[1]);
        return known != null ? known : pm.getLaunchIntentForPackage(app[1]);
    }

    /** The app's page in Amazon's Appstore. */
    static Intent store(String[] app) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?p=" + app[1]));
    }

    static int installed(Context c) {
        int n = 0;
        for (String[] app : APPS) if (launch(c, app) != null) n++;
        return n;
    }

    /** One word for the Control Center: On, Off, or that no VPN app is on the stick yet. */
    static String state(Context c) {
        return on(c) ? "On" : installed(c) == 0 ? "Set up" : "Off";
    }
}
