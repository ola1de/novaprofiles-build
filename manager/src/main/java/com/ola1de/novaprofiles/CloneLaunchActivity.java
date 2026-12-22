package com.ola1de.novaprofiles;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/** Pinned-shortcut target: opens the named clone in Clone Space. */
public class CloneLaunchActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String pkg = getIntent() != null
                ? getIntent().getStringExtra(CloneApps.EXTRA_PKG) : null;
        boolean ok = pkg != null && CloneApps.openClone(this, pkg);
        if (!ok) {
            Toast.makeText(this,
                    "Clone not found. Open NovaProfiles → More → Clone Apps.",
                    Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
