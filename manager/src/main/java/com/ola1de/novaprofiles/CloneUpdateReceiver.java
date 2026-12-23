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
 * v0.9: when an original app updates and a same-profile clone of
 * it is now behind, post one notification pointing at Clone tab
 * ("Update all clones"). Clone Space clones update automatically
 * (same package) and never trigger this.
 */
public class CloneUpdateReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (intent == null || intent.getData() == null) return;
            String pkg = intent.getData().getSchemeSpecificPart();
            if (pkg == null
                    || pkg.equals(context.getPackageName())) return;
            List<SameProfileClone.CloneUpdate> updates =
                    SameProfileClone.updatesAvailable(context);
            SameProfileClone.CloneUpdate hit = null;
            for (SameProfileClone.CloneUpdate u : updates) {
                if (u.originalPkg.equals(pkg)) {
                    hit = u;
                    break;
                }
            }
            if (hit == null) return;
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(
                            Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.createNotificationChannel(new NotificationChannel(
                    "clone_updates", "Clone updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
            Intent open = new Intent(context, MainActivity.class);
            open.putExtra("open_page", "clone");
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(context,
                    pkg.hashCode(), open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(context,
                    "clone_updates")
                    .setSmallIcon(android.R.drawable
                            .stat_sys_download_done)
                    .setContentTitle(hit.label
                            + " clone update available")
                    .setContentText("The original updated. Tap to "
                            + "update the same-profile clone — its "
                            + "account and data stay.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(pkg.hashCode(), n);
        } catch (Exception ignored) {
        }
    }
}
