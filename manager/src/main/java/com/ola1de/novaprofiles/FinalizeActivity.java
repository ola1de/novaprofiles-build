package com.ola1de.novaprofiles;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** ACTION_PROVISIONING_SUCCESSFUL handler inside Clone Space. */
public class FinalizeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            CloneApps.ensureProfileSetup(this,
                    CloneApps.tokenFromIntent(getIntent()));
        } catch (Exception ignored) {}
        try {
            Intent main = new Intent(this, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(main);
        } catch (Exception ignored) {}
        setResult(RESULT_OK, new Intent());
        finish();
    }
}
