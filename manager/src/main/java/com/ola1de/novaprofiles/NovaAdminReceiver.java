package com.ola1de.novaprofiles;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

/**
 * NovaProfiles device-admin / profile-owner receiver.
 * - App Lock anti-uninstall (optional, user-enabled): being an active
 *   device admin blocks casual uninstall of NovaProfiles.
 * - Clone Space provisioning (only when no managed profile exists yet):
 *   profile-owner setup inside the new space.
 * Removable any time in Settings → Device admin apps (or App Guard).
 */
public class NovaAdminReceiver extends DeviceAdminReceiver {

    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        CloneApps.ensureProfileSetup(context,
                CloneApps.tokenFromIntent(intent));
        try {
            Intent main = new Intent(context, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(main);
        } catch (Exception ignored) {
        }
    }

    /** Clone Space takeover from NovaClone completed (v0.9). */
    @Override
    public void onTransferOwnershipComplete(Context context,
                                            PersistableBundle bundle) {
        String token = bundle != null
                ? bundle.getString(CloneApps.EXTRA_TOKEN) : null;
        CloneApps.ensureProfileSetup(context, token);
        try {
            Intent main = new Intent(context, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(main);
        } catch (Exception ignored) {
        }
    }

    @Override
    public CharSequence onDisableRequested(Context context, Intent intent) {
        return "Turning this off removes App Lock's anti-uninstall "
                + "protection. If this is Clone Space, disabling also "
                + "removes the space and every clone inside it. Your "
                + "original apps are not touched.";
    }
}
