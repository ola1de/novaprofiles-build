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

    static boolean needsUnlock(Context c, String pkg) {
        if (!isLocked(c, pkg)) return false;
        Long at = unlockedAt.get(pkg);
        if (at == null) return true;
        switch (relockMode(c)) {
            case RELOCK_1MIN:
                return System.currentTimeMillis() - at > 60_000;
            case RELOCK_SCREEN_OFF:
                return false; // cleared by screen-off receiver
            default: // immediate: only while it stayed foreground
                return !pkg.equals(lastForeground);
        }
    }

    static void markUnlocked(String pkg) {
        unlockedAt.put(pkg, System.currentTimeMillis());
        lastForeground = pkg;
    }

    static void relockAll() {
        unlockedAt.clear();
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
