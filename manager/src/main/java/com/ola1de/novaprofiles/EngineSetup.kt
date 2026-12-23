package com.ola1de.novaprofiles

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.AdbPairingClient
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * NovaProfiles built-in engine setup (v0.6).
 *
 * The engine is the Shizuku server (thedjchi fork, Apache-2.0) embedded in
 * this same APK; NovaProfiles is its manager, so no separate Shizuku app is
 * needed. Android still requires the one-time wireless-debugging pairing —
 * that pairing code is the permission the user allows, typed only on the
 * phone. After pairing, starting the engine is one tap (and pairing is
 * retained across reboots; the engine process itself restarts after reboot).
 *
 * If an external Shizuku server is already running and has granted
 * NovaProfiles, that keeps working too — this setup is only needed when no
 * granted server is present, or to switch to the built-in engine.
 */
object EngineSetup {

    interface Callback {
        fun onProgress(message: String)
        fun onDone(success: Boolean, message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    @Volatile private var cancelled = false
    @Volatile private var activeMdns: AdbMdns? = null

    /**
     * Android 17 gates local-network (mDNS pairing) access behind a
     * runtime permission; Android 16 uses NEARBY_WIFI_DEVICES. The
     * fork's own pairing tutorial requests this before starting
     * discovery. v0.6.1's custom in-app pairing never did, so the OS
     * intercepted discovery with an endless "Choose a device to
     * connect" chooser and the pairing service was never found.
     */
    @JvmStatic
    fun localNetworkPermission(): String? = when {
        Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
        Build.VERSION.SDK_INT >= 36 -> Manifest.permission.NEARBY_WIFI_DEVICES
        else -> null
    }

    @JvmStatic
    fun hasLocalNetworkPermission(context: Context): Boolean {
        val perm = localNetworkPermission() ?: return true
        return context.checkSelfPermission(perm) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Cancel any in-flight pairing/start discovery. Always safe. */
    @JvmStatic
    fun cancel(context: Context) {
        cancelled = true
        try { activeMdns?.stop() } catch (e: Throwable) { }
        activeMdns = null
        busy.set(false)
        try {
            context.startService(AdbPairingService.stopIntent(context))
        } catch (e: Throwable) { }
    }

    /** True once this app has an ADB key stored (pairing was completed). */
    @JvmStatic
    fun isPaired(): Boolean =
        ShizukuSettings.getPreferences().contains("adbkey")

    /** True when the built-in engine server is the running one. */
    @JvmStatic
    fun isBuiltInRunning(): Boolean =
        ShizukuStateMachine.get() == ShizukuStateMachine.State.RUNNING

    @JvmStatic
    fun openWirelessDebugging(context: Context) {
        SettingsHelper.launchOrHighlightWirelessDebugging(context)
    }

    /**
     * Notification pairing: user opens Wireless debugging -> Pair device
     * with pairing code, then types the code into NovaProfiles'
     * notification. Works while Settings is in front.
     */
    @JvmStatic
    fun startPairingNotification(context: Context) {
        val intent = AdbPairingService.startIntent(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /**
     * In-app pairing: discovers the pairing service over mDNS and pairs
     * with [code]. On success the engine is started automatically.
     */
    @JvmStatic
    fun pairWithCode(context: Context, code: String, callback: Callback) {
        if (!hasLocalNetworkPermission(context)) {
            callback.onDone(false,
                "Local-network permission wasn't allowed, so Android " +
                "blocks finding the pairing service. Tap Set up engine " +
                "and allow it, then try again.")
            return
        }
        cancelled = false
        if (!busy.compareAndSet(false, true)) {
            callback.onDone(false, "Setup is already running — one moment.")
            return
        }
        val app = context.applicationContext
        callback.onProgress("Looking for the pairing service… keep the " +
            "“Pair device with pairing code” screen open.")
        discover(app, AdbMdns.TLS_PAIRING, 90_000) { host, port, error ->
            if (error != null) {
                busy.set(false)
                callback.onDone(false, error)
                return@discover
            }
            GlobalScope.launch(Dispatchers.IO) {
                try {
                    val key = AdbKey(
                        PreferenceAdbKeyStore(ShizukuSettings.getPreferences()),
                        "shizuku")
                    val ok = AdbPairingClient(host, port, code.trim(), key).use {
                        it.start()
                    }
                    if (!ok) throw AdbInvalidPairingCodeException()
                    post { callback.onProgress("Paired. Starting the engine…") }
                    busy.set(false)
                    startEngine(context, callback)
                } catch (e: AdbInvalidPairingCodeException) {
                    busy.set(false)
                    post {
                        callback.onDone(false,
                            "That pairing code didn't match. Open Wireless " +
                            "debugging → Pair device with pairing code for a " +
                            "fresh code and try again.")
                    }
                } catch (e: Throwable) {
                    busy.set(false)
                    post {
                        callback.onDone(false,
                            "Pairing didn't finish (${e.javaClass.simpleName}). " +
                            "Make sure Wireless debugging is on and try again.")
                    }
                }
            }
        }
    }

    /**
     * Start the built-in engine via wireless ADB (pairing retained).
     * Discovers the connect service, runs the starter, waits for the
     * server binder to reach NovaProfiles.
     */
    @JvmStatic
    fun startEngine(context: Context, callback: Callback) {
        if (!hasLocalNetworkPermission(context)) {
            callback.onDone(false,
                "Local-network permission wasn't allowed, so Android " +
                "blocks finding Wireless debugging. Tap Start engine " +
                "and allow it, then try again.")
            return
        }
        cancelled = false
        if (!busy.compareAndSet(false, true)) {
            callback.onDone(false, "Setup is already running — one moment.")
            return
        }
        val app = context.applicationContext
        if (app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
            == PackageManager.PERMISSION_GRANTED) {
            Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
        }
        callback.onProgress("Starting the built-in engine…")
        discover(app, AdbMdns.TLS_CONNECT, 90_000) { _, port, error ->
            if (error != null) {
                busy.set(false)
                callback.onDone(false, error)
                return@discover
            }
            GlobalScope.launch(Dispatchers.IO) {
                try {
                    AdbStarter.startAdb(app, port)
                    // Wait for the binder + self-grant to land.
                    val deadline = System.currentTimeMillis() + 30_000
                    while (System.currentTimeMillis() < deadline) {
                        if (ShizukuClient.pingBinder() &&
                            ShizukuClient.checkSelfPermission()) {
                            busy.set(false)
                            post {
                                callback.onDone(true,
                                    "Engine running. Tap a profile to switch.")
                            }
                            return@launch
                        }
                        Thread.sleep(500)
                    }
                    busy.set(false)
                    post {
                        callback.onDone(false,
                            "The engine started but didn't answer yet. " +
                            "Tap Start engine once more.")
                    }
                } catch (e: Throwable) {
                    busy.set(false)
                    post {
                        callback.onDone(false,
                            "Couldn't start the engine " +
                            "(${e.javaClass.simpleName}). If you haven't " +
                            "paired yet, pair first; otherwise check " +
                            "Wireless debugging is on.")
                    }
                }
            }
        }
    }

    private fun post(block: () -> Unit) {
        main.post(block)
    }

    /** One-shot mDNS discovery with timeout. Callback on main thread. */
    private fun discover(
        context: Context,
        serviceType: String,
        timeoutMs: Long,
        result: (host: String, port: Int, error: String?) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            result("", -1,
                "Wireless pairing needs Android 11 or newer on this phone.")
            return
        }
        val done = AtomicBoolean(false)
        lateinit var mdns: AdbMdns
        mdns = AdbMdns(context, serviceType) { pair ->
            if (!cancelled && pair.second in 1..65535 &&
                done.compareAndSet(false, true)) {
                mdns.stop()
                if (activeMdns === mdns) activeMdns = null
                post { result(pair.first, pair.second, null) }
            }
        }
        activeMdns = mdns
        mdns.start()
        main.postDelayed({
            if (done.compareAndSet(false, true)) {
                mdns.stop()
                if (activeMdns === mdns) activeMdns = null
                if (!cancelled) result("", -1,
                    "Couldn't find Wireless debugging after 90 seconds. " +
                    "Check: 1) Developer options → Wireless debugging " +
                    "is ON, 2) you are on the “Pair device with pairing " +
                    "code” screen, 3) Wi-Fi is on. Then tap Try again — " +
                    "or use Pair via notification, which keeps searching " +
                    "while Settings is open.")
            }
        }, timeoutMs)
    }
}
