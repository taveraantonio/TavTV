package com.ivantrj.glasslauncher;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.HashSet;
import java.util.Set;

/**
 * Fire OS protects its launcher, so it can't be disabled and stays the system
 * home. This service makes Glass the effective home screen instead:
 *  - the remote's Home button is consumed and opens Glass;
 *  - whenever the Amazon launcher comes to the front anyway (after boot, or when
 *    an app exits), Glass is brought straight back on top.
 * Event-driven only: it receives window changes from the Amazon launcher's
 * package and key events, and does nothing in between.
 * It runs in its own small process: Fire OS may drop the much bigger Glass
 * screen while a 4K stream needs the memory, and the redirect must outlive it.
 */
public class HomeButtonService extends AccessibilityService {

    private static final String AMAZON_LAUNCHER = "com.amazon.tv.launcher";
    // Fire OS Settings and Alexa search results are also activities of the Amazon launcher:
    // only its home screen is replaced, everything else it shows must stay on screen
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity";
    // Android TV (the Xiaomi projector): the Google launcher outranks any app as Home (priority 2,
    // apps are held at 0) and stays installed, so it is redirected the same way
    private static final String GOOGLE_LAUNCHER = "com.google.android.tvlauncher";
    private static final String GOOGLE_HOME = "com.google.android.tvlauncher.MainActivity";
    // The service runs in its own small process (":homekey" in the manifest), so a pause asked
    // for by the Glass screen travels through a file; uptimeMillis is the same in every process
    private static final String PAUSE_FILE = "home_redirect_paused_until";
    private long lastLaunch;
    private boolean keepingAlive;
    private Projector projector; // the Xiaomi projector's extras; idle anywhere else
    private DnsGuard dnsGuard;   // private DNS off while it leaves the TV without internet
    private String topPackage = ""; // the app whose window came up last

    // Nothing comes back over this binding: holding it is what keeps the Glass screen alive
    private final ServiceConnection keepAlive = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {}
        @Override public void onServiceDisconnected(ComponentName name) {} // BIND_AUTO_CREATE restarts it
    };

    // Standby: a minute after the screen goes off (Fire OS has gone back to its home by then), close
    // the apps left open, so the TV doesn't wake into one still running. Prime Video once spent a
    // whole standby retrying its telemetry in a loop and woke up a minute late.
    private static final long CLOSE_APPS_AFTER_MS = 60_000;
    private final AlarmManager.OnAlarmListener closeApps = this::closeBackgroundApps;
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            AlarmManager alarms = getSystemService(AlarmManager.class);
            alarms.cancel(closeApps);
            if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) projector.screenOn();
            // A wakeup alarm, not a Handler: the CPU may suspend in standby and a Handler would wait for it
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                projector.screenOff();
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CLOSE_APPS_AFTER_MS,
                        "glass:close-apps", closeApps, null);
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        keepingAlive = bindService(new Intent(this, KeepAliveService.class), keepAlive, Context.BIND_AUTO_CREATE);
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screen, f);
        projector = new Projector(this, () -> topPackage);
        dnsGuard = new DnsGuard(this);
        dnsGuard.start();
        if (getSystemService(android.os.PowerManager.class).isInteractive()) projector.screenOn(); // switched on just now
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screen);
        projector.screenOff();
        dnsGuard.stop();
        getSystemService(AlarmManager.class).cancel(closeApps);
        if (keepingAlive) unbindService(keepAlive);
        super.onDestroy();
    }

    /** Every app with a launcher entry, except Glass and the Amazon home; Android only stops those not on screen. */
    private void closeBackgroundApps() {
        PackageManager pm = getPackageManager();
        Set<String> pkgs = new HashSet<>();
        for (String category : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                pkgs.add(ri.activityInfo.packageName);
            }
        }
        pkgs.remove(getPackageName());
        pkgs.remove(AMAZON_LAUNCHER);
        pkgs.remove(GOOGLE_LAUNCHER);
        ActivityManager am = getSystemService(ActivityManager.class);
        for (String pkg : pkgs) am.killBackgroundProcesses(pkg);
        Log.i("Glass", "standby: closed background apps (" + pkgs.size() + " checked)");
    }

    /** Lets the Amazon home show for a moment, e.g. while Fire OS routes Settings through it. */
    static void pause(Context context, long millis) {
        try (FileWriter w = new FileWriter(new File(context.getFilesDir(), PAUSE_FILE))) {
            w.write(Long.toString(SystemClock.uptimeMillis() + millis));
        } catch (Exception ignored) {
        }
    }

    private boolean paused() {
        File f = new File(getFilesDir(), PAUSE_FILE);
        if (!f.isFile()) return false;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            return SystemClock.uptimeMillis() < Long.parseLong(r.readLine().trim());
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openGlass();
        return true; // swallow both down and up so Fire OS never sees Home
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null || event.getClassName() == null || paused()) return;
        String pkg = event.getPackageName().toString(), cls = event.getClassName().toString();
        topPackage = pkg;
        if ((pkg.equals(AMAZON_LAUNCHER) && cls.startsWith(AMAZON_HOME))
                || (pkg.equals(GOOGLE_LAUNCHER) && cls.equals(GOOGLE_HOME))) {
            openGlass();
        }
    }

    private void openGlass() {
        long now = SystemClock.uptimeMillis();
        if (now - lastLaunch < 600) return; // one launch per Home press / launcher flash
        lastLaunch = now;
        startActivity(new Intent(this, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    @Override public void onInterrupt() {}
}
