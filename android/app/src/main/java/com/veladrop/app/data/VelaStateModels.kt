package com.veladrop.app.data

import android.net.Uri
import com.veladrop.app.net.ReleaseInfo
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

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

enum class UpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    ERROR,
}

data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val autoCheckEnabled: Boolean = true,
    val currentVersion: String = "",
    val availableRelease: ReleaseInfo? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val downloadPct: Int = 0,
    val verifiedApkPath: String? = null,
    val verifiedSha256: String? = null,
    val statusMessage: String? = null,
    val dismissedVersion: String = "",
    val lastCheckedAtMs: Long = 0L,
    val needsInstallPermissionHint: Boolean = false,
) {
    val isBannerVisible: Boolean
        get() {
            val release = availableRelease ?: return false
            val versionKey = release.version.ifBlank { release.tagName }
            if (dismissedVersion == versionKey &&
                (phase == UpdatePhase.AVAILABLE || phase == UpdatePhase.ERROR)
            ) {
                return false
            }
            return phase == UpdatePhase.AVAILABLE ||
                phase == UpdatePhase.DOWNLOADING ||
                phase == UpdatePhase.VERIFYING ||
                phase == UpdatePhase.READY_TO_INSTALL ||
                phase == UpdatePhase.ERROR
        }
}
