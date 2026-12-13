package com.veladrop.app.net

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume

/**
 * Milestone 6: Optional Non-Root Wireless ADB companion helper.
 * Hidden by default (opt-in in Settings), zero background services (0 MB idle).
 * Includes on-demand local NsdManager discovery so Wireless ADB auto-connect works
 * even on Public Wi-Fi profiles or routers that block LAN multicast.
 */
object WirelessAdbHelper {

    data class LocalAdbService(
        val instanceName: String,
        val serviceKind: String,
        val ip: String,
        val port: Int,
    )

    fun hasWriteSecureSettings(context: Context): Boolean {
        return runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_SECURE_SETTINGS,
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun isWirelessDebuggingEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
    }

    /**
     * Attempts to enable Wireless Debugging without root if the user previously
     * granted WRITE_SECURE_SETTINGS via `adb shell pm grant`.
     */
    fun tryEnableWirelessDebugging(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return runCatching {
            Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
        }.getOrDefault(false)
    }

    fun openDeveloperOptions(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * One-shot local NsdManager discovery for `_adb-tls-connect._tcp.` and `_adb-tls-pairing._tcp.`.
     * Starts, collects results for up to `timeoutMs`, and tears down all listeners cleanly (0 MB idle).
     */
    suspend fun discoverLocalAdbEndpoints(
        context: Context,
        timeoutMs: Long = 2200L,
    ): List<LocalAdbService> {
        val found = CopyOnWriteArrayList<LocalAdbService>()
        watchLocalAdbEndpoints(
            context = context,
            durationMs = timeoutMs,
            includePairing = true,
            includeConnect = true,
            stopEarlyOnConnect = true,
        ) { item ->
            if (found.none { it.ip == item.ip && it.port == item.port && it.serviceKind == item.serviceKind }) {
                found.add(item)
            }
        }
        return found.toList()
    }

    /**
     * Bounded streaming local NsdManager watcher for `_adb-tls-pairing._tcp.` and/or `_adb-tls-connect._tcp.`.
     * Serializes `resolveService` calls to avoid Android's `FAILURE_ALREADY_ACTIVE` drops and invokes
     * `onDiscovered` immediately as each endpoint resolves (even while Android Settings is in foreground).
     * Always stops all NsdManager listeners in `finally` (0 MB idle).
     */
    @Suppress("DEPRECATION")
    suspend fun watchLocalAdbEndpoints(
        context: Context,
        durationMs: Long = 60_000L,
        includePairing: Boolean = true,
        includeConnect: Boolean = true,
        stopEarlyOnConnect: Boolean = false,
        onDiscovered: (LocalAdbService) -> Unit,
    ) = coroutineScope {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@coroutineScope
        val fallbackLan = NetworkUtils.detectLanIp()
        val seenKeys = ConcurrentHashMap.newKeySet<String>()
        val resolveQueue = Channel<Pair<String, NsdServiceInfo>>(Channel.UNLIMITED)
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val hasConnect = java.util.concurrent.atomic.AtomicBoolean(false)

        val resolverJob = launch {
            for ((kind, info) in resolveQueue) {
                val resolved = withTimeoutOrNull(2500L) {
                    suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                        runCatching {
                            nsd.resolveService(
                                info,
                                object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                                        if (cont.isActive) cont.resume(null)
                                    }

                                    override fun onServiceResolved(res: NsdServiceInfo) {
                                        if (cont.isActive) cont.resume(res)
                                    }
                                },
                            )
                        }.onFailure {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                } ?: continue
                val port = resolved.port
                if (port <= 0) continue
                val hostIp = (resolved.host as? Inet4Address)?.hostAddress
                    ?.takeIf { it.isNotBlank() && it != "127.0.0.1" }
                    ?: fallbackLan
                if (hostIp.isBlank()) continue
                val name = resolved.serviceName.orEmpty()
                val key = "$kind|$name|$hostIp|$port"
                if (seenKeys.add(key)) {
                    if (kind == "connect") hasConnect.set(true)
                    onDiscovered(
                        LocalAdbService(
                            instanceName = name,
                            serviceKind = kind,
                            ip = hostIp,
                            port = port,
                        ),
                    )
                }
            }
        }

        fun startType(serviceType: String, kind: String) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    resolveQueue.trySend(kind to serviceInfo)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    runCatching { nsd.stopServiceDiscovery(this) }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            if (runCatching {
                    nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                }.isSuccess
            ) {
                listeners.add(listener)
            }
        }

        try {
            if (includeConnect) startType("_adb-tls-connect._tcp.", "connect")
            if (includePairing) startType("_adb-tls-pairing._tcp.", "pairing")
            val clamped = durationMs.coerceIn(1_500L, 95_000L)
            val stepMs = 200L
            var elapsed = 0L
            while (elapsed < clamped) {
                delay(stepMs)
                elapsed += stepMs
                if (stopEarlyOnConnect && hasConnect.get() && elapsed >= 600L) {
                    break
                }
            }
        } finally {
            for (l in listeners) {
                runCatching { nsd.stopServiceDiscovery(l) }
            }
            resolveQueue.close()
            resolverJob.cancel()
        }
    }
}

@Serializable
data class WirelessAdbHintPayload(
    val ip: String = "",
    val port: Int = 0,
    val fromId: String = "",
    val serviceKind: String = "",
    val instanceName: String = "",
)

@Serializable
data class WirelessAdbDiscoverRequest(
    val fromId: String = "",
    val mode: String = "both",
    val durationMs: Long = 60_000L,
)
