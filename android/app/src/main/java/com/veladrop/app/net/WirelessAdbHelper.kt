package com.veladrop.app.net

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.net.Inet4Address
import java.util.concurrent.CopyOnWriteArrayList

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
    @Suppress("DEPRECATION")
    suspend fun discoverLocalAdbEndpoints(
        context: Context,
        timeoutMs: Long = 2200L,
    ): List<LocalAdbService> {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return emptyList()
        val fallbackLan = NetworkUtils.detectLanIp()
        val found = CopyOnWriteArrayList<LocalAdbService>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        fun startType(serviceType: String, kind: String) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    runCatching {
                        nsd.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                                override fun onServiceResolved(resolved: NsdServiceInfo) {
                                    val port = resolved.port
                                    if (port <= 0) return
                                    val hostIp = (resolved.host as? Inet4Address)?.hostAddress
                                        ?.takeIf { it.isNotBlank() && it != "127.0.0.1" }
                                        ?: fallbackLan
                                    if (hostIp.isBlank()) return
                                    val item = LocalAdbService(
                                        instanceName = resolved.serviceName.orEmpty(),
                                        serviceKind = kind,
                                        ip = hostIp,
                                        port = port,
                                    )
                                    if (found.none { it.ip == item.ip && it.port == item.port }) {
                                        found.add(item)
                                    }
                                }
                            },
                        )
                    }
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
            startType("_adb-tls-connect._tcp.", "connect")
            startType("_adb-tls-pairing._tcp.", "pairing")
            val stepMs = 200L
            var elapsed = 0L
            while (elapsed < timeoutMs) {
                delay(stepMs)
                elapsed += stepMs
                if (found.any { it.serviceKind == "connect" } && elapsed >= 600L) {
                    break
                }
            }
        } finally {
            for (l in listeners) {
                runCatching { nsd.stopServiceDiscovery(l) }
            }
        }
        return found.toList()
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
