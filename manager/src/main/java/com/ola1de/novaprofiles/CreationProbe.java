package com.ola1de.novaprofiles;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 3a creation probe (user decision 22 Dec 2026: "Shell creation
 * probe — create only, no switch").
 *
 * The complete command surface of this stage, and nothing else:
 *   1. pm create-user <name>                                   (secondary)
 *   2. pm create-user --guest <name>                           (guest)
 *   3. pm create-user --user-type android.os.usertype.full.DEMO <name>
 *   plus verification reads (pm list users), installing the two exit
 *   apps into a user this app created (pm install-existing), and
 *   removing only that same created user (pm remove-user).
 *
 * Switching lives in SwitchProbe (Stage 3b) and only ever targets
 * the persisted created id or Owner (0).
 * Attempts run one at a time from MainActivity, each behind its own
 * confirm dialog showing the exact command, and stop at first success.
 *
 * MAINTENANCE_MODE is deliberately never attempted: it is Samsung's
 * repair-mode user, whose apps and data are deleted when the mode is
 * exited — the opposite of a permanent profile.
 */
final class CreationProbe {

    static final String TYPE_SECONDARY = "Secondary";
    static final String TYPE_GUEST = "Guest";
    static final String TYPE_DEMO = "Demo";

    static final String[] ATTEMPT_TYPES = {TYPE_SECONDARY, TYPE_GUEST, TYPE_DEMO};

    static final String[] ATTEMPT_WHY = {
            "The real thing: a full secondary user — a whole separate phone. "
                    + "Samsung capped SECONDARY at maxAllowed 0 on this A56, so "
                    + "this may be refused; the exact error is the evidence.",
            "Guest is disabled as a type on One UI 9, and guest data can be "
                    + "wiped when a session ends. Tried second because it was "
                    + "the classic Samsung workaround on One UI 8.0 and lower.",
            "Demo is enabled with maxAllowed 3 on this A56 — the widest crack "
                    + "Samsung left. A demo user is a full user, but it is "
                    + "meant for retail display and can be removed by the "
                    + "system; treat a success as a test, not a home."
    };

    private CreationProbe() {
    }

    /** Sanitised profile name: [A-Za-z0-9_-]{1,24}, default NovaTest. */
    static String sanitiseName(String raw) {
        if (raw == null) return "NovaTest";
        String s = raw.trim().replaceAll("[^A-Za-z0-9_-]", "");
        if (s.length() > 24) s = s.substring(0, 24);
        return s.isEmpty() ? "NovaTest" : s;
    }

    static boolean isValidName(String raw) {
        return raw != null && raw.trim().matches("[A-Za-z0-9_-]{1,24}");
    }

    /** Exact argv for attempt index 0..2. Name must already be sanitised. */
    static String[] attemptArgv(int index, String name) {
        switch (index) {
            case 0:
                return new String[]{"pm", "create-user", name};
            case 1:
                return new String[]{"pm", "create-user", "--guest", name};
            default:
                return new String[]{"pm", "create-user", "--user-type",
                        "android.os.usertype.full.DEMO", name};
        }
    }

    static String display(String[] argv) {
        StringBuilder sb = new StringBuilder();
        for (String a : argv) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(a);
        }
        return sb.toString();
    }

    static ShellProbe.Result attempt(int index, String name) {
        return ShellProbe.runCommand(
                "Create attempt " + (index + 1) + " (" + ATTEMPT_TYPES[index] + ")",
                90000, attemptArgv(index, name));
    }

    static ShellProbe.Result listUsers(String label) {
        return ShellProbe.runCommand(label, 20000, "pm", "list", "users");
    }

    static ShellProbe.Result installExisting(int userId, String pkg) {
        return ShellProbe.runCommand(
                "Install " + pkg + " into user " + userId,
                90000, "pm", "install-existing", "--user",
                String.valueOf(userId), pkg);
    }

    /** Stop a running profile before removal (v0.9.1). */
    static ShellProbe.Result stopUser(int userId) {
        return ShellProbe.runCommand(
                "Stop profile user " + userId,
                60000, "am", "stop-user", "-f", String.valueOf(userId));
    }

    static ShellProbe.Result removeUser(int userId) {
        return ShellProbe.runCommand(
                "Remove test user " + userId,
                90000, "pm", "remove-user", String.valueOf(userId));
    }

    /**
     * Parse the created user id from pm output, e.g.
     * "Success: created user id 11". Returns -1 when not found.
     */
    static int parseCreatedId(ShellProbe.Result r) {
        if (r == null) return -1;
        String text = r.stdout + "\n" + r.stderr;
        Matcher m = Pattern.compile("created user id\\s+(\\d+)",
                Pattern.CASE_INSENSITIVE).matcher(text);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
        }
        m = Pattern.compile("user id[:\\s]+(\\d+)",
                Pattern.CASE_INSENSITIVE).matcher(text);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    static boolean succeeded(ShellProbe.Result r) {
        return r != null && r.error.isEmpty() && !r.timedOut && r.exitCode == 0
                && !r.stdout.toLowerCase(java.util.Locale.US).contains("error")
                && !r.stderr.toLowerCase(java.util.Locale.US).contains("error");
    }

    /** Ids this app must never offer to remove: pre-existing users. */
    static boolean isProtectedId(int id) {
        return id <= 0 || id == 10 || id == 95 || id == 151;
    }

    /** One log block: command, exit, stdout, stderr. */
    static String logBlock(ShellProbe.Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("$ ").append(r.command).append('\n');
        sb.append("[exit ").append(r.exitCode == Integer.MIN_VALUE
                ? "?" : String.valueOf(r.exitCode));
        if (r.timedOut) sb.append(" · TIMED OUT");
        if (!r.error.isEmpty()) sb.append(" · error: ").append(r.error);
        sb.append("]\n");
        sb.append(r.stdout.isEmpty() ? "(no stdout)\n"
                : r.stdout.endsWith("\n") ? r.stdout : r.stdout + "\n");
        if (!r.stderr.trim().isEmpty()) {
            sb.append("[stderr]\n")
                    .append(r.stderr.endsWith("\n") ? r.stderr : r.stderr + "\n");
        }
        return sb.toString();
    }
}
