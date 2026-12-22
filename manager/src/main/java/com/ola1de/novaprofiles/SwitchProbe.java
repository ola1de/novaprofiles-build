package com.ola1de.novaprofiles;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 3b switch/exit (22 Dec 2026). User 11 "NovaTest" was created in
 * Stage 3a as a DEMO-type full user:
 *   UserInfo{11:NovaTest:600}
 * Flags are printed in hex. AOSP UserInfo values (verified against
 * frameworks/base UserInfo.java, which states flag values cannot change):
 *   FLAG_EPHEMERAL = 0x100  (removed after leaving the foreground)
 *   FLAG_DEMO      = 0x200  ("for demo purposes only and can be
 *                            removed at any time")
 *   FLAG_FULL      = 0x400  (non-profile human user)
 *   FLAG_INITIALIZED = 0x10 (gone through first-time initialization)
 * So 0x600 = FLAG_FULL | FLAG_DEMO. There is NO ephemeral bit, so the
 * user is not auto-removed on leaving the foreground by that mechanism,
 * and no INITIALIZED bit yet because it has never been entered — first
 * entry may run a setup wizard. Demo caveat stands: a demo user is a
 * retail-display type and the system may remove it; treat NovaTest as a
 * test user, not a permanent home, until persistence is proven.
 *
 * The complete switch surface of this stage, and nothing else:
 *   am switch-user <persisted created id>   (Owner -> test user)
 *   am switch-user 0                        (test user -> Owner)
 * plus reads (pm list users, pm list packages --user <id>) and
 * installing the two exit apps into the created user. Users 10
 * (NovaClone), 95 (DUAL_APP) and 151 (Secure Folder) are hard-protected:
 * this app never switches to them and never removes them.
 */
final class SwitchProbe {

    static final String SELF_PKG = "com.ola1de.novaprofiles";

    // AOSP UserInfo flag values (see class comment).
    static final int FLAG_INITIALIZED = 0x10;
    static final int FLAG_EPHEMERAL = 0x100;
    static final int FLAG_DEMO = 0x200;
    static final int FLAG_FULL = 0x400;

    private SwitchProbe() {
    }

    static final class UserLine {
        int id = -1;
        String name = "";
        int flags = -1;
        boolean running;
        String raw = "";
    }

    /** Parse `pm list users` output lines: UserInfo{id:name:hexflags} [running] */
    static List<UserLine> parseUsers(String stdout) {
        List<UserLine> out = new ArrayList<>();
        if (stdout == null) return out;
        Pattern p = Pattern.compile(
                "UserInfo\\{(\\d+):([^:]*):([0-9a-fA-F]+)\\}(\\s+running)?");
        for (String line : stdout.split("\n")) {
            Matcher m = p.matcher(line);
            if (!m.find()) continue;
            UserLine u = new UserLine();
            u.raw = line.trim();
            try {
                u.id = Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
            u.name = m.group(2);
            try {
                u.flags = Integer.parseInt(m.group(3), 16);
            } catch (Exception ignored) {
            }
            u.running = m.group(4) != null;
            out.add(u);
        }
        return out;
    }

    static UserLine findUser(List<UserLine> users, int id) {
        for (UserLine u : users) if (u.id == id) return u;
        return null;
    }

    /** Plain-language flag decode, e.g. for 0x600. */
    static String decodeFlags(int flags) {
        if (flags < 0) return "flags not readable";
        StringBuilder sb = new StringBuilder();
        sb.append("0x").append(Integer.toHexString(flags)).append(" = ");
        List<String> parts = new ArrayList<>();
        if ((flags & FLAG_FULL) != 0) parts.add("FULL (whole separate user)");
        if ((flags & FLAG_DEMO) != 0) {
            parts.add("DEMO (retail type, system may remove it)");
        }
        if ((flags & FLAG_EPHEMERAL) != 0) {
            parts.add("EPHEMERAL (removed after leaving foreground)");
        }
        if ((flags & FLAG_INITIALIZED) != 0) {
            parts.add("INITIALIZED (entered before)");
        }
        if (parts.isEmpty()) parts.add("no FULL/DEMO/EPHEMERAL/INITIALIZED bits");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" + ");
            sb.append(parts.get(i));
        }
        if ((flags & FLAG_EPHEMERAL) == 0) {
            sb.append("; no ephemeral bit, so leaving it should not "
                    + "auto-delete it");
        }
        if ((flags & FLAG_INITIALIZED) == 0) {
            sb.append("; not initialized yet, first entry may show setup");
        }
        return sb.toString();
    }

    static ShellProbe.Result listUsers(String label) {
        return ShellProbe.runCommand(label, 20000, "pm", "list", "users");
    }

    static ShellProbe.Result listPackagesForUser(int userId) {
        return ShellProbe.runCommand(
                "Packages installed for user " + userId, 60000,
                "pm", "list", "packages", "--user", String.valueOf(userId));
    }

    /** True when `pm list packages` output contains the exact package. */
    static boolean packageListed(String stdout, String pkg) {
        if (stdout == null) return false;
        for (String line : stdout.split("\n")) {
            if (line.trim().equals("package:" + pkg)) return true;
        }
        return false;
    }

    /**
     * Owner -> test user. Only ever called with the id this app created
     * and persisted in Stage 3a; protected ids are refused here too.
     */
    static ShellProbe.Result switchToTestUser(int userId) {
        if (userId <= 0 || CreationProbe.isProtectedId(userId)) {
            ShellProbe.Result r = new ShellProbe.Result(
                    "Refused switch", "(not run)");
            r.error = "Refused: user " + userId + " is protected; this app "
                    + "only switches to the test user it created.";
            return r;
        }
        return ShellProbe.runCommand(
                "Switch to test user " + userId, 60000,
                "am", "switch-user", String.valueOf(userId));
    }

    /** Test user -> Owner. The only way back this app ever runs. */
    static ShellProbe.Result switchToOwner() {
        return ShellProbe.runCommand(
                "Exit to Owner (user 0)", 60000,
                "am", "switch-user", "0");
    }
}
