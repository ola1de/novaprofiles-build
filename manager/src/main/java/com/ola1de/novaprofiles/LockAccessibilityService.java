package com.ola1de.novaprofiles;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/**
 * App Lock primary watcher (v0.7): instant foreground detection via
 * window-state-changed events, like top app locks. The Usage Access
 * poll in LockService remains as fallback if this is not enabled.
 * Only the foreground package name is read — no window content.
 */
public class LockAccessibilityService extends AccessibilityService {

    private static volatile LockAccessibilityService instance;

    static boolean isEnabled() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        if (!AppLock.locked(this).isEmpty()) {
            try {
                LockService.start(this);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null
                || event.getEventType()
                        != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        CharSequence clsCs = event.getClassName();
        String cls = clsCs == null ? "" : clsCs.toString();
        // Our own lock gate is not "leaving" the locked app.
        if (pkg.equals(getPackageName())
                && cls.contains("LockActivity")) {
            return;
        }
        // Settings protection: accessibility/app-info pages are the
        // classic disable-the-lock route.
        boolean settingsGate = pkg.equals("com.android.settings")
                && !AppLock.sessionActive(pkg)
                && AppLock.protectSettings(this)
                && (cls.toLowerCase(java.util.Locale.US)
                        .contains("accessib")
                        || cls.toLowerCase(java.util.Locale.US)
                                .contains("appinfo")
                        || cls.toLowerCase(java.util.Locale.US)
                                .contains("installedapp"));
        AppLock.onForeground(this, pkg);
        if (!settingsGate && !AppLock.needsUnlock(this, pkg)) {
            if (!pkg.equals(AppLock.gateOpenFor)) AppLock.hideCover();
            return;
        }
        if (pkg.equals(AppLock.gateOpenFor)) return;
        // NO debounce: the old 2.5s gateFor window was the
        // Home -> Recents quick re-entry bypass.
        AppLock.showCover(this);
        Intent i = new Intent(this, LockActivity.class);
        i.putExtra("pkg", pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }
}
