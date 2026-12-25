package com.ola1de.novaprofiles;

import moe.shizuku.manager.R;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * NovaProfiles v0.6 — SELF-CONTAINED one-click (user brief 22 Dec 2026:
 * everything in our app, no separate Shizuku install; tap, allow, set up).
 * The Shizuku-class engine (thedjchi fork, Apache-2.0) is embedded in
 * this APK and NovaProfiles is its manager. First run: one friendly
 * setup card -> wireless-debugging pairing (the permission Android
 * requires, code typed only on the phone) -> engine starts, permission
 * self-granted, profiles appear. After reboot: one tap Start (pairing
 * retained). An already-running external Shizuku that granted us keeps
 * working as fallback. Home stays profiles only: tap card, phone
 * switches. Probe/creation/guide/about under More.
 *
 * Proven on the A56: user 11 "NovaTest" (DEMO full user) created and
 * switched into successfully. Only Owner (0) and demo profiles
 * discovered via `pm list users` are ever switched to; 10/95/151 are
 * hard-protected. Storage is never a gate.
 */
public class MainActivity extends Activity {

    static final String EXTRA_TOGGLE = "com.ola1de.novaprofiles.TOGGLE";

    private static final String BTC = "bc1qylg5s8eta989ltn6ggyvrqfk0ptjztv3h5q3ty";
    private static final int[] AVATAR_COLORS = {
            0xFF5B2EE5, 0xFF0E7490, 0xFFB54708, 0xFF12805C,
            0xFFB42318, 0xFF175CD3, 0xFF93370D, 0xFF363F72
    };

    private static final int PAGE_HOME = 0;
    private static final int PAGE_MORE = 1;
    private static final int PAGE_CREATE = 2;
    private static final int PAGE_PROBE = 3;
    private static final int PAGE_GUIDE = 4;
    private static final int PAGE_ABOUT = 5;
    private static final int PAGE_GUARD = 6;
    private static final int PAGE_LOCK = 7;
    private static final int PAGE_HIDE = 8;
    private static final int PAGE_CLONE = 9;
    private static final int PAGE_REMOVE = 10;

    private static final String ETH_BNB =
            "0x158Fe4B4e1d0F456586fcFE4D2F1a7e64aF50185";

    private Ui ui;
    private Probe probe;
    private LinearLayout content;
    private LinearLayout bottomNav;
    private ScrollView scrollView;
    private LinearLayout listContainer;
    private final java.util.Map<Integer, Integer> scrollPos =
            new java.util.HashMap<>();
    private final java.util.Map<String, String> cloneResults =
            new java.util.HashMap<>();
    private int page = PAGE_HOME;

    private List<ProfileSwitcher.Profile> profiles;
    private boolean discovering;
    private boolean busy;               // switching / creating / removing
    private boolean busyCancellable;    // pairing / engine start
    private boolean pairingWaiting;     // notification pairing search live
    private Runnable pendingPermissionAction;
    private String busyText = "";
    private String errorText;           // plain words, home error card
    private ProfileSwitcher.Profile errorRetryTarget;

    // Pending action waiting on Shizuku start / permission grant.
    private Runnable pendingAction;
    private boolean awaitingPermission;
    private long awaitingSince;

    // App Guard state.
    private List<AppGuard.GuardApp> guardApps;
    private boolean guardScanning;
    private LockDoctor.Report doctorReport;
    private boolean doctorRunning;
    private final StringBuilder guardLog = new StringBuilder();

    // Remove Apps state (v0.9.2).
    private List<AppGuard.GuardApp> removeApps;
    private boolean removeScanning;
    private boolean removeLoadFailed;
    private int removeFilter;   // 0 all, 1 my apps, 2 system
    private int removeOrigin = PAGE_HOME;  // back returns here
    private final StringBuilder removeLog = new StringBuilder();

    // Lock/Hide/Clone state.
    private java.util.List<Apps.Entry> pickerApps;
    private String pickerQuery = "";
    private final StringBuilder hideLog = new StringBuilder();
    private final StringBuilder cloneLog = new StringBuilder();
    private java.util.Set<String> clonedPkgs;
    private int cloneSpaceId = -2;

    // Probe page state.
    private List<ShellProbe.Result> shellResults;
    private String shellInterpretation;
    private boolean shellRunning;
    private TextView shellStatus;

    private final ShizukuClient.Listener shizukuListener = () -> {
        if (awaitingPermission && ShizukuClient.checkSelfPermission()) {
            awaitingPermission = false;
            Runnable r = pendingAction;
            pendingAction = null;
            if (r != null) r.run();
            return;
        }
        if (!busy && !awaitingPermission) {
            if (page == PAGE_HOME) {
                refreshProfilesAsync();
                showPage(PAGE_HOME);
            } else if (page == PAGE_PROBE || page == PAGE_CREATE) {
                showPage(page);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        probe = new Probe(this);
        profiles = ProfileSwitcher.knownProfiles(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 28),
                Ui.dp(this, 20), Ui.dp(this, 28));
        scrollView.addView(content);
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // Bottom navigation: every feature one visible tap away —
        // nothing hides behind the three dots any more (v0.7).
        bottomNav = new LinearLayout(this);
        bottomNav.setOrientation(LinearLayout.HORIZONTAL);
        bottomNav.setBackgroundColor(ui.card);
        bottomNav.setPadding(Ui.dp(this, 6), Ui.dp(this, 6),
                Ui.dp(this, 6), Ui.dp(this, 10));
        root.addView(bottomNav, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        ShizukuClient.addListener(shizukuListener);
        // v0.9.2 Back fix: targetSdk 37 + enableOnBackInvokedCallback
        // means the system Back button/gesture NO LONGER calls
        // onBackPressed() on a plain Activity — without this
        // registration Back bypassed every handler below and exited
        // the app from any screen. Register the same handler for
        // button and predictive-back gesture alike.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(
                            android.window.OnBackInvokedDispatcher
                                    .PRIORITY_DEFAULT,
                            this::handleBack);
        }
        showPage(PAGE_HOME);
        refreshProfilesAsync();
        handleToggleIntent(getIntent());
        handleCloneIntent(getIntent());
        handleReturnIntent(getIntent());
    }

    /** Notification tap after reboot: go back to that profile. */
    private void handleReturnIntent(Intent intent) {
        if (intent == null) return;
        int id = intent.getIntExtra("return_profile_id", -1);
        if (id <= 0 || CreationProbe.isProtectedId(id)) return;
        intent.removeExtra("return_profile_id");
        for (ProfileSwitcher.Profile prof : profiles) {
            if (prof.id == id && prof.isDemo()) {
                switchTo(prof);
                return;
            }
        }
        switchTo(new ProfileSwitcher.Profile(id,
                ProfileSwitcher.rebootProfileName(this),
                SwitchProbe.FLAG_FULL | SwitchProbe.FLAG_DEMO, false));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleToggleIntent(intent);
        handleCloneIntent(intent);
        handleReturnIntent(intent);
    }

    /** Owner-verified ping from in-profile agent / notification. */
    private void handleCloneIntent(Intent intent) {
        if (intent == null) return;
        if (CloneApps.ACTION_OWNER_VERIFIED.equals(
                intent.getAction())) {
            String presented = intent.getStringExtra(
                    CloneApps.EXTRA_TOKEN);
            if (presented != null && presented.equals(
                    CloneApps.ensureToken(this))) {
                CloneApps.markOwnedByUs(this);
                cloneLog.append("Ownership verified: NovaProfiles "
                        + "is Clone Space profile owner. NovaClone "
                        + "is no longer needed.\n");
                Toast.makeText(this,
                        "NovaProfiles owns Clone Space ✓ — "
                                + "NovaClone can be uninstalled.",
                        Toast.LENGTH_LONG).show();
            }
            showPage(PAGE_CLONE);
        } else if ("clone".equals(
                intent.getStringExtra("open_page"))) {
            showPage(PAGE_CLONE);
        }
    }

    @Override
    protected void onDestroy() {
        ShizukuClient.removeListener(shizukuListener);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pairingWaiting && (EngineSetup.isPaired()
                || (ShizukuClient.pingBinder()
                        && ShizukuClient.checkSelfPermission()))) {
            pairingWaiting = false;
            if (EngineSetup.isPaired() && !ShizukuClient.pingBinder()) {
                startEngineThen(null);
                return;
            }
        }
        if (busy) return;
        if (awaitingPermission) {
            if (ShizukuClient.checkSelfPermission()) {
                awaitingPermission = false;
                Runnable r = pendingAction;
                pendingAction = null;
                if (r != null) r.run();
            } else if (System.currentTimeMillis() - awaitingSince > 1200) {
                // Back from Shizuku's dialog without a grant.
                awaitingPermission = false;
                pendingAction = null;
                showError("Shizuku permission wasn't granted, so nothing "
                        + "switched. Tap the profile to try again.", null);
            }
            return;
        }
        if (pendingAction != null && ShizukuClient.pingBinder()) {
            // Returned from starting Shizuku: continue automatically.
            Runnable r = pendingAction;
            pendingAction = null;
            r.run();
            return;
        }
        if (page == PAGE_HOME) {
            profiles = ProfileSwitcher.knownProfiles(this);
            showPage(PAGE_HOME);
            refreshProfilesAsync();
        }
    }

    @Override
    public void onBackPressed() {
        // Pre-API-33 path; on 33+ the OnBackInvokedCallback above
        // receives button + gesture instead. Same handler either way.
        handleBack();
    }

    /**
     * One Back press = one level out, never a silent swallow:
     * busy/pairing screen -> escape it (pairing cancelled);
     * active search -> clear it, stay on the page;
     * Remove Apps -> back to where it was opened from
     * (Profiles Tools or Guard); bottom tab -> Profiles;
     * sub-page -> More; Profiles itself -> exit normally.
     * Dialogs keep Android's default: Back dismisses the dialog.
     */
    private void handleBack() {
        if (busy) {
            // Back always escapes a busy/pairing screen (v0.6.2).
            if (busyCancellable) EngineSetup.cancel(this);
            if (pairingWaiting) pairingWaiting = false;
            busy = false;
            busyCancellable = false;
            showPage(page);
        } else if (!pickerQuery.isEmpty()
                && (page == PAGE_CLONE || page == PAGE_LOCK
                        || page == PAGE_HIDE || page == PAGE_REMOVE)) {
            pickerQuery = "";
            showPage(page);
        } else if (page == PAGE_HOME) {
            finish();
        } else if (page == PAGE_REMOVE) {
            showPage(removeOrigin);
        } else if (isTabPage(page)) {
            showPage(PAGE_HOME);
        } else {
            showPage(PAGE_MORE);
        }
    }

    private boolean isTabPage(int p) {
        return p == PAGE_HOME || p == PAGE_CLONE || p == PAGE_LOCK
                || p == PAGE_HIDE || p == PAGE_GUARD || p == PAGE_MORE;
    }

    private void buildBottomNav() {
        if (bottomNav == null) return;
        bottomNav.removeAllViews();
        int[][] tabs = {
                {PAGE_HOME, R.drawable.ic_people},
                {PAGE_CLONE, R.drawable.ic_tab_clone},
                {PAGE_LOCK, R.drawable.ic_tab_lock},
                {PAGE_HIDE, R.drawable.ic_tab_hide},
                {PAGE_GUARD, R.drawable.ic_shield},
                {PAGE_MORE, R.drawable.ic_tab_more},
        };
        String[] labels = {"Profiles", "Clone", "Lock", "Hide",
                "Guard", "More"};
        int selected = page == PAGE_REMOVE ? PAGE_GUARD
                : isTabPage(page) ? page : PAGE_MORE;
        for (int i = 0; i < tabs.length; i++) {
            final int target = tabs[i][0];
            boolean sel = target == selected;
            LinearLayout tab = new LinearLayout(this);
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
            if (sel) tab.setBackground(ui.round(ui.blueSoft, 16, this));
            tab.addView(ui.icon(this, tabs[i][1],
                    sel ? ui.blue : ui.muted, 24));
            TextView label = ui.text(this, labels[i], 11,
                    sel ? ui.blue : ui.muted, sel);
            label.setGravity(Gravity.CENTER);
            tab.addView(label);
            tab.setClickable(true);
            tab.setFocusable(true);
            tab.setContentDescription(labels[i]);
            Ui.pressScale(tab);
            tab.setOnClickListener(v -> {
                if (busy) {
                    if (busyCancellable) {
                        EngineSetup.cancel(this);
                        busy = false;
                        busyCancellable = false;
                    } else {
                        Toast.makeText(this, "Working — one moment…",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                if (page != target) showPage(target);
            });
            bottomNav.addView(tab, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    private void handleToggleIntent(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_TOGGLE, false)) {
            intent.removeExtra(EXTRA_TOGGLE);
            toggleProfile();
        }
    }

    // ---------- navigation ----------

    private void showPage(int p) {
        if (content.getChildCount() > 0 && scrollView != null) {
            scrollPos.put(page, scrollView.getScrollY());
        }
        page = p;
        content.removeAllViews();
        listContainer = null;
        if (busy) {
            header(pageTitle(p), "", false);
            LinearLayout card = addCard(24);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(new ProgressBar(this));
            TextView t = ui.text(this, busyText, 18, ui.ink, true);
            t.setGravity(Gravity.CENTER);
            card.addView(t, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 16, this));
            if (busyCancellable) {
                TextView cancel = ui.pill(this, "Cancel", false);
                cancel.setOnClickListener(v -> {
                    EngineSetup.cancel(this);
                    busy = false;
                    busyCancellable = false;
                    showPage(page);
                });
                card.addView(cancel, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 16, this));
            }
            buildBottomNav();
            return;
        }
        switch (p) {
            case PAGE_MORE: pageMore(); break;
            case PAGE_CREATE: pageCreate(); break;
            case PAGE_PROBE: pageProbe(); break;
            case PAGE_GUIDE: pageGuide(); break;
            case PAGE_ABOUT: pageAbout(); break;
            case PAGE_GUARD: pageGuard(); break;
            case PAGE_LOCK: pageLock(); break;
            case PAGE_HIDE: pageHide(); break;
            case PAGE_CLONE: pageClone(); break;
            case PAGE_REMOVE: pageRemove(); break;
            default: pageHome(); break;
        }
        for (int i = 0; i < content.getChildCount(); i++) {
            Ui.enter(content.getChildAt(i), i);
        }
        buildBottomNav();
        final int y = scrollPos.containsKey(p) ? scrollPos.get(p) : 0;
        if (scrollView != null) {
            scrollView.post(() -> scrollView.scrollTo(0, y));
        }
    }

    private String pageTitle(int p) {
        switch (p) {
            case PAGE_CLONE: return "Clone Apps";
            case PAGE_LOCK: return "App Lock";
            case PAGE_HIDE: return "Hide Apps";
            case PAGE_GUARD: return "App Guard";
            case PAGE_REMOVE: return "Remove Apps";
            case PAGE_MORE: return "More";
            case PAGE_CREATE: return "Create profile";
            case PAGE_PROBE: return "Probe & diagnostics";
            case PAGE_GUIDE: return "Guide";
            case PAGE_ABOUT: return "About";
            default: return "Profiles";
        }
    }

    private void header(String big, String sub, boolean showMore) {
        LinearLayout row = Ui.row(this);
        TextView t = ui.text(this, big, 34, ui.ink, true);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!isTabPage(page)) {
            TextView back = ui.pill(this, "‹  Back", false);
            back.setOnClickListener(v -> handleBack());
            row.addView(back);
        }
        content.addView(row);
        if (sub != null && !sub.isEmpty()) {
            content.addView(ui.text(this, sub, 15, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 4, this));
        }
    }

    private LinearLayout addCard(int topDp) {
        LinearLayout card = ui.card(this);
        content.addView(card, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, topDp, this));
        return card;
    }

    private TextView avatar(String name, int color, float sizeDp) {
        TextView t = ui.text(this,
                name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(),
                sizeDp * 0.42f, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ui.round(color, 999, this));
        t.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, sizeDp), Ui.dp(this, sizeDp)));
        return t;
    }

    private int colorFor(ProfileSwitcher.Profile p) {
        if (p.id == 0) return AVATAR_COLORS[0];
        return AVATAR_COLORS[1 + (Math.abs(p.id) % (AVATAR_COLORS.length - 1))];
    }

    private void copyText(String label, String text, String toast) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        }
    }

    private SharedPreferences prefs() {
        return ProfileSwitcher.prefs(this);
    }

    // ---------- HOME: profiles only, tap to switch ----------

    private void pageHome() {
        int me = ProfileSwitcher.currentUserId();
        header("Profiles", "Tap a profile to switch to it.", false);

        if (errorText != null) {
            LinearLayout card = addCard(20);
            LinearLayout r = Ui.row(this);
            r.addView(ui.icon(this, R.drawable.ic_warn, ui.amber, 24));
            r.addView(ui.text(this, "  " + errorText, 15, ui.ink, false),
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(r);
            card.addView(ui.text(this,
                    "If you're ever stuck in a profile, restart the phone — "
                            + "it always comes back to Owner.",
                    13, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            TextView retry = ui.pill(this, "Try again", true);
            final ProfileSwitcher.Profile target = errorRetryTarget;
            retry.setOnClickListener(v -> {
                errorText = null;
                errorRetryTarget = null;
                if (target != null) switchTo(target);
                else toggleProfile();
            });
            card.addView(retry, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        }

        boolean engineRunning = ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission();
        if (pairingWaiting && !engineRunning) {
            LinearLayout card = addCard(20);
            card.addView(ui.text(this,
                    "Pairing search is running. Open Wireless debugging "
                            + "→ “Pair device with pairing code”, then type "
                            + "the 6-digit code into the NovaProfiles "
                            + "notification. Come back here when it says "
                            + "paired.", 15, ui.ink, false));
            TextView cancel = ui.pill(this, "Cancel pairing", false);
            cancel.setOnClickListener(v -> {
                EngineSetup.cancel(this);
                pairingWaiting = false;
                showPage(PAGE_HOME);
            });
            card.addView(cancel, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        } else if (engineRunning && !EngineSetup.isBuiltInRunning()) {
            // Fallback first: a running, granted external Shizuku is
            // used immediately; built-in setup is optional, never forced.
            LinearLayout card = addCard(20);
            card.addView(ui.text(this,
                    "Engine ready (via Shizuku) — switching works now. "
                            + "Set up the built-in engine anytime to drop "
                            + "the separate app.", 15, ui.ink, false));
            if (!EngineSetup.isPaired()) {
                TextView setup = ui.pill(this,
                        "Set up built-in engine (optional)", false);
                setup.setOnClickListener(v -> showSetupDialog(null));
                card.addView(setup, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
            }
        } else if (!engineRunning) {
            boolean paired = EngineSetup.isPaired();
            LinearLayout card = addCard(20);
            card.addView(ui.text(this, paired
                    ? "Built-in engine is off (it stops when the phone "
                            + "restarts). One tap starts it — no pairing "
                            + "needed again."
                    : probe.shizukuInstalled()
                            ? "Shizuku is installed but not running. Open "
                                    + "it and tap Start — switching then "
                                    + "works as before. Or set up the "
                                    + "built-in engine once and drop the "
                                    + "separate app."
                            : "One-time setup: NovaProfiles has its own "
                                    + "built-in engine — no separate "
                                    + "Shizuku app needed. Tap Set up, "
                                    + "allow the pairing Android asks "
                                    + "for, and switching is ready.",
                    15, ui.ink, false));
            if (!paired && probe.shizukuInstalled()) {
                TextView open = ui.pill(this, "Open Shizuku", true);
                open.setOnClickListener(v -> openShizuku());
                card.addView(open, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
            }
            TextView start = ui.pill(this,
                    paired ? "Start engine" : "Set up built-in engine",
                    paired || !probe.shizukuInstalled());
            start.setOnClickListener(v -> {
                if (paired) startEngineThen(null);
                else showSetupDialog(null);
            });
            card.addView(start, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }

        for (ProfileSwitcher.Profile p : profiles) {
            profileCard(p, me);
        }
        stayAfterRebootCard(me);

        if (profiles.size() < 2) {
            LinearLayout card = addCard(16);
            card.addView(ui.text(this, "Only Owner so far.", 16, ui.ink, true));
            card.addView(ui.text(this,
                    "Create a second profile below. It gets its own "
                            + "home screen, apps and files.",
                    14, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        }
        featureGrid();
        coffeeFooter();
    }

    /**
     * v0.9.1: stay in profile after reboot (default on). Android
     * always boots to Owner; after the first unlock NovaProfiles
     * starts the engine and switches back to the profile you were
     * in. Switching back to Owner yourself clears that.
     */
    private void stayAfterRebootCard(int me) {
        if (me != 0) return;
        boolean on = ProfileSwitcher.stayAfterReboot(this);
        LinearLayout card = addCard(16);
        LinearLayout row = Ui.row(this);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(ui.text(this, "Stay in profile after reboot",
                16, ui.ink, true));
        texts.addView(ui.text(this, on
                ? "On — restart the phone and, after you unlock "
                        + "Owner, NovaProfiles takes you back to the "
                        + "profile you were in."
                : "Off — after a restart the phone stays on Owner.",
                13, ui.muted, false), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView toggle = ui.pill(this, on ? "On" : "Off", on);
        toggle.setContentDescription(
                "Stay in profile after reboot, currently "
                        + (on ? "on" : "off"));
        toggle.setOnClickListener(v -> {
            ProfileSwitcher.setStayAfterReboot(this, !on);
            showPage(PAGE_HOME);
        });
        row.addView(toggle);
        card.addView(row);
    }

    /** Visible ⋮ menu on every created profile: rename / delete. */
    private void profileMenu(ProfileSwitcher.Profile p) {
        int me = ProfileSwitcher.currentUserId();
        String name = ProfileSwitcher.displayName(this, p);
        java.util.List<String> items = new java.util.ArrayList<>();
        if (me == 0) items.add("Rename profile");
        items.add("Delete profile");
        new AlertDialog.Builder(this)
                .setTitle(name + " · user " + p.id)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String choice = items.get(w);
                    if ("Rename profile".equals(choice)) {
                        renameDialog(p);
                    } else if (me != 0) {
                        new AlertDialog.Builder(this)
                                .setTitle("Delete from Owner")
                                .setMessage("Profiles are deleted "
                                        + "from Owner, so nothing "
                                        + "is removed while you're "
                                        + "inside it. Switch to "
                                        + "Owner first, then ⋮ → "
                                        + "Delete profile.")
                                .setPositiveButton("Switch to Owner",
                                        (d2, w2) -> switchTo(
                                                new ProfileSwitcher
                                                        .Profile(0,
                                                        "Owner",
                                                        SwitchProbe
                                                                .FLAG_FULL,
                                                        false)))
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else {
                        confirmRemove(p);
                    }
                })
                .show();
    }

    /** Every feature discoverable from Home — no three dots. */
    private void featureGrid() {
        TextView head = ui.text(this, "Tools", 17, ui.ink, true);
        content.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24, this));
        Object[][] items = {
                {R.drawable.ic_tab_clone, "Clone Apps",
                        "Second copies, instant", PAGE_CLONE},
                {R.drawable.ic_trash, "Remove Apps",
                        "Any app, one tap", PAGE_REMOVE},
                {R.drawable.ic_tab_lock, "App Lock",
                        "Fingerprint / PIN gate", PAGE_LOCK},
                {R.drawable.ic_tab_hide, "Hide Apps",
                        "Off the launcher", PAGE_HIDE},
                {R.drawable.ic_shield, "App Guard",
                        "Remove stubborn admins", PAGE_GUARD},
                {R.drawable.ic_plus, "Create profile",
                        "Another separate phone", PAGE_CREATE},
                {R.drawable.ic_tab_more, "More",
                        "Engine, guide, about", PAGE_MORE},
        };
        for (int i = 0; i < items.length; i += 2) {
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.TOP);
            for (int j = i; j < Math.min(i + 2, items.length); j++) {
                final int target = (Integer) items[j][3];
                LinearLayout tile = ui.card(this);
                tile.setPadding(Ui.dp(this, 16), Ui.dp(this, 16),
                        Ui.dp(this, 16), Ui.dp(this, 16));
                tile.addView(ui.icon(this, (Integer) items[j][0],
                        ui.blue, 28));
                tile.addView(ui.text(this, (String) items[j][1], 16,
                        ui.ink, true), Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
                tile.addView(ui.text(this, (String) items[j][2], 12,
                        ui.muted, false));
                tile.setClickable(true);
                Ui.pressScale(tile);
                tile.setOnClickListener(v -> {
                    if (target == PAGE_REMOVE) {
                        removeOrigin = PAGE_HOME;
                    }
                    showPage(target);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (j > i) lp.leftMargin = Ui.dp(this, 12);
                row.addView(tile, lp);
            }
            content.addView(row, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        }
    }

    /**
     * Engine-off banner for Clone/Hide/Guard: clear start options,
     * never a dead end. Returns true when engine is ready.
     */
    private boolean engineBanner() {
        boolean ready = ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission();
        if (ready) return true;
        LinearLayout card = addCard(14);
        boolean paired = EngineSetup.isPaired();
        card.addView(ui.text(this, "Engine is off", 16, ui.ink, true));
        card.addView(ui.text(this, paired
                ? "One tap starts the built-in engine — no pairing "
                        + "needed again."
                : probe.shizukuInstalled()
                        ? "Open Shizuku and tap Start, or set up the "
                                + "built-in engine once."
                        : "Set up the built-in engine once (pairing "
                                + "code stays on this phone).",
                14, ui.muted, false), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        if (!paired && probe.shizukuInstalled()) {
            TextView open = ui.pill(this, "Open Shizuku", true);
            open.setOnClickListener(v -> openShizuku());
            card.addView(open, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        }
        TextView start = ui.pill(this, paired
                ? "Start engine" : "Set up built-in engine",
                paired || !probe.shizukuInstalled());
        start.setOnClickListener(v -> {
            if (paired) startEngineThen(() -> showPage(page));
            else showSetupDialog(() -> showPage(page));
        });
        card.addView(start, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        return false;
    }

    /**
     * Slim organised coffee strip for Profiles home (v0.7): cup +
     * title on one line, three equal coin chips below. Tap a chip
     * copies that coin's address. The full card lives in About.
     */
    private void coffeeFooter() {
        LinearLayout card = addCard(20);
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout head = Ui.row(this);
        head.addView(new CoffeeTipView(this, CoffeeTipView.CUP),
                new LinearLayout.LayoutParams(Ui.dp(this, 40),
                        Ui.dp(this, 40)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 12), 0, 0, 0);
        titles.addView(ui.text(this, "Buy me a coffee", 16, ui.ink,
                true));
        titles.addView(ui.text(this, "Tap a coin to copy its address",
                12, ui.muted, false));
        head.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);
        LinearLayout chips = Ui.row(this);
        int[] modes = {CoffeeTipView.BTC, CoffeeTipView.ETH,
                CoffeeTipView.BNB};
        String[] coins = {"BTC", "ETH", "BNB"};
        for (int i = 0; i < coins.length; i++) {
            final String coin = coins[i];
            LinearLayout chip = Ui.row(this);
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(ui.ripple(ui.chip, 999, this));
            chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 6),
                    Ui.dp(this, 8), Ui.dp(this, 6));
            CoffeeTipView icon = new CoffeeTipView(this, modes[i]);
            icon.setOnCoinTap(this::copyCoin);
            chip.addView(icon, new LinearLayout.LayoutParams(
                    Ui.dp(this, 30), Ui.dp(this, 30)));
            TextView label = ui.text(this, coin, 14, ui.ink, true);
            label.setPadding(Ui.dp(this, 6), 0, 0, 0);
            chip.addView(label);
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setContentDescription("Copy " + coin + " address");
            Ui.pressScale(chip);
            chip.setOnClickListener(v -> {
                icon.burst();
                copyCoin(coin);
            });
            chip.setOnLongClickListener(v -> {
                icon.burst();
                copyCoin(coin);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 48), 1f);
            if (i > 0) lp.leftMargin = Ui.dp(this, 10);
            chips.addView(chip, lp);
        }
        card.addView(chips, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
    }

    /** Organised coffee card: cup + title, one neat row per coin. */
    private void coffeeCard(boolean compact) {
        LinearLayout card = addCard(compact ? 20 : 14);
        LinearLayout head = Ui.row(this);
        head.addView(new CoffeeTipView(this, CoffeeTipView.CUP),
                new LinearLayout.LayoutParams(Ui.dp(this, 56),
                        Ui.dp(this, 56)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 14), 0, 0, 0);
        titles.addView(ui.text(this, "Buy me a coffee", 19, ui.ink, true));
        titles.addView(ui.text(this,
                "Tap a row or Copy — the address copies instantly.",
                13, ui.muted, false));
        head.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);
        coffeeRow(card, CoffeeTipView.BTC, "BTC", BTC, compact);
        coffeeRow(card, CoffeeTipView.ETH, "ETH", ETH_BNB, compact);
        coffeeRow(card, CoffeeTipView.BNB, "BNB", ETH_BNB, compact);
    }

    private void coffeeRow(LinearLayout card, int mode, String coin,
            String address, boolean compact) {
        LinearLayout row = Ui.row(this);
        row.setBackground(ui.ripple(ui.chip, 18, this));
        row.setMinimumHeight(Ui.dp(this, compact ? 56 : 64));
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        row.setClickable(true);
        row.setFocusable(true);
        Ui.pressScale(row);
        CoffeeTipView icon = new CoffeeTipView(this, mode);
        icon.setOnCoinTap(this::copyCoin);
        int iconDp = compact ? 40 : 46;
        row.addView(icon, new LinearLayout.LayoutParams(
                Ui.dp(this, iconDp), Ui.dp(this, iconDp)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        texts.addView(ui.text(this, coin, 16, ui.ink, true));
        TextView addr = ui.text(this, shortAddress(address),
                compact ? 12 : 13, ui.muted, false);
        addr.setTypeface(android.graphics.Typeface.MONOSPACE);
        addr.setSingleLine(true);
        texts.addView(addr);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView copy = ui.pill(this, "Copy", true);
        copy.setOnClickListener(v -> {
            icon.burst();
            copyCoin(coin);
        });
        row.addView(copy);
        row.setOnClickListener(v -> {
            icon.burst();
            copyCoin(coin);
        });
        row.setOnLongClickListener(v -> {
            icon.burst();
            copyCoin(coin);
            return true;
        });
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
    }

    private static String shortAddress(String a) {
        if (a.length() <= 18) return a;
        return a.substring(0, 8) + "…" + a.substring(a.length() - 8);
    }

    private void copyCoin(String coin) {
        String addr = "BTC".equals(coin) ? BTC : ETH_BNB;
        copyText(coin + " address", addr, coin + " address copied");
    }

    private void profileCard(ProfileSwitcher.Profile p, int me) {
        boolean here = p.id == me;
        String name = ProfileSwitcher.displayName(this, p);
        LinearLayout card = addCard(12);
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));
        if (here) card.setBackground(ui.round(ui.blueSoft, 26, this));
        LinearLayout row = Ui.row(this);
        row.addView(avatar(name, colorFor(p), 56));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(this, 18), 0, 0, 0);
        texts.addView(ui.text(this, name, 21, ui.ink, true));
        texts.addView(ui.text(this, p.id == 0
                ? "Your main phone"
                : "Separate phone · user " + p.id, 14, ui.muted, false));
        if (here) {
            LinearLayout badgeRow = Ui.row(this);
            badgeRow.addView(ui.badge(this, "You are here", ui.green, ui.greenSoft));
            texts.addView(badgeRow, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
        } else {
            texts.addView(ui.text(this, "Tap to switch  ›", 14, ui.blue, true),
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (p.isDemo()) {
            TextView menu = ui.text(this, "⋮", 26, ui.muted, true);
            menu.setContentDescription(
                    "Rename or delete " + name);
            menu.setClickable(true);
            menu.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                    Ui.dp(this, 6), Ui.dp(this, 6));
            menu.setOnClickListener(v -> profileMenu(p));
            row.addView(menu);
        } else if (me == 0) {
            View edit = ui.icon(this, R.drawable.ic_edit, ui.muted, 22);
            edit.setContentDescription("Rename " + name);
            edit.setClickable(true);
            edit.setPadding(Ui.dp(this, 8), Ui.dp(this, 8),
                    Ui.dp(this, 8), Ui.dp(this, 8));
            edit.setOnClickListener(v -> renameDialog(p));
            row.addView(edit);
        }
        card.addView(row);
        if (p.isDemo()) {
            card.setOnLongClickListener(v -> {
                profileMenu(p);
                return true;
            });
        }
        if (!here) {
            card.setClickable(true);
            Ui.pressScale(card);
            card.setOnClickListener(v -> switchTo(p));
        }
    }

    private void renameDialog(ProfileSwitcher.Profile p) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 22), Ui.dp(this, 8),
                Ui.dp(this, 22), Ui.dp(this, 4));
        final EditText field = new EditText(this);
        field.setText(ProfileSwitcher.displayName(this, p));
        field.setSingleLine(true);
        field.setHint(p.systemName);
        box.addView(field);
        box.addView(ui.text(this,
                "Shown in NovaProfiles on Owner. Leave empty to use the "
                        + "profile's own name (" + p.systemName + ").",
                13, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        new AlertDialog.Builder(this)
                .setTitle("Rename profile")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    ProfileSwitcher.rename(this, p.id,
                            field.getText().toString());
                    showPage(PAGE_HOME);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------- switching flow (automatic) ----------

    private void toggleProfile() {
        if (busy) return;
        ProfileSwitcher.Profile target =
                ProfileSwitcher.toggleTarget(this, profiles);
        if (target != null) {
            switchTo(target);
            return;
        }
        // No known demo profile: discover first, then toggle.
        ensureShizuku(() -> {
            setBusy("Finding your profiles…");
            new Thread(() -> {
                List<ProfileSwitcher.Profile> found =
                        ProfileSwitcher.discover(this);
                runOnUiThread(() -> {
                    busy = false;
                    if (found != null) profiles = found;
                    ProfileSwitcher.Profile t =
                            ProfileSwitcher.toggleTarget(this, profiles);
                    if (t == null) {
                        showError("No second profile yet. Create one under "
                                + "More → Create profile.", null);
                    } else {
                        switchTo(t);
                    }
                });
            }).start();
        });
    }

    private void switchTo(ProfileSwitcher.Profile target) {
        if (busy || target == null) return;
        if (target.id == ProfileSwitcher.currentUserId()) return;
        errorText = null;
        errorRetryTarget = null;
        String name = ProfileSwitcher.displayName(this, target);
        ensureShizuku(() -> {
            setBusy("Switching to " + name + "…");
            new Thread(() -> {
                // Refresh the real list first so we only ever switch to a
                // demo profile that actually exists (or Owner).
                ProfileSwitcher.Profile real = target;
                List<ProfileSwitcher.Profile> found =
                        ProfileSwitcher.discover(this);
                if (found != null) {
                    profiles = found;
                    ProfileSwitcher.Profile f =
                            ProfileSwitcher.find(found, target.id);
                    if (f == null) {
                        runOnUiThread(() -> {
                            busy = false;
                            showError(name + " no longer exists on this "
                                    + "phone.", null);
                        });
                        return;
                    }
                    real = f;
                }
                String error = ProfileSwitcher.switchNow(this, real);
                runOnUiThread(() -> {
                    busy = false;
                    if (error != null) {
                        showError(error, target);
                    } else if (page == PAGE_HOME) {
                        // Switch command succeeded; the other profile is
                        // taking over the screen. If we are somehow still
                        // visible, show home as-is.
                        showPage(PAGE_HOME);
                    }
                });
            }).start();
        });
    }

    /**
     * Make sure Shizuku is running + granted, then run the action.
     * Not running → open Shizuku, action continues on return.
     * Not granted → request permission, action runs after grant.
     */
    /**
     * Android 17 local-network permission must be granted BEFORE any
     * mDNS pairing/start discovery, or the OS traps discovery in an
     * endless "Choose a device to connect" chooser (v0.6.1 bug; the
     * fork's own tutorial requests it first). Notification permission
     * rides along for the pairing notification.
     */
    private void withEnginePermissions(Runnable action) {
        java.util.List<String> need = new java.util.ArrayList<>();
        String local = EngineSetup.localNetworkPermission();
        if (local != null && checkSelfPermission(local)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            need.add(local);
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager
                                .PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (need.isEmpty()) {
            action.run();
            return;
        }
        pendingPermissionAction = action;
        requestPermissions(need.toArray(new String[0]), 3002);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions,
                grantResults);
        if (requestCode != 3002) return;
        Runnable action = pendingPermissionAction;
        pendingPermissionAction = null;
        if (EngineSetup.hasLocalNetworkPermission(this)) {
            if (action != null) action.run();
        } else {
            showError("Local-network permission wasn't allowed, so "
                    + "Android blocks finding Wireless debugging. "
                    + "Tap Set up engine and allow it — or Settings → "
                    + "Apps → NovaProfiles → Permissions → allow "
                    + "Nearby devices / Local network.", null);
        }
    }

    private void ensureShizuku(Runnable action) {
        if (!ShizukuClient.pingBinder()) {
            if (EngineSetup.isPaired()) {
                startEngineThen(action);
            } else if (probe.shizukuInstalled()) {
                // Fallback first: his proven Shizuku path is offered
                // before built-in pairing is ever forced.
                new AlertDialog.Builder(this)
                        .setTitle("Engine is off")
                        .setMessage("Shizuku is installed but not "
                                + "running. Open it and tap Start, then "
                                + "come back — switching continues by "
                                + "itself. Or set up the built-in engine "
                                + "once and drop the separate app.")
                        .setPositiveButton("Open Shizuku", (d, w) -> {
                            pendingAction = () -> ensureShizuku(action);
                            openShizuku();
                        })
                        .setNeutralButton("Set up built-in",
                                (d, w) -> showSetupDialog(action))
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                showSetupDialog(action);
            }
            return;
        }
        if (!ShizukuClient.checkSelfPermission()) {
            pendingAction = () -> ensureShizuku(action);
            awaitingPermission = true;
            awaitingSince = System.currentTimeMillis();
            if (!ShizukuClient.requestPermission(2001)) {
                awaitingPermission = false;
                pendingAction = null;
                showError("Couldn't ask the engine for permission. "
                        + "Tap Start engine and try again.", null);
            }
            return;
        }
        action.run();
    }

    private void setBusy(String text) {
        // Busy screen renders on the current tab (v0.7) — finishing
        // an action returns to that tab, never dumps you on Home.
        busy = true;
        busyText = text;
        showPage(page);
    }

    private void showError(String message, ProfileSwitcher.Profile retryTarget) {
        errorText = message;
        errorRetryTarget = retryTarget;
        showPage(PAGE_HOME);
    }

    private void refreshProfilesAsync() {
        if (discovering || busy) return;
        if (!ShizukuClient.pingBinder()
                || !ShizukuClient.checkSelfPermission()) return;
        discovering = true;
        new Thread(() -> {
            List<ProfileSwitcher.Profile> found =
                    ProfileSwitcher.discover(this);
            runOnUiThread(() -> {
                discovering = false;
                if (found != null && !busy) {
                    profiles = found;
                    if (page == PAGE_HOME) showPage(PAGE_HOME);
                    else if (page == PAGE_CREATE) showPage(PAGE_CREATE);
                }
            });
        }).start();
    }

    /** Start built-in engine, then run action (or refresh home). */
    private void startEngineThen(Runnable action) {
        withEnginePermissions(() -> startEngineNow(action));
    }

    private void startEngineNow(Runnable action) {
        setBusy("Starting engine…");
        busyCancellable = true;
        EngineSetup.startEngine(this, new EngineSetup.Callback() {
            @Override public void onProgress(String message) {
                busyText = message;
                if (busy) showPage(page);
            }
            @Override public void onDone(boolean success, String message) {
                busy = false;
                busyCancellable = false;
                if (success) {
                    Toast.makeText(MainActivity.this, message,
                            Toast.LENGTH_SHORT).show();
                    refreshProfilesAsync();
                    if (action != null) ensureShizuku(action);
                    else showPage(page);
                } else {
                    showError(message, null);
                }
            }
        });
    }

    /**
     * One-time pairing. Primary route is the fork-proven one: pairing
     * search runs in a foreground service, user opens Wireless
     * debugging and types the code into the notification while
     * Settings stays in front. In-app code entry is secondary.
     * Permissions are requested first (Android 17 chooser trap).
     */
    private void showSetupDialog(Runnable action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(ui.text(this,
                "Android requires one permission before NovaProfiles' "
                        + "built-in engine can switch profiles: pairing "
                        + "with Wireless debugging. Under a minute, "
                        + "remembered after.\n\n"
                        + "1. Tap “Pair via notification” — allow the "
                        + "permissions Android asks for.\n"
                        + "2. Wireless debugging opens: turn it on, tap "
                        + "“Pair device with pairing code”.\n"
                        + "3. Type the 6-digit code into the NovaProfiles "
                        + "notification (swipe down). Engine starts by "
                        + "itself — come back here.",
                14, ui.muted, false));
        final EditText code = new EditText(this);
        code.setHint("Or type the 6-digit code here instead");
        code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        box.addView(code, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        final AlertDialog[] holder = new AlertDialog[1];
        TextView pairHere = ui.pill(this, "Pair with code here instead",
                false);
        pairHere.setOnClickListener(v -> {
            String c = code.getText().toString().trim();
            if (c.length() < 6) {
                Toast.makeText(this,
                        "Type the 6-digit code from Wireless debugging "
                                + "first — keep that screen open.",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            withEnginePermissions(() -> pairInApp(c, action));
        });
        box.addView(pairHere, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("Set up built-in engine")
                .setView(box)
                .setPositiveButton("Pair via notification", (d, w) ->
                        withEnginePermissions(() -> {
                            pairingWaiting = true;
                            EngineSetup.startPairingNotification(this);
                            EngineSetup.openWirelessDebugging(this);
                            Toast.makeText(this,
                                    "Turn on Wireless debugging → “Pair "
                                            + "device with pairing code”, "
                                            + "then type the code into "
                                            + "the NovaProfiles "
                                            + "notification.",
                                    Toast.LENGTH_LONG).show();
                            showPage(PAGE_HOME);
                        }))
                .setNeutralButton("Open Wireless debugging", (d, w) ->
                        EngineSetup.openWirelessDebugging(this))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pairInApp(String c, Runnable action) {
        setBusy("Looking for the pairing service… keep the “Pair device "
                + "with pairing code” screen open in Settings, or Cancel "
                + "and use Pair via notification.");
        busyCancellable = true;
        EngineSetup.pairWithCode(this, c, new EngineSetup.Callback() {
            @Override public void onProgress(String message) {
                busyText = message;
                if (busy) showPage(page);
            }
            @Override public void onDone(boolean success, String message) {
                busy = false;
                busyCancellable = false;
                if (success) {
                    pairingWaiting = false;
                    Toast.makeText(MainActivity.this, message,
                            Toast.LENGTH_SHORT).show();
                    refreshProfilesAsync();
                    if (action != null) ensureShizuku(action);
                    else showPage(PAGE_HOME);
                } else {
                    showError(message, null);
                }
            }
        });
    }

    private void openShizuku() {
        Intent i = getPackageManager()
                .getLaunchIntentForPackage(Probe.SHIZUKU_PKG);
        if (i != null) startActivity(i);
        else Toast.makeText(this, "Shizuku is not installed yet",
                Toast.LENGTH_SHORT).show();
    }

    // ---------- MORE ----------

    private void pageMore() {
        header("More", "Engine, profiles, guide and about.", false);
        boolean engineOk = ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission();
        menuRow(R.drawable.ic_shield, "Built-in engine",
                engineOk
                        ? (EngineSetup.isBuiltInRunning()
                                ? "Running — built into NovaProfiles, no "
                                        + "separate Shizuku needed"
                                : "Running via external Shizuku — tap to "
                                        + "set up the built-in engine instead")
                        : (EngineSetup.isPaired()
                                ? "Paired — tap to start (one tap after "
                                        + "every restart)"
                                : "Not set up yet — tap to pair once"),
                () -> {
                    if (EngineSetup.isPaired() && !engineOk) {
                        startEngineThen(null);
                    } else if (!EngineSetup.isPaired()
                            && !EngineSetup.isBuiltInRunning()) {
                        showSetupDialog(null);
                    } else {
                        Toast.makeText(this,
                                "Engine is running. Switching is ready.",
                                Toast.LENGTH_SHORT).show();
                    }
                });
        menuRow(R.drawable.ic_plus, "Create profile",
                "Add another separate profile, or remove one",
                () -> showPage(PAGE_CREATE));
        menuRow(R.drawable.ic_swap, "Pin “Switch profile” shortcut",
                "One home-screen icon that toggles profiles",
                this::pinSwitchShortcut);
        menuRow(R.drawable.ic_tile, "Quick Settings tile",
                "Swipe down twice → pencil/edit → drag “Switch profile” "
                        + "into your tiles. Tapping it switches directly.",
                null);
        menuRow(R.drawable.ic_probe, "Probe & diagnostics",
                "Device checks and Shizuku shell diagnostics",
                () -> showPage(PAGE_PROBE));
        menuRow(R.drawable.ic_guide, "Guide",
                "How switching works, in plain words",
                () -> showPage(PAGE_GUIDE));
        menuRow(R.drawable.ic_info, "About",
                "Version, credits and coffee",
                () -> showPage(PAGE_ABOUT));
    }

    private void menuRow(int icon, String title, String sub, Runnable action) {
        LinearLayout card = addCard(12);
        LinearLayout row = Ui.row(this);
        row.addView(ui.icon(this, icon, ui.blue, 28));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(this, 16), 0, 0, 0);
        texts.addView(ui.text(this, title, 17, ui.ink, true));
        texts.addView(ui.text(this, sub, 13, ui.muted, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            row.addView(ui.text(this, "›", 24, ui.muted, false));
            card.setClickable(true);
            Ui.pressScale(card);
            card.setOnClickListener(v -> action.run());
        }
        card.addView(row);
    }

    private void pinSwitchShortcut() {
        try {
            ShortcutManager sm = getSystemService(ShortcutManager.class);
            if (sm == null || !sm.isRequestPinShortcutSupported()) {
                Toast.makeText(this,
                        "Home screen doesn't support pinning here",
                        Toast.LENGTH_LONG).show();
                return;
            }
            Intent intent = new Intent(this, MainActivity.class);
            intent.setAction(Intent.ACTION_VIEW);
            intent.putExtra(EXTRA_TOGGLE, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ShortcutInfo info = new ShortcutInfo.Builder(this, "switch-profile")
                    .setShortLabel("Switch profile")
                    .setLongLabel("Switch profile")
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_swap))
                    .setIntent(intent)
                    .build();
            sm.requestPinShortcut(info, null);
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't pin shortcut",
                    Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- CREATE / REMOVE (under More) ----------

    private void pageCreate() {
        int me = ProfileSwitcher.currentUserId();
        header("Create profile",
                "A new profile is a whole separate phone: own home screen, "
                        + "apps, accounts and files. This phone allows up "
                        + "to 3.", false);

        int demoCount = 0;
        for (ProfileSwitcher.Profile p : profiles) if (p.isDemo()) demoCount++;

        LinearLayout card = addCard(20);
        card.addView(ui.text(this, "New profile name", 16, ui.ink, true));
        final EditText nameField = new EditText(this);
        nameField.setHint("e.g. Work");
        nameField.setSingleLine(true);
        card.addView(nameField, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        TextView create = ui.pill(this, busy ? "Working…" : "Create profile", true);
        boolean canCreate = me == 0 && !busy && demoCount < 3;
        if (!canCreate) {
            create.setAlpha(0.45f);
            create.setClickable(false);
        } else {
            create.setOnClickListener(v ->
                    createProfile(nameField.getText().toString()));
        }
        card.addView(create, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        card.addView(ui.text(this, me != 0
                ? "Go back to Owner first — profiles are created from there."
                : demoCount >= 3
                        ? "You already have 3 profiles — that's this phone's limit."
                        : "Created automatically, with NovaProfiles + Shizuku "
                                + "installed inside so you can always switch back.",
                13, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));

        TextView head = ui.text(this, "Your profiles", 17, ui.ink, true);
        content.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 24, this));
        for (ProfileSwitcher.Profile p : profiles) {
            LinearLayout c = addCard(10);
            LinearLayout row = Ui.row(this);
            String name = ProfileSwitcher.displayName(this, p);
            row.addView(avatar(name, colorFor(p), 48));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Ui.dp(this, 14), 0, 0, 0);
            texts.addView(ui.text(this, name, 17, ui.ink, true));
            texts.addView(ui.text(this, p.id == 0
                    ? "Owner · user 0"
                    : p.systemName + " · user " + p.id, 13, ui.muted, false));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (p.isDemo() && me == 0) {
                TextView del = ui.pill(this, "Delete", false);
                del.setContentDescription("Delete " + name);
                del.setOnClickListener(v -> confirmRemove(p));
                row.addView(del);
            }
            c.addView(row);
        }
        content.addView(ui.text(this,
                "Removing a profile deletes everything inside it. Owner, "
                        + "NovaClone, Dual Messenger and Secure Folder can "
                        + "never be removed from here.",
                13, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
    }

    private void createProfile(String rawName) {
        if (busy) return;
        String name = CreationProbe.sanitiseName(
                rawName == null || rawName.trim().isEmpty() ? "Profile" : rawName);
        ensureShizuku(() -> {
            setBusy("Creating " + name + "…");
            new Thread(() -> {
                String[] error = {null};
                ProfileSwitcher.Profile created =
                        ProfileSwitcher.createDemo(this, name, error);
                List<ProfileSwitcher.Profile> found =
                        ProfileSwitcher.discover(this);
                runOnUiThread(() -> {
                    busy = false;
                    if (found != null) profiles = found;
                    if (created == null) {
                        showError(error[0] == null
                                ? "Couldn't create the profile." : error[0],
                                null);
                    } else {
                        Toast.makeText(this, created.systemName
                                + " created — tap it to switch",
                                Toast.LENGTH_LONG).show();
                        showPage(PAGE_HOME);
                    }
                });
            }).start();
        });
    }

    private void confirmRemove(ProfileSwitcher.Profile p) {
        if (!p.isDemo() || ProfileSwitcher.currentUserId() != 0) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 22), Ui.dp(this, 8),
                Ui.dp(this, 22), Ui.dp(this, 4));
        box.addView(ui.text(this,
                "This deletes " + ProfileSwitcher.displayName(this, p)
                        + " (user " + p.id + ") and everything inside "
                        + "it — its apps, accounts and files. This "
                        + "cannot be undone. Type REMOVE to confirm.",
                14, ui.muted, false));
        final EditText typed = new EditText(this);
        typed.setHint("REMOVE");
        typed.setSingleLine(true);
        box.addView(typed, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        new AlertDialog.Builder(this)
                .setTitle("Delete profile?")
                .setView(box)
                .setPositiveButton("Delete", (d, w) -> {
                    if (!"REMOVE".equals(typed.getText().toString().trim())) {
                        Toast.makeText(this, "Type REMOVE to confirm",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    removeProfile(p);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void removeProfile(ProfileSwitcher.Profile p) {
        if (busy) return;
        if (!p.isDemo() || CreationProbe.isProtectedId(p.id)
                || ProfileSwitcher.currentUserId() != 0) return;
        String name = ProfileSwitcher.displayName(this, p);
        ensureShizuku(() -> {
            setBusy("Deleting " + name + "…");
            new Thread(() -> {
                StringBuilder log = new StringBuilder();
                log.append("NovaProfiles delete profile\n");
                log.append("Profile: ").append(name)
                        .append(" (user ").append(p.id).append(")\n\n");
                // Re-verify from the real list: only ever delete a
                // demo profile that actually exists.
                List<ProfileSwitcher.Profile> before =
                        ProfileSwitcher.discover(this);
                ProfileSwitcher.Profile real = before == null ? null
                        : ProfileSwitcher.find(before, p.id);
                boolean verifiedGone = false;
                if (real == null || !real.isDemo()) {
                    log.append("Refused: user ").append(p.id)
                            .append(" is not a deletable created ")
                            .append("profile on this phone.\n");
                } else {
                    if (real.running) {
                        ShellProbe.Result stop =
                                CreationProbe.stopUser(p.id);
                        log.append(CreationProbe.logBlock(stop))
                                .append('\n');
                    }
                    ShellProbe.Result r = CreationProbe.removeUser(p.id);
                    log.append(CreationProbe.logBlock(r)).append('\n');
                    ShellProbe.Result list =
                            CreationProbe.listUsers("Verify deletion");
                    log.append(CreationProbe.logBlock(list));
                    List<ProfileSwitcher.Profile> after =
                            ProfileSwitcher.discover(this);
                    verifiedGone = list.ok() && after != null
                            && ProfileSwitcher.find(after, p.id)
                                    == null;
                }
                List<ProfileSwitcher.Profile> found =
                        ProfileSwitcher.discover(this);
                final boolean gone = verifiedGone;
                final String logText = log.toString();
                runOnUiThread(() -> {
                    busy = false;
                    if (found != null) profiles = found;
                    if (gone) {
                        if (prefs().getInt("created_user_id", -1)
                                == p.id) {
                            prefs().edit()
                                    .putInt("created_user_id", -1)
                                    .apply();
                        }
                        if (prefs().getInt("last_profile_id", -1)
                                == p.id) {
                            prefs().edit()
                                    .remove("last_profile_id").apply();
                        }
                        if (ProfileSwitcher.rebootProfileId(this)
                                == p.id) {
                            ProfileSwitcher.clearRebootProfile(this);
                        }
                        ProfileSwitcher.rename(this, p.id, "");
                        Toast.makeText(this, name + " deleted",
                                Toast.LENGTH_SHORT).show();
                        showPage(PAGE_HOME);
                    } else {
                        new AlertDialog.Builder(this)
                                .setTitle("Couldn't delete " + name)
                                .setMessage("Android refused, or "
                                        + "the profile is still "
                                        + "there. Copy the log and "
                                        + "send it — it names the "
                                        + "exact refusal.")
                                .setPositiveButton("Copy log",
                                        (d, w) -> copyText(
                                                "Delete profile log",
                                                logText,
                                                "Delete log copied"))
                                .setNegativeButton("Close", null)
                                .show();
                        showPage(page);
                    }
                });
            }).start();
        });
    }

    // ---------- PROBE (under More) ----------

    private void pageProbe() {
        header("Probe & diagnostics",
                "Read-only checks. Nothing here changes your phone.", false);

        boolean installed = probe.shizukuInstalled();
        boolean running = ShizukuClient.pingBinder();
        boolean granted = running && ShizukuClient.checkSelfPermission();
        if (running) ShizukuClient.refreshServerInfo();

        LinearLayout card = addCard(20);
        LinearLayout head = Ui.row(this);
        head.addView(ui.icon(this, R.drawable.ic_shield, ui.blue, 26));
        head.addView(ui.text(this, "  Shizuku", 17, ui.ink, true));
        card.addView(head);
        statusRow(card, "Installed",
                installed ? "Yes · " + probe.shizukuVersionName() : "No",
                installed);
        statusRow(card, "Running",
                running ? ShizukuClient.serverSummary() : "Not running",
                running);
        statusRow(card, "NovaProfiles permission",
                granted ? "Granted" : running ? "Not granted yet" : "Unknown",
                granted);
        card.addView(ui.text(this,
                "Use the thedjchi Shizuku fork 13.7.0 on Android 17 "
                        + "(official 13.6.0 is broken there). Start it via "
                        + "wireless debugging pairing; after a restart, "
                        + "open Shizuku and tap Start again.",
                13, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        TextView open = ui.pill(this, "Open Shizuku", false);
        open.setOnClickListener(v -> openShizuku());
        card.addView(open, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        TextView run = ui.pill(this,
                shellRunning ? "Running shell probe…" : "Run shell probe", true);
        if (!(running && granted) || shellRunning) {
            run.setAlpha(0.45f);
            run.setClickable(false);
        } else {
            run.setOnClickListener(v -> runShellProbe());
        }
        card.addView(run, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        shellStatus = ui.text(this, "", 13, ui.muted, false);
        card.addView(shellStatus, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));

        LinearLayout diag = addCard(14);
        diag.addView(ui.text(this, "Diagnostics", 17, ui.ink, true));
        TextView copy = ui.pill(this, "Copy diagnostics", true);
        copy.setOnClickListener(v -> copyText("NovaProfiles diagnostics",
                probe.diagnosticsText(), "Diagnostics copied"));
        diag.addView(copy, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));

        if (shellResults != null) {
            LinearLayout verdict = addCard(14);
            verdict.addView(ui.text(this, "What the shell found",
                    17, ui.ink, true));
            verdict.addView(ui.text(this, shellInterpretation,
                    14, ui.ink, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            TextView copyAll = ui.pill(this, "Copy shell results (full)", true);
            copyAll.setOnClickListener(v -> copyText(
                    "NovaProfiles shell probe",
                    ShellProbe.fullText(shellResults, shellInterpretation),
                    "Shell results copied"));
            verdict.addView(copyAll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
            for (ShellProbe.Result r : shellResults) {
                LinearLayout c = addCard(10);
                LinearLayout row = Ui.row(this);
                row.addView(avatar(" ", r.ok() ? ui.green : ui.amber, 12));
                row.addView(ui.text(this, "  " + r.label, 15, ui.ink, true),
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(ui.badge(this,
                        r.timedOut ? "Timed out"
                                : !r.error.isEmpty() ? "Error"
                                : "exit " + r.exitCode,
                        r.ok() ? ui.green : ui.amber,
                        r.ok() ? ui.greenSoft : ui.amberSoft));
                c.addView(row);
                TextView cmd = ui.text(this, "$ " + r.command, 13, ui.blue, true);
                cmd.setTypeface(android.graphics.Typeface.MONOSPACE);
                c.addView(cmd, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
                String body = ShellProbe.preview(r, 14);
                if (!r.error.isEmpty()) body = r.error + "\n" + body;
                TextView out = ui.text(this, body, 12, ui.muted, false);
                out.setTypeface(android.graphics.Typeface.MONOSPACE);
                out.setTextIsSelectable(true);
                c.addView(out, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
            }
        }

        for (Probe.Check ch : probe.run()) {
            LinearLayout c = addCard(10);
            LinearLayout row = Ui.row(this);
            int dot = ch.status == Probe.PASS ? ui.green
                    : ch.status == Probe.WARN ? ui.amber : ui.muted;
            row.addView(avatar(" ", dot, 12));
            row.addView(ui.text(this, "  " + ch.title, 16, ui.ink, true),
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(ui.badge(this,
                    ch.status == Probe.PASS ? "Good"
                            : ch.status == Probe.WARN ? "Look" : "Info",
                    dot,
                    ch.status == Probe.PASS ? ui.greenSoft
                            : ch.status == Probe.WARN ? ui.amberSoft : ui.chip));
            c.addView(row);
            c.addView(ui.text(this, ch.value, 14, ui.ink, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
            c.addView(ui.text(this, ch.meaning, 13, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 4, this));
        }
    }

    private void statusRow(LinearLayout card, String label, String value,
                           boolean good) {
        LinearLayout r = Ui.row(this);
        r.addView(avatar(" ", good ? ui.green : ui.amber, 12));
        r.addView(ui.text(this, "  " + label, 15, ui.ink, true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(ui.badge(this, value, good ? ui.green : ui.amber,
                good ? ui.greenSoft : ui.amberSoft));
        card.addView(r, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
    }

    private void runShellProbe() {
        if (shellRunning) return;
        shellRunning = true;
        showPage(PAGE_PROBE);
        new Thread(() -> {
            List<ShellProbe.Result> results = ShellProbe.runAll(
                    (label, index, total) -> runOnUiThread(() -> {
                        if (shellStatus != null) {
                            shellStatus.setText("Running " + (index + 1) + "/"
                                    + total + ": " + label + "…");
                        }
                    }));
            String interpretation = ShellProbe.interpret(
                    results, Math.max(0, probe.storageFreeBytes()));
            runOnUiThread(() -> {
                shellResults = results;
                shellInterpretation = interpretation;
                shellRunning = false;
                if (page == PAGE_PROBE) showPage(PAGE_PROBE);
            });
        }).start();
    }

    // ---------- APP GUARD (under More) ----------

    private void pageGuard() {
        header("App Guard",
                "Hidden admin apps that won't uninstall — find and "
                        + "remove them.", false);
        engineBanner();
        LinearLayout removeEntry = addCard(14);
        removeEntry.addView(ui.text(this, "Remove Apps", 17,
                ui.ink, true));
        removeEntry.addView(ui.text(this,
                "Every installed app in this profile — my apps and "
                        + "system apps — each with its own Remove "
                        + "button. No scan needed first.",
                14, ui.muted, false), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        TextView openRemove = ui.pill(this, "Remove Apps", true);
        openRemove.setOnClickListener(v -> {
            removeOrigin = PAGE_GUARD;
            showPage(PAGE_REMOVE);
        });
        removeEntry.addView(openRemove, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        LinearLayout intro = addCard(14);
        intro.addView(ui.text(this,
                "Scans this profile for apps holding device-admin, "
                        + "accessibility or hidden status. Core Samsung/"
                        + "Android apps and NovaProfiles itself are never "
                        + "offered for removal.",
                14, ui.muted, false));
        TextView scan = ui.pill(this, guardScanning
                ? "Scanning…" : "Scan now", true);
        scan.setOnClickListener(v -> {
            if (!guardScanning) ensureShizuku(this::scanGuard);
        });
        intro.addView(scan, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        if (guardLog.length() > 0) {
            TextView copy = ui.pill(this, "Copy App Guard log", false);
            copy.setOnClickListener(v -> copyText("App Guard log",
                    guardLog.toString(), "App Guard log copied"));
            intro.addView(copy, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }

        // Installment Lock Doctor (any brand/model).
        LinearLayout doctor = addCard(16);
        doctor.addView(ui.text(this, "Installment Lock Doctor",
                17, ui.ink, true));
        doctor.addView(ui.text(this,
                "Phone fully paid but still locking (calls/messages "
                        + "blocked, few minutes' use)? Diagnose "
                        + "Knox Guard, device-owner and financing "
                        + "locks on any brand — Samsung, Tecno/"
                        + "Infinix/itel, Xiaomi, Oppo/Vivo, Pixel, "
                        + "Nokia and providers like PayJoy, M-KOPA, "
                        + "Watu, EasyBuy, CDcare, CredPal. "
                        + "Diagnosis + legitimate release routes "
                        + "only; no bypass.",
                13, ui.muted, false), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        TextView runDoctor = ui.pill(this, doctorRunning
                ? "Diagnosing…" : "Run Lock Doctor", true);
        runDoctor.setOnClickListener(v -> {
            if (!doctorRunning) ensureShizuku(this::runLockDoctor);
        });
        doctor.addView(runDoctor, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        if (doctorReport != null) {
            doctor.addView(ui.text(this, doctorReport.verdict, 15,
                    ui.ink, true), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
            doctor.addView(ui.text(this, doctorReport.guidance, 13,
                    ui.muted, false), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
            for (LockDoctor.Finding f : doctorReport.findings) {
                doctor.addView(ui.text(this,
                        "• " + f.label + " (" + f.pkg + ")"
                                + (f.provider != null
                                        ? " — " + f.provider : "")
                                + (f.deviceOwner
                                        ? " · DEVICE OWNER" : "")
                                + (f.deviceAdmin
                                        ? " · device admin" : "")
                                + (f.hidden ? " · hidden" : ""),
                        12, ui.muted, false), Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 6,
                        this));
            }
            TextView copyReport = ui.pill(this,
                    "Copy doctor report", false);
            copyReport.setOnClickListener(v -> copyText(
                    "Lock Doctor report", doctorReport.text,
                    "Report copied — take it with proof of full "
                            + "payment"));
            doctor.addView(copyReport, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            TextView adminSettings = ui.pill(this,
                    "Open Device admin settings", false);
            adminSettings.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(
                            "android.settings.DEVICE_ADMIN_SETTINGS"));
                } catch (Exception e) {
                    Toast.makeText(this,
                            "Search Settings for Device admin apps",
                            Toast.LENGTH_LONG).show();
                }
            });
            doctor.addView(adminSettings, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }

        if (guardApps != null) {
            if (guardApps.isEmpty()) {
                LinearLayout card = addCard(16);
                card.addView(ui.text(this,
                        "Nothing suspicious found in this profile. 🎉",
                        15, ui.ink, true));
            }
            for (AppGuard.GuardApp g : guardApps) guardCard(g);
        }

        List<String[]> removed = AppGuard.removedSystemApps(this);
        if (!removed.isEmpty()) {
            LinearLayout card = addCard(16);
            card.addView(ui.text(this, "Removed system apps",
                    16, ui.ink, true));
            card.addView(ui.text(this,
                    "Removed for this profile only — restore brings "
                            + "them back.",
                    13, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
            for (String[] r : removed) {
                TextView restore = ui.pill(this,
                        "Restore " + r[1], false);
                restore.setOnClickListener(v -> ensureShizuku(() -> {
                    setBusy("Restoring " + r[1] + "…");
                    new Thread(() -> {
                        String err = AppGuard.restore(this, r[0], guardLog);
                        runOnUiThread(() -> {
                            busy = false;
                            Toast.makeText(this, err == null
                                    ? r[1] + " restored" : err,
                                    Toast.LENGTH_LONG).show();
                            showPage(PAGE_GUARD);
                        });
                    }).start();
                }));
                card.addView(restore, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            }
        }
    }

    private void runLockDoctor() {
        doctorRunning = true;
        showPage(PAGE_GUARD);
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            LockDoctor.Report report =
                    LockDoctor.diagnose(this, log);
            runOnUiThread(() -> {
                doctorRunning = false;
                doctorReport = report;
                guardLog.append(log);
                if (page == PAGE_GUARD) showPage(PAGE_GUARD);
            });
        }).start();
    }

    private void scanGuard() {
        guardScanning = true;
        showPage(PAGE_GUARD);
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            List<AppGuard.GuardApp> found = AppGuard.scan(this, log);
            runOnUiThread(() -> {
                guardScanning = false;
                guardLog.append(log);
                if (found == null) {
                    Toast.makeText(this,
                            "Scan failed — is the engine running?",
                            Toast.LENGTH_LONG).show();
                } else {
                    guardApps = found;
                }
                if (page == PAGE_GUARD) showPage(PAGE_GUARD);
            });
        }).start();
    }

    private void guardCard(AppGuard.GuardApp g) {
        LinearLayout card = addCard(16);
        card.addView(ui.text(this, g.label, 17, ui.ink, true));
        card.addView(ui.text(this, g.pkg, 12, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 2, this));
        StringBuilder badges = new StringBuilder();
        if (g.deviceOwner) badges.append("👑 Device owner  ");
        if (g.profileOwner) badges.append("👑 Profile owner  ");
        if (g.deviceAdmin) badges.append("🛡 Device admin  ");
        if (g.accessibility) badges.append("♿ Accessibility on  ");
        if (g.hidden && g.hiddenKnown) badges.append("🙈 Hidden  ");
        if (g.system) badges.append("⚙ System app  ");
        if (g.disabled) badges.append("⏸ Disabled  ");
        if (g.deviceAdmin || g.deviceOwner || g.profileOwner) {
            badges.append("🔒 Can't uninstall normally");
        }
        card.addView(ui.text(this, badges.toString().trim(), 13,
                ui.amber, true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));

        if (g.protectedCore) {
            card.addView(ui.text(this,
                    "Protected core app — NovaProfiles never removes this.",
                    13, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            return;
        }
        if (g.deviceOwner || g.profileOwner) {
            card.addView(ui.text(this,
                    "Owner app — special removal. Android does not let "
                            + "the shell delete a device/profile owner. "
                            + "Remove it through the app's own admin "
                            + "removal flow, or factory reset as last "
                            + "resort. Disabling below may still work.",
                    13, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        } else {
            TextView remove = ui.pill(this, "Remove app", true);
            remove.setOnClickListener(v -> confirmRemoveGuard(g));
            card.addView(remove, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        }
        TextView disable = ui.pill(this,
                g.disabled ? "Enable app" : "Disable (softer)", false);
        disable.setOnClickListener(v -> ensureShizuku(() -> {
            setBusy((g.disabled ? "Enabling " : "Disabling ")
                    + g.label + "…");
            new Thread(() -> {
                String err = g.disabled
                        ? AppGuard.enable(g.pkg, guardLog)
                        : AppGuard.disable(g, guardLog);
                runOnUiThread(() -> {
                    busy = false;
                    page = PAGE_GUARD;
                    Toast.makeText(this, err == null
                            ? g.label + (g.disabled
                                    ? " enabled" : " disabled") : err,
                            Toast.LENGTH_LONG).show();
                    scanGuard();
                });
            }).start();
        }));
        card.addView(disable, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
    }

    private void confirmRemoveGuard(AppGuard.GuardApp g) {
        confirmRemoveGuard(g, PAGE_GUARD, guardLog);
    }

    private void confirmRemoveGuard(AppGuard.GuardApp g,
            int returnPage, StringBuilder log) {
        if (g.system) {
            // Typed confirm for system apps.
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = Ui.dp(this, 20);
            box.setPadding(pad, pad / 2, pad, 0);
            box.addView(ui.text(this,
                    "Remove system app " + g.label + " (" + g.pkg
                            + ") for this profile? It can be restored "
                            + "later from App Guard. Type REMOVE to "
                            + "confirm.",
                    14, ui.muted, false));
            final EditText typed = new EditText(this);
            typed.setHint("REMOVE");
            box.addView(typed, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
            new AlertDialog.Builder(this)
                    .setTitle("Remove " + g.label + "?")
                    .setView(box)
                    .setPositiveButton("Remove", (d, w) -> {
                        if ("REMOVE".equals(
                                typed.getText().toString().trim())) {
                            removeGuard(g, returnPage, log);
                        } else {
                            Toast.makeText(this,
                                    "Type REMOVE exactly to confirm.",
                                    Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Remove " + g.label + "?")
                .setMessage(g.label + " (" + g.pkg + ") will be "
                        + (g.deviceAdmin
                                ? "deactivated and uninstalled"
                                : "uninstalled")
                        + " from this profile. Its data goes with it.")
                .setPositiveButton("Remove",
                        (d, w) -> removeGuard(g, returnPage, log))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void removeGuard(AppGuard.GuardApp g,
            int returnPage, StringBuilder log) {
        ensureShizuku(() -> {
            setBusy("Removing " + g.label + "…");
            new Thread(() -> {
                String deactivate = AppGuard.tryDeactivateAdmin(g, log);
                AppGuard.stripAccessibility(g, log);
                AppGuard.forceStop(g, log);
                String err = null;
                if ("non-test".equals(deactivate)) {
                    err = "non-test";
                } else {
                    err = AppGuard.uninstall(this, g, log);
                }
                final String result = err;
                runOnUiThread(() -> {
                    busy = false;
                    page = returnPage;
                    if (result == null) {
                        Toast.makeText(this, g.label + " removed 🎉",
                                Toast.LENGTH_LONG).show();
                        // Verified gone — drop it from every list.
                        if (removeApps != null) {
                            removeApps.removeIf(a -> a.pkg.equals(g.pkg));
                        }
                        guardApps = null;
                        pickerApps = null;
                        if (returnPage == PAGE_GUARD) scanGuard();
                        else showPage(PAGE_REMOVE);
                    } else if ("non-test".equals(result)) {
                        // Android only lets the user deactivate a
                        // production admin. Guide them there.
                        new AlertDialog.Builder(this)
                                .setTitle("One toggle in Settings")
                                .setMessage(g.label + " holds device-"
                                        + "admin that Android only lets "
                                        + "you switch off yourself. Tap "
                                        + "Open, turn " + g.label
                                        + " OFF in Device admin apps, "
                                        + "come back and tap Remove "
                                        + "again — NovaProfiles finishes "
                                        + "the uninstall.")
                                .setPositiveButton("Open Device admin apps",
                                        (d, w) -> {
                                    try {
                                        startActivity(new Intent(
                                                "android.settings."
                                                + "DEVICE_ADMIN_SETTINGS"));
                                    } catch (Exception e) {
                                        startActivity(new Intent(
                                                android.provider.Settings
                                                .ACTION_SECURITY_SETTINGS));
                                    }
                                })
                                .setNegativeButton("Later", null)
                                .show();
                        showPage(returnPage);
                    } else {
                        Toast.makeText(this, result,
                                Toast.LENGTH_LONG).show();
                        showPage(returnPage);
                    }
                });
            }).start();
        });
    }


    // ---------- REMOVE APPS (v0.9.2: every app, visible Remove) ----------

    private void pageRemove() {
        header("Remove Apps",
                "Every app in this profile, each with its own "
                        + "Remove button.", false);
        boolean engineReady = engineBanner();
        LinearLayout intro = addCard(14);
        intro.addView(ui.text(this,
                "My apps uninstall completely (data goes with "
                        + "them). System apps are removed for this "
                        + "profile only and can be restored from "
                        + "App Guard. Protected core apps are never "
                        + "offered for removal.",
                14, ui.muted, false));
        TextView load = ui.pill(this, removeScanning
                ? "Loading apps…"
                : removeApps == null ? "Load all apps" : "Refresh list",
                true);
        load.setOnClickListener(v -> {
            if (!removeScanning) ensureShizuku(this::loadRemoveApps);
        });
        intro.addView(load, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        if (removeLog.length() > 0) {
            TextView copy = ui.pill(this, "Copy Remove Apps log", false);
            copy.setOnClickListener(v -> copyText("Remove Apps log",
                    removeLog.toString(), "Remove Apps log copied"));
            intro.addView(copy, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }

        // All / My apps / System filter chips.
        LinearLayout chips = Ui.row(this);
        String[] names = {"All", "My apps", "System"};
        for (int i = 0; i < names.length; i++) {
            final int f = i;
            TextView chip = ui.pill(this, names[i], removeFilter == i);
            chip.setOnClickListener(v -> {
                removeFilter = f;
                showPage(PAGE_REMOVE);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(this, 10);
            chips.addView(chip, lp);
        }
        content.addView(chips, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));

        searchField(PAGE_REMOVE, this::renderRemoveList);
        if (engineReady && removeApps == null && !removeScanning
                && !removeLoadFailed) {
            loadRemoveApps();
        } else {
            renderRemoveList();
        }
    }

    private void loadRemoveApps() {
        if (removeScanning) return;
        removeScanning = true;
        removeLoadFailed = false;
        if (page == PAGE_REMOVE) renderRemoveList();
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            List<AppGuard.GuardApp> found = AppGuard.scanAll(this, log);
            runOnUiThread(() -> {
                removeScanning = false;
                removeLog.append(log);
                if (found == null) {
                    removeLoadFailed = true;
                    Toast.makeText(this,
                            "Couldn't list apps — is the engine "
                                    + "running? Copy the log below.",
                            Toast.LENGTH_LONG).show();
                } else {
                    removeApps = found;
                }
                if (page == PAGE_REMOVE) showPage(PAGE_REMOVE);
            });
        }).start();
    }

    private void renderRemoveList() {
        if (page != PAGE_REMOVE || listContainer == null) return;
        listContainer.removeAllViews();
        if (removeApps == null) {
            LinearLayout card = ui.card(this);
            card.addView(ui.text(this, removeScanning
                    ? "Loading every app in this profile…"
                    : removeLoadFailed
                            ? "Listing failed — tap Load all apps "
                                    + "to retry, or copy the log."
                            : "Tap Load all apps above.",
                    14, ui.muted, false));
            listContainer.addView(card, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            return;
        }
        String q = pickerQuery.trim().toLowerCase(java.util.Locale.US);
        java.util.List<AppGuard.GuardApp> matching =
                new java.util.ArrayList<>();
        for (AppGuard.GuardApp g : removeApps) {
            if (removeFilter == 1 && g.system) continue;
            if (removeFilter == 2 && !g.system) continue;
            if (!q.isEmpty()
                    && !g.label.toLowerCase(java.util.Locale.US)
                            .contains(q)
                    && !g.pkg.toLowerCase(java.util.Locale.US)
                            .contains(q)) {
                continue;
            }
            matching.add(g);
        }
        LinearLayout count = ui.card(this);
        count.addView(ui.text(this,
                matching.size() + (matching.size() == 1
                        ? " app" : " apps")
                        + (removeFilter == 1 ? " · my apps"
                                : removeFilter == 2 ? " · system"
                                        : " · all"),
                14, ui.ink, true));
        listContainer.addView(count, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        // Cap rendered rows so search stays responsive on phones with
        // hundreds of packages; search/filter reveals the rest.
        int cap = Math.min(matching.size(), 200);
        for (int i = 0; i < cap; i++) removeRow(matching.get(i));
        if (matching.size() > cap) {
            LinearLayout more = ui.card(this);
            more.addView(ui.text(this,
                    "Showing first " + cap + " of " + matching.size()
                            + " — search or use My apps / System "
                            + "to find the rest.",
                    13, ui.muted, false));
            listContainer.addView(more, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }
    }

    private void removeRow(AppGuard.GuardApp g) {
        LinearLayout card = ui.card(this);
        listContainer.addView(card, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        LinearLayout row = Ui.row(this);
        if (g.icon != null) {
            android.widget.ImageView iv =
                    new android.widget.ImageView(this);
            iv.setImageDrawable(g.icon);
            row.addView(iv, new LinearLayout.LayoutParams(
                    Ui.dp(this, 40), Ui.dp(this, 40)));
        }
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        texts.addView(ui.text(this, g.label, 15, ui.ink, true));
        texts.addView(ui.text(this, g.pkg, 11, ui.muted, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean owner = g.deviceOwner || g.profileOwner;
        if (g.protectedCore) {
            row.addView(ui.badge(this,
                    "com.samsung.android.kgclient".equals(g.pkg)
                            ? "Provider-only" : "Protected",
                    ui.amber, ui.amberSoft));
        } else if (owner) {
            row.addView(ui.badge(this, "Provider-only",
                    ui.amber, ui.amberSoft));
        } else {
            TextView remove = ui.pill(this, "Remove", true);
            remove.setContentDescription("Remove " + g.label);
            remove.setOnClickListener(v ->
                    confirmRemoveGuard(g, PAGE_REMOVE, removeLog));
            row.addView(remove);
        }
        card.addView(row);

        StringBuilder badges = new StringBuilder();
        badges.append(g.system ? "⚙ System app  " : "📱 My app  ");
        if (g.deviceOwner) badges.append("👑 Device owner  ");
        if (g.profileOwner) badges.append("👑 Profile owner  ");
        if (g.deviceAdmin) badges.append("🛡 Device admin  ");
        if (g.accessibility) badges.append("♿ Accessibility on  ");
        if (g.hidden && g.hiddenKnown) badges.append("🙈 Hidden  ");
        if (g.disabled) badges.append("⏸ Disabled  ");
        LinearLayout second = Ui.row(this);
        second.addView(ui.text(this, badges.toString().trim(), 12,
                ui.muted, false), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // Softer alternative, same as App Guard offers — never for
        // protected core apps.
        if (!g.protectedCore && (g.system || owner || g.disabled)) {
            TextView disable = ui.pill(this,
                    g.disabled ? "Enable" : "Disable", false);
            disable.setOnClickListener(v -> removeDisable(g));
            second.addView(disable);
        }
        card.addView(second, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
        if (owner && !g.protectedCore) {
            card.addView(ui.text(this,
                    "Owner app — only the provider / its own admin "
                            + "removal flow can remove it. Disable "
                            + "may still work.",
                    12, ui.muted, false), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
        }
    }

    private void removeDisable(AppGuard.GuardApp g) {
        ensureShizuku(() -> {
            setBusy((g.disabled ? "Enabling " : "Disabling ")
                    + g.label + "…");
            new Thread(() -> {
                String err = g.disabled
                        ? AppGuard.enable(g.pkg, removeLog)
                        : AppGuard.disable(g, removeLog);
                runOnUiThread(() -> {
                    busy = false;
                    page = PAGE_REMOVE;
                    if (err == null) g.disabled = !g.disabled;
                    Toast.makeText(this, err == null
                            ? g.label + (g.disabled
                                    ? " disabled" : " enabled") : err,
                            Toast.LENGTH_LONG).show();
                    showPage(PAGE_REMOVE);
                });
            }).start();
        });
    }


    // ---------- APP LOCK / HIDE / CLONE (under More) ----------

    private void ensurePicker(Runnable then) {
        if (pickerApps != null) { then.run(); return; }
        new Thread(() -> {
            java.util.List<Apps.Entry> apps = Apps.launchable(this);
            runOnUiThread(() -> { pickerApps = apps; then.run(); });
        }).start();
    }

    private void searchField(int pageId, Runnable renderList) {
        final EditText search = new EditText(this);
        search.setHint("Search apps…");
        search.setText(pickerQuery);
        search.setSelection(pickerQuery.length());
        search.setSingleLine(true);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a,
                    int b, int c) { }
            @Override public void afterTextChanged(
                    android.text.Editable s) {
                String q = s.toString();
                if (!q.equals(pickerQuery)) {
                    pickerQuery = q;
                    // Rebuild ONLY the list below — the search field
                    // keeps focus and the keyboard stays up (v0.7;
                    // whole-page rebuilds ate every keystroke).
                    search.postDelayed(() -> {
                        if (page == pageId && q.equals(pickerQuery)) {
                            renderList.run();
                        }
                    }, 250);
                }
            }
        });
        LinearLayout card = addCard(14);
        card.addView(search);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(listContainer);
    }

    private LinearLayout appRow(Apps.Entry e, String actionLabel,
                                boolean primary, Runnable action) {
        return appRowInto(listContainer != null ? listContainer
                : content, e, actionLabel, primary, action);
    }

    private LinearLayout appRowInto(LinearLayout parent, Apps.Entry e,
                                    String actionLabel,
                                    boolean primary, Runnable action) {
        LinearLayout card = ui.card(this);
        parent.addView(card, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        LinearLayout row = Ui.row(this);
        if (e.icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageDrawable(e.icon);
            row.addView(iv, new LinearLayout.LayoutParams(
                    Ui.dp(this, 40), Ui.dp(this, 40)));
        }
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);
        texts.addView(ui.text(this, e.label, 15, ui.ink, true));
        texts.addView(ui.text(this, e.pkg, 11, ui.muted, false));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionLabel != null) {
            TextView btn = ui.pill(this, actionLabel, primary);
            btn.setOnClickListener(v -> action.run());
            row.addView(btn);
        }
        card.addView(row);
        return card;
    }

    private void pageLock() {
        header("App Lock",
                "Locked apps open behind fingerprint / PIN.", false);
        LinearLayout card = addCard(16);
        card.addView(ui.text(this, "Setup checklist", 16, ui.ink, true));
        boolean a11y = AppLock.hasAccessibility(this);
        boolean usage = AppLock.hasUsageAccess(this);
        boolean overlay = AppLock.hasOverlay(this);
        boolean pin = AppLock.hasPin(this);
        checklistRow(card, a11y,
                "Accessibility watcher (instant lock screen)",
                a11y ? null : () -> {
                    AppLock.openAccessibilitySettings(this);
                    Toast.makeText(this,
                            "Installed apps → NovaProfiles App Lock "
                                    + "→ turn on, then come back.",
                            Toast.LENGTH_LONG).show();
                });
        checklistRow(card, usage, "Usage Access (backup watcher)",
                usage ? null : () -> {
                    AppLock.openUsageAccessSettings(this);
                    Toast.makeText(this,
                            "Find NovaProfiles and turn on Usage "
                                    + "Access, then come back.",
                            Toast.LENGTH_LONG).show();
                });
        checklistRow(card, overlay, "Display over other apps",
                overlay ? null : () -> {
                    AppLock.openOverlaySettings(this);
                    Toast.makeText(this,
                            "Allow NovaProfiles to display over "
                                    + "other apps, then come back.",
                            Toast.LENGTH_LONG).show();
                });
        checklistRow(card, pin, pin ? "PIN set" : "Set a PIN",
                () -> setPinDialog());
        TextView test = ui.pill(this, "Test lock screen", false);
        test.setOnClickListener(v -> {
            java.util.Set<String> locked = AppLock.locked(this);
            String target = locked.isEmpty()
                    ? getPackageName() : locked.iterator().next();
            Intent i = new Intent(this, LockActivity.class);
            i.putExtra("pkg", target);
            i.putExtra("test", true);
            startActivity(i);
        });
        card.addView(test, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 14, this));
        String[] modes = {"Relock: immediately", "Relock: after 1 minute",
                "Relock: when screen turns off"};
        TextView modeBtn = ui.pill(this,
                modes[AppLock.relockMode(this)], false);
        modeBtn.setOnClickListener(v -> {
            int next = (AppLock.relockMode(this) + 1) % 3;
            AppLock.setRelockMode(this, next);
            AppLock.relockAll();
            showPage(PAGE_LOCK);
        });
        card.addView(modeBtn, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        boolean admin = isDeviceAdmin();
        TextView adminBtn = ui.pill(this, admin
                ? "Anti-uninstall: ON (tap to manage)"
                : "Anti-uninstall: OFF — turn on", false);
        adminBtn.setOnClickListener(v -> {
            if (admin) {
                startActivity(new Intent(
                        "android.settings.DEVICE_ADMIN_SETTINGS"));
            } else {
                Intent i = new Intent(android.app.admin.DevicePolicyManager
                        .ACTION_ADD_DEVICE_ADMIN);
                i.putExtra(android.app.admin.DevicePolicyManager
                        .EXTRA_DEVICE_ADMIN,
                        new android.content.ComponentName(this,
                                NovaAdminReceiver.class));
                i.putExtra(android.app.admin.DevicePolicyManager
                        .EXTRA_ADD_EXPLANATION,
                        "Blocks casual uninstall of NovaProfiles so App "
                                + "Lock can't be removed by force. You can "
                                + "turn it off any time in Settings → "
                                + "Device admin apps.");
                startActivity(i);
            }
        });
        card.addView(adminBtn, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));

        searchField(PAGE_LOCK, this::renderLockList);
        ensurePicker(this::renderLockList);
    }

    private void checklistRow(LinearLayout card, boolean done,
                              String label, Runnable action) {
        LinearLayout row = Ui.row(this);
        row.addView(avatar(" ", done ? ui.green : ui.amber, 12));
        row.addView(ui.text(this, "  " + label, 14, ui.ink, false),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            TextView b = ui.pill(this, done ? "Change" : "Allow", !done);
            b.setOnClickListener(v -> action.run());
            row.addView(b);
        } else {
            row.addView(ui.badge(this, "On", ui.green, ui.greenSoft));
        }
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
    }

    private void renderLockList() {
        if (page != PAGE_LOCK || listContainer == null) return;
        listContainer.removeAllViews();
        if (pickerApps == null) {
            LinearLayout card = ui.card(this);
            card.addView(ui.text(this, "Loading apps…", 14,
                    ui.muted, false));
            listContainer.addView(card, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            return;
        }
        java.util.Set<String> locked = AppLock.locked(this);
        // Lock NovaProfiles itself, always first.
        Apps.Entry self = new Apps.Entry();
        self.pkg = getPackageName();
        self.label = "NovaProfiles (this app)";
        try {
            self.icon = getPackageManager()
                    .getApplicationIcon(getPackageName());
        } catch (Exception ignored) {
        }
        if (Apps.matches(self, pickerQuery)) {
            boolean isLocked = locked.contains(self.pkg);
            appRow(self, isLocked ? "🔒 Locked" : "Lock", isLocked,
                    () -> toggleLock(self.pkg, !isLocked));
        }
        for (Apps.Entry e : pickerApps) {
            if (e.pkg.equals(getPackageName())) continue;
            if (!Apps.matches(e, pickerQuery)) continue;
            boolean isLocked = locked.contains(e.pkg);
            appRow(e, isLocked ? "🔒 Locked" : "Lock", isLocked,
                    () -> toggleLock(e.pkg, !isLocked));
        }
    }

    private void toggleLock(String pkg, boolean lock) {
        AppLock.setLocked(this, pkg, lock);
        if (!AppLock.locked(this).isEmpty()) {
            LockService.start(this);
        } else {
            LockService.stop(this);
        }
        renderLockList();
    }

    private boolean isDeviceAdmin() {
        android.app.admin.DevicePolicyManager dpm =
                (android.app.admin.DevicePolicyManager) getSystemService(
                        DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isAdminActive(
                new android.content.ComponentName(this,
                        NovaAdminReceiver.class));
    }

    private void setPinDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(ui.text(this,
                "Choose a 4–8 digit PIN. It is stored only as a salted "
                        + "hash. If you forget it, fingerprint still "
                        + "unlocks; recovery is removing App Lock data "
                        + "in Settings → Apps → NovaProfiles.",
                14, ui.muted, false));
        final EditText pin = new EditText(this);
        pin.setHint("New PIN");
        pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        box.addView(pin, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        new AlertDialog.Builder(this)
                .setTitle("Set App Lock PIN")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String v = pin.getText().toString().trim();
                    if (v.length() < 4 || v.length() > 8) {
                        Toast.makeText(this, "PIN must be 4–8 digits.",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    AppLock.setPin(this, v);
                    Toast.makeText(this, "PIN saved", Toast.LENGTH_SHORT)
                            .show();
                    showPage(PAGE_LOCK);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pageHide() {
        header("Hide Apps",
                "Hidden apps leave the launcher; data is preserved.",
                false);
        engineBanner();
        LinearLayout intro = addCard(14);
        intro.addView(ui.text(this,
                "Hiding works in this profile only and is verified "
                        + "after every tap. Restore any time from the "
                        + "hidden list. If an icon lingers, tap Refresh "
                        + "launcher.", 14, ui.muted, false));
        LinearLayout row = Ui.row(this);
        TextView refresh = ui.pill(this, "Refresh launcher", false);
        refresh.setOnClickListener(v -> ensureShizuku(() -> {
            setBusy("Refreshing launcher…");
            new Thread(() -> {
                String err = HideApps.refreshLauncher(hideLog);
                runOnUiThread(() -> {
                    busy = false;
                    Toast.makeText(this, err == null
                            ? "Launcher refreshed" : err,
                            Toast.LENGTH_LONG).show();
                    showPage(PAGE_HIDE);
                });
            }).start();
        }));
        row.addView(refresh, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (hideLog.length() > 0) {
            TextView copy = ui.pill(this, "Copy Hide log", false);
            copy.setOnClickListener(v -> copyText("Hide log",
                    hideLog.toString(), "Hide log copied"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = Ui.dp(this, 10);
            row.addView(copy, lp);
        }
        intro.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));

        java.util.List<String[]> hidden = HideApps.hidden(this);
        if (!hidden.isEmpty()) {
            LinearLayout card = addCard(14);
            card.addView(ui.text(this, "Hidden apps", 16, ui.ink, true));
            for (String[] h : hidden) {
                LinearLayout r = Ui.row(this);
                r.addView(ui.text(this, h[1], 15, ui.ink, false),
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                r.addView(ui.badge(this,
                        "disable".equals(h[2]) ? "Disabled" : "Hidden ✓",
                        ui.green, ui.greenSoft));
                TextView b = ui.pill(this, "Unhide", true);
                b.setOnClickListener(v -> hideAction(h[0], h[1], false));
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = Ui.dp(this, 10);
                r.addView(b, lp);
                card.addView(r, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            }
        }
        searchField(PAGE_HIDE, this::renderHideList);
        ensurePicker(this::renderHideList);
    }

    private void renderHideList() {
        if (page != PAGE_HIDE || listContainer == null) return;
        listContainer.removeAllViews();
        if (pickerApps == null) {
            LinearLayout card = ui.card(this);
            card.addView(ui.text(this, "Loading apps…", 14,
                    ui.muted, false));
            listContainer.addView(card, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            return;
        }
        java.util.Set<String> hiddenPkgs = new java.util.HashSet<>();
        for (String[] h : HideApps.hidden(this)) hiddenPkgs.add(h[0]);
        for (Apps.Entry e : pickerApps) {
            if (!Apps.matches(e, pickerQuery)) continue;
            boolean isHidden = hiddenPkgs.contains(e.pkg);
            boolean prot = AppGuard.isProtected(e.pkg);
            LinearLayout card = appRow(e,
                    prot ? "Protected" : isHidden ? "Unhide" : "Hide",
                    isHidden, () -> {
                        if (prot) {
                            Toast.makeText(this,
                                    "Protected core app — never hidden.",
                                    Toast.LENGTH_SHORT).show();
                        } else if (isHidden) {
                            hideAction(e.pkg, e.label, false);
                        } else {
                            new AlertDialog.Builder(this)
                                    .setTitle("Hide " + e.label + "?")
                                    .setMessage(e.label + " (" + e.pkg
                                            + ") will disappear from "
                                            + "the launcher in this "
                                            + "profile. Its data is "
                                            + "kept; unhide it here "
                                            + "any time.")
                                    .setPositiveButton("Hide",
                                            (d, w) -> hideAction(
                                                    e.pkg, e.label,
                                                    true))
                                    .setNegativeButton("Cancel", null)
                                    .show();
                        }
                    });
            if (isHidden) {
                card.addView(ui.badge(this, "Hidden ✓ — verified",
                        ui.green, ui.greenSoft), Ui.lp(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
            }
        }
    }

    private void hideAction(String pkg, String label, boolean hide) {
        ensureShizuku(() -> {
            setBusy((hide ? "Hiding " : "Unhiding ") + label + "…");
            new Thread(() -> {
                String err = hide
                        ? HideApps.hide(this, pkg, label, hideLog)
                        : HideApps.unhide(this, pkg, "", hideLog);
                runOnUiThread(() -> {
                    busy = false;
                    Toast.makeText(this, err == null
                            ? label + (hide
                                    ? " hidden 🙈 (verified)"
                                    : " is back (verified)")
                            : err, Toast.LENGTH_LONG).show();
                    pickerApps = null;
                    showPage(PAGE_HIDE);
                });
            }).start();
        });
    }

    private void pageClone() {
        header("Clone Apps",
                "Second copies, real-time — no profile switch.", false);
        boolean engineReady = engineBanner();
        LinearLayout intro = addCard(14);
        boolean space = CloneApps.spaceExists(this);
        CloneApps.SpaceOwner owner = CloneApps.spaceOwner(this);
        String ownerLine;
        switch (owner) {
            case NOVAPROFILES:
                ownerLine = "\n✓ NovaProfiles owns Clone Space — "
                        + "no NovaClone needed. Clone Space clones "
                        + "update automatically with the original.";
                break;
            case NOVACLONE:
                ownerLine = "\nClone Space is still owned by "
                        + "NovaClone. Tap Take over below: NovaClone "
                        + "hands ownership to NovaProfiles once "
                        + "(consent inside Clone Space), after which "
                        + "NovaClone can be uninstalled and cloning "
                        + "works from NovaProfiles alone.";
                break;
            case UNKNOWN:
                ownerLine = "\nA work profile exists but neither "
                        + "NovaProfiles nor NovaClone owns it, so "
                        + "Clone Space cloning is unavailable. Same "
                        + "profile cloning still works.";
                break;
            default:
                ownerLine = "\nClone Space isn't set up yet — set "
                        + "it up below with NovaProfiles alone (no "
                        + "NovaClone), or use Same profile cloning "
                        + "without it.";
        }
        intro.addView(ui.text(this,
                "Two ways to clone, both work:\n"
                        + "• Clone Space — second copy in Clone Space, "
                        + "own account/data, badged icon, native "
                        + "speed.\n"
                        + "• Same profile — second copy here in Owner "
                        + "beside the original, repackaged on-device "
                        + "with a new package name and signed by "
                        + "NovaProfiles. Finance/Play Integrity apps "
                        + "may refuse it — the scan tells you first."
                        + ownerLine,
                14, ui.muted, false));
        if (owner == CloneApps.SpaceOwner.NOVACLONE) {
            int nv = CloneApps.novaCloneVersion(this);
            if (nv < CloneApps.NOVACLONE_TRANSFER_MIN) {
                intro.addView(ui.text(this, nv < 0
                        ? "⚠ NovaClone isn't installed in Owner. "
                                + "Install NovaClone v0.2.1 once for "
                                + "the handover, then tap Take over."
                        : "⚠ Update NovaClone to v0.2.1 first "
                                + "(install over the old one — it "
                                + "updates inside Clone Space too), "
                                + "then tap Take over.",
                        13, ui.amber, true), Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10,
                        this));
            }
            TextView takeover = ui.pill(this,
                    "Take over Clone Space (one tap)", true);
            takeover.setOnClickListener(v ->
                    new AlertDialog.Builder(this)
                    .setTitle("Take over Clone Space?")
                    .setMessage("NovaClone will install "
                            + "NovaProfiles inside Clone Space and "
                            + "transfer profile ownership to it. "
                            + "Your clones, accounts and data stay "
                            + "exactly as they are — only the owner "
                            + "changes. Consent is asked inside "
                            + "Clone Space. Afterwards test one "
                            + "clone, then NovaClone can be "
                            + "uninstalled.")
                    .setPositiveButton("Take over", (d, w) -> {
                        String err = CloneApps.sendTakeover(this,
                                cloneLog);
                        Toast.makeText(this, err == null
                                ? "Approve the transfer inside "
                                        + "Clone Space"
                                : err, Toast.LENGTH_LONG).show();
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
            intro.addView(takeover, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
            TextView verify = ui.pill(this,
                    "Verify NovaProfiles owns Clone Space", false);
            verify.setOnClickListener(v -> {
                String err = CloneApps.pingOwner(this, cloneLog);
                if (err != null) {
                    Toast.makeText(this, err,
                            Toast.LENGTH_LONG).show();
                }
            });
            intro.addView(verify, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }
        if (owner == CloneApps.SpaceOwner.NOVAPROFILES
                && CloneApps.novaCloneVersion(this) >= 0) {
            intro.addView(ui.text(this,
                    "NovaClone is still installed but no longer "
                            + "needed for cloning — you can "
                            + "uninstall it after a successful "
                            + "Clone Space clone test.",
                    13, ui.muted, false), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }
        if (!space) {
            TextView setup = ui.pill(this,
                    "Set up Clone Space (NovaProfiles only)", true);
            setup.setOnClickListener(v -> {
                if (CloneApps.provisioningAllowed(this)) {
                    CloneApps.startProvisioning(this);
                } else {
                    Toast.makeText(this,
                            "Android says a managed profile can't be "
                                    + "added right now (one may already "
                                    + "exist).",
                            Toast.LENGTH_LONG).show();
                }
            });
            intro.addView(setup, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
        }
        java.util.List<SameProfileClone.CloneUpdate> updates =
                SameProfileClone.updatesAvailable(this);
        if (!updates.isEmpty()) {
            StringBuilder ub = new StringBuilder();
            ub.append("⬆ ").append(updates.size())
                    .append(" same-profile clone update")
                    .append(updates.size() == 1 ? "" : "s")
                    .append(" available (original updated):");
            for (SameProfileClone.CloneUpdate u : updates) {
                ub.append("\n• ").append(u.label);
            }
            ub.append("\nClone Space clones already updated "
                    + "automatically.");
            intro.addView(ui.text(this, ub.toString(), 13,
                    ui.amber, true), Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 12, this));
            TextView updAll = ui.pill(this,
                    "Update all clones (" + updates.size() + ")",
                    true);
            updAll.setOnClickListener(v -> updateAllClones(updates));
            intro.addView(updAll, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }
        if (cloneLog.length() > 0) {
            TextView copy = ui.pill(this, "Copy Clone log", false);
            copy.setOnClickListener(v -> copyText("Clone log",
                    cloneLog.toString(), "Clone log copied"));
            intro.addView(copy, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        }
        searchField(PAGE_CLONE, this::renderCloneList);
        ensurePicker(this::renderCloneList);
        if (clonedPkgs == null) {
            // LauncherApps, not shell: shell cannot access user 10.
            clonedPkgs = CloneApps.clonedPackages(this, -1);
            renderCloneList();
        }
    }

    private void renderCloneList() {
        if (page != PAGE_CLONE || listContainer == null) return;
        listContainer.removeAllViews();
        if (pickerApps == null) {
            LinearLayout card = ui.card(this);
            card.addView(ui.text(this, "Loading apps…", 14,
                    ui.muted, false));
            listContainer.addView(card, Ui.lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            return;
        }
        java.util.Set<String> demoClones = CloneApps.demoClones(this);
        for (Apps.Entry e : pickerApps) {
            if (!Apps.matches(e, pickerQuery)) continue;
            boolean cloned = clonedPkgs != null
                    && clonedPkgs.contains(e.pkg);
            boolean prot = AppGuard.isProtected(e.pkg);
            String demoBadge = null;
            for (String dc : demoClones) {
                if (dc.startsWith(e.pkg + "|")) {
                    demoBadge = "Cloned in profile user "
                            + dc.substring(e.pkg.length() + 1)
                            + " — switch there to open";
                }
            }
            LinearLayout card = appRow(e, null, false, () -> { });
            LinearLayout badges = Ui.row(this);
            badges.addView(ui.badge(this, cloned
                    ? "In Clone Space ✓"
                    : clonedPkgs == null
                            ? "Clone status loading"
                            : "Not cloned yet",
                    cloned ? ui.green : ui.muted,
                    cloned ? ui.greenSoft : ui.chip));
            java.util.List<String> sameClones =
                    SameProfileClone.installedClones(this, e.pkg);
            badges.addView(ui.badge(this, sameClones.isEmpty()
                    ? "No same-profile clone"
                    : "Same profile ✓ ×" + sameClones.size(),
                    sameClones.isEmpty() ? ui.muted : ui.green,
                    sameClones.isEmpty() ? ui.chip : ui.greenSoft));
            if (!sameClones.isEmpty()
                    && SameProfileClone.updateAvailableFor(this,
                            e.pkg)) {
                badges.addView(ui.badge(this, "⬆ Update available",
                        ui.amber, ui.amberSoft));
            }
            card.addView(badges, Ui.lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
            if (!prot) {
                LinearLayout modes = Ui.row(this);
                TextView spaceBtn = ui.pill(this, cloned
                        ? "Open Space clone" : "Clone Space", cloned);
                spaceBtn.setOnClickListener(v -> {
                    if (cloned) {
                        if (!CloneApps.openClone(this, e.pkg)) {
                            Toast.makeText(this,
                                    "Couldn't open the clone — is "
                                            + "Clone Space paused?",
                                    Toast.LENGTH_LONG).show();
                        }
                    } else {
                        cloneApp(e);
                    }
                });
                modes.addView(spaceBtn, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView sameBtn = ui.pill(this, sameClones.isEmpty()
                        ? "Same profile" : "Add another copy",
                        !sameClones.isEmpty());
                sameBtn.setOnClickListener(v -> sameProfileClone(e));
                LinearLayout.LayoutParams mlp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                mlp.leftMargin = Ui.dp(this, 10);
                modes.addView(sameBtn, mlp);
                card.addView(modes, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
                for (String cp : sameClones) {
                    LinearLayout srow = Ui.row(this);
                    TextView open = ui.pill(this,
                            "Open " + e.label + " 2", false);
                    open.setOnClickListener(v -> {
                        if (!SameProfileClone.openClone(this, cp)) {
                            Toast.makeText(this,
                                    "Couldn't open the same-profile "
                                            + "clone.",
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    srow.addView(open, new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView upd = ui.pill(this, "Update clone", false);
                    upd.setOnClickListener(v ->
                            sameProfileClone(e, cp));
                    LinearLayout.LayoutParams ulp =
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    1f);
                    ulp.leftMargin = Ui.dp(this, 10);
                    srow.addView(upd, ulp);
                    TextView rem = ui.pill(this, "Remove", false);
                    rem.setOnClickListener(v ->
                            new AlertDialog.Builder(this)
                            .setTitle("Remove " + e.label
                                    + " same-profile clone?")
                            .setMessage("The clone (" + cp + ") and "
                                    + "its data are deleted. Your "
                                    + "original " + e.label
                                    + " is not touched.")
                            .setPositiveButton("Remove", (d, w) ->
                                    SameProfileClone
                                            .uninstallClone(this, cp))
                            .setNegativeButton("Cancel", null)
                            .show());
                    LinearLayout.LayoutParams rlp =
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    1f);
                    rlp.leftMargin = Ui.dp(this, 10);
                    srow.addView(rem, rlp);
                    card.addView(srow, Ui.lp(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 8,
                            this));
                }
            }
            if (demoBadge != null) {
                card.addView(ui.text(this, demoBadge, 12, ui.muted,
                        false), Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
            }
            String result = cloneResults.get(e.pkg);
            if (result != null) {
                card.addView(ui.text(this, result, 12, ui.muted, false),
                        Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 6,
                                this));
            }
            card.addView(ui.text(this,
                    CloneApps.badge(this, e.pkg, e.label),
                    12, ui.muted, false),
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 6, this));
            if (cloned && !prot) {
                LinearLayout row = Ui.row(this);
                TextView pin = ui.pill(this, "Pin to home screen",
                        false);
                pin.setOnClickListener(v -> {
                    String err = CloneApps.pinShortcut(this, e.pkg,
                            e.label);
                    Toast.makeText(this, err == null
                            ? "Shortcut pinned — look for “"
                                    + e.label + " · Clone”"
                            : err, Toast.LENGTH_LONG).show();
                });
                row.addView(pin, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView remove = ui.pill(this, "Remove clone", false);
                remove.setOnClickListener(v ->
                        new AlertDialog.Builder(this)
                        .setTitle("Remove " + e.label + " clone?")
                        .setMessage("The clone and its data inside "
                                + "Clone Space are deleted. Your "
                                + "original " + e.label + " and its "
                                + "data are not touched.")
                        .setPositiveButton("Remove clone", (d, w) -> {
                            String err = CloneApps.spaceOwner(this)
                                    == CloneApps.SpaceOwner
                                            .NOVAPROFILES
                                    ? CloneApps.sendRemoveToSelfAgent(
                                            this, e.pkg, e.label,
                                            cloneLog)
                                    : CloneApps.sendRemoveToAgent(
                                            this, e.pkg, e.label,
                                            cloneLog);
                            clonedPkgs = null;
                            Toast.makeText(this, err == null
                                    ? "Confirm removal inside Clone "
                                            + "Space"
                                    : err, Toast.LENGTH_LONG).show();
                            showPage(PAGE_CLONE);
                        })
                        .setNegativeButton("Cancel", null)
                        .show());
                LinearLayout.LayoutParams lp2 =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp2.leftMargin = Ui.dp(this, 10);
                row.addView(remove, lp2);
                card.addView(row, Ui.lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
            }
        }
    }


    /** One-tap sequential update of every outdated same-profile
     *  clone. Each install shows Android's Allow prompt; data and
     *  account of each clone are preserved (same clone key). */
    private void updateAllClones(
            java.util.List<SameProfileClone.CloneUpdate> updates) {
        if (!SameProfileClone.canInstall(this)) {
            Toast.makeText(this,
                    "Allow NovaProfiles to install apps, then tap "
                            + "Update all clones again.",
                    Toast.LENGTH_LONG).show();
            SameProfileClone.openInstallSettings(this);
            return;
        }
        setBusy("Updating clones…");
        new Thread(() -> {
            StringBuilder summary = new StringBuilder();
            int done = 0;
            for (SameProfileClone.CloneUpdate u : updates) {
                final String label = u.label;
                runOnUiThread(() -> {
                    busyText = "Updating " + label + " clone… "
                            + "approve Install when asked";
                    if (page == PAGE_CLONE) showPage(PAGE_CLONE);
                });
                cloneLog.append("== Update clone ").append(u.clonePkg)
                        .append(" (original v")
                        .append(u.originalVersion)
                        .append(" > clone v")
                        .append(u.cloneVersion).append(") ==\n");
                String err = null;
                int status = -1;
                try {
                    java.util.List<java.io.File> apks =
                            SameProfileClone.repackage(this,
                                    u.originalPkg, u.label,
                                    u.clonePkg, u.label + " 2",
                                    cloneLog);
                    SameProfileClone.armInstallLatch();
                    err = SameProfileClone.install(this, apks,
                            u.originalPkg, u.clonePkg, u.label,
                            cloneLog);
                    if (err == null) {
                        status = SameProfileClone.awaitInstall(
                                300_000);
                    }
                } catch (Exception ex) {
                    cloneLog.append("Update failed: ").append(ex)
                            .append("\n");
                    err = ex.getMessage();
                }
                boolean ok = err == null && status
                        == android.content.pm.PackageInstaller
                                .STATUS_SUCCESS;
                if (ok) done++;
                String line = (ok ? "✓ " : "✗ ") + u.label
                        + (ok ? " clone updated"
                                : " clone update "
                                        + (err != null ? err
                                                : "status " + status));
                summary.append(line).append("\n");
                cloneLog.append(line).append("\n");
                cloneResults.put(u.originalPkg, line);
            }
            final int fdone = done;
            final String fsummary = summary.toString();
            runOnUiThread(() -> {
                busy = false;
                clonedPkgs = null;
                showPage(PAGE_CLONE);
                new AlertDialog.Builder(this)
                        .setTitle("Clone updates: " + fdone + "/"
                                + updates.size() + " done")
                        .setMessage(fsummary
                                + "\nClone data and accounts were "
                                + "kept. Exact stages are in the "
                                + "Clone log.")
                        .setPositiveButton("Copy Clone log",
                                (d, w) -> copyText("Clone log",
                                        cloneLog.toString(),
                                        "Clone log copied"))
                        .setNegativeButton("Close", null)
                        .show();
            });
        }).start();
    }

    private void sameProfileClone(Apps.Entry e) {
        int slot = SameProfileClone.nextSlot(this, e.pkg);
        sameProfileClone(e, SameProfileClone.clonePkg(e.pkg, slot));
    }

    private void sameProfileClone(Apps.Entry e, String clonePkg) {
        SameProfileClone.Scan scan =
                SameProfileClone.scan(this, e.pkg, e.label);
        StringBuilder msg = new StringBuilder();
        msg.append("Verdict: ").append(scan.verdict).append("\n\n");
        for (String n : scan.notes) msg.append("• ").append(n)
                .append("\n");
        msg.append("\nThe clone is repackaged on this phone as ")
                .append(clonePkg)
                .append(", signed by NovaProfiles — its signature "
                        + "differs from the original, so accounts "
                        + "start fresh and some apps refuse. "
                        + "Android asks one Install Allow tap.");
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Same-profile clone: " + e.label)
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null);
        if (!scan.hardBlock) {
            b.setPositiveButton("Clone here", (d, w) -> {
                if (!SameProfileClone.canInstall(this)) {
                    Toast.makeText(this,
                            "Allow NovaProfiles to install apps, "
                                    + "then tap Same profile again.",
                            Toast.LENGTH_LONG).show();
                    SameProfileClone.openInstallSettings(this);
                    return;
                }
                setBusy("Repackaging " + e.label
                        + " clone on-device…");
                new Thread(() -> {
                    String err = null;
                    try {
                        java.util.List<java.io.File> apks =
                                SameProfileClone.repackage(this,
                                        e.pkg, e.label, clonePkg,
                                        e.label + " 2", cloneLog);
                        err = SameProfileClone.install(this, apks,
                                e.pkg, clonePkg, e.label, cloneLog);
                    } catch (Exception ex) {
                        cloneLog.append("Same-profile clone failed: ")
                                .append(ex).append("\n");
                        err = "Repackaging failed: " + ex.getMessage();
                    }
                    final String ferr = err;
                    runOnUiThread(() -> {
                        busy = false;
                        cloneResults.put(e.pkg, ferr == null
                                ? "⏳ Same-profile clone installing — "
                                        + "approve Install, then Open "
                                        + e.label + " 2."
                                : "✗ " + ferr);
                        showPage(PAGE_CLONE);
                        new AlertDialog.Builder(this)
                                .setTitle(ferr == null
                                        ? "Installing " + e.label
                                                + " 2…"
                                        : "Couldn't clone " + e.label)
                                .setMessage(ferr == null
                                        ? "Approve the Android Install "
                                                + "prompt. The clone "
                                                + "appears beside the "
                                                + "original as “"
                                                + e.label + " 2”."
                                        : ferr + "\nExact failure "
                                                + "stage is in the "
                                                + "Clone log.")
                                .setPositiveButton("Copy Clone log",
                                        (d2, w2) -> copyText(
                                                "Clone log",
                                                cloneLog.toString(),
                                                "Clone log copied"))
                                .setNegativeButton("Close", null)
                                .show();
                    });
                }).start();
            });
        }
        b.show();
    }

    private void cloneApp(Apps.Entry e) {
        CloneApps.SpaceOwner owner = CloneApps.spaceOwner(this);
        if (owner == CloneApps.SpaceOwner.NONE
                || owner == CloneApps.SpaceOwner.UNKNOWN) {
            CloneApps.CloneResult res = new CloneApps.CloneResult();
            res.ok = false;
            res.canTryDemo = true;
            res.message = owner == CloneApps.SpaceOwner.NONE
                    ? "Clone Space isn't set up yet. Tap Set up "
                            + "Clone Space above — NovaProfiles "
                            + "creates and owns it alone, no "
                            + "NovaClone needed."
                    : "The existing work profile isn't owned by "
                            + "NovaProfiles, so Clone Space cloning "
                            + "is unavailable. Same profile cloning "
                            + "still works.";
            cloneResults.put(e.pkg, "✗ " + res.message);
            cloneResultDialog(e, res);
            return;
        }
        if (owner == CloneApps.SpaceOwner.NOVACLONE
                && !CloneApps.agentReady(this)) {
            int nv = CloneApps.novaCloneVersion(this);
            CloneApps.CloneResult res = new CloneApps.CloneResult();
            res.ok = false;
            res.canTryDemo = true;
            res.message = nv < 0
                    ? "Clone Space is owned by NovaClone, which "
                            + "isn't installed in Owner. Install "
                            + "NovaClone v0.2.1 once, tap Take over "
                            + "Clone Space, and NovaProfiles will "
                            + "own it from then on."
                    : "Update NovaClone to v0.2.1, then tap Take "
                            + "over Clone Space so NovaProfiles "
                            + "owns it alone.";
            cloneResults.put(e.pkg, "✗ " + res.message);
            cloneResultDialog(e, res);
            return;
        }
        boolean selfOwned = owner
                == CloneApps.SpaceOwner.NOVAPROFILES;
        String err = selfOwned
                ? CloneApps.sendCloneToSelfAgent(this, e.pkg,
                        e.label, cloneLog)
                : CloneApps.sendCloneToAgent(this, e.pkg, e.label,
                        cloneLog);
        clonedPkgs = null;
        if (err == null) {
            cloneResults.put(e.pkg,
                    "⏳ Sent to Clone Space agent — approve Allow "
                            + "there if asked, then Open clone.");
            new AlertDialog.Builder(this)
                    .setTitle("Cloning " + e.label + "…")
                    .setMessage(selfOwned
                            ? "NovaProfiles inside Clone Space is "
                                    + "installing the clone as "
                                    + "profile owner. If Android "
                                    + "asks Allow, tap it (one tap "
                                    + "inside Clone Space). Then "
                                    + "come back and tap Open clone."
                            : "The NovaClone agent inside Clone "
                                    + "Space is installing the clone "
                                    + "as profile owner. First time "
                                    + "it asks consent — tap Always "
                                    + "allow NovaProfiles. If Android "
                                    + "asks Allow, tap it. Tip: Take "
                                    + "over Clone Space above and "
                                    + "NovaClone won't be needed "
                                    + "again.")
                    .setPositiveButton("Done", (d, w) ->
                            showPage(PAGE_CLONE))
                    .setNeutralButton("Copy Clone log", (d, w) ->
                            copyText("Clone log", cloneLog.toString(),
                                    "Clone log copied"))
                    .show();
        } else {
            CloneApps.CloneResult res = new CloneApps.CloneResult();
            res.ok = false;
            res.canTryDemo = true;
            res.message = err;
            cloneResults.put(e.pkg, "✗ " + err);
            cloneResultDialog(e, res);
        }
    }

    private void cloneResultDialog(Apps.Entry e,
                                   CloneApps.CloneResult res) {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(res.ok ? e.label + " cloned 🎉"
                        : "Couldn't clone " + e.label)
                .setMessage(res.message + (res.ok
                        ? "\nRoute: " + res.route
                                + ". Tap Open clone, or Pin it to "
                                + "your home screen."
                        : "\nEvery route Android refused is in the "
                                + "Clone log with its exact error — "
                                + "copy it and send it to diagnose "
                                + "this exact app."));
        if (res.ok && res.userId == cloneSpaceId) {
            b.setPositiveButton("Open clone", (d, w) -> {
                if (!CloneApps.openClone(this, e.pkg)) {
                    Toast.makeText(this,
                            "Couldn't open the clone — is Clone "
                                    + "Space paused?",
                            Toast.LENGTH_LONG).show();
                }
            });
        } else {
            b.setPositiveButton("Copy Clone log", (d, w) ->
                    copyText("Clone log", cloneLog.toString(),
                            "Clone log copied"));
        }
        // Alternate space: a demo profile, clearly labelled.
        ProfileSwitcher.Profile demo = null;
        for (ProfileSwitcher.Profile p : profiles) {
            if (p.isDemo()) { demo = p; break; }
        }
        if (!res.ok && res.canTryDemo && demo != null) {
            final ProfileSwitcher.Profile target = demo;
            String name = ProfileSwitcher.displayName(this, target);
            b.setNeutralButton("Clone into " + name + " instead",
                    (d, w) -> cloneIntoDemo(e, target));
        }
        b.setNegativeButton("Close", null);
        b.show();
    }

    private void cloneIntoDemo(Apps.Entry e,
                               ProfileSwitcher.Profile demo) {
        String name = ProfileSwitcher.displayName(this, demo);
        ensureShizuku(() -> {
            setBusy("Cloning " + e.label + " into " + name + "…");
            new Thread(() -> {
                CloneApps.CloneResult res = CloneApps.cloneIntoDemo(
                        this, demo.id, name, e.pkg, cloneLog);
                runOnUiThread(() -> {
                    busy = false;
                    cloneResults.put(e.pkg, res.ok
                            ? "✓ " + res.message
                            : "✗ " + res.message);
                    showPage(PAGE_CLONE);
                    new AlertDialog.Builder(this)
                            .setTitle(res.ok
                                    ? e.label + " cloned into " + name
                                    : "Couldn't clone " + e.label)
                            .setMessage(res.message)
                            .setPositiveButton(res.ok
                                            ? "Switch to " + name
                                            : "Copy Clone log",
                                    (d, w) -> {
                                        if (res.ok) switchTo(demo);
                                        else copyText("Clone log",
                                                cloneLog.toString(),
                                                "Clone log copied");
                                    })
                            .setNegativeButton("Close", null)
                            .show();
                });
            }).start();
        });
    }

    // ---------- GUIDE / ABOUT (under More) ----------

    private void pageGuide() {
        header("Guide", "One tap switching, in plain words.", false);
        guideCard("Finding everything",
                "Use the bottom tabs: Profiles, Clone, Lock, Hide, "
                        + "Guard and More. Nothing hides behind a "
                        + "three-dot menu any more.");
        guideCard("Switch profiles",
                "Open NovaProfiles and tap the other profile's card. "
                        + "That's it — the phone switches automatically. "
                        + "Inside the other profile, tap Owner to come back.");
        guideCard("Even faster",
                "Quick Settings tile: swipe down twice, tap the pencil/"
                        + "edit icon, drag “Switch profile” into your "
                        + "tiles. Tapping it switches directly — its label "
                        + "shows where you'll go.\n\n"
                        + "Home-screen shortcut: More → Pin “Switch "
                        + "profile” shortcut. One icon, tap to toggle.");
        guideCard("First time in a profile",
                "A new profile may show a setup screen the first time. "
                        + "Skip account sign-in until you've checked it "
                        + "feels right. NovaProfiles is installed inside "
                        + "automatically, so switching back always works "
                        + "from the Owner card, the tile or the shortcut.");
        guideCard("Built-in engine",
                "NovaProfiles carries its own engine — no separate "
                        + "Shizuku app to install. The one permission "
                        + "Android requires is pairing with Wireless "
                        + "debugging once (Developer options on, code "
                        + "typed only on this phone). Pairing is "
                        + "remembered; after a phone restart, tap Start "
                        + "engine once and switching is back.\n\n"
                        + "If you're ever stuck in a profile, restart the "
                        + "phone: it always comes back to Owner.");
        guideCard("Honest limits",
                "Samsung hides real user profiles on Galaxy phones, so "
                        + "these profiles use the one user type Samsung "
                        + "left open (demo type, up to 3). They are whole "
                        + "separate users and switching is proven on this "
                        + "phone, but the system could remove a demo "
                        + "profile — keep anything precious also on Owner "
                        + "until yours has survived a few weeks.");
    }

    private void guideCard(String title, String body) {
        LinearLayout card = addCard(14);
        card.addView(ui.text(this, title, 17, ui.ink, true));
        card.addView(ui.text(this, body, 14, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
    }

    private void pageAbout() {
        header("About", "NovaProfiles v0.9.0 — profiles, clone, lock, hide, guard.", false);
        LinearLayout card = addCard(20);
        card.addView(ui.text(this,
                "Real phone profiles for Galaxy phones: tap a card, the "
                        + "whole phone switches — own home screen, apps, "
                        + "accounts, files and desktop.",
                15, ui.ink, false));
        card.addView(ui.text(this,
                "Everything is built in: the engine that switches "
                        + "profiles lives inside NovaProfiles — no "
                        + "separate Shizuku app. Android's one required "
                        + "permission is the Wireless-debugging pairing "
                        + "you allow once. Network permissions exist only "
                        + "for that local pairing (finding this phone's "
                        + "own debugging service); nothing leaves the "
                        + "phone. It only ever switches between Owner and "
                        + "profiles it created.",
                14, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));
        card.addView(ui.text(this,
                "Engine: Shizuku by RikkaApps, thedjchi fork 13.7.0 "
                        + "(manager Apache License 2.0; Shizuku-API MIT "
                        + "License), embedded and rebranded so NovaProfiles "
                        + "is its manager. Full licences in the project "
                        + "README. Same-profile clone signing uses "
                        + "apksig (Apache License 2.0, Android Open "
                        + "Source Project).",
                13, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 10, this));

        LinearLayout limits = addCard(14);
        limits.addView(ui.text(this, "Honest limits", 16, ui.ink, true));
        limits.addView(ui.text(this,
                "App Lock: force-stopping or uninstalling NovaProfiles "
                        + "defeats it unless anti-uninstall is on. "
                        + "\nClone: some finance/device-admin apps "
                        + "refuse to run in a second space — NovaProfiles "
                        + "force-installs where Android allows and "
                        + "labels refusals with the exact error; it "
                        + "never bypasses Play Integrity, root "
                        + "detection or banking policy.",
                13, ui.muted, false), Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
        coffeeCard(false);
        LinearLayout credits = addCard(14);
        credits.addView(ui.text(this,
                "Built by Omotoso Omotayo Olawande — github.com/ola1de",
                15, ui.ink, true));
        credits.addView(ui.text(this,
                "For Coffee (BTC): " + BTC
                        + "\nETH/BNB: " + ETH_BNB,
                12, ui.muted, false),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 8, this));
    }
}
