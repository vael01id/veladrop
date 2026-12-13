package com.veladrop.app.net

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.EphemeralGuestGrant
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.protocol.AuthCertResponse
import com.veladrop.app.protocol.BatchAckResponse
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.BatchCancelPayload
import com.veladrop.app.protocol.GuestRequestPayload
import com.veladrop.app.protocol.GuestRequestResponse
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.PairRequestPayload
import com.veladrop.app.protocol.PairRespondPayload
import com.veladrop.app.protocol.PairUnpairPayload
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.PeerClipboardRequest
import com.veladrop.app.protocol.PeerClipboardResponse
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.UploadChunkResponse
import com.veladrop.app.protocol.UploadResponse
import com.veladrop.app.protocol.UploadStatusResponse
import com.veladrop.app.service.ClipboardSyncEchoGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class LocalHttpReceiver(
    private val context: Context,
    private val config: VelaConfig,
    private val repo: VelaRepository,
    private val tlsManager: VelaTlsManager,
    private val webDropManager: WebDropManager,
    private val scope: CoroutineScope,
    private val onClipboardText: (transferId: String, fromId: String, fromName: String, text: String, passive: Boolean, hash: String?) -> Unit,
    private val onClipboardImage: (fromId: String, fromName: String, file: File, mime: String, hash: String) -> Unit = { _, _, _, _, _ -> },
    private val onMediaReadyForGallery: (file: File?, contentUri: Uri?, mime: String) -> Unit,
    private val onFileReceivedForClipboard: (file: File?, mediaStoreUri: Uri?, mime: String, kind: String) -> Unit = { _, _, _, _ -> },
    private val onPairRequest: (PairRequestPayload, Boolean) -> Unit = { _, _ -> },
    private val onPairRespond: (PairRespondPayload) -> Unit = {},
    private val onPairUnpair: (fromId: String) -> Unit = {},
    private val onRemoteBatchCancel: (BatchCancelPayload) -> Boolean = { false },
    private val onGuestRequestPrompt: (PendingGuestRequest) -> Unit = {},
    private val onContinuityCaptureRequest: (fromId: String, fromName: String, requestId: String, mode: String) -> Unit = { _, _, _, _ -> },
    private val onContinuityWebcamRequest: (fromId: String, fromName: String, payload: com.veladrop.app.protocol.WebcamRequestPayload) -> Unit = { _, _, _ -> },
    private val onRemoteTabHandoff: (fromId: String, fromName: String, payload: TabHandoffPayload) -> Unit = { _, _, _ -> },
    private val onWirelessAdbDiscoverRequest: (fromId: String, mode: String, durationMs: Long) -> Unit = { _, _, _ -> },
) {
    private data class AuthResult(
        val authorized: Boolean,
        val peer: PairedDeviceRecord? = null,
        val senderId: String? = null,
        val guestGrant: EphemeralGuestGrant? = null,
        val guestToken: String? = null,
    )

    private data class ChunkSessionMeta(
        val transferId: String,
        val batchId: String?,
        val totalSize: Long,
        @Volatile var completed: Boolean = false,
        val lock: Any = Any(),
    )

    private val json = ProtocolConstants.json
    private val webDropHandler by lazy {
        WebDropRouteHandler(
            context = context,
            config = config,
            webDropManager = webDropManager,
            json = json,
            extractProvidedToken = ::extractProvidedToken,
            onWebDropUpload = { socket, headers, input, output ->
                handleUpload(
                    socket = socket,
                    headers = headers,
                    authenticatedSenderId = "web-drop",
                    senderNameOverride = "Web Drop",
                    input = input,
                    output = output,
                )
            },
            onWebDropClipboard = { transferId, text ->
                onClipboardText(transferId, "web-drop", "Web Drop", text, false, null)
            },
        )
    }
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var httpsServerSocket: SSLServerSocket? = null
    private var acceptJob: Job? = null
    private var httpsAcceptJob: Job? = null
    // Keyed by transferId -> (batchId or transferId, active client Socket) for 0ms instant abort
    private val activeIncomingSockets = ConcurrentHashMap<String, Pair<String, Socket>>()
    private val chunkSessions = ConcurrentHashMap<String, ChunkSessionMeta>()

    private fun partialDir(): File = File(context.cacheDir, "vela-partial").apply { mkdirs() }

    private fun partialFileFor(transferId: String): File {
        val safeId = transferId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unknown" }.take(96)
        return File(partialDir(), "$safeId.part")
    }

    private fun deletePartialFile(transferId: String) {
        chunkSessions.remove(transferId)
        runCatching { partialFileFor(transferId).delete() }
    }

    private fun pruneStalePartials() {
        val cutoff = System.currentTimeMillis() - PARTIAL_TTL_MS
        runCatching {
            partialDir().listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".part") && f.lastModified() < cutoff) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    fun abortIncomingTransfer(transferId: String) {
        // Record in abortedTransferIds BEFORE closing socket so IOException never revives a zombie error card!
        repo.markTransferAborted(transferId)
        activeIncomingSockets.remove(transferId)?.second?.let { sock ->
            runCatching { sock.close() }
        }
        deletePartialFile(transferId)
    }

    fun abortIncomingBatch(batchId: String) {
        val keys = activeIncomingSockets.entries
            .filter { it.value.first == batchId }
            .map { it.key }
            .toMutableSet()
        chunkSessions.entries
            .filter { it.value.batchId == batchId }
            .forEach { keys += it.key }
        for (k in keys) {
            repo.markTransferAborted(k)
        }
        for (k in keys) {
            activeIncomingSockets.remove(k)?.second?.let { sock ->
                runCatching { sock.close() }
            }
            deletePartialFile(k)
        }
    }

    fun start() {
        scope.launch(Dispatchers.IO) { pruneStalePartials() }
        if (acceptJob?.isActive != true) {
            acceptJob = scope.launch(Dispatchers.IO) {
                try {
                    val ss = ServerSocket()
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress("0.0.0.0", config.httpPort))
                    serverSocket = ss
                    repo.setLocalServerRunning(true)
                    Log.i(TAG, "HTTP listening on 0.0.0.0:${config.httpPort}")
                    while (isActive && !ss.isClosed) {
                        val client = try {
                            ss.accept()
                        } catch (_: Exception) {
                            break
                        }
                        scope.launch(Dispatchers.IO) {
                            runClientSafely(client) { s -> handleClient(s, isTls = false) }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "HTTP server bind error on :${config.httpPort}", e)
                } finally {
                    repo.setLocalServerRunning(false)
                }
            }
        }

        if (httpsAcceptJob?.isActive != true) {
            httpsAcceptJob = scope.launch(Dispatchers.IO) {
                try {
                    val sslSs = tlsManager.createServerSocket(config.httpsPort)
                    httpsServerSocket = sslSs
                    Log.i(TAG, "HTTPS/TLS listening on 0.0.0.0:${config.httpsPort} (fp=${tlsManager.certFingerprint.take(12)}…)")
                    while (isActive && !sslSs.isClosed) {
                        val client = try {
                            sslSs.accept()
                        } catch (_: Exception) {
                            break
                        }
                        scope.launch(Dispatchers.IO) {
                            runClientSafely(client) { s -> handleClient(s, isTls = true) }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "HTTPS server bind error on :${config.httpsPort}", e)
                }
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { httpsServerSocket?.close() }
        httpsServerSocket = null
        acceptJob?.cancel()
        acceptJob = null
        httpsAcceptJob?.cancel()
        httpsAcceptJob = null
        repo.setLocalServerRunning(false)
    }

    private fun extractProvidedToken(headers: Map<String, String>, query: String): String? {
        val auth = headers["authorization"]?.trim()
        if (!auth.isNullOrBlank() && auth.startsWith("Bearer ", ignoreCase = true)) {
            val bearer = auth.substring(7).trim()
            if (bearer.isNotBlank()) return bearer
        }
        return headers[ProtocolConstants.HEADER_TOKEN.lowercase(Locale.US)]?.takeIf { it.isNotBlank() }
            ?: parseQueryParam(query, "token")?.takeIf { it.isNotBlank() }
    }

    private fun resolveAuth(
        senderId: String?,
        providedToken: String?,
        transferId: String? = null,
    ): AuthResult {
        if (providedToken.isNullOrBlank()) return AuthResult(false)
        if (!senderId.isNullOrBlank()) {
            val peer = repo.getPairedPeer(senderId)
            if (peer != null && safeEqual(providedToken, peer.sharedSecret)) {
                return AuthResult(true, peer = peer, senderId = peer.deviceId)
            }
        }
        val matchedByToken = repo.findPairedByToken(providedToken)
        if (matchedByToken != null) {
            return AuthResult(true, peer = matchedByToken, senderId = matchedByToken.deviceId)
        }
        val guestGrant = repo.guestTokenStore.validateGuestToken(
            token = providedToken,
            transferId = transferId,
            consume = false,
        )
        if (guestGrant != null) {
            return AuthResult(
                authorized = true,
                peer = null,
                senderId = guestGrant.fromDeviceId,
                guestGrant = guestGrant,
                guestToken = providedToken,
            )
        }
        val globalToken = config.token
        if (globalToken.isNotBlank() && safeEqual(providedToken, globalToken)) {
            return AuthResult(true, peer = null, senderId = senderId)
        }
        return AuthResult(false)
    }

    private fun requiresTlsUpgrade(isTls: Boolean, auth: AuthResult): Boolean {
        if (isTls) return false
        if (auth.guestGrant != null) return true
        val peer = auth.peer ?: return false
        return peer.certFingerprint.isNotBlank() || peer.httpsPort > 0
    }

    private fun handleClient(socket: Socket, isTls: Boolean) {
        try {
            socket.use { s ->
                s.soTimeout = 30_000
                if (isTls && s is SSLSocket) {
                    runCatching { s.startHandshake() }.onFailure { err ->
                        Log.d(TAG, "TLS handshake failed from ${s.inetAddress?.hostAddress}: ${err.message}")
                        return
                    }
                }
                val input = BufferedInputStream(s.getInputStream(), 65_536)
                val output = s.getOutputStream()

                val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeJson(output, 400, "Bad Request", """{"ok":false,"error":"malformed request"}""")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val query = rawTarget.substringAfter('?', "")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase(Locale.US)
                    val v = line.substring(colon + 1).trim()
                    headers[k] = v
                }
            }

            if (method == "OPTIONS") {
                writeJson(output, 204, "No Content", "")
                return
            }

            if (method == "GET" && path == ProtocolConstants.PATH_HEALTH) {
                val h = HealthResponse(
                    ok = true,
                    deviceId = config.deviceId,
                    name = config.deviceName,
                    lanIp = NetworkUtils.detectLanIp(),
                    tailscaleIp = NetworkUtils.detectTailscaleIp(),
                    httpsPort = config.httpsPort,
                    certFingerprint = tlsManager.certFingerprint,
                    guestMode = repo.isGuestModeActive(),
                    guestExpiresInSec = repo.guestExpiresInSec(),
                )
                writeJson(output, 200, "OK", json.encodeToString(h))
                return
            }

            if (method == "GET" && (path == ProtocolConstants.PATH_DROP || path == "${ProtocolConstants.PATH_DROP}/")) {
                writeHtml(output, 200, "OK", webDropManager.renderDropHtml(config.deviceName))
                return
            }

            if (method == "GET" && path == ProtocolConstants.PATH_AUTH_CERT) {
                val senderId = headerAny(
                    headers,
                    ProtocolConstants.HEADER_SENDER_ID,
                    ProtocolConstants.HEADER_SENDER_ID_ALIAS,
                    "x-beam-sender-id",
                )
                val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
                if (!auth.authorized) {
                    writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"unauthorized"}""")
                    return
                }
                val certResp = AuthCertResponse(
                    ok = true,
                    deviceId = config.deviceId,
                    httpsPort = config.httpsPort,
                    certFingerprint = tlsManager.certFingerprint,
                )
                writeJson(output, 200, "OK", json.encodeToString(certResp))
                return
            }

            if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }

            val remoteIp = s.inetAddress?.hostAddress.orEmpty()
            when {
                method == "POST" && path == ProtocolConstants.PATH_DROP_AUTH -> {
                    webDropHandler.handleWebDropAuth(remoteIp, headers, input, output)
                    return
                }
                method == "GET" && path == ProtocolConstants.PATH_DROP_FILES -> {
                    webDropHandler.handleWebDropFiles(headers, query, output)
                    return
                }
                method == "GET" && path == ProtocolConstants.PATH_DROP_DOWNLOAD_ALL -> {
                    webDropHandler.handleWebDropDownloadAll(headers, query, output)
                    return
                }
                method == "GET" && path.startsWith("${ProtocolConstants.PATH_DROP_DOWNLOAD}/") -> {
                    val fileId = path.removePrefix("${ProtocolConstants.PATH_DROP_DOWNLOAD}/").substringBefore('/')
                    webDropHandler.handleWebDropDownload(fileId, headers, query, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_DROP_CLIPBOARD -> {
                    webDropHandler.handleWebDropClipboard(remoteIp, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_DROP_UPLOAD -> {
                    webDropHandler.handleWebDropUpload(s, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_GUEST_REQUEST -> {
                    handleGuestRequest(headers, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_PAIR_REQUEST -> {
                    handlePairRequest(remoteIp, headers, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_PAIR_RESPOND -> {
                    handlePairRespond(remoteIp, headers, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_PAIR_UNPAIR -> {
                    handlePairUnpair(headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_BATCH_ANNOUNCE -> {
                    handleBatchAnnounce(remoteIp, headers, query, input, output)
                    return
                }
                method == "POST" && (path == ProtocolConstants.PATH_BATCH_CANCEL || path == ProtocolConstants.PATH_BEAM_CANCEL) -> {
                    handleBatchCancel(headers, query, input, output)
                    return
                }
                (method == "GET" || method == "HEAD") && path == ProtocolConstants.PATH_UPLOAD_STATUS -> {
                    handleUploadStatus(isTls, method == "HEAD", headers, query, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_UPLOAD_CHUNK -> {
                    handleUploadChunk(s, isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_PEER_UPLOAD -> {
                    val senderId = headerAny(
                        headers,
                        ProtocolConstants.HEADER_SENDER_ID,
                        ProtocolConstants.HEADER_SENDER_ID_ALIAS,
                        "x-beam-sender-id",
                    )
                    val transferIdHeader = headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID, "x-beam-transfer-id")
                    val auth = resolveAuth(senderId, extractProvidedToken(headers, query), transferId = transferIdHeader)
                    if (!auth.authorized) {
                        writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
                        return
                    }
                    if (requiresTlsUpgrade(isTls, auth)) {
                        writeTlsRequired(output, config.httpsPort)
                        return
                    }
                    try {
                        handleUpload(
                            socket = s,
                            headers = headers,
                            authenticatedSenderId = auth.senderId,
                            senderNameOverride = auth.guestGrant?.fromName,
                            input = input,
                            output = output,
                        )
                    } finally {
                        auth.guestToken?.let { repo.guestTokenStore.consumeToken(it) }
                    }
                    return
                }
                method == "POST" && (path == ProtocolConstants.PATH_PEER_CLIPBOARD || path == ProtocolConstants.PATH_CLIPBOARD_SYNC) -> {
                    handleClipboard(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && (path == ProtocolConstants.PATH_PEER_CLIPBOARD_IMAGE || path == ProtocolConstants.PATH_CLIPBOARD_IMAGE) -> {
                    handleClipboardImage(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_CONTINUITY_NOTIFICATION_ACTION -> {
                    handleNotificationAction(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_CONTINUITY_CAPTURE_REQUEST -> {
                    handleContinuityCaptureRequest(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_CONTINUITY_WEBCAM_REQUEST -> {
                    handleContinuityWebcamRequest(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_CONTINUITY_TAB -> {
                    handleContinuityTab(isTls, headers, query, input, output)
                    return
                }
                method == "POST" && path == ProtocolConstants.PATH_CONTINUITY_ADB_DISCOVER -> {
                    handleWirelessAdbDiscoverRequest(isTls, headers, query, input, output)
                    return
                }
                else -> writeJson(output, 404, "Not Found", """{"ok":false,"error":"not found"}""")
            }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.d(TAG, "Client socket closed (${if (isTls) "TLS" else "HTTP"}): ${e.message}")
        }
    }

    private fun handleNotificationAction(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 16_384L)
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        )
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        val parsed = runCatching {
            json.decodeFromString<com.veladrop.app.protocol.NotificationActionPayload>(body)
        }.getOrNull()
        if (parsed == null || parsed.key.isBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid notification action"}""")
            return
        }
        val ok = when (parsed.action.lowercase()) {
            "reply" -> com.veladrop.app.service.VelaNotificationListenerService.replyByKey(
                context,
                parsed.key,
                parsed.replyText.orEmpty(),
            )
            "dismiss" -> com.veladrop.app.service.VelaNotificationListenerService.dismissByKey(parsed.key)
            else -> false
        }
        if (ok) {
            writeJson(output, 200, "OK", """{"ok":true}""")
        } else {
            writeJson(output, 409, "Conflict", """{"ok":false,"error":"notification no longer active or unavailable"}""")
        }
    }

    private fun handleContinuityCaptureRequest(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 8_192L)
        val parsed = runCatching {
            json.decodeFromString<com.veladrop.app.protocol.ContinuityCaptureRequestPayload>(body)
        }.getOrNull()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: parsed?.fromId?.takeIf { it.isNotBlank() }
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        val mode = parsed?.mode?.trim()?.lowercase()?.takeIf {
            it == "photo" || it == "document" || it == "sketch"
        } ?: "photo"
        val resolvedFromId = auth.senderId ?: parsed?.fromId.orEmpty()
        val resolvedFromName = auth.peer?.name ?: parsed?.fromName?.ifBlank { "PC" } ?: "PC"
        val reqId = parsed?.requestId.orEmpty()
        onContinuityCaptureRequest(resolvedFromId, resolvedFromName, reqId, mode)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handleContinuityWebcamRequest(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 8_192L)
        val parsed = runCatching {
            json.decodeFromString<com.veladrop.app.protocol.WebcamRequestPayload>(body)
        }.getOrNull()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: parsed?.fromId?.takeIf { it.isNotBlank() }
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        if (parsed == null) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid webcam request"}""")
            return
        }
        val resolvedFromId = auth.senderId ?: parsed.fromId
        val resolvedFromName = auth.peer?.name ?: parsed.fromName.ifBlank { "PC" }
        onContinuityWebcamRequest(resolvedFromId, resolvedFromName, parsed)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handleWirelessAdbDiscoverRequest(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 4_096L)
        val parsed = runCatching {
            json.decodeFromString<WirelessAdbDiscoverRequest>(body)
        }.getOrNull() ?: WirelessAdbDiscoverRequest()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: parsed.fromId.takeIf { it.isNotBlank() }
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        val resolvedFromId = auth.senderId ?: parsed.fromId
        val mode = parsed.mode.trim().lowercase().ifBlank { "both" }
        val durationMs = parsed.durationMs.coerceIn(0L, 95_000L)
        onWirelessAdbDiscoverRequest(resolvedFromId, mode, durationMs)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handleContinuityTab(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 16_384L)
        val parsed = runCatching {
            json.decodeFromString<TabHandoffPayload>(body)
        }.getOrNull()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        )
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        if (parsed == null) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid tab payload"}""")
            return
        }
        if (!parsed.cleared && TabHandoffHelper.sanitizeUrl(parsed.url) == null) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"only http(s) URLs supported"}""")
            return
        }
        val resolvedFromId = auth.senderId ?: auth.peer?.deviceId ?: "peer"
        val resolvedFromName = auth.peer?.name ?: "PC"
        onRemoteTabHandoff(resolvedFromId, resolvedFromName, parsed)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handleBatchAnnounce(
        remoteIp: String,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 512_000L)
        val parsed = runCatching { json.decodeFromString<BatchAnnouncePayload>(body) }.getOrNull()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: parsed?.fromId?.takeIf { it.isNotBlank() }
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (parsed == null || parsed.batchId.isBlank() || parsed.totalFiles <= 0) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid batch announce"}""")
            return
        }
        val via = if (NetworkUtils.isTailscaleIp(remoteIp)) {
            ProtocolConstants.VIA_DIRECT_TAILSCALE
        } else {
            ProtocolConstants.VIA_DIRECT_LAN
        }
        val resolvedName = parsed.fromName.ifBlank {
            senderId?.let { repo.findDevice(it)?.name } ?: senderId.orEmpty()
        }
        if (parsed.totalFiles > 1) {
            repo.startIncomingBatch(parsed.copy(fromName = resolvedName), via)
        }
        writeJson(output, 200, "OK", json.encodeToString(BatchAckResponse(ok = true, batchId = parsed.batchId)))
    }

    private fun handleBatchCancel(
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 16_384L)
        val parsed = runCatching { json.decodeFromString<BatchCancelPayload>(body) }.getOrNull()
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: parsed?.fromId?.takeIf { it.isNotBlank() }
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        val hasBatch = parsed != null && parsed.batchId.isNotBlank()
        val hasTransfer = parsed != null && !parsed.transferId.isNullOrBlank()
        if (parsed == null || (!hasBatch && !hasTransfer)) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid batch cancel"}""")
            return
        }
        // 2-Way dispatch: route to active outgoing sender (matches either batchId OR single transferId)
        onRemoteBatchCancel(parsed)

        // Also handle receiver side immediately (mark aborted BEFORE destroying socket!)
        val scopeMode = parsed.scope.lowercase(Locale.US).ifBlank { "all" }
        val tid = parsed.transferId?.takeIf { it.isNotBlank() }
        if (tid != null && (scopeMode == "item" || !hasBatch)) {
            if (hasBatch) {
                repo.markTransferAborted(tid)
                repo.skipIncomingBatchItem(parsed.batchId, tid, parsed.reason)
            } else {
                repo.cancelIncomingSingle(tid, parsed.reason?.takeIf { it.isNotBlank() } ?: "Cancelled")
            }
            abortIncomingTransfer(tid)
        } else if (hasBatch) {
            repo.cancelIncomingBatch(parsed.batchId, parsed.reason)
            abortIncomingBatch(parsed.batchId)
        }
        writeJson(output, 200, "OK", json.encodeToString(BatchAckResponse(ok = true, batchId = parsed.batchId.ifBlank { tid.orEmpty() })))
    }

    private fun handlePairRequest(
        remoteIp: String,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 65_536L)
        val parsed = runCatching { json.decodeFromString<PairRequestPayload>(body) }.getOrNull()
        if (parsed == null || parsed.requestId.isBlank() || parsed.fromId.isBlank() || parsed.secret.isBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid pair request"}""")
            return
        }
        val remoteIsTs = NetworkUtils.isTailscaleIp(remoteIp)
        val validRemote = remoteIp.takeIf { it.isNotBlank() && it != "0.0.0.0" }.orEmpty()
        val resolvedLanIp = parsed.fromLanIp
            .takeIf { it.isNotBlank() && it != "0.0.0.0" && !NetworkUtils.isTailscaleIp(it) }
            ?: if (!remoteIsTs) validRemote else ""
        val resolvedTsIp = parsed.fromTailscaleIp
            .takeIf { it.isNotBlank() && it != "0.0.0.0" }
            ?: if (remoteIsTs) validRemote else ""
        val normalized = parsed.copy(
            fromLanIp = resolvedLanIp,
            fromTailscaleIp = resolvedTsIp,
        )
        onPairRequest(normalized, remoteIsTs)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handlePairRespond(
        remoteIp: String,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 65_536L)
        val parsed = runCatching { json.decodeFromString<PairRespondPayload>(body) }.getOrNull()
        if (parsed == null || parsed.requestId.isBlank() || parsed.fromId.isBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid pair response"}""")
            return
        }
        val remoteIsTs = NetworkUtils.isTailscaleIp(remoteIp)
        val validRemote = remoteIp.takeIf { it.isNotBlank() && it != "0.0.0.0" }.orEmpty()
        val resolvedLanIp = parsed.fromLanIp
            .takeIf { it.isNotBlank() && it != "0.0.0.0" && !NetworkUtils.isTailscaleIp(it) }
            ?: if (!remoteIsTs) validRemote else ""
        val resolvedTsIp = parsed.fromTailscaleIp
            .takeIf { it.isNotBlank() && it != "0.0.0.0" }
            ?: if (remoteIsTs) validRemote else ""
        val normalized = parsed.copy(
            fromLanIp = resolvedLanIp,
            fromTailscaleIp = resolvedTsIp,
        )
        onPairRespond(normalized)
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handlePairUnpair(
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 16_384L)
        val parsed = runCatching { json.decodeFromString<PairUnpairPayload>(body) }.getOrNull()
        val senderId = parsed?.fromId?.takeIf { it.isNotBlank() }
            ?: headers[ProtocolConstants.HEADER_SENDER_ID.lowercase(Locale.US)]
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"unauthorized"}""")
            return
        }
        val resolvedSender = auth.senderId ?: senderId
        if (!resolvedSender.isNullOrBlank()) {
            onPairUnpair(resolvedSender)
        }
        writeJson(output, 200, "OK", """{"ok":true}""")
    }

    private fun handleUploadStatus(
        isTls: Boolean,
        headOnly: Boolean,
        headers: Map<String, String>,
        query: String,
        output: OutputStream,
    ) {
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        )
        val transferId = parseQueryParam(query, "transferId")
            ?: headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID)
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query), transferId = transferId)
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""", headOnly = headOnly)
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }
        if (transferId.isNullOrBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"missing transferId"}""", headOnly = headOnly)
            return
        }
        val meta = chunkSessions[transferId]
        val partFile = partialFileFor(transferId)
        val completed = meta?.completed == true
        val receivedBytes = when {
            completed -> meta?.totalSize ?: 0L
            partFile.exists() -> partFile.length().coerceAtLeast(0L)
            else -> 0L
        }
        val totalSize = meta?.totalSize ?: 0L
        val resp = UploadStatusResponse(
            ok = true,
            transferId = transferId,
            receivedBytes = receivedBytes,
            totalSize = totalSize,
            completed = completed,
        )
        writeJson(
            out = output,
            code = 200,
            reason = "OK",
            body = json.encodeToString(resp),
            extraHeaders = mapOf(ProtocolConstants.HEADER_RECEIVED_BYTES to receivedBytes.toString()),
            headOnly = headOnly,
        )
    }

    private fun handleUploadChunk(
        socket: Socket,
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val senderHeader = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        )
        val transferIdHdr = headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID, "x-beam-transfer-id")
        val auth = resolveAuth(senderHeader, extractProvidedToken(headers, query), transferId = transferIdHdr)
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }

        val transferId = headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID, "x-beam-transfer-id")
        if (transferId.isNullOrBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"missing transferId"}""")
            return
        }
        val rawRelPath = headerAny(headers, ProtocolConstants.HEADER_REL_PATH)
        val sanitizedRelPath = if (!rawRelPath.isNullOrBlank()) {
            NetworkUtils.sanitizeRelativePath(rawRelPath) ?: run {
                writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid_rel_path"}""")
                return
            }
        } else null
        val rawFilename = sanitizedRelPath?.fileName
            ?: headerAny(headers, ProtocolConstants.HEADER_FILE_NAME, ProtocolConstants.HEADER_FILENAME, "x-beam-filename")
            ?: "beam_${System.currentTimeMillis()}.bin"
        val senderId = auth.senderId ?: senderHeader ?: "peer"
        val mime = headerAny(headers, ProtocolConstants.HEADER_MIME_TYPE, ProtocolConstants.HEADER_MIME, "x-beam-mime")
            ?: NetworkUtils.guessMimeFromName(rawFilename)

        val totalSize = headerAny(headers, ProtocolConstants.HEADER_TOTAL_SIZE)?.toLongOrNull() ?: -1L
        val chunkOffset = headerAny(headers, ProtocolConstants.HEADER_CHUNK_OFFSET)?.toLongOrNull() ?: -1L
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val declaredChunkLen = headerAny(headers, ProtocolConstants.HEADER_CHUNK_LENGTH)?.toLongOrNull() ?: contentLength
        val expectedSha = headerAny(headers, ProtocolConstants.HEADER_CHUNK_SHA256)?.trim()?.lowercase(Locale.US).orEmpty()
        val isChunkedTe = headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true

        if (totalSize <= 0L || chunkOffset < 0L || chunkOffset > totalSize || (declaredChunkLen <= 0L && !isChunkedTe)) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid chunk headers"}""")
            return
        }

        val batchId = headerAny(headers, ProtocolConstants.HEADER_BATCH_ID)
        val batchIndex = headerAny(headers, ProtocolConstants.HEADER_BATCH_INDEX)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val batchTotal = headerAny(headers, ProtocolConstants.HEADER_BATCH_TOTAL)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val batchTotalBytes = headerAny(headers, ProtocolConstants.HEADER_BATCH_TOTAL_BYTES)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val isMultiFileBatch = !batchId.isNullOrBlank() && batchTotal > 1

        if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
            deletePartialFile(transferId)
            writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer skipped or batch cancelled"}""")
            return
        }

        val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
        val via = if (NetworkUtils.isTailscaleIp(remoteIp)) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN
        val senderName = auth.guestGrant?.fromName?.takeIf { it.isNotBlank() }
            ?: repo.findDevice(senderId)?.name
            ?: senderId
        val plan = NetworkUtils.planSmartDestination(config.dropDirPath, rawFilename, mime, config.sortByCategory, sanitizedRelPath)
        val kind = if (plan.isMedia) "image" else "file"

        val session = chunkSessions.computeIfAbsent(transferId) {
            ChunkSessionMeta(transferId = transferId, batchId = batchId, totalSize = totalSize)
        }

        synchronized(session.lock) {
            if (session.completed) {
                val doneResp = UploadChunkResponse(
                    ok = true,
                    transferId = transferId,
                    receivedBytes = totalSize,
                    totalSize = totalSize,
                    completed = true,
                    filename = plan.safeName,
                    sizeBytes = totalSize,
                    via = via,
                )
                writeJson(output, 200, "OK", json.encodeToString(doneResp))
                return
            }

            val partFile = partialFileFor(transferId)
            val currentPartSize = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
            if (chunkOffset != currentPartSize) {
                val mismatchResp = UploadChunkResponse(
                    ok = false,
                    transferId = transferId,
                    receivedBytes = currentPartSize,
                    totalSize = totalSize,
                    completed = false,
                    error = "offset_mismatch",
                )
                writeJson(output, 409, "Conflict", json.encodeToString(mismatchResp))
                return
            }

            if (isMultiFileBatch) {
                if (chunkOffset == 0L) {
                    repo.onIncomingBatchUploadStart(
                        batchId = batchId!!,
                        index = batchIndex,
                        totalFiles = batchTotal,
                        totalBytes = batchTotalBytes,
                        transferId = transferId,
                        fromId = senderId,
                        fromName = senderName,
                        filename = plan.safeName,
                        mime = mime,
                        kind = kind,
                        sizeBytes = totalSize,
                        via = via,
                    )
                }
            } else {
                val cur = repo.activeIncoming.value
                if (cur == null || cur.transferId != transferId) {
                    repo.showIncomingPrepare(
                        IncomingBeamState(
                            transferId = transferId,
                            fromId = senderId,
                            fromName = senderName,
                            kind = kind,
                            filename = plan.safeName,
                            mime = mime,
                            sizeBytes = totalSize,
                            sentBytes = currentPartSize,
                            pct = ((currentPartSize * 100L) / totalSize).toInt().coerceIn(0, 99),
                            savedFolder = plan.folderLabel,
                            via = via,
                        ),
                    )
                }
            }

            var writtenInChunk = 0L
            var lastReportMs = 0L
            val shaDigest = MessageDigest.getInstance("SHA-256")
            activeIncomingSockets[transferId] = (batchId ?: transferId) to socket
            try {
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.seek(chunkOffset)
                    val digestOut = object : OutputStream() {
                        override fun write(b: Int) {
                            val one = byteArrayOf(b.toByte())
                            raf.write(one)
                            shaDigest.update(one)
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (len <= 0) return
                            raf.write(b, off, len)
                            shaDigest.update(b, off, len)
                        }
                    }
                    val onBytes: (Long) -> Unit = { chunkProgress ->
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 60L) {
                            lastReportMs = now
                            val agg = (chunkOffset + chunkProgress).coerceAtMost(totalSize)
                            if (isMultiFileBatch) {
                                repo.updateIncomingBatchItemProgress(
                                    batchId = batchId!!,
                                    index = batchIndex,
                                    transferId = transferId,
                                    receivedBytes = agg,
                                    itemTotalBytes = totalSize,
                                )
                            } else {
                                val pct = ((agg * 100L) / totalSize).toInt().coerceIn(1, 99)
                                repo.updateIncomingProgress(transferId, agg, totalSize, pct)
                            }
                        }
                    }
                    writtenInChunk = if (isChunkedTe) {
                        copyChunked(input, digestOut, onBytes)
                    } else {
                        val expectedBytes = if (contentLength > 0L) contentLength else declaredChunkLen
                        copyFixed(input, digestOut, expectedBytes, onBytes)
                    }

                    val actualSha = shaDigest.digest().joinToString("") { "%02x".format(it) }
                    if (expectedSha.isNotBlank() && !safeEqual(actualSha, expectedSha)) {
                        raf.setLength(chunkOffset)
                        val badHashResp = UploadChunkResponse(
                            ok = false,
                            transferId = transferId,
                            receivedBytes = chunkOffset,
                            totalSize = totalSize,
                            completed = false,
                            error = "chunk_hash_mismatch",
                        )
                        writeJson(output, 422, "Unprocessable Entity", json.encodeToString(badHashResp))
                        return
                    }
                }

                if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
                    deletePartialFile(transferId)
                    runCatching { writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer skipped or batch cancelled"}""") }
                    return
                }

                val newSize = chunkOffset + writtenInChunk
                if (newSize < totalSize) {
                    if (isMultiFileBatch) {
                        repo.updateIncomingBatchItemProgress(batchId!!, batchIndex, transferId, newSize, totalSize)
                    } else {
                        val pct = ((newSize * 100L) / totalSize).toInt().coerceIn(1, 99)
                        repo.updateIncomingProgress(transferId, newSize, totalSize, pct)
                    }
                    val partialResp = UploadChunkResponse(
                        ok = true,
                        transferId = transferId,
                        receivedBytes = newSize,
                        totalSize = totalSize,
                        completed = false,
                    )
                    writeJson(output, 200, "OK", json.encodeToString(partialResp))
                    return
                }

                // Atomic finalization into Scoped Storage MediaStore (IS_PENDING 1 -> 0) and delete .part
                val saveTarget = NetworkUtils.openScopedSaveTarget(
                    context = context,
                    defaultDropDir = config.dropDirPath,
                    rawName = rawFilename,
                    mime = mime,
                    sortByCategory = config.sortByCategory,
                    relPath = sanitizedRelPath,
                )
                try {
                    saveTarget.openOutputStream().use { outStream ->
                        FileInputStream(partFile).use { fis ->
                            val buf = ByteArray(262_144)
                            while (true) {
                                val r = fis.read(buf)
                                if (r <= 0) break
                                outStream.write(buf, 0, r)
                            }
                        }
                        outStream.flush()
                    }
                } catch (commitErr: Exception) {
                    saveTarget.discard()
                    throw commitErr
                }

                val finalName = saveTarget.commit()
                val savedRef = saveTarget.savedRef
                runCatching { partFile.delete() }
                session.completed = true
                auth.guestToken?.let { repo.guestTokenStore.consumeToken(it) }
                val shouldAutoOpenGallery = !isMultiFileBatch && saveTarget.isMedia && config.autoOpenGallery && sanitizedRelPath?.relDir.isNullOrEmpty()

                if (isMultiFileBatch) {
                    repo.markIncomingBatchItemPeeling(
                        batchId = batchId!!,
                        index = batchIndex,
                        transferId = transferId,
                        savedPath = savedRef,
                        saveDir = saveTarget.saveDir,
                        savedFolder = saveTarget.folderLabel,
                        writtenBytes = newSize,
                        ok = true,
                    )
                    repo.addHistory(
                        TransferHistoryItem(
                            id = transferId,
                            direction = "in",
                            peerName = senderName,
                            filename = finalName,
                            kind = kind,
                            sizeBytes = newSize,
                            via = via,
                            savedPath = savedRef,
                            savedFolder = saveTarget.folderLabel,
                            autoOpened = false,
                            ok = true,
                        ),
                    )
                    scope.launch {
                        delay(160L)
                        repo.finalizeIncomingBatchItemPeel(batchId, batchIndex, transferId)
                    }
                } else {
                    repo.completeIncoming(
                        transferId = transferId,
                        filename = finalName,
                        savedPath = savedRef,
                        savedFolder = saveTarget.folderLabel,
                        autoOpened = shouldAutoOpenGallery,
                        via = via,
                        ok = true,
                        fromId = senderId,
                        fromName = senderName,
                        kind = kind,
                        sizeBytes = newSize,
                    )
                }

                notifyPostReceiveHooks(
                    saveTarget = saveTarget,
                    mime = mime,
                    kind = kind,
                    written = newSize,
                    isMultiFileBatch = isMultiFileBatch,
                    shouldAutoOpenGallery = shouldAutoOpenGallery,
                )

                val doneResp = UploadChunkResponse(
                    ok = true,
                    transferId = transferId,
                    receivedBytes = newSize,
                    totalSize = totalSize,
                    completed = true,
                    filename = finalName,
                    savedPath = savedRef,
                    savedFolder = saveTarget.folderLabel,
                    autoOpened = shouldAutoOpenGallery,
                    sizeBytes = newSize,
                    via = via,
                )
                writeJson(output, 200, "OK", json.encodeToString(doneResp))
                Log.i(TAG, "Chunked upload finalized: $finalName ($newSize B) via $via")
            } catch (e: Exception) {
                // Truncate incomplete chunk back to clean offset so next resume picks up cleanly
                runCatching {
                    if (partFile.exists() && partFile.length() > chunkOffset) {
                        RandomAccessFile(partFile, "rw").use { it.setLength(chunkOffset) }
                    }
                }
                if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
                    deletePartialFile(transferId)
                    runCatching { writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer aborted or cancelled"}""") }
                    return
                }
                val errResp = UploadChunkResponse(
                    ok = false,
                    transferId = transferId,
                    receivedBytes = chunkOffset,
                    totalSize = totalSize,
                    completed = false,
                    error = e.message ?: "Chunk write failed",
                )
                runCatching { writeJson(output, 500, "Internal Server Error", json.encodeToString(errResp)) }
            } finally {
                activeIncomingSockets.remove(transferId)
            }
        }
    }

    private fun notifyPostReceiveHooks(
        saveTarget: ScopedSaveTarget,
        mime: String,
        kind: String,
        written: Long,
        isMultiFileBatch: Boolean,
        shouldAutoOpenGallery: Boolean,
    ) {
        val openedFlag = AtomicBoolean(false)
        val clipCopiedFlag = AtomicBoolean(false)
        val isImageFile = mime.startsWith("image/")
        val isTextFile = !isMultiFileBatch && mime.startsWith("text/") && written in 1L..262_144L
        val readyUri = saveTarget.contentUri
        val fallbackFile = saveTarget.fallbackFile

        if (isTextFile && clipCopiedFlag.compareAndSet(false, true)) {
            onFileReceivedForClipboard(fallbackFile, readyUri, mime, kind)
        }

        if (readyUri != null) {
            if (!isMultiFileBatch && isImageFile && clipCopiedFlag.compareAndSet(false, true)) {
                onFileReceivedForClipboard(null, readyUri, mime, kind)
            }
            if (shouldAutoOpenGallery && openedFlag.compareAndSet(false, true)) {
                scope.launch {
                    delay(650L)
                    onMediaReadyForGallery(null, readyUri, mime)
                }
            }
        } else if (fallbackFile != null) {
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(fallbackFile.absolutePath), arrayOf(mime)) { _, uri ->
                    if (!isMultiFileBatch && isImageFile && clipCopiedFlag.compareAndSet(false, true)) {
                        onFileReceivedForClipboard(fallbackFile, uri, mime, kind)
                    }
                    if (shouldAutoOpenGallery && openedFlag.compareAndSet(false, true)) {
                        scope.launch {
                            delay(650L)
                            onMediaReadyForGallery(fallbackFile, uri, mime)
                        }
                    }
                }
            }
            if (!isMultiFileBatch && isImageFile) {
                scope.launch {
                    delay(450L)
                    if (clipCopiedFlag.compareAndSet(false, true)) {
                        onFileReceivedForClipboard(fallbackFile, null, mime, kind)
                    }
                }
            }
            if (shouldAutoOpenGallery) {
                scope.launch {
                    delay(1150L)
                    if (openedFlag.compareAndSet(false, true)) {
                        onMediaReadyForGallery(fallbackFile, null, mime)
                    }
                }
            }
        }
    }

    private fun handleGuestRequest(
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        if (!repo.isGuestModeActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"accepted":false,"error":"guest_mode_off"}""")
            return
        }
        val body = readBodyText(headers, input, 32_768L)
        val parsed = runCatching { json.decodeFromString<GuestRequestPayload>(body) }.getOrNull()
        if (parsed == null || parsed.transferId.isBlank() || parsed.fileName.isBlank()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"accepted":false,"error":"invalid_guest_request"}""")
            return
        }
        val req = PendingGuestRequest(
            transferId = parsed.transferId,
            fromDeviceId = parsed.fromDeviceId.ifBlank { "guest" },
            fromName = parsed.fromName.ifBlank { "Guest Device" }.take(48),
            fromPlatform = parsed.fromPlatform.ifBlank { "unknown" },
            fileName = NetworkUtils.sanitizeFilename(parsed.fileName),
            fileSize = parsed.fileSize.coerceAtLeast(0L),
            mimeType = parsed.mimeType.ifBlank { NetworkUtils.guessMimeFromName(parsed.fileName) },
        )
        repo.setPendingGuestRequest(req)
        onGuestRequestPrompt(req)

        val accepted = runBlocking {
            withTimeoutOrNull(45_000L) { req.decision.await() } ?: false
        }
        if (repo.pendingGuestRequest.value?.transferId == req.transferId) {
            repo.setPendingGuestRequest(null)
        }
        if (!accepted || !repo.isGuestModeActive()) {
            writeJson(output, 403, "Forbidden", json.encodeToString(GuestRequestResponse(ok = false, accepted = false, error = "guest_declined")))
            return
        }
        val guestToken = repo.guestTokenStore.mintSingleUseToken(
            transferId = req.transferId,
            fromDeviceId = req.fromDeviceId,
            fromName = req.fromName,
        )
        val resp = GuestRequestResponse(
            ok = true,
            accepted = true,
            guestToken = guestToken,
            httpsPort = config.httpsPort,
            certFingerprint = tlsManager.certFingerprint,
        )
        writeJson(output, 200, "OK", json.encodeToString(resp))
    }

    private fun handleUpload(
        socket: Socket,
        headers: Map<String, String>,
        authenticatedSenderId: String?,
        senderNameOverride: String? = null,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val transferId = headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID, "x-beam-transfer-id")
            ?: UUID.randomUUID().toString()
        val rawRelPath = headerAny(headers, ProtocolConstants.HEADER_REL_PATH)
        val sanitizedRelPath = if (!rawRelPath.isNullOrBlank()) {
            NetworkUtils.sanitizeRelativePath(rawRelPath) ?: run {
                writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid_rel_path"}""")
                return
            }
        } else null
        val rawFilename = sanitizedRelPath?.fileName
            ?: headerAny(headers, ProtocolConstants.HEADER_FILENAME, ProtocolConstants.HEADER_FILE_NAME, "x-beam-filename")
            ?: "beam_${System.currentTimeMillis()}.bin"
        val senderId = authenticatedSenderId ?: headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        ) ?: "peer"
        val mime = headerAny(headers, ProtocolConstants.HEADER_MIME, ProtocolConstants.HEADER_MIME_TYPE, "x-beam-mime")
            ?: NetworkUtils.guessMimeFromName(rawFilename)

        val batchId = headerAny(headers, ProtocolConstants.HEADER_BATCH_ID)
        val batchIndex = headerAny(headers, ProtocolConstants.HEADER_BATCH_INDEX)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val batchTotal = headerAny(headers, ProtocolConstants.HEADER_BATCH_TOTAL)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val batchTotalBytes = headerAny(headers, ProtocolConstants.HEADER_BATCH_TOTAL_BYTES)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val isMultiFileBatch = !batchId.isNullOrBlank() && batchTotal > 1

        if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
            runCatching {
                writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer skipped or batch cancelled"}""")
            }
            return
        }

        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val isChunked = headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true

        val remoteIp = socket.inetAddress?.hostAddress ?: ""
        val via = if (NetworkUtils.isTailscaleIp(remoteIp)) {
            ProtocolConstants.VIA_DIRECT_TAILSCALE
        } else {
            ProtocolConstants.VIA_DIRECT_LAN
        }

        val senderName = senderNameOverride?.takeIf { it.isNotBlank() }
            ?: repo.findDevice(senderId)?.name
            ?: senderId
        val saveTarget = NetworkUtils.openScopedSaveTarget(
            context = context,
            defaultDropDir = config.dropDirPath,
            rawName = rawFilename,
            mime = mime,
            sortByCategory = config.sortByCategory,
            relPath = sanitizedRelPath,
        )
        val kind = if (saveTarget.isMedia) "image" else "file"

        if (isMultiFileBatch) {
            repo.onIncomingBatchUploadStart(
                batchId = batchId!!,
                index = batchIndex,
                totalFiles = batchTotal,
                totalBytes = batchTotalBytes,
                transferId = transferId,
                fromId = senderId,
                fromName = senderName,
                filename = saveTarget.displayName,
                mime = mime,
                kind = kind,
                sizeBytes = if (contentLength > 0L) contentLength else 0L,
                via = via,
            )
        } else {
            val cur = repo.activeIncoming.value
            if (cur == null || cur.transferId != transferId) {
                repo.showIncomingPrepare(
                    IncomingBeamState(
                        transferId = transferId,
                        fromId = senderId,
                        fromName = senderName,
                        kind = kind,
                        filename = saveTarget.displayName,
                        mime = mime,
                        sizeBytes = if (contentLength > 0) contentLength else 0L,
                        savedFolder = saveTarget.folderLabel,
                        via = via,
                    )
                )
            }
        }

        var written = 0L
        var lastReportMs = 0L
        activeIncomingSockets[transferId] = (batchId ?: transferId) to socket
        try {
            saveTarget.openOutputStream().use { fos ->
                val onBytes: (Long) -> Unit = { total ->
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 60L) {
                        lastReportMs = now
                        if (isMultiFileBatch) {
                            repo.updateIncomingBatchItemProgress(
                                batchId = batchId!!,
                                index = batchIndex,
                                transferId = transferId,
                                receivedBytes = total,
                                itemTotalBytes = contentLength,
                            )
                        } else {
                            val pct = if (contentLength > 0) ((total * 100) / contentLength).toInt() else 50
                            repo.updateIncomingProgress(transferId, total, contentLength, pct)
                        }
                    }
                }
                written = if (isChunked) {
                    copyChunked(input, fos, onBytes)
                } else {
                    copyFixed(input, fos, contentLength, onBytes)
                }
                fos.flush()
            }

            if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
                saveTarget.discard()
                runCatching {
                    writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer skipped or batch cancelled"}""")
                }
                Log.i(TAG, "Discarded upload ${saveTarget.displayName} for aborted/cancelled transfer $transferId")
                return
            }

            val finalName = saveTarget.commit()
            val savedRef = saveTarget.savedRef
            val shouldAutoOpenGallery = !isMultiFileBatch && saveTarget.isMedia && config.autoOpenGallery && sanitizedRelPath?.relDir.isNullOrEmpty()

            if (isMultiFileBatch) {
                repo.markIncomingBatchItemPeeling(
                    batchId = batchId!!,
                    index = batchIndex,
                    transferId = transferId,
                    savedPath = savedRef,
                    saveDir = saveTarget.saveDir,
                    savedFolder = saveTarget.folderLabel,
                    writtenBytes = written,
                    ok = true,
                )
                repo.addHistory(
                    TransferHistoryItem(
                        id = transferId,
                        direction = "in",
                        peerName = senderName,
                        filename = finalName,
                        kind = kind,
                        sizeBytes = written,
                        via = via,
                        savedPath = savedRef,
                        savedFolder = saveTarget.folderLabel,
                        autoOpened = false,
                        ok = true,
                    )
                )
                scope.launch {
                    delay(160L)
                    repo.finalizeIncomingBatchItemPeel(batchId, batchIndex, transferId)
                }
            } else {
                repo.completeIncoming(
                    transferId = transferId,
                    filename = finalName,
                    savedPath = savedRef,
                    savedFolder = saveTarget.folderLabel,
                    autoOpened = shouldAutoOpenGallery,
                    via = via,
                    ok = true,
                    fromId = senderId,
                    fromName = senderName,
                    kind = kind,
                    sizeBytes = written,
                )
            }

            val openedFlag = AtomicBoolean(false)
            val clipCopiedFlag = AtomicBoolean(false)
            val isImageFile = mime.startsWith("image/")
            val isTextFile = !isMultiFileBatch && mime.startsWith("text/") && written in 1L..262_144L
            val readyUri = saveTarget.contentUri
            val fallbackFile = saveTarget.fallbackFile

            if (isTextFile && clipCopiedFlag.compareAndSet(false, true)) {
                onFileReceivedForClipboard(fallbackFile, readyUri, mime, kind)
            }

            if (readyUri != null) {
                if (!isMultiFileBatch && isImageFile && clipCopiedFlag.compareAndSet(false, true)) {
                    onFileReceivedForClipboard(null, readyUri, mime, kind)
                }
                if (shouldAutoOpenGallery && openedFlag.compareAndSet(false, true)) {
                    scope.launch {
                        delay(650L)
                        onMediaReadyForGallery(null, readyUri, mime)
                    }
                }
            } else if (fallbackFile != null) {
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(fallbackFile.absolutePath), arrayOf(mime)) { _, uri ->
                        if (!isMultiFileBatch && isImageFile && clipCopiedFlag.compareAndSet(false, true)) {
                            onFileReceivedForClipboard(fallbackFile, uri, mime, kind)
                        }
                        if (shouldAutoOpenGallery && openedFlag.compareAndSet(false, true)) {
                            scope.launch {
                                delay(650L)
                                onMediaReadyForGallery(fallbackFile, uri, mime)
                            }
                        }
                    }
                }
                if (!isMultiFileBatch && isImageFile) {
                    scope.launch {
                        delay(450L)
                        if (clipCopiedFlag.compareAndSet(false, true)) {
                            onFileReceivedForClipboard(fallbackFile, null, mime, kind)
                        }
                    }
                }
                if (shouldAutoOpenGallery) {
                    scope.launch {
                        delay(1150L)
                        if (openedFlag.compareAndSet(false, true)) {
                            onMediaReadyForGallery(fallbackFile, null, mime)
                        }
                    }
                }
            }

            val resp = UploadResponse(
                ok = true,
                transferId = transferId,
                filename = finalName,
                savedPath = savedRef,
                savedFolder = saveTarget.folderLabel,
                autoOpened = shouldAutoOpenGallery,
                sizeBytes = written,
                via = via,
            )
            writeJson(output, 200, "OK", json.encodeToString(resp))
            Log.i(TAG, "Received $finalName ($written B) via $via")
        } catch (e: Exception) {
            saveTarget.discard()
            if (repo.isTransferAborted(transferId) || repo.isTransferSkipped(transferId) || (isMultiFileBatch && repo.isIncomingBatchCancelled(batchId!!))) {
                Log.i(TAG, "Silently deleted partial upload ${saveTarget.displayName} ($written B) for aborted/cancelled transfer $transferId")
                runCatching {
                    writeJson(output, 409, "Conflict", """{"ok":false,"error":"transfer aborted or cancelled"}""")
                }
                return
            }
            if (isMultiFileBatch) {
                repo.markIncomingBatchItemPeeling(
                    batchId = batchId!!,
                    index = batchIndex,
                    transferId = transferId,
                    savedPath = null,
                    saveDir = saveTarget.saveDir,
                    savedFolder = saveTarget.folderLabel,
                    writtenBytes = written,
                    ok = false,
                    error = e.message ?: "Write failed",
                )
                repo.addHistory(
                    TransferHistoryItem(
                        id = transferId,
                        direction = "in",
                        peerName = senderName,
                        filename = saveTarget.displayName,
                        kind = kind,
                        sizeBytes = written,
                        via = via,
                        savedFolder = saveTarget.folderLabel,
                        ok = false,
                        error = e.message ?: "Write failed",
                    )
                )
                scope.launch {
                    delay(160L)
                    repo.finalizeIncomingBatchItemPeel(batchId, batchIndex, transferId)
                }
            } else {
                repo.completeIncoming(
                    transferId = transferId,
                    filename = saveTarget.displayName,
                    savedPath = null,
                    savedFolder = saveTarget.folderLabel,
                    via = via,
                    ok = false,
                    error = e.message ?: "Write failed",
                    fromId = senderId,
                    fromName = senderName,
                    kind = kind,
                )
            }
            val errResp = UploadResponse(
                ok = false,
                transferId = transferId,
                filename = saveTarget.displayName,
                savedPath = "",
                sizeBytes = written,
                via = via,
                error = e.message ?: "Write failed",
            )
            runCatching {
                writeJson(output, 500, "Internal Server Error", json.encodeToString(errResp))
            }
        } finally {
            activeIncomingSockets.remove(transferId)
        }
    }

    private fun handleClipboard(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val bodyStr = readBodyText(headers, input, 1_048_576L)
        val (parsed, text) = parseClipboardPayload(bodyStr, headers["content-type"])
        val fromId = parsed?.fromId?.takeIf { it.isNotBlank() }
            ?: headerAny(
                headers,
                ProtocolConstants.HEADER_SENDER_ID,
                ProtocolConstants.HEADER_SENDER_ID_ALIAS,
                "x-beam-sender-id",
            )
        val auth = resolveAuth(fromId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }

        val transferId = parsed?.transferId?.takeIf { it.isNotBlank() }
            ?: headerAny(headers, ProtocolConstants.HEADER_TRANSFER_ID, "x-beam-transfer-id")
            ?: UUID.randomUUID().toString()
        val resolvedFromId = auth.senderId ?: fromId ?: "peer"
        val fromName = parsed?.fromName?.takeIf { it.isNotBlank() }
            ?: repo.findDevice(resolvedFromId)?.name
            ?: "Peer"
        val passive = parsed?.passive == true
        val hash = parsed?.hash

        if (text.isNotBlank()) {
            onClipboardText(transferId, resolvedFromId, fromName, text, passive, hash)
            val resp = PeerClipboardResponse(ok = true, transferId = transferId)
            writeJson(output, 200, "OK", json.encodeToString(resp))
        } else {
            val resp = PeerClipboardResponse(ok = false, transferId = transferId, error = "Empty clipboard")
            writeJson(output, 400, "Bad Request", json.encodeToString(resp))
        }
    }

    private fun handleClipboardImage(
        isTls: Boolean,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val senderId = headerAny(
            headers,
            ProtocolConstants.HEADER_SENDER_ID,
            ProtocolConstants.HEADER_SENDER_ID_ALIAS,
            "x-beam-sender-id",
        )
        val auth = resolveAuth(senderId, extractProvidedToken(headers, query))
        if (!auth.authorized) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"device not paired"}""")
            return
        }
        if (requiresTlsUpgrade(isTls, auth)) {
            writeTlsRequired(output, config.httpsPort)
            return
        }

        val maxBytes = ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES.toLong()
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val isChunked = headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true
        if (contentLength > maxBytes) {
            writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"clipboard image exceeds 12MB cap"}""")
            return
        }

        val rawBytes = runCatching {
            val baos = ByteArrayOutputStream()
            if (isChunked) {
                copyChunkedStrict(input, baos) { total ->
                    if (total > maxBytes) throw IllegalArgumentException("PAYLOAD_TOO_LARGE")
                }
            } else if (contentLength > 0L) {
                copyFixedStrict(input, baos, contentLength) {}
            }
            baos.toByteArray()
        }.getOrElse { err ->
            if (err.message == "PAYLOAD_TOO_LARGE") {
                writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"clipboard image exceeds 12MB cap"}""")
            } else {
                writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid clipboard image body"}""")
            }
            return
        }

        if (!ClipboardSyncEchoGuard.isWithinImageCap(rawBytes.size)) {
            val code = if (rawBytes.size > ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES) 413 else 400
            val reason = if (code == 413) "Payload Too Large" else "Bad Request"
            writeJson(output, code, reason, """{"ok":false,"error":"empty or oversized clipboard image"}""")
            return
        }

        val resolvedMime = ClipboardSyncEchoGuard.normalizeImageMime(
            headerAny(headers, ProtocolConstants.HEADER_MIME, "content-type"),
        ) ?: "image/png"
        val computedHash = NetworkUtils.sha256HexBytes(rawBytes)
        val hash = headerAny(headers, ProtocolConstants.HEADER_CLIP_HASH)
            ?.lowercase(Locale.US)
            ?.takeIf { it.length == 64 }
            ?: computedHash

        if (!config.autoClipboardSync) {
            writeJson(output, 200, "OK", """{"ok":true,"hash":"$hash"}""")
            return
        }

        val resolvedFromId = auth.senderId ?: senderId ?: "peer"
        val fromName = repo.findDevice(resolvedFromId)?.name ?: "Peer"
        val cacheDir = File(context.cacheDir, "clip_sync").apply { mkdirs() }
        // Auto-prune older cached clipboard images (keep at most 5 previous, never touching Gallery!)
        cacheDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(5)
            ?.forEach { runCatching { it.delete() } }

        val ext = ClipboardSyncEchoGuard.extensionForImageMime(resolvedMime)
        val outFile = File(cacheDir, "clip_${System.currentTimeMillis()}_${hash.take(8)}.$ext")
        runCatching { outFile.writeBytes(rawBytes) }.onFailure { err ->
            writeJson(output, 500, "Internal Server Error", """{"ok":false,"error":"${err.message ?: "cache write failed"}"}""")
            return
        }

        onClipboardImage(resolvedFromId, fromName, outFile, resolvedMime, hash)
        writeJson(output, 200, "OK", """{"ok":true,"hash":"$hash"}""")
    }

    companion object {
        private const val TAG = "LocalHttpReceiver"
        private const val PARTIAL_TTL_MS = 24L * 3600L * 1000L

        internal inline fun runClientSafely(
            socket: Socket,
            onError: (Throwable) -> Unit = {},
            block: (Socket) -> Unit,
        ): Boolean {
            return try {
                socket.use { s -> block(s) }
                true
            } catch (e: CancellationException) {
                runCatching { socket.close() }
                throw e
            } catch (e: Throwable) {
                runCatching { socket.close() }
                onError(e)
                false
            }
        }

        internal fun copyFixedStrict(
            input: InputStream,
            out: OutputStream,
            length: Long,
            onProgress: (Long) -> Unit,
        ): Long {
            val buf = ByteArray(65_536)
            var total = 0L
            if (length >= 0L) {
                var remaining = length
                while (remaining > 0L) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n <= 0) {
                        throw EOFException("Truncated upload: $total/$length B")
                    }
                    out.write(buf, 0, n)
                    total += n
                    remaining -= n
                    onProgress(total)
                }
            } else {
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    onProgress(total)
                }
            }
            return total
        }

        internal fun copyChunkedStrict(
            input: BufferedInputStream,
            out: OutputStream,
            onProgress: (Long) -> Unit,
        ): Long {
            val buf = ByteArray(65_536)
            var total = 0L
            while (true) {
                val sizeLine = readAsciiLineStrict(input)
                    ?: throw EOFException("Truncated chunked upload at $total B")
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                    ?: throw EOFException("Malformed chunk size: $sizeLine")
                if (chunkSize == 0) {
                    readAsciiLineStrict(input)
                    break
                }
                var remaining = chunkSize
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, remaining))
                    if (n <= 0) {
                        throw EOFException("Truncated chunk body at $total B")
                    }
                    out.write(buf, 0, n)
                    total += n
                    remaining -= n
                    onProgress(total)
                }
                readAsciiLineStrict(input)
            }
            return total
        }

        fun parseClipboardPayload(
            bodyStr: String,
            contentType: String? = null,
        ): Pair<PeerClipboardRequest?, String> {
            val parsed = runCatching { ProtocolConstants.json.decodeFromString<PeerClipboardRequest>(bodyStr) }.getOrNull()
            val looksLikeJson = bodyStr.trimStart().startsWith("{") ||
                contentType?.lowercase(Locale.US)?.contains("application/json") == true
            val text = when {
                parsed != null -> parsed.text
                looksLikeJson -> ""
                else -> bodyStr
            }
            return parsed to text
        }

        internal fun readAsciiLineStrict(input: BufferedInputStream): String? {
            val sb = StringBuilder(64)
            var gotAny = false
            while (true) {
                val b = input.read()
                if (b == -1) return if (gotAny) sb.toString() else null
                gotAny = true
                if (b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
                if (sb.length > 8192) break
            }
            return sb.toString()
        }
    }
}
