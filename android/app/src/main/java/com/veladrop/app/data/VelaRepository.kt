package com.veladrop.app.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.veladrop.app.net.BleBeaconCodec
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.BatchItemStatus
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.IncomingBatchItemState
import com.veladrop.app.protocol.IncomingBatchState
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

sealed interface ConnectionStatus {
    data object Connecting : ConnectionStatus
    data class Connected(val routeLabel: String, val rttMs: Long?) : ConnectionStatus
    data class Disconnected(val reason: String = "Offline") : ConnectionStatus
}

data class IncomingBeamState(
    val transferId: String,
    val fromId: String,
    val fromName: String,
    val kind: String,
    val filename: String,
    val mime: String,
    val sizeBytes: Long,
    val sentBytes: Long = 0L,
    val pct: Int = 0,
    val thumbBase64: String? = null,
    val textContent: String? = null,
    val savedPath: String? = null,
    val savedFolder: String? = null,
    val autoOpened: Boolean = false,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val completed: Boolean = false,
    val ok: Boolean = true,
    val error: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class PassiveClipBanner(
    val id: String,
    val fromName: String,
    val preview: String,
    val isImage: Boolean = false,
    val customLabel: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

data class ProximityNearbyBanner(
    val id: String,
    val deviceId: String,
    val peerName: String,
    val kind: String = "pc",
    val timestamp: Long = System.currentTimeMillis(),
)

data class PendingGuestRequest(
    val transferId: String,
    val fromDeviceId: String,
    val fromName: String,
    val fromPlatform: String,
    val fileName: String,
    val fileSize: Long,
    val mimeType: String,
    val decision: CompletableDeferred<Boolean> = CompletableDeferred(),
    val createdAt: Long = System.currentTimeMillis(),
)

data class EphemeralGuestGrant(
    val transferId: String,
    val fromDeviceId: String,
    val fromName: String,
    val expiresAtMs: Long,
)

/**
 * In-memory ephemeral guest mode & single-use token store (NEVER persisted to paired peers).
 * Each minted guest token is strictly bound to one transferId and consumed immediately on completion.
 */
class GuestTokenStore {
    private val rng = SecureRandom()
    private val lock = Any()
    private var guestModeExpiresAtMs: Long = 0L
    private val grants = LinkedHashMap<String, EphemeralGuestGrant>()

    fun setGuestMode(enabled: Boolean, nowMs: Long = System.currentTimeMillis()): Long = synchronized(lock) {
        guestModeExpiresAtMs = if (enabled) nowMs + ProtocolConstants.GUEST_MODE_DURATION_MS else 0L
        if (!enabled) grants.clear()
        guestModeExpiresAtMs
    }

    fun expiresAtMs(): Long = synchronized(lock) { guestModeExpiresAtMs }

    fun isGuestModeActive(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        if (guestModeExpiresAtMs <= 0L) return false
        if (nowMs >= guestModeExpiresAtMs) {
            guestModeExpiresAtMs = 0L
            return false
        }
        true
    }

    fun guestExpiresInSec(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        if (!isGuestModeActive(nowMs)) 0 else ((guestModeExpiresAtMs - nowMs) / 1000L).coerceAtLeast(0L).toInt()
    }

    fun mintSingleUseToken(
        transferId: String,
        fromDeviceId: String,
        fromName: String,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = 5L * 60L * 1000L,
    ): String = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        val bytes = ByteArray(24).also { rng.nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        grants[token] = EphemeralGuestGrant(
            transferId = transferId,
            fromDeviceId = fromDeviceId,
            fromName = fromName,
            expiresAtMs = nowMs + ttlMs,
        )
        token
    }

    fun validateGuestToken(
        token: String?,
        transferId: String?,
        consume: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): EphemeralGuestGrant? = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        if (token.isNullOrBlank()) return null
        val tokBytes = token.trim().toByteArray(Charsets.UTF_8)
        val matchedKey = grants.keys.firstOrNull { k ->
            MessageDigest.isEqual(k.toByteArray(Charsets.UTF_8), tokBytes)
        } ?: return null
        val grant = grants[matchedKey] ?: return null
        if (!transferId.isNullOrBlank() && grant.transferId != transferId) return null
        if (consume) {
            grants.remove(matchedKey)
        }
        grant
    }

    fun consumeToken(token: String?) = synchronized(lock) {
        if (token.isNullOrBlank()) return@synchronized
        val tokBytes = token.trim().toByteArray(Charsets.UTF_8)
        val matchedKey = grants.keys.firstOrNull { k ->
            MessageDigest.isEqual(k.toByteArray(Charsets.UTF_8), tokBytes)
        }
        if (matchedKey != null) grants.remove(matchedKey)
    }

    fun activeGrantCount(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        grants.size
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val it = grants.entries.iterator()
        while (it.hasNext()) {
            if (nowMs >= it.next().value.expiresAtMs) it.remove()
        }
    }
}

/**
 * Bounded TTL guard (default 64 IDs / 2-minute TTL) preventing aborted transfers from reviving
 * as zombie error cards or replaying IN animations when the cancelled HTTP socket throws IOException.
 */
class AbortedTransferGuard(
    private val maxSize: Int = 64,
    private val ttlMs: Long = 120_000L,
) {
    private val entries = LinkedHashMap<String, Long>()

    @Synchronized
    fun markAborted(transferId: String, nowMs: Long = System.currentTimeMillis()) {
        if (transferId.isBlank()) return
        pruneLocked(nowMs)
        entries.remove(transferId)
        entries[transferId] = nowMs + ttlMs
        while (entries.size > maxSize) {
            val it = entries.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else break
        }
    }

    @Synchronized
    fun isAborted(transferId: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (transferId.isNullOrBlank()) return false
        pruneLocked(nowMs)
        val exp = entries[transferId] ?: return false
        return nowMs <= exp
    }

    @Synchronized
    fun clear(transferId: String) {
        entries.remove(transferId)
    }

    private fun pruneLocked(nowMs: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            if (nowMs > it.next().value) it.remove()
        }
    }
}

/**
 * Pure per-transfer 3.5s auto-minimize gate preventing 50ms progress ticks from ever
 * cancelling or restarting the countdown timer. Re-arms ONLY on a new transfer ID,
 * after touch interaction ends without minimizing, or after tapping the pill to expand.
 */
class AutoMinimizeGate {
    private var armedId: String? = null

    @Synchronized
    fun tryArm(
        activeId: String,
        isActiveTransfer: Boolean,
        isMinimized: Boolean,
        isMinimizing: Boolean,
        isInteracting: Boolean,
    ): Boolean {
        if (activeId.isBlank() || !isActiveTransfer || isMinimized || isMinimizing || isInteracting) {
            return false
        }
        if (armedId == activeId) return false
        armedId = activeId
        return true
    }

    @Synchronized
    fun disarm() {
        armedId = null
    }

    @Synchronized
    fun currentArmedId(): String? = armedId
}

data class OutgoingBeamState(
    val transferId: String,
    val targetDeviceId: String,
    val targetName: String,
    val filename: String,
    val pct: Int = 0,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val savedFolder: String? = null,
    val completed: Boolean = false,
    val ok: Boolean = true,
    val error: String? = null,
)

@Serializable
data class TransferHistoryItem(
    val id: String,
    val direction: String,
    val peerName: String,
    val filename: String,
    val kind: String,
    val sizeBytes: Long,
    val via: String,
    val savedPath: String? = null,
    val savedFolder: String? = null,
    val autoOpened: Boolean = false,
    val textPreview: String? = null,
    val ok: Boolean = true,
    val error: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

data class QuickBeamItem(
    val id: String,
    val label: String,
    val subtitle: String,
    val kind: String,
    val uri: Uri? = null,
    val file: File? = null,
    val text: String? = null,
    val mime: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val bucketName: String = "",
    val mediaId: Long = 0L,
    val dateAddedSec: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val durationMs: Long = 0L,
)

enum class MediaFilterKind {
    ALL,
    PHOTOS,
    VIDEOS,
    ALBUM,
}

data class MediaAlbumBucket(
    val name: String,
    val count: Int,
    val latestModifiedSec: Long,
)

data class QuickGalleryPage(
    val items: List<QuickBeamItem>,
    val nextOffset: Int,
    val hasMore: Boolean,
)

class VelaRepository(
    private val context: Context,
    private val config: VelaConfig,
) {
    private val historyPrefs = context.getSharedPreferences("vela_history", Context.MODE_PRIVATE)
    private val sentTransferIds = LinkedHashSet<String>()

    private val pairedMap = ConcurrentHashMap<String, PairedDeviceRecord>()
    private val discoveredMap = ConcurrentHashMap<String, DeviceRecord>()
    private val serverMap = ConcurrentHashMap<String, DeviceRecord>()
    private val polledMap = ConcurrentHashMap<String, PolledPeerState>()

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Connected("LAN Ready", null))
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _localServerRunning = MutableStateFlow(false)
    val localServerRunning: StateFlow<Boolean> = _localServerRunning.asStateFlow()

    private val _devices = MutableStateFlow<List<DeviceRecord>>(emptyList())
    val devices: StateFlow<List<DeviceRecord>> = _devices.asStateFlow()

    private val _activeTargetId = MutableStateFlow<String?>(config.activeTargetId)
    val activeTargetId: StateFlow<String?> = _activeTargetId.asStateFlow()

    private val _pendingPairRequest = MutableStateFlow<PendingPairRequest?>(null)
    val pendingPairRequest: StateFlow<PendingPairRequest?> = _pendingPairRequest.asStateFlow()

    val guestTokenStore = GuestTokenStore()

    private val _guestModeExpiresAtMs = MutableStateFlow(0L)
    val guestModeExpiresAtMs: StateFlow<Long> = _guestModeExpiresAtMs.asStateFlow()

    private val _pendingGuestRequest = MutableStateFlow<PendingGuestRequest?>(null)
    val pendingGuestRequest: StateFlow<PendingGuestRequest?> = _pendingGuestRequest.asStateFlow()

    private val _activeIncoming = MutableStateFlow<IncomingBeamState?>(null)
    val activeIncoming: StateFlow<IncomingBeamState?> = _activeIncoming.asStateFlow()

    private val _activeIncomingBatch = MutableStateFlow<IncomingBatchState?>(null)
    val activeIncomingBatch: StateFlow<IncomingBatchState?> = _activeIncomingBatch.asStateFlow()

    private val _activeOutgoing = MutableStateFlow<OutgoingBeamState?>(null)
    val activeOutgoing: StateFlow<OutgoingBeamState?> = _activeOutgoing.asStateFlow()

    private val _activeOutgoingBatch = MutableStateFlow<OutgoingBatchState?>(null)
    val activeOutgoingBatch: StateFlow<OutgoingBatchState?> = _activeOutgoingBatch.asStateFlow()

    private val _mainActivityVisible = MutableStateFlow(false)
    val mainActivityVisible: StateFlow<Boolean> = _mainActivityVisible.asStateFlow()

    private val _passiveClipBanner = MutableStateFlow<PassiveClipBanner?>(null)
    val passiveClipBanner: StateFlow<PassiveClipBanner?> = _passiveClipBanner.asStateFlow()

    private val _proximityLockedDeviceId = MutableStateFlow<String?>(null)
    val proximityLockedDeviceId: StateFlow<String?> = _proximityLockedDeviceId.asStateFlow()

    private val _proximityNearbyBanner = MutableStateFlow<ProximityNearbyBanner?>(null)
    val proximityNearbyBanner: StateFlow<ProximityNearbyBanner?> = _proximityNearbyBanner.asStateFlow()

    private val incomingBatchLock = Any()
    private val cancelledBatchIds = LinkedHashSet<String>()
    private val skippedTransferIds = LinkedHashSet<String>()
    val abortedTransferGuard = AbortedTransferGuard(maxSize = 64, ttlMs = 120_000L)
    private var incomingBatchLastSampleBytes = 0L
    private var incomingBatchLastSampleMs = 0L

    private val _history = MutableStateFlow<List<TransferHistoryItem>>(loadHistory())
    val history: StateFlow<List<TransferHistoryItem>> = _history.asStateFlow()

    init {
        val loaded = config.loadPairedDevices()
        val deduped = deduplicatePairedPeers(loaded)
        for (p in deduped) {
            pairedMap[p.deviceId] = p
        }
        if (deduped.size != loaded.size) {
            persistPaired()
        }
        rebuildDevices()
    }

    private fun pruneDuplicatePeers(kept: PairedDeviceRecord, forceEvictOlder: Boolean): Boolean {
        val staleIds = pairedMap.values
            .filter { candidate ->
                isStaleDuplicatePeer(candidate = candidate, incoming = kept) &&
                    (forceEvictOlder || candidate.pairedAt <= kept.pairedAt)
            }
            .map { it.deviceId }
        if (staleIds.isEmpty()) return false
        for (staleId in staleIds) {
            pairedMap.remove(staleId)
            polledMap.remove(staleId)
            if (_activeTargetId.value == staleId) {
                _activeTargetId.value = kept.deviceId
                config.activeTargetId = kept.deviceId
            }
        }
        return true
    }

    fun setConnection(status: ConnectionStatus) {
        _connection.value = status
    }

    fun setLocalServerRunning(running: Boolean) {
        _localServerRunning.value = running
    }

    fun updateDiscoveredPeers(peers: List<DeviceRecord>) {
        discoveredMap.clear()
        var metadataChanged = false
        for (p in peers) {
            if (p.deviceId == config.deviceId) continue
            discoveredMap[p.deviceId] = p
            val existing = pairedMap[p.deviceId]
            if (existing != null) {
                if (existing.lanIp != p.lanIp || existing.httpPort != p.httpPort || existing.name != p.name) {
                    val updated = existing.copy(
                        name = p.name,
                        lanIp = p.lanIp,
                        tailscaleIp = p.tailscaleIp.ifBlank { existing.tailscaleIp },
                        httpPort = p.httpPort,
                        httpsPort = p.httpsPort.takeIf { it > 0 } ?: existing.httpsPort,
                    )
                    pairedMap[p.deviceId] = updated
                    pruneDuplicatePeers(updated, forceEvictOlder = false)
                    metadataChanged = true
                }
            }
        }
        if (metadataChanged) persistPaired()
        rebuildDevices()
    }

    fun updateDevices(serverDevices: List<DeviceRecord>) {
        serverMap.clear()
        for (d in serverDevices) {
            if (d.deviceId != config.deviceId) {
                serverMap[d.deviceId] = d
            }
        }
        rebuildDevices()
    }

    fun addPairedPeer(record: PairedDeviceRecord) {
        pruneDuplicatePeers(record, forceEvictOlder = true)
        pairedMap[record.deviceId] = record
        persistPaired()
        _activeTargetId.value = record.deviceId
        config.activeTargetId = record.deviceId
        rebuildDevices()
    }

    fun removePairedPeer(deviceId: String): PairedDeviceRecord? {
        val removed = pairedMap.remove(deviceId)
        polledMap.remove(deviceId)
        if (removed != null) {
            persistPaired()
            if (_activeTargetId.value == deviceId) {
                _activeTargetId.value = null
                config.activeTargetId = null
            }
            rebuildDevices()
        }
        return removed
    }

    fun pairedDevicesSnapshot(): List<PairedDeviceRecord> = pairedMap.values.toList()

    fun getPairedPeer(deviceId: String): PairedDeviceRecord? = pairedMap[deviceId]

    fun isDiscoveredOnLan(deviceId: String): Boolean = discoveredMap.containsKey(deviceId)

    fun evictStaleDiscoveredPeer(deviceId: String) {
        if (discoveredMap.remove(deviceId) != null) {
            rebuildDevices()
        }
    }

    fun clearDiscoveredPeers() {
        if (discoveredMap.isNotEmpty()) {
            discoveredMap.clear()
            rebuildDevices()
        }
    }

    fun updatePolledReachability(
        deviceId: String,
        online: Boolean,
        rttMs: Long?,
        viaTailscale: Boolean,
        updatedName: String? = null,
        updatedLanIp: String? = null,
        updatedTailscaleIp: String? = null,
        healthDeviceId: String? = null,
    ) {
        val idMismatch = online && healthDeviceId != null && healthDeviceId != deviceId
        val effectiveOnline = online && !idMismatch
        val prevPoll = polledMap[deviceId]
        polledMap[deviceId] = PolledPeerState(
            online = effectiveOnline,
            rttMs = if (!effectiveOnline) null else (rttMs ?: if (prevPoll?.viaTailscale == viaTailscale) prevPoll.rttMs else null),
            viaTailscale = viaTailscale,
            updatedAt = System.currentTimeMillis(),
        )
        val existing = pairedMap[deviceId]
        if (effectiveOnline && existing != null) {
            val healed = mergeSelfHealedPeer(
                existing = existing,
                updatedName = updatedName,
                updatedLanIp = updatedLanIp,
                updatedTailscaleIp = updatedTailscaleIp,
            )
            if (healed != existing) {
                pairedMap[deviceId] = healed
                pruneDuplicatePeers(healed, forceEvictOlder = false)
                persistPaired()
            } else if (pruneDuplicatePeers(existing, forceEvictOlder = false)) {
                persistPaired()
            }
        }
        rebuildDevices()
    }

    fun setActiveTarget(deviceId: String?) {
        if (deviceId != null && !pairedMap.containsKey(deviceId)) return
        _activeTargetId.value = deviceId
        config.activeTargetId = deviceId
    }

    fun setProximityLockedDevice(deviceId: String?) {
        _proximityLockedDeviceId.value = deviceId
        if (deviceId != null && pairedMap.containsKey(deviceId)) {
            _activeTargetId.value = deviceId
            config.activeTargetId = deviceId
        }
    }

    fun showProximityNearbyBanner(banner: ProximityNearbyBanner?) {
        _proximityNearbyBanner.value = banner
    }

    fun findPairedByDeviceIdHash(hashHex: String): PairedDeviceRecord? {
        if (hashHex.isBlank()) return null
        return pairedMap.values.firstOrNull { BleBeaconCodec.hashDeviceIdHex(it.deviceId) == hashHex }
    }

    fun updatePairedEndpoint(
        deviceId: String,
        lanIp: String = "",
        tailscaleIp: String = "",
        httpPort: Int = 0,
        name: String? = null,
    ): DeviceRecord? {
        val existing = pairedMap[deviceId] ?: return null
        val nextLan = lanIp.takeIf { it.isNotBlank() && NetworkUtils.isValidIpv4(it) && !NetworkUtils.isTailscaleIp(it) } ?: existing.lanIp
        val nextTs = tailscaleIp.takeIf { it.isNotBlank() && NetworkUtils.isValidIpv4(it) } ?: existing.tailscaleIp
        val nextPort = if (httpPort in 1..65535) httpPort else existing.httpPort
        val nextName = name?.takeIf { it.isNotBlank() } ?: existing.name
        if (nextLan != existing.lanIp || nextTs != existing.tailscaleIp || nextPort != existing.httpPort || nextName != existing.name) {
            val updated = existing.copy(
                name = nextName,
                lanIp = nextLan,
                tailscaleIp = nextTs,
                httpPort = nextPort,
            )
            pairedMap[deviceId] = updated
            pruneDuplicatePeers(updated, forceEvictOlder = false)
            persistPaired()
            rebuildDevices()
        }
        return findDevice(deviceId)
    }

    fun setPendingPairRequest(request: PendingPairRequest?) {
        _pendingPairRequest.value = request
    }

    fun setGuestModeEnabled(enabled: Boolean): Long {
        val exp = guestTokenStore.setGuestMode(enabled)
        _guestModeExpiresAtMs.value = exp
        return exp
    }

    fun isGuestModeActive(): Boolean {
        val active = guestTokenStore.isGuestModeActive()
        if (!active && _guestModeExpiresAtMs.value != 0L) {
            _guestModeExpiresAtMs.value = 0L
        }
        return active
    }

    fun guestExpiresInSec(): Int = guestTokenStore.guestExpiresInSec()

    fun setPendingGuestRequest(request: PendingGuestRequest?) {
        _pendingGuestRequest.value = request
    }

    fun resolvePendingGuestRequest(transferId: String, accepted: Boolean) {
        val cur = _pendingGuestRequest.value
        if (cur != null && cur.transferId == transferId) {
            cur.decision.complete(accepted)
            _pendingGuestRequest.value = null
        }
    }

    fun resolvePeerSecret(deviceId: String): String? = pairedMap[deviceId]?.sharedSecret

    fun findPairedByToken(token: String): PairedDeviceRecord? {
        if (token.isBlank()) return null
        val targetBytes = token.toByteArray(Charsets.UTF_8)
        return pairedMap.values.firstOrNull { peer ->
            peer.sharedSecret.isNotBlank() &&
                MessageDigest.isEqual(peer.sharedSecret.toByteArray(Charsets.UTF_8), targetBytes)
        }
    }

    /**
     * Smoothly locks an unpinned peer's TLS certFingerprint + httpsPort once verified via authenticated
     * GET /auth/cert + HTTPS handshake. NEVER overwrites an already-pinned non-empty fingerprint.
     */
    fun lockPeerTlsPin(deviceId: String, httpsPort: Int, certFingerprint: String): Boolean {
        val existing = pairedMap[deviceId] ?: return false
        val normalized = com.veladrop.app.net.VelaTlsManager.normalizeFingerprint(certFingerprint)
        if (!com.veladrop.app.net.VelaTlsManager.isValidFingerprint(normalized)) return false
        if (existing.certFingerprint.isNotBlank() &&
            !existing.certFingerprint.equals(normalized, ignoreCase = true)
        ) {
            return false
        }
        val nextPort = httpsPort.takeIf { it in 1..65535 }
            ?: existing.httpsPort.takeIf { it in 1..65535 }
            ?: (existing.httpPort + ProtocolConstants.HTTPS_PORT_OFFSET)
        val updated = existing.copy(
            httpsPort = nextPort,
            certFingerprint = normalized,
        )
        if (updated != existing) {
            pairedMap[deviceId] = updated
            persistPaired()
            rebuildDevices()
        }
        return true
    }

    fun isPaired(deviceId: String): Boolean = pairedMap.containsKey(deviceId)

    fun targetDevices(): List<DeviceRecord> =
        sortPairedTargetDevices(_devices.value, config.deviceId)

    fun resolveActiveTarget(): DeviceRecord? {
        val paired = targetDevices()
        if (paired.isEmpty()) return null
        val curId = _activeTargetId.value
        val matched = paired.firstOrNull { it.deviceId == curId && it.online }
            ?: paired.firstOrNull { it.online }
            ?: paired.firstOrNull { it.deviceId == curId }
            ?: paired.firstOrNull()
        return matched
    }

    fun findDevice(deviceId: String): DeviceRecord? =
        _devices.value.firstOrNull { it.deviceId == deviceId }

    private fun persistPaired() {
        config.savePairedDevices(pairedMap.values.toList())
    }

    private fun rebuildDevices() {
        val list = mergePeerStates(
            paired = pairedMap.values.toList(),
            polled = polledMap.toMap(),
            server = serverMap.values.toList(),
            discovered = discoveredMap.values.toList(),
        )
        _devices.value = list

        val cur = _activeTargetId.value
        if (cur == null || !pairedMap.containsKey(cur)) {
            val next = sortPairedTargetDevices(list, config.deviceId).firstOrNull()?.deviceId
            _activeTargetId.value = next
            config.activeTargetId = next
        }
    }

    fun showPassiveClipBanner(
        id: String,
        fromName: String,
        text: String,
        isImage: Boolean = false,
        customLabel: String? = null,
    ) {
        _passiveClipBanner.value = PassiveClipBanner(
            id = id,
            fromName = fromName,
            preview = text.trim().replace('\n', ' ').take(48),
            isImage = isImage,
            customLabel = customLabel,
        )
    }

    fun dismissPassiveClipBanner(id: String? = null) {
        if (id == null || _passiveClipBanner.value?.id == id) {
            _passiveClipBanner.value = null
        }
    }

    fun markTransferAborted(transferId: String, nowMs: Long = System.currentTimeMillis()) {
        if (transferId.isBlank()) return
        abortedTransferGuard.markAborted(transferId, nowMs)
        synchronized(incomingBatchLock) {
            skippedTransferIds.add(transferId)
            if (skippedTransferIds.size > 128) {
                skippedTransferIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
            }
        }
        if (_activeIncoming.value?.transferId == transferId) {
            _activeIncoming.value = null
        }
    }

    fun isTransferAborted(transferId: String?, nowMs: Long = System.currentTimeMillis()): Boolean =
        abortedTransferGuard.isAborted(transferId, nowMs)

    fun showIncomingPrepare(state: IncomingBeamState) {
        if (isTransferAborted(state.transferId)) return
        _activeIncoming.update { cur ->
            if (cur != null && cur.transferId == state.transferId) {
                cur.copy(
                    fromName = state.fromName.ifBlank { cur.fromName },
                    thumbBase64 = state.thumbBase64 ?: cur.thumbBase64,
                    textContent = state.textContent ?: cur.textContent,
                    sizeBytes = if (cur.sizeBytes > 0L) cur.sizeBytes else state.sizeBytes,
                    savedFolder = cur.savedFolder ?: state.savedFolder,
                )
            } else {
                state
            }
        }
    }

    fun updateIncomingProgress(transferId: String, sentBytes: Long, totalBytes: Long, pct: Int) {
        if (isTransferAborted(transferId)) return
        _activeIncoming.update { cur ->
            if (cur == null || cur.transferId != transferId) cur
            else cur.copy(
                sentBytes = sentBytes,
                sizeBytes = if (totalBytes > 0) totalBytes else cur.sizeBytes,
                pct = pct.coerceIn(0, 100),
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    fun completeIncoming(
        transferId: String,
        filename: String,
        savedPath: String?,
        via: String,
        ok: Boolean,
        error: String? = null,
        fromId: String = "peer",
        fromName: String = "Peer",
        kind: String = "file",
        sizeBytes: Long = 0L,
        textContent: String? = null,
        savedFolder: String? = null,
        autoOpened: Boolean = false,
    ) {
        if (isTransferAborted(transferId)) return
        val cur = _activeIncoming.value
        val resolvedFromName = if (cur != null && cur.transferId == transferId) cur.fromName else fromName
        val resolvedFromId = if (cur != null && cur.transferId == transferId) cur.fromId else fromId
        val resolvedSize = if (sizeBytes > 0) sizeBytes else (cur?.sizeBytes ?: 0L)
        val resolvedKind = if (cur != null && cur.transferId == transferId) cur.kind else kind
        val resolvedFolder = savedFolder ?: cur?.savedFolder

        _activeIncoming.value = if (cur != null && cur.transferId == transferId) {
            cur.copy(
                filename = filename.ifBlank { cur.filename },
                savedPath = savedPath ?: cur.savedPath,
                savedFolder = resolvedFolder,
                autoOpened = autoOpened || cur.autoOpened,
                textContent = textContent ?: cur.textContent,
                via = via,
                pct = if (ok) 100 else cur.pct,
                sizeBytes = resolvedSize,
                completed = true,
                ok = ok,
                error = error,
                updatedAt = System.currentTimeMillis(),
            )
        } else {
            IncomingBeamState(
                transferId = transferId,
                fromId = resolvedFromId,
                fromName = resolvedFromName,
                kind = resolvedKind,
                filename = filename,
                mime = NetworkUtils.guessMimeFromName(filename),
                sizeBytes = resolvedSize,
                sentBytes = resolvedSize,
                pct = if (ok) 100 else 0,
                textContent = textContent,
                savedPath = savedPath,
                savedFolder = resolvedFolder,
                autoOpened = autoOpened,
                via = via,
                completed = true,
                ok = ok,
                error = error,
            )
        }

        addHistory(
            TransferHistoryItem(
                id = transferId,
                direction = "in",
                peerName = resolvedFromName,
                filename = filename,
                kind = resolvedKind,
                sizeBytes = resolvedSize,
                via = via,
                savedPath = savedPath,
                savedFolder = resolvedFolder,
                autoOpened = autoOpened,
                textPreview = textContent?.take(120),
                ok = ok,
                error = error,
            )
        )
    }

    fun registerOutgoingTransfer(transferId: String) {
        synchronized(sentTransferIds) {
            sentTransferIds.add(transferId)
            if (sentTransferIds.size > 100) {
                sentTransferIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
            }
        }
    }

    fun isOutgoingTransfer(transferId: String): Boolean =
        synchronized(sentTransferIds) { sentTransferIds.contains(transferId) }

    fun dismissIncoming() {
        _activeIncoming.value = null
    }

    fun startIncomingBatch(payload: BatchAnnouncePayload, via: String) {
        synchronized(incomingBatchLock) {
            val now = System.currentTimeMillis()
            cancelledBatchIds.remove(payload.batchId)
            payload.items.forEach { skippedTransferIds.remove(it.transferId) }
            incomingBatchLastSampleBytes = 0L
            incomingBatchLastSampleMs = now
            _activeIncoming.value = null
            _activeIncomingBatch.value = reduceBatchAnnounce(payload, via, now)
        }
    }

    fun isIncomingBatchCancelled(batchId: String): Boolean = synchronized(incomingBatchLock) {
        cancelledBatchIds.contains(batchId) ||
            (_activeIncomingBatch.value?.let { it.batchId == batchId && it.cancelled } == true)
    }

    fun isTransferSkipped(transferId: String): Boolean = synchronized(incomingBatchLock) {
        skippedTransferIds.contains(transferId)
    }

    fun skipIncomingBatchItem(batchId: String, transferId: String, reason: String? = "skipped"): IncomingBatchState? {
        if (transferId.isNotBlank()) {
            abortedTransferGuard.markAborted(transferId)
        }
        synchronized(incomingBatchLock) {
            if (transferId.isNotBlank()) {
                skippedTransferIds.add(transferId)
                if (skippedTransferIds.size > 128) {
                    skippedTransferIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
                }
            }
            val cur = _activeIncomingBatch.value ?: return null
            if (cur.batchId != batchId) return cur
            val next = reduceBatchSkipItem(cur, transferId, reason, System.currentTimeMillis())
            _activeIncomingBatch.value = next
            return next
        }
    }

    fun onIncomingBatchUploadStart(
        batchId: String,
        index: Int,
        totalFiles: Int,
        totalBytes: Long,
        transferId: String,
        fromId: String,
        fromName: String,
        filename: String,
        mime: String,
        kind: String,
        sizeBytes: Long,
        via: String,
    ) {
        synchronized(incomingBatchLock) {
            if (cancelledBatchIds.contains(batchId) || skippedTransferIds.contains(transferId)) return
            val now = System.currentTimeMillis()
            _activeIncoming.value = null
            val cur = _activeIncomingBatch.value
            if (cur == null || cur.batchId != batchId) {
                incomingBatchLastSampleBytes = 0L
                incomingBatchLastSampleMs = now
            }
            _activeIncomingBatch.value = reduceBatchUploadStart(
                cur = cur,
                batchId = batchId,
                index = index,
                totalFiles = totalFiles,
                totalBytes = totalBytes,
                transferId = transferId,
                fromId = fromId,
                fromName = fromName,
                filename = filename,
                mime = mime,
                kind = kind,
                sizeBytes = sizeBytes,
                via = via,
                nowMs = now,
            )
        }
    }

    fun updateIncomingBatchItemProgress(
        batchId: String,
        index: Int,
        transferId: String,
        receivedBytes: Long,
        itemTotalBytes: Long,
    ) {
        synchronized(incomingBatchLock) {
            if (cancelledBatchIds.contains(batchId) || skippedTransferIds.contains(transferId)) return
            val cur = _activeIncomingBatch.value ?: return
            if (cur.batchId != batchId || cur.cancelled) return
            val now = System.currentTimeMillis()
            val provisional = reduceBatchItemProgress(
                cur = cur,
                index = index,
                transferId = transferId,
                receivedBytes = receivedBytes,
                itemTotalBytes = itemTotalBytes,
                throughputMbps = cur.throughputMbps,
                nowMs = now,
            )
            val dtMs = now - incomingBatchLastSampleMs
            val nextMbps = if (dtMs >= 120L && provisional.receivedBytes >= incomingBatchLastSampleBytes) {
                val deltaBytes = provisional.receivedBytes - incomingBatchLastSampleBytes
                val instMbps = (deltaBytes.toDouble() / (1024.0 * 1024.0)) / (dtMs.toDouble() / 1000.0)
                incomingBatchLastSampleBytes = provisional.receivedBytes
                incomingBatchLastSampleMs = now
                if (cur.throughputMbps <= 0.05) instMbps else cur.throughputMbps * 0.65 + instMbps * 0.35
            } else {
                cur.throughputMbps
            }
            _activeIncomingBatch.value = provisional.copy(throughputMbps = nextMbps)
        }
    }

    fun markIncomingBatchItemPeeling(
        batchId: String,
        index: Int,
        transferId: String,
        savedPath: String?,
        saveDir: String?,
        savedFolder: String?,
        writtenBytes: Long,
        ok: Boolean,
        error: String? = null,
    ) {
        synchronized(incomingBatchLock) {
            if (cancelledBatchIds.contains(batchId) || skippedTransferIds.contains(transferId)) return
            val cur = _activeIncomingBatch.value ?: return
            if (cur.batchId != batchId) return
            val now = System.currentTimeMillis()
            _activeIncomingBatch.value = reduceBatchItemPeeling(
                cur = cur,
                index = index,
                transferId = transferId,
                savedPath = savedPath,
                saveDir = saveDir,
                savedFolder = savedFolder,
                writtenBytes = writtenBytes,
                ok = ok,
                error = error,
                nowMs = now,
            )
        }
    }

    fun finalizeIncomingBatchItemPeel(batchId: String, index: Int, transferId: String) {
        synchronized(incomingBatchLock) {
            if (skippedTransferIds.contains(transferId)) return
            val cur = _activeIncomingBatch.value ?: return
            if (cur.batchId != batchId) return
            _activeIncomingBatch.value = reduceBatchItemPeelDone(
                cur = cur,
                index = index,
                transferId = transferId,
                nowMs = System.currentTimeMillis(),
            )
        }
    }

    fun cancelIncomingBatch(batchId: String, reason: String? = null) {
        synchronized(incomingBatchLock) {
            cancelledBatchIds.add(batchId)
            if (cancelledBatchIds.size > 32) {
                cancelledBatchIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
            }
            val cur = _activeIncomingBatch.value ?: return
            if (cur.batchId != batchId) return
            cur.items.forEach { item ->
                if (item.status != BatchItemStatus.COMPLETE && item.status != BatchItemStatus.PEELING) {
                    abortedTransferGuard.markAborted(item.transferId)
                }
            }
            _activeIncomingBatch.value = reduceBatchCancel(cur, reason, System.currentTimeMillis())
        }
    }

    fun dismissIncomingBatch(batchId: String? = null) {
        synchronized(incomingBatchLock) {
            val cur = _activeIncomingBatch.value
            if (batchId == null || cur?.batchId == batchId) {
                _activeIncomingBatch.value = null
            }
        }
    }

    fun setOutgoing(state: OutgoingBeamState?) {
        _activeOutgoing.value = state
    }

    fun setOutgoingBatch(state: OutgoingBatchState?) {
        _activeOutgoingBatch.value = state
    }

    fun setMainActivityVisible(visible: Boolean) {
        _mainActivityVisible.value = visible
    }

    fun addHistory(item: TransferHistoryItem) {
        _history.update { list ->
            val deduped = list.filterNot { it.id == item.id && it.direction == item.direction }
            val next = (listOf(item) + deduped).take(40)
            persistHistory(next)
            next
        }
    }

    private fun persistHistory(items: List<TransferHistoryItem>) {
        runCatching {
            historyPrefs.edit()
                .putString("items", ProtocolConstants.json.encodeToString(items))
                .apply()
        }
    }

    private fun loadHistory(): List<TransferHistoryItem> = runCatching {
        val raw = historyPrefs.getString("items", null) ?: return emptyList()
        ProtocolConstants.json.decodeFromString<List<TransferHistoryItem>>(raw)
    }.getOrDefault(emptyList())

    suspend fun loadQuickBeamItems(clipboardText: String?, dropDirPath: String): List<QuickBeamItem> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<QuickBeamItem>()
            if (!clipboardText.isNullOrBlank()) {
                result += QuickBeamItem(
                    id = "clip_${clipboardText.hashCode()}",
                    label = "Clipboard",
                    subtitle = clipboardText.trim().replace('\n', ' ').take(44),
                    kind = "clipboard",
                    text = clipboardText,
                    mime = "text/plain",
                    sizeBytes = clipboardText.toByteArray().size.toLong(),
                )
            }

            runCatching {
                val nowSec = System.currentTimeMillis() / 1000L
                val pathColName = mediaStorePathColumn()
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.MIME_TYPE,
                    MediaStore.Images.Media.DATE_ADDED,
                    pathColName,
                )
                val selection = buildVisibleSelection(extraClauses = listOf("${MediaStore.MediaColumns.DATE_ADDED} <= ?"))
                val selectionArgs = arrayOf((nowSec + FUTURE_SKEW_GRACE_SEC).toString())
                val sort = buildMediaStoreSortOrder()
                val imgItems = mutableListOf<QuickBeamItem>()
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sort,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                    val addedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                    val relCol = cursor.getColumnIndex(pathColName)
                    while (cursor.moveToNext() && imgItems.size < 12) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "IMG_$id.jpg"
                        val size = cursor.getLong(sizeCol)
                        val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                        if (!isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                        val mime = cursor.getString(mimeCol) ?: "image/jpeg"
                        val addedSec = normalizeMediaTimestampSec(
                            raw = if (addedCol >= 0) cursor.getLong(addedCol) else 0L,
                            nowSec = nowSec,
                        )
                        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                        imgItems += QuickBeamItem(
                            id = "img_$id",
                            label = name,
                            subtitle = NetworkUtils.formatBytes(size),
                            kind = "image",
                            uri = uri,
                            mime = mime,
                            sizeBytes = size,
                            mediaId = id,
                            dateAddedSec = addedSec,
                        )
                    }
                }
                result += sortQuickBeamMedia(imgItems)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    val dlProj = arrayOf(
                        MediaStore.Downloads._ID,
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.SIZE,
                        MediaStore.Downloads.MIME_TYPE,
                    )
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        dlProj,
                        null,
                        null,
                        "${MediaStore.Downloads.DATE_MODIFIED} DESC",
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                        var count = 0
                        while (cursor.moveToNext() && count < 8) {
                            val id = cursor.getLong(idCol)
                            val name = cursor.getString(nameCol) ?: continue
                            val size = cursor.getLong(sizeCol)
                            val mime = cursor.getString(mimeCol) ?: NetworkUtils.guessMimeFromName(name)
                            val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                            result += QuickBeamItem(
                                id = "dl_$id",
                                label = name,
                                subtitle = NetworkUtils.formatBytes(size),
                                kind = if (mime.startsWith("image/")) "image" else "file",
                                uri = uri,
                                mime = mime,
                                sizeBytes = size,
                            )
                            count++
                        }
                    }
                }
            }

            val dirs = listOf(File(dropDirPath), File("/storage/emulated/0/Download"))
            val files = dirs.flatMap { dir ->
                runCatching { dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList() }
                    .getOrDefault(emptyList())
            }.sortedByDescending { it.lastModified() }.take(8)

            for (f in files) {
                val mime = NetworkUtils.guessMimeFromName(f.name)
                result += QuickBeamItem(
                    id = "file_${f.absolutePath.hashCode()}",
                    label = f.name,
                    subtitle = NetworkUtils.formatBytes(f.length()),
                    kind = if (mime.startsWith("image/")) "image" else "file",
                    file = f,
                    uri = Uri.fromFile(f),
                    mime = mime,
                    sizeBytes = f.length(),
                )
            }
            result
        }

    suspend fun loadMediaAlbums(): List<MediaAlbumBucket> = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        val rawEntries = ArrayList<Pair<String, Long>>(128)
        val uris = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
        val pathColName = mediaStorePathColumn()
        val projection = arrayOf(
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DISPLAY_NAME,
            pathColName,
            MediaStore.MediaColumns.SIZE,
        )
        val baseSelection = buildVisibleSelection()
        val sortOrder = buildMediaStoreSortOrder()
        for (uri in uris) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    projection,
                    baseSelection,
                    null,
                    sortOrder,
                )?.use { cursor ->
                    val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                    val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                    val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val relCol = cursor.getColumnIndex(pathColName)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (bucketCol < 0) return@use
                    while (cursor.moveToNext()) {
                        val b = cursor.getString(bucketCol)?.trim().orEmpty()
                        if (b.isEmpty() || b.startsWith(".")) continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 1L
                        if (!isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                        val addedSec = normalizeMediaTimestampSec(
                            raw = if (dateCol >= 0) cursor.getLong(dateCol) else 0L,
                            nowSec = nowSec,
                        )
                        rawEntries += b to addedSec
                    }
                }
            }
        }
        aggregateAndSortAlbums(rawEntries)
    }

    suspend fun loadQuickGalleryPage(
        clipboardText: String? = null,
        filterKind: MediaFilterKind,
        bucketName: String? = null,
        offset: Int = 0,
        pageSize: Int = GALLERY_PAGE_SIZE,
    ): QuickGalleryPage = withContext(Dispatchers.IO) {
        val safeOffset = offset.coerceAtLeast(0)
        val safePage = pageSize.coerceIn(1, 200)
        val bucketFilter = if (filterKind == MediaFilterKind.ALBUM) bucketName?.trim()?.takeIf { it.isNotEmpty() } else null

        val pageMedia: List<QuickBeamItem>
        val hasMore: Boolean

        when (filterKind) {
            MediaFilterKind.PHOTOS -> {
                val rows = sortQuickBeamMedia(
                    queryMediaStoreSlice(
                        uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        isVideo = false,
                        bucketName = null,
                        offset = safeOffset,
                        limit = safePage + 1,
                    ),
                )
                hasMore = rows.size > safePage
                pageMedia = if (hasMore) rows.take(safePage) else rows
            }
            MediaFilterKind.VIDEOS -> {
                val rows = sortQuickBeamMedia(
                    queryMediaStoreSlice(
                        uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        isVideo = true,
                        bucketName = null,
                        offset = safeOffset,
                        limit = safePage + 1,
                    ),
                )
                hasMore = rows.size > safePage
                pageMedia = if (hasMore) rows.take(safePage) else rows
            }
            MediaFilterKind.ALL,
            MediaFilterKind.ALBUM,
            -> {
                val fetchLimit = safeOffset + safePage + 1
                val imgs = queryMediaStoreSlice(
                    uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    isVideo = false,
                    bucketName = bucketFilter,
                    offset = 0,
                    limit = fetchLimit,
                )
                val vids = queryMediaStoreSlice(
                    uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    isVideo = true,
                    bucketName = bucketFilter,
                    offset = 0,
                    limit = fetchLimit,
                )
                val merged = sortQuickBeamMedia(imgs + vids)
                val (slice, _, more) = paginateSlice(merged, safeOffset, safePage)
                pageMedia = slice
                hasMore = more
            }
        }

        if (safeOffset == 0) {
            val top3 = pageMedia.take(3).joinToString(" | ") { "${it.label}(${it.dateAddedSec})" }
            Log.i("VelaGallery", "page0 filter=$filterKind bucket=${bucketFilter ?: "-"} count=${pageMedia.size} hasMore=$hasMore top3=[$top3]")
        }

        // Media gallery pages are strictly pure media (Clipboard renders as its own sleek 1-line strip above the grid)
        QuickGalleryPage(
            items = pageMedia,
            nextOffset = safeOffset + pageMedia.size,
            hasMore = hasMore,
        )
    }

    private fun queryMediaStoreSlice(
        uri: Uri,
        isVideo: Boolean,
        bucketName: String?,
        offset: Int,
        limit: Int,
    ): List<QuickBeamItem> {
        val nowSec = System.currentTimeMillis() / 1000L
        val pathColName = mediaStorePathColumn()
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATE_MODIFIED,
                pathColName,
                MediaStore.Video.Media.DURATION,
            )
        } else {
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
                pathColName,
            )
        }
        val minimalBaseClauses = buildVisibleClauses().toMutableList()
        val baseClauses = minimalBaseClauses.toMutableList().apply {
            add("${MediaStore.MediaColumns.DISPLAY_NAME} NOT LIKE '.%'")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add("(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR (${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '%.thumbnails%' AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '%/.%' AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '.%'))")
            }
        }
        val baseArgs = mutableListOf<String>()
        if (!bucketName.isNullOrBlank()) {
            baseClauses += "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?"
            minimalBaseClauses += "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?"
            baseArgs += bucketName
        }

        fun runSliceQuery(
            extraClause: String,
            extraArg: String,
            queryOffset: Int,
            queryLimit: Int,
        ): List<QuickBeamItem> {
            val selArgs = (baseArgs + extraArg).toTypedArray()
            val useBundleQuery = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            val cursorResult = if (useBundleQuery) {
                fun buildArgs(clauses: List<String>): Bundle = Bundle().apply {
                    // MUST use QUERY_ARG_SQL_SORT_ORDER (NEVER multi-column QUERY_ARG_SORT_COLUMNS):
                    // AOSP createSqlSortClause() emits "date_added, _id DESC" -> SQLite reads date_added ASC!
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, buildMediaStoreSortOrder())
                    putInt(ContentResolver.QUERY_ARG_LIMIT, queryLimit)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, queryOffset)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, (clauses + extraClause).joinToString(" AND "))
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selArgs)
                }
                runCatching {
                    context.contentResolver.query(uri, projection, buildArgs(baseClauses), null)
                }.getOrElse {
                    runCatching {
                        context.contentResolver.query(uri, projection, buildArgs(minimalBaseClauses), null)
                    }.getOrNull()
                }
            } else {
                // API 26..29 fallback: classic 5-arg query with explicit DATE_ADDED DESC, _ID DESC + Kotlin offset/limit slicing
                val fullSel = (baseClauses + extraClause).joinToString(" AND ")
                val minSel = (minimalBaseClauses + extraClause).joinToString(" AND ")
                val sort = buildMediaStoreSortOrder()
                runCatching {
                    context.contentResolver.query(uri, projection, fullSel, selArgs, sort)
                }.getOrElse {
                    runCatching {
                        context.contentResolver.query(uri, projection, minSel, selArgs, sort)
                    }.getOrNull()
                }
            }

            val out = ArrayList<QuickBeamItem>(queryLimit.coerceAtMost(128))
            cursorResult?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val addedCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val relCol = cursor.getColumnIndex(pathColName)
                val durCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
                var skipped = 0
                val skipTarget = if (useBundleQuery) 0 else queryOffset
                while (cursor.moveToNext() && out.size < queryLimit) {
                    val id = cursor.getLong(idCol)
                    val defaultName = if (isVideo) "VID_$id.mp4" else "IMG_$id.jpg"
                    val name = (if (nameCol >= 0) cursor.getString(nameCol) else null)?.takeIf { it.isNotBlank() } ?: defaultName
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                    val relPath = if (relCol >= 0) cursor.getString(relCol).orEmpty() else ""
                    if (!isVisibleQuickBeamMedia(name, relPath, size, isTrashed = 0, isPending = 0)) continue
                    if (skipped < skipTarget) {
                        skipped++
                        continue
                    }
                    val defaultMime = if (isVideo) "video/mp4" else "image/jpeg"
                    val mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null)?.takeIf { it.isNotBlank() } ?: defaultMime
                    val bucket = if (bucketCol >= 0) cursor.getString(bucketCol)?.trim().orEmpty() else ""
                    val rawAdded = if (addedCol >= 0) cursor.getLong(addedCol) else 0L
                    val rawMod = if (modCol >= 0) cursor.getLong(modCol) else 0L
                    val dateAdded = normalizeMediaTimestampSec(rawAdded, nowSec)
                    val dateMod = normalizeMediaTimestampSec(rawMod, nowSec)
                    val durMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    val itemUri = Uri.withAppendedPath(uri, id.toString())
                    out += QuickBeamItem(
                        id = if (isVideo) "vid_$id" else "img_$id",
                        label = name,
                        subtitle = NetworkUtils.formatBytes(size),
                        kind = if (isVideo) "video" else "image",
                        uri = itemUri,
                        mime = mime,
                        sizeBytes = size,
                        bucketName = bucket,
                        mediaId = id,
                        dateAddedSec = dateAdded,
                        dateModifiedSec = dateMod,
                        durationMs = durMs,
                    )
                }
            }
            return out
        }

        // Primary query: genuine 10-digit POSIX second rows (never crowded out by 13-digit ms apps)
        val primary = runSliceQuery(
            extraClause = "${MediaStore.MediaColumns.DATE_ADDED} <= ?",
            extraArg = (nowSec + FUTURE_SKEW_GRACE_SEC).toString(),
            queryOffset = offset,
            queryLimit = limit,
        )
        if (offset != 0) return primary

        // Companion query: capture 13-digit ms date_added rows (e.g. MotionCam), normalize ms -> sec, and interleave cleanly
        val msRows = runSliceQuery(
            extraClause = "${MediaStore.MediaColumns.DATE_ADDED} > ?",
            extraArg = MILLIS_THRESHOLD.toString(),
            queryOffset = 0,
            queryLimit = MILLIS_COMPANION_LIMIT,
        )
        if (msRows.isEmpty()) return primary
        return mergeMillisSplitMedia(primary, msRows, limit)
    }

    data class PolledPeerState(
        val online: Boolean,
        val rttMs: Long?,
        val viaTailscale: Boolean,
        val updatedAt: Long = System.currentTimeMillis(),
    )

    companion object {
        const val GALLERY_PAGE_SIZE = 60
        private const val MILLIS_THRESHOLD = 10_000_000_000L
        private const val FUTURE_SKEW_GRACE_SEC = 300L
        private const val MILLIS_COMPANION_LIMIT = 60

        private fun mediaStorePathColumn(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.MediaColumns.RELATIVE_PATH
            } else {
                @Suppress("DEPRECATION")
                MediaStore.MediaColumns.DATA
            }

        private fun buildVisibleClauses(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
            if (sdkInt >= Build.VERSION_CODES.R) add("${MediaStore.MediaColumns.IS_TRASHED} = 0")
            if (sdkInt >= Build.VERSION_CODES.Q) add("${MediaStore.MediaColumns.IS_PENDING} = 0")
            add("${MediaStore.MediaColumns.SIZE} > 0")
        }

        private fun buildVisibleSelection(
            sdkInt: Int = Build.VERSION.SDK_INT,
            extraClauses: List<String> = emptyList(),
        ): String = (buildVisibleClauses(sdkInt) + extraClauses).joinToString(" AND ")

        /**
         * Explicit SQL ORDER BY for MediaStore queries.
         * NEVER pass >1 column to ContentResolver.QUERY_ARG_SORT_COLUMNS + QUERY_ARG_SORT_DIRECTION:
         * AOSP ContentResolver.createSqlSortClause() generates "date_added, _id DESC", which SQLite
         * evaluates as "date_added ASC, _id DESC" (returning the oldest files on the phone first).
         */
        fun buildMediaStoreSortOrder(): String = "date_added DESC, _id DESC"

        /**
         * Merges primary 10-digit POSIX second rows with normalized 13-digit ms companion rows
         * (e.g. MotionCam videos), deduplicating by id, sorting newest-first, and capping to limit.
         */
        fun mergeMillisSplitMedia(
            primarySecItems: List<QuickBeamItem>,
            millisNormalizedItems: List<QuickBeamItem>,
            limit: Int,
        ): List<QuickBeamItem> {
            val seen = HashSet<String>(primarySecItems.size + millisNormalizedItems.size)
            val combined = ArrayList<QuickBeamItem>(primarySecItems.size + millisNormalizedItems.size)
            for (item in primarySecItems) {
                if (seen.add(item.id)) combined += item
            }
            for (item in millisNormalizedItems) {
                if (seen.add(item.id)) combined += item
            }
            val sorted = sortQuickBeamMedia(combined)
            return if (limit > 0 && sorted.size > limit) sorted.take(limit) else sorted
        }

        /**
         * Normalizes raw MediaStore timestamp to POSIX seconds.
         * - Converts 13-digit millisecond values (> 10_000_000_000) to seconds.
         * - Demotes corrupt future timestamps (> nowSec + 300) or negatives to 0L so they
         *   NEVER jump ahead of genuine brand-new screenshots/photos.
         */
        fun normalizeMediaTimestampSec(raw: Long, nowSec: Long = System.currentTimeMillis() / 1000L): Long {
            if (raw <= 0L) return 0L
            val sec = if (raw > MILLIS_THRESHOLD) raw / 1000L else raw
            return if (sec > nowSec + FUTURE_SKEW_GRACE_SEC) 0L else sec
        }

        /**
         * Excludes trashed, pending, zero-byte, hidden dotfile, and .thumbnails entries.
         */
        fun isVisibleQuickBeamMedia(
            displayName: String?,
            relativePath: String?,
            sizeBytes: Long,
            isTrashed: Int = 0,
            isPending: Int = 0,
        ): Boolean {
            if (isTrashed != 0 || isPending != 0 || sizeBytes <= 0L) return false
            val name = displayName?.trim().orEmpty()
            if (name.startsWith(".")) return false
            val rel = relativePath?.trim()?.replace('\\', '/').orEmpty()
            if (rel.isNotEmpty()) {
                val lower = rel.lowercase(java.util.Locale.US)
                if (lower.contains(".thumbnails") || lower.startsWith(".") || lower.contains("/.")) {
                    return false
                }
            }
            return true
        }

        /**
         * Canonical newest-first media sort: DATE_ADDED DESC, numeric MediaStore _ID DESC.
         * Never tie-breaks by string id ("vid_" vs "img_").
         */
        fun sortQuickBeamMedia(items: List<QuickBeamItem>): List<QuickBeamItem> =
            items.sortedWith(
                compareByDescending<QuickBeamItem> { it.dateAddedSec }
                    .thenByDescending { it.mediaId },
            )

        /**
         * Online target devices ALWAYS sort before offline devices; activeTargetId wins ties among online peers.
         */
        fun sortQuickTargetDevices(
            devices: List<DeviceRecord>,
            activeTargetId: String? = null,
        ): List<DeviceRecord> = devices.sortedWith(
            compareByDescending<DeviceRecord> { it.online }
                .thenByDescending { activeTargetId != null && it.deviceId == activeTargetId }
                .thenBy { it.name.lowercase(java.util.Locale.US) },
        )

        fun aggregateAndSortAlbums(entries: List<Pair<String, Long>>): List<MediaAlbumBucket> {
            if (entries.isEmpty()) return emptyList()
            val counts = HashMap<String, Int>()
            val latest = HashMap<String, Long>()
            for ((rawName, modSec) in entries) {
                val name = rawName.trim()
                if (name.isEmpty()) continue
                counts[name] = (counts[name] ?: 0) + 1
                val prev = latest[name] ?: Long.MIN_VALUE
                if (modSec > prev) latest[name] = modSec
            }
            return counts.entries.map { (name, count) ->
                MediaAlbumBucket(
                    name = name,
                    count = count,
                    latestModifiedSec = latest[name] ?: 0L,
                )
            }.sortedWith(
                compareByDescending<MediaAlbumBucket> { it.latestModifiedSec }
                    .thenByDescending { it.count }
                    .thenBy { it.name.lowercase(java.util.Locale.US) },
            )
        }

        fun <T> paginateSlice(
            allItems: List<T>,
            offset: Int,
            pageSize: Int = GALLERY_PAGE_SIZE,
        ): Triple<List<T>, Int, Boolean> {
            val safeOffset = offset.coerceAtLeast(0)
            val safePage = pageSize.coerceAtLeast(1)
            if (safeOffset >= allItems.size) {
                return Triple(emptyList(), safeOffset, false)
            }
            val end = (safeOffset + safePage).coerceAtMost(allItems.size)
            val slice = allItems.subList(safeOffset, end)
            return Triple(slice, safeOffset + slice.size, end < allItems.size)
        }

        fun toggleMultiSelectOrder(currentOrder: List<String>, itemId: String): List<String> {
            if (itemId.isBlank()) return currentOrder
            return if (itemId in currentOrder) {
                currentOrder.filterNot { it == itemId }
            } else {
                currentOrder + itemId
            }
        }

        fun isStaleDuplicatePeer(
            candidate: PairedDeviceRecord,
            incoming: PairedDeviceRecord,
        ): Boolean {
            if (candidate.deviceId == incoming.deviceId) return false
            val inTs = incoming.tailscaleIp.trim()
            val candTs = candidate.tailscaleIp.trim()
            if (inTs.isNotEmpty() && candTs == inTs) return true
            val inName = incoming.name.trim()
            val candName = candidate.name.trim()
            val inLan = incoming.lanIp.trim()
            val candLan = candidate.lanIp.trim()
            return inName.isNotEmpty() &&
                inLan.isNotEmpty() &&
                incoming.httpPort > 0 &&
                candName.equals(inName, ignoreCase = true) &&
                candLan == inLan &&
                candidate.httpPort == incoming.httpPort
        }

        fun deduplicatePairedPeers(records: List<PairedDeviceRecord>): List<PairedDeviceRecord> {
            if (records.size <= 1) return records
            val ordered = records.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<PairedDeviceRecord>> { it.value.pairedAt }
                        .thenByDescending { it.index },
                )
                .map { it.value }
            val kept = ArrayList<PairedDeviceRecord>(ordered.size)
            for (rec in ordered) {
                val shadowed = kept.any { newer ->
                    newer.deviceId == rec.deviceId || isStaleDuplicatePeer(candidate = rec, incoming = newer)
                }
                if (!shadowed) {
                    kept.add(rec)
                }
            }
            return kept
        }

        fun upsertPairedPeers(
            existing: List<PairedDeviceRecord>,
            incoming: PairedDeviceRecord,
        ): List<PairedDeviceRecord> {
            val filtered = existing.filterNot { candidate ->
                candidate.deviceId == incoming.deviceId ||
                    isStaleDuplicatePeer(candidate = candidate, incoming = incoming)
            }
            return filtered + incoming
        }

        fun isMatchingPeerHealth(
            expectedDeviceId: String,
            health: HealthResponse?,
        ): Boolean =
            health != null &&
                health.ok &&
                expectedDeviceId.isNotBlank() &&
                health.deviceId == expectedDeviceId

        fun mergeSelfHealedPeer(
            existing: PairedDeviceRecord,
            updatedName: String? = null,
            updatedLanIp: String? = null,
            updatedTailscaleIp: String? = null,
        ): PairedDeviceRecord {
            val nextName = updatedName?.trim()?.takeIf { it.isNotBlank() } ?: existing.name
            val nextLan = updatedLanIp?.trim()
                ?.takeIf { it.isNotBlank() && NetworkUtils.isGenuineLanIp(it) }
                ?: existing.lanIp
            val nextTs = updatedTailscaleIp?.trim()
                ?.takeIf { it.isNotBlank() && NetworkUtils.isTailscaleIp(it) }
                ?: existing.tailscaleIp
            return existing.copy(
                name = nextName,
                lanIp = nextLan,
                tailscaleIp = nextTs,
            )
        }

        fun mergePeerStates(
            paired: List<PairedDeviceRecord>,
            polled: Map<String, PolledPeerState>,
            server: List<DeviceRecord>,
            discovered: List<DeviceRecord>,
        ): List<DeviceRecord> {
            val pairedIds = paired.mapTo(HashSet()) { it.deviceId }
            val merged = LinkedHashMap<String, DeviceRecord>()

            for (p in paired) {
                val poll = polled[p.deviceId]
                val route = when {
                    poll != null && poll.online -> if (poll.viaTailscale) {
                        ProtocolConstants.VIA_DIRECT_TAILSCALE
                    } else {
                        ProtocolConstants.VIA_DIRECT_LAN
                    }
                    else -> ""
                }
                merged[p.deviceId] = DeviceRecord(
                    deviceId = p.deviceId,
                    name = p.name,
                    kind = p.kind,
                    online = poll?.online == true,
                    paired = true,
                    lanIp = p.lanIp,
                    tailscaleIp = p.tailscaleIp,
                    httpPort = p.httpPort,
                    httpsPort = p.httpsPort,
                    certFingerprint = p.certFingerprint,
                    rttMs = if (poll?.online == true) poll.rttMs else null,
                    route = route,
                    lastSeen = if (poll?.online == true) poll.updatedAt else p.pairedAt,
                    accentColor = p.accentColor,
                )
            }

            for (srv in server) {
                val prev = merged[srv.deviceId]
                merged[srv.deviceId] = srv.copy(
                    paired = pairedIds.contains(srv.deviceId),
                    lanIp = srv.lanIp.ifBlank { prev?.lanIp.orEmpty() },
                    tailscaleIp = srv.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() },
                    httpsPort = prev?.httpsPort?.takeIf { it > 0 } ?: srv.httpsPort,
                    certFingerprint = prev?.certFingerprint?.takeIf { it.isNotBlank() } ?: srv.certFingerprint,
                    route = srv.route.ifBlank { prev?.route.orEmpty() },
                )
            }

            for (disc in discovered) {
                val prev = merged[disc.deviceId]
                merged[disc.deviceId] = disc.copy(
                    online = true,
                    paired = pairedIds.contains(disc.deviceId),
                    lanIp = disc.lanIp.ifBlank { prev?.lanIp.orEmpty() },
                    tailscaleIp = disc.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() },
                    httpsPort = prev?.httpsPort?.takeIf { it > 0 } ?: disc.httpsPort,
                    certFingerprint = prev?.certFingerprint?.takeIf { it.isNotBlank() } ?: disc.certFingerprint,
                    route = ProtocolConstants.VIA_DIRECT_LAN,
                )
            }

            return merged.values.toList()
        }

        fun sortPairedTargetDevices(
            devices: List<DeviceRecord>,
            localDeviceId: String,
        ): List<DeviceRecord> =
            devices.filter { it.deviceId != localDeviceId && it.paired }
                .sortedWith(
                    compareByDescending<DeviceRecord> { it.online }
                        .thenBy { it.name }
                )

        fun sortNearbyUnpairedDevices(
            devices: List<DeviceRecord>,
            localDeviceId: String,
        ): List<DeviceRecord> =
            devices.filter { it.deviceId != localDeviceId && !it.paired && it.online }
                .sortedBy { it.name }

        fun reduceBatchAnnounce(
            payload: BatchAnnouncePayload,
            via: String = ProtocolConstants.VIA_DIRECT_LAN,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState {
            val ordered = payload.items.sortedBy { it.index }.mapIndexed { idx, it ->
                IncomingBatchItemState(
                    index = it.index,
                    transferId = it.transferId,
                    filename = it.filename,
                    mime = it.mime,
                    kind = it.kind,
                    sizeBytes = it.sizeBytes.coerceAtLeast(0L),
                    thumbBase64 = NetworkUtils.stripBase64DataPrefix(it.thumbBase64),
                    status = if (idx == 0) BatchItemStatus.RECEIVING else BatchItemStatus.QUEUED,
                )
            }
            val resolvedTotalFiles = maxOf(payload.totalFiles, ordered.size, 1)
            val resolvedTotalBytes = maxOf(payload.totalBytes, ordered.sumOf { it.sizeBytes })
            return IncomingBatchState(
                batchId = payload.batchId,
                fromId = payload.fromId,
                fromName = payload.fromName.ifBlank { payload.fromId },
                totalFiles = resolvedTotalFiles,
                totalBytes = resolvedTotalBytes,
                items = ordered,
                activeIndex = 0,
                via = via,
                startedAt = nowMs,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchUploadStart(
            cur: IncomingBatchState?,
            batchId: String,
            index: Int,
            totalFiles: Int,
            totalBytes: Long,
            transferId: String,
            fromId: String,
            fromName: String,
            filename: String,
            mime: String,
            kind: String,
            sizeBytes: Long,
            via: String,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState {
            val safeTotal = maxOf(totalFiles, index + 1, 1)
            val base = if (cur != null && cur.batchId == batchId) {
                cur
            } else {
                val placeholders = (0 until safeTotal).map { i ->
                    IncomingBatchItemState(
                        index = i,
                        transferId = if (i == index) transferId else "$batchId-$i",
                        filename = if (i == index) filename else "File ${i + 1}",
                        mime = if (i == index) mime else "application/octet-stream",
                        kind = if (i == index) kind else "file",
                        sizeBytes = if (i == index) sizeBytes.coerceAtLeast(0L) else 0L,
                        status = if (i == index) BatchItemStatus.RECEIVING else BatchItemStatus.QUEUED,
                    )
                }
                IncomingBatchState(
                    batchId = batchId,
                    fromId = fromId,
                    fromName = fromName.ifBlank { fromId },
                    totalFiles = safeTotal,
                    totalBytes = maxOf(totalBytes, sizeBytes.coerceAtLeast(0L)),
                    items = placeholders,
                    activeIndex = index.coerceIn(0, safeTotal - 1),
                    via = via,
                    startedAt = nowMs,
                    updatedAt = nowMs,
                )
            }
            val list = base.items.toMutableList()
            while (list.size <= index) {
                val i = list.size
                list += IncomingBatchItemState(
                    index = i,
                    transferId = "$batchId-$i",
                    filename = "File ${i + 1}",
                    mime = "application/octet-stream",
                    kind = "file",
                    sizeBytes = 0L,
                    status = BatchItemStatus.QUEUED,
                )
            }
            val existing = list[index]
            if (existing.status == BatchItemStatus.QUEUED || existing.status == BatchItemStatus.RECEIVING) {
                list[index] = existing.copy(
                    transferId = transferId,
                    filename = filename.ifBlank { existing.filename },
                    mime = mime.ifBlank { existing.mime },
                    kind = kind.ifBlank { existing.kind },
                    sizeBytes = if (sizeBytes > 0L) sizeBytes else existing.sizeBytes,
                    status = BatchItemStatus.RECEIVING,
                )
            }
            val nextActive = if (base.items.getOrNull(base.activeIndex)?.status == BatchItemStatus.PEELING) {
                base.activeIndex
            } else {
                index.coerceIn(0, list.lastIndex)
            }
            val resolvedTotalBytes = maxOf(base.totalBytes, totalBytes, list.sumOf { it.sizeBytes })
            return base.copy(
                totalFiles = maxOf(base.totalFiles, safeTotal, list.size),
                totalBytes = resolvedTotalBytes,
                items = list,
                activeIndex = nextActive,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchItemProgress(
            cur: IncomingBatchState,
            index: Int,
            transferId: String,
            receivedBytes: Long,
            itemTotalBytes: Long,
            throughputMbps: Double,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState {
            val matchIdx = cur.items.indexOfFirst { it.transferId == transferId }.takeIf { it >= 0 }
                ?: index.takeIf { it in cur.items.indices }
                ?: return cur
            val list = cur.items.toMutableList()
            val item = list[matchIdx]
            if (item.status == BatchItemStatus.COMPLETE || item.status == BatchItemStatus.CANCELLED) return cur
            val totalForItem = if (itemTotalBytes > 0L) itemTotalBytes else item.sizeBytes
            val safeReceived = receivedBytes.coerceAtLeast(item.receivedBytes)
            val pct = if (totalForItem > 0L) ((safeReceived * 100L) / totalForItem).toInt().coerceIn(0, 99) else 50
            list[matchIdx] = item.copy(
                receivedBytes = safeReceived,
                sizeBytes = maxOf(item.sizeBytes, totalForItem),
                pct = pct,
                status = if (item.status == BatchItemStatus.PEELING) BatchItemStatus.PEELING else BatchItemStatus.RECEIVING,
            )
            val aggReceived = list.sumOf { it.receivedBytes }
            val aggTotal = maxOf(cur.totalBytes, list.sumOf { it.sizeBytes }, aggReceived)
            return cur.copy(
                items = list,
                receivedBytes = aggReceived,
                totalBytes = aggTotal,
                throughputMbps = throughputMbps,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchItemPeeling(
            cur: IncomingBatchState,
            index: Int,
            transferId: String,
            savedPath: String?,
            saveDir: String?,
            savedFolder: String?,
            writtenBytes: Long,
            ok: Boolean,
            error: String? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState {
            val matchIdx = cur.items.indexOfFirst { it.transferId == transferId }.takeIf { it >= 0 }
                ?: index.takeIf { it in cur.items.indices }
                ?: return cur
            val list = cur.items.toMutableList()
            val item = list[matchIdx]
            val finalSize = maxOf(item.sizeBytes, writtenBytes)
            list[matchIdx] = item.copy(
                receivedBytes = if (ok) finalSize else writtenBytes.coerceAtLeast(item.receivedBytes),
                sizeBytes = finalSize,
                pct = if (ok) 100 else item.pct,
                savedPath = savedPath ?: item.savedPath,
                savedFolder = savedFolder ?: item.savedFolder,
                status = if (ok) BatchItemStatus.PEELING else BatchItemStatus.ERROR,
                error = error,
            )
            val aggReceived = list.sumOf { it.receivedBytes }
            val aggTotal = maxOf(cur.totalBytes, list.sumOf { it.sizeBytes }, aggReceived)
            val completed = list.count { it.status == BatchItemStatus.COMPLETE || it.status == BatchItemStatus.PEELING }
            val failed = list.count { it.status == BatchItemStatus.ERROR }
            val allTerminalNoPeel = list.none {
                it.status == BatchItemStatus.QUEUED || it.status == BatchItemStatus.RECEIVING || it.status == BatchItemStatus.PEELING
            }
            return cur.copy(
                items = list,
                receivedBytes = aggReceived,
                totalBytes = aggTotal,
                completedCount = completed,
                failedCount = failed,
                saveDir = cur.saveDir ?: saveDir,
                primarySavedPath = cur.primarySavedPath ?: savedPath,
                finished = cur.finished || allTerminalNoPeel,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchItemPeelDone(
            cur: IncomingBatchState,
            index: Int,
            transferId: String,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState {
            val matchIdx = cur.items.indexOfFirst { it.transferId == transferId }.takeIf { it >= 0 }
                ?: index.takeIf { it in cur.items.indices }
                ?: return cur
            val list = cur.items.toMutableList()
            val item = list[matchIdx]
            if (item.status == BatchItemStatus.PEELING) {
                list[matchIdx] = item.copy(status = BatchItemStatus.COMPLETE, pct = 100)
            }
            val nextIdx = list.indexOfFirst {
                it.status == BatchItemStatus.PEELING ||
                    it.status == BatchItemStatus.RECEIVING ||
                    it.status == BatchItemStatus.QUEUED
            }
            val done = nextIdx < 0
            val completed = list.count { it.status == BatchItemStatus.COMPLETE || it.status == BatchItemStatus.PEELING }
            val failed = list.count { it.status == BatchItemStatus.ERROR }
            return cur.copy(
                items = list,
                activeIndex = if (done) (list.lastIndex).coerceAtLeast(0) else nextIdx,
                completedCount = completed,
                failedCount = failed,
                finished = done,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchCancel(
            cur: IncomingBatchState,
            reason: String? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState? {
            val list = cur.items.map { item ->
                when (item.status) {
                    BatchItemStatus.PEELING -> item.copy(status = BatchItemStatus.COMPLETE, pct = 100)
                    BatchItemStatus.QUEUED, BatchItemStatus.RECEIVING -> item.copy(
                        status = BatchItemStatus.CANCELLED,
                        error = reason ?: "Cancelled by sender",
                    )
                    else -> item
                }
            }
            val savedCount = list.count { it.status == BatchItemStatus.COMPLETE }
            if (savedCount == 0) return null
            val failedCount = list.count { it.status == BatchItemStatus.ERROR }
            return cur.copy(
                items = list,
                completedCount = savedCount,
                failedCount = failedCount,
                cancelled = true,
                finished = true,
                updatedAt = nowMs,
            )
        }

        fun reduceBatchSkipItem(
            cur: IncomingBatchState,
            transferId: String,
            reason: String? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): IncomingBatchState? {
            val matchIdx = cur.items.indexOfFirst { it.transferId == transferId }.takeIf { it >= 0 }
                ?: cur.activeIndex.takeIf { it in cur.items.indices }
                ?: return cur
            val list = cur.items.toMutableList()
            val item = list[matchIdx]
            if (item.status == BatchItemStatus.COMPLETE) return cur
            list[matchIdx] = item.copy(
                receivedBytes = 0L,
                pct = 0,
                status = BatchItemStatus.CANCELLED,
                error = reason ?: "Skipped",
            )
            val nextIdx = list.indexOfFirst {
                it.status == BatchItemStatus.PEELING ||
                    it.status == BatchItemStatus.RECEIVING ||
                    it.status == BatchItemStatus.QUEUED
            }
            val completed = list.count { it.status == BatchItemStatus.COMPLETE || it.status == BatchItemStatus.PEELING }
            val failed = list.count { it.status == BatchItemStatus.ERROR }
            val aggReceived = list.sumOf { it.receivedBytes }
            val remainingBytes = list.filter { it.status != BatchItemStatus.CANCELLED }.sumOf { it.sizeBytes }
            val aggTotal = maxOf(remainingBytes, aggReceived)

            if (nextIdx < 0) {
                if (completed == 0) return null
                return cur.copy(
                    items = list,
                    receivedBytes = aggReceived,
                    totalBytes = aggTotal,
                    completedCount = completed,
                    failedCount = failed,
                    cancelled = true,
                    finished = true,
                    updatedAt = nowMs,
                )
            }
            if (list[nextIdx].status == BatchItemStatus.QUEUED) {
                list[nextIdx] = list[nextIdx].copy(status = BatchItemStatus.RECEIVING)
            }
            return cur.copy(
                items = list,
                activeIndex = nextIdx,
                receivedBytes = aggReceived,
                totalBytes = aggTotal,
                completedCount = completed,
                failedCount = failed,
                updatedAt = nowMs,
            )
        }
    }
}
