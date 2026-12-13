package com.ivantrj.glasslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.content.res.Resources;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Finds launchable apps and splits them into the dock and the grid. Runs off the main thread. */
final class AppLoader {

    /** The dock is one row of the grid: 4 apps, or 6 with the six-column layout. */
    static int maxDock(Context context) { return HomeActivity.columns(context); }
    private static final int MIN_BANNER_PX = 390;

    static final class Result {
        final List<AppInfo> dock = new ArrayList<>();
        final List<AppInfo> grid = new ArrayList<>();
    }

    static Result load(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, ActivityInfo> activities = new LinkedHashMap<>();
        // TV (leanback) activities win over phone-style ones from the same package
        collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, activities);
        collect(pm, Intent.CATEGORY_LAUNCHER, activities);
        activities.remove(context.getPackageName());
        for (String pkg : context.getResources().getStringArray(R.array.hidden_packages)) activities.remove(pkg);
        for (String pkg : readList(context, "hidden.txt")) activities.remove(pkg);

        Map<String, ComponentName> overrides = new HashMap<>();
        for (String c : context.getResources().getStringArray(R.array.launch_overrides)) {
            ComponentName cn = ComponentName.unflattenFromString(c);
            if (cn != null) overrides.put(cn.getPackageName(), cn);
        }
        Map<String, AppInfo> apps = new LinkedHashMap<>();
        for (ActivityInfo ai : activities.values()) {
            AppInfo app = toApp(pm, ai, overrides.get(ai.packageName));
            if (app != null) apps.put(app.packageName, app);
        }

        Result result = new Result();
        // An existing dock.txt wins even when empty, so the dock can be emptied from the menu
        List<String> dock = new File(context.getFilesDir(), "dock.txt").isFile() ? readList(context, "dock.txt")
                : Arrays.asList(context.getResources().getStringArray(R.array.dock_packages));
        int max = maxDock(context);
        for (String pkg : dock) {
            if (result.dock.size() >= max) break; // the rest stay in the grid
            AppInfo app = apps.remove(pkg);
            if (app != null) result.dock.add(app);
        }
        result.grid.addAll(apps.values());
        // order.txt (written when a tile is moved) first, everything else alphabetically after it
        List<String> order = readList(context, "order.txt");
        Collator collator = Collator.getInstance();
        result.grid.sort((a, b) -> {
            int ia = order.indexOf(a.packageName), ib = order.indexOf(b.packageName);
            if (ia >= 0 || ib >= 0) return ia < 0 ? 1 : ib < 0 ? -1 : Integer.compare(ia, ib);
            return collator.compare(a.label, b.label);
        });
        return result;
    }

    /**
     * One package per line from a file in the app's private files dir. configure.sh
     * writes these over ADB: dock.txt replaces the dock from res/values/config.xml,
     * hidden.txt adds to the built-in hidden list.
     */
    static List<String> readList(Context context, String fileName) {
        List<String> pkgs = new ArrayList<>();
        File file = new File(context.getFilesDir(), fileName);
        if (!file.isFile()) return pkgs;
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) pkgs.add(line);
            }
        } catch (Exception ignored) {
        }
        return pkgs;
    }

    /** Writes the list for readList; written by the launcher's own menus. */
    static void writeList(Context context, String fileName, List<String> pkgs) {
        File file = new File(context.getFilesDir(), fileName);
        try (FileWriter w = new FileWriter(file)) {
            for (String pkg : pkgs) w.write(pkg + "\n");
        } catch (Exception ignored) {
        }
    }

    private static void collect(PackageManager pm, String category, Map<String, ActivityInfo> out) {
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo ri : pm.queryIntentActivities(intent, 0)) {
            if (!out.containsKey(ri.activityInfo.packageName)) out.put(ri.activityInfo.packageName, ri.activityInfo);
        }
    }

    private static AppInfo toApp(PackageManager pm, ActivityInfo ai, ComponentName override) {
        try {
            Intent launch = override != null ? new Intent(Intent.ACTION_MAIN).setComponent(override) : null;
            if (launch == null) launch = pm.getLeanbackLaunchIntentForPackage(ai.packageName);
            if (launch == null) launch = pm.getLaunchIntentForPackage(ai.packageName);
            if (launch == null) return null;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            String label = String.valueOf(ai.loadLabel(pm));
            Drawable banner = ai.loadBanner(pm);
            if (banner == null) banner = ai.applicationInfo.loadBanner(pm);
            // A focused tile is ~390x220 px on this 1080p, xhdpi UI: a smaller banner is upscaled and
            // looks soft, so only then ask for the app's denser artwork (big bitmaps cost RAM)
            if (banner != null && banner.getIntrinsicWidth() < MIN_BANNER_PX) {
                Drawable sharp = denser(pm, ai, ai.getBannerResource());
                if (sharp != null && sharp.getIntrinsicWidth() > banner.getIntrinsicWidth()) banner = sharp;
            }
            // The icon is only drawn into a generated banner for apps that ship none
            Drawable icon = null;
            if (banner == null) {
                icon = denser(pm, ai, ai.getIconResource());
                if (icon == null) icon = ai.loadIcon(pm);
            }
            int glow = sampleColor(banner != null ? banner : icon);
            // Sideloaded apps (Stremio, Downloader...) often ship only a square icon: build a 16:9 banner
            if (banner == null) banner = makeBanner(icon, glow);
            return new AppInfo(ai.packageName, label, banner, icon, glow, launch);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * A 16:9 banner for apps that ship only a square icon (Silk, Appstore...): the icon large in the
     * middle on a gradient of its own colour, no text, like the banners the other apps bring.
     */
    private static Drawable makeBanner(Drawable icon, int glow) {
        final int w = 400, h = 225;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float[] hsv = new float[3];
        Color.colorToHSV(glow, hsv);
        int light = Color.HSVToColor(new float[] {hsv[0], Math.min(hsv[1], 0.75f), 0.55f});
        int dark = Color.HSVToColor(new float[] {hsv[0], Math.min(hsv[1], 0.85f), 0.16f});
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, w, h, light, dark, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, bg);
        int s = 150, left = (w - s) / 2, top = (h - s) / 2;
        Rect old = new Rect(icon.getBounds());
        icon.setBounds(left, top, left + s, top + s);
        icon.draw(c);
        icon.setBounds(old);
        return new BitmapDrawable(Resources.getSystem(), bmp);
    }

    private static Drawable denser(PackageManager pm, ActivityInfo ai, int res) {
        if (res == 0) return null;
        try {
            return pm.getResourcesForApplication(ai.applicationInfo)
                    .getDrawableForDensity(res, DisplayMetrics.DENSITY_XXHIGH, null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Weighted mean of the colourful pixels, pushed to a bright, saturated glow colour. */
    static int sampleColor(Drawable d) {
        if (d == null) return 0xFF8E8E9E;
        Bitmap bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        Rect old = new Rect(d.getBounds());
        d.setBounds(0, 0, 32, 18);
        d.draw(new Canvas(bmp));
        d.setBounds(old);
        double sx = 0, sy = 0, ss = 0, wsum = 0;
        float[] hsv = new float[3];
        for (int py = 0; py < 18; py++) {
            for (int px = 0; px < 32; px++) {
                int c = bmp.getPixel(px, py);
                float a = Color.alpha(c) / 255f;
                if (a < 0.5f) continue;
                Color.colorToHSV(c, hsv);
                double w = hsv[1] * hsv[2] * hsv[2] * a; // favour vivid, bright pixels
                double rad = Math.toRadians(hsv[0]);
                sx += Math.cos(rad) * w;
                sy += Math.sin(rad) * w;
                ss += hsv[1] * w;
                wsum += w;
            }
        }
        bmp.recycle();
        if (wsum < 8) return 0xFF8E8E9E; // monochrome banner: soft neutral glow
        float hue = (float) ((Math.toDegrees(Math.atan2(sy, sx)) + 360) % 360);
        float sat = (float) Math.max(0.5, Math.min(0.9, ss / wsum));
        return Color.HSVToColor(new float[] {hue, sat, 0.95f});
    }

    private AppLoader() {}
}
