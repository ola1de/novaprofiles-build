package com.ola1de.novaprofiles;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.List;

/**
 * v0.5 one-click Quick Settings tile: tap = switch to the other profile
 * directly. Label shows the target ("Go to NovaTest" / "Go to Owner").
 * The app only opens when action is needed (Shizuku not running or
 * permission not granted yet) — then it continues automatically.
 */
public class ProfilesTileService extends TileService {

    @Override
    public void onStartListening() {
        updateTile();
    }

    private void updateTile() {
        Tile t = getQsTile();
        if (t == null) return;
        String target = ProfileSwitcher.toggleTargetName(this);
        t.setLabel(target == null ? "Switch profile" : "Go to " + target);
        if (Build.VERSION.SDK_INT >= 29) {
            t.setSubtitle("NovaProfiles");
        }
        t.setState(ProfileSwitcher.currentUserId() == 0
                ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.updateTile();
    }

    @Override
    public void onClick() {
        if (!ShizukuClient.pingBinder()
                || !ShizukuClient.checkSelfPermission()) {
            openAppToToggle();
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        Toast.makeText(this, "Switching profile…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<ProfileSwitcher.Profile> profiles =
                    ProfileSwitcher.discover(this);
            if (profiles == null) {
                profiles = ProfileSwitcher.knownProfiles(this);
            }
            ProfileSwitcher.Profile target =
                    ProfileSwitcher.toggleTarget(this, profiles);
            String error = target == null
                    ? "No second profile yet."
                    : ProfileSwitcher.switchNow(this, target);
            if (error != null) {
                final String msg = error;
                main.post(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    openAppToToggle();
                });
            }
        }).start();
    }

    private void openAppToToggle() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra(MainActivity.EXTRA_TOGGLE, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE
                            | PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
