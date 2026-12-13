package com.ivantrj.glasslauncher;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/**
 * Does nothing itself. The Home service (its own ":homekey" process, which Fire OS keeps as
 * visible) binds to it, so the Glass screen's process is ranked with that client instead of as a
 * cached app: Fire OS stops dropping it under every 4K stream, and Home comes back at once instead
 * of after a 3-6 s cold start. The price is Glass staying in RAM, like the Amazon home does.
 */
public class KeepAliveService extends Service {
    private final IBinder binder = new Binder();

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }
}
