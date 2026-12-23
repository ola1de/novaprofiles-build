package com.ola1de.novaprofiles;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * App Lock enforcement: polls Usage Access for the foreground app and
 * puts LockActivity in front of locked apps until unlocked.
 */
public class LockService extends Service {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean running;
    private String gateShowingFor = "";

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                // Screen off ALWAYS relocks, every mode (v0.7.1).
                AppLock.relockAll();
                AppLock.hideCover();
            }
        }
    };

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                checkForeground();
            } catch (Exception ignored) {
            }
            handler.postDelayed(this, 500);
        }
    };

    static void start(Context c) {
        Intent i = new Intent(c, LockService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, LockService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(new NotificationChannel(
                    "applock", "App Lock",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Notification n = new Notification.Builder(this, "applock")
                .setContentTitle("App Lock is on")
                .setContentText("Locked apps ask for fingerprint or PIN.")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(7101, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(7101, n);
        }
        registerReceiver(screenOff,
                new IntentFilter(Intent.ACTION_SCREEN_OFF));
        running = true;
        handler.post(poll);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(poll);
        try {
            unregisterReceiver(screenOff);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void checkForeground() {
        if (AppLock.locked(this).isEmpty()) return;
        UsageStatsManager usm = (UsageStatsManager)
                getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return;
        long now = System.currentTimeMillis();
        UsageEvents events = usm.queryEvents(now - 10_000, now);
        UsageEvents.Event e = new UsageEvents.Event();
        String fg = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                fg = e.getPackageName();
            }
        }
        if (fg == null) return;
        // Accessibility watcher is primary; this poll is the fallback
        // and shares the same session/relock logic.
        if (!fg.equals(getPackageName())
                || AppLock.isLocked(this, getPackageName())) {
            AppLock.onForeground(this, fg);
        }
        if (AppLock.needsUnlock(this, fg)
                && !fg.equals(AppLock.gateOpenFor)) {
            // No re-gate delay window (Home/Recents bypass).
            AppLock.showCover(this);
            Intent i = new Intent(this, LockActivity.class);
            i.putExtra("pkg", fg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(i);
        }
        // Accessibility-off detection: warn in the ongoing
        // notification; Usage poll keeps enforcing meanwhile.
        if (!AppLock.hasAccessibility(this)
                && !AppLock.locked(this).isEmpty()) {
            NotificationManager nm =
                    getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(7101, new Notification.Builder(this, "applock")
                        .setContentTitle("⚠ App Lock watcher is off")
                        .setContentText("Accessibility was turned off. "
                                + "Tap to re-enable NovaProfiles App "
                                + "Lock.")
                        .setSmallIcon(android.R.drawable.ic_lock_lock)
                        .setOngoing(true)
                        .setContentIntent(android.app.PendingIntent
                                .getActivity(this, 71,
                                        new Intent(android.provider
                                                .Settings
                                                .ACTION_ACCESSIBILITY_SETTINGS)
                                                .addFlags(Intent
                                                        .FLAG_ACTIVITY_NEW_TASK),
                                        android.app.PendingIntent
                                                .FLAG_UPDATE_CURRENT
                                                | android.app.PendingIntent
                                                        .FLAG_IMMUTABLE))
                        .build());
            }
        }
    }
}
