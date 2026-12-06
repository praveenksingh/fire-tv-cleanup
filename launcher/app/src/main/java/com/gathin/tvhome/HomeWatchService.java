package com.gathin.tvhome;

import android.app.Notification;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Home redirect for Fire OS builds that erase third-party accessibility services (seen on Fire OS 6.7.1.1,
 * Fire TV Stick 4K 1st gen), where HomeRedirectService can never start.
 *
 * Reads the system log for the line ActivityManager writes when the Home key starts Amazon's home screen:
 *   START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] ... cmp=com.amazon.tv.launcher/...} from uid 1000
 * and opens this launcher over it. Amazon's launcher starting its own home screen (uid of the launcher, e.g. on
 * the way into Settings) is left alone, so Settings keeps working.
 *
 * Needs READ_LOGS, granted over adb:  pm grant com.gathin.tvhome android.permission.READ_LOGS
 * No root, nothing disabled. Turn off from the launcher (Menu on the Settings button) or by uninstalling.
 */
public class HomeWatchService extends Service {

    private static final String TAG = "HomeWatch";
    private static final String PREFS = "tvhome";
    private static final String PREF_ON = "home_watch";

    private volatile boolean running;
    private volatile Process logcat;

    static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_ON, true);
    }

    private static void startWatchService(Context ctx, Intent svc) {
        if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc);
        else ctx.startService(svc);
    }

    static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_ON, on).apply();
        Intent svc = new Intent(ctx, HomeWatchService.class);
        if (on) {
            startWatchService(ctx, svc);
        } else {
            ctx.stopService(svc);
            if (!LocalAdb.refused()) {
                final Context app = ctx.getApplicationContext();
                new Thread(() -> {
                    try { LocalAdb.shell(app, "pkill -f '[t]vhome_hom[e]'; echo stopped", 60_000); } catch (Throwable ignored) { }
                }, "helper-stop").start();
            }
        }
    }

    /** Start the watcher if the user has it switched on. Safe to call repeatedly. */
    /** True if the last Home press opened the launcher at once (the helper is running). */
    static boolean homeFast(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("home_fast", false);
    }

    /** False until Home has been pressed once since the launcher was installed or the stick restarted. */
    static boolean homeKnown(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).contains("home_fast");
    }

    static void ensureRunning(Context ctx) {
        if (isEnabled(ctx)) startWatchService(ctx, new Intent(ctx, HomeWatchService.class));
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onCreate() {
        super.onCreate();
        Notification.Builder nb;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            String channelId = "home_watch";
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        channelId, getString(R.string.app_name), android.app.NotificationManager.IMPORTANCE_LOW));
            }
            nb = new Notification.Builder(this, channelId);
        } else {
            nb = new Notification.Builder(this);
        }
        nb.setSmallIcon(R.drawable.ic_settings)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Home button opens this launcher");
        startForeground(1, nb.build());
        // Clear any stale helper flag in case BootReceiver did not run before the service started.
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("home_fast").apply();
        running = true;
        new Thread(this::watch, "home-watch").start();
        if (!LocalAdb.refused()) new Thread(this::startHelper, "helper-start").start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        Process p = logcat;
        if (p != null) p.destroy();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void watch() {
        while (running) {
            Process proc = null;
            BufferedReader in = null;
            try {
                // Only new ActivityManager lines; blocks until one arrives, so no polling.
                proc = new ProcessBuilder("logcat", "-v", "brief", "-T", "1", "ActivityManager:I", "*:S")
                        .redirectErrorStream(true).start();
                logcat = proc;
                if (!running) break;
                in = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                String line;
                while (running && (line = in.readLine()) != null) {
                    if (line.contains("START u0")
                            && line.contains("cat=[android.intent.category.HOME]")
                            && line.contains("cmp=com.amazon.tv.launcher/")
                            && line.contains("from uid 1000")) {
                        // Ask for the launcher at once. Android holds activity starts from background apps for
                        // 5 seconds after Home, but only once Amazon's home screen has finished coming forward;
                        // a request that lands before that goes straight through. The shell helper (ShellMain),
                        // when it is running, does the same with no such limit.
                        if (!MainActivity.resumed) {
                            openLauncher();
                            // Until Android lets the launcher through, a cover that mirrors it (no helper running).
                            if (!homeFast(this)) HomeCover.show(this);
                        }
                        try { Thread.sleep(900); } catch (InterruptedException ignored) { }
                        // Remembered for the Control Center: whether Home was instant this time.
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("home_fast", MainActivity.resumed).apply();
                        Log.i(TAG, "Home key: launcher " + (MainActivity.resumed ? "opened at once" : "held back by Android"));
                    }
                }
            } catch (Exception e) {
                if (running) Log.w(TAG, "log watch stopped: " + e);
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Exception ignored) { }
                }
                if (proc != null) proc.destroy();
                if (logcat == proc) logcat = null;
            }
            if (running) {
                try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
            }
        }
    }

    /**
     * Android holds back activity starts from background apps for 5 seconds after a Home press, so the launcher
     * appears about 5 seconds after Amazon's home screen. Alarms (5 s minimum) and full-screen notification
     * intents were tried on Fire OS 6.7.1.1 and are no faster.
     */
    private void openLauncher() {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    /**
     * Starts the fast helper through the TV's own ADB service. Retries for a while because ADB may not be up yet
     * right after boot, or a computer may be holding the TV's single ADB connection.
     */
    private void startHelper() {
        if (LocalAdb.refused()) return;
        String apk = getPackageCodePath();
        // Two calls: the stop pattern must not appear in the same command line as the helper's name, or pkill -f
        // would match (and kill) the shell that is running it.
        String stop = "pkill -f '[t]vhome_hom[e]'; echo stopped";
        String cmd = "CLASSPATH=" + apk + " nohup app_process /system/bin --nice-name=tvhome_home"
                + " com.gathin.tvhome.ShellMain " + apk + " >/dev/null 2>&1 & sleep 1; echo started";
        for (int attempt = 0; attempt < 2 && running && !LocalAdb.refused(); attempt++) {
            try {
                LocalAdb.shell(this, stop, 180_000);
                String out = LocalAdb.shell(this, cmd, 180_000);
                Log.i(TAG, "helper: " + out.trim());
                return;
            } catch (Throwable e) {
                Log.w(TAG, "helper start attempt " + attempt + " failed: " + e);
                if (!running || LocalAdb.refused()) return;
                try { Thread.sleep(20_000); } catch (InterruptedException ignored) { }
            }
        }
    }

    /** Starts the watcher after a reboot. */
    public static class BootReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            // The helper never survives a restart of the stick.
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("home_fast").apply();
            ensureRunning(ctx);
        }
    }
}
