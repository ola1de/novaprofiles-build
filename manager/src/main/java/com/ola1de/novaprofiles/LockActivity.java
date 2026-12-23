package com.ola1de.novaprofiles;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.drawable.Drawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.TranslateAnimation;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Full-screen App Lock gate (v0.7): locked app's icon + name, PIN pad
 * with dots and wrong-PIN shake, fingerprint/face via framework
 * BiometricPrompt. On unlock the LOCKED APP itself is brought to the
 * front — never the NovaProfiles list. Back goes Home.
 */
public class LockActivity extends Activity {

    private String pkg = "";
    private boolean testMode;
    private Ui ui;
    private final StringBuilder entered = new StringBuilder();
    private LinearLayout dotsRow;
    private TextView status;
    private boolean done;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        pkg = getIntent() != null
                ? getIntent().getStringExtra("pkg") : "";
        if (pkg == null) pkg = "";
        testMode = getIntent() != null
                && getIntent().getBooleanExtra("test", false);
        AppLock.gateOpenFor = pkg;
        // No recents thumbnail / screenshot of the gate, ever.
        getWindow().addFlags(android.view.WindowManager.LayoutParams
                .FLAG_SECURE);
        // Predictive-back gesture consumed by the same handler.
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher
                            .PRIORITY_OVERLAY,
                    this::abandonToHome);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(ui.bg);
        int pad = Ui.dp(this, 28);
        root.setPadding(pad, Ui.dp(this, 48), pad, pad);

        String label = pkg;
        Drawable icon = null;
        try {
            ApplicationInfo ai = getPackageManager()
                    .getApplicationInfo(pkg, 0);
            label = getPackageManager()
                    .getApplicationLabel(ai).toString();
            icon = getPackageManager().getApplicationIcon(ai);
        } catch (Exception ignored) {
        }
        if (icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            root.addView(iv, new LinearLayout.LayoutParams(
                    Ui.dp(this, 84), Ui.dp(this, 84)));
        } else {
            TextView lock = ui.text(this, "🔒", 54, ui.ink, false);
            lock.setGravity(Gravity.CENTER);
            root.addView(lock);
        }
        TextView title = ui.text(this, label, 26, ui.ink, true);
        title.setGravity(Gravity.CENTER);
        root.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 16, this));
        TextView sub = ui.text(this, testMode
                ? "Test lock — unlock to return to NovaProfiles."
                : "Locked by NovaProfiles. Unlock to open " + label + ".",
                14, ui.muted, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));

        dotsRow = Ui.row(this);
        dotsRow.setGravity(Gravity.CENTER);
        root.addView(dotsRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 26, this));
        renderDots();

        status = ui.text(this, AppLock.hasPin(this)
                ? "Enter your PIN" : "Use fingerprint / face",
                14, ui.muted, false);
        status.setGravity(Gravity.CENTER);
        root.addView(status, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));

        if (AppLock.hasPin(this)) {
            root.addView(pinPad(), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 18, this));
        }

        TextView bio = ui.pill(this, "Use fingerprint / face", false);
        bio.setOnClickListener(v -> promptBiometric());
        root.addView(bio, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 20, this));

        setContentView(root);
        promptBiometric();
    }

    private void renderDots() {
        dotsRow.removeAllViews();
        int count = Math.max(4, entered.length());
        for (int i = 0; i < count; i++) {
            TextView dot = ui.text(this, "●", 18,
                    i < entered.length() ? ui.blue : ui.line, false);
            dot.setPadding(Ui.dp(this, 7), 0, Ui.dp(this, 7), 0);
            dotsRow.addView(dot);
        }
    }

    private LinearLayout pinPad() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setGravity(Gravity.CENTER_HORIZONTAL);
        String[][] rows = {
                {"1", "2", "3"}, {"4", "5", "6"},
                {"7", "8", "9"}, {"", "0", "⌫"}};
        for (String[] rowKeys : rows) {
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.CENTER);
            for (String key : rowKeys) {
                TextView b = ui.text(this, key, 26, ui.ink, true);
                b.setGravity(Gravity.CENTER);
                int size = Ui.dp(this, 72);
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(size, size);
                lp.setMargins(Ui.dp(this, 8), Ui.dp(this, 6),
                        Ui.dp(this, 8), Ui.dp(this, 6));
                if (!key.isEmpty()) {
                    b.setBackground(ui.ripple(ui.chip, 999, this));
                    b.setClickable(true);
                    b.setFocusable(true);
                    Ui.pressScale(b);
                    b.setOnClickListener(v -> onKey(key));
                }
                row.addView(b, lp);
            }
            pad.addView(row);
        }
        return pad;
    }

    private void onKey(String key) {
        if (done) return;
        if ("⌫".equals(key)) {
            if (entered.length() > 0) {
                entered.deleteCharAt(entered.length() - 1);
            }
            renderDots();
            return;
        }
        if (entered.length() >= 8) return;
        entered.append(key);
        renderDots();
        if (entered.length() >= 4
                && AppLock.checkPin(this, entered.toString())) {
            success();
        } else if (entered.length() >= 8) {
            wrongPin();
        } else if (entered.length() >= 4) {
            // PIN may be 4-8 digits; give a beat, then judge 4-7 too
            // only when entry stops growing is unknowable — judge at
            // 4 if wrong after short delay unless more digits come.
            final String snapshot = entered.toString();
            dotsRow.postDelayed(() -> {
                if (!done && entered.toString().equals(snapshot)
                        && !AppLock.checkPin(this, snapshot)) {
                    wrongPin();
                }
            }, 900);
        }
    }

    private void wrongPin() {
        entered.setLength(0);
        renderDots();
        status.setText("Wrong PIN — try again");
        status.setTextColor(ui.red);
        TranslateAnimation shake =
                new TranslateAnimation(-18, 18, 0, 0);
        shake.setDuration(60);
        shake.setRepeatCount(5);
        shake.setRepeatMode(TranslateAnimation.REVERSE);
        dotsRow.startAnimation(shake);
    }

    private void promptBiometric() {
        if (done || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        BiometricManager bm = getSystemService(BiometricManager.class);
        if (bm == null || bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK)
                != BiometricManager.BIOMETRIC_SUCCESS) {
            if (!AppLock.hasPin(this)) {
                status.setText("No PIN set and no fingerprint/face "
                        + "available. Set a PIN in NovaProfiles → Lock.");
            }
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
        if (done) return;
        done = true;
        AppLock.markUnlocked(pkg);
        AppLock.gateOpenFor = "";
        AppLock.hideCover();
        if (testMode || pkg.equals(getPackageName())) {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
            return;
        }
        // Bring the locked app itself to the front.
        Intent launch = getPackageManager()
                .getLaunchIntentForPackage(pkg);
        if (launch != null) {
            // Existing task to front, state intact — never
            // NovaProfiles, never reset to the app's home tab.
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                startActivity(launch);
            } catch (Exception e) {
                Toast.makeText(this,
                        "Unlocked, but couldn't open the app.",
                        Toast.LENGTH_LONG).show();
            }
        }
        overridePendingTransition(0, 0);
        finish();
    }

    /** Back/Home/recents abandon: session invalidated, go Home,
     *  locked app task stays covered behind a fresh gate. */
    private void abandonToHome() {
        if (done) return;
        done = true;
        AppLock.gateAbandoned(pkg);
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(home); } catch (Exception ignored) {}
        overridePendingTransition(0, 0);
        finishAndRemoveTask();
    }

    @Override
    protected void onUserLeaveHint() {
        // Home gesture / recents / notification shade exit.
        super.onUserLeaveHint();
        if (!done) abandonToHome();
    }

    @Override
    public void onMultiWindowModeChanged(boolean inMultiWindow) {
        super.onMultiWindowModeChanged(inMultiWindow);
        // Split-screen/pop-up must not expose the locked app beside
        // the gate: abandon to Home, re-gate on re-entry.
        if (inMultiWindow && !done) abandonToHome();
    }

    @Override
    protected void onDestroy() {
        if (pkg.equals(AppLock.gateOpenFor)) AppLock.gateOpenFor = "";
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Never fall through into the locked app.
        abandonToHome();
    }
}
