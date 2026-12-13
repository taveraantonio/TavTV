package com.ivantrj.glasslauncher;

import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

/** Shared binding and focus visuals for dock and grid tiles (both use item_tile.xml). */
final class Tiles {
    static final float FOCUS_SCALE = 1.08f;
    // Cell geometry at 4 columns (dp); 6 columns scale it all down to fit the same 900dp row
    static final float CELL_W = 204, CELL_H = 144, TILE_W = 180, TILE_H = 101, GUTTER = 12, TILE_TOP = 10;
    static float scale = 1f;

    static float scaleFor(int columns) { return columns > 4 ? 900f / (columns * CELL_W) : 1f; }
    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.6f);

    static void bind(View cell, AppInfo app) {
        View tile = cell.findViewById(R.id.tile);
        ImageView banner = cell.findViewById(R.id.banner);
        ImageView icon = cell.findViewById(R.id.icon);
        TextView label = cell.findViewById(R.id.label);
        tile.setClipToOutline(true);
        if (scale != 1f) size(cell, tile, label);
        label.setText(app.label);
        label.setTypeface(Fonts.outfit(cell.getContext(), 400));
        if (app.banner != null) {
            banner.setImageDrawable(app.banner);
            banner.setVisibility(View.VISIBLE);
            icon.setVisibility(View.GONE);
        } else {
            banner.setImageDrawable(null);
            banner.setVisibility(View.GONE);
            icon.setImageDrawable(app.icon);
            icon.setVisibility(View.VISIBLE);
        }
    }

    private static void size(View cell, View tile, TextView label) {
        float d = cell.getResources().getDisplayMetrics().density * scale;
        ViewGroup.LayoutParams c = cell.getLayoutParams();
        if (c == null) c = new ViewGroup.LayoutParams(0, 0);
        c.width = Math.round(CELL_W * d);
        c.height = Math.round(CELL_H * d);
        cell.setLayoutParams(c);
        ViewGroup.MarginLayoutParams t = (ViewGroup.MarginLayoutParams) tile.getLayoutParams();
        t.width = Math.round(TILE_W * d);
        t.height = Math.round(TILE_H * d);
        t.setMarginStart(Math.round(GUTTER * d));
        t.topMargin = Math.round(TILE_TOP * d);
        tile.setLayoutParams(t);
        ViewGroup.MarginLayoutParams l = (ViewGroup.MarginLayoutParams) label.getLayoutParams();
        l.topMargin = Math.round((TILE_TOP + TILE_H + 13) * d);
        label.setLayoutParams(l);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13 * Math.max(scale, 0.85f));
    }

    static void setFocused(View cell, boolean focused, boolean animate) {
        View tile = cell.findViewById(R.id.tile);
        View label = cell.findViewById(R.id.label);
        float scale = focused ? FOCUS_SCALE : 1f;
        float alpha = focused ? 1f : 0f;
        tile.animate().cancel();
        label.animate().cancel();
        if (animate) {
            tile.animate().scaleX(scale).scaleY(scale).setDuration(200).setInterpolator(EASE).start();
            label.animate().alpha(alpha).setDuration(focused ? 220 : 120).start();
        } else {
            tile.setScaleX(scale);
            tile.setScaleY(scale);
            label.setAlpha(alpha);
        }
    }

    private Tiles() {}
}
