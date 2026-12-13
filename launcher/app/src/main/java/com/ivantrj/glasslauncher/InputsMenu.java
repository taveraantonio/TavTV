package com.ivantrj.glasslauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Physical inputs (HDMI ports, AV, ...) from the TV input framework, plus Live TV.
 * Tuner-type inputs are skipped: apps like VLC and Prime Video register those for
 * their own channels; the Live TV entry covers the real tuner.
 */
final class InputsMenu {

    static final class Entry {
        final String label;
        final Intent intent; // null = informational row, not selectable

        Entry(String label, Intent intent) {
            this.label = label;
            this.intent = intent;
        }
    }

    static List<Entry> load(Context context) {
        List<TvInputInfo> inputs = new ArrayList<>();
        TvInputManager tim = context.getSystemService(TvInputManager.class);
        if (tim != null) {
            for (TvInputInfo info : tim.getTvInputList()) {
                if (rank(info.getType()) >= 0 && !info.isHidden(context)) inputs.add(info);
            }
        }
        // HDMI first, then the other video ports (AV etc.); within a kind by port number, HDMI 1, 2, 3
        inputs.sort((a, b) -> rank(a.getType()) != rank(b.getType())
                ? Integer.compare(rank(a.getType()), rank(b.getType()))
                : Integer.compare(portNumber(label(context, a)), portNumber(label(context, b))));

        List<Entry> out = new ArrayList<>();
        for (TvInputInfo info : inputs) {
            String label = label(context, info);
            // Glass shows the input itself (HdmiActivity): Fire OS 8.1.8.6 no longer opens it for other apps
            Intent intent = new Intent(context, HdmiActivity.class).putExtra(HdmiActivity.EXTRA_INPUT_ID, info.getId());
            out.add(new Entry(label, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        }

        Intent liveTv = liveTvIntent(context);
        if (liveTv != null) out.add(new Entry(context.getString(R.string.live_tv), liveTv));

        // A USB stick or disk plugged in: Fire OS's own list of USB devices (open, eject, format)
        if (usbPlugged(context)) {
            Intent usb = new Intent(USB_DEVICES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (usb.resolveActivity(context.getPackageManager()) != null) {
                out.add(new Entry(context.getString(R.string.input_usb), usb));
            }
        }

        if (out.isEmpty()) out.add(new Entry(context.getString(R.string.no_inputs), null));
        return out;
    }

    /**
     * Fire TV Edition's Live TV has no launcher entry; its antenna icon activity tunes the DTT
     * channels. Explicit components resolve even though package visibility hides the app.
     */
    static Intent liveTvIntent(Context context) {
        for (String c : context.getResources().getStringArray(R.array.live_tv_components)) {
            ComponentName cn = ComponentName.unflattenFromString(c);
            if (cn == null) continue;
            Intent intent = new Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.getPackageManager().getActivityInfo(cn, 0);
                return intent;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static final String USB_DEVICES = "com.amazon.tv.inputpreference.usb.action.LIST_DEVICES";

    private static boolean usbPlugged(Context context) {
        android.os.storage.StorageManager sm = context.getSystemService(android.os.storage.StorageManager.class);
        if (sm == null) return false;
        for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
            if (v.isRemovable() && android.os.Environment.MEDIA_MOUNTED.equals(v.getState())) return true;
        }
        return false;
    }

    /** The name the TV gives the port (or the user's own); the analog video port is called AV, as on its socket. */
    private static String label(Context context, TvInputInfo info) {
        if (info.getType() == TvInputInfo.TYPE_COMPOSITE && TextUtils.isEmpty(info.loadCustomLabel(context))) {
            return context.getString(R.string.input_av);
        }
        CharSequence label = info.loadCustomLabel(context);
        if (TextUtils.isEmpty(label)) label = info.loadLabel(context);
        return String.valueOf(label);
    }

    /** The first number in a port's name ("HDMI 2" → 2); names without one go last. */
    private static int portNumber(String label) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(label);
        return m.find() ? Integer.parseInt(m.group()) : Integer.MAX_VALUE;
    }

    /** Sort order for physical input types; -1 for tuners and virtual inputs (app channels, ARC audio). */
    private static int rank(int type) {
        switch (type) {
            case TvInputInfo.TYPE_HDMI: return 0;
            case TvInputInfo.TYPE_DISPLAY_PORT: return 1;
            case TvInputInfo.TYPE_DVI: return 2;
            case TvInputInfo.TYPE_COMPONENT: return 3;
            case TvInputInfo.TYPE_COMPOSITE: return 4;
            case TvInputInfo.TYPE_SVIDEO: return 5;
            case TvInputInfo.TYPE_SCART: return 6;
            case TvInputInfo.TYPE_VGA: return 7;
            default: return -1;
        }
    }

    private InputsMenu() {}
}
