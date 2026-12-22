package com.ola1de.novaprofiles;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 2 read-only shell diagnostics through Shizuku.
 *
 * HARD ALLOWLIST for the shell probe: the only diagnostic commands are
 * the fixed argv arrays below, all reads. There is no free-form command
 * input anywhere in the app. Stage 3a creation attempts live in
 * CreationProbe and reach the process runner through runCommand() with
 * their own fixed argv; Stage 3b switching lives in SwitchProbe and
 * only ever targets the persisted created id or Owner (0).
 */
final class ShellProbe {

    static final class Result {
        final String label;
        final String command;
        int exitCode = Integer.MIN_VALUE;
        String stdout = "";
        String stderr = "";
        boolean timedOut;
        String error = "";

        Result(String label, String command) {
            this.label = label;
            this.command = command;
        }

        boolean ok() {
            return error.isEmpty() && !timedOut && exitCode == 0;
        }
    }

    private static final class Spec {
        final String label;
        final String[] argv;
        final long timeoutMs;
        final String[] lineFilter; // keep only lines containing any term (lowercase)

        Spec(String label, long timeoutMs, String[] lineFilter, String... argv) {
            this.label = label;
            this.timeoutMs = timeoutMs;
            this.lineFilter = lineFilter;
            this.argv = argv;
        }

        String display() {
            StringBuilder sb = new StringBuilder();
            for (String a : argv) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(a);
            }
            return sb.toString();
        }
    }

    /** The complete allowlist. Nothing else can run. */
    private static final Spec[] ALLOWLIST = {
            new Spec("Users (package manager view)", 15000, null,
                    "pm", "list", "users"),
            new Spec("User service dump (full)", 25000, null,
                    "dumpsys", "user"),
            new Spec("Property: fw.max_users", 10000, null,
                    "getprop", "fw.max_users"),
            new Spec("Property: One UI version", 10000, null,
                    "getprop", "ro.build.version.oneui"),
            new Spec("Users (cmd view, if available)", 15000, null,
                    "cmd", "user", "list"),
            new Spec("Packages matching legacy / securefolder / dual / knox",
                    30000,
                    new String[]{"legacy", "securefolder", "dual", "knox"},
                    "pm", "list", "packages"),
            new Spec("Wireless debugging setting", 10000, null,
                    "settings", "get", "global", "adb_wifi_enabled"),
            new Spec("Current user", 10000, null,
                    "am", "get-current-user"),
    };

    private static final int MAX_OUTPUT_CHARS = 240000;

    interface Progress {
        void onCommand(String label, int index, int total);
    }

    /** Run every allowlisted command in order. Call from a background thread. */
    static List<Result> runAll(Progress progress) {
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < ALLOWLIST.length; i++) {
            Spec spec = ALLOWLIST[i];
            if (progress != null) progress.onCommand(spec.label, i, ALLOWLIST.length);
            out.add(runOne(spec));
        }
        return out;
    }

    /** Run one fixed argv (Stage 3a creation probe). Background thread only. */
    static Result runCommand(String label, long timeoutMs, String... argv) {
        return runOne(new Spec(label, timeoutMs, null, argv));
    }

    private static Result runOne(Spec spec) {
        Result r = new Result(spec.label, spec.display());
        ShizukuClient.RemoteProcess proc;
        try {
            proc = ShizukuClient.newProcess(spec.argv);
        } catch (Exception e) {
            r.error = ShizukuClient.describe(e);
            return r;
        }
        try {
            proc.closeStdin();
            StreamDrain outDrain = new StreamDrain(proc.stdout());
            StreamDrain errDrain = new StreamDrain(proc.stderr());
            outDrain.start();
            errDrain.start();

            final int[] exit = {Integer.MIN_VALUE};
            final Exception[] waitError = {null};
            Thread waiter = new Thread(() -> {
                try {
                    exit[0] = proc.waitFor();
                } catch (Exception e) {
                    waitError[0] = e;
                }
            });
            waiter.setDaemon(true);
            waiter.start();
            waiter.join(spec.timeoutMs);
            if (waiter.isAlive()) {
                r.timedOut = true;
                proc.destroy();
                waiter.join(2000);
            }
            outDrain.join(3000);
            errDrain.join(3000);
            r.exitCode = exit[0];
            r.stdout = cap(outDrain.text());
            r.stderr = cap(errDrain.text());
            if (waitError[0] != null && r.exitCode == Integer.MIN_VALUE) {
                r.error = ShizukuClient.describe(waitError[0]);
            }
        } catch (Exception e) {
            r.error = ShizukuClient.describe(e);
            try {
                proc.destroy();
            } catch (Exception ignored) {
            }
        }
        if (spec.lineFilter != null && !r.stdout.isEmpty()) {
            r.stdout = filterLines(r.stdout, spec.lineFilter);
        }
        return r;
    }

    private static String cap(String s) {
        if (s.length() <= MAX_OUTPUT_CHARS) return s;
        return s.substring(0, MAX_OUTPUT_CHARS) + "\n…[truncated by NovaProfiles]";
    }

    private static String filterLines(String text, String[] terms) {
        StringBuilder sb = new StringBuilder();
        int total = 0, kept = 0;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            total++;
            String low = line.toLowerCase(Locale.US);
            for (String term : terms) {
                if (low.contains(term)) {
                    sb.append(line.trim()).append('\n');
                    kept++;
                    break;
                }
            }
        }
        sb.append("[filtered: ").append(kept).append(" of ").append(total)
                .append(" packages matched]\n");
        return sb.toString();
    }

    private static final class StreamDrain extends Thread {
        private final InputStream in;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        StreamDrain(InputStream in) {
            this.in = in;
            setDaemon(true);
        }

        @Override
        public void run() {
            if (in == null) return;
            byte[] chunk = new byte[8192];
            try {
                int n;
                while ((n = in.read(chunk)) > 0) {
                    synchronized (buf) {
                        if (buf.size() < MAX_OUTPUT_CHARS * 2) {
                            buf.write(chunk, 0, n);
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }

        String text() {
            synchronized (buf) {
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        }
    }

    // ---------- copy-all text ----------

    static String fullText(List<Result> results, String interpretation) {
        StringBuilder sb = new StringBuilder();
        sb.append("NovaProfiles v0.3 shell probe (read-only)\n");
        sb.append("- Shizuku server: ").append(ShizukuClient.serverSummary())
                .append(" · permission granted=")
                .append(ShizukuClient.permissionGrantedCached()).append('\n');
        for (Result r : results) {
            sb.append("\n$ ").append(r.command).append('\n');
            sb.append("[exit ").append(r.exitCode == Integer.MIN_VALUE
                    ? "?" : String.valueOf(r.exitCode));
            if (r.timedOut) sb.append(" · TIMED OUT");
            if (!r.error.isEmpty()) sb.append(" · error: ").append(r.error);
            sb.append("]\n");
            sb.append(r.stdout.isEmpty() ? "(no stdout)\n" : ensureNl(r.stdout));
            if (!r.stderr.trim().isEmpty()) {
                sb.append("[stderr]\n").append(ensureNl(r.stderr));
            }
        }
        if (interpretation != null && !interpretation.isEmpty()) {
            sb.append("\nInterpretation\n").append(interpretation).append('\n');
        }
        return sb.toString();
    }

    private static String ensureNl(String s) {
        return s.endsWith("\n") ? s : s + "\n";
    }

    /** Short UI preview: first lines, with a note that copy has the full text. */
    static String preview(Result r, int maxLines) {
        String text = r.stdout.trim();
        if (text.isEmpty()) {
            text = r.stderr.trim().isEmpty() ? "(no output)" : "[stderr] " + r.stderr.trim();
        }
        String[] lines = text.split("\n");
        if (lines.length <= maxLines) return text;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < maxLines; i++) sb.append(lines[i]).append('\n');
        sb.append("… (").append(lines.length - maxLines)
                .append(" more lines — Copy shell results has the full output)");
        return sb.toString();
    }

    // ---------- interpretation ----------

    private static Result byCommand(List<Result> results, String prefix) {
        for (Result r : results) if (r.command.startsWith(prefix)) return r;
        return null;
    }

    /**
     * Plain-language reading of the shell output. Identifies users from the
     * actual output (never guesses beyond labelled patterns), checks the
     * Digital Legacy evidence (absent on this A56, proven 22 Dec 2026)
     * and gives the Stage 3a verdict. Storage is a plain info line only.
     * This probe itself creates nothing.
     */
    static String interpret(List<Result> results, long storageFreeBytes) {
        StringBuilder sb = new StringBuilder();
        Result pmUsers = byCommand(results, "pm list users");
        Result dump = byCommand(results, "dumpsys user");
        Result maxUsers = byCommand(results, "getprop fw.max_users");
        Result packages = byCommand(results, "pm list packages");
        Result current = byCommand(results, "am get-current-user");

        String usersText = (pmUsers == null ? "" : pmUsers.stdout)
                + "\n" + (dump == null ? "" : dump.stdout);

        sb.append("Who the existing profiles are (from shell output):\n");
        int[] knownIds = {0, 10, 95, 151};
        boolean sawFullSecondary = false;
        for (int id : knownIds) {
            String line = userLine(usersText, id);
            if (line == null) {
                sb.append("• User ").append(id)
                        .append(": not identified in the output — paste the full "
                                + "results for review before Stage 3.\n");
                continue;
            }
            sb.append("• User ").append(id).append(": ").append(describeUser(id, line))
                    .append("\n    ").append(trimLine(line)).append('\n');
            if (id != 0 && isFullUser(line)) sawFullSecondary = true;
        }
        // Any other user ids the shell reported that we did not expect.
        for (int id : allUserIds(usersText)) {
            boolean known = false;
            for (int k : knownIds) if (k == id) known = true;
            if (!known) {
                String line = userLine(usersText, id);
                sb.append("• User ").append(id).append(" (unexpected): ")
                        .append(line == null ? "seen in output" : trimLine(line))
                        .append('\n');
                if (line != null && isFullUser(line)) sawFullSecondary = true;
            }
        }

        String max = maxUsers == null ? "" : maxUsers.stdout.trim();
        sb.append("\nSecondary full-user slot: ");
        if (sawFullSecondary) {
            sb.append("a secondary FULL user already exists — its slot may be "
                    + "the one Stage 3 wanted. Review before creating anything.\n");
        } else {
            sb.append("no secondary full user found yet. fw.max_users=")
                    .append(max.isEmpty() ? "(empty — Samsung default, switcher hidden)" : max)
                    .append(". Digital Legacy is absent on this phone (proven "
                            + "22 Dec 2026), so Stage 3a tests direct shell "
                            + "creation instead: secondary, guest, then demo — "
                            + "create only, no moving into the new user.\n");
        }

        boolean legacyFound = packages != null
                && packages.stdout.toLowerCase(Locale.US).contains("legacy");
        sb.append("\nDigital Legacy: ");
        if (legacyFound) {
            sb.append("a package with \"legacy\" in its name IS present (see the "
                    + "filtered package list). Note: Settings search on this "
                    + "A56 (22 Dec 2026) found no Digital Legacy feature — "
                    + "only Digital Wellbeing — so that route is closed here "
                    + "regardless.\n");
        } else {
            sb.append("absent on this phone — proven 22 Dec 2026: no legacy "
                    + "package, and Settings search found only Digital "
                    + "Wellbeing. That route is closed; Stage 3a is the "
                    + "direct shell creation probe.\n");
        }

        String cur = current == null ? "" : current.stdout.trim();
        boolean inOwner = "0".equals(cur);
        sb.append("\nCurrent user from shell: ")
                .append(cur.isEmpty() ? "unreadable" : cur)
                .append(inOwner ? " (Owner — correct place to manage profiles).\n"
                        : " (NOT Owner — return to Owner before Stage 3).\n");

        double freeGb = storageFreeBytes / 1073741824.0;
        sb.append(String.format(Locale.US,
                "Storage (info only): %.1f GB free.\n", freeGb));

        List<String> blockers = new ArrayList<>();
        if (!inOwner) blockers.add("not in Owner user");
        if (sawFullSecondary) blockers.add("a secondary full user already exists");
        sb.append("\nStage 3b note: ");
        if (blockers.isEmpty()) {
            sb.append("Stage 3a already created NovaTest (user 11, demo "
                    + "type). Enter/exit lives on the Create tab (typed "
                    + "SWITCH, exit apps verified first).\n");
        } else {
            sb.append("NO-GO for now — ");
            for (int i = 0; i < blockers.size(); i++) {
                if (i > 0) sb.append("; ");
                sb.append(blockers.get(i));
            }
            sb.append(". Nothing is created by this probe.\n");
        }
        return sb.toString().trim();
    }

    private static String userLine(String text, int id) {
        Pattern p = Pattern.compile("UserInfo\\{" + id + ":[^}]*\\}[^\\n]*");
        Matcher m = p.matcher(text);
        if (m.find()) return m.group();
        for (String line : text.split("\n")) {
            String t = line.trim();
            if ((t.startsWith("id=" + id + " ") || t.startsWith("id=" + id + ",")
                    || t.contains("User " + id + ":"))
                    && t.length() > 8) {
                return t;
            }
        }
        return null;
    }

    private static List<Integer> allUserIds(String text) {
        List<Integer> ids = new ArrayList<>();
        Matcher m = Pattern.compile("UserInfo\\{(\\d+):").matcher(text);
        while (m.find()) {
            int id = Integer.parseInt(m.group(1));
            if (!ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    private static boolean isFullUser(String line) {
        String low = line.toLowerCase(Locale.US);
        return low.contains("full") && !low.contains("profile");
    }

    private static String describeUser(int id, String line) {
        String low = line.toLowerCase(Locale.US);
        if (id == 0) return "Owner (main phone).";
        if (low.contains("dual")) return "Dual Messenger clone profile (Samsung DUAL_APP).";
        if (low.contains("secure") || low.contains("private"))
            return "Secure Folder private profile.";
        if (low.contains("managed") || low.contains("work"))
            return "managed/work profile.";
        if (low.contains("guest")) return "guest user.";
        if (isFullUser(line)) return "secondary FULL user (a whole separate phone).";
        if (low.contains("profile")) return "a profile (not a full user).";
        if (id == 95) return "matches the known Samsung Dual Messenger pattern "
                + "(id 95), but the type text above is the proof — check it.";
        if (id == 151) return "matches the likely Secure Folder pattern "
                + "(id 151), but the type text above is the proof — check it.";
        if (id == 10) return "first extra profile; type text above decides "
                + "(managed/work is the usual suspect).";
        return "see type/flags in the line below.";
    }

    private static String trimLine(String line) {
        String t = line.trim();
        return t.length() <= 220 ? t : t.substring(0, 220) + "…";
    }
}
