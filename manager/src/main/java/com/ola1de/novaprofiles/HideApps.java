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

    /** Background thread. Returns null on success, else plain reason. */
    static String hide(Context ctx, String pkg, String label,
                       StringBuilder log) {
        if (AppGuard.isProtected(pkg)) {
            return "Protected core app — NovaProfiles never hides this.";
        }
        if (!PKG_OK.matcher(pkg).matches()) return "Bad package name.";
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = ShellProbe.runCommand("pm hide", 30_000,
                "pm", "hide", "--user", String.valueOf(me), pkg);
        log.append("$ pm hide --user ").append(me).append(' ').append(pkg)
                .append("\n[exit ").append(r.exitCode).append("] ")
                .append((r.stdout + r.stderr).trim()).append('\n');
        if (r.ok() && r.stdout.toLowerCase(java.util.Locale.US)
                .contains("hidden")) {
            remember(ctx, pkg, label, "hide");
            return null;
        }
        ShellProbe.Result d = ShellProbe.runCommand("pm disable-user",
                30_000, "pm", "disable-user", "--user",
                String.valueOf(me), pkg);
        log.append("$ pm disable-user --user ").append(me).append(' ')
                .append(pkg).append("\n[exit ").append(d.exitCode)
                .append("] ").append((d.stdout + d.stderr).trim())
                .append('\n');
        if (d.ok()) {
            remember(ctx, pkg, label, "disable");
            return null;
        }
        return "Android refused to hide " + label + ": "
                + firstLine((d.stdout + d.stderr).trim());
    }

    /** Background thread. Returns null on success. */
    static String unhide(Context ctx, String pkg, String method,
                         StringBuilder log) {
        int me = ProfileSwitcher.currentUserId();
        ShellProbe.Result r = ShellProbe.runCommand("pm unhide", 30_000,
                "pm", "unhide", "--user", String.valueOf(me), pkg);
        log.append("$ pm unhide --user ").append(me).append(' ').append(pkg)
                .append("\n[exit ").append(r.exitCode).append("] ")
                .append((r.stdout + r.stderr).trim()).append('\n');
        ShellProbe.Result e = ShellProbe.runCommand("pm enable", 30_000,
                "pm", "enable", "--user", String.valueOf(me), pkg);
        log.append("$ pm enable --user ").append(me).append(' ').append(pkg)
                .append("\n[exit ").append(e.exitCode).append("] ")
                .append((e.stdout + e.stderr).trim()).append('\n');
        if (r.ok() || e.ok()) {
            forget(ctx, pkg);
            return null;
        }
        return "Couldn't unhide " + pkg + ": "
                + firstLine((e.stdout + e.stderr).trim());
    }

    private static String firstLine(String s) {
        if (s == null || s.isEmpty()) return "refused";
        String line = s.split("\n")[0].trim();
        return line.length() > 160 ? line.substring(0, 160) : line;
    }
}
