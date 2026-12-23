package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.os.UserManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * v0.5 one-click switching core, shared by the home cards, the Quick
 * Settings tile and the home-screen shortcut.
 *
 * Switch surface, and nothing else:
 *   am switch-user 0                  (back to Owner)
 *   am switch-user <demo user id>     (a demo profile discovered via
 *                                      `pm list users`, never 10/95/151)
 * Before entering a demo profile, NovaProfiles + Shizuku are silently
 * install-existing'd into it (idempotent) so the exit route is always
 * inside before the switch. No acknowledgements, no typed confirms.
 */
final class ProfileSwitcher {

    static final class Profile {
        int id;
        String systemName = "";
        int flags;
        boolean running;

        Profile(int id, String systemName, int flags, boolean running) {
            this.id = id;
            this.systemName = systemName;
            this.flags = flags;
            this.running = running;
        }

        boolean isOwner() {
            return id == 0;
        }

        boolean isDemo() {
            return id > 0 && !CreationProbe.isProtectedId(id)
                    && (flags & SwitchProbe.FLAG_DEMO) != 0
                    && (flags & SwitchProbe.FLAG_FULL) != 0;
        }
    }

    interface Done {
        /** ok=true when the switch command succeeded; message is plain words. */
        void onDone(boolean ok, String message);
    }

    private ProfileSwitcher() {
    }

    // ---- v0.9.1: stay in profile after reboot ----
    // Android always boots to Owner. When the user switches into a
    // demo profile we record it (Owner-side prefs); BootReceiver
    // returns there after the first unlock. Switching back to Owner
    // clears the record: initiated inside the demo profile, whose
    // prefs are separate, so a shell broadcast to user 0 clears the
    // Owner-side record (BootReceiver handles it).
    static final String ACTION_RETURNED_TO_OWNER =
            "com.ola1de.novaprofiles.action.RETURNED_TO_OWNER";

    static boolean stayAfterReboot(Context c) {
        return prefs(c).getBoolean("stay_after_reboot", true);
    }

    static void setStayAfterReboot(Context c, boolean on) {
        prefs(c).edit().putBoolean("stay_after_reboot", on).apply();
    }

    static int rebootProfileId(Context c) {
        return prefs(c).getInt("reboot_profile_id", -1);
    }

    static String rebootProfileName(Context c) {
        String n = prefs(c).getString("reboot_profile_name", "");
        return n == null ? "" : n;
    }

    static void clearRebootProfile(Context c) {
        prefs(c).edit().remove("reboot_profile_id")
                .remove("reboot_profile_name").apply();
    }

    static int currentUserId() {
        return Process.myUid() / 100000;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("novaprofiles", Context.MODE_PRIVATE);
    }

    /** System name of the user we are currently inside, if readable. */
    static String currentSystemName(Context c) {
        try {
            UserManager um = (UserManager) c.getSystemService(Context.USER_SERVICE);
            if (um != null) {
                String n = um.getUserName();
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) {
        }
        int me = currentUserId();
        if (me == 0) return "Owner";
        if (me == 11) return "NovaTest"; // created 22 Dec 2026, Stage 3a
        return "Profile " + me;
    }

    /**
     * Profiles we can show without shell access: Owner, the current user,
     * the persisted created user (v0.3 record survives install-over) and
     * the last discovered list cached in prefs.
     */
    static List<Profile> knownProfiles(Context c) {
        List<Profile> out = new ArrayList<>();
        out.add(new Profile(0, "Owner", SwitchProbe.FLAG_FULL, currentUserId() == 0));
        SharedPreferences p = prefs(c);
        String raw = p.getString("known_profiles", "");
        if (raw != null) {
            for (String line : raw.split("\n")) {
                String[] parts = line.split("\\|", 3);
                if (parts.length < 2) continue;
                try {
                    int id = Integer.parseInt(parts[0]);
                    int flags = parts.length == 3 ? Integer.parseInt(parts[2]) : 0;
                    addIfDemo(out, new Profile(id, parts[1], flags, false));
                } catch (Exception ignored) {
                }
            }
        }
        int created = p.getInt("created_user_id", -1);
        if (created > 0) {
            String name = p.getString("created_user_name", "NovaTest");
            addIfDemo(out, new Profile(created,
                    name == null ? "NovaTest" : name,
                    SwitchProbe.FLAG_FULL | SwitchProbe.FLAG_DEMO, false));
        }
        int me = currentUserId();
        if (me != 0) {
            Profile cur = find(out, me);
            if (cur == null) {
                out.add(new Profile(me, currentSystemName(c),
                        SwitchProbe.FLAG_FULL | SwitchProbe.FLAG_DEMO, true));
            } else {
                cur.running = true;
                cur.systemName = currentSystemName(c);
            }
        }
        sort(out);
        return out;
    }

    private static void addIfDemo(List<Profile> out, Profile p) {
        if (!p.isDemo() || find(out, p.id) != null) return;
        out.add(p);
    }

    static Profile find(List<Profile> list, int id) {
        for (Profile p : list) if (p.id == id) return p;
        return null;
    }

    private static void sort(List<Profile> list) {
        Collections.sort(list, (a, b) -> Integer.compare(a.id, b.id));
    }

    static void cacheProfiles(Context c, List<Profile> profiles) {
        StringBuilder sb = new StringBuilder();
        for (Profile p : profiles) {
            if (!p.isDemo()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(p.id).append('|')
                    .append(p.systemName.replace("|", "").replace("\n", ""))
                    .append('|').append(p.flags);
        }
        prefs(c).edit().putString("known_profiles", sb.toString()).apply();
    }

    /**
     * Discover real profiles via `pm list users` (background thread only;
     * Shizuku must be running + granted). Returns null when the shell
     * could not be read, so callers keep the known list.
     */
    static List<Profile> discover(Context c) {
        ShellProbe.Result r = SwitchProbe.listUsers("List users");
        if (!r.ok()) return null;
        List<Profile> out = new ArrayList<>();
        out.add(new Profile(0, "Owner", SwitchProbe.FLAG_FULL, currentUserId() == 0));
        for (SwitchProbe.UserLine u : SwitchProbe.parseUsers(r.stdout)) {
            Profile p = new Profile(u.id,
                    u.name == null || u.name.isEmpty() ? "Profile " + u.id : u.name,
                    u.flags, u.running);
            addIfDemo(out, p);
        }
        int me = currentUserId();
        if (me != 0 && find(out, me) == null) {
            // We are inside a user the filter missed; never hide "here".
            out.add(new Profile(me, currentSystemName(c),
                    SwitchProbe.FLAG_FULL | SwitchProbe.FLAG_DEMO, true));
        }
        sort(out);
        cacheProfiles(c, out);
        return out;
    }

    /** Display name: local rename (Owner side only), else system name. */
    static String displayName(Context c, Profile p) {
        if (currentUserId() == 0) {
            String renamed = prefs(c).getString("display_name_" + p.id, "");
            if (renamed != null && !renamed.trim().isEmpty()) return renamed.trim();
        }
        return p.systemName;
    }

    static void rename(Context c, int id, String name) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (name == null || name.trim().isEmpty()) {
            e.remove("display_name_" + id);
        } else {
            e.putString("display_name_" + id, name.trim());
        }
        e.apply();
    }

    /** The profile a one-tap toggle should go to, from the known list. */
    static Profile toggleTarget(Context c, List<Profile> profiles) {
        int me = currentUserId();
        if (me != 0) return find(profiles, 0);
        int last = prefs(c).getInt("last_profile_id", -1);
        Profile p = last > 0 ? find(profiles, last) : null;
        if (p != null && p.isDemo()) return p;
        for (Profile q : profiles) if (q.isDemo()) return q;
        return null;
    }

    static String toggleTargetName(Context c) {
        Profile t = toggleTarget(c, knownProfiles(c));
        return t == null ? null : displayName(c, t);
    }

    /**
     * Switch now (background thread only; Shizuku running + granted).
     * Target must be Owner (0) or a demo profile. Entering a demo profile
     * first silently installs the exit apps into it.
     */
    static String switchNow(Context c, Profile target) {
        int me = currentUserId();
        if (target == null) return "No other profile found yet.";
        if (target.id == me) return null; // already here
        if (target.id != 0 && !target.isDemo()) {
            return "That profile can't be switched to from here.";
        }
        if (target.id != 0) {
            ShellProbe.Result a = CreationProbe.installExisting(
                    target.id, SwitchProbe.SELF_PKG);
            if (!a.ok()) {
                return "Couldn't prepare " + target.systemName
                        + " for switching. Tap to try again.";
            }
            // v0.6: engine is built into NovaProfiles itself, so only
            // NovaProfiles needs to exist inside the target profile.
            // External Shizuku is best-effort for fallback only.
            CreationProbe.installExisting(target.id, Probe.SHIZUKU_PKG);
        }
        ShellProbe.Result r = target.id == 0
                ? SwitchProbe.switchToOwner()
                : SwitchProbe.switchToTestUser(target.id);
        if (!r.ok() || r.stderr.toLowerCase(java.util.Locale.US).contains("error")) {
            return "Switching to " + target.systemName
                    + " didn't work. Tap to try again.";
        }
        if (target.id != 0) {
            prefs(c).edit().putInt("last_profile_id", target.id)
                    .putInt("reboot_profile_id", target.id)
                    .putString("reboot_profile_name", target.systemName)
                    .apply();
        } else {
            clearRebootProfile(c);
            if (me != 0) {
                // Owner-side record lives in Owner's prefs; ask the
                // shell to tell Owner we came back (best effort).
                ShellProbe.runCommand("Clear reboot-return record",
                        15000, "am", "broadcast", "--user", "0",
                        "-a", ACTION_RETURNED_TO_OWNER,
                        "-p", SwitchProbe.SELF_PKG);
            }
        }
        return null; // success
    }

    /** Create a new demo profile + install exit apps (background only). */
    static Profile createDemo(Context c, String rawName, String[] errorOut) {
        String name = CreationProbe.sanitiseName(rawName);
        ShellProbe.Result r = CreationProbe.attempt(2, name);
        if (!CreationProbe.succeeded(r)) {
            String err = (r.stderr + " " + r.stdout).trim();
            errorOut[0] = err.toLowerCase(java.util.Locale.US).contains("maximum")
                    ? "Profile limit reached — this phone allows 3 of these profiles."
                    : "Couldn't create the profile. " + firstLine(err);
            return null;
        }
        int id = CreationProbe.parseCreatedId(r);
        if (id <= 0 || CreationProbe.isProtectedId(id)) {
            errorOut[0] = "Profile was created but its id couldn't be read. "
                    + "Check More → Probe.";
            return null;
        }
        CreationProbe.installExisting(id, SwitchProbe.SELF_PKG);
        CreationProbe.installExisting(id, Probe.SHIZUKU_PKG);
        Profile p = new Profile(id, name,
                SwitchProbe.FLAG_FULL | SwitchProbe.FLAG_DEMO, false);
        List<Profile> known = knownProfiles(c);
        addIfDemo(known, p);
        sort(known);
        cacheProfiles(c, known);
        prefs(c).edit()
                .putInt("created_user_id", id)
                .putString("created_user_name", name)
                .putString("created_user_type", "Demo")
                .putBoolean("creation_succeeded", true)
                .apply();
        return p;
    }

    private static String firstLine(String s) {
        if (s == null || s.isEmpty()) return "";
        String line = s.split("\n")[0].trim();
        return line.length() > 140 ? line.substring(0, 140) : line;
    }
}
