package com.ola1de.novaprofiles;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.PersistableBundle;

/** Provisioning-mode answer: managed profile only, never full device. */
public class GetProvisioningModeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent result = new Intent();
        result.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE,
                DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE);
        PersistableBundle extras = null;
        try {
            extras = getIntent().getParcelableExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE);
        } catch (Exception ignored) {}
        if (extras == null) {
            extras = new PersistableBundle();
            extras.putString(CloneApps.EXTRA_TOKEN, CloneApps.ensureToken(this));
        }
        result.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE,
                extras);
        setResult(RESULT_OK, result);
        finish();
    }
}
