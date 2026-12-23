package com.ola1de.novaprofiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** PackageInstaller result for same-profile clones (v0.8). */
public class CloneInstallReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(
                PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String label = intent.getStringExtra("label");
        if (label == null) label = "Clone";
        if (status
                == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(confirm);
            }
            return;
        }
        SameProfileClone.cleanup(context);
        SameProfileClone.onInstallResult(status);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context,
                    label + " clone installed in this profile 🎉",
                    Toast.LENGTH_LONG).show();
        } else {
            String msg = intent.getStringExtra(
                    PackageInstaller.EXTRA_STATUS_MESSAGE);
            Toast.makeText(context,
                    "Clone install refused: "
                            + (msg != null ? msg : "status " + status),
                    Toast.LENGTH_LONG).show();
        }
    }
}
