package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * App Guard (v0.6): find apps holding device-admin / accessibility /
 * hidden status that can't be uninstalled normally, and remove them.
 *
 * Honest mechanism (AOSP DevicePolicyManagerService): the shell route
 * `dpm remove-active-admin` only force-removes admins declared
 * android:testOnly — production admins throw SecurityException
 * ("Attempt to remove non-test admin"). So the flow is:
 *   1. try dpm remove-active-admin (works for testOnly admins),
 *   2. if refused, open Settings' Device admin apps screen for the
 *      user to deactivate manually (guided, one toggle),
 *   3. strip accessibility-service enablement via secure settings,
 *   4. pm uninstall (user app) or pm uninstall --user <me> (system
 *      app; reversible via install-existing, kept in Restore list),
 *   5. verify the package is gone for this user.
 * Disable (pm disable-user) is offered as the softer alternative.
 * Device/profile-owner apps are labelled honestly — shell cannot
 * remove a non-test owner; that needs the owner's own removal flow
 * or a factory reset.
 *
 * Allowlist discipline: only the fixed commands below, package names
 * validated against a strict pattern, denylisted core packages are
 * never offered for removal.
 */
final class AppGuard {

    static final class GuardApp {
        String pkg;
        String label;
        String adminComponent;      // pkg/class or null
        boolean deviceAdmin;
        boolean deviceOwner;
        boolean profileOwner;
        boolean accessibility;
        boolean system;
        boolean disabled;
        boolean hidden;             // no launcher entry found
        boolean hiddenKnown;
        boolean protectedCore;
        Drawable icon;

        int score() {
            int s = 0;
            if (deviceOwner || profileOwner) s += 100;
            if (deviceAdmin) s += 80;
            if (accessibility) s += 40;
            if (hidden && hiddenKnown) s += 30;
            if (!system) s += 10;
            if (disabled) s -= 5;
            return s;
        }
    }

    /** Never offered for removal/disable. */
    private static final Set<String> DENYLIST = new HashSet<>();
    static {
        String[] core = {
            "android",
            "com.ola1de.novaprofiles", "com.ola1de.novaclone",
            "moe.shizuku.privileged.api",
            "com.android.systemui", "com.android.settings",
            "com.samsung.knox.securefolder",
            "com.android.phone", "com.samsung.android.dialer",
            "com.samsung.android.incallui", "com.android.server.telecom",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.android.shell", "com.sec.android.app.launcher",
            "com.samsung.android.app.cocktailbarservice",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.samsung.android.permissioncontroller",
            "com.android.providers.settings",
            "com.android.providers.telephony",
            "com.samsung.android.providers.contacts",
            "com.android.bluetooth", "com.samsung.android.bluetooth",
            "com.android.nfc", "com.samsung.android.nfc",
            "com.google.android.gms", "com.google.android.gsf",
            "com.samsung.android.knox.analytics.uploader",
            "com.sec.enterprise.knox.cloudmdm.smdms",
            "com.samsung.android.kgclient",
        };
        Collections.addAll(DENYLIST, core);
    }

    private static final Pattern PKG_OK =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");
    private static final Pattern COMPONENT =
            Pattern.compile("([A-Za-z][\\w]*(?:\\.[\\w]+)+)/([\\w.$]+)");

    private AppGuard() {
    }

    static boolean isProtected(String pkg) {
        return DENYLIST.contains(pkg);
    }

    private static ShellProbe.Result run(String label, String... argv) {
        return ShellProbe.runCommand(label, 30_000, argv);
    }

    private static Set<String> parsePackages(String out) {
        Set<String> set = new HashSet<>();
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("package:")) {
                String p = line.substring("package:".length()).trim();
                int eq = p.lastIndexOf('=');
                if (eq > 0) p = p.substring(eq + 1);
                if (PKG_OK.matcher(p).matches()) set.add(p);
            }
        }
        return set;
    }

    /**
     * Scan current user. Background thread only; engine must be running
     * + granted. Returns suspicious-first list (admins, owners,
     * accessibility, hidden user apps), or null on shell failure.
     */
    static List<GuardApp> scan(Context ctx, StringBuilder log) {
        return scanInternal(ctx, log, false);
    }

    /**
     * v0.9.2 Remove Apps: EVERY installed package for the current
     * user (my apps first, then system, alphabetical), with the same
     * admin/owner/accessibility/hidden/protected flags as the Guard
     * scan so removal reuses the exact same logic and denylist.
     */
    static List<GuardApp> scanAll(Context ctx, StringBuilder log) {
        return scanInternal(ctx, log, true);
    }

    private static List<GuardApp> scanInternal(Context ctx,
            StringBuilder log, boolean listAll) {
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result all = run("pm list packages",
                "pm", "list", "packages", "--user", String.valueOf(me));
        if (!all.ok()) {
            log.append("Scan failed: ").append(all.stderr).append('\n');
            return null;
        }
        Set<String> installed = parsePackages(all.stdout);
        Set<String> system = parsePackages(run("pm list packages -s",
                "pm", "list", "packages", "-s", "--user",
                String.valueOf(me)).stdout);
        Set<String> disabled = parsePackages(run("pm list packages -d",
                "pm", "list", "packages", "-d", "--user",
                String.valueOf(me)).stdout);

        // Device admins + owners from dumpsys device_policy.
        Map<String, String> admins = new HashMap<>();
        Set<String> deviceOwners = new HashSet<>();
        Set<String> profileOwners = new HashSet<>();
        ShellProbe.Result dp = run("dumpsys device_policy",
                "dumpsys", "device_policy");
        if (dp.ok()) {
            parseDevicePolicy(dp.stdout, admins, deviceOwners, profileOwners);
        } else {
            log.append("dumpsys device_policy failed: ")
                    .append(dp.stderr.trim()).append('\n');
        }
        ShellProbe.Result owners = run("dpm list-owners",
                "dpm", "list-owners");
        if (owners.ok()) {
            for (String line : owners.stdout.split("\n")) {
                Matcher m = COMPONENT.matcher(line);
                if (!m.find()) continue;
                String pkg = m.group(1);
                admins.put(pkg, pkg + "/" + m.group(2));
                if (line.contains("DeviceOwner")) deviceOwners.add(pkg);
                if (line.contains("ProfileOwner")) profileOwners.add(pkg);
            }
        }

        // Accessibility services currently enabled.
        Set<String> accessibility = new HashSet<>();
        ShellProbe.Result acc = run("settings get secure accessibility",
                "settings", "get", "secure", "enabled_accessibility_services");
        if (acc.ok()) {
            for (String part : acc.stdout.trim().split(":")) {
                Matcher m = COMPONENT.matcher(part.trim());
                if (m.find()) accessibility.add(m.group(1));
            }
        }

        // Packages with a launcher entry (for Hidden detection).
        Set<String> launcher = new HashSet<>();
        boolean launcherKnown = false;
        ShellProbe.Result q = run("cmd package query-activities launcher",
                "cmd", "package", "query-activities", "--components",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER");
        if (q.ok() && !q.stdout.trim().isEmpty()) {
            launcherKnown = true;
            for (String line : q.stdout.split("\n")) {
                Matcher m = COMPONENT.matcher(line.trim());
                if (m.find()) launcher.add(m.group(1));
            }
        }

        PackageManager pm = ctx.getPackageManager();
        List<GuardApp> out = new ArrayList<>();
        for (String pkg : installed) {
            GuardApp g = new GuardApp();
            g.pkg = pkg;
            g.system = system.contains(pkg);
            g.disabled = disabled.contains(pkg);
            g.adminComponent = admins.get(pkg);
            g.deviceAdmin = g.adminComponent != null;
            g.deviceOwner = deviceOwners.contains(pkg);
            g.profileOwner = profileOwners.contains(pkg);
            g.accessibility = accessibility.contains(pkg);
            g.hiddenKnown = launcherKnown;
            g.hidden = launcherKnown && !launcher.contains(pkg);
            g.protectedCore = isProtected(pkg);
            g.label = label(pm, pkg);
            try {
                g.icon = pm.getApplicationIcon(pkg);
            } catch (Exception ignored) {
                // Visibility-limited; row renders without an icon.
            }
            boolean suspicious = g.deviceAdmin || g.deviceOwner
                    || g.profileOwner || g.accessibility
                    || (g.hidden && !g.system);
            if (listAll || suspicious) out.add(g);
        }
        if (listAll) {
            Collections.sort(out, (a, b) -> {
                int d = (a.system ? 1 : 0) - (b.system ? 1 : 0);
                return d != 0 ? d
                        : a.label.compareToIgnoreCase(b.label);
            });
        } else {
            Collections.sort(out, (a, b) -> {
                int d = b.score() - a.score();
                return d != 0 ? d
                        : a.label.compareToIgnoreCase(b.label);
            });
        }
        log.append("Scanned user ").append(me).append(": ")
                .append(installed.size()).append(" packages, ")
                .append(admins.size()).append(" active admins, ")
                .append(accessibility.size()).append(" accessibility, ")
                .append(out.size())
                .append(listAll ? " listed.\n" : " flagged.\n");
        return out;
    }

    private static void parseDevicePolicy(String out,
            Map<String, String> admins, Set<String> deviceOwners,
            Set<String> profileOwners) {
        String section = "";
        for (String raw : out.split("\n")) {
            String line = raw.trim();
            String low = line.toLowerCase(Locale.US);
            if (low.contains("device owner")) section = "deviceOwner";
            else if (low.contains("profile owner")) section = "profileOwner";
            else if (low.startsWith("active admin")) section = "admin";
            Matcher m = COMPONENT.matcher(line);
            // Admin components appear as pkg/class lines in admin sections
            // and as admin=ComponentInfo{pkg/class} for owners.
            if (line.contains("admin=") || section.equals("admin")
                    || section.equals("deviceOwner")
                    || section.equals("profileOwner")) {
                if (m.find()) {
                    String pkg = m.group(1);
                    if (PKG_OK.matcher(pkg).matches()) {
                        admins.put(pkg, pkg + "/" + m.group(2));
                        if (section.equals("deviceOwner")
                                || low.contains("deviceowner")) {
                            deviceOwners.add(pkg);
                        }
                        if (section.equals("profileOwner")
                                || low.contains("profileowner")) {
                            profileOwners.add(pkg);
                        }
                    }
                }
            }
            if (line.isEmpty()) section = "";
        }
    }

    private static String label(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            if (l != null && l.length() > 0) return l.toString();
        } catch (Exception ignored) {
            // Visibility-limited; package name is the honest label.
        }
        return pkg;
    }

    // ---------- actions (background thread) ----------

    /** Try shell deactivation. Returns null on success, else reason. */
    static String tryDeactivateAdmin(GuardApp g, StringBuilder log) {
        if (g.adminComponent == null) return null;
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = run("dpm remove-active-admin",
                "dpm", "remove-active-admin", "--user", String.valueOf(me),
                g.adminComponent);
        log.append("$ dpm remove-active-admin --user ").append(me).append(' ')
                .append(g.adminComponent).append("\n[exit ")
                .append(r.exitCode).append("] ")
                .append((r.stdout + r.stderr).trim()).append('\n');
        if (r.ok()) return null;
        String err = (r.stderr + r.stdout);
        if (err.contains("non-test admin")) {
            return "non-test";
        }
        return err.trim().isEmpty() ? "refused" : err.trim();
    }

    /** Remove pkg from enabled accessibility services. */
    static void stripAccessibility(GuardApp g, StringBuilder log) {
        if (!g.accessibility) return;
        ShellProbe.Result cur = run("settings get secure accessibility",
                "settings", "get", "secure", "enabled_accessibility_services");
        if (!cur.ok()) return;
        List<String> keep = new ArrayList<>();
        for (String part : cur.stdout.trim().split(":")) {
            String s = part.trim();
            if (s.isEmpty() || s.equals("null")) continue;
            Matcher m = COMPONENT.matcher(s);
            if (m.find() && m.group(1).equals(g.pkg)) continue;
            keep.add(s);
        }
        String value = String.join(":", keep);
        ShellProbe.Result r = value.isEmpty()
                ? run("settings put secure accessibility off",
                        "settings", "put", "secure",
                        "enabled_accessibility_services", "null")
                : run("settings put secure accessibility",
                        "settings", "put", "secure",
                        "enabled_accessibility_services", value);
        log.append("Accessibility stripped for ").append(g.pkg)
                .append(": exit ").append(r.exitCode).append('\n');
        if (keep.isEmpty()) {
            run("settings put secure accessibility_enabled 0",
                    "settings", "put", "secure", "accessibility_enabled", "0");
        }
    }

    static void forceStop(GuardApp g, StringBuilder log) {
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = run("am force-stop",
                "am", "force-stop", "--user", String.valueOf(me), g.pkg);
        log.append("$ am force-stop --user ").append(me).append(' ')
                .append(g.pkg).append(" [exit ").append(r.exitCode)
                .append("]\n");
    }

    /** Uninstall. Returns null on verified success, else plain reason. */
    static String uninstall(Context ctx, GuardApp g, StringBuilder log) {
        if (g.protectedCore) return "Protected core app — never removed.";
        if (!PKG_OK.matcher(g.pkg).matches()) return "Bad package name.";
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = g.system
                ? run("pm uninstall --user", "pm", "uninstall",
                        "--user", String.valueOf(me), g.pkg)
                : run("pm uninstall", "pm", "uninstall",
                        "--user", String.valueOf(me), g.pkg);
        log.append("$ pm uninstall --user ").append(me).append(' ')
                .append(g.pkg).append("\n[exit ").append(r.exitCode)
                .append("] ").append((r.stdout + r.stderr).trim())
                .append('\n');
        boolean gone = !parsePackages(run("pm list packages verify",
                "pm", "list", "packages", "--user", String.valueOf(me))
                .stdout).contains(g.pkg);
        if (gone) {
            if (g.system) rememberRemoved(ctx, g);
            return null;
        }
        String err = (r.stdout + r.stderr).trim();
        if (err.contains("DELETE_FAILED_DEVICE_POLICY_MANAGER")) {
            return "Still holding device-admin. Deactivate it in "
                    + "Settings → Device admin apps, then tap Remove again.";
        }
        return "Uninstall didn't finish"
                + (err.isEmpty() ? "." : ": " + firstLine(err));
    }

    /** Softer alternative. Returns null on success. */
    static String disable(GuardApp g, StringBuilder log) {
        if (g.protectedCore) return "Protected core app — never disabled.";
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = run("pm disable-user",
                "pm", "disable-user", "--user", String.valueOf(me), g.pkg);
        log.append("$ pm disable-user --user ").append(me).append(' ')
                .append(g.pkg).append("\n[exit ").append(r.exitCode)
                .append("] ").append((r.stdout + r.stderr).trim())
                .append('\n');
        return r.ok() ? null
                : "Disable refused: " + firstLine((r.stdout + r.stderr).trim());
    }

    static String enable(String pkg, StringBuilder log) {
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = run("pm enable",
                "pm", "enable", "--user", String.valueOf(me), pkg);
        log.append("$ pm enable --user ").append(me).append(' ')
                .append(pkg).append(" [exit ").append(r.exitCode)
                .append("]\n");
        return r.ok() ? null : "Enable refused.";
    }

    // ---------- restore list for removed system apps ----------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("appguard", Context.MODE_PRIVATE);
    }

    private static void rememberRemoved(Context ctx, GuardApp g) {
        Set<String> set = new HashSet<>(
                prefs(ctx).getStringSet("removed_system", new HashSet<>()));
        set.add(g.pkg + "|" + g.label);
        prefs(ctx).edit().putStringSet("removed_system", set).apply();
    }

    static List<String[]> removedSystemApps(Context ctx) {
        List<String[]> out = new ArrayList<>();
        for (String s : prefs(ctx).getStringSet("removed_system",
                new HashSet<>())) {
            String[] parts = s.split("\\|", 2);
            out.add(new String[]{parts[0],
                    parts.length > 1 ? parts[1] : parts[0]});
        }
        Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    static String restore(Context ctx, String pkg, StringBuilder log) {
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = run("pm install-existing",
                "pm", "install-existing", "--user", String.valueOf(me), pkg);
        log.append("$ pm install-existing --user ").append(me).append(' ')
                .append(pkg).append("\n[exit ").append(r.exitCode)
                .append("] ").append((r.stdout + r.stderr).trim())
                .append('\n');
        if (!r.ok()) return "Restore didn't finish: "
                + firstLine((r.stdout + r.stderr).trim());
        Set<String> set = new HashSet<>(
                prefs(ctx).getStringSet("removed_system", new HashSet<>()));
        set.removeIf(s -> s.startsWith(pkg + "|"));
        prefs(ctx).edit().putStringSet("removed_system", set).apply();
        return null;
    }

    private static String firstLine(String s) {
        if (s == null || s.isEmpty()) return "";
        String line = s.split("\n")[0].trim();
        return line.length() > 160 ? line.substring(0, 160) : line;
    }
}
