package com.ivantrj.glasslauncher;

import android.graphics.Color;

import java.util.Calendar;

/**
 * A sky that follows the time of day, drawn as a three-stop vertical gradient instead of a
 * wallpaper picture: no bitmap in memory, one redraw when the colours move on. Colours are kept
 * dark so white text stays readable, and the bottom stays near black behind the dock.
 */
final class Sky {

    // Minute of the day, then top, middle and bottom colour. The day wraps from the last to the first.
    private static final int[][] KEYS = {
            {0,          0x05070F, 0x0A0F24, 0x000000}, // night
            {5 * 60,     0x080C22, 0x1A1638, 0x030206}, // before dawn
            {6 * 60 + 30, 0x1B2A55, 0x6A3442, 0x140A0E}, // sunrise: rose along the horizon
            {8 * 60,     0x1A3766, 0x5A4A5E, 0x0C0E16}, // morning: the rose fades into blue
            {12 * 60,    0x14426E, 0x1D5C86, 0x061018}, // midday: clear blue
            {16 * 60,    0x173A64, 0x3A4C72, 0x0A0E18}, // afternoon
            {18 * 60 + 30, 0x261C4A, 0x7E3A36, 0x14090C}, // sunset: amber band
            {20 * 60,    0x14183A, 0x3A1E50, 0x06040C}, // dusk: violet
            {22 * 60,    0x070A18, 0x10142E, 0x000000}, // night
    };

    /** ARGB top, middle and bottom colours for this moment. */
    static int[] colorsAt(Calendar now) {
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int i = KEYS.length - 1;
        while (i > 0 && KEYS[i][0] > minute) i--;
        int[] a = KEYS[i], b = KEYS[(i + 1) % KEYS.length];
        int span = (i + 1 < KEYS.length ? b[0] : 24 * 60) - a[0];
        float t = span <= 0 ? 0 : (minute - a[0]) / (float) span;
        return new int[] {mix(a[1], b[1], t), mix(a[2], b[2], t), mix(a[3], b[3], t)};
    }

    private static int mix(int c1, int c2, float t) {
        return Color.rgb(
                Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t),
                Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t),
                Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t));
    }

    private Sky() {}
}
