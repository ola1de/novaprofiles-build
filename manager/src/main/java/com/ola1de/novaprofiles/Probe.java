package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Read-only diagnostics. This class executes no shell commands and
 * creates no users (shell reads live in ShellProbe, Stage 3a creation
 * attempts in CreationProbe). Everything here is a plain public-API read (plus two
 * best-effort reflective reads of hidden UserManager methods, reported
 * honestly when Android blocks them).
 */
final class Probe {

    static final int PASS = 0, WARN = 1, INFO = 2;

    static final class Check {
        final String title, value, meaning;
        final int status;
        Check(String t, String v, String m, int s) {
            title = t; value = v; meaning = m; status = s;
        }
    }

    static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    static final String SECURE_FOLDER_PKG = "com.samsung.knox.securefolder";
    /** Unconfirmed candidate names; probe reports which exist, if any. */
    static final String[] LEGACY_CANDIDATES = {
            "com.samsung.android.digitallegacy",
            "com.samsung.android.app.digitallegacy",
            "com.sec.android.digitallegacy",
            "com.samsung.android.legacy",
            "com.samsung.android.inactiveaccount",
            "com.samsung.android.app.inactiveaccount",
    };

    private final Context c;
    private final UserManager um;
    private final PackageManager pm;

    Probe(Context ctx) {
        c = ctx.getApplicationContext();
        um = (UserManager) c.getSystemService(Context.USER_SERVICE);
        pm = c.getPackageManager();
    }

    // ---------- small helpers ----------

    private String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object v = get.invoke(null, key, "");
            return v == null ? "" : v.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String hiddenUserManager(String method) {
        try {
            Method m = UserManager.class.getMethod(method);
            Object v = m.invoke(um);
            return v == null ? "unknown" : v.toString();
        } catch (Exception e) {
            return "not readable by a normal app";
        }
    }

    private PackageInfo pkg(String name) {
        try {
            return pm.getPackageInfo(name, 0);
        } catch (Exception e) {
            return null;
        }
    }

    static String userIdOf(UserHandle u) {
        // UserHandle.getIdentifier() is hidden; toString() is "UserHandle{10}".
        String s = String.valueOf(u);
        int a = s.indexOf('{'), b = s.indexOf('}');
        return (a >= 0 && b > a) ? s.substring(a + 1, b) : s;
    }

    int currentUserId() {
        return Process.myUid() / 100000;
    }

    boolean shizukuInstalled() {
        return pkg(SHIZUKU_PKG) != null;
    }

    String shizukuVersionName() {
        PackageInfo pi = pkg(SHIZUKU_PKG);
        return pi == null ? null : pi.versionName;
    }

    /** Free bytes on the data partition, or -1 when unreadable. */
    long storageFreeBytes() {
        try {
            return new StatFs(Environment.getDataDirectory().getPath())
                    .getAvailableBytes();
        } catch (Exception e) {
            return -1;
        }
    }

    private String gb(long bytes) {
        return String.format(Locale.US, "%.1f GB", bytes / 1073741824.0);
    }

    // ---------- the probe ----------

    List<Check> run() {
        List<Check> out = new ArrayList<>();

        String oneUi = prop("ro.build.version.oneui");
        out.add(new Check("Phone",
                Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")",
                "The exact device Stage 2/3 must work on.", INFO));
        out.add(new Check("Android / One UI",
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                        + (oneUi.isEmpty() ? " · One UI version not readable"
                                           : " · One UI raw " + oneUi),
                "Digital Legacy is absent on this A56 (proven 22 Dec 2026), so "
                        + "Stage 3a tests direct shell creation instead.",
                Build.VERSION.SDK_INT >= 34 ? PASS : WARN));

        int uid = currentUserId();
        out.add(new Check("You are in user",
                "User " + uid + (uid == 0 ? " (Owner)" : "")
                        + " · name \"" + safeUserName() + "\""
                        + " · system=" + um.isSystemUser()
                        + " admin=" + um.isAdminUser()
                        + " profile=" + um.isProfile()
                        + " managed=" + um.isManagedProfile(),
                uid == 0 ? "Good: profiles are created and managed from the Owner."
                         : "You are not in the Owner. Return to Owner before Stage 3.",
                uid == 0 ? PASS : WARN));

        boolean multi = false;
        try { multi = UserManager.supportsMultipleUsers(); } catch (Exception ignored) {}
        out.add(new Check("Android multiple-users support",
                multi ? "Reported supported" : "Reported NOT supported",
                multi ? "The platform allows secondary users."
                      : "Expected on Galaxy phones: Samsung hides multi-user there "
                        + "(tablets get it). Stage 3a tests whether direct shell "
                        + "creation still works underneath.",
                multi ? PASS : WARN));

        out.add(new Check("Maximum users / user switcher",
                "max=" + hiddenUserManager("getMaxSupportedUsers")
                        + " · switcher=" + hiddenUserManager("isUserSwitcherEnabled"),
                "Shell probe already read the real values on this A56: "
                        + "switchable=false, max switchable 1 (built-in 4).",
                INFO));

        List<UserHandle> profiles = new ArrayList<>();
        try { profiles = um.getUserProfiles(); } catch (Exception ignored) {}
        StringBuilder pids = new StringBuilder();
        for (UserHandle u : profiles) {
            if (pids.length() > 0) pids.append(", ");
            pids.append(userIdOf(u));
        }
        int launcherProfiles = -1;
        try {
            LauncherApps la = (LauncherApps) c.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            launcherProfiles = la.getProfiles().size();
        } catch (Exception ignored) {}
        out.add(new Check("Profiles visible now",
                profiles.size() + " (ids: " + (pids.length() == 0 ? "none" : pids) + ")"
                        + " · user count " + safeUserCount()
                        + " · launcher profiles " + launcherProfiles,
                profiles.size() <= 1
                        ? "Only you. No work/private/clone profile is holding a slot."
                        : "Identified by shell probe: 10 NovaClone (managed), "
                          + "95 DUAL_APP, 151 Secure Folder. Nothing is deleted.",
                profiles.size() <= 1 ? PASS : WARN));

        out.add(restriction(UserManager.DISALLOW_ADD_USER, "Add-user restriction"));
        out.add(restriction(UserManager.DISALLOW_USER_SWITCH, "User-switch restriction"));
        out.add(restriction(UserManager.DISALLOW_ADD_MANAGED_PROFILE,
                "Add-managed-profile restriction"));

        boolean managedUsers = pm.hasSystemFeature(PackageManager.FEATURE_MANAGED_USERS);
        boolean deviceAdmin = pm.hasSystemFeature("android.software.device_admin");
        out.add(new Check("System features",
                "managed users=" + managedUsers + " · device admin=" + deviceAdmin,
                "Managed-users feature present means profile machinery exists "
                        + "even though Samsung hides the user switcher.",
                managedUsers ? PASS : WARN));

        PackageInfo shizuku = pkg(SHIZUKU_PKG);
        out.add(new Check("Engine",
                EngineSetup.isBuiltInRunning()
                        ? "Built-in engine running"
                        : (shizuku == null
                                ? "Built-in engine not started"
                                : "External Shizuku installed · version "
                                        + shizuku.versionName),
                "v0.6 embeds the engine (thedjchi Shizuku fork 13.7.0) "
                        + "inside NovaProfiles — no separate Shizuku app "
                        + "needed. Pair once via Wireless debugging; "
                        + "after a restart tap Start engine. External "
                        + "Shizuku, if present and granted, still works "
                        + "as fallback.",
                EngineSetup.isBuiltInRunning() ? PASS : WARN));

        List<String> foundLegacy = new ArrayList<>();
        for (String cand : LEGACY_CANDIDATES) {
            PackageInfo pi = pkg(cand);
            if (pi != null) {
                String label = cand;
                try {
                    ApplicationInfo ai = pi.applicationInfo;
                    if (ai != null) label = pm.getApplicationLabel(ai) + " (" + cand + ")";
                } catch (Exception ignored) {}
                foundLegacy.add(label);
            }
        }
        out.add(new Check("Samsung Digital Legacy",
                foundLegacy.isEmpty()
                        ? "Absent on this phone (proven)"
                        : "Candidate found: " + join(foundLegacy),
                "Proven 22 Dec 2026: no legacy package, and Settings search "
                        + "found only Digital Wellbeing. That route is closed "
                        + "on this Nigerian A56 — Stage 3a is the direct shell "
                        + "creation probe.",
                INFO));

        PackageInfo sf = pkg(SECURE_FOLDER_PKG);
        out.add(new Check("Secure Folder",
                sf == null ? "Package not found" : "Present (" + SECURE_FOLDER_PKG + ")",
                "Secure Folder is a separate private profile. It can coexist, "
                        + "but it counts against profile limits and must never be "
                        + "deleted by NovaProfiles.",
                INFO));

        int dev = Settings.Global.getInt(c.getContentResolver(),
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
        int adb = Settings.Global.getInt(c.getContentResolver(),
                Settings.Global.ADB_ENABLED, 0);
        int wifiAdb = Settings.Global.getInt(c.getContentResolver(),
                "adb_wifi_enabled", -1);
        out.add(new Check("Developer options / debugging",
                "developer options=" + (dev == 1 ? "on" : "off")
                        + " · USB debugging=" + (adb == 1 ? "on" : "off")
                        + " · wireless debugging="
                        + (wifiAdb == 1 ? "on" : wifiAdb == 0 ? "off" : "not readable"),
                dev == 1 ? "Ready for Shizuku pairing in Stage 2."
                         : "Stage 2 turns these on (tap Build number 7 times). "
                           + "Nothing to do yet.",
                dev == 1 ? PASS : INFO));

        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            long free = fs.getAvailableBytes();
            out.add(new Check("Storage free",
                    gb(free) + " free of " + gb(fs.getTotalBytes()),
                    "Info only.",
                    INFO));
        } catch (Exception e) {
            out.add(new Check("Storage free", "Not readable",
                    "Info only.", INFO));
        }

        return out;
    }

    private Check restriction(String key, String title) {
        boolean set = false;
        try { set = um.hasUserRestriction(key); } catch (Exception ignored) {}
        return new Check(title,
                set ? "SET (" + key + ")" : "Not set",
                set ? "A policy is blocking this. Stage 2 must identify who set "
                        + "it before Stage 3; NovaProfiles will not silently clear it."
                    : "No policy block here.",
                set ? WARN : PASS);
    }

    private String safeUserName() {
        try {
            String n = um.getUserName();
            return n == null ? "?" : n;
        } catch (Exception e) {
            return "?";
        }
    }

    private int safeUserCount() {
        try { return um.getUserCount(); } catch (Exception e) { return -1; }
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(s);
        }
        return sb.toString();
    }

    /** Plain-text diagnostics for clipboard. No serial/IMEI/accounts. */
    String diagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("NovaProfiles v0.3 probe\n");
        for (Check ch : run()) {
            sb.append("- ").append(ch.title).append(": ").append(ch.value).append('\n');
        }
        return sb.toString();
    }
}
