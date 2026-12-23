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
    private String gateFor = "";
    private long gateAt;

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
        AppLock.onForeground(this, pkg);
        if (!AppLock.needsUnlock(this, pkg)) return;
        long now = System.currentTimeMillis();
        if (pkg.equals(gateFor) && now - gateAt < 2500) return;
        gateFor = pkg;
        gateAt = now;
        Intent i = new Intent(this, LockActivity.class);
        i.putExtra("pkg", pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }
}
