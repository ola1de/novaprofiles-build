package com.ola1de.novaprofiles;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Installment Lock Doctor (v0.9, Guard tab) — ANY brand/model.
 *
 * Diagnoses financing/installment locks: Samsung Knox Guard
 * (com.samsung.android.kgclient "Device Services"), Google Device
 * Lock Controller, Transsion (Tecno/Infinix/itel) financing,
 * Xiaomi/Oppo/Vivo/Pixel/Nokia device-owner locks, and providers
 * common in Nigeria/Africa (PayJoy, M-KOPA, Watu, EasyBuy, CDcare,
 * CredPal, ...). Unknown locks are still identified generically:
 * device/profile owner + active admins + user restrictions
 * (calls/SMS/install/factory-reset blocked) + hidden system apps.
 *
 * LEGITIMATE routes only: deactivate a plain device admin in
 * Settings, uninstall/disable via the engine where Android
 * permits, open the provider app, and a copyable report for the
 * Samsung service centre / finance provider unenrollment with
 * proof of full payment. NO Knox Guard bypass, NO FRP bypass, no
 * exploits. When a device is device-owner/Knox Guard enrolled,
 * only Samsung/the provider can release it — said plainly.
 * Disabling kgclient itself can TRIGGER a Knox Guard lock, so it
 * is never offered for removal.
 */
final class LockDoctor {

    private LockDoctor() {
    }

    static final class Finding {
        String pkg;
        String label;
        String provider;      // recognised provider or null
        boolean deviceOwner;
        boolean profileOwner;
        boolean deviceAdmin;
        boolean system;
        boolean hidden;
        boolean disabled;
        boolean removable;    // legitimate removal may be tried
        String note = "";
    }

    static final class Report {
        String verdict = "";
        String guidance = "";
        String text = "";
        List<Finding> findings = new ArrayList<>();
        List<String> restrictions = new ArrayList<>();
    }

    /** Known lock packages / signatures: pkg-substring -> provider. */
    private static final String[][] SIGNATURES = {
        {"com.samsung.android.kgclient",
                "Samsung Knox Guard (Device Services)"},
        {"kgclient", "Samsung Knox Guard"},
        {"knoxguard", "Samsung Knox Guard"},
        {"com.android.devicelockcontroller",
                "Google Device Lock Controller"},
        {"devicelock", "Device Lock (financing)"},
        {"payjoy", "PayJoy"},
        {"mkopa", "M-KOPA"},
        {"m-kopa", "M-KOPA"},
        {"watu", "Watu"},
        {"easybuy", "EasyBuy"},
        {"cdcare", "CDcare"},
        {"credpal", "CredPal"},
        {"samsungfinance", "Samsung Finance+"},
        {"financeplus", "Samsung Finance+"},
        {"transsion", "Transsion (Tecno/Infinix/itel) financing"},
        {"lipa", "Lipa Mdogo Mdogo / carrier financing"},
        {"dlight", "d.light financing"},
        {"angaza", "Angaza financing"},
        {"solar", "Solar/installment financing"},
        {"kreditech", "Kreditech financing"},
        {"branch", "Branch financing"},
        {"fairmoney", "FairMoney"},
        {"carbon", "Carbon financing"},
        {"aella", "Aella financing"},
        {"renmoney", "Renmoney financing"},
        {"palmpay", "PalmPay financing"},
        {"opay", "OPay financing"},
    };

    private static String providerOf(String pkg, String label) {
        String hay = (pkg + " " + label).toLowerCase(Locale.US);
        for (String[] s : SIGNATURES) {
            if (hay.contains(s[0])) return s[1];
        }
        return null;
    }

    private static final String[] RESTRICTION_KEYS = {
        UserManager.DISALLOW_OUTGOING_CALLS,
        UserManager.DISALLOW_SMS,
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_CONFIG_WIFI,
        UserManager.DISALLOW_DEBUGGING_FEATURES,
        UserManager.DISALLOW_MODIFY_ACCOUNTS,
        UserManager.DISALLOW_APPS_CONTROL,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
    };

    /**
     * Full diagnosis. Background thread; engine running gives the
     * complete picture, without it the report says what could not
     * be checked. IMEI/serial are never read or included.
     */
    static Report diagnose(Context ctx, StringBuilder log) {
        Report r = new Report();
        String brand = Build.MANUFACTURER + " " + Build.MODEL;
        List<AppGuard.GuardApp> guard = AppGuard.scan(ctx, log);
        boolean engineOk = guard != null;
        if (guard == null) guard = new ArrayList<>();

        // Restrictions on this user (no engine needed).
        try {
            UserManager um = (UserManager)
                    ctx.getSystemService(Context.USER_SERVICE);
            Bundle b = um != null ? um.getUserRestrictions() : null;
            if (b != null) {
                for (String key : RESTRICTION_KEYS) {
                    if (b.getBoolean(key, false)) {
                        r.restrictions.add(key);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // Shell dumpsys may reveal restrictions set on other users /
        // by device owner that the bundle hides.
        if (engineOk) {
            ShellProbe.Result dp = ShellProbe.runCommand(
                    "dumpsys device_policy restrictions", 30_000,
                    "dumpsys", "device_policy");
            if (dp.ok()) {
                String low = dp.stdout.toLowerCase(Locale.US);
                for (String key : RESTRICTION_KEYS) {
                    String shortKey = key.replace("no_", "")
                            .replace("_", " ");
                    if (low.contains(key) || low.contains(shortKey)) {
                        if (!r.restrictions.contains(key)) {
                            r.restrictions.add(key
                                    + " (device policy)");
                        }
                    }
                }
            }
        }

        boolean knoxGuard = false;
        boolean deviceOwnerLock = false;
        boolean plainAdmin = false;
        for (AppGuard.GuardApp g : guard) {
            if (g.pkg.equals(ctx.getPackageName())
                    || g.pkg.equals("com.ola1de.novaclone")) {
                continue;
            }
            String provider = providerOf(g.pkg, g.label);
            boolean interesting = provider != null || g.deviceOwner
                    || g.profileOwner || g.deviceAdmin;
            if (!interesting) continue;
            Finding f = new Finding();
            f.pkg = g.pkg;
            f.label = g.label;
            f.provider = provider;
            f.deviceOwner = g.deviceOwner;
            f.profileOwner = g.profileOwner;
            f.deviceAdmin = g.deviceAdmin;
            f.system = g.system;
            f.hidden = g.hidden && g.hiddenKnown;
            f.disabled = g.disabled;
            if (g.pkg.equals("com.samsung.android.kgclient")) {
                knoxGuard = true;
                f.note = "Knox Guard client. NEVER disable/remove "
                        + "it — that can trigger a full Knox Guard "
                        + "lock. Release is server-side by Samsung/"
                        + "the finance provider.";
                f.removable = false;
            } else if (g.deviceOwner) {
                deviceOwnerLock = true;
                f.note = "Device owner — highest Android control. "
                        + "Only this app/provider can release the "
                        + "phone; Settings cannot deactivate it.";
                f.removable = false;
            } else if (g.profileOwner) {
                f.note = "Profile owner (work/Clone Space).";
                f.removable = false;
            } else if (g.deviceAdmin) {
                plainAdmin = true;
                f.note = "Plain device admin — can usually be "
                        + "deactivated in Settings → Device admin "
                        + "apps, then uninstalled.";
                f.removable = !g.protectedCore;
            }
            r.findings.add(f);
        }
        // kgclient present even if not admin/flagged?
        if (!knoxGuard && packagePresent(ctx,
                "com.samsung.android.kgclient")) {
            knoxGuard = true;
            Finding f = new Finding();
            f.pkg = "com.samsung.android.kgclient";
            f.label = "Device Services";
            f.provider = "Samsung Knox Guard (Device Services)";
            f.system = true;
            f.note = "Knox Guard client present. Presence alone "
                    + "does not prove enrollment — check Settings "
                    + "→ About phone → Status information → Device "
                    + "Services. Never disable it.";
            r.findings.add(f);
        }

        if (knoxGuard && (deviceOwnerLock
                || !r.restrictions.isEmpty())) {
            r.verdict = "🔒 Knox Guard / device-owner lock detected";
            r.guidance = "Only Samsung or the finance provider can "
                    + "release this phone (server-side "
                    + "unenrollment). No app can legitimately "
                    + "remove it, and disabling Device Services "
                    + "can lock the phone harder. Take proof of "
                    + "full payment + this report to a Samsung "
                    + "service centre or the finance provider and "
                    + "ask for Knox Guard unenrollment. If the "
                    + "seller shut down, Samsung service centre is "
                    + "the route — bring receipt/payment proof and "
                    + "ID.";
        } else if (deviceOwnerLock) {
            r.verdict = "🔒 Device-owner financing lock detected";
            r.guidance = "A device-owner app controls this phone. "
                    + "Only the provider named above can release "
                    + "it. Contact the provider (or the brand's "
                    + "service centre: " + brandGuidance()
                    + ") with proof of full payment and this "
                    + "report, and ask for unenrollment/release. "
                    + "Factory reset will not remove a device "
                    + "owner.";
        } else if (knoxGuard) {
            r.verdict = "⚠ Knox Guard client present — enrollment "
                    + "not proven";
            r.guidance = "Check Settings → About phone → Status "
                    + "information → Device Services. If it shows "
                    + "enrolled/locked, only Samsung/the provider "
                    + "can unenroll it (proof of full payment + "
                    + "this report at a Samsung service centre). "
                    + "Never disable Device Services.";
        } else if (plainAdmin) {
            r.verdict = "⚠ Device-admin lock app found (removable "
                    + "route exists)";
            r.guidance = "This is a plain device admin, not a "
                    + "device owner. Legitimate removal: Settings "
                    + "→ Device admin apps → deactivate it, then "
                    + "uninstall/disable it in App Guard above. "
                    + "If it reappears after connecting to the "
                    + "internet, it is server-enrolled — provider "
                    + "release is then the only route.";
        } else {
            r.verdict = "✓ No installment lock found";
            r.guidance = "No device owner, financing admin or "
                    + "call/SMS restrictions detected"
                    + (engineOk ? "." : " (engine was off, so "
                            + "hidden system apps could not be "
                            + "fully checked — run again with the "
                            + "engine on).");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Installment Lock Doctor report\n");
        sb.append("Phone: ").append(brand)
                .append(" (").append(Build.DEVICE).append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT)
                .append(")\n");
        sb.append("Verdict: ").append(r.verdict).append("\n");
        sb.append("Restrictions: ")
                .append(r.restrictions.isEmpty() ? "none detected"
                        : String.join(", ", r.restrictions))
                .append("\n");
        sb.append("Lock-related apps:\n");
        if (r.findings.isEmpty()) sb.append("  none\n");
        for (Finding f : r.findings) {
            sb.append("  • ").append(f.label)
                    .append(" (").append(f.pkg).append(")");
            if (f.provider != null) {
                sb.append(" — ").append(f.provider);
            }
            sb.append("\n    owner=").append(f.deviceOwner
                            ? "DEVICE OWNER" : f.profileOwner
                                    ? "profile owner" : "no")
                    .append(", admin=").append(f.deviceAdmin)
                    .append(", system=").append(f.system)
                    .append(", hidden=").append(f.hidden)
                    .append(", disabled=").append(f.disabled)
                    .append("\n");
            if (!f.note.isEmpty()) {
                sb.append("    ").append(f.note).append("\n");
            }
        }
        sb.append("Next steps: ").append(r.guidance).append("\n");
        sb.append("(IMEI/serial intentionally excluded. Diagnosis "
                + "only — no bypass attempted.)\n");
        r.text = sb.toString();
        log.append(r.text);
        return r;
    }

    private static boolean packagePresent(Context ctx, String pkg) {
        try {
            ApplicationInfo ai = ctx.getPackageManager()
                    .getApplicationInfo(pkg,
                            PackageManager.MATCH_SYSTEM_ONLY);
            return ai != null;
        } catch (Exception e) {
            try {
                ctx.getPackageManager().getApplicationInfo(pkg, 0);
                return true;
            } catch (Exception e2) {
                return false;
            }
        }
    }

    /** Brand service-centre guidance for the detected phone. */
    static String brandGuidance() {
        String m = Build.MANUFACTURER.toLowerCase(Locale.US);
        if (m.contains("samsung")) {
            return "Samsung service centre (Knox Guard "
                    + "unenrollment)";
        }
        if (m.contains("tecno") || m.contains("infinix")
                || m.contains("itel") || m.contains("transsion")) {
            return "Carlcare service centre (Transsion) + the "
                    + "finance provider";
        }
        if (m.contains("xiaomi") || m.contains("redmi")
                || m.contains("poco")) {
            return "Xiaomi service centre + the finance provider";
        }
        if (m.contains("oppo") || m.contains("realme")
                || m.contains("oneplus")) {
            return "OPPO/realme service centre + the finance "
                    + "provider";
        }
        if (m.contains("vivo")) {
            return "vivo service centre + the finance provider";
        }
        if (m.contains("google")) {
            return "Google support + the finance provider";
        }
        if (m.contains("nokia") || m.contains("hmd")) {
            return "Nokia/HMD service centre + the finance "
                    + "provider";
        }
        return "the brand's service centre + the finance provider";
    }

    /** Active admins without engine (partial check). */
    static List<ComponentName> activeAdmins(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager)
                    ctx.getSystemService(
                            Context.DEVICE_POLICY_SERVICE);
            List<ComponentName> list = dpm != null
                    ? dpm.getActiveAdmins() : null;
            return list != null ? list : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
