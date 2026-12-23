package com.ola1de.novaprofiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts the App Lock watcher after reboot if apps are locked. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                && !AppLock.locked(context).isEmpty()) {
            try {
                LockService.start(context);
            } catch (Exception ignored) {
            }
        }
    }
}
