package com.jarvis.assistant.pcautomation

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JARVIS V5.6 — Android 15–17 Event-Driven Background Reconnect Guardian.
 *
 * Guarantees automatic background reconnection across PC power cycles, Wi-Fi <-> Mobile Hotspot
 * switches, phone reboots, and app swipe-aways while strictly obeying Android 15–17 FGS rules:
 * - `ConnectivityManager.NetworkCallback` for Wi-Fi / local network availability
 * - `PcTunnelBootReceiver` for `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `USER_UNLOCKED`,
 *   `ACTION_USER_PRESENT`, and `WIFI_AP_STATE_CHANGED` (Hotspot state changes)
 * - `WorkManager` periodic health/sync worker (`15 min`, `NetworkType.CONNECTED`)
 * - Crash-safe Foreground Service guard catching `ForegroundServiceStartNotAllowedException`
 *   and `SecurityException` on API 35–37 and falling back cleanly to silent WorkManager + UDP knock.
 */
object PcTunnelBackgroundGuardian {

    const val PERIODIC_HEALTH_WORK_NAME: String = "jarvis_v56_pc_tunnel_health_sync"
    private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"

    private val networkCallbackRegistered = AtomicBoolean(false)

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Arms all background reconnection hooks whenever a paired PC exists.
     */
    fun armGuardian(context: Context, skipWorkManagerForTesting: Boolean = false) {
        val appCtx = context.applicationContext
        val tunnel = ZeroTouchPcTunnel.getInstance(appCtx)
        tunnel.onConnectedAutoSync = {
            PcAutoSyncCoordinator.syncNow(appCtx, tunnel)
        }
        val creds = tunnel.currentCredentials()
        val batteryUnrestricted = isIgnoringBatteryOptimizations(appCtx)
        registerNetworkCallbackIfNeeded(appCtx)

        if (creds == null) {
            tunnel.updateGuardianStatus(
                networkCallbackRegistered = networkCallbackRegistered.get(),
                bootReceiverArmed = true,
                batteryUnrestricted = batteryUnrestricted
            )
            return
        }

        if (!skipWorkManagerForTesting) {
            schedulePeriodicHealthSync(appCtx)
        }
        tunnel.discoveryEngine.startPassiveUdpKnockListener(creds)
        tunnel.updateGuardianStatus(
            networkCallbackRegistered = networkCallbackRegistered.get(),
            bootReceiverArmed = true,
            batteryUnrestricted = batteryUnrestricted
        )
    }

    fun disarmGuardian(context: Context, skipWorkManagerForTesting: Boolean = false) {
        val appCtx = context.applicationContext
        unregisterNetworkCallback(appCtx)
        if (!skipWorkManagerForTesting) {
            runCatching {
                WorkManager.getInstance(appCtx).cancelUniqueWork(PERIODIC_HEALTH_WORK_NAME)
            }
        }
        ZeroTouchPcTunnel.getInstance(appCtx).updateGuardianStatus(
            networkCallbackRegistered = false,
            bootReceiverArmed = false
        )
    }

    fun registerNetworkCallbackIfNeeded(context: Context): Boolean {
        if (!networkCallbackRegistered.compareAndSet(false, true)) return true
        val appCtx = context.applicationContext
        return try {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm == null) {
                networkCallbackRegistered.set(false)
                return false
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val tunnel = ZeroTouchPcTunnel.getInstance(appCtx)
                    if (tunnel.currentCredentials() != null) {
                        tunnel.triggerZeroTouchReconnect("wifi_available")
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val tunnel = ZeroTouchPcTunnel.getInstance(appCtx)
                    if (tunnel.currentCredentials() != null && !tunnel.snapshot.value.isConnected) {
                        tunnel.triggerZeroTouchReconnect("network_changed")
                    }
                }
            }
            cm.registerNetworkCallback(request, callback)
            activeCallback = callback
            ZeroTouchPcTunnel.getInstance(appCtx).updateGuardianStatus(networkCallbackRegistered = true)
            true
        } catch (e: Exception) {
            networkCallbackRegistered.set(false)
            JarvisPipelineDiagnostics.recordError("PcTunnelBackgroundGuardian", "NetworkCallback register failed", e)
            false
        }
    }

    fun unregisterNetworkCallback(context: Context) {
        val cb = activeCallback ?: return
        activeCallback = null
        networkCallbackRegistered.set(false)
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    fun schedulePeriodicHealthSync(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<PcTunnelHealthSyncWorker>(
                15L,
                TimeUnit.MINUTES,
                5L,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .addTag(PERIODIC_HEALTH_WORK_NAME)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_HEALTH_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }.onFailure {
            JarvisPipelineDiagnostics.recordError("PcTunnelBackgroundGuardian", "WorkManager enqueue failed", it)
        }
    }

    /**
     * Android 15–17 FGS crash-safety wrapper.
     * Attempts an optional Foreground Service start and cleanly catches
     * `ForegroundServiceStartNotAllowedException` / `SecurityException` (and any runtime denial),
     * falling back to silent WorkManager + passive UDP knock reconnect without crashing.
     */
    fun tryRunForegroundSafeOperation(
        context: Context,
        block: () -> Unit,
        onFallbackToWorkManager: () -> Unit = {
            schedulePeriodicHealthSync(context)
            ZeroTouchPcTunnel.getInstance(context).triggerZeroTouchReconnect("fgs_fallback")
        }
    ): Boolean {
        return try {
            block()
            true
        } catch (sec: SecurityException) {
            JarvisPipelineDiagnostics.recordError("PcTunnelBackgroundGuardian", "FGS SecurityException fallback", sec)
            onFallbackToWorkManager()
            false
        } catch (ex: Exception) {
            val isFgsDenied = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ex is android.app.ForegroundServiceStartNotAllowedException ||
                    ex.javaClass.simpleName.contains("ForegroundServiceStartNotAllowed")
            } else {
                ex.javaClass.simpleName.contains("ForegroundServiceStartNotAllowed")
            }
            if (isFgsDenied) {
                JarvisPipelineDiagnostics.recordError(
                    "PcTunnelBackgroundGuardian",
                    "Android 15-17 FGS start denied; gracefully using WorkManager + passive UDP fallback",
                    ex
                )
                onFallbackToWorkManager()
                false
            } else {
                JarvisPipelineDiagnostics.recordError("PcTunnelBackgroundGuardian", "Background guard error", ex)
                onFallbackToWorkManager()
                false
            }
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return runCatching {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return false
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    /**
     * Builds a `lintRelease`-safe Intent for "Set Unrestricted Battery" in the Developer Vault.
     * Targets `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` for our package (with `@SuppressLint("BatteryLife")`)
     * and falls back cleanly to `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` / app details.
     */
    @SuppressLint("BatteryLife")
    fun buildUnrestrictedBatteryIntent(context: Context): Intent {
        val directRequest = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val canResolveDirect = runCatching {
            context.packageManager?.resolveActivity(directRequest, 0) != null
        }.getOrDefault(false)
        if (canResolveDirect) return directRequest

        val settingsOverview = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val canResolveOverview = runCatching {
            context.packageManager?.resolveActivity(settingsOverview, 0) != null
        }.getOrDefault(false)
        if (canResolveOverview) return settingsOverview

        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    internal fun handleGuardianBroadcast(context: Context, action: String?, skipWorkManager: Boolean = false) {
        val appCtx = context.applicationContext
        val tunnel = ZeroTouchPcTunnel.getInstance(appCtx)
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_USER_PRESENT,
            ACTION_WIFI_AP_STATE_CHANGED -> {
                armGuardian(appCtx, skipWorkManagerForTesting = skipWorkManager)
                if (tunnel.currentCredentials() != null) {
                    tunnel.triggerZeroTouchReconnect("broadcast_${action.substringAfterLast('.')}")
                }
            }
        }
    }

    fun resetForTesting() {
        networkCallbackRegistered.set(false)
        activeCallback = null
    }
}

/**
 * Manifest-registered receiver that re-arms Zero-Touch PC auto-reconnect on phone boot,
 * app update, user unlock, and Android Mobile Hotspot state changes.
 */
class PcTunnelBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        PcTunnelBackgroundGuardian.handleGuardianBroadcast(context, intent?.action)
    }
}

/**
 * 15-minute network-constrained WorkManager health & delta-sync worker.
 */
class PcTunnelHealthSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val nowMs = System.currentTimeMillis()
        val tunnel = ZeroTouchPcTunnel.getInstance(applicationContext)
        tunnel.updateGuardianStatus(
            lastWorkerHeartbeatMs = nowMs,
            batteryUnrestricted = PcTunnelBackgroundGuardian.isIgnoringBatteryOptimizations(applicationContext)
        )
        if (tunnel.currentCredentials() == null) return Result.success()

        PcTunnelBackgroundGuardian.armGuardian(applicationContext, skipWorkManagerForTesting = true)
        if (tunnel.snapshot.value.isConnected) {
            PcAutoSyncCoordinator.syncNow(applicationContext, tunnel, nowMs = nowMs)
        } else {
            tunnel.triggerZeroTouchReconnect("workmanager_heartbeat")
        }
        return Result.success()
    }
}
