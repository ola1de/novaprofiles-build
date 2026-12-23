package com.ola1de.novaprofiles;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.List;

/**
 * After reboot: restart the App Lock watcher, and (v0.9.1) return
 * to the profile the user last switched to. Android always boots
 * to Owner; once Owner is unlocked we start the engine (built-in
 * pairing retained, or external Shizuku if already running) and
 * switch back. If the engine can't start by itself, one
 * notification tap does it. Switching back to Owner clears the
 * record (ACTION_RETURNED_TO_OWNER, sent via shell from inside
 * the demo profile whose prefs are separate).
 */
public class BootReceiver extends BroadcastReceiver {

    private static boolean returning;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (ProfileSwitcher.ACTION_RETURNED_TO_OWNER.equals(action)) {
            if (ProfileSwitcher.currentUserId() == 0) {
                ProfileSwitcher.clearRebootProfile(context);
            }
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.USER_UNLOCKED".equals(action)
                && !Intent.ACTION_USER_PRESENT.equals(action)) {
            return;
        }
        if (!AppLock.locked(context).isEmpty()) {
            try {
                LockService.start(context);
            } catch (Exception ignored) {
            }
        }
        maybeReturnToProfile(context);
    }

    private void maybeReturnToProfile(Context context) {
        final Context app = context.getApplicationContext();
        if (ProfileSwitcher.currentUserId() != 0) return;
        if (!ProfileSwitcher.stayAfterReboot(app)) return;
        final int id = ProfileSwitcher.rebootProfileId(app);
        if (id <= 0 || CreationProbe.isProtectedId(id)) return;
        synchronized (BootReceiver.class) {
            if (returning) return;
            returning = true;
        }
        if (ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission()) {
            switchBack(app, id);
        } else if (EngineSetup.isPaired()) {
            EngineSetup.startEngine(app, new EngineSetup.Callback() {
                @Override public void onProgress(String message) {
                }

                @Override public void onDone(boolean success,
                        String message) {
                    if (success) {
                        switchBack(app, id);
                    } else {
                        synchronized (BootReceiver.class) {
                            returning = false;
                        }
                        notifyReturn(app, id);
                    }
                }
            });
        } else {
            synchronized (BootReceiver.class) {
                returning = false;
            }
            notifyReturn(app, id);
        }
    }

    private void switchBack(final Context app, final int id) {
        new Thread(() -> {
            try {
                List<ProfileSwitcher.Profile> found =
                        ProfileSwitcher.discover(app);
                ProfileSwitcher.Profile target = found == null ? null
                        : ProfileSwitcher.find(found, id);
                if (target == null || !target.isDemo()) {
                    // Profile deleted since: forget it, stay Owner.
                    ProfileSwitcher.clearRebootProfile(app);
                    return;
                }
                String error = ProfileSwitcher.switchNow(app, target);
                if (error != null) notifyReturn(app, id);
            } catch (Exception e) {
                notifyReturn(app, id);
            } finally {
                synchronized (BootReceiver.class) {
                    returning = false;
                }
            }
        }).start();
    }

    private void notifyReturn(Context app, int id) {
        try {
            String name = ProfileSwitcher.rebootProfileName(app);
            if (name.isEmpty()) name = "your profile";
            NotificationManager nm = (NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.createNotificationChannel(new NotificationChannel(
                    "profile_return", "Return to profile",
                    NotificationManager.IMPORTANCE_HIGH));
            Intent open = new Intent(app, MainActivity.class);
            open.putExtra("return_profile_id", id);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(app, 9101,
                    open, PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(app,
                    "profile_return")
                    .setSmallIcon(android.R.drawable
                            .stat_sys_download_done)
                    .setContentTitle("Return to " + name)
                    .setContentText("You were in " + name
                            + " before the restart. Tap to go back.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(9101, n);
        } catch (Exception ignored) {
        }
    }
}
