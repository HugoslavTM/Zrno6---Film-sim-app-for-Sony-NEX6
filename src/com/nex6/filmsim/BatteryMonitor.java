package com.nex6.filmsim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.BatteryManager;

/** Monitors Android sticky ACTION_BATTERY_CHANGED broadcasts for live battery percentage. */
public class BatteryMonitor {
    public interface Listener {
        void onBatteryChanged(int percent, boolean charging);
    }

    private final Context context;
    private final Listener listener;
    private boolean registered = false;
    private int lastPercent = -1;
    private boolean lastCharging = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            handleIntent(intent);
        }
    };

    public BatteryMonitor(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void start() {
        if (registered) return;
        try {
            Intent sticky = context.registerReceiver(receiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            registered = true;
            if (sticky != null) {
                handleIntent(sticky);
            }
        } catch (Throwable ignored) {}
    }

    public void stop() {
        if (!registered) return;
        try {
            context.unregisterReceiver(receiver);
        } catch (Throwable ignored) {}
        registered = false;
    }

    public int getLastPercent() {
        return lastPercent;
    }

    public boolean isLastCharging() {
        return lastCharging;
    }

    private void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) return;
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);

        int pct = (level >= 0 && scale > 0 && level <= scale) ? (int) ((level * 100L) / scale) : -1;
        boolean chg = (status == BatteryManager.BATTERY_STATUS_CHARGING)
                || (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0);

        lastPercent = pct;
        lastCharging = chg;
        if (listener != null) {
            listener.onBatteryChanged(pct, chg);
        }
    }

    public static String formatText(int percent, boolean charging) {
        if (percent < 0) return "";
        return percent + (charging ? "%+" : "%");
    }

    private static final int COLOR_CHARGING = 0xFF8FBC8F;
    private static final int COLOR_CRITICAL = 0xFFFF6B5B;
    private static final int COLOR_LOW      = 0xFFE09F5A;
    private static final int COLOR_NORMAL   = 0xFFF3E9D2;

    public static int colorFor(int percent, boolean charging) {
        if (charging) return COLOR_CHARGING;
        if (percent >= 0 && percent <= 15) return COLOR_CRITICAL;
        if (percent >= 0 && percent <= 30) return COLOR_LOW;
        return COLOR_NORMAL;
    }
}
