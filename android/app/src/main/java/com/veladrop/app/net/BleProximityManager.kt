package com.veladrop.app.net

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.min

enum class BleProximityStatus(val label: String) {
    READY("Ready"),
    PAUSED("Paused"),
    BT_OFF("BT Off"),
    PERMISSION_NEEDED("Permission Needed"),
    UNAVAILABLE("Unavailable"),
}

enum class ProximityPeerPhase {
    IDLE,
    DETECTED,
    APPROACHING,
    PROXIMITY_LOCKED,
    COOLDOWN,
}

data class BleBeaconPayload(
    val isPc: Boolean,
    val hasPairedPeers: Boolean,
    val hasValidLanIpv4: Boolean,
    val deviceIdHashHex: String,
    val txPower: Byte,
    val lanIp: String,
    val httpPort: Int,
    val nonce: Int,
) {
    val kind: String get() = if (isPc) "pc" else "phone"
}

data class ProximityLockEvent(
    val beacon: BleBeaconPayload,
    val emaRssi: Double,
    val timestampMs: Long,
)

/**
 * Byte-exact 18-byte Legacy BLE Manufacturer Data Beacon codec (Company ID 0xFB01).
 * Wire layout (big-endian multi-byte ints):
 *   [0..1]   Magic "VL" (0x56, 0x4C)
 *   [2]      Flags (bit0: 0=android, 1=pc; bit1: hasPairedPeers; bit2: hasValidLanIpv4)
 *   [3..8]   DeviceIdHash (first 6 bytes of SHA-256(utf8(deviceId)))
 *   [9]      TxPower signed int8 (default -59 / 0xC5)
 *   [10..13] RawLanIPv4 (4 octets, or 0,0,0,0 if none)
 *   [14..15] HttpPort uint16 big-endian
 *   [16..17] Nonce uint16 big-endian
 */
object BleBeaconCodec {
    const val MAGIC_0: Byte = 0x56 // 'V'
    const val MAGIC_1: Byte = 0x4C // 'L'
    const val FLAG_IS_PC = 0x01
    const val FLAG_HAS_PAIRED = 0x02
    const val FLAG_HAS_LAN_IPV4 = 0x04

    fun hashDeviceIdBytes(deviceId: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(deviceId.toByteArray(Charsets.UTF_8))
        return digest.copyOfRange(0, 6)
    }

    fun hashDeviceIdHex(deviceId: String): String =
        hashDeviceIdBytes(deviceId).joinToString("") { "%02x".format(it) }

    fun encode(
        deviceId: String,
        isPc: Boolean,
        hasPairedPeers: Boolean,
        lanIp: String,
        httpPort: Int,
        nonce: Int,
        txPower: Byte = ProtocolConstants.BLE_DEFAULT_TX_POWER,
    ): ByteArray {
        val out = ByteArray(ProtocolConstants.BLE_PAYLOAD_LEN)
        out[0] = MAGIC_0
        out[1] = MAGIC_1

        val octets = parseLanIpv4Octets(lanIp)
        val hasValidLan = octets != null
        var flags = 0
        if (isPc) flags = flags or FLAG_IS_PC
        if (hasPairedPeers) flags = flags or FLAG_HAS_PAIRED
        if (hasValidLan) flags = flags or FLAG_HAS_LAN_IPV4
        out[2] = flags.toByte()

        val hash6 = hashDeviceIdBytes(deviceId)
        System.arraycopy(hash6, 0, out, 3, 6)
        out[9] = txPower

        if (octets != null) {
            out[10] = octets[0]
            out[11] = octets[1]
            out[12] = octets[2]
            out[13] = octets[3]
        }

        val port = httpPort.coerceIn(0, 65535)
        out[14] = ((port ushr 8) and 0xFF).toByte()
        out[15] = (port and 0xFF).toByte()

        val n = nonce and 0xFFFF
        out[16] = ((n ushr 8) and 0xFF).toByte()
        out[17] = (n and 0xFF).toByte()
        return out
    }

    fun decode(bytes: ByteArray?): BleBeaconPayload? {
        if (bytes == null || bytes.size != ProtocolConstants.BLE_PAYLOAD_LEN) return null
        if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) return null

        val flags = bytes[2].toInt() and 0xFF
        val isPc = (flags and FLAG_IS_PC) != 0
        val hasPaired = (flags and FLAG_HAS_PAIRED) != 0
        val hasValidLan = (flags and FLAG_HAS_LAN_IPV4) != 0

        val hashHex = buildString(12) {
            for (i in 3..8) {
                append("%02x".format(bytes[i].toInt() and 0xFF))
            }
        }
        val txPower = bytes[9]

        val o0 = bytes[10].toInt() and 0xFF
        val o1 = bytes[11].toInt() and 0xFF
        val o2 = bytes[12].toInt() and 0xFF
        val o3 = bytes[13].toInt() and 0xFF
        val lanIp = if (hasValidLan && (o0 != 0 || o1 != 0 || o2 != 0 || o3 != 0)) {
            "$o0.$o1.$o2.$o3"
        } else {
            ""
        }

        val port = ((bytes[14].toInt() and 0xFF) shl 8) or (bytes[15].toInt() and 0xFF)
        val nonce = ((bytes[16].toInt() and 0xFF) shl 8) or (bytes[17].toInt() and 0xFF)

        return BleBeaconPayload(
            isPc = isPc,
            hasPairedPeers = hasPaired,
            hasValidLanIpv4 = hasValidLan && lanIp.isNotEmpty(),
            deviceIdHashHex = hashHex,
            txPower = txPower,
            lanIp = lanIp,
            httpPort = port,
            nonce = nonce,
        )
    }

    private fun parseLanIpv4Octets(ip: String): ByteArray? {
        val trimmed = ip.trim()
        if (!NetworkUtils.isValidIpv4(trimmed) || NetworkUtils.isTailscaleIp(trimmed)) return null
        val parts = trimmed.split(".")
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            bytes[i] = v.toByte()
        }
        if (bytes.all { it == 0.toByte() }) return null
        return bytes
    }
}

/**
 * Pure 4-State Proximity Machine (identical realistic thresholds on PC & Android):
 *   1) Approach gesture: IDLE -> DETECTED -> APPROACHING (+8.0 dBm within 2.0s & EMA >= -62 dBm)
 *      -> PROXIMITY_LOCKED (EMA >= -58 dBm continuously for >= 450 ms) -> COOLDOWN (60s)
 *   2) Direct sustained ultra-close placement (delta == 0):
 *      EMA >= -56 dBm continuously for >= 800 ms -> PROXIMITY_LOCKED -> COOLDOWN (60s)
 */
class BleProximityStateMachine(
    private val ownDeviceIdHashHex: String = "",
) {
    private data class EmaSample(val tsMs: Long, val ema: Double)

    private class PeerTracker {
        var phase: ProximityPeerPhase = ProximityPeerPhase.IDLE
        var ema: Double = -100.0
        var lastSeenMs: Long = 0L
        var lockStartMs: Long = -1L
        var closeStartMs: Long = -1L
        var cooldownUntilMs: Long = 0L
        val window = ArrayDeque<EmaSample>()
    }

    private val lock = Any()
    private val peers = HashMap<String, PeerTracker>()

    fun onSample(beacon: BleBeaconPayload, rssiDbm: Int, nowMs: Long): ProximityLockEvent? = synchronized(lock) {
        val hash = beacon.deviceIdHashHex
        if (hash.isBlank() || hash == ownDeviceIdHashHex) return null
        if (rssiDbm > 0 || rssiDbm < -120) return null

        val tracker = peers.getOrPut(hash) { PeerTracker() }

        if (tracker.phase == ProximityPeerPhase.COOLDOWN) {
            if (nowMs < tracker.cooldownUntilMs) {
                tracker.lastSeenMs = nowMs
                return null
            }
            tracker.phase = ProximityPeerPhase.IDLE
            tracker.window.clear()
            tracker.lockStartMs = -1L
            tracker.closeStartMs = -1L
        }

        if (tracker.lastSeenMs > 0L && nowMs - tracker.lastSeenMs > SILENCE_TIMEOUT_MS) {
            tracker.phase = ProximityPeerPhase.IDLE
            tracker.window.clear()
            tracker.lockStartMs = -1L
            tracker.closeStartMs = -1L
        }

        tracker.ema = if (tracker.window.isEmpty()) {
            rssiDbm.toDouble()
        } else {
            EMA_ALPHA * rssiDbm.toDouble() + (1.0 - EMA_ALPHA) * tracker.ema
        }
        tracker.lastSeenMs = nowMs

        tracker.window.addLast(EmaSample(nowMs, tracker.ema))
        while (tracker.window.isNotEmpty() && nowMs - tracker.window.first().tsMs > WINDOW_MS) {
            tracker.window.removeFirst()
        }
        var windowMinEma = tracker.ema
        for (s in tracker.window) {
            windowMinEma = min(windowMinEma, s.ema)
        }

        when (tracker.phase) {
            ProximityPeerPhase.IDLE -> {
                tracker.phase = ProximityPeerPhase.DETECTED
                tracker.lockStartMs = -1L
            }

            ProximityPeerPhase.DETECTED -> {
                val delta = tracker.ema - windowMinEma
                if (delta >= APPROACH_DELTA_DBM && tracker.ema >= APPROACH_MIN_EMA_DBM) {
                    tracker.phase = ProximityPeerPhase.APPROACHING
                    tracker.lockStartMs = if (tracker.ema >= LOCK_MIN_EMA_DBM) nowMs else -1L
                }
            }

            ProximityPeerPhase.APPROACHING -> {
                if (tracker.ema < APPROACH_MIN_EMA_DBM - 6.0) {
                    tracker.phase = ProximityPeerPhase.DETECTED
                    tracker.lockStartMs = -1L
                } else if (tracker.ema >= LOCK_MIN_EMA_DBM) {
                    if (tracker.lockStartMs < 0L) {
                        tracker.lockStartMs = nowMs
                    } else if (nowMs - tracker.lockStartMs >= LOCK_HOLD_MS) {
                        return enterCooldownAndLock(tracker, beacon, nowMs)
                    }
                } else {
                    tracker.lockStartMs = -1L
                }
            }

            ProximityPeerPhase.PROXIMITY_LOCKED,
            ProximityPeerPhase.COOLDOWN,
            -> Unit
        }

        // Direct sustained ultra-close placement (e.g. phone placed right next to peer with delta == 0)
        if (tracker.ema >= DIRECT_CLOSE_MIN_EMA_DBM) {
            if (tracker.closeStartMs < 0L) {
                tracker.closeStartMs = nowMs
            } else if (nowMs - tracker.closeStartMs >= DIRECT_CLOSE_HOLD_MS) {
                return enterCooldownAndLock(tracker, beacon, nowMs)
            }
        } else {
            tracker.closeStartMs = -1L
        }

        return null
    }

    private fun enterCooldownAndLock(
        tracker: PeerTracker,
        beacon: BleBeaconPayload,
        nowMs: Long,
    ): ProximityLockEvent {
        tracker.phase = ProximityPeerPhase.COOLDOWN
        tracker.cooldownUntilMs = nowMs + COOLDOWN_MS
        tracker.lockStartMs = -1L
        tracker.closeStartMs = -1L
        tracker.window.clear()
        return ProximityLockEvent(
            beacon = beacon,
            emaRssi = tracker.ema,
            timestampMs = nowMs,
        )
    }

    fun triggerCooldown(deviceIdHashHex: String, nowMs: Long) = synchronized(lock) {
        if (deviceIdHashHex.isBlank()) return
        val tracker = peers.getOrPut(deviceIdHashHex) { PeerTracker() }
        tracker.phase = ProximityPeerPhase.COOLDOWN
        tracker.cooldownUntilMs = nowMs + COOLDOWN_MS
        tracker.lockStartMs = -1L
        tracker.closeStartMs = -1L
        tracker.window.clear()
    }

    fun clearCooldown(deviceIdHashHex: String) = synchronized(lock) {
        val tracker = peers[deviceIdHashHex]
        if (tracker != null && tracker.phase == ProximityPeerPhase.COOLDOWN) {
            peers.remove(deviceIdHashHex)
        }
    }

    fun phaseOf(deviceIdHashHex: String, nowMs: Long): ProximityPeerPhase = synchronized(lock) {
        val tracker = peers[deviceIdHashHex] ?: return ProximityPeerPhase.IDLE
        if (tracker.phase == ProximityPeerPhase.COOLDOWN && nowMs >= tracker.cooldownUntilMs) {
            return ProximityPeerPhase.IDLE
        }
        if (tracker.phase != ProximityPeerPhase.COOLDOWN &&
            tracker.lastSeenMs > 0L &&
            nowMs - tracker.lastSeenMs > SILENCE_TIMEOUT_MS
        ) {
            return ProximityPeerPhase.IDLE
        }
        return tracker.phase
    }

    fun pruneStale(nowMs: Long) = synchronized(lock) {
        val iter = peers.entries.iterator()
        while (iter.hasNext()) {
            val t = iter.next().value
            val expiredCooldown = t.phase == ProximityPeerPhase.COOLDOWN && nowMs >= t.cooldownUntilMs
            val expiredSilent = t.phase != ProximityPeerPhase.COOLDOWN &&
                t.lastSeenMs > 0L &&
                nowMs - t.lastSeenMs > SILENCE_TIMEOUT_MS * 2L
            if (expiredCooldown || expiredSilent) {
                iter.remove()
            }
        }
    }

    companion object {
        const val EMA_ALPHA = 0.35
        const val WINDOW_MS = 2_000L
        const val SILENCE_TIMEOUT_MS = 6_000L
        const val APPROACH_DELTA_DBM = 8.0
        const val APPROACH_MIN_EMA_DBM = -62.0
        const val LOCK_MIN_EMA_DBM = -58.0
        const val LOCK_HOLD_MS = 450L
        const val DIRECT_CLOSE_MIN_EMA_DBM = -56.0
        const val DIRECT_CLOSE_HOLD_MS = 800L
        const val COOLDOWN_MS = 60_000L
    }
}

/**
 * Pure JVM-testable per-deviceIdHash rate limiter (default 8s) for BLE beacon discovery probes.
 */
class BleBeaconSeenThrottle(
    private val minIntervalMs: Long = DEFAULT_INTERVAL_MS,
) {
    private val lock = Any()
    private val lastSeenByHash = HashMap<String, Long>()

    fun shouldEmit(deviceIdHashHex: String, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        if (deviceIdHashHex.isBlank()) return false
        val prev = lastSeenByHash[deviceIdHashHex]
        if (prev != null && nowMs - prev < minIntervalMs) {
            return false
        }
        lastSeenByHash[deviceIdHashHex] = nowMs
        if (lastSeenByHash.size > 64) {
            val cutoff = nowMs - minIntervalMs * 4L
            val iter = lastSeenByHash.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().value < cutoff) iter.remove()
            }
        }
        true
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 8_000L
    }
}

/**
 * 100% optionally-active, non-root Android BLE Proximity Manager.
 * Safely no-ops if BLE hardware is missing, BT is off, or runtime permissions are not yet granted.
 */
class BleProximityManager(
    private val context: Context,
    private val config: VelaConfig,
    private val scope: CoroutineScope,
    private val hasPairedPeersProvider: () -> Boolean,
    private val onProximityLocked: (ProximityLockEvent) -> Unit,
    private val onBeaconSeen: ((deviceIdHash: String, lanIp: String, httpPort: Int, rssi: Int) -> Unit)? = null,
) {
    private val rng = SecureRandom()
    private val ownDeviceIdHashHex = BleBeaconCodec.hashDeviceIdHex(config.deviceId)
    private val stateMachine = BleProximityStateMachine(ownDeviceIdHashHex)
    private val beaconSeenThrottle = BleBeaconSeenThrottle()

    private val _status = MutableStateFlow(BleProximityStatus.PAUSED)
    val status: StateFlow<BleProximityStatus> = _status.asStateFlow()

    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var advertiseRunning = false
    private var scanRunning = false
    private var refreshJob: Job? = null
    private var lastAdvertisedLanIp: String = ""
    private var lastAdvertisedHasPaired: Boolean = false

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            advertiseRunning = true
            Log.d(TAG, "BLE 0xFB01 advertising active")
        }

        override fun onStartFailure(errorCode: Int) {
            advertiseRunning = false
            Log.w(TAG, "BLE advertise failed (code=$errorCode); scan continues safely")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result ?: return
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanRunning = false
            Log.w(TAG, "BLE scan failed (code=$errorCode)")
        }
    }

    fun hasRequiredPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredRuntimePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun startOrRefresh() {
        if (!config.bleProximityEnabled) {
            stopInternal(BleProximityStatus.PAUSED)
            return
        }
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            stopInternal(BleProximityStatus.UNAVAILABLE)
            return
        }
        if (!hasRequiredPermissions()) {
            stopInternal(BleProximityStatus.PERMISSION_NEEDED)
            return
        }
        val adapter = resolveAdapter()
        if (adapter == null) {
            stopInternal(BleProximityStatus.UNAVAILABLE)
            return
        }
        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (!enabled) {
            stopInternal(BleProximityStatus.BT_OFF)
            return
        }

        startScanningSafe(adapter)
        restartAdvertisingSafe(adapter, force = !advertiseRunning)
        _status.value = BleProximityStatus.READY

        if (refreshJob?.isActive != true) {
            refreshJob = scope.launch(Dispatchers.Default) {
                while (isActive) {
                    delay(30_000L)
                    stateMachine.pruneStale(System.currentTimeMillis())
                    if (!config.bleProximityEnabled) {
                        stopInternal(BleProximityStatus.PAUSED)
                        break
                    }
                    val curAdapter = resolveAdapter()
                    val curEnabled = runCatching { curAdapter?.isEnabled == true }.getOrDefault(false)
                    if (curAdapter == null || !curEnabled || !hasRequiredPermissions()) {
                        startOrRefresh()
                    } else {
                        val curLan = NetworkUtils.detectLanIp()
                        val curPaired = hasPairedPeersProvider()
                        if (curLan != lastAdvertisedLanIp || curPaired != lastAdvertisedHasPaired || !advertiseRunning) {
                            restartAdvertisingSafe(curAdapter, force = true)
                        }
                        if (!scanRunning) {
                            startScanningSafe(curAdapter)
                        }
                        _status.value = BleProximityStatus.READY
                    }
                }
            }
        }
    }

    fun triggerCooldownForDevice(deviceId: String) {
        if (deviceId.isBlank()) return
        stateMachine.triggerCooldown(BleBeaconCodec.hashDeviceIdHex(deviceId), System.currentTimeMillis())
    }

    fun clearCooldownForDevice(deviceId: String) {
        if (deviceId.isBlank()) return
        stateMachine.clearCooldown(BleBeaconCodec.hashDeviceIdHex(deviceId))
    }

    fun stop() {
        stopInternal(if (config.bleProximityEnabled) BleProximityStatus.PAUSED else BleProximityStatus.PAUSED)
    }

    private fun resolveAdapter(): BluetoothAdapter? = runCatching {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private fun startScanningSafe(adapter: BluetoothAdapter) {
        if (scanRunning) return
        runCatching {
            val bleScanner = adapter.bluetoothLeScanner ?: return
            val filter = ScanFilter.Builder()
                .setManufacturerData(
                    ProtocolConstants.BLE_COMPANY_ID,
                    byteArrayOf(BleBeaconCodec.MAGIC_0, BleBeaconCodec.MAGIC_1),
                    byteArrayOf(0xFF.toByte(), 0xFF.toByte()),
                )
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .setReportDelay(0L)
                .build()
            bleScanner.startScan(listOf(filter), settings, scanCallback)
            scanner = bleScanner
            scanRunning = true
        }.onFailure { err ->
            scanRunning = false
            Log.w(TAG, "BLE scan start skipped: ${err.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun restartAdvertisingSafe(adapter: BluetoothAdapter, force: Boolean) {
        val lanIp = NetworkUtils.detectLanIp()
        val hasPaired = hasPairedPeersProvider()
        if (!force && advertiseRunning && lanIp == lastAdvertisedLanIp && hasPaired == lastAdvertisedHasPaired) {
            return
        }
        runCatching {
            advertiser?.let { adv ->
                if (advertiseRunning) runCatching { adv.stopAdvertising(advertiseCallback) }
            }
            advertiseRunning = false

            val bleAdv = adapter.bluetoothLeAdvertiser ?: return
            val payload = BleBeaconCodec.encode(
                deviceId = config.deviceId,
                isPc = false,
                hasPairedPeers = hasPaired,
                lanIp = lanIp,
                httpPort = config.httpPort,
                nonce = rng.nextInt(0x10000),
            )
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(false)
                .build()
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(ProtocolConstants.BLE_COMPANY_ID, payload)
                .build()
            bleAdv.startAdvertising(settings, data, advertiseCallback)
            advertiser = bleAdv
            lastAdvertisedLanIp = lanIp
            lastAdvertisedHasPaired = hasPaired
        }.onFailure { err ->
            advertiseRunning = false
            Log.w(TAG, "BLE advertise start skipped: ${err.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopInternal(nextStatus: BleProximityStatus) {
        refreshJob?.cancel()
        refreshJob = null
        if (scanRunning) {
            runCatching { scanner?.stopScan(scanCallback) }
            scanRunning = false
        }
        if (advertiseRunning) {
            runCatching { advertiser?.stopAdvertising(advertiseCallback) }
            advertiseRunning = false
        }
        scanner = null
        advertiser = null
        _status.value = nextStatus
    }

    private fun handleScanResult(result: ScanResult) {
        val raw = result.scanRecord?.getManufacturerSpecificData(ProtocolConstants.BLE_COMPANY_ID) ?: return
        val beacon = BleBeaconCodec.decode(raw) ?: return
        if (beacon.deviceIdHashHex.isBlank() || beacon.deviceIdHashHex == ownDeviceIdHashHex) return
        val nowMs = System.currentTimeMillis()
        if (beacon.hasValidLanIpv4 && beacon.lanIp.isNotBlank() && beacon.httpPort in 1..65535) {
            if (beaconSeenThrottle.shouldEmit(beacon.deviceIdHashHex, nowMs)) {
                onBeaconSeen?.invoke(beacon.deviceIdHashHex, beacon.lanIp, beacon.httpPort, result.rssi)
            }
        }
        val event = stateMachine.onSample(beacon, result.rssi, nowMs) ?: return
        Log.i(TAG, "BLE PROXIMITY_LOCKED peerHash=${beacon.deviceIdHashHex} ip=${beacon.lanIp}:${beacon.httpPort} ema=${"%.1f".format(event.emaRssi)}")
        onProximityLocked(event)
    }

    companion object {
        private const val TAG = "VelaBle"
    }
}
