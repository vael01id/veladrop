package com.veladrop.app.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object ProtocolConstants {
    const val HEADER_TOKEN = "X-Vela-Token"
    const val HEADER_TRANSFER_ID = "X-Vela-Transfer-Id"
    const val HEADER_FILENAME = "X-Vela-Filename"
    const val HEADER_FILE_NAME = "X-Vela-File-Name"
    const val HEADER_REL_PATH = "X-Vela-Rel-Path"
    const val HEADER_SENDER_ID = "X-Vela-Sender"
    const val HEADER_SENDER_ID_ALIAS = "X-Vela-Sender-Id"
    const val HEADER_TARGET_ID = "X-Vela-Target"
    const val HEADER_MIME = "X-Vela-Mime"
    const val HEADER_MIME_TYPE = "X-Vela-Mime-Type"
    const val HEADER_CLIP_HASH = "X-Vela-Clip-Hash"
    const val HEADER_BATCH_ID = "X-Vela-Batch-Id"
    const val HEADER_BATCH_INDEX = "X-Vela-Batch-Index"
    const val HEADER_BATCH_TOTAL = "X-Vela-Batch-Total"
    const val HEADER_BATCH_TOTAL_BYTES = "X-Vela-Batch-Total-Bytes"
    const val HEADER_TOTAL_SIZE = "X-Vela-Total-Size"
    const val HEADER_CHUNK_OFFSET = "X-Vela-Chunk-Offset"
    const val HEADER_CHUNK_LENGTH = "X-Vela-Chunk-Length"
    const val HEADER_CHUNK_SHA256 = "X-Vela-Chunk-Sha256"
    const val HEADER_RECEIVED_BYTES = "X-Vela-Received-Bytes"
    const val HEADER_DROP_TOKEN = "X-Vela-Drop-Token"
    const val HEADER_DROP_SESSION = "X-Vela-Drop-Session"
    const val HEADER_CAPTURE_MODE = "X-Vela-Capture-Mode"
    const val HEADER_CAPTURE_REQUEST_ID = "X-Vela-Request-Id"

    const val HTTPS_PORT_OFFSET = 10
    const val CHUNK_THRESHOLD_BYTES = 25L * 1024L * 1024L
    const val CHUNK_SIZE_BYTES = 4 * 1024 * 1024
    const val GUEST_MODE_DURATION_MS = 10L * 60L * 1000L

    const val PATH_WS = "/ws/beam"
    const val PATH_HEALTH = "/health"
    const val PATH_AUTH_CERT = "/auth/cert"
    const val PATH_DROP = "/drop"
    const val PATH_DROP_AUTH = "/drop/auth"
    const val PATH_DROP_FILES = "/drop/files"
    const val PATH_DROP_DOWNLOAD = "/drop/download"
    const val PATH_DROP_DOWNLOAD_ALL = "/drop/download-all"
    const val PATH_DROP_UPLOAD = "/drop/upload"
    const val PATH_DROP_CLIPBOARD = "/drop/clipboard"
    const val PATH_GUEST_REQUEST = "/guest/request"
    const val PATH_PEER_UPLOAD = "/beam/upload"
    const val PATH_UPLOAD_STATUS = "/beam/upload-status"
    const val PATH_UPLOAD_CHUNK = "/beam/upload-chunk"
    const val PATH_BEAM_CANCEL = "/beam/cancel"
    const val PATH_PEER_CLIPBOARD = "/beam/clipboard"
    const val PATH_CLIPBOARD_SYNC = "/clipboard/sync"
    const val PATH_PEER_CLIPBOARD_IMAGE = "/beam/clipboard-image"
    const val PATH_CLIPBOARD_IMAGE = "/clipboard/image"
    const val PATH_BATCH_ANNOUNCE = "/beam/batch-announce"
    const val PATH_BATCH_CANCEL = "/beam/batch-cancel"
    const val PATH_VAULT_UPLOAD = "/api/vault/upload"
    const val PATH_PAIR_REQUEST = "/pair/request"
    const val PATH_PAIR_RESPOND = "/pair/respond"
    const val PATH_PAIR_UNPAIR = "/pair/unpair"
    const val PATH_CONTINUITY_INPUT = "/continuity/input"
    const val PATH_CONTINUITY_NOTIFICATION = "/continuity/notification"
    const val PATH_CONTINUITY_NOTIFICATION_ACTION = "/continuity/notification/action"
    const val PATH_CONTINUITY_CAPTURE_REQUEST = "/continuity/capture/request"
    const val PATH_CONTINUITY_CAPTURE_UPLOAD = "/continuity/capture/upload"
    const val PATH_CONTINUITY_TAB = "/continuity/tab"
    const val PATH_CONTINUITY_ADB_HINT = "/continuity/adb-hint"
    const val PATH_CONTINUITY_ADB_DISCOVER = "/continuity/adb-discover"
    const val PATH_CONTINUITY_WEBCAM_REQUEST = "/continuity/webcam/request"
    const val PATH_CONTINUITY_WEBCAM_CONTROL = "/continuity/webcam/control"
    const val PATH_CONTINUITY_REMOTE_START = "/continuity/remote/start"
    const val PATH_CONTINUITY_REMOTE_STOP = "/continuity/remote/stop"
    const val PATH_CONTINUITY_REMOTE_STATUS = "/continuity/remote/status"

    const val DISCOVERY_UDP_PORT = 3105
    const val DISCOVERY_MULTICAST_ADDR = "239.255.42.99"

    const val BLE_COMPANY_ID = 0xFB01
    const val BLE_PAYLOAD_LEN = 18
    const val BLE_DEFAULT_TX_POWER: Byte = (-59).toByte()
    const val NFC_HCE_AID = "F056454C4144524F50"
    const val MAX_CLIPBOARD_IMAGE_BYTES = 12 * 1024 * 1024
    const val MAX_WEB_DROP_CLIPBOARD_BYTES = 64 * 1024

    const val VIA_DIRECT_LAN = "direct_lan"
    const val VIA_DIRECT_TAILSCALE = "direct_tailscale"
    const val VIA_HOMESERVER_VAULT = "homeserver_vault"

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

@Serializable
data class DeviceRecord(
    val deviceId: String,
    val name: String,
    val kind: String,
    val online: Boolean = false,
    val paired: Boolean = false,
    val alwaysOn: Boolean? = null,
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpPort: Int = 0,
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val guestMode: Boolean = false,
    val guestExpiresInSec: Int = 0,
    val rttMs: Long? = null,
    val route: String = "",
    val lastSeen: Long = 0L,
    val accentColor: String = "#0A59F7",
) {
    val isAlwaysOn: Boolean get() = alwaysOn == true
    val isReady: Boolean get() = online || isAlwaysOn
}

@Serializable
data class PairedDeviceRecord(
    val deviceId: String,
    val name: String,
    val kind: String,
    val sharedSecret: String,
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpPort: Int = 3102,
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val accentColor: String = "#0A59F7",
    val pairedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class DiscoveryBeacon(
    val type: String = "vela_beacon",
    val deviceId: String,
    val name: String,
    val kind: String,
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpPort: Int = 3103,
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val guestMode: Boolean = false,
    val guestExpiresInSec: Int = 0,
    val accentColor: String = "#0A59F7",
    val ts: Long = System.currentTimeMillis(),
)

@Serializable
data class PairRequestPayload(
    val requestId: String,
    val fromId: String,
    val fromName: String,
    val fromKind: String,
    val fromLanIp: String = "",
    val fromTailscaleIp: String = "",
    val fromHttpPort: Int = 3102,
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val fromHttpsPort: Int = 0,
    val fromCertFingerprint: String = "",
    val accentColor: String = "#0A59F7",
    val code: String,
    val secret: String,
    val nfcVerified: Boolean = false,
) {
    fun resolvedHttpsPort(): Int = httpsPort.takeIf { it > 0 } ?: fromHttpsPort.takeIf { it > 0 } ?: 0
    fun resolvedCertFingerprint(): String = certFingerprint.ifBlank { fromCertFingerprint }
}

@Serializable
data class PairRespondPayload(
    val requestId: String,
    val fromId: String,
    val fromName: String,
    val fromKind: String,
    val fromLanIp: String = "",
    val fromTailscaleIp: String = "",
    val fromHttpPort: Int = 3102,
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val fromHttpsPort: Int = 0,
    val fromCertFingerprint: String = "",
    val accentColor: String = "#0A59F7",
    val accepted: Boolean,
) {
    fun resolvedHttpsPort(): Int = httpsPort.takeIf { it > 0 } ?: fromHttpsPort.takeIf { it > 0 } ?: 0
    fun resolvedCertFingerprint(): String = certFingerprint.ifBlank { fromCertFingerprint }
}

@Serializable
data class PairUnpairPayload(
    val fromId: String,
)

data class PendingPairRequest(
    val requestId: String,
    val direction: String, // "incoming" | "outgoing"
    val peerId: String,
    val peerName: String,
    val peerKind: String,
    val peerLanIp: String,
    val peerTailscaleIp: String,
    val peerHttpPort: Int,
    val peerHttpsPort: Int = 0,
    val peerCertFingerprint: String = "",
    val accentColor: String,
    val code: String,
    val secret: String,
    val viaTailscale: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class WsEnvelopeType(
    val type: String = "",
)

@Serializable
data class WsHelloMessage(
    val type: String = "hello",
    val deviceId: String,
    val name: String,
    val kind: String = "phone",
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpPort: Int = 3103,
    val accentColor: String = "#0A59F7",
)

@Serializable
data class WsPingMessage(
    val type: String = "ping",
    val ts: Long,
    val rttMs: Long? = null,
)

@Serializable
data class WsPongMessage(
    val type: String = "pong",
    val ts: Long,
    val serverTs: Long = 0L,
)

@Serializable
data class WsDevicesMessage(
    val type: String = "devices",
    val devices: List<DeviceRecord> = emptyList(),
    val serverTs: Long = 0L,
)

@Serializable
data class WsBeamPrepareMessage(
    val type: String = "beam_prepare",
    val transferId: String,
    val fromId: String,
    val fromName: String,
    val toId: String,
    val kind: String,
    val filename: String,
    val mime: String,
    val sizeBytes: Long,
    val thumbBase64: String? = null,
    val textPreview: String? = null,
)

@Serializable
data class WsBeamProgressMessage(
    val type: String = "beam_progress",
    val transferId: String,
    val fromId: String,
    val toId: String,
    val sentBytes: Long,
    val totalBytes: Long,
    val pct: Int,
)

@Serializable
data class WsBeamCompleteMessage(
    val type: String = "beam_complete",
    val transferId: String,
    val fromId: String,
    val toId: String,
    val filename: String,
    val savedPath: String = "",
    val savedFolder: String? = null,
    val autoOpened: Boolean? = null,
    val via: String,
    val ok: Boolean,
    val error: String? = null,
)

@Serializable
data class WsBeamClipboardMessage(
    val type: String = "beam_clipboard",
    val transferId: String,
    val fromId: String,
    val fromName: String,
    val toId: String? = null,
    val text: String,
    val passive: Boolean? = null,
    val hash: String? = null,
)

@Serializable
data class UploadResponse(
    val ok: Boolean,
    val transferId: String = "",
    val filename: String = "",
    val savedPath: String = "",
    val savedFolder: String? = null,
    val autoOpened: Boolean? = null,
    val sizeBytes: Long = 0L,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val error: String? = null,
)

@Serializable
data class PeerClipboardRequest(
    val transferId: String = "",
    val fromId: String = "",
    val fromName: String = "",
    val text: String = "",
    val passive: Boolean? = null,
    val hash: String? = null,
)

@Serializable
data class PeerClipboardResponse(
    val ok: Boolean,
    val transferId: String = "",
    val error: String? = null,
)

@Serializable
data class HealthResponse(
    val ok: Boolean = true,
    @SerialName("deviceId") val deviceId: String = "",
    val name: String = "",
    val service: String = "vela-android",
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val guestMode: Boolean = false,
    val guestExpiresInSec: Int = 0,
)

@Serializable
data class GuestRequestPayload(
    val transferId: String,
    val fromDeviceId: String,
    val fromName: String,
    val fromPlatform: String = "android",
    val fileName: String,
    val fileSize: Long = 0L,
    val mimeType: String = "application/octet-stream",
)

@Serializable
data class GuestRequestResponse(
    val ok: Boolean,
    val accepted: Boolean = false,
    val guestToken: String = "",
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
    val error: String? = null,
)

@Serializable
data class AuthCertResponse(
    val ok: Boolean = true,
    val deviceId: String = "",
    val httpsPort: Int = 0,
    val certFingerprint: String = "",
)

@Serializable
data class UploadStatusResponse(
    val ok: Boolean = true,
    val transferId: String = "",
    val receivedBytes: Long = 0L,
    val totalSize: Long = 0L,
    val completed: Boolean = false,
    val error: String? = null,
)

@Serializable
data class UploadChunkResponse(
    val ok: Boolean = true,
    val transferId: String = "",
    val receivedBytes: Long = 0L,
    val totalSize: Long = 0L,
    val completed: Boolean = false,
    val filename: String = "",
    val savedPath: String = "",
    val savedFolder: String? = null,
    val autoOpened: Boolean? = null,
    val sizeBytes: Long = 0L,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val error: String? = null,
)

object BatchItemStatus {
    const val QUEUED = "queued"
    const val RECEIVING = "receiving"
    const val PEELING = "peeling"
    const val COMPLETE = "complete"
    const val ERROR = "error"
    const val CANCELLED = "cancelled"
}

@Serializable
data class BatchAnnounceItem(
    val index: Int,
    val transferId: String,
    val filename: String,
    val mime: String,
    val kind: String,
    val sizeBytes: Long,
    val thumbBase64: String? = null,
    val relPath: String? = null,
)

@Serializable
data class BatchAnnouncePayload(
    val batchId: String,
    val fromId: String,
    val fromName: String,
    val totalFiles: Int,
    val totalBytes: Long,
    val items: List<BatchAnnounceItem> = emptyList(),
)

@Serializable
data class BatchCancelPayload(
    val batchId: String = "",
    val fromId: String = "",
    val scope: String = "all", // "item" | "all"
    val transferId: String? = null,
    val reason: String? = null,
)

@Serializable
data class BatchAckResponse(
    val ok: Boolean = true,
    val batchId: String = "",
    val error: String? = null,
)

data class IncomingBatchItemState(
    val index: Int,
    val transferId: String,
    val filename: String,
    val mime: String,
    val kind: String,
    val sizeBytes: Long,
    val receivedBytes: Long = 0L,
    val pct: Int = 0,
    val thumbBase64: String? = null,
    val savedPath: String? = null,
    val savedFolder: String? = null,
    val status: String = BatchItemStatus.QUEUED,
    val error: String? = null,
)

data class IncomingBatchState(
    val batchId: String,
    val fromId: String,
    val fromName: String,
    val totalFiles: Int,
    val totalBytes: Long,
    val receivedBytes: Long = 0L,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val activeIndex: Int = 0,
    val throughputMbps: Double = 0.0,
    val items: List<IncomingBatchItemState> = emptyList(),
    val saveDir: String? = null,
    val primarySavedPath: String? = null,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val cancelled: Boolean = false,
    val finished: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val aggregatePct: Int
        get() = when {
            finished && !cancelled && failedCount < totalFiles -> 100
            totalBytes > 0L -> ((receivedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
            totalFiles > 0 -> ((completedCount * 100) / totalFiles).coerceIn(0, 100)
            else -> 0
        }
}

data class OutgoingBatchState(
    val batchId: String,
    val targetDeviceId: String,
    val targetName: String,
    val totalFiles: Int,
    val currentIndex: Int = 0,
    val completedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val failedFiles: Int = 0,
    val currentTransferId: String = "",
    val currentFilename: String = "",
    val sentBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val pct: Int = 0,
    val throughputMbps: Double = 0.0,
    val via: String = ProtocolConstants.VIA_DIRECT_LAN,
    val savedFolder: String? = null,
    val cancelled: Boolean = false,
    val completed: Boolean = false,
    val ok: Boolean = true,
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val shouldShowFloatingOverlay: Boolean
        get() = totalFiles > 1 || totalBytes >= 2L * 1024L * 1024L
}

@Serializable
data class ContinuityInputEvent(
    val kind: String,
    val dx: Int = 0,
    val dy: Int = 0,
    val button: String? = null,
    val action: String? = null,
    val text: String? = null,
    val key: String? = null,
    val mods: List<String> = emptyList(),
    val media: String? = null,
)

@Serializable
data class ContinuityInputPayload(
    val kind: String? = null,
    val dx: Int = 0,
    val dy: Int = 0,
    val button: String? = null,
    val action: String? = null,
    val text: String? = null,
    val key: String? = null,
    val mods: List<String> = emptyList(),
    val media: String? = null,
    val batch: List<ContinuityInputEvent> = emptyList(),
)

@Serializable
data class ContinuityAckResponse(
    val ok: Boolean = false,
    val applied: Int? = null,
    val error: String? = null,
)

@Serializable
data class MirroredNotificationPayload(
    val id: String = "",
    val key: String,
    val packageName: String = "",
    val appName: String = "",
    val title: String = "",
    val text: String = "",
    val timestamp: Long = 0L,
    val otpCode: String? = null,
    val canReply: Boolean = false,
    val replyHint: String? = null,
    val dismissed: Boolean = false,
)

@Serializable
data class NotificationActionPayload(
    val key: String,
    val action: String,
    val replyText: String? = null,
)

@Serializable
data class ContinuityCaptureRequestPayload(
    val requestId: String = "",
    val mode: String = "photo",
    val fromId: String = "",
    val fromName: String = "",
)

@Serializable
data class WebcamRequestPayload(
    val sessionId: String = "",
    val action: String = "start",
    val fromId: String = "",
    val fromName: String = "",
    val streamPort: Int = 0,
    val sessionToken: String = "",
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 60,
    val bitrateKbps: Int = 8000,
    val facing: String = "back",
    val rotation: Int = 0,
)

@Serializable
data class WebcamControlPayload(
    val action: String,
    val sessionId: String? = null,
    val facing: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fps: Int? = null,
    val rotation: Int? = null,
    val error: String? = null,
)

@Serializable
data class WebcamControlResponse(
    val ok: Boolean = false,
    val sessionId: String = "",
    val streamPort: Int = 0,
    val sessionToken: String = "",
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 60,
    val bitrateKbps: Int = 8000,
    val facing: String = "back",
    val error: String? = null,
)

@Serializable
data class RemoteMonitorInfo(
    val index: Int = 0,
    val name: String = "Display 1",
    val left: Int = 0,
    val top: Int = 0,
    val width: Int = 1920,
    val height: Int = 1080,
    val primary: Boolean = true,
)

@Serializable
data class RemoteDesktopStartRequest(
    val monitorIndex: Int? = null,
    val quality: String? = null,
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val fps: Int? = null,
)

@Serializable
data class RemoteDesktopStopRequest(
    val sessionId: String? = null,
)

@Serializable
data class RemoteDesktopStartResponse(
    val ok: Boolean = false,
    val sessionId: String = "",
    val streamPort: Int = 0,
    val sessionToken: String = "",
    val route: String = "lan",
    val quality: String = "auto",
    val monitorIndex: Int = 0,
    val monitors: List<RemoteMonitorInfo> = emptyList(),
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 30,
    val bitrateKbps: Int = 3000,
    val error: String? = null,
)
