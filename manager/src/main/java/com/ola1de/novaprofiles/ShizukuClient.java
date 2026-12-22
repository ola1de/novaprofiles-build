package com.ola1de.novaprofiles;

import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Minimal, clean-room Shizuku client speaking the documented Shizuku wire
 * protocol directly over Binder (no Gradle, so no dev.rikka.shizuku:api
 * artifact). Protocol facts (descriptors, transaction codes, bundle keys)
 * follow the Shizuku-API project by RikkaApps, MIT licensed; see README.
 *
 * Flow: the Shizuku server pushes its binder into our ShizukuProvider
 * (authority com.ola1de.novaprofiles.shizuku). We then attachApplication,
 * receive server info + permission state via the IShizukuApplication
 * callback, and may requestPermission. Shell commands run through the
 * server's newProcess, which returns an IRemoteProcess binder.
 *
 * NovaProfiles only ever runs fixed argv through this client: the
 * read-only allowlist in ShellProbe, the Stage 3a creation commands
 * in CreationProbe, and the Stage 3b switch/exit commands in
 * SwitchProbe (persisted test id or Owner only).
 */
public final class ShizukuClient {

    interface Listener {
        void onShizukuChanged();
    }

    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String APP_DESCRIPTOR = "moe.shizuku.server.IShizukuApplication";
    private static final String PROCESS_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess";

    // IShizukuService transaction codes (AIDL id + FIRST_CALL_TRANSACTION).
    private static final int TX_GET_VERSION = 3;
    private static final int TX_GET_UID = 4;
    private static final int TX_NEW_PROCESS = 8;
    private static final int TX_REQUEST_PERMISSION = 15;
    private static final int TX_CHECK_SELF_PERMISSION = 16;
    private static final int TX_ATTACH_APPLICATION = 18;

    // IShizukuApplication callback codes (declaration order).
    private static final int CB_BIND_APPLICATION = 1;
    private static final int CB_DISPATCH_PERMISSION_RESULT = 2;
    private static final int CB_SHOW_PERMISSION_CONFIRMATION = 3;

    // IRemoteProcess codes (declaration order).
    private static final int RP_GET_OUTPUT_STREAM = 1; // process stdin
    private static final int RP_GET_INPUT_STREAM = 2;  // process stdout
    private static final int RP_GET_ERROR_STREAM = 3;  // process stderr
    private static final int RP_WAIT_FOR = 4;
    private static final int RP_DESTROY = 6;

    private static final int API_VERSION = 13;
    private static final String KEY_ATTACH_PACKAGE = "shizuku:attach-package-name";
    private static final String KEY_ATTACH_API_VERSION = "shizuku:attach-api-version";
    private static final String KEY_REPLY_VERSION = "shizuku:attach-reply-version";
    private static final String KEY_REPLY_UID = "shizuku:attach-reply-uid";
    private static final String KEY_REPLY_GRANTED = "shizuku:attach-reply-permission-granted";
    private static final String KEY_REPLY_RATIONALE =
            "shizuku:attach-reply-should-show-request-permission-rationale";
    private static final String KEY_RESULT_ALLOWED = "shizuku:request-permission-reply-allowed";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private static IBinder binder;
    private static int serverVersion = -1;
    private static int serverUid = -1;
    private static boolean permissionGranted;
    private static boolean shouldShowRationale;
    private static String lastError = "";

    private ShizukuClient() {
    }

    static void addListener(Listener l) {
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    private static void notifyChanged() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try {
                    l.onShizukuChanged();
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** Callback binder handed to the server at attach time. */
    private static final Binder APPLICATION = new Binder() {
        {
            attachInterface(null, APP_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            try {
                switch (code) {
                    case CB_BIND_APPLICATION: {
                        data.enforceInterface(APP_DESCRIPTOR);
                        Bundle b = readBundle(data);
                        if (b != null) {
                            serverVersion = b.getInt(KEY_REPLY_VERSION, serverVersion);
                            serverUid = b.getInt(KEY_REPLY_UID, serverUid);
                            permissionGranted = b.getBoolean(KEY_REPLY_GRANTED, permissionGranted);
                            shouldShowRationale = b.getBoolean(KEY_REPLY_RATIONALE, false);
                        }
                        if (reply != null) reply.writeNoException();
                        notifyChanged();
                        return true;
                    }
                    case CB_DISPATCH_PERMISSION_RESULT: {
                        data.enforceInterface(APP_DESCRIPTOR);
                        data.readInt(); // request code
                        Bundle b = readBundle(data);
                        if (b != null) {
                            permissionGranted = b.getBoolean(KEY_RESULT_ALLOWED, permissionGranted);
                            if (permissionGranted) shouldShowRationale = false;
                        }
                        if (reply != null) reply.writeNoException();
                        notifyChanged();
                        return true;
                    }
                    case CB_SHOW_PERMISSION_CONFIRMATION:
                        // Only the Shizuku manager implements this; accept quietly.
                        if (reply != null) reply.writeNoException();
                        return true;
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            } catch (Exception e) {
                if (reply != null) reply.writeNoException();
                return true;
            }
        }
    };

    private static Bundle readBundle(Parcel data) {
        if (data.readInt() == 0) return null;
        Bundle b = new Bundle();
        b.readFromParcel(data);
        return b;
    }

    private static final IBinder.DeathRecipient DEATH = () -> {
        binder = null;
        serverVersion = -1;
        serverUid = -1;
        permissionGranted = false;
        lastError = "Shizuku stopped (binder died). Start it again in the Shizuku app.";
        notifyChanged();
    };

    /** Called by ShizukuProvider when the server delivers its binder. */
    public static synchronized void onBinderReceived(IBinder newBinder, String packageName) {
        if (newBinder == null) return;
        if (binder != null && binder == newBinder && pingBinder()) return;
        binder = newBinder;
        try {
            binder.linkToDeath(DEATH, 0);
        } catch (RemoteException e) {
            binder = null;
            lastError = "Shizuku binder arrived already dead. Restart Shizuku.";
            notifyChanged();
            return;
        }
        attach(packageName);
        notifyChanged();
    }

    private static void attach(String packageName) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(APPLICATION);
            Bundle args = new Bundle();
            args.putInt(KEY_ATTACH_API_VERSION, API_VERSION);
            args.putString(KEY_ATTACH_PACKAGE, packageName);
            data.writeInt(1);
            args.writeToParcel(data, 0);
            binder.transact(TX_ATTACH_APPLICATION, data, reply, 0);
            reply.readException();
            boolean ok = reply.readInt() != 0;
            if (!ok) {
                lastError = "Shizuku refused attach. Check the Shizuku build "
                        + "(Android 17 needs the thedjchi 13.7.0 fork).";
            } else {
                lastError = "";
                refreshServerInfo();
            }
        } catch (Exception e) {
            lastError = "Attach to Shizuku failed: " + describe(e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    static void refreshServerInfo() {
        int v = transactInt(TX_GET_VERSION);
        if (v >= 0) serverVersion = v;
        int uid = transactInt(TX_GET_UID);
        if (uid >= 0) serverUid = uid;
        checkSelfPermission();
    }

    private static int transactInt(int code) {
        IBinder b = binder;
        if (b == null) return -1;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            b.transact(code, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (Exception e) {
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    static boolean pingBinder() {
        IBinder b = binder;
        try {
            return b != null && b.pingBinder();
        } catch (Exception e) {
            return false;
        }
    }

    static int serverVersion() {
        return serverVersion;
    }

    static int serverUid() {
        return serverUid;
    }

    /** Human-readable server version; never shows the -1 sentinel. */
    static String serverVersionText() {
        return serverVersion >= 0 ? String.valueOf(serverVersion)
                : "not reported";
    }

    /** Human-readable server uid; never shows the -1 sentinel. */
    static String serverUidText() {
        if (serverUid == 0) return "0 (root)";
        if (serverUid == 2000) return "2000 (shell)";
        return serverUid > 0 ? String.valueOf(serverUid) : "not reported";
    }

    /**
     * One-line server summary for UI and logs, e.g.
     * "running · version 13 · uid 2000 (shell)" or, when the fork does
     * not report them, "running (version not reported)".
     */
    static String serverSummary() {
        if (!pingBinder()) return "not running";
        if (serverVersion < 0 && serverUid < 0) {
            return "running (version not reported)";
        }
        return "running · version " + serverVersionText()
                + " · uid " + serverUidText();
    }

    static String lastError() {
        return lastError;
    }

    static boolean shouldShowRationale() {
        return shouldShowRationale;
    }

    /** Live permission check against the server; updates cached state. */
    static boolean checkSelfPermission() {
        if (!pingBinder()) {
            permissionGranted = false;
            return false;
        }
        int r = transactInt(TX_CHECK_SELF_PERMISSION);
        if (r >= 0) permissionGranted = r != 0;
        return permissionGranted;
    }

    static boolean permissionGrantedCached() {
        return permissionGranted;
    }

    /** Ask Shizuku to show its grant dialog. Result arrives via callback. */
    static boolean requestPermission(int requestCode) {
        IBinder b = binder;
        if (b == null || !pingBinder()) {
            lastError = "Shizuku is not running yet. Open Shizuku and tap Start first.";
            notifyChanged();
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(requestCode);
            b.transact(TX_REQUEST_PERMISSION, data, reply, 0);
            reply.readException();
            return true;
        } catch (Exception e) {
            lastError = "Permission request failed: " + describe(e);
            notifyChanged();
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * Start a shell process on the Shizuku server (uid 2000 shell, or root).
     * Callers must only pass fixed argv from ShellProbe / CreationProbe.
     */
    static RemoteProcess newProcess(String[] cmd) throws Exception {
        IBinder b = binder;
        if (b == null || !pingBinder()) {
            throw new IllegalStateException("Shizuku binder not running");
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStringArray(cmd);
            data.writeStringArray(null); // env: inherit
            data.writeString(null);      // dir: default
            b.transact(TX_NEW_PROCESS, data, reply, 0);
            reply.readException();
            IBinder process = reply.readStrongBinder();
            if (process == null) {
                throw new IllegalStateException(
                        "Shizuku returned no process (permission granted?)");
            }
            return new RemoteProcess(process);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Wrapper over the server's IRemoteProcess binder. */
    static final class RemoteProcess {
        private final IBinder process;

        RemoteProcess(IBinder process) {
            this.process = process;
        }

        private InputStream stream(int code) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(PROCESS_DESCRIPTOR);
                process.transact(code, data, reply, 0);
                reply.readException();
                if (reply.readInt() == 0) return null;
                ParcelFileDescriptor pfd =
                        ParcelFileDescriptor.CREATOR.createFromParcel(reply);
                if (pfd == null) return null;
                return new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            } catch (Exception e) {
                return null;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        InputStream stdout() {
            return stream(RP_GET_INPUT_STREAM);
        }

        InputStream stderr() {
            return stream(RP_GET_ERROR_STREAM);
        }

        /** Close stdin so commands never wait for input. */
        void closeStdin() {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(PROCESS_DESCRIPTOR);
                process.transact(RP_GET_OUTPUT_STREAM, data, reply, 0);
                reply.readException();
                if (reply.readInt() != 0) {
                    ParcelFileDescriptor pfd =
                            ParcelFileDescriptor.CREATOR.createFromParcel(reply);
                    if (pfd != null) pfd.close();
                }
            } catch (Exception ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        int waitFor() throws Exception {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(PROCESS_DESCRIPTOR);
                process.transact(RP_WAIT_FOR, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        void destroy() {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(PROCESS_DESCRIPTOR);
                process.transact(RP_DESTROY, data, reply, 0);
                reply.readException();
            } catch (Exception ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    }

    static String describe(Exception e) {
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + m);
    }
}
