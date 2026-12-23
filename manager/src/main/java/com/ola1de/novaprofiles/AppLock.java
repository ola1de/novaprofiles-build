package com.ola1de.novaprofiles;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Process;
import android.provider.Settings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * App Lock state: locked packages, PIN (salted SHA-256, never plain),
 * relock mode, unlocked-session timestamps. Enforcement lives in
 * LockService (Usage Access foreground detection) + LockActivity
 * (biometric/PIN gate).
 *
 * Honest limit: force-stopping or uninstalling NovaProfiles defeats
 * App Lock unless the optional device-admin anti-uninstall is on.
 */
final class AppLock {

    static final int RELOCK_IMMEDIATE = 0;
    static final int RELOCK_1MIN = 1;
    static final int RELOCK_SCREEN_OFF = 2;

    private static final String PREFS = "applock";
    static final Map<String, Long> unlockedAt = new HashMap<>();
    static volatile String lastForeground = "";
    /** Package whose lock gate is currently on screen, if any. */
    static volatile String gateOpenFor = "";

    private AppLock() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Set<String> locked(Context c) {
        return new HashSet<>(prefs(c).getStringSet("locked", new HashSet<>()));
    }

    static boolean isLocked(Context c, String pkg) {
        return locked(c).contains(pkg);
    }

    static void setLocked(Context c, String pkg, boolean lock) {
        Set<String> s = locked(c);
        if (lock) s.add(pkg); else s.remove(pkg);
        prefs(c).edit().putStringSet("locked", s).apply();
        if (!lock) unlockedAt.remove(pkg);
    }

    static int relockMode(Context c) {
        return prefs(c).getInt("relock", RELOCK_IMMEDIATE);
    }

    static void setRelockMode(Context c, int mode) {
        prefs(c).edit().putInt("relock", mode).apply();
    }

    static boolean hasPin(Context c) {
        return prefs(c).contains("pin_hash");
    }

    static void setPin(Context c, String pin) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        prefs(c).edit()
                .putString("pin_salt", hex(salt))
                .putString("pin_hash", hash(salt, pin))
                .apply();
    }

    static boolean checkPin(Context c, String pin) {
        String saltHex = prefs(c).getString("pin_salt", null);
        String expected = prefs(c).getString("pin_hash", null);
        if (saltHex == null || expected == null) return false;
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                hash(unhex(saltHex), pin).getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(byte[] salt, String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            // Stretch a little; PINs are short.
            byte[] d = md.digest(pin.getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 4096; i++) {
                md.reset();
                md.update(salt);
                d = md.digest(d);
            }
            return hex(d);
        } catch (Exception e) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** When each unlocked app was left (for 1-minute relock). */
    static final Map<String, Long> leftAt = new HashMap<>();

    static boolean needsUnlock(Context c, String pkg) {
        if (!isLocked(c, pkg)) return false;
        if (!unlockedAt.containsKey(pkg)) return true;
        switch (relockMode(c)) {
            case RELOCK_1MIN: {
                Long left = leftAt.get(pkg);
                return left != null
                        && System.currentTimeMillis() - left > 60_000;
            }
            case RELOCK_SCREEN_OFF:
                return false; // cleared by screen-off receiver
            default: // immediate: session ends when app is left,
                     // handled in onForeground
                return false;
        }
    }

    /**
     * Central foreground tracker shared by the accessibility watcher
     * (primary) and the Usage Access poll (fallback). Leaving an
     * unlocked app ends its session per the relock mode. System UI,
     * launchers' transient surfaces and our own gate do not count as
     * leaving; going Home does (launcher package differs).
     */
    static void onForeground(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if (pkg.equals("com.android.systemui")) return;
        // The lock gate itself (our package) is not "leaving" the
        // locked app — otherwise unlock would relock instantly.
        if (pkg.equals(c.getPackageName()) && !gateOpenFor.isEmpty()) {
            return;
        }
        String prev = lastForeground;
        if (pkg.equals(prev)) return;
        lastForeground = pkg;
        if (prev == null || prev.isEmpty() || prev.equals(pkg)) return;
        if (!unlockedAt.containsKey(prev)) return;
        switch (relockMode(c)) {
            case RELOCK_1MIN:
                leftAt.put(prev, System.currentTimeMillis());
                break;
            case RELOCK_SCREEN_OFF:
                break;
            default:
                unlockedAt.remove(prev);
                leftAt.remove(prev);
                break;
        }
    }

    static void markUnlocked(String pkg) {
        unlockedAt.put(pkg, System.currentTimeMillis());
        leftAt.remove(pkg);
        lastForeground = pkg;
    }

    static void relockAll() {
        unlockedAt.clear();
        leftAt.clear();
        lastForeground = "";
    }

    /**
     * Gate abandoned without unlocking (Back/Home/recents swipe):
     * session for that app is invalidated and foreground memory
     * cleared, so re-entry via Recents/launcher/notification
     * re-gates instantly. (v0.7.1 Back/Home bypass fix.)
     */
    static void gateAbandoned(String pkg) {
        unlockedAt.remove(pkg);
        leftAt.remove(pkg);
        if (pkg.equals(gateOpenFor)) gateOpenFor = "";
        lastForeground = "";
        hideCover();
    }

    /** Protect Settings (accessibility/app-info pages) while any
     *  app is locked and a PIN exists — top-lock behaviour. */
    static boolean sessionActive(String pkg) {
        return unlockedAt.containsKey(pkg);
    }

    static boolean protectSettings(Context c) {
        return prefs(c).getBoolean("protect_settings", true)
                && hasPin(c) && !locked(c).isEmpty();
    }

    // ---- instant overlay cover (race / split-screen seal) ----
    private static android.view.View coverView;
    private static android.view.WindowManager coverWm;

    /** Full-screen opaque cover shown the instant a locked app
     *  foregrounds, before the gate activity draws. Blocks touches
     *  and hides content in split-screen/pop-up too. */
    static void showCover(Context c) {
        try {
            if (!Settings.canDrawOverlays(c) || coverView != null) return;
            android.widget.TextView v = new android.widget.TextView(c);
            v.setText("🔒");
            v.setTextSize(54);
            v.setGravity(android.view.Gravity.CENTER);
            v.setBackgroundColor(0xFF14101F);
            v.setTextColor(0xFFFFFFFF);
            android.view.WindowManager.LayoutParams lp =
                    new android.view.WindowManager.LayoutParams(
                            android.view.WindowManager.LayoutParams
                                    .MATCH_PARENT,
                            android.view.WindowManager.LayoutParams
                                    .MATCH_PARENT,
                            android.view.WindowManager.LayoutParams
                                    .TYPE_APPLICATION_OVERLAY,
                            android.view.WindowManager.LayoutParams
                                    .FLAG_LAYOUT_IN_SCREEN,
                            android.graphics.PixelFormat.OPAQUE);
            coverWm = (android.view.WindowManager)
                    c.getSystemService(Context.WINDOW_SERVICE);
            coverWm.addView(v, lp);
            coverView = v;
        } catch (Exception ignored) {
            coverView = null;
        }
    }

    static void hideCover() {
        try {
            if (coverView != null && coverWm != null) {
                coverWm.removeView(coverView);
            }
        } catch (Exception ignored) {
        }
        coverView = null;
        coverWm = null;
    }

    static boolean hasAccessibility(Context c) {
        return LockAccessibilityService.isEnabled();
    }

    static void openAccessibilitySettings(Context c) {
        Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (Exception e) {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    // ---------- system permission helpers ----------

    static boolean hasUsageAccess(Context c) {
        AppOpsManager ops = (AppOpsManager)
                c.getSystemService(Context.APP_OPS_SERVICE);
        if (ops == null) return false;
        int mode = ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), c.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    static void openUsageAccessSettings(Context c) {
        Intent i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (Exception e) {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    static boolean hasOverlay(Context c) {
        return Settings.canDrawOverlays(c);
    }

    static void openOverlaySettings(Context c) {
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + c.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (Exception ignored) {
        }
    }
}
