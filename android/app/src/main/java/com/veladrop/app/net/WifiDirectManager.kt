package com.veladrop.app.net

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface WifiDirectState {
    data object Idle : WifiDirectState
    data object Discovering : WifiDirectState
    data class Connected(val groupOwnerIp: String, val isGroupOwner: Boolean) : WifiDirectState
    data class Unavailable(val reason: String) : WifiDirectState

    val label: String
        get() = when (this) {
            is Idle -> "Off"
            is Discovering -> "Discovering"
            is Connected -> "Connected · $groupOwnerIp"
            is Unavailable -> reason
        }
}

/**
 * Optional, crash-safe Android Wi-Fi Direct (WifiP2pManager) module for router-free
 * phone <-> phone transfers. Gracefully checks hardware + NEARBY_WIFI_DEVICES permission
 * without ever crashing or blocking app startup; falls back cleanly to LAN/Tailscale when off.
 */
class WifiDirectManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onGroupOwnerIpDiscovered: (String) -> Unit,
) {
    private val _state = MutableStateFlow<WifiDirectState>(WifiDirectState.Idle)
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private var p2pManager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    @Volatile
    private var active = false

    fun hasHardware(): Boolean = runCatching {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }.getOrDefault(false)

    fun hasRequiredPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredRuntimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    @SuppressLint("MissingPermission")
    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
            return
        }
        if (!hasHardware()) {
            _state.value = WifiDirectState.Unavailable("Unsupported")
            return
        }
        if (!hasRequiredPermission()) {
            _state.value = WifiDirectState.Unavailable("Permission needed")
            return
        }
        if (active) return
        runCatching {
            val mgr = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            if (mgr == null) {
                _state.value = WifiDirectState.Unavailable("Unavailable")
                return
            }
            val ch = mgr.initialize(context, Looper.getMainLooper()) {
                if (active) {
                    _state.value = WifiDirectState.Idle
                }
            }
            p2pManager = mgr
            channel = ch
            registerReceiver(mgr, ch)
            active = true
            _state.value = WifiDirectState.Discovering
            mgr.discoverPeers(
                ch,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        Log.i(TAG, "Wi-Fi Direct peer discovery started")
                    }

                    override fun onFailure(reason: Int) {
                        Log.w(TAG, "Wi-Fi Direct discovery failed (code=$reason)")
                        if (active) {
                            _state.value = WifiDirectState.Unavailable("Wi-Fi off ($reason)")
                        }
                    }
                },
            )
            requestConnectionInfo(mgr, ch)
        }.onFailure { err ->
            Log.w(TAG, "Wi-Fi Direct start failed gracefully: ${err.message}")
            stop()
            _state.value = WifiDirectState.Unavailable("Unavailable")
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        active = false
        receiver?.let { r ->
            runCatching { context.unregisterReceiver(r) }
        }
        receiver = null
        val mgr = p2pManager
        val ch = channel
        if (mgr != null && ch != null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { ch.close() }
            }
        }
        channel = null
        p2pManager = null
        _state.value = WifiDirectState.Idle
    }

    private fun registerReceiver(mgr: WifiP2pManager, ch: WifiP2pManager.Channel) {
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        val br = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (!active) return
                when (intent?.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val st = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                        if (st != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                            _state.value = WifiDirectState.Unavailable("Wi-Fi Direct off")
                        } else if (_state.value is WifiDirectState.Unavailable) {
                            _state.value = WifiDirectState.Discovering
                        }
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        requestConnectionInfo(mgr, ch)
                    }
                }
            }
        }
        receiver = br
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(br, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(br, filter)
        }
    }

    private fun requestConnectionInfo(mgr: WifiP2pManager, ch: WifiP2pManager.Channel) {
        runCatching {
            mgr.requestConnectionInfo(ch) { info ->
                if (!active) return@requestConnectionInfo
                val ownerIp = info?.groupOwnerAddress?.hostAddress?.takeIf { NetworkUtils.isValidIpv4(it) }
                if (info?.groupFormed == true && ownerIp != null) {
                    _state.value = WifiDirectState.Connected(
                        groupOwnerIp = ownerIp,
                        isGroupOwner = info.isGroupOwner,
                    )
                    scope.launch(Dispatchers.IO) {
                        onGroupOwnerIpDiscovered(ownerIp)
                    }
                } else if (_state.value is WifiDirectState.Connected) {
                    _state.value = WifiDirectState.Discovering
                }
            }
        }
    }

    companion object {
        private const val TAG = "WifiDirectManager"
    }
}
