package com.veladrop.app.net

import com.veladrop.app.protocol.ContinuityInputEvent
import com.veladrop.app.protocol.ContinuityInputPayload
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.MirroredNotificationPayload
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.RemoteDesktopStartRequest
import com.veladrop.app.protocol.RemoteDesktopStartResponse
import com.veladrop.app.protocol.RemoteDesktopStopRequest
import com.veladrop.app.protocol.WebcamControlPayload
import com.veladrop.app.protocol.WebcamControlResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight Continuity transport client built on top of Vela's existing pinned TLS peer pool.
 * Allocates zero background work when idle.
 */
class ContinuityClient(
    private val transferEngine: BeamTransferEngine,
) {
    private val json = ProtocolConstants.json

    suspend fun sendInputEvent(target: DeviceRecord, event: ContinuityInputEvent): Result<Unit> {
        val body = json.encodeToString(ContinuityInputPayload(batch = listOf(event)))
        return transferEngine.postAuthenticatedJson(target, ProtocolConstants.PATH_CONTINUITY_INPUT, body)
            .map { Unit }
    }

    suspend fun sendInputBatch(target: DeviceRecord, events: List<ContinuityInputEvent>): Result<Unit> {
        if (events.isEmpty()) return Result.success(Unit)
        val body = json.encodeToString(ContinuityInputPayload(batch = events.take(32)))
        return transferEngine.postAuthenticatedJson(target, ProtocolConstants.PATH_CONTINUITY_INPUT, body)
            .map { Unit }
    }

    suspend fun sendMirroredNotification(
        target: DeviceRecord,
        payload: MirroredNotificationPayload,
    ): Result<Unit> {
        val body = json.encodeToString(payload)
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_NOTIFICATION,
            body,
        ).map { Unit }
    }

    suspend fun uploadContinuityCapture(
        target: DeviceRecord,
        mode: String,
        filename: String,
        mime: String,
        bytes: ByteArray,
        requestId: String = "",
    ): Result<Unit> {
        val headers = buildMap {
            put(ProtocolConstants.HEADER_CAPTURE_MODE, mode)
            put(ProtocolConstants.HEADER_FILENAME, filename)
            put(ProtocolConstants.HEADER_MIME, mime)
            if (requestId.isNotBlank()) {
                put(ProtocolConstants.HEADER_CAPTURE_REQUEST_ID, requestId)
            }
        }
        return transferEngine.postAuthenticatedBinary(
            target = target,
            path = ProtocolConstants.PATH_CONTINUITY_CAPTURE_UPLOAD,
            bytes = bytes,
            mime = mime,
            extraHeaders = headers,
        ).map { Unit }
    }

    suspend fun sendTabHandoff(
        target: DeviceRecord,
        rawUrl: String,
        title: String = "",
        browser: String = "Android",
    ): Result<Unit> {
        val (cleanUrl, host) = TabHandoffHelper.sanitizeUrl(rawUrl)
            ?: return Result.failure(IllegalArgumentException("Only http:// and https:// URLs are supported"))
        val payload = TabHandoffPayload(
            url = cleanUrl,
            title = TabHandoffHelper.sanitizeTitle(title, host),
            browser = TabHandoffHelper.sanitizeBrowser(browser),
            timestamp = System.currentTimeMillis(),
            cleared = false,
        )
        val body = json.encodeToString(payload)
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_TAB,
            body,
        ).map { Unit }
    }

    suspend fun sendWirelessAdbHint(
        target: DeviceRecord,
        ip: String = "",
        port: Int = 0,
        fromId: String = "",
        serviceKind: String = "connect",
        instanceName: String = "",
    ): Result<Unit> {
        val body = json.encodeToString(
            WirelessAdbHintPayload(
                ip = ip,
                port = port,
                fromId = fromId,
                serviceKind = serviceKind,
                instanceName = instanceName,
            ),
        )
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_ADB_HINT,
            body,
        ).map { Unit }
    }

    suspend fun startWebcamSession(
        target: DeviceRecord,
        facing: String = "back",
        width: Int = 1280,
        height: Int = 720,
        fps: Int = 30,
    ): Result<WebcamControlResponse> {
        val body = json.encodeToString(
            WebcamControlPayload(
                action = "start",
                facing = facing,
                width = width,
                height = height,
                fps = fps,
            ),
        )
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_WEBCAM_CONTROL,
            body,
        ).mapCatching { respBody ->
            val parsed = json.decodeFromString<WebcamControlResponse>(respBody)
            if (!parsed.ok || parsed.streamPort <= 0 || parsed.sessionToken.isBlank()) {
                throw IllegalStateException(parsed.error ?: "PC declined virtual webcam start")
            }
            parsed
        }
    }

    suspend fun stopWebcamSession(target: DeviceRecord, sessionId: String? = null): Result<Unit> {
        val body = json.encodeToString(
            WebcamControlPayload(action = "stop", sessionId = sessionId),
        )
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_WEBCAM_CONTROL,
            body,
        ).map { Unit }
    }

    suspend fun sendWebcamStatus(
        target: DeviceRecord,
        sessionId: String?,
        facing: String,
        width: Int,
        height: Int,
        fps: Int,
        rotation: Int,
        error: String? = null,
    ): Result<Unit> {
        val body = json.encodeToString(
            WebcamControlPayload(
                action = "status",
                sessionId = sessionId,
                facing = facing,
                width = width,
                height = height,
                fps = fps,
                rotation = rotation,
                error = error,
            ),
        )
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_WEBCAM_CONTROL,
            body,
        ).map { Unit }
    }

    suspend fun startRemoteDesktop(
        target: DeviceRecord,
        monitorIndex: Int? = null,
        quality: String = "auto",
    ): Result<RemoteDesktopStartResponse> {
        val body = json.encodeToString(
            RemoteDesktopStartRequest(
                monitorIndex = monitorIndex,
                quality = quality,
            ),
        )
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_REMOTE_START,
            body,
        ).mapCatching { respBody ->
            val parsed = json.decodeFromString<RemoteDesktopStartResponse>(respBody)
            if (!parsed.ok || parsed.streamPort <= 0 || parsed.sessionToken.isBlank()) {
                throw IllegalStateException(parsed.error ?: "PC declined Remote Desktop session")
            }
            parsed
        }
    }

    suspend fun stopRemoteDesktop(target: DeviceRecord, sessionId: String? = null): Result<Unit> {
        val body = json.encodeToString(RemoteDesktopStopRequest(sessionId = sessionId))
        return transferEngine.postAuthenticatedJson(
            target,
            ProtocolConstants.PATH_CONTINUITY_REMOTE_STOP,
            body,
        ).map { Unit }
    }

    fun openTrackpadSession(
        target: DeviceRecord,
        onError: (String) -> Unit = {},
    ): TrackpadSession = TrackpadSession(this, target, onError)

    /**
     * Active trackpad coalescer: accumulates fractional move/scroll deltas and flushes over TLS
     * keep-alive every ~18ms only when non-zero deltas exist. Destroyed immediately on screen close.
     */
    class TrackpadSession(
        private val client: ContinuityClient,
        private val target: DeviceRecord,
        private val onError: (String) -> Unit,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingMoveX = AtomicInteger(0)
        private val pendingMoveY = AtomicInteger(0)
        private val pendingScrollX = AtomicInteger(0)
        private val pendingScrollY = AtomicInteger(0)
        private var flushJob: Job? = null

        init {
            flushJob = scope.launch {
                while (isActive) {
                    val mx = pendingMoveX.getAndSet(0)
                    val my = pendingMoveY.getAndSet(0)
                    val sx = pendingScrollX.getAndSet(0)
                    val sy = pendingScrollY.getAndSet(0)
                    if (mx != 0 || my != 0 || sx != 0 || sy != 0) {
                        val batch = ArrayList<ContinuityInputEvent>(2)
                        if (mx != 0 || my != 0) {
                            batch += ContinuityInputEvent(kind = "move", dx = mx, dy = my)
                        }
                        if (sx != 0 || sy != 0) {
                            batch += ContinuityInputEvent(kind = "scroll", dx = sx, dy = sy)
                        }
                        client.sendInputBatch(target, batch).onFailure { err ->
                            onError(err.message ?: "Connection failed")
                        }
                    }
                    delay(18L)
                }
            }
        }

        fun enqueueMove(dx: Int, dy: Int) {
            if (dx != 0) pendingMoveX.addAndGet(dx)
            if (dy != 0) pendingMoveY.addAndGet(dy)
        }

        fun enqueueScroll(dx: Int, dy: Int) {
            if (dx != 0) pendingScrollX.addAndGet(dx)
            if (dy != 0) pendingScrollY.addAndGet(dy)
        }

        fun sendImmediate(event: ContinuityInputEvent) {
            scope.launch {
                client.sendInputEvent(target, event).onFailure { err ->
                    onError(err.message ?: "Input failed")
                }
            }
        }

        fun close() {
            flushJob?.cancel()
            flushJob = null
            scope.cancel()
        }
    }
}
