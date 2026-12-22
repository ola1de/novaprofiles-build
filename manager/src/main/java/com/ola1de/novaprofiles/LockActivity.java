package com.ola1de.novaprofiles;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import moe.shizuku.manager.R;

/**
 * Full-screen App Lock gate: fingerprint/face first (framework
 * BiometricPrompt), PIN pad fallback. Back goes Home, never into the
 * locked app.
 */
public class LockActivity extends Activity {

    private String pkg = "";
    private Ui ui;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        pkg = getIntent() != null
                ? getIntent().getStringExtra("pkg") : "";
        if (pkg == null) pkg = "";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(ui.bg);
        int pad = Ui.dp(this, 28);
        root.setPadding(pad, pad, pad, pad);

        TextView lock = ui.text(this, "🔒", 54, ui.ink, false);
        lock.setGravity(Gravity.CENTER);
        root.addView(lock);
        String label = pkg;
        try {
            ApplicationInfo ai = getPackageManager()
                    .getApplicationInfo(pkg, 0);
            label = getPackageManager().getApplicationLabel(ai).toString();
        } catch (Exception ignored) {
        }
        TextView title = ui.text(this, label + " is locked", 24, ui.ink, true);
        title.setGravity(Gravity.CENTER);
        root.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        TextView sub = ui.text(this,
                "Unlock with fingerprint/face or your NovaProfiles PIN.",
                14, ui.muted, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));

        if (AppLock.hasPin(this)) {
            final EditText pin = new EditText(this);
            pin.setHint("PIN");
            pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            pin.setGravity(Gravity.CENTER);
            root.addView(pin, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 22, this));
            TextView unlock = ui.pill(this, "Unlock with PIN", true);
            unlock.setOnClickListener(v -> {
                if (AppLock.checkPin(this, pin.getText().toString())) {
                    success();
                } else {
                    Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT)
                            .show();
                    pin.setText("");
                }
            });
            root.addView(unlock, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        }

        TextView bio = ui.pill(this, "Use fingerprint / face", false);
        bio.setOnClickListener(v -> promptBiometric());
        root.addView(bio, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));

        setContentView(root);
        promptBiometric();
    }

    private void promptBiometric() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        BiometricManager bm = getSystemService(BiometricManager.class);
        if (bm == null || bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK)
                != BiometricManager.BIOMETRIC_SUCCESS) {
            return;
        }
        BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                .setTitle("Unlock app")
                .setSubtitle("NovaProfiles App Lock")
                .setNegativeButton("Use PIN", getMainExecutor(),
                        (d, w) -> { })
                .build();
        prompt.authenticate(new CancellationSignal(), getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(
                            BiometricPrompt.AuthenticationResult result) {
                        success();
                    }
                });
    }

    private void success() {
        AppLock.markUnlocked(pkg);
        finish();
    }

    @Override
    public void onBackPressed() {
        // Never fall through into the locked app.
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(home);
        finish();
    }
}
