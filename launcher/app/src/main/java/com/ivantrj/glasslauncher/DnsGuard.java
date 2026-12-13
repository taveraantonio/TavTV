package com.ivantrj.glasslauncher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

/**
 * Keeps the ad-blocking private DNS (AdGuard, DNS over TLS) from leaving the TV without internet.
 *
 * After a power cut the router comes back slower than the TV: Android tries the private DNS
 * before the line is up, and on Fire OS it can stay stuck there, "connected, no internet",
 * until someone switches it off by hand. So: when the Wi-Fi is connected but Android's internet
 * check keeps failing for a minute while a private DNS is set, Glass switches the private DNS
 * off. Once internet has been back for two minutes it switches it on again; if that breaks the
 * connection again, it waits longer each time (15 min, 1 h, 4 h) before the next try.
 *
 * Event driven (Android's own network callbacks), no polling. Needs WRITE_SECURE_SETTINGS,
 * granted over ADB at install; without it this does nothing.
 */
final class DnsGuard {

    private static final String MODE = "private_dns_mode", HOST = "private_dns_specifier";
    private static final long STUCK_MS = 60_000, RESTORE_AFTER_MS = 2 * 60_000;
    private static final long[] RETRY_MS = {15 * 60_000, 60 * 60_000, 4 * 60 * 60_000};
    // Android keeps the AdGuard address while the mode is off: only the mode is switched
    private static final String PREFS = "dns_guard"; // whether we switched it off, and how many restores failed

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ConnectivityManager cm;
    private Boolean validated; // null until Android first reports the network
    private boolean registered;
    private long restoredAt;

    private final Runnable giveUp = this::switchOff;
    private final Runnable restore = this::switchOn;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            update(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        }
        @Override public void onLost(Network n) {
            // No network at all is a Wi-Fi matter, not a DNS one: wait for the next network
            handler.removeCallbacks(giveUp);
            handler.removeCallbacks(restore);
        }
    };

    DnsGuard(Context context) {
        this.context = context;
        cm = context.getSystemService(ConnectivityManager.class);
    }

    void start() {
        if (registered || context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        cm.registerDefaultNetworkCallback(callback, handler);
        registered = true;
    }

    void stop() {
        if (registered) cm.unregisterNetworkCallback(callback);
        registered = false;
        handler.removeCallbacksAndMessages(null);
    }

    private void update(boolean ok) {
        if (validated != null && ok == validated) return;
        validated = ok;
        handler.removeCallbacks(giveUp);
        handler.removeCallbacks(restore);
        if (!ok) {
            if (privateDnsOn()) handler.postDelayed(giveUp, STUCK_MS);
        } else if (paused()) {
            handler.postDelayed(restore, delayBeforeRestore());
        } else if (restoredAt > 0) {
            prefs().edit().putInt("fails", 0).apply(); // the restore held: next time, start again from 15 min
            restoredAt = 0;
        }
    }

    private void switchOff() {
        if (Boolean.TRUE.equals(validated) || !privateDnsOn()) return;
        String host = Settings.Global.getString(context.getContentResolver(), HOST);
        if (restoredAt > 0 && System.currentTimeMillis() - restoredAt < 10 * 60_000) {
            prefs().edit().putInt("fails", prefs().getInt("fails", 0) + 1).apply(); // our restore broke it again
        }
        restoredAt = 0;
        prefs().edit().putBoolean("paused", true).apply();
        Settings.Global.putString(context.getContentResolver(), MODE, "off");
        Log.w("Glass", "DNS guard: no internet with private DNS " + host + " for a minute, switched it off");
    }

    private void switchOn() {
        if (!paused() || !Boolean.TRUE.equals(validated)) return;
        String host = Settings.Global.getString(context.getContentResolver(), HOST);
        // Someone may have chosen another mode meanwhile (or set no host): then leave it
        if ("off".equals(Settings.Global.getString(context.getContentResolver(), MODE)) && host != null && !host.isEmpty()) {
            Settings.Global.putString(context.getContentResolver(), MODE, "hostname");
        }
        prefs().edit().remove("paused").apply();
        restoredAt = System.currentTimeMillis();
        Log.i("Glass", "DNS guard: internet back, private DNS " + host + " on again");
    }

    private long delayBeforeRestore() {
        int fails = prefs().getInt("fails", 0);
        return fails == 0 ? RESTORE_AFTER_MS : RETRY_MS[Math.min(fails, RETRY_MS.length) - 1];
    }

    private boolean privateDnsOn() {
        return "hostname".equals(Settings.Global.getString(context.getContentResolver(), MODE));
    }

    private boolean paused() { return prefs().getBoolean("paused", false); }

    private android.content.SharedPreferences prefs() {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
