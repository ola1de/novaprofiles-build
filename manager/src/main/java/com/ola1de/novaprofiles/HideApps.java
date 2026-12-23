package com.ola1de.novaprofiles;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Hide Apps (v0.6): hide an app from the launcher in the current
 * profile via the engine. Tries `pm hide` first (package-manager
 * hidden state; data preserved, app cannot be launched normally);
 * shell may be refused on some builds, so falls back to
 * `pm disable-user --user <me>`. Unhide reverses with `pm unhide`
 * then `pm enable`. Core denylist shared with App Guard.
 */
final class HideApps {

    private static final Pattern PKG_OK =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");

    private HideApps() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("hideapps", Context.MODE_PRIVATE);
    }

    static List<String[]> hidden(Context c) {
        List<String[]> out = new ArrayList<>();
        for (String s : prefs(c).getStringSet("hidden", new HashSet<>())) {
            String[] parts = s.split("\\|", 3);
            if (parts.length == 3) out.add(parts);
        }
        out.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    private static void remember(Context c, String pkg, String label,
                                 String method) {
        Set<String> set = new HashSet<>(
                prefs(c).getStringSet("hidden", new HashSet<>()));
        set.removeIf(s -> s.startsWith(pkg + "|"));
        set.add(pkg + "|" + label + "|" + method);
        prefs(c).edit().putStringSet("hidden", set).apply();
    }

    private static void forget(Context c, String pkg) {
        Set<String> set = new HashSet<>(
                prefs(c).getStringSet("hidden", new HashSet<>()));
        set.removeIf(s -> s.startsWith(pkg + "|"));
        prefs(c).edit().putStringSet("hidden", set).apply();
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
    }

    private static ShellProbe.Result run(String label,
                                         StringBuilder log,
                                         String... argv) {
        ShellProbe.Result r =
                ShellProbe.runCommand(label, 30_000, argv);
        logCmd(log, argv, r);
        return r;
    }

    /**
     * Read back the real state: dumpsys package per-user hidden flag
     * and the disabled-packages list. Returns "hidden", "disabled",
     * "visible" or "unknown". Background thread.
     */
    static String stateOf(int userId, String pkg, StringBuilder log) {
        ShellProbe.Result d = run("dumpsys package verify", log,
                "dumpsys", "package", pkg);
        // Per-user block: "User <id>: ... hidden=true/false ..."
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "User " + userId + ":.*?hidden=(true|false)",
                java.util.regex.Pattern.DOTALL)
                .matcher(d.stdout);
        boolean hidden = false;
        boolean sawUser = false;
        if (m.find()) {
            sawUser = true;
            hidden = "true".equals(m.group(1));
        }
        log.append("verify: user ").append(userId)
                .append(" hidden=").append(sawUser ? hidden : "?")
                .append('\n');
        if (hidden) return "hidden";
        ShellProbe.Result dis = run("pm list disabled verify", log,
                "pm", "list", "packages", "-d", "--user",
                String.valueOf(userId), pkg);
        for (String line : dis.stdout.split("\n")) {
            if (line.trim().equals("package:" + pkg)) {
                log.append("verify: disabled for user ")
                        .append(userId).append('\n');
                return "disabled";
            }
        }
        return sawUser ? "visible" : "unknown";
    }

    /** Background thread. Returns null on verified success. */
    static String hide(Context ctx, String pkg, String label,
                       StringBuilder log) {
        if (AppGuard.isProtected(pkg)) {
            return "Protected core app — NovaProfiles never hides this.";
        }
        if (!PKG_OK.matcher(pkg).matches()) return "Bad package name.";
        int me = ProfileSwitcher.currentUserId();
        log.append("== Hide ").append(pkg).append(" (user ")
                .append(me).append(") ==\n");
        ShellProbe.Result r = run("pm hide", log,
                "pm", "hide", "--user", String.valueOf(me), pkg);
        String state = stateOf(me, pkg, log);
        if ("hidden".equals(state)) {
            remember(ctx, pkg, label, "hide");
            return null;
        }
        log.append("pm hide did not verify (state=").append(state)
                .append(") — trying disable-user.\n");
        ShellProbe.Result d = run("pm disable-user", log,
                "pm", "disable-user", "--user",
                String.valueOf(me), pkg);
        state = stateOf(me, pkg, log);
        if ("disabled".equals(state) || "hidden".equals(state)) {
            remember(ctx, pkg, label, "disable");
            return null;
        }
        return "Android refused to hide " + label + ": "
                + firstLine((d.stdout + d.stderr).trim())
                + " — exact errors in the Hide log (Copy Hide log).";
    }

    /** Background thread. Returns null on verified success. */
    static String unhide(Context ctx, String pkg, String method,
                         StringBuilder log) {
        int me = ProfileSwitcher.currentUserId();
        log.append("== Unhide ").append(pkg).append(" (user ")
                .append(me).append(") ==\n");
        run("pm unhide", log,
                "pm", "unhide", "--user", String.valueOf(me), pkg);
        run("pm enable", log,
                "pm", "enable", "--user", String.valueOf(me), pkg);
        String state = stateOf(me, pkg, log);
        if ("visible".equals(state)) {
            forget(ctx, pkg);
            return null;
        }
        return "Couldn't unhide " + pkg + " (state=" + state
                + ") — exact errors in the Hide log.";
    }

    /** Restart the One UI launcher so hidden icons vanish at once. */
    static String refreshLauncher(StringBuilder log) {
        ShellProbe.Result r = run("refresh launcher", log,
                "am", "force-stop", "com.sec.android.app.launcher");
        return r.ok() ? null
                : "Launcher refresh refused: "
                        + firstLine((r.stdout + r.stderr).trim());
    }

    private static String firstLine(String s) {
        if (s == null || s.isEmpty()) return "refused";
        String line = s.split("\n")[0].trim();
        return line.length() > 160 ? line.substring(0, 160) : line;
    }
}
