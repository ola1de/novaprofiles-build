package com.ola1de.novaprofiles;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clone Apps (v0.6): real-time clones without switching profiles.
 *
 * Clones live in the Clone Space managed profile (user 10 NovaClone on
 * this phone). Clone = `pm install-existing --user <space> <pkg>` via
 * the engine — instant, native speed, separate account/data, badged
 * icon, opens like a normal second app. The user never switches the
 * whole-phone profile. If no managed profile exists, one-tap setup
 * reuses NovaClone's proven provisioning flow (PersistableBundle
 * extras, handshake activities) with NovaProfiles as profile owner.
 *
 * No standalone repackaged clones and no virtual container: renaming a
 * package breaks its signature, Play services, updates and banking
 * checks, and virtual containers are the ones that crash and get
 * detected. The managed-profile clone is the honest smooth route.
 */
final class CloneApps {

    static final String EXTRA_PKG = "pkg";
    static final String EXTRA_TOKEN = "novaprofiles_clone_token";
    static final int REQ_PROVISION = 4101;
    private static final Pattern PKG_OK =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");
    private static final Pattern USER_LINE = Pattern.compile(
            "UserInfo\\{(\\d+):([^:]*):[0-9a-fA-F]+\\}");

    private CloneApps() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cloneapps", Context.MODE_PRIVATE);
    }

    static ComponentName admin(Context c) {
        return new ComponentName(c, NovaAdminReceiver.class);
    }

    private static LauncherApps launcher(Context c) {
        return (LauncherApps) c.getSystemService(Context.LAUNCHER_APPS_SERVICE);
    }

    /** Managed-profile (Clone Space) user handle, or null. */
    static UserHandle spaceHandle(Context c) {
        try {
            // LauncherApps profiles = current user + managed profiles
            // (Clone Space). Dual Messenger/Secure Folder are not
            // launcher profiles for other apps.
            UserHandle me = Process.myUserHandle();
            for (UserHandle u : launcher(c).getProfiles()) {
                if (!u.equals(me)) return u;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Clone Space user id verified via shell (dumpsys user type
     * profile.MANAGED), falling back to the launcher profile.
     * Background thread when engine is running.
     */
    static int spaceUserId(Context c) {
        try {
            ShellProbe.Result r = ShellProbe.runCommand("dumpsys user",
                    30_000, "dumpsys", "user");
            if (r.ok()) {
                int currentId = -1;
                for (String line : r.stdout.split("\n")) {
                    Matcher m = Pattern.compile("id=(\\d+)").matcher(line);
                    if (line.contains("UserInfo{") && m.find()) {
                        currentId = Integer.parseInt(m.group(1));
                    }
                    if (line.contains("profile.MANAGED") && currentId > 0) {
                        return currentId;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        UserHandle h = spaceHandle(c);
        if (h == null) return -1;
        try {
            return (Integer) UserHandle.class
                    .getMethod("getIdentifier").invoke(h);
        } catch (Exception e) {
            String s = h.toString(); // UserHandle{10}
            try {
                return Integer.parseInt(
                        s.substring(s.indexOf('{') + 1, s.indexOf('}')));
            } catch (Exception ignored) {
                return -1;
            }
        }
    }

    static boolean spaceExists(Context c) {
        return spaceHandle(c) != null;
    }

    /** Packages installed inside Clone Space (shell-verified). */
    static Set<String> clonedPackages(Context c, int spaceId) {
        Set<String> out = new HashSet<>();
        if (spaceId <= 0) return out;
        ShellProbe.Result r = ShellProbe.runCommand(
                "pm list packages clone space", 30_000,
                "pm", "list", "packages", "--user",
                String.valueOf(spaceId));
        if (r.ok()) {
            for (String line : r.stdout.split("\n")) {
                line = line.trim();
                if (line.startsWith("package:")) {
                    out.add(line.substring("package:".length()).trim());
                }
            }
        }
        return out;
    }

    /** Background thread. Returns null on success. */
    static String clone(Context ctx, int spaceId, String pkg,
                        StringBuilder log) {
        if (AppGuard.isProtected(pkg)) {
            return "Protected core app — never cloned.";
        }
        if (!PKG_OK.matcher(pkg).matches()) return "Bad package name.";
        if (spaceId <= 0) return "Clone Space not found yet.";
        ShellProbe.Result r = ShellProbe.runCommand(
                "pm install-existing clone", 60_000,
                "pm", "install-existing", "--user",
                String.valueOf(spaceId), pkg);
        log.append("$ pm install-existing --user ").append(spaceId)
                .append(' ').append(pkg).append("\n[exit ")
                .append(r.exitCode).append("] ")
                .append((r.stdout + r.stderr).trim()).append('\n');
        if (r.ok()) return null;
        return "Android refused to clone this app. Some finance, "
                + "device-admin and split-APK apps block second spaces.";
    }

    /** Background thread. Clone data is deleted; original untouched. */
    static String removeClone(int spaceId, String pkg, StringBuilder log) {
        ShellProbe.Result r = ShellProbe.runCommand(
                "pm uninstall clone", 60_000,
                "pm", "uninstall", "--user", String.valueOf(spaceId), pkg);
        log.append("$ pm uninstall --user ").append(spaceId).append(' ')
                .append(pkg).append("\n[exit ").append(r.exitCode)
                .append("] ").append((r.stdout + r.stderr).trim())
                .append('\n');
        return r.ok() ? null
                : "Couldn't remove the clone: "
                        + (r.stdout + r.stderr).trim();
    }

    static boolean openClone(Context c, String pkg) {
        UserHandle space = spaceHandle(c);
        if (space == null) return false;
        try {
            List<LauncherActivityInfo> list =
                    launcher(c).getActivityList(pkg, space);
            if (list.isEmpty()) return false;
            launcher(c).startMainActivity(
                    list.get(0).getComponentName(), space, null, null);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Pin a badged home-screen shortcut that opens the clone. */
    static String pinShortcut(Context c, String pkg, String label) {
        try {
            ShortcutManager sm = c.getSystemService(ShortcutManager.class);
            if (sm == null || !sm.isRequestPinShortcutSupported()) {
                return "Your home screen does not support pinned shortcuts.";
            }
            Icon icon = null;
            UserHandle space = spaceHandle(c);
            if (space != null) {
                List<LauncherActivityInfo> list =
                        launcher(c).getActivityList(pkg, space);
                if (!list.isEmpty()) {
                    int density = c.getResources()
                            .getDisplayMetrics().densityDpi;
                    Drawable d = list.get(0).getBadgedIcon(density);
                    if (d != null) {
                        icon = Icon.createWithBitmap(toBitmap(d, 192));
                    }
                }
            }
            if (icon == null) {
                Drawable d = c.getPackageManager().getApplicationIcon(pkg);
                icon = Icon.createWithBitmap(toBitmap(d, 192));
            }
            Intent target = new Intent(c, CloneLaunchActivity.class);
            target.setAction(Intent.ACTION_VIEW);
            target.putExtra(EXTRA_PKG, pkg);
            ShortcutInfo info = new ShortcutInfo.Builder(c, "clone_" + pkg)
                    .setShortLabel(label + " · Clone")
                    .setLongLabel(label + " (clone)")
                    .setIcon(icon)
                    .setIntent(target)
                    .build();
            return sm.requestPinShortcut(info, null)
                    ? null : "The home screen refused the shortcut.";
        } catch (Exception e) {
            return "Could not pin the shortcut: " + e.getMessage();
        }
    }

    private static Bitmap toBitmap(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        d.setBounds(0, 0, size, size);
        d.draw(canvas);
        return b;
    }

    /** Compatibility badge, NovaClone-style heuristics. */
    static String badge(Context c, String pkg, String label) {
        String s = (pkg + " " + label).toLowerCase(java.util.Locale.US);
        if (s.contains("bank") || s.contains("fintech")
                || s.contains("paystack") || s.contains("opay")
                || s.contains("palmpay") || s.contains("kuda")
                || s.contains("moniepoint") || s.contains("wallet")) {
            return "⚠ Finance app — may refuse a second space";
        }
        if (s.contains("vpn")) return "⚠ VPN — one active tunnel only";
        if (s.contains("authenticator") || s.contains("2fa")) {
            return "⚠ Authenticator — keys stay in the original";
        }
        return "✓ Should clone smoothly";
    }

    // ---------- Clone Space setup (only if absent) ----------

    static String ensureToken(Context c) {
        String t = prefs(c).getString("token", null);
        if (t == null) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            t = sb.toString();
            prefs(c).edit().putString("token", t).apply();
        }
        return t;
    }

    static String tokenFromIntent(Intent intent) {
        if (intent == null) return null;
        try {
            PersistableBundle extras = intent.getParcelableExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE);
            if (extras != null) return extras.getString(EXTRA_TOKEN);
        } catch (Exception ignored) {
        }
        try {
            Bundle extras = intent.getParcelableExtra(
                    DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE);
            if (extras != null) return extras.getString(EXTRA_TOKEN);
        } catch (Exception ignored) {
        }
        return null;
    }

    static boolean provisioningAllowed(Context c) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    c.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return c.getPackageManager().hasSystemFeature(
                    PackageManager.FEATURE_MANAGED_USERS)
                    && dpm.isProvisioningAllowed(
                            DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE);
        } catch (Exception e) {
            return false;
        }
    }

    /** NovaClone-proven minimal provisioning extras. */
    static void startProvisioning(Activity a) {
        Intent intent = new Intent(
                DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE);
        intent.putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
                admin(a));
        intent.putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true);
        intent.putExtra(
                "android.app.extra.PROVISIONING_DEFAULT_MANAGED_PROFILE_NAME",
                "NovaClone");
        PersistableBundle extras = new PersistableBundle();
        extras.putString(EXTRA_TOKEN, ensureToken(a));
        intent.putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE,
                extras);
        a.startActivityForResult(intent, REQ_PROVISION);
    }

    static void ensureProfileSetup(Context c, String pairingToken) {
        DevicePolicyManager dpm = (DevicePolicyManager)
                c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null || !dpm.isProfileOwnerApp(c.getPackageName())) {
            return;
        }
        ComponentName admin = admin(c);
        if (pairingToken != null && prefs(c).getString("token", null) == null) {
            prefs(c).edit().putString("token", pairingToken).apply();
        }
        try {
            dpm.setProfileName(admin, "NovaClone");
        } catch (Exception ignored) {
        }
        try {
            dpm.setProfileEnabled(admin);
        } catch (Exception ignored) {
        }
    }
}
