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
import android.content.pm.ApplicationInfo;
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

import java.io.File;
import java.security.SecureRandom;
import java.util.ArrayList;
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

    /**
     * Packages with a launcher entry inside Clone Space, via
     * LauncherApps. Shell cannot do this: uid 2000 gets
     * "Shell does not have permission to access user 10" for every
     * pm command against a managed profile (proven 23 Dec 2026,
     * com.facebook.aura log) — so shell-into-Clone-Space cloning
     * was never viable. Cloning is handed to the NovaClone agent
     * inside Clone Space, which installs as profile owner
     * (DPM.installExistingPackage, the Shelter/Island mechanism).
     */
    static Set<String> clonedPackages(Context c, int spaceId) {
        Set<String> out = new HashSet<>();
        UserHandle space = spaceHandle(c);
        if (space == null) return out;
        try {
            for (LauncherActivityInfo info
                    : launcher(c).getActivityList(null, space)) {
                out.add(info.getComponentName().getPackageName());
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static final String NOVACLONE_PKG = "com.ola1de.novaclone";
    static final int NOVACLONE_AGENT_MIN = 3; // v0.2.0 clone agent
    static final int NOVACLONE_TRANSFER_MIN = 4; // v0.2.1 takeover

    // ---- v0.9: NovaProfiles owns Clone Space itself ----
    static final String ACTION_SELF_CLONE =
            "com.ola1de.novaprofiles.action.CLONE";
    static final String ACTION_SELF_REMOVE =
            "com.ola1de.novaprofiles.action.REMOVE_CLONE";
    static final String ACTION_PING_OWNER =
            "com.ola1de.novaprofiles.action.PING_OWNER";
    static final String ACTION_OWNER_VERIFIED =
            "com.ola1de.novaprofiles.action.OWNER_VERIFIED";

    enum SpaceOwner { NONE, NOVAPROFILES, NOVACLONE, UNKNOWN }

    static boolean insideSpace(Context c) {
        try {
            UserManager um = (UserManager)
                    c.getSystemService(Context.USER_SERVICE);
            return um != null && um.isManagedProfile();
        } catch (Exception e) { return false; }
    }

    static boolean isProfileOwnerHere(Context c) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    c.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null
                    && dpm.isProfileOwnerApp(c.getPackageName());
        } catch (Exception e) { return false; }
    }

    /** Package has a launcher entry inside Clone Space. */
    static boolean installedInSpace(Context c, String pkg) {
        UserHandle space = spaceHandle(c);
        if (space == null) return false;
        try {
            return !launcher(c).getActivityList(pkg, space).isEmpty();
        } catch (Exception e) { return false; }
    }

    static void markOwnedByUs(Context c) {
        prefs(c).edit().putBoolean("owned_by_us", true).apply();
    }

    /**
     * Who owns Clone Space, as seen from Owner. Owner-side code
     * cannot call isProfileOwnerApp for the profile, so ownership
     * by NovaProfiles is proven by the token-verified ping from
     * the in-profile agent (markOwnedByUs) or by fresh provisioning;
     * heuristics only fill the gap before first verification.
     */
    static SpaceOwner spaceOwner(Context c) {
        if (!spaceExists(c)) return SpaceOwner.NONE;
        if (prefs(c).getBoolean("owned_by_us", false)) {
            return SpaceOwner.NOVAPROFILES;
        }
        boolean selfIn = installedInSpace(c, c.getPackageName());
        boolean cloneIn = installedInSpace(c, NOVACLONE_PKG);
        if (cloneIn || novaCloneVersion(c) >= 0) {
            return SpaceOwner.NOVACLONE;
        }
        if (selfIn) return SpaceOwner.NOVAPROFILES;
        return SpaceOwner.UNKNOWN;
    }

    /** Clone via NovaProfiles' own agent inside Clone Space. */
    static String sendCloneToSelfAgent(Context c, String pkg,
                                       String label,
                                       StringBuilder log) {
        return sendToSelfAgent(c, ACTION_SELF_CLONE, pkg, label, log);
    }

    static String sendRemoveToSelfAgent(Context c, String pkg,
                                        String label,
                                        StringBuilder log) {
        return sendToSelfAgent(c, ACTION_SELF_REMOVE, pkg, label, log);
    }

    private static String sendToSelfAgent(Context c, String action,
                                          String pkg, String label,
                                          StringBuilder log) {
        log.append("== ").append(action).append(' ').append(pkg)
                .append(" via NovaProfiles agent in Clone Space ==\n");
        try {
            Intent i = new Intent(action);
            i.setPackage(c.getPackageName());
            i.addCategory(Intent.CATEGORY_DEFAULT);
            i.putExtra(EXTRA_PKG, pkg);
            i.putExtra("label", label);
            i.putExtra(EXTRA_TOKEN, ensureToken(c));
            StringBuilder lp = new StringBuilder();
            i.putStringArrayListExtra("apk_paths",
                    apkPathList(c, pkg, lp));
            log.append(lp);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            log.append("Cross-profile intent dispatched to own "
                    + "agent.\n");
            return null;
        } catch (Exception e) {
            log.append("Dispatch failed: ").append(e).append("\n");
            return "Could not reach NovaProfiles inside Clone "
                    + "Space: " + e.getMessage()
                    + ". Open the badged NovaProfiles icon once, "
                    + "then retry.";
        }
    }

    /** Ask the in-profile agent to prove ownership back to Owner. */
    static String pingOwner(Context c, StringBuilder log) {
        return sendToSelfAgent(c, ACTION_PING_OWNER,
                c.getPackageName(), "NovaProfiles", log);
    }

    /**
     * One-tap takeover request. Rides the EXISTING NovaClone CLONE
     * cross-profile filter (a new action filter could not cross
     * until NovaClone adds it inside the profile); mode extra tells
     * NovaClone v0.2.1 this is a transfer, not a clone. NovaClone
     * installs NovaProfiles inside, shows consent, then calls
     * transferOwnership with our pairing token in the bundle.
     */
    static String sendTakeover(Context c, StringBuilder log) {
        log.append("== Clone Space takeover request ==\n");
        log.append("NovaClone versionCode: ")
                .append(novaCloneVersion(c)).append("\n");
        try {
            Intent i = new Intent("com.ola1de.novaclone.action.CLONE");
            i.setPackage(NOVACLONE_PKG);
            i.addCategory(Intent.CATEGORY_DEFAULT);
            i.putExtra(EXTRA_PKG, c.getPackageName());
            i.putExtra("label", "NovaProfiles");
            i.putExtra("source", "novaprofiles");
            i.putExtra("mode", "transfer_ownership");
            i.putExtra(EXTRA_TOKEN, ensureToken(c));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            log.append("Takeover intent dispatched. Consent + "
                    + "transfer happen inside Clone Space.\n");
            return null;
        } catch (Exception e) {
            log.append("Dispatch failed: ").append(e).append("\n");
            return "Could not reach NovaClone inside Clone Space: "
                    + e.getMessage();
        }
    }

    // ---- in-profile agent engine (runs inside Clone Space) ----

    static boolean isInstalledHere(Context c, String pkg) {
        try {
            ApplicationInfo ai = c.getPackageManager()
                    .getApplicationInfo(pkg, 0);
            return ai != null && ai.enabled;
        } catch (Exception e) { return false; }
    }

    /**
     * Profile-owner clone install, ported from NovaClone v0.2.0:
     * installExistingPackage -> enableSystemApp -> retry ->
     * PackageInstaller session of real base+splits (Android Allow
     * tap). Background thread. True = installed or session sent.
     */
    static boolean cloneHereDetailed(Context c, String pkg,
            ArrayList<String> apkPaths, StringBuilder log) {
        DevicePolicyManager dpm = (DevicePolicyManager)
                c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = admin(c);
        log.append("NovaProfiles agent inside Clone Space\n");
        log.append("Profile owner here: ")
                .append(isProfileOwnerHere(c) ? "yes" : "NO")
                .append("\n");
        if (isInstalledHere(c, pkg)) {
            log.append(pkg).append(" already cloned.\n");
            return true;
        }
        try {
            boolean ok = dpm.installExistingPackage(admin, pkg);
            log.append("installExistingPackage -> ").append(ok)
                    .append("\n");
            if (ok && isInstalledHere(c, pkg)) return true;
        } catch (Exception e) {
            log.append("installExistingPackage threw: ")
                    .append(e).append("\n");
        }
        try {
            dpm.enableSystemApp(admin, pkg);
            log.append("enableSystemApp done, installed=")
                    .append(isInstalledHere(c, pkg)).append("\n");
            if (isInstalledHere(c, pkg)) return true;
        } catch (Exception e) {
            log.append("enableSystemApp threw: ").append(e)
                    .append("\n");
        }
        try {
            boolean ok = dpm.installExistingPackage(admin, pkg);
            log.append("installExistingPackage retry -> ")
                    .append(ok).append("\n");
            if (ok && isInstalledHere(c, pkg)) return true;
        } catch (Exception e) {
            log.append("retry threw: ").append(e).append("\n");
        }
        if (apkPaths == null || apkPaths.isEmpty()) {
            log.append("No APK paths for session fallback.\n");
            return false;
        }
        return sessionInstallHere(c, pkg, apkPaths, log);
    }

    private static boolean sessionInstallHere(Context c, String pkg,
            ArrayList<String> apkPaths, StringBuilder log) {
        android.content.pm.PackageInstaller installer =
                c.getPackageManager().getPackageInstaller();
        int sessionId = -1;
        try {
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller
                            .SessionParams(android.content.pm
                            .PackageInstaller.SessionParams
                            .MODE_FULL_INSTALL);
            params.setAppPackageName(pkg);
            sessionId = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session =
                    installer.openSession(sessionId);
            int idx = 0;
            for (String path : apkPaths) {
                File f = new File(path);
                String name = idx == 0 ? "base.apk" : f.getName();
                log.append("session write ").append(name)
                        .append(" (").append(f.length())
                        .append(" bytes, readable=")
                        .append(f.canRead()).append(")\n");
                java.io.InputStream in =
                        new java.io.FileInputStream(f);
                java.io.OutputStream out =
                        session.openWrite(name, 0, f.length());
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
                out.close();
                in.close();
                idx++;
            }
            Intent cb = new Intent(c, CloneInstallReceiver.class);
            cb.putExtra(EXTRA_PKG, pkg);
            cb.putExtra("label", pkg);
            android.app.PendingIntent pi =
                    android.app.PendingIntent.getBroadcast(c,
                            pkg.hashCode(), cb,
                            android.app.PendingIntent
                                    .FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent
                                            .FLAG_MUTABLE);
            session.commit(pi.getIntentSender());
            session.close();
            log.append("Session committed — Android may ask Allow "
                    + "inside Clone Space (one tap).\n");
            return true;
        } catch (Exception e) {
            log.append("Session install threw: ").append(e)
                    .append("\n");
            if (sessionId >= 0) {
                try { installer.abandonSession(sessionId); }
                catch (Exception ignored) {}
            }
            return false;
        }
    }

    /** Remove clone from inside Clone Space; null = started. */
    static String removeCloneHere(Context c, String pkg) {
        try {
            Intent cb = new Intent(c, CloneInstallReceiver.class);
            cb.putExtra(EXTRA_PKG, pkg);
            android.app.PendingIntent pi =
                    android.app.PendingIntent.getBroadcast(c,
                            pkg.hashCode(), cb,
                            android.app.PendingIntent
                                    .FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent
                                            .FLAG_MUTABLE);
            c.getPackageManager().getPackageInstaller()
                    .uninstallExistingPackage(pkg,
                            pi.getIntentSender());
            return null;
        } catch (Exception e) {
            try {
                DevicePolicyManager dpm = (DevicePolicyManager)
                        c.getSystemService(
                                Context.DEVICE_POLICY_SERVICE);
                if (dpm.setApplicationHidden(admin(c), pkg, true)) {
                    return "Clone hidden and stopped. Erase fully "
                            + "in Settings → Apps inside Clone Space.";
                }
            } catch (Exception ignored) {}
            return "Android would not remove this clone from here. "
                    + "Use Settings → Apps inside Clone Space.";
        }
    }

    static boolean launchHere(Context c, String pkg) {
        try {
            Intent i = c.getPackageManager()
                    .getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Token check inside profile; adopt on first use. */
    static boolean checkTokenHere(Context c, Intent i) {
        String stored = prefs(c).getString("token", null);
        String presented = i.getStringExtra(EXTRA_TOKEN);
        if (stored == null) {
            if (presented != null) {
                prefs(c).edit().putString("token", presented)
                        .apply();
            }
            return true;
        }
        return stored.equals(presented);
    }

    /** NovaClone versionCode in Owner, or -1 if not installed. */
    static int novaCloneVersion(Context c) {
        try {
            return c.getPackageManager()
                    .getPackageInfo(NOVACLONE_PKG, 0).versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    static boolean agentReady(Context c) {
        return novaCloneVersion(c) >= NOVACLONE_AGENT_MIN
                && spaceExists(c);
    }

    /**
     * Hand a clone request to the NovaClone agent inside Clone
     * Space via cross-profile intent (filter added by NovaClone as
     * profile owner at provisioning). First time, Clone Space shows
     * a consent dialog (Allow once / Always allow). Returns null
     * when dispatched, else a plain reason.
     */
    static String sendCloneToAgent(Context c, String pkg, String label,
                                   StringBuilder log) {
        log.append("== Clone ").append(pkg)
                .append(" via NovaClone agent in Clone Space ==\n");
        log.append("NovaClone versionCode: ")
                .append(novaCloneVersion(c)).append("\n");
        try {
            Intent i = new Intent("com.ola1de.novaclone.action.CLONE");
            i.setPackage(NOVACLONE_PKG);
            i.addCategory(Intent.CATEGORY_DEFAULT);
            i.putExtra("pkg", pkg);
            i.putExtra("label", label);
            i.putExtra("source", "novaprofiles");
            StringBuilder lp = new StringBuilder();
            ArrayList<String> paths = apkPathList(c, pkg, lp);
            log.append(lp);
            i.putStringArrayListExtra("apk_paths", paths);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            log.append("Cross-profile intent dispatched. Clone Space "
                    + "agent installs as profile owner; approve Allow "
                    + "there if asked.\n");
            return null;
        } catch (Exception e) {
            log.append("Dispatch failed: ").append(e).append("\n");
            return "Could not reach the NovaClone agent inside Clone "
                    + "Space: " + e.getMessage()
                    + ". Update NovaClone to v0.2.0, open it once "
                    + "inside Clone Space (badged icon), then retry.";
        }
    }

    static String sendRemoveToAgent(Context c, String pkg, String label,
                                    StringBuilder log) {
        log.append("== Remove clone ").append(pkg)
                .append(" via NovaClone agent ==\n");
        try {
            Intent i = new Intent(
                    "com.ola1de.novaclone.action.REMOVE_CLONE");
            i.setPackage(NOVACLONE_PKG);
            i.addCategory(Intent.CATEGORY_DEFAULT);
            i.putExtra("pkg", pkg);
            i.putExtra("label", label);
            i.putExtra("source", "novaprofiles");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return null;
        } catch (Exception e) {
            log.append("Dispatch failed: ").append(e).append("\n");
            return "Could not reach the NovaClone agent: "
                    + e.getMessage();
        }
    }

    static ArrayList<String> apkPathList(Context ctx, String pkg,
                                         StringBuilder log) {
        ArrayList<String> out = new ArrayList<>();
        try {
            ApplicationInfo ai = ctx.getPackageManager()
                    .getApplicationInfo(pkg, 0);
            if (ai.sourceDir != null) out.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) {
                for (String sp : ai.splitSourceDirs) {
                    if (sp != null) out.add(sp);
                }
            }
            log.append("APK files: ").append(out.size()).append("\n");
            for (String path : out) log.append("  ").append(path)
                    .append("\n");
        } catch (Exception e) {
            log.append("APK paths unreadable: ")
                    .append(e.getMessage()).append("\n");
        }
        return out;
    }

    static final class CloneResult {
        boolean ok;
        int userId = -1;
        String route = "";
        String message = "";
        boolean canTryDemo;
    }

    private static void logCmd(StringBuilder log, String[] argv,
                               ShellProbe.Result r) {
        log.append("$");
        for (String a : argv) log.append(' ').append(a);
        log.append("\n[exit ").append(r.exitCode).append("] ")
                .append((r.stdout + r.stderr).trim()).append('\n');
        if (!r.error.isEmpty()) {
            log.append("[error] ").append(r.error).append('\n');
        }
        if (r.timedOut) log.append("[timed out]\n");
    }

    private static ShellProbe.Result run(String label, long timeout,
                                         StringBuilder log,
                                         String... argv) {
        ShellProbe.Result r = ShellProbe.runCommand(label, timeout, argv);
        logCmd(log, argv, r);
        return r;
    }

    /** Is pkg installed for userId (shell-verified)? */
    static boolean installedFor(int userId, String pkg,
                                StringBuilder log) {
        ShellProbe.Result r = run("pm list packages verify", 30_000, log,
                "pm", "list", "packages", "--user",
                String.valueOf(userId), pkg);
        for (String line : r.stdout.split("\n")) {
            if (line.trim().equals("package:" + pkg)) return true;
        }
        return false;
    }

    /**
     * Force-clone pipeline (v0.7). Routes in order, each logged with
     * exact shell errors, stop at first verified success:
     *  1. pm install-existing --user <space> <pkg>
     *  2. session install of the real base + split APKs extracted
     *     from ApplicationInfo (install-create/write/commit for the
     *     target user; session abandoned on failure). Installer is
     *     NovaProfiles itself — honest, no Play-store impersonation,
     *     no Play Integrity / root-detection / banking bypass.
     * Verification: package must list for the target user.
     * Background thread.
     */
    static CloneResult forceClone(Context ctx, int spaceId, String pkg,
                                  StringBuilder log) {
        CloneResult res = new CloneResult();
        res.userId = spaceId;
        if (AppGuard.isProtected(pkg)) {
            res.message = "Protected core app — never cloned.";
            return res;
        }
        if (!PKG_OK.matcher(pkg).matches()) {
            res.message = "Bad package name.";
            return res;
        }
        if (spaceId <= 0) {
            res.message = "Clone Space not found yet.";
            return res;
        }
        log.append("== Force clone ").append(pkg)
                .append(" into user ").append(spaceId).append(" ==\n");

        // Route 1: install-existing.
        ShellProbe.Result r1 = run("pm install-existing clone", 60_000,
                log, "pm", "install-existing", "--user",
                String.valueOf(spaceId), pkg);
        if (r1.ok() && installedFor(spaceId, pkg, log)) {
            res.ok = true;
            res.route = "install-existing";
            res.message = "Cloned into Clone Space.";
            return res;
        }
        log.append("Route 1 (install-existing) refused — trying "
                + "session install of base + splits.\n");

        // Route 2: session install base + splits.
        List<String> apks = apkPaths(ctx, pkg, log);
        if (apks.isEmpty()) {
            res.message = "Android refused to clone this app and its "
                    + "APK files could not be read. Copy the Clone log "
                    + "and send it — it names the exact refusal.";
            res.canTryDemo = true;
            return res;
        }
        String session = null;
        try {
            ShellProbe.Result rc = run("pm install-create", 60_000, log,
                    "pm", "install-create", "--user",
                    String.valueOf(spaceId), "-r", "-g",
                    "-i", ctx.getPackageName());
            Matcher m = Pattern.compile("\\[(\\d+)\\]")
                    .matcher(rc.stdout + rc.stderr);
            if (rc.ok() && m.find()) session = m.group(1);
            if (session == null) {
                res.message = "Android refused to start a clone "
                        + "install session for this app. Exact error "
                        + "is in the Clone log.";
                res.canTryDemo = true;
                return res;
            }
            int idx = 0;
            for (String path : apks) {
                File f = new File(path);
                String splitName = idx == 0 ? "base.apk"
                        : f.getName();
                ShellProbe.Result rw = run("pm install-write",
                        180_000, log,
                        "pm", "install-write", "-S",
                        String.valueOf(f.length()), session,
                        splitName, path);
                if (!rw.ok()) {
                    res.message = "Clone install was refused while "
                            + "writing " + splitName
                            + ". Exact error is in the Clone log.";
                    res.canTryDemo = true;
                    return res;
                }
                idx++;
            }
            ShellProbe.Result rcommit = run("pm install-commit",
                    180_000, log, "pm", "install-commit", session);
            session = null; // commit consumes the session either way
            if (rcommit.ok() && installedFor(spaceId, pkg, log)) {
                res.ok = true;
                res.route = "session install (base + splits)";
                res.message = "Cloned into Clone Space "
                        + "(forced session install).";
                return res;
            }
            res.message = "Android refused the clone at commit: "
                    + firstLine((rcommit.stdout + rcommit.stderr)
                            .trim())
                    + " — full error in the Clone log.";
            res.canTryDemo = true;
            return res;
        } finally {
            if (session != null) {
                run("pm install-abandon", 30_000, log,
                        "pm", "install-abandon", session);
            }
        }
    }

    /** Base + split APK paths from ApplicationInfo, logged. */
    private static List<String> apkPaths(Context ctx, String pkg,
                                         StringBuilder log) {
        List<String> out = new ArrayList<>();
        try {
            ApplicationInfo ai = ctx.getPackageManager()
                    .getApplicationInfo(pkg, 0);
            if (ai.sourceDir != null) out.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) {
                for (String s : ai.splitSourceDirs) {
                    if (s != null) out.add(s);
                }
            }
            log.append("APK files: ").append(out.size())
                    .append(" (base + ")
                    .append(Math.max(0, out.size() - 1))
                    .append(" splits)\n");
            for (String path : out) {
                File f = new File(path);
                log.append("  ").append(path).append(" (")
                        .append(f.length()).append(" bytes, readable=")
                        .append(f.canRead()).append(")\n");
            }
        } catch (Exception e) {
            log.append("Could not read APK paths: ")
                    .append(e.getMessage()).append('\n');
        }
        return out;
    }

    /**
     * Route 3: alternate clone space — a demo profile (full user).
     * The clone opens after switching into that profile; it cannot
     * open from Owner like a Clone Space clone. Labelled honestly.
     * Background thread.
     */
    static CloneResult cloneIntoDemo(Context ctx, int demoId,
                                     String demoName, String pkg,
                                     StringBuilder log) {
        log.append("== Alternate space: demo profile ")
                .append(demoName).append(" (user ").append(demoId)
                .append(") ==\n");
        CloneResult res = forceClone(ctx, demoId, pkg, log);
        if (res.ok) {
            res.message = "Cloned into " + demoName
                    + ". Switch into " + demoName
                    + " to open it — demo-profile clones can't open "
                    + "from Owner.";
            rememberDemoClone(ctx, pkg, demoId);
        }
        return res;
    }

    static void rememberDemoClone(Context c, String pkg, int userId) {
        Set<String> set = new HashSet<>(
                prefs(c).getStringSet("demo_clones", new HashSet<>()));
        set.add(pkg + "|" + userId);
        prefs(c).edit().putStringSet("demo_clones", set).apply();
    }

    static Set<String> demoClones(Context c) {
        return new HashSet<>(
                prefs(c).getStringSet("demo_clones", new HashSet<>()));
    }

    static void forgetDemoClone(Context c, String pkg, int userId) {
        Set<String> set = demoClones(c);
        set.remove(pkg + "|" + userId);
        prefs(c).edit().putStringSet("demo_clones", set).apply();
    }

    private static String firstLine(String s) {
        if (s == null || s.isEmpty()) return "refused";
        String line = s.split("\n")[0].trim();
        return line.length() > 180 ? line.substring(0, 180) : line;
    }

    /** Background thread. Returns null on success. (Legacy wrapper.) */
    static String clone(Context ctx, int spaceId, String pkg,
                        StringBuilder log) {
        CloneResult r = forceClone(ctx, spaceId, pkg, log);
        return r.ok ? null : r.message;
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
                "Clone Space");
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
        if (pairingToken != null) {
            prefs(c).edit().putString("token", pairingToken).apply();
        }
        try {
            dpm.setProfileName(admin, "Clone Space");
        } catch (Exception ignored) {
        }
        // Cross-profile routes for our own agent (both directions:
        // Owner -> agent clone/remove/ping, agent -> Owner proof).
        try {
            for (String action : new String[]{ACTION_SELF_CLONE,
                    ACTION_SELF_REMOVE, ACTION_PING_OWNER,
                    ACTION_OWNER_VERIFIED}) {
                IntentFilter f = new IntentFilter(action);
                f.addCategory(Intent.CATEGORY_DEFAULT);
                dpm.addCrossProfileIntentFilter(admin, f,
                        DevicePolicyManager
                                .FLAG_PARENT_CAN_ACCESS_MANAGED
                                | DevicePolicyManager
                                        .FLAG_MANAGED_CAN_ACCESS_PARENT);
            }
        } catch (Exception ignored) {
        }
        try {
            c.getPackageManager().setComponentEnabledSetting(
                    new ComponentName(c, CloneAgentActivity.class),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Exception ignored) {
        }
        try {
            dpm.setProfileEnabled(admin);
        } catch (Exception ignored) {
        }
    }
}
