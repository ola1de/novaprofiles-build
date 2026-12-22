package com.ola1de.novaprofiles;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Policy-compliance step inside the new Clone Space. */
public class PolicyComplianceActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            CloneApps.ensureProfileSetup(this,
                    CloneApps.tokenFromIntent(getIntent()));
        } catch (Exception ignored) {}
        setResult(RESULT_OK, new Intent());
        finish();
    }
}
