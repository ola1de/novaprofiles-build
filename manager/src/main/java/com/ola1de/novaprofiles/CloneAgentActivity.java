package com.ola1de.novaprofiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;

/**
 * NovaProfiles' own agent INSIDE Clone Space (v0.9). The component
 * is disabled in Owner and enabled inside the profile by
 * CloneApps.ensureProfileSetup when NovaProfiles is profile owner
 * (fresh provisioning or takeover from NovaClone). Requests arrive
 * cross-profile from Owner NovaProfiles and are token-checked; no
 * separate NovaClone app is involved.
 */
public class CloneAgentActivity extends Activity {

    private String pkg;
    private String label;
    private String action;
    private ArrayList<String> apkPaths;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null || !CloneApps.insideSpace(this)) {
            finish();
            return;
        }
        CloneApps.ensureProfileSetup(this, null);
        action = intent.getAction();
        pkg = intent.getStringExtra(CloneApps.EXTRA_PKG);
        label = intent.getStringExtra("label");
        if (label == null) label = pkg;
        apkPaths = intent.getStringArrayListExtra("apk_paths");
        if (!CloneApps.checkTokenHere(this, intent)) {
            Toast.makeText(this,
                    "NovaProfiles: request not recognised.",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (CloneApps.ACTION_PING_OWNER.equals(action)) {
            // Prove ownership back to Owner NovaProfiles.
            try {
                Intent back = new Intent(
                        CloneApps.ACTION_OWNER_VERIFIED);
                back.setPackage(getPackageName());
                back.addCategory(Intent.CATEGORY_DEFAULT);
                back.putExtra(CloneApps.EXTRA_TOKEN,
                        intent.getStringExtra(CloneApps.EXTRA_TOKEN));
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(back);
            } catch (Exception ignored) {
            }
            Toast.makeText(this,
                    "NovaProfiles owns Clone Space ✓",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (pkg == null) {
            finish();
            return;
        }
        if (CloneApps.ACTION_SELF_CLONE.equals(action)) {
            doClone();
        } else if (CloneApps.ACTION_SELF_REMOVE.equals(action)) {
            doRemove();
        } else {
            finish();
        }
    }

    private void doClone() {
        final AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle("Cloning " + label + "…")
                .setMessage("NovaProfiles is installing the clone "
                        + "inside Clone Space as profile owner. If "
                        + "Android asks Allow, tap it — one tap, "
                        + "here inside Clone Space. Back leaves "
                        + "this screen; the clone may still finish "
                        + "in the background.")
                .setCancelable(true)
                .setOnCancelListener(d -> finish())
                .show();
        new Thread(() -> {
            final StringBuilder log = new StringBuilder();
            final boolean ok = CloneApps.cloneHereDetailed(
                    CloneAgentActivity.this, pkg, apkPaths, log);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                progress.dismiss();
                boolean installed =
                        CloneApps.isInstalledHere(this, pkg);
                if (ok && installed) {
                    new AlertDialog.Builder(this)
                            .setTitle(label + " cloned ✓")
                            .setMessage("The clone lives in Clone "
                                    + "Space with its own account "
                                    + "and data, badged in your "
                                    + "app drawer.")
                            .setPositiveButton("Open clone",
                                    (d, w) -> {
                                        CloneApps.launchHere(this,
                                                pkg);
                                        finish();
                                    })
                            .setNegativeButton("Done",
                                    (d, w) -> finish())
                            .show();
                } else if (ok) {
                    Toast.makeText(this,
                            "Clone install started — tap Allow "
                                    + "if Android asks.",
                            Toast.LENGTH_LONG).show();
                    finish();
                } else {
                    new AlertDialog.Builder(this)
                            .setTitle("Could not clone " + label)
                            .setMessage("Android refused every "
                                    + "profile-owner route. Some "
                                    + "apps block second spaces; "
                                    + "those are labelled, never "
                                    + "bypassed.\n\n" + log)
                            .setPositiveButton("Copy log",
                                    (d, w) -> {
                                        ClipboardManager cm =
                                                (ClipboardManager)
                                                getSystemService(Context
                                                        .CLIPBOARD_SERVICE);
                                        if (cm != null) {
                                            cm.setPrimaryClip(ClipData
                                                    .newPlainText(
                                                            "Clone log",
                                                            log.toString()));
                                        }
                                        Toast.makeText(this,
                                                "Clone log copied",
                                                Toast.LENGTH_SHORT)
                                                .show();
                                        finish();
                                    })
                            .setNegativeButton("Close",
                                    (d, w) -> finish())
                            .show();
                }
            });
        }).start();
    }

    private void doRemove() {
        new AlertDialog.Builder(this)
                .setTitle("Remove " + label + " clone?")
                .setMessage("The clone and everything inside it — "
                        + "its account, chats and files in Clone "
                        + "Space — will be deleted. Your original "
                        + label + " is not touched.")
                .setPositiveButton("Remove clone", (d, w) -> {
                    String error =
                            CloneApps.removeCloneHere(this, pkg);
                    Toast.makeText(this,
                            error == null
                                    ? label + " clone removed."
                                    : error,
                            Toast.LENGTH_LONG).show();
                    finish();
                })
                .setNegativeButton("Keep", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }
}
