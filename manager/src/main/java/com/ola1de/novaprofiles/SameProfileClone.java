package com.ola1de.novaprofiles;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import com.android.apksig.ApkSigner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.security.auth.x500.X500Principal;

/**
 * Same-profile clones (v0.8): a second copy installed in Owner
 * beside the original. Android forbids one package twice in a user,
 * so the APK is repackaged on-device with a new package name
 * (<pkg>.nova.clone, then .nova2…), renamed provider authorities
 * and defined permissions, label suffix, and re-signed with
 * NovaProfiles' clone key (Android KeyStore, same key for updates).
 * Base + splits are repackaged consistently and installed as one
 * PackageInstaller session (one user Allow tap).
 *
 * Honest ceiling: the clone's signature differs from the original,
 * so Play Integrity / signature checks, Google/Firebase services
 * tied to package+cert, and banking apps may refuse to run. The
 * compatibility scan says so before any attempt. No integrity or
 * root-detection bypass, no signature spoofing — ever.
 *
 * Signing uses apksig (Apache License 2.0, Android Open Source
 * Project), credited in About/README.
 */
final class SameProfileClone {

    private SameProfileClone() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("sameprofile",
                Context.MODE_PRIVATE);
    }

    /** Clone package for the n-th same-profile copy (1-based). */
    static String clonePkg(String pkg, int n) {
        return n <= 1 ? pkg + ".nova.clone" : pkg + ".nova" + n;
    }

    /** Installed same-profile clones of pkg (clone package names). */
    static List<String> installedClones(Context c, String pkg) {
        List<String> out = new ArrayList<>();
        for (int n = 1; n <= 4; n++) {
            String cp = clonePkg(pkg, n);
            if (isInstalled(c, cp)) out.add(cp);
        }
        return out;
    }

    static boolean isInstalled(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String originalOf(Context c, String clonePkg) {
        return prefs(c).getString("orig:" + clonePkg, null);
    }

    static long clonedVersion(Context c, String clonePkg) {
        return prefs(c).getLong("ver:" + clonePkg, -1);
    }

    // ---- v0.9 clone update detection ----

    static final class CloneUpdate {
        String originalPkg;
        String clonePkg;
        String label;
        long originalVersion;
        long cloneVersion;
    }

    static long versionOf(Context c, String pkg) {
        try {
            return c.getPackageManager().getPackageInfo(pkg, 0)
                    .getLongVersionCode();
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * Same-profile clones whose original has updated past them.
     * Clone Space clones share the original package and update
     * automatically — only repackaged clones can fall behind.
     */
    static List<CloneUpdate> updatesAvailable(Context c) {
        List<CloneUpdate> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith("orig:")) continue;
            String clonePkg = key.substring(5);
            String orig = prefs(c).getString(key, null);
            if (orig == null || !seen.add(clonePkg)) continue;
            if (!isInstalled(c, clonePkg)
                    || !isInstalled(c, orig)) continue;
            long ov = versionOf(c, orig);
            long cv = versionOf(c, clonePkg);
            if (cv < 0) cv = clonedVersion(c, clonePkg);
            if (ov > cv && cv >= 0) {
                CloneUpdate u = new CloneUpdate();
                u.originalPkg = orig;
                u.clonePkg = clonePkg;
                u.originalVersion = ov;
                u.cloneVersion = cv;
                try {
                    u.label = c.getPackageManager()
                            .getApplicationLabel(c.getPackageManager()
                                    .getApplicationInfo(orig, 0))
                            .toString();
                } catch (Exception e) {
                    u.label = orig;
                }
                out.add(u);
            }
        }
        return out;
    }

    static boolean updateAvailableFor(Context c, String origPkg) {
        for (CloneUpdate u : updatesAvailable(c)) {
            if (u.originalPkg.equals(origPkg)) return true;
        }
        return false;
    }

    // Install-result latch so Update-all runs one clone at a time
    // (each install shows Android's Allow prompt).
    private static java.util.concurrent.CountDownLatch installLatch;
    private static volatile int lastInstallStatus = -1;

    static void armInstallLatch() {
        installLatch = new java.util.concurrent.CountDownLatch(1);
        lastInstallStatus = -1;
    }

    static void onInstallResult(int status) {
        lastInstallStatus = status;
        java.util.concurrent.CountDownLatch l = installLatch;
        if (l != null) l.countDown();
    }

    /** Background thread. Returns final PackageInstaller status. */
    static int awaitInstall(long timeoutMs) {
        java.util.concurrent.CountDownLatch l = installLatch;
        if (l == null) return -1;
        try {
            l.await(timeoutMs,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
        return lastInstallStatus;
    }

    // ---------- compatibility scan ----------

    static final class Scan {
        String verdict; // Likely works / May break / Won't work
        List<String> notes = new ArrayList<>();
        boolean hardBlock;
    }

    static Scan scan(Context c, String pkg, String label) {
        Scan s = new Scan();
        PackageManager pm = c.getPackageManager();
        int score = 0; // 0 likely, 1 may break, 2 won't work
        try {
            PackageInfo pi = pm.getPackageInfo(pkg,
                    PackageManager.GET_PROVIDERS
                            | PackageManager.GET_PERMISSIONS
                            | PackageManager.GET_SERVICES
                            | PackageManager.GET_RECEIVERS
                            | PackageManager.GET_META_DATA);
            ApplicationInfo ai = pi.applicationInfo;
            if (ai.splitSourceDirs != null
                    && ai.splitSourceDirs.length > 0) {
                s.notes.add("Split APKs (" + (ai.splitSourceDirs.length
                        + 1) + " files) — all repackaged together.");
            }
            if (ai.nativeLibraryDir != null
                    && new File(ai.nativeLibraryDir).list() != null
                    && new File(ai.nativeLibraryDir).list().length > 0) {
                s.notes.add("Native libraries — kept as-is; usually "
                        + "fine, some check the package name.");
                score = Math.max(score, 1);
            }
            if (pi.sharedUserId != null) {
                s.notes.add("sharedUserId (" + pi.sharedUserId
                        + ") — clone drops it and may break.");
                score = Math.max(score, 1);
            }
            if (pi.providers != null) {
                int auth = 0;
                for (ProviderInfo p : pi.providers) {
                    if (p.authority != null
                            && p.authority.startsWith(pkg)) auth++;
                }
                if (auth > 0) {
                    s.notes.add(auth + " provider authorities renamed "
                            + "to the clone package.");
                }
            }
            if (pi.permissions != null) {
                int def = 0;
                for (PermissionInfo p : pi.permissions) {
                    if (p.name.startsWith(pkg)) def++;
                }
                if (def > 0) {
                    s.notes.add(def + " defined permissions renamed.");
                }
            }
            boolean admin = false, vpn = false, a11y = false;
            if (pi.receivers != null) {
                for (android.content.pm.ActivityInfo r : pi.receivers) {
                    if ("android.permission.BIND_DEVICE_ADMIN"
                            .equals(r.permission)) admin = true;
                }
            }
            if (pi.services != null) {
                for (ServiceInfo sv : pi.services) {
                    if ("android.permission.BIND_VPN_SERVICE"
                            .equals(sv.permission)) vpn = true;
                    if ("android.permission.BIND_ACCESSIBILITY_SERVICE"
                            .equals(sv.permission)) a11y = true;
                }
            }
            if (admin) {
                s.notes.add("Device-admin app — clone admin rights "
                        + "are separate and may be refused.");
                score = Math.max(score, 1);
            }
            if (vpn) {
                s.notes.add("VPN app — only one VPN tunnel can be "
                        + "active at a time.");
                score = Math.max(score, 1);
            }
            if (a11y) {
                s.notes.add("Accessibility service — must be enabled "
                        + "again for the clone.");
                score = Math.max(score, 1);
            }
            if (ai.metaData != null) {
                for (String k : ai.metaData.keySet()) {
                    String lk = k.toLowerCase(Locale.US);
                    if (lk.contains("firebase")
                            || lk.contains("google_app_id")
                            || lk.contains("gms")) {
                        s.notes.add("Google/Firebase services tied to "
                                + "the original package+signature — "
                                + "push/sign-in may break in the clone.");
                        score = Math.max(score, 1);
                        break;
                    }
                }
            }
            String hay = (pkg + " " + label).toLowerCase(Locale.US);
            if (hay.contains("bank") || hay.contains("fintech")
                    || hay.contains("opay") || hay.contains("palmpay")
                    || hay.contains("kuda") || hay.contains("wallet")
                    || hay.contains("paystack")
                    || hay.contains("moniepoint")) {
                s.notes.add("Finance app — signature/Play Integrity "
                        + "checks will likely refuse the clone. "
                        + "Clone Space clone is the right route.");
                score = 2;
            }
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                s.notes.add("System app — same-profile clone of a "
                        + "system app usually breaks; Clone Space "
                        + "is safer.");
                score = Math.max(score, 1);
            }
            if (ai.minSdkVersion < 24) {
                s.notes.add("Very old app (minSdk "
                        + ai.minSdkVersion + ") — re-signed clone "
                        + "may be refused by Android.");
                score = Math.max(score, 1);
            }
        } catch (Exception e) {
            s.notes.add("Scan incomplete: " + e.getMessage());
            score = Math.max(score, 1);
        }
        if (AppGuard.isProtected(pkg)) {
            s.notes.add("Protected core app — never cloned.");
            score = 2;
            s.hardBlock = true;
        }
        s.verdict = score == 0 ? "Likely works"
                : score == 1 ? "May break" : "Won't work";
        return s;
    }

    // ---------- clone signing key (Android KeyStore) ----------

    private static final String KEY_ALIAS = "novaprofiles_clone_key";

    private static KeyPair cloneKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            Calendar start = Calendar.getInstance();
            Calendar end = Calendar.getInstance();
            end.add(Calendar.YEAR, 30);
            KeyPairGenerator gen = KeyPairGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            gen.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(
                            KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setKeySize(2048)
                    .setCertificateSubject(new X500Principal(
                            "CN=NovaProfiles Clone, O=Olawande"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(start.getTime())
                    .setCertificateNotAfter(end.getTime())
                    .build());
            return gen.generateKeyPair();
        }
        PrivateKey priv = (PrivateKey) ks.getKey(KEY_ALIAS, null);
        Certificate cert = ks.getCertificate(KEY_ALIAS);
        return new KeyPair(cert.getPublicKey(), priv);
    }

    private static List<X509Certificate> cloneCerts()
            throws Exception {
        cloneKey();
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        Certificate[] chain = ks.getCertificateChain(KEY_ALIAS);
        List<X509Certificate> out = new ArrayList<>();
        if (chain != null) {
            for (Certificate cert : chain) {
                out.add((X509Certificate) cert);
            }
        } else {
            out.add((X509Certificate) ks.getCertificate(KEY_ALIAS));
        }
        return out;
    }

    // ---------- repackage ----------

    /**
     * Repackage base+splits of pkg into clonePkg. Returns signed
     * APK files in cacheDir (caller cleans up after install).
     * Background thread.
     */
    static List<File> repackage(Context c, String pkg, String label,
                                String clonePkg, String cloneLabel,
                                StringBuilder log) throws Exception {
        PackageManager pm = c.getPackageManager();
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        List<String> paths = new ArrayList<>();
        paths.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) {
            Collections.addAll(paths, ai.splitSourceDirs);
        }
        File dir = new File(c.getCacheDir(), "sameprofile");
        if (!dir.exists()) dir.mkdirs();
        cleanupDir(dir);
        KeyPair key = cloneKey();
        List<X509Certificate> certs = cloneCerts();
        List<File> out = new ArrayList<>();
        int idx = 0;
        for (String path : paths) {
            boolean base = idx == 0;
            log.append("== Repackage ").append(base ? "base" : "split")
                    .append(" ").append(new File(path).getName())
                    .append(" ==\n");
            File unsigned = new File(dir,
                    "unsigned-" + idx + ".apk");
            File signed = new File(dir, "clone-" + idx + ".apk");
            rewriteZip(new File(path), unsigned, pkg, clonePkg,
                    base ? cloneLabel : null, log);
            ApkSigner.SignerConfig signer =
                    new ApkSigner.SignerConfig.Builder("NOVA",
                            key.getPrivate(), certs).build();
            new ApkSigner.Builder(Collections.singletonList(signer))
                    .setInputApk(unsigned)
                    .setOutputApk(signed)
                    .setMinSdkVersion(Math.max(24, ai.minSdkVersion))
                    .setV1SigningEnabled(ai.minSdkVersion < 24)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .build()
                    .sign();
            log.append("  signed with NovaProfiles clone key ("
                    + signed.length() + " bytes)\n");
            unsigned.delete();
            out.add(signed);
            idx++;
        }
        return out;
    }

    static void cleanupDir(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
    }

    static void cleanup(Context c) {
        cleanupDir(new File(c.getCacheDir(), "sameprofile"));
    }

    /** Rewrite zip: manifest/arsc renamed, signatures dropped,
     *  stored entries aligned (zipalign: .so 4096, others 4). */
    static void rewriteZip(File in, File out, String oldPkg,
                                   String newPkg, String newLabel,
                                   StringBuilder log) throws Exception {
        try (ZipFile zip = new ZipFile(in);
             FileOutputStream fos = new FileOutputStream(out)) {
            List<Central> centrals = new ArrayList<>();
            long offset = 0;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (name.startsWith("META-INF/")
                        && (name.endsWith(".SF") || name.endsWith(".RSA")
                        || name.endsWith(".DSA")
                        || name.endsWith(".EC")
                        || name.equals("META-INF/MANIFEST.MF"))) {
                    continue;
                }
                byte[] data;
                try (InputStream is = zip.getInputStream(e)) {
                    data = readAll(is);
                }
                if (name.equals("AndroidManifest.xml")) {
                    data = AxmlRewriter.rewriteXml(data, oldPkg,
                            newPkg, newLabel, log);
                } else if (name.equals("resources.arsc")) {
                    data = AxmlRewriter.rewriteArsc(data, oldPkg,
                            newPkg, log);
                }
                boolean stored = e.getMethod() == ZipEntry.STORED
                        || name.endsWith(".so")
                        || name.equals("resources.arsc");
                byte[] payload;
                int method;
                if (stored) {
                    method = 0;
                    payload = data;
                } else {
                    method = 8;
                    Deflater def = new Deflater(
                            Deflater.BEST_COMPRESSION, true);
                    def.setInput(data);
                    def.finish();
                    ByteArrayOutputStream bos =
                            new ByteArrayOutputStream();
                    byte[] buf = new byte[32768];
                    while (!def.finished()) {
                        int n = def.deflate(buf);
                        bos.write(buf, 0, n);
                    }
                    def.end();
                    payload = bos.toByteArray();
                }
                CRC32 crc = new CRC32();
                crc.update(data);
                byte[] nameBytes = name.getBytes("UTF-8");
                int align = name.endsWith(".so") ? 4096 : 4;
                long dataOffset = offset + 30 + nameBytes.length;
                int pad = stored
                        ? (int) ((align - (dataOffset % align)) % align)
                        : 0;
                // Local header
                ByteArrayOutputStream lh = new ByteArrayOutputStream();
                w32(lh, 0x04034b50);
                w16(lh, 20);
                w16(lh, 0x0800); // UTF-8 names
                w16(lh, method);
                w16(lh, 0);
                w16(lh, 0x21); // 1980-01-01
                w32(lh, (int) crc.getValue());
                w32(lh, payload.length);
                w32(lh, data.length);
                w16(lh, nameBytes.length);
                w16(lh, pad);
                lh.write(nameBytes);
                for (int i = 0; i < pad; i++) lh.write(0);
                fos.write(lh.toByteArray());
                fos.write(payload);
                Central cen = new Central();
                cen.name = nameBytes;
                cen.method = method;
                cen.crc = crc.getValue();
                cen.compSize = payload.length;
                cen.size = data.length;
                cen.offset = offset;
                centrals.add(cen);
                offset += lh.size() + payload.length;
            }
            long cdStart = offset;
            for (Central cen : centrals) {
                ByteArrayOutputStream ch = new ByteArrayOutputStream();
                w32(ch, 0x02014b50);
                w16(ch, 20);
                w16(ch, 20);
                w16(ch, 0x0800);
                w16(ch, cen.method);
                w16(ch, 0);
                w16(ch, 0x21);
                w32(ch, (int) cen.crc);
                w32(ch, cen.compSize);
                w32(ch, cen.size);
                w16(ch, cen.name.length);
                w16(ch, 0);
                w16(ch, 0);
                w16(ch, 0);
                w16(ch, 0);
                w32(ch, 0);
                w32(ch, (int) cen.offset);
                ch.write(cen.name);
                fos.write(ch.toByteArray());
                offset += ch.size();
            }
            ByteArrayOutputStream end = new ByteArrayOutputStream();
            w32(end, 0x06054b50);
            w16(end, 0);
            w16(end, 0);
            w16(end, centrals.size());
            w16(end, centrals.size());
            w32(end, (int) (offset - cdStart));
            w32(end, (int) cdStart);
            w16(end, 0);
            fos.write(end.toByteArray());
        }
    }

    private static final class Central {
        byte[] name;
        int method;
        long crc;
        int compSize;
        int size;
        long offset;
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static void w16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
    }

    private static void w32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
        o.write((v >> 16) & 0xff);
        o.write((v >> 24) & 0xff);
    }

    // ---------- install ----------

    static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26
                || c.getPackageManager().canRequestPackageInstalls();
    }

    static void openInstallSettings(Context c) {
        Intent i = new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + c.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /**
     * Install repackaged APKs as one session. Result arrives in
     * CloneInstallReceiver (user Allow tap handled there).
     * Background thread. Returns null when committed.
     */
    static String install(Context c, List<File> apks, String pkg,
                          String clonePkg, String label,
                          StringBuilder log) {
        try {
            PackageInstaller installer =
                    c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(
                            PackageInstaller.SessionParams
                                    .MODE_FULL_INSTALL);
            params.setAppPackageName(clonePkg);
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(
                        PackageInstaller.SessionParams
                                .USER_ACTION_REQUIRED);
            }
            int sessionId = installer.createSession(params);
            log.append("Install session ").append(sessionId)
                    .append(" for ").append(clonePkg).append("\n");
            try (PackageInstaller.Session session =
                         installer.openSession(sessionId)) {
                int idx = 0;
                for (File apk : apks) {
                    try (OutputStream os = session.openWrite(
                            "clone-" + idx + ".apk", 0, apk.length());
                         FileInputStream fis =
                                 new FileInputStream(apk)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = fis.read(buf)) > 0) {
                            os.write(buf, 0, n);
                        }
                        session.fsync(os);
                    }
                    idx++;
                }
                Intent result = new Intent(c,
                        CloneInstallReceiver.class);
                result.setAction(
                        "com.ola1de.novaprofiles.CLONE_INSTALL");
                result.putExtra("pkg", pkg);
                result.putExtra("clonePkg", clonePkg);
                result.putExtra("label", label);
                PendingIntent pi = PendingIntent.getBroadcast(c,
                        sessionId, result,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_MUTABLE);
                session.commit(pi.getIntentSender());
            }
            // Remember mapping (version filled on success too).
            long ver = -1;
            try {
                ver = c.getPackageManager().getPackageInfo(pkg, 0)
                        .getLongVersionCode();
            } catch (Exception ignored) {
            }
            prefs(c).edit()
                    .putString("orig:" + clonePkg, pkg)
                    .putLong("ver:" + clonePkg, ver)
                    .apply();
            log.append("Session committed — approve Install when "
                    + "Android asks.\n");
            return null;
        } catch (Exception e) {
            log.append("Install failed at session stage: ")
                    .append(e).append("\n");
            return "Install session failed: " + e.getMessage();
        }
    }

    static boolean openClone(Context c, String clonePkg) {
        Intent i = c.getPackageManager()
                .getLaunchIntentForPackage(clonePkg);
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
        return true;
    }

    static void uninstallClone(Context c, String clonePkg) {
        Intent i = new Intent(Intent.ACTION_DELETE,
                Uri.parse("package:" + clonePkg));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** Next free clone slot for pkg (existing clone = update it). */
    static int nextSlot(Context c, String pkg) {
        for (int n = 1; n <= 4; n++) {
            if (!isInstalled(c, clonePkg(pkg, n))) return n;
        }
        return 1;
    }
}
