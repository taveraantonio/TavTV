package com.ivantrj.glasslauncher;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Apple TV style home screen.
 *
 * Focus is handled here, not by Android's focus search, so D-pad movement is
 * deterministic: three zones (top bar, dock, grid), Up/Down move exactly one
 * row, and the ends of a row never fall through to another zone.
 */
public class HomeActivity extends Activity {

    private static final int TOP = 0, DOCK = 1, GRID = 2;
    private int columns = 4; // 4, or 6 with the six-column layout (Settings > Grid)
    private static final int PILL_HOME = 0, PILL_TV = 1, PILL_INPUTS = 2, PILL_WIFI = 3, PILL_SETTINGS = 4;
    // OK held this long on a tile opens its menu (Move, dock, Hide), like ☰
    private static final long LONG_PRESS_MS = 600;
    private static final int NEUTRAL_GLOW = 0xFF8E8E9E;
    // Amazon's smart home dashboard (Alexa devices, cameras): the Home pill; hidden from the grid
    private static final ComponentName SMART_HOME =
            new ComponentName("com.amazon.smarthomemapviewapp", "com.amazon.smarthomemapviewapp.SmartHomeActivity");
    private static final ComponentName AMAZON_HOME =
            new ComponentName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.HomeActivity_vNext");

    private View root, page, band, glow, pillRow;
    private View[] pills;
    private GlassHighlight highlight;
    private TextView greeting, dockTitle, wifiName;
    private LinearLayout dockRow, inputsMenu;
    private RecyclerView grid;
    private ImageView wallpaper;
    private View weatherBox;
    private WeatherIcon weatherIcon;
    private TextView weatherTemp, weatherCondition, weatherRange;
    private boolean weatherLoading;
    private GridAdapter adapter;

    private final List<AppInfo> dockApps = new ArrayList<>();
    private List<AppInfo> gridApps = new ArrayList<>();

    private int zone = DOCK, topIdx = 0, dockIdx = 0, gridIdx = 0;
    private String restoreGridPkg;
    private int gridScrollTarget, gridScrollActual;
    private SpringValue pageSpring;

    private GradientDrawable glowDrawable;
    private int glowColor = NEUTRAL_GLOW;
    private ValueAnimator glowAnimator;

    /** One row of a popup menu; a null action makes it an informational row. */
    private static final class MenuItem {
        final String label;
        final Runnable action;
        MenuItem(String label, Runnable action) { this.label = label; this.action = action; }
    }

    private boolean menuOpen;
    private int menuIdx;
    private List<MenuItem> menuEntries = new ArrayList<>();
    private boolean moving; // a tile is being moved with the arrows (menu ☰ > Move)
    // OK on a tile opens it on release, so a long press can open the tile menu instead
    private boolean selectPending, selectLong, swallowSelect;
    private ValueAnimator movePulse;
    private boolean liveTvWarmed; // once per visit: reset in onStart
    private GradientDrawable sky; // the time-of-day background, when Settings > Sky is on
    private int[] skyColors;

    private boolean stopped = true;
    private long wallpaperStamp = -1;
    private long loadedConfigStamp;
    private float density;
    private SharedPreferences prefs;
    private WifiManager wifiManager;
    private ConnectivityManager connectivity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Separate thread for the network so a slow request never holds up image decoding. */
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.8f);

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        migrateAurora();
        columns = columns(this);
        Tiles.scale = Tiles.scaleFor(columns);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("focus", MODE_PRIVATE);
        wifiManager = getApplicationContext().getSystemService(WifiManager.class);
        connectivity = getSystemService(ConnectivityManager.class);

        root = findViewById(R.id.root);
        page = findViewById(R.id.page);
        band = findViewById(R.id.band);
        glow = findViewById(R.id.glow);
        highlight = findViewById(R.id.highlight);
        greeting = findViewById(R.id.greeting);
        dockTitle = findViewById(R.id.dockTitle);
        wifiName = findViewById(R.id.wifiName);
        dockRow = findViewById(R.id.dockRow);
        grid = findViewById(R.id.grid);
        inputsMenu = findViewById(R.id.inputsMenu);
        wallpaper = findViewById(R.id.wallpaper);
        pillRow = findViewById(R.id.pills);
        pills = new View[] {findViewById(R.id.pillHome), findViewById(R.id.pillTv), findViewById(R.id.pillInputs),
                findViewById(R.id.pillWifi), findViewById(R.id.pillSettings)};

        greeting.setTypeface(Fonts.outfit(this, 300));
        ((TextClock) findViewById(R.id.clock)).setTypeface(Fonts.outfit(this, 120));
        ((TextClock) findViewById(R.id.date)).setTypeface(Fonts.outfit(this, 300));
        dockTitle.setTypeface(Fonts.outfit(this, 250));
        weatherBox = findViewById(R.id.weather);
        weatherIcon = findViewById(R.id.weatherIcon);
        weatherTemp = findViewById(R.id.weatherTemp);
        weatherCondition = findViewById(R.id.weatherCondition);
        weatherRange = findViewById(R.id.weatherRange);
        weatherTemp.setTypeface(Fonts.outfit(this, 200));
        weatherCondition.setTypeface(Fonts.outfit(this, 400));
        weatherRange.setTypeface(Fonts.outfit(this, 300));
        for (View pill : pills) ((TextView) ((LinearLayout) pill).getChildAt(1)).setTypeface(Fonts.outfit(this, 400));

        glowDrawable = new GradientDrawable();
        glowDrawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowDrawable.setGradientRadius(480 * density);
        glowDrawable.setGradientCenter(0.5f, 0.5f);
        setGlowColors(glowColor);
        glow.setBackground(glowDrawable);
        glow.setScaleY(0.42f); // squash the circle into a wide ellipse behind the dock

        pageSpring = new SpringValue(240f, 0.92f, v -> page.setTranslationY(-v));

        sizeRows();
        adapter = new GridAdapter(grid);
        grid.setLayoutManager(new GridLayoutManager(this, columns));
        grid.setItemAnimator(null);
        grid.setHasFixedSize(true);
        grid.setAdapter(adapter);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView rv, int dx, int dy) { gridScrollActual += dy; }
        });

        // The Wi-Fi pill changes width with the network name: keep the highlight on it
        pillRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (zone == TOP) moveHighlight();
        });

        zone = prefs.getInt("zone", DOCK) == GRID ? GRID : DOCK;
        dockIdx = prefs.getInt("dockIdx", 0);
        topIdx = clamp(prefs.getInt("topIdx", 0), 0, pills.length - 1); // the pill count can change between versions
        restoreGridPkg = prefs.getString("gridPkg", null);

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        registerReceiver(packageReceiver, pkgFilter);

        loadApps();
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
        IntentFilter timeFilter = new IntentFilter(Intent.ACTION_TIME_TICK);
        timeFilter.addAction(Intent.ACTION_TIME_CHANGED);
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeReceiver, timeFilter);
        connectivity.registerDefaultNetworkCallback(networkCallback);
        ensureHomeRedirect();
        showPills();
        liveTvWarmed = false;
        updateGreeting();
        updateWifi();
        updateWeather();
        loadWallpaper();
        if (configStamp() != loadedConfigStamp) loadApps(); // dock.txt / hidden.txt edited
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        unregisterReceiver(timeReceiver);
        connectivity.unregisterNetworkCallback(networkCallback);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // A key released while another screen is on top never reaches us: drop the press state
        main.removeCallbacks(longSelect);
        selectPending = swallowSelect = false;
        SharedPreferences.Editor e = prefs.edit()
                .putInt("zone", zone)
                .putInt("dockIdx", dockIdx)
                .putInt("topIdx", topIdx);
        if (gridIdx < gridApps.size()) e.putString("gridPkg", gridApps.get(gridIdx).packageName);
        e.apply();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(packageReceiver);
        io.shutdownNow();
        net.shutdownNow();
        // Let a recreated screen (Settings > Grid) free this one's tiles and bitmaps right away
        main.removeCallbacksAndMessages(null);
        if (glowAnimator != null) glowAnimator.cancel();
        if (movePulse != null) movePulse.cancel();
        wallpaper.setImageDrawable(null);
        grid.setAdapter(null);
        dockRow.removeAllViews();
    }

    /** While an app is on screen, give back the wallpaper bitmap; onStart decodes it again (a few ms). */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN && wallpaperStamp > 0) { // 0: none or the sky, no bitmap
            wallpaper.setImageDrawable(null);
            wallpaperStamp = -1;
        }
    }

    /** Home pressed. From an app: keep the remembered focus. Already home: go back to the dock. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("reload", false)) { // sent by configure.sh
            loadApps();
            wallpaperStamp = -1;
            loadWallpaper();
            return;
        }
        boolean wasVisible = !stopped;
        closeMenu();
        if (moving) finishMove();
        if (wasVisible && !dockApps.isEmpty()) {
            zone = DOCK;
            applyFocus(true);
        }
    }

    // ---------------------------------------------------------------- apps

    private void loadApps() {
        loadedConfigStamp = configStamp();
        Context app = getApplicationContext();
        io.execute(() -> {
            AppLoader.Result result = AppLoader.load(app);
            main.post(() -> onAppsLoaded(result));
        });
    }

    private void onAppsLoaded(AppLoader.Result result) {
        if (moving) { // an install/removal mid-move: the list changed, start from the saved order
            moving = false;
            stopPulse();
        }
        String gridPkg = restoreGridPkg;
        if (gridPkg == null && gridIdx < gridApps.size()) gridPkg = gridApps.get(gridIdx).packageName;
        restoreGridPkg = null;

        dockApps.clear();
        dockApps.addAll(result.dock);
        rebuildDock();
        gridApps = result.grid;
        adapter.setApps(gridApps);

        dockIdx = clamp(dockIdx, 0, dockApps.size() - 1);
        int found = -1;
        for (int i = 0; gridPkg != null && i < gridApps.size(); i++) {
            if (gridApps.get(i).packageName.equals(gridPkg)) found = i;
        }
        gridIdx = clamp(found >= 0 ? found : gridIdx, 0, gridApps.size() - 1);
        if (zone == GRID && gridApps.isEmpty()) zone = DOCK;
        if (zone == DOCK && dockApps.isEmpty()) zone = TOP;

        // Place the highlight only once the new tiles have real positions
        afterLayout(() -> applyFocus(false));
    }

    private void rebuildDock() {
        dockRow.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (AppInfo app : dockApps) {
            View cell = inflater.inflate(R.layout.item_tile, dockRow, false);
            Tiles.bind(cell, app);
            dockRow.addView(cell);
        }
    }

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { loadApps(); }
    };

    // ---------------------------------------------------------------- keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (!handles(key)) return super.dispatchKeyEvent(event);
        // A held OK keeps sending repeats: after a long press opened the menu they would pick
        // "Move" and then save straight away, so OK is ignored until it is released
        if (isSelect(key) && swallowSelect) {
            if (event.getAction() == KeyEvent.ACTION_UP) swallowSelect = false;
            return true;
        }
        if (isSelect(key) && !menuOpen && !moving && zone != TOP) {
            selectOnTile(event);
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        // Auto-repeat only scrolls (held arrows); a repeated OK, Back or ☰ must not fire again
        if (event.getRepeatCount() > 0 && !isArrow(key)) return true;
        if (menuOpen) {
            menuKey(key);
            return true;
        }
        if (moving) {
            moveKey(key);
            return true;
        }
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: left(); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: right(); break;
            case KeyEvent.KEYCODE_DPAD_UP: up(); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: down(); break;
            case KeyEvent.KEYCODE_BACK: back(); break;
            case KeyEvent.KEYCODE_MENU: openAppMenu(); break;
            default: activate(); break;
        }
        return true;
    }

    /**
     * Short press opens the app, a long press (held OK) opens its menu. Timed with a callback
     * rather than key repeats: not every Bluetooth remote auto-repeats a held OK.
     */
    private void selectOnTile(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                selectPending = true;
                selectLong = false;
                main.postDelayed(longSelect, LONG_PRESS_MS);
            } else if (event.isLongPress()) { // remotes that do auto-repeat flag the long press themselves
                main.removeCallbacks(longSelect);
                longSelect.run();
            }
            return;
        }
        main.removeCallbacks(longSelect);
        boolean open = selectPending && !selectLong && !event.isCanceled();
        selectPending = false;
        if (open) activate();
    }

    private final Runnable longSelect = () -> {
        if (!selectPending || menuOpen || moving) return;
        selectLong = true;
        swallowSelect = true;
        openAppMenu();
    };

    private static boolean isArrow(int key) {
        return key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    private static boolean isSelect(int key) {
        return key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_BUTTON_A;
    }

    private static boolean handles(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
                return true;
            default:
                return false;
        }
    }

    private void left() {
        int prev = topIdx - 1;
        while (prev >= 0 && !pillShown(prev)) prev--;
        if (zone == TOP && prev >= 0) topIdx = prev;
        else if (zone == DOCK && dockIdx > 0) dockIdx--;
        else if (zone == GRID && gridIdx % columns > 0) gridIdx--;
        else return;
        applyFocus(true);
    }

    private void right() {
        int next = topIdx + 1;
        while (next < pills.length && !pillShown(next)) next++;
        if (zone == TOP && next < pills.length) topIdx = next;
        else if (zone == DOCK && dockIdx < dockApps.size() - 1) dockIdx++;
        else if (zone == GRID && gridIdx % columns < columns - 1 && gridIdx + 1 < gridApps.size()) gridIdx++;
        else return;
        applyFocus(true);
    }

    private void up() {
        if (zone == TOP) return;
        if (zone == DOCK) {
            zone = TOP;
        } else if (gridIdx >= columns) {
            gridIdx -= columns;
        } else if (!dockApps.isEmpty()) {
            zone = DOCK;
            dockIdx = Math.min(gridIdx % columns, dockApps.size() - 1);
        } else {
            zone = TOP;
        }
        applyFocus(true);
    }

    private void down() {
        if (zone == TOP && !dockApps.isEmpty()) {
            zone = DOCK;
        } else if ((zone == TOP || zone == DOCK) && !gridApps.isEmpty()) {
            gridIdx = Math.min(zone == DOCK ? dockIdx : 0, gridApps.size() - 1);
            zone = GRID;
        } else if (zone == GRID && gridIdx / columns < (gridApps.size() - 1) / columns) {
            // One row down; a short last row catches the focus on its last tile
            gridIdx = Math.min(gridIdx + columns, gridApps.size() - 1);
        } else {
            return;
        }
        applyFocus(true);
    }

    private void back() {
        if (zone == DOCK || dockApps.isEmpty()) return;
        zone = DOCK;
        applyFocus(true);
    }

    private void activate() {
        if (zone == TOP) {
            if (topIdx == PILL_TV) openLiveTv();
            else if (topIdx == PILL_HOME) launch(new Intent().setComponent(SMART_HOME));
            else if (topIdx == PILL_INPUTS) openInputsMenu();
            else if (topIdx == PILL_WIFI) launch(new Intent(Settings.ACTION_WIFI_SETTINGS));
            else openSettingsMenu();
        } else {
            AppInfo app = focusedApp();
            if (app != null) launch(app.launchIntent);
        }
    }

    // ---------------------------------------------------------------- app menu (☰), moving, settings

    /** Menu button on a tile: move it, put it in or take it out of the dock, hide it, or open its system page. */
    private void openAppMenu() {
        AppInfo app = focusedApp();
        if (app == null) return;
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem(getString(R.string.menu_move), this::startMove));
        if (zone == DOCK) {
            items.add(new MenuItem(getString(R.string.menu_dock_remove), () -> setInDock(app.packageName, false)));
        } else if (dockApps.size() < AppLoader.maxDock(this)) {
            items.add(new MenuItem(getString(R.string.menu_dock_add), () -> setInDock(app.packageName, true)));
        } else {
            items.add(new MenuItem(getString(R.string.menu_dock_full, AppLoader.maxDock(this)), null));
        }
        items.add(new MenuItem(getString(R.string.menu_hide), () -> setHidden(app.packageName, true)));
        items.add(new MenuItem(getString(R.string.menu_app_info), () -> launch(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))));
        showMenu(items, null);
    }

    private void stopPulse() {
        if (movePulse != null) movePulse.cancel();
        movePulse = null;
        highlight.setAlpha(1f);
    }

    private void openLiveTv() {
        Intent tv = InputsMenu.liveTvIntent(this);
        if (tv != null) launch(tv);
        else Toast.makeText(this, R.string.cant_open, Toast.LENGTH_SHORT).show();
    }

    private void startMove() {
        moving = true;
        // The highlight pulses while a tile is being moved
        movePulse = ValueAnimator.ofFloat(1f, 0.35f);
        movePulse.setDuration(550);
        movePulse.setRepeatMode(ValueAnimator.REVERSE);
        movePulse.setRepeatCount(ValueAnimator.INFINITE);
        movePulse.addUpdateListener(a -> highlight.setAlpha((float) a.getAnimatedValue()));
        movePulse.start();
        Toast.makeText(this, R.string.move_hint, Toast.LENGTH_LONG).show();
    }

    /** Arrows swap the tile through its row (dock) or the grid; anything else saves the new order. */
    private void moveKey(int key) {
        boolean dock = zone == DOCK;
        List<AppInfo> list = dock ? dockApps : gridApps;
        int from = dock ? dockIdx : gridIdx, to = from;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (dock || from % columns > 0) to = from - 1; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (dock || from % columns < columns - 1) to = from + 1; break;
            case KeyEvent.KEYCODE_DPAD_UP: if (!dock) to = from - columns; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (!dock) to = from + columns; break;
            default: finishMove(); return;
        }
        if (to < 0 || to >= list.size() || to == from) return;
        list.add(to, list.remove(from));
        if (dock) {
            dockIdx = to;
            rebuildDock();
        } else {
            gridIdx = to;
            adapter.setApps(gridApps);
        }
        afterLayout(() -> applyFocus(true));
    }

    private void finishMove() {
        moving = false;
        selectPending = false;
        List<String> pkgs = new ArrayList<>();
        for (AppInfo app : zone == DOCK ? dockApps : gridApps) pkgs.add(app.packageName);
        AppLoader.writeList(this, zone == DOCK ? "dock.txt" : "order.txt", pkgs);
        loadedConfigStamp = configStamp(); // already showing this order, no reload needed
        stopPulse();
        Toast.makeText(this, R.string.move_saved, Toast.LENGTH_SHORT).show();
    }

    private void setInDock(String pkg, boolean in) {
        List<String> pkgs = new ArrayList<>();
        for (AppInfo app : dockApps) pkgs.add(app.packageName);
        pkgs.remove(pkg);
        if (in) pkgs.add(pkg);
        AppLoader.writeList(this, "dock.txt", pkgs);
        if (in) {
            zone = DOCK;
            dockIdx = pkgs.size() - 1;
        }
        loadApps();
    }

    private void setHidden(String pkg, boolean hidden) {
        List<String> pkgs = AppLoader.readList(this, "hidden.txt");
        pkgs.remove(pkg);
        if (hidden) pkgs.add(pkg);
        AppLoader.writeList(this, "hidden.txt", pkgs);
        loadApps();
    }

    /** The Settings pill: Fire TV's own settings plus the few settings Glass has. */
    private void openSettingsMenu() {
        List<String> hidden = AppLoader.readList(this, "hidden.txt");
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem(getString(R.string.menu_tv_settings), this::openTvSettings));
        items.add(hidden.isEmpty() ? new MenuItem(getString(R.string.menu_no_hidden), null)
                : new MenuItem(getString(R.string.menu_hidden_apps, hidden.size()), this::openHiddenMenu));
        items.add(new MenuItem(getString(columns == 6 ? R.string.menu_grid_to_4 : R.string.menu_grid_to_6), () -> {
            getSharedPreferences("glass", MODE_PRIVATE).edit().putInt("columns", columns == 6 ? 4 : 6).commit();
            recreate(); // every size depends on the column count: lay the screen out again
        }));
        boolean skyOn = skyOn();
        items.add(new MenuItem(getString(skyOn ? R.string.menu_sky_off : R.string.menu_sky_on), () -> setSky(!skyOn)));
        items.add(new MenuItem(getString(R.string.menu_alphabetical), () -> {
            new File(getFilesDir(), "order.txt").delete();
            loadApps();
            Toast.makeText(this, R.string.sorted, Toast.LENGTH_SHORT).show();
        }));
        items.add(new MenuItem(getString(R.string.menu_disable), this::confirmDisable));
        items.add(new MenuItem(getString(R.string.menu_reorder_hint), null));
        showMenu(items, pills[PILL_SETTINGS]);
    }

    private boolean skyOn() { return getSharedPreferences("glass", MODE_PRIVATE).getBoolean("sky", false); }

    private void setSky(boolean on) {
        getSharedPreferences("glass", MODE_PRIVATE).edit().putBoolean("sky", on).apply();
        wallpaperStamp = -1;
        loadWallpaper();
    }

    /** Older builds had a bundled Aurora picture copied in as the wallpaper: it becomes the sky. */
    private void migrateAurora() {
        SharedPreferences p = getSharedPreferences("glass", MODE_PRIVATE);
        if (!p.contains("aurora")) return;
        boolean was = p.getBoolean("aurora", false);
        p.edit().remove("aurora").putBoolean("sky", was).apply();
        if (was) new File(getFilesDir(), "wallpaper.jpg").delete();
    }

    private void openHiddenMenu() {
        List<MenuItem> items = new ArrayList<>();
        for (String pkg : AppLoader.readList(this, "hidden.txt")) {
            String label = pkg;
            try {
                label = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)));
            } catch (Exception ignored) {
            }
            items.add(new MenuItem(getString(R.string.unhide, label), () -> setHidden(pkg, false)));
        }
        showMenu(items, pills[PILL_SETTINGS]);
    }

    /**
     * Only the system may start Fire OS's settings grid directly. ACTION_SETTINGS goes through a
     * white stub (CTSDummySettingsHandler) that just asks the Amazon home to open it with
     * navigate_node=l_settings: Glass asks the home itself and skips the white screen. The Home
     * redirect is paused meanwhile, or it would cover the settings straight away.
     */
    private void openTvSettings() {
        HomeButtonService.pause(this, 3000);
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setComponent(AMAZON_HOME).putExtra("navigate_node", "l_settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            startActivity(home);
        } catch (ActivityNotFoundException | SecurityException e) {
            launch(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void confirmDisable() {
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem(getString(R.string.disable_yes), this::disableGlass));
        items.add(new MenuItem(getString(R.string.disable_no), () -> {}));
        items.add(new MenuItem(getString(R.string.disable_note), null));
        showMenu(items, pills[PILL_SETTINGS]);
    }

    /**
     * Gives Home back to Amazon: switches the Home redirect off and opens the Amazon home.
     * Opening Glass again (Amazon home > Your apps) switches it back on, see ensureHomeRedirect.
     */
    private void disableGlass() {
        String svc = new ComponentName(this, HomeButtonService.class).flattenToString();
        if (checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            launch(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); // no ADB grant: let the user switch it off
            return;
        }
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        StringBuilder rest = new StringBuilder();
        for (String s : cur == null ? new String[0] : cur.split(":")) {
            if (s.isEmpty() || s.equals(svc)) continue;
            if (rest.length() > 0) rest.append(':');
            rest.append(s);
        }
        Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, rest.toString());
        if (rest.length() == 0) Settings.Secure.putInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
        Toast.makeText(this, R.string.disabled_toast, Toast.LENGTH_LONG).show();
        if (isInstalled(AMAZON_HOME.getPackageName())) {
            launch(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(AMAZON_HOME));
        } else {
            // Android TV: Glass is the default Home (set over ADB); dropping that hands Home back to the system launcher
            getPackageManager().clearPackagePreferredActivities(getPackageName());
            launch(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
        }
    }

    private AppInfo focusedApp() {
        if (zone == DOCK && dockIdx < dockApps.size()) return dockApps.get(dockIdx);
        if (zone == GRID && gridIdx < gridApps.size()) return gridApps.get(gridIdx);
        return null;
    }

    private void launch(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.cant_open, Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- focus visuals

    private void applyFocus(boolean animate) {
        if (!pillShown(topIdx)) for (topIdx = 0; topIdx < pills.length - 1 && !pillShown(topIdx); ) topIdx++;
        for (int i = 0; i < dockRow.getChildCount(); i++) {
            Tiles.setFocused(dockRow.getChildAt(i), zone == DOCK && i == dockIdx, animate);
        }
        adapter.setFocused(zone == GRID ? gridIdx : RecyclerView.NO_POSITION);
        for (int i = 0; i < pills.length; i++) {
            boolean on = zone == TOP && i == topIdx;
            float s = on ? 1.06f : 1f;
            pills[i].animate().scaleX(s).scaleY(s).setDuration(animate ? 200 : 0).setInterpolator(ease).start();
        }

        // The weather steps aside for the app grid
        weatherBox.animate().alpha(zone == GRID ? 0f : 1f).setDuration(animate ? 260 : 0).start();

        // Down from the dock slides the whole page up; deeper rows scroll the grid itself
        float pageTarget = 0;
        int scrollTarget = 0;
        if (zone == GRID) {
            int row = gridIdx / columns;
            if (row == 0) {
                pageTarget = band.getTop() - dp(30);
            } else {
                pageTarget = grid.getTop() - dp(20);
                scrollTarget = clamp((row - 1) * rowHeight(), 0, maxGridScroll());
            }
        }
        if (animate) pageSpring.animateTo(pageTarget); else pageSpring.snapTo(pageTarget);
        gridScrollTarget = scrollTarget;
        int dy = scrollTarget - gridScrollActual;
        if (dy != 0) {
            if (animate) grid.smoothScrollBy(0, dy, ease, 420);
            else grid.scrollBy(0, dy);
        }

        updateDockTitle(animate);
        moveHighlight();
        if (zone == TOP && (topIdx == PILL_TV || topIdx == PILL_INPUTS)) prewarmLiveTv();
    }

    /**
     * Opening live TV from scratch costs ~2 s before tuning even starts, when Fire OS has dropped
     * the Live TV app from memory. Touching one of its content providers as focus reaches the TV
     * pill starts that process in the background, so it is ready by the time OK is pressed.
     * Tuning itself (~3 s, the DVB-T tuner locking on) cannot be sped up from here.
     */
    private void prewarmLiveTv() {
        if (liveTvWarmed) return;
        liveTvWarmed = true;
        io.execute(() -> {
            try {
                getContentResolver().getType(Uri.parse("content://com.amazon.livetv.contentservice.tunerdetails"));
            } catch (Exception ignored) {
            }
        });
    }

    private void moveHighlight() {
        float l, t, w, h;
        if (zone == TOP) {
            View p = pills[topIdx];
            float s = 1.06f, pad = dp(3);
            w = p.getWidth() * s + 2 * pad;
            h = p.getHeight() * s + 2 * pad;
            l = pillRow.getLeft() + p.getLeft() + p.getWidth() / 2f - w / 2f;
            t = pillRow.getTop() + p.getTop() + p.getHeight() / 2f - h / 2f;
            highlight.moveTo(l, t, w, h, h / 2f);
            return;
        }
        float k = Tiles.scale, tileW = dp(Tiles.TILE_W * k), tileH = dp(Tiles.TILE_H * k);
        if (zone == DOCK) {
            if (dockIdx >= dockRow.getChildCount()) return;
            View cell = dockRow.getChildAt(dockIdx);
            View tile = cell.findViewById(R.id.tile);
            l = dockRow.getLeft() + cell.getLeft() + tile.getLeft();
            t = dockRow.getTop() + cell.getTop() + tile.getTop();
        } else {
            // Computed from the grid geometry and the scroll target, so the highlight
            // heads straight for the final spot while the grid is still scrolling
            int col = gridIdx % columns, row = gridIdx / columns;
            l = grid.getLeft() + grid.getPaddingLeft() + col * dp(Tiles.CELL_W * k) + dp(Tiles.GUTTER * k);
            t = grid.getTop() + grid.getPaddingTop() + row * rowHeight() - gridScrollTarget + dp(Tiles.TILE_TOP * k);
        }
        float s = Tiles.FOCUS_SCALE, pad = dp(6);
        w = tileW * s + 2 * pad;
        h = tileH * s + 2 * pad;
        highlight.moveTo(l + tileW / 2f - w / 2f, t + tileH / 2f - h / 2f, w, h, dp(14) * s + pad);
    }

    private void updateDockTitle(boolean animate) {
        // Full in the dock, dimmed under the top bar, gone once the page slides up
        float alpha = zone == DOCK ? 1f : zone == TOP ? 0.4f : 0f;
        glow.animate().alpha(zone == DOCK ? 1f : 0.5f).setDuration(animate ? 300 : 0).start();
        if (dockApps.isEmpty()) {
            dockTitle.setText("");
            return;
        }
        AppInfo app = dockApps.get(dockIdx);
        dockTitle.animate().cancel();
        if (!app.label.contentEquals(dockTitle.getText())) {
            dockTitle.setText(app.label);
            if (animate) {
                dockTitle.setAlpha(0f);
                dockTitle.setTranslationX(dp(10));
            }
            animateGlow(app.glowColor, animate);
        }
        if (animate) {
            dockTitle.animate().alpha(alpha).translationX(0).setDuration(260).setInterpolator(ease).start();
        } else {
            dockTitle.setAlpha(alpha);
            dockTitle.setTranslationX(0);
        }
    }

    private void animateGlow(int color, boolean animate) {
        if (glowAnimator != null) glowAnimator.cancel();
        if (!animate) {
            glowColor = color;
            setGlowColors(color);
            return;
        }
        glowAnimator = ValueAnimator.ofArgb(glowColor, color);
        glowAnimator.setDuration(500);
        glowAnimator.addUpdateListener(a -> {
            glowColor = (int) a.getAnimatedValue();
            setGlowColors(glowColor);
        });
        glowAnimator.start();
    }

    private void setGlowColors(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        glowDrawable.setColors(new int[] {Color.argb(120, r, g, b), Color.argb(46, r, g, b), Color.argb(0, r, g, b)});
    }

    // ---------------------------------------------------------------- inputs menu

    private void openInputsMenu() {
        List<MenuItem> items = new ArrayList<>();
        for (InputsMenu.Entry entry : InputsMenu.load(this)) {
            Intent intent = entry.intent;
            items.add(new MenuItem(entry.label, intent == null ? null : () -> launch(intent)));
        }
        showMenu(items, pills[PILL_INPUTS]);
    }

    /** Shows a glass popup under a top-bar pill, or in the middle of the screen when pill is null. */
    private void showMenu(List<MenuItem> items, View pill) {
        selectPending = false;
        main.removeCallbacks(longSelect);
        menuEntries = items;
        inputsMenu.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        menuIdx = -1;
        for (int i = 0; i < menuEntries.size(); i++) {
            MenuItem entry = menuEntries.get(i);
            TextView row = (TextView) inflater.inflate(R.layout.item_input, inputsMenu, false);
            row.setText(entry.label);
            row.setTypeface(Fonts.outfit(this, 400));
            if (entry.action == null) row.setAlpha(0.55f);
            else if (menuIdx < 0) menuIdx = i;
            inputsMenu.addView(row);
        }
        updateMenuSelection();

        inputsMenu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        float x, y;
        if (pill != null) {
            x = pillRow.getLeft() + pill.getLeft();
            x = Math.min(x, root.getWidth() - inputsMenu.getMeasuredWidth() - dp(24));
            y = pillRow.getTop() + pill.getBottom() + dp(12);
        } else {
            x = (root.getWidth() - inputsMenu.getMeasuredWidth()) / 2f;
            y = (root.getHeight() - inputsMenu.getMeasuredHeight()) / 2f;
        }
        inputsMenu.setX(x);
        inputsMenu.setY(y - dp(8));
        inputsMenu.setAlpha(0f);
        inputsMenu.setVisibility(View.VISIBLE);
        inputsMenu.animate().alpha(1f).y(y).setDuration(180).setInterpolator(ease).start();
        menuOpen = true;
    }

    private void closeMenu() {
        if (!menuOpen) return;
        menuOpen = false;
        inputsMenu.animate().alpha(0f).setDuration(120)
                .withEndAction(() -> inputsMenu.setVisibility(View.GONE)).start();
    }

    private void menuKey(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP:
                for (int i = menuIdx - 1; i >= 0; i--) if (menuEntries.get(i).action != null) { menuIdx = i; break; }
                updateMenuSelection();
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                for (int i = menuIdx + 1; i < menuEntries.size(); i++) if (menuEntries.get(i).action != null) { menuIdx = i; break; }
                updateMenuSelection();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (menuIdx >= 0) {
                    closeMenu();
                    menuEntries.get(menuIdx).action.run();
                }
                break;
            default: // Back, Left, Right, Menu close it
                closeMenu();
        }
    }

    private void updateMenuSelection() {
        for (int i = 0; i < inputsMenu.getChildCount(); i++) {
            inputsMenu.getChildAt(i).setBackgroundResource(i == menuIdx ? R.drawable.menu_row_selected : 0);
        }
    }

    // ---------------------------------------------------------------- clock, greeting, wifi, wallpaper

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateGreeting(); }
    };

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int text = hour < 5 ? R.string.good_night : hour < 12 ? R.string.good_morning : hour < 18 ? R.string.good_afternoon
                : hour < 22 ? R.string.good_evening : R.string.good_night;
        greeting.setText(text);
        if (sky != null && skyOn()) updateSky(); // the time ticks here every minute
    }

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) {
            main.post(() -> {
                updateWifi();
                updateWeather(); // fetches only if the cached reading is old, e.g. after boot
            });
        }
        @Override public void onLost(Network n) { main.post(HomeActivity.this::updateWifi); }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { main.post(HomeActivity.this::updateWifi); }
    };

    private void updateWifi() {
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities caps = network == null ? null : connectivity.getNetworkCapabilities(network);
        String text;
        if (caps == null) {
            text = getString(R.string.offline);
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            text = getString(R.string.ethernet);
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            WifiInfo info = wifiManager.getConnectionInfo();
            String ssid = info == null ? null : info.getSSID();
            if (ssid == null || ssid.equals(WifiManager.UNKNOWN_SSID) || ssid.isEmpty()) {
                text = getString(R.string.wifi); // name hidden: location permission or location mode is off
            } else {
                text = ssid.startsWith("\"") && ssid.endsWith("\"") ? ssid.substring(1, ssid.length() - 1) : ssid;
            }
        } else {
            text = getString(R.string.connected);
        }
        if (!text.contentEquals(wifiName.getText())) wifiName.setText(text);
    }

    private void updateSky() {
        int[] c = Sky.colorsAt(Calendar.getInstance());
        if (java.util.Arrays.equals(c, skyColors)) return; // the colours move a little every few minutes
        skyColors = c;
        sky.setColors(c);
    }

    /** Optional wallpaper: wallpaper.jpg or wallpaper.png in the app's files dir (see configure.sh). */
    private void loadWallpaper() {
        if (skyOn()) {
            wallpaperStamp = 0;
            wallpaper.setImageDrawable(null);
            if (sky == null) {
                sky = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0, 0, 0});
                skyColors = null;
            }
            wallpaper.setBackground(sky);
            updateSky();
            wallpaper.setVisibility(View.VISIBLE);
            return;
        }
        wallpaper.setBackground(null);
        File file = null;
        for (String name : new String[] {"wallpaper.jpg", "wallpaper.png"}) {
            File f = new File(getFilesDir(), name);
            if (f.isFile()) { file = f; break; }
        }
        long stamp = file == null ? 0 : file.lastModified() + file.length();
        if (stamp == wallpaperStamp) return;
        wallpaperStamp = stamp;
        if (file == null) {
            wallpaper.setImageDrawable(null);
            wallpaper.setVisibility(View.GONE);
            return;
        }
        String path = file.getAbsolutePath();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        io.execute(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            o.inSampleSize = 1;
            while (o.outWidth / (o.inSampleSize * 2) >= screenW) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565; // half the memory, fine for a dimmed photo
            Bitmap bmp = BitmapFactory.decodeFile(path, o);
            main.post(() -> {
                wallpaper.setImageBitmap(bmp);
                wallpaper.setColorFilter(Color.argb(115, 0, 0, 0), PorterDuff.Mode.SRC_ATOP); // dim a photo
                wallpaper.setVisibility(bmp == null ? View.GONE : View.VISIBLE);
            });
        });
    }

    // ---------------------------------------------------------------- weather

    /** Shows the cached reading at once; asks Open-Meteo only when it is older than 30 minutes. */
    private void updateWeather() {
        SharedPreferences wp = getSharedPreferences("weather", MODE_PRIVATE);
        Weather cached = Weather.cached(wp);
        if (cached != null) showWeather(cached);
        if ((cached != null && !cached.stale()) || weatherLoading || stopped) return;
        weatherLoading = true;
        net.execute(() -> {
            Weather w = Weather.fetch(wp);
            main.post(() -> {
                weatherLoading = false;
                if (w != null) showWeather(w);
            });
        });
    }

    private void showWeather(Weather w) {
        weatherIcon.setKind(w.icon());
        weatherTemp.setText(w.temp + "°");
        weatherCondition.setText(w.condition() == 0 ? "" : getString(w.condition()));
        String range = getString(R.string.weather_range, w.high, w.low);
        if (!w.city.isEmpty()) range += "  ·  " + w.city;
        weatherRange.setText(range);
        weatherBox.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Home only where Amazon's smart home dashboard exists, TV only where there is a Live TV app
     * (Fire TV Edition): on other devices, such as a projector, the bar has just what works there.
     */
    private void showPills() {
        pills[PILL_HOME].setVisibility(isInstalled(SMART_HOME.getPackageName()) ? View.VISIBLE : View.GONE);
        pills[PILL_TV].setVisibility(InputsMenu.liveTvIntent(this) != null ? View.VISIBLE : View.GONE);
        if (zone == TOP) applyFocus(false);
    }

    private boolean pillShown(int i) { return pills[i].getVisibility() == View.VISIBLE; }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Re-enables the Home redirect if Android dropped it (it does on every force-stop). Needs the ADB grant. */
    private void ensureHomeRedirect() {
        if (checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return;
        String svc = new ComponentName(this, HomeButtonService.class).flattenToString();
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (cur != null && cur.contains(svc)) return;
        try {
            Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    cur == null || cur.isEmpty() ? svc : cur + ":" + svc);
            Settings.Secure.putInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (SecurityException ignored) {
        }
    }

    /** Changes whenever dock.txt, hidden.txt or order.txt is added, edited or removed. */
    private long configStamp() {
        long stamp = 0;
        for (String name : new String[] {"dock.txt", "hidden.txt", "order.txt"}) {
            File f = new File(getFilesDir(), name);
            if (f.isFile()) stamp = stamp * 31 + f.lastModified() + f.length();
        }
        return stamp;
    }

    private void afterLayout(Runnable r) {
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                r.run();
            }
        });
        root.requestLayout();
    }

    private int rowHeight() { return Math.round(dp(Tiles.CELL_H * Tiles.scale)); }

    static int columns(Context context) {
        return context.getSharedPreferences("glass", MODE_PRIVATE).getInt("columns", 4) == 6 ? 6 : 4;
    }

    /**
     * The layout file is drawn for 4 columns; with 6 the cells shrink, so the dock row, its band
     * and the grid are resized around them (same 357dp band top, grid 12dp under the band).
     */
    private void sizeRows() {
        if (columns == 4) return;
        float k = Tiles.scale, rowW = columns * Tiles.CELL_W * k;
        android.widget.FrameLayout.LayoutParams lp;
        lp = (android.widget.FrameLayout.LayoutParams) dockRow.getLayoutParams();
        lp.width = Math.round(dp(rowW));
        lp.height = Math.round(dp(Tiles.CELL_H * k));
        lp.topMargin = Math.round(dp(357 + 10 * k));
        dockRow.setLayoutParams(lp);
        lp = (android.widget.FrameLayout.LayoutParams) band.getLayoutParams();
        lp.width = Math.round(dp(rowW + 24));
        lp.height = Math.round(dp(162 * k));
        band.setLayoutParams(lp);
        lp = (android.widget.FrameLayout.LayoutParams) grid.getLayoutParams();
        lp.width = Math.round(dp(rowW));
        lp.topMargin = Math.round(dp(357 + 162 * k + 12));
        lp.height = Math.round(dp(1047)) - lp.topMargin;
        grid.setLayoutParams(lp);
    }

    private int maxGridScroll() {
        int rows = (gridApps.size() + columns - 1) / columns;
        return Math.max(0, rows * rowHeight() + grid.getPaddingBottom() - grid.getHeight());
    }

    private float dp(float v) { return v * density; }

    private static int clamp(int v, int min, int max) { return max < min ? min : Math.max(min, Math.min(max, v)); }
}
