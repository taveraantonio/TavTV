package com.ivantrj.glasslauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.function.Supplier;

/**
 * Extras for the Xiaomi projector (fengmi, Android TV 9), run by HomeButtonService while the
 * screen is on. Nothing here starts on other devices.
 *
 * Focus: ten minutes after the projector is switched on (the lens has warmed up and drifted),
 * one autofocus with the projector's own routine. It shows its white pattern for a few seconds, so
 * it waits until nothing is playing; past half an hour it gives up until the next switch-on. The
 * routine then stays on screen waiting for manual fine-tuning: Glass closes it with Back.
 *
 * Wi-Fi: switching Wi-Fi off and on is what fixes a stuck link by hand, so Glass does it:
 *  - the Wi-Fi network drops and Android hasn't brought it back within 20 seconds;
 *  - or it looks connected but the router stopped answering two knocks in a row (a TCP knock on
 *    the gateway every 30 seconds: it never leaves the house).
 * At most once every five minutes, so a router that is really down can't start a loop.
 */
final class Projector {

    private static final String IMAGING = "com.fengmi.projector.imaging";
    private static final String START_FOCUS = "com.fengmi.projector.imaging.action.START_FOCUS";
    private static final long FOCUS_AFTER_MS = 10 * 60_000, FOCUS_RETRY_MS = 2 * 60_000, FOCUS_GIVE_UP_MS = 40 * 60_000;
    private static final long WIFI_EVERY_MS = 30_000, WIFI_LOST_GRACE_MS = 20_000, WIFI_TOGGLE_GAP_MS = 5 * 60_000;
    private static final int WIFI_FAILS = 2;
    private final Object lostToken = new Object();

    private final AccessibilityService context;
    private final Supplier<String> topPackage;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean focus, wifi;
    private long screenOnAt;
    private int wifiFails;
    private long lastToggle = -WIFI_TOGGLE_GAP_MS;

    Projector(AccessibilityService context, Supplier<String> topPackage) {
        this.context = context;
        this.topPackage = topPackage;
        boolean fengmi = isInstalled(context, IMAGING);
        focus = false; // timed autofocus: off by default (set to `fengmi` to try it)
        // Apps may switch Wi-Fi only up to Android 9; on the TV (Android 11) this stays off
        wifi = fengmi && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q;
    }

    void screenOn() {
        screenOnAt = SystemClock.elapsedRealtime();
        wifiFails = 0;
        handler.removeCallbacksAndMessages(null);
        if (focus) handler.postDelayed(this::focus, FOCUS_AFTER_MS);
        if (wifi) {
            handler.postDelayed(this::checkWifi, WIFI_EVERY_MS);
            if (!watching) {
                context.getSystemService(ConnectivityManager.class).registerNetworkCallback(
                        new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiEvents, handler);
                watching = true;
            }
        }
    }

    void screenOff() {
        handler.removeCallbacksAndMessages(null);
        if (watching) {
            context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(wifiEvents);
            watching = false;
        }
    }

    // ---------------------------------------------------------------- focus

    private void focus() {
        if (SystemClock.elapsedRealtime() - screenOnAt > FOCUS_GIVE_UP_MS) return;
        if (context.getSystemService(AudioManager.class).isMusicActive()) { // a film or music is on: later
            handler.postDelayed(this::focus, FOCUS_RETRY_MS);
            return;
        }
        try {
            context.startActivity(new Intent(START_FOCUS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Log.i("Glass", "projector: autofocus");
            handler.postDelayed(this::closeFocus, 12_000); // it took ~2 s when tried; Back only if still on top
            handler.postDelayed(this::closeFocus, 25_000);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w("Glass", "projector: autofocus unavailable: " + e);
        }
    }

    private void closeFocus() {
        if (IMAGING.equals(topPackage.get())) context.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
    }

    // ---------------------------------------------------------------- Wi-Fi

    private boolean watching;
    private final ConnectivityManager.NetworkCallback wifiEvents = new ConnectivityManager.NetworkCallback() {
        @Override public void onLost(Network network) {
            // Android usually reconnects by itself within a few seconds; if it doesn't, restart Wi-Fi
            handler.postAtTime(() -> { if (!wifiUp()) restartWifi("dropped and not back after 20 s"); },
                    lostToken, SystemClock.uptimeMillis() + WIFI_LOST_GRACE_MS);
        }
        @Override public void onAvailable(Network network) {
            handler.removeCallbacksAndMessages(lostToken);
        }
    };

    private boolean wifiUp() {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
        }
        return false;
    }

    private void restartWifi(String why) {
        WifiManager wm = context.getApplicationContext().getSystemService(WifiManager.class);
        long now = SystemClock.elapsedRealtime();
        if (!wm.isWifiEnabled() || ethernet() || now - lastToggle < WIFI_TOGGLE_GAP_MS) return;
        lastToggle = now;
        wifiFails = 0;
        Log.w("Glass", "projector: Wi-Fi " + why + ", restarting it");
        wm.setWifiEnabled(false);
        handler.postDelayed(() -> wm.setWifiEnabled(true), 3000);
    }

    private void checkWifi() {
        new Thread(() -> {
            boolean ok = routerReachable();
            handler.post(() -> afterCheck(ok));
        }, "glass-wifi").start();
    }

    /** No Wi-Fi network at all is left to onLost(); this catches a link that looks up but is dead. */
    private void afterCheck(boolean ok) {
        wifiFails = ok || !wifiUp() ? 0 : wifiFails + 1;
        if (wifiFails >= WIFI_FAILS) restartWifi("connected but the router stopped answering");
        handler.postDelayed(this::checkWifi, WIFI_EVERY_MS);
    }

    /** A TCP connection to the Wi-Fi gateway on port 80: an answer or a refusal both mean it's there. */
    private boolean routerReachable() {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            LinkProperties lp = cm.getLinkProperties(n);
            if (caps == null || lp == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            for (RouteInfo r : lp.getRoutes()) {
                InetAddress gw = r.getGateway();
                if (!r.isDefaultRoute() || !(gw instanceof Inet4Address)) continue;
                try (Socket s = new Socket()) {
                    n.bindSocket(s);
                    s.connect(new InetSocketAddress(gw, 80), 3000);
                    return true;
                } catch (ConnectException e) { // refused: the router answered; unreachable: it didn't
                    return String.valueOf(e.getMessage()).contains("ECONNREFUSED");
                } catch (Exception e) {
                    return false;
                }
            }
        }
        return false; // no Wi-Fi network at all
    }

    private boolean ethernet() {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    private static boolean isInstalled(Context context, String pkg) {
        try {
            context.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
