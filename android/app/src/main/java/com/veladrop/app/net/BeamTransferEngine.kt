package com.veladrop.app.net

import android.content.Context
import android.net.Uri
import android.util.Log
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.OutgoingBeamState
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.protocol.BatchAnnounceItem
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.BatchCancelPayload
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PeerClipboardRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.UploadResponse
import com.veladrop.app.protocol.WsBeamClipboardMessage
import com.veladrop.app.protocol.WsBeamCompleteMessage
import com.veladrop.app.protocol.WsBeamPrepareMessage
import com.veladrop.app.protocol.WsBeamProgressMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BeamTransferEngine(
    private val context: Context,
    private val config: VelaConfig,
    private val repo: VelaRepository,
    private val wsClient: VelaWsClient,
) {
    private val json = ProtocolConstants.json
    private val sharedPool = ConnectionPool(5, 30, TimeUnit.SECONDS)

    @Volatile
    private var activeCall: Call? = null
    @Volatile
    private var activeBatchId: String? = null
    @Volatile
    private var activeBatchTarget: DeviceRecord? = null
    @Volatile
    private var activeItemTransferId: String? = null
    private val cancelRequested = AtomicBoolean(false)
    private val itemSkipRequested = AtomicBoolean(false)
    private val remoteBatchCancelled = AtomicBoolean(false)
    private val skippedOutgoingTransferIds = Collections.synchronizedSet(HashSet<String>())

    private val lanClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .retryOnConnectionFailure(true)
        .connectTimeout(LAN_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val fallbackClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .retryOnConnectionFailure(true)
        .connectTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val lanJsonClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(LAN_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(1800, TimeUnit.MILLISECONDS)
        .build()

    private val tailscaleJsonClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(5500, TimeUnit.MILLISECONDS)
        .build()

    private val probeClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(2800, TimeUnit.MILLISECONDS)
        .build()

    suspend fun probePeerHealth(
        host: String,
        port: Int,
        timeoutMs: Long = 2500L,
        expectedDeviceId: String? = null,
    ): Result<Pair<HealthResponse, Long>> = withContext(Dispatchers.IO) {
        if (host.isBlank() || port !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("Invalid host or port"))
        }
        val client = when (timeoutMs) {
            2500L -> probeClient
            5000L -> tailscaleJsonClient
            else -> probeClient.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 300L, TimeUnit.MILLISECONDS)
                .build()
        }
        runCatching {
            val startNs = System.nanoTime()
            val req = Request.Builder()
                .url("http://$host:$port${ProtocolConstants.PATH_HEALTH}")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val parsed = json.decodeFromString<HealthResponse>(body)
                if (!parsed.ok || parsed.deviceId.isBlank()) {
                    throw IllegalStateException("Not a Vela peer")
                }
                if (!expectedDeviceId.isNullOrBlank() && parsed.deviceId != expectedDeviceId) {
                    throw IllegalStateException("Peer deviceId mismatch: expected=$expectedDeviceId actual=${parsed.deviceId}")
                }
                parsed to rttMs
            }
        }
    }

    /**
     * Probes candidate ports in parallel and immediately returns the first valid Vela response,
     * cancelling sibling port probes. Performs 1 automatic quick retry on timeout for cold DERP wake.
     */
    suspend fun probePortsParallel(
        host: String,
        ports: List<Int>,
        timeoutMs: Long = 5_000L,
        retryOnTimeout: Boolean = true,
    ): Triple<HealthResponse, Long, Int>? {
        if (host.isBlank() || ports.isEmpty()) return null
        suspend fun runRound(): Pair<Triple<HealthResponse, Long, Int>?, Boolean> = coroutineScope {
            val winner = CompletableDeferred<Triple<HealthResponse, Long, Int>?>()
            val remaining = AtomicInteger(ports.size)
            val sawTimeout = AtomicBoolean(false)
            val jobs = ports.map { port ->
                launch(Dispatchers.IO) {
                    val res = probePeerHealth(host, port, timeoutMs = timeoutMs)
                    val pair = res.getOrNull()
                    if (pair != null) {
                        winner.complete(Triple(pair.first, pair.second, port))
                    } else {
                        if (isTimeoutFailure(res.exceptionOrNull())) sawTimeout.set(true)
                        if (remaining.decrementAndGet() == 0) {
                            winner.complete(null)
                        }
                    }
                }
            }
            val matched = winner.await()
            jobs.forEach { it.cancel() }
            matched to sawTimeout.get()
        }

        val (firstMatch, firstTimedOut) = runRound()
        if (firstMatch != null) return firstMatch
        if (retryOnTimeout && firstTimedOut) {
            delay(250L)
            return runRound().first
        }
        return null
    }

    /**
     * Zero-side-effect check whether a remote peer still recognizes our sharedSecret:
     * sends an empty POST /beam/clipboard -> 401 means unpaired/mismatched, 400/2xx means mutually paired.
     */
    suspend fun verifyPeerPairing(
        host: String,
        port: Int,
        sharedSecret: String,
        timeoutMs: Long = 5_000L,
    ): Boolean? = withContext(Dispatchers.IO) {
        if (host.isBlank() || port !in 1..65535 || sharedSecret.isBlank()) return@withContext false
        val client = if (timeoutMs >= 4_500L) {
            tailscaleJsonClient
        } else {
            probeClient.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 300L, TimeUnit.MILLISECONDS)
                .build()
        }
        runCatching {
            val body = json.encodeToString(
                PeerClipboardRequest(
                    transferId = "pair-verify",
                    fromId = config.deviceId,
                    fromName = config.deviceName,
                    text = "",
                    passive = true,
                )
            )
            val req = Request.Builder()
                .url("http://$host:$port${ProtocolConstants.PATH_PEER_CLIPBOARD}")
                .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                .header(ProtocolConstants.HEADER_TOKEN, sharedSecret)
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                when {
                    resp.code == 401 -> false
                    resp.code == 400 || resp.isSuccessful -> true
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun authTokenFor(targetId: String, via: String): String {
        if (via == ProtocolConstants.VIA_HOMESERVER_VAULT) return config.token
        return repo.resolvePeerSecret(targetId) ?: config.token
    }

    private data class BatchSourceEntry(
        val index: Int,
        val transferId: String,
        val filename: String,
        val mime: String,
        val kind: String,
        val sizeBytes: Long,
        val thumbUri: Uri?,
        val openStream: () -> InputStream,
    )

    fun handleRemoteBatchCancel(payload: BatchCancelPayload): Boolean {
        val curBatch = activeBatchId
        val curItem = activeItemTransferId
        if (!matchesRemoteCancel(curBatch, curItem, payload)) return false

        val isSingleTransfer = (curBatch != null && curBatch == curItem) || payload.batchId.isBlank()
        val scopeMode = payload.scope.lowercase().ifBlank { "all" }
        val tid = payload.transferId?.takeIf { it.isNotBlank() }

        if (!isSingleTransfer && scopeMode == "item") {
            if (tid != null) {
                skippedOutgoingTransferIds.add(tid)
            }
            if (tid == null || tid == curItem) {
                itemSkipRequested.set(true)
                runCatching { activeCall?.cancel() }
            }
            Log.i(TAG, "Remote item skip received for batch=$curBatch transferId=$tid")
            return true
        }
        remoteBatchCancelled.set(true)
        cancelRequested.set(true)
        itemSkipRequested.set(true)
        runCatching { activeCall?.cancel() }
        Log.i(TAG, "Remote cancel received for batch=$curBatch transferId=$tid")
        return true
    }

    suspend fun skipActiveBatchItem(batchId: String? = null, transferId: String? = null) {
        val curBatch = activeBatchId
        val target = activeBatchTarget
        val curState = repo.activeOutgoingBatch.value
        val resolvedBatchId = batchId ?: curBatch ?: curState?.batchId ?: return
        val resolvedTransferId = transferId ?: activeItemTransferId ?: curState?.currentTransferId

        if (curBatch != null && resolvedBatchId == curBatch) {
            if (!resolvedTransferId.isNullOrBlank()) {
                skippedOutgoingTransferIds.add(resolvedTransferId)
            }
            if (resolvedTransferId.isNullOrBlank() || resolvedTransferId == activeItemTransferId) {
                itemSkipRequested.set(true)
                runCatching { activeCall?.cancel() }
            }
            if (target != null) {
                withContext(Dispatchers.IO) {
                    sendBatchCancelNotice(
                        batchId = resolvedBatchId,
                        target = target,
                        scope = "item",
                        transferId = resolvedTransferId,
                        reason = "sender_skipped",
                    )
                }
            }
        } else if (curState != null && curState.batchId == resolvedBatchId && !curState.completed) {
            // Simulation / non-network batch fallback: advance index cleanly in state
            val nextIdx = curState.currentIndex + 1
            if (nextIdx >= curState.totalFiles) {
                repo.setOutgoingBatch(
                    curState.copy(
                        skippedFiles = curState.skippedFiles + 1,
                        cancelled = true,
                        completed = true,
                        ok = curState.completedFiles > 0,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            } else {
                repo.setOutgoingBatch(
                    curState.copy(
                        currentIndex = nextIdx,
                        skippedFiles = curState.skippedFiles + 1,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
    }

    suspend fun cancelActiveBatch(batchId: String? = null) {
        val curBatch = activeBatchId
        if (batchId == null || curBatch == batchId) {
            cancelRequested.set(true)
            itemSkipRequested.set(true)
            runCatching { activeCall?.cancel() }
        }
        val resolvedBatchId = batchId ?: curBatch
        val target = activeBatchTarget
        val cur = repo.activeOutgoingBatch.value
        if (cur != null && !cur.completed && (resolvedBatchId == null || cur.batchId == resolvedBatchId)) {
            if (cur.completedFiles == 0) {
                repo.setOutgoingBatch(null)
            } else {
                repo.setOutgoingBatch(
                    cur.copy(
                        cancelled = true,
                        completed = true,
                        ok = false,
                        error = "Cancelled",
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
        if (!resolvedBatchId.isNullOrBlank() && target != null) {
            val isSingle = resolvedBatchId == activeItemTransferId
            withContext(Dispatchers.IO) {
                sendBatchCancelNotice(
                    batchId = if (isSingle) "" else resolvedBatchId,
                    target = target,
                    scope = if (isSingle) "item" else "all",
                    transferId = if (isSingle) resolvedBatchId else null,
                    reason = "user_cancelled",
                )
            }
        }
    }

    suspend fun sendBatchCancelToPeer(
        peerId: String,
        batchId: String,
        scope: String,
        transferId: String? = null,
        reason: String = "receiver_cancelled",
    ) {
        val dev = repo.findDevice(peerId)
        val paired = repo.pairedDevicesSnapshot().firstOrNull { it.deviceId == peerId }
        val lanIp = dev?.lanIp?.takeIf { it.isNotBlank() } ?: paired?.lanIp.orEmpty()
        val tsIp = dev?.tailscaleIp?.takeIf { it.isNotBlank() } ?: paired?.tailscaleIp.orEmpty()
        val port = dev?.httpPort?.takeIf { it > 0 } ?: paired?.httpPort ?: 0
        if ((lanIp.isBlank() && tsIp.isBlank()) || port <= 0) return
        val token = authTokenFor(peerId, ProtocolConstants.VIA_DIRECT_LAN)
        val payload = json.encodeToString(
            BatchCancelPayload(
                batchId = batchId,
                fromId = config.deviceId,
                scope = scope,
                transferId = transferId,
                reason = reason,
            )
        )
        withContext(Dispatchers.IO) {
            runCatching {
                postJsonToPeer(
                    lanIp = lanIp,
                    tailscaleIp = tsIp,
                    httpPort = port,
                    path = ProtocolConstants.PATH_BATCH_CANCEL,
                    bodyJson = payload,
                    extraHeaders = mapOf(
                        ProtocolConstants.HEADER_SENDER_ID to config.deviceId,
                        ProtocolConstants.HEADER_TOKEN to token,
                    ),
                    preferTailscale = dev?.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || lanIp.isBlank(),
                )
            }
        }
    }

    private suspend fun sendBatchCancelNotice(
        batchId: String,
        target: DeviceRecord,
        scope: String = "all",
        transferId: String? = null,
        reason: String = "user_cancelled",
    ) {
        if (target.isAlwaysOn || target.httpPort <= 0) return
        val token = authTokenFor(target.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
        val payload = json.encodeToString(
            BatchCancelPayload(
                batchId = batchId,
                fromId = config.deviceId,
                scope = scope,
                transferId = transferId,
                reason = reason,
            )
        )
        runCatching {
            postJsonToPeer(
                lanIp = target.lanIp,
                tailscaleIp = target.tailscaleIp,
                httpPort = target.httpPort,
                path = ProtocolConstants.PATH_BATCH_CANCEL,
                bodyJson = payload,
                extraHeaders = mapOf(
                    ProtocolConstants.HEADER_SENDER_ID to config.deviceId,
                    ProtocolConstants.HEADER_TOKEN to token,
                ),
                preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank(),
            )
        }
    }

    suspend fun sendFile(file: File, target: DeviceRecord): Result<UploadResponse> = withContext(Dispatchers.IO) {
        val mime = NetworkUtils.guessMimeFromName(file.name)
        val kind = if (mime.startsWith("image/")) "image" else "file"
        val thumb = if (kind == "image") NetworkUtils.createImageThumbBase64(context.contentResolver, Uri.fromFile(file)) else null
        executeFileTransfer(
            filename = file.name,
            mime = mime,
            kind = kind,
            sizeBytes = file.length(),
            thumbBase64 = thumb,
            target = target,
            openStream = { FileInputStream(file) },
        )
    }

    suspend fun sendUri(uri: Uri, target: DeviceRecord): Result<UploadResponse> = withContext(Dispatchers.IO) {
        val (name, mime, size) = NetworkUtils.resolveUriMetadata(context.contentResolver, uri)
        val kind = if (mime.startsWith("image/")) "image" else "file"
        val thumb = if (kind == "image") NetworkUtils.createImageThumbBase64(context.contentResolver, uri) else null
        executeFileTransfer(
            filename = name,
            mime = mime,
            kind = kind,
            sizeBytes = size,
            thumbBase64 = thumb,
            target = target,
            openStream = {
                context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot open content URI")
            },
        )
    }

    suspend fun sendBatchFiles(files: List<File>, target: DeviceRecord): Result<Int> = withContext(Dispatchers.IO) {
        val valid = files.filter { it.exists() && it.isFile }
        if (valid.isEmpty()) return@withContext Result.failure(IllegalStateException("No files to send"))
        if (valid.size == 1) {
            return@withContext sendFile(valid.first(), target).map { 1 }
        }
        val entries = valid.mapIndexed { idx, f ->
            val mime = NetworkUtils.guessMimeFromName(f.name)
            val kind = if (mime.startsWith("image/")) "image" else "file"
            BatchSourceEntry(
                index = idx,
                transferId = UUID.randomUUID().toString(),
                filename = f.name,
                mime = mime,
                kind = kind,
                sizeBytes = f.length().coerceAtLeast(0L),
                thumbUri = if (mime.startsWith("image/") || mime.startsWith("video/")) Uri.fromFile(f) else null,
                openStream = { FileInputStream(f) },
            )
        }
        executeBatchEntries(entries, target)
    }

    suspend fun sendBatchUris(uris: List<Uri>, target: DeviceRecord): Result<Int> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext Result.failure(IllegalStateException("No files to send"))
        if (uris.size == 1) {
            return@withContext sendUri(uris.first(), target).map { 1 }
        }
        val entries = uris.mapIndexed { idx, uri ->
            val (name, mime, size) = NetworkUtils.resolveUriMetadata(context.contentResolver, uri)
            val kind = if (mime.startsWith("image/")) "image" else "file"
            BatchSourceEntry(
                index = idx,
                transferId = UUID.randomUUID().toString(),
                filename = name,
                mime = mime,
                kind = kind,
                sizeBytes = size.coerceAtLeast(0L),
                thumbUri = if (mime.startsWith("image/") || mime.startsWith("video/")) uri else null,
                openStream = {
                    context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Cannot open content URI")
                },
            )
        }
        executeBatchEntries(entries, target)
    }

    private suspend fun executeBatchEntries(
        entries: List<BatchSourceEntry>,
        target: DeviceRecord,
    ): Result<Int> {
        val batchId = UUID.randomUUID().toString()
        val totalFiles = entries.size
        val totalBytes = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val startedAt = System.currentTimeMillis()
        cancelRequested.set(false)
        itemSkipRequested.set(false)
        remoteBatchCancelled.set(false)
        skippedOutgoingTransferIds.clear()
        activeBatchId = batchId
        activeBatchTarget = target
        activeItemTransferId = null
        repo.setOutgoing(null)

        // Generate micro-thumbnails (96x96 JPEG q=62) capped at first 12 media items & <36KB total
        var mediaThumbsBuilt = 0
        var totalThumbChars = 0
        val announceItems = ArrayList<BatchAnnounceItem>(totalFiles)
        for (e in entries) {
            var microThumb: String? = null
            if (e.thumbUri != null && mediaThumbsBuilt < 12 && totalThumbChars < 34_000) {
                microThumb = withTimeoutOrNull(40L) {
                    NetworkUtils.createMediaMicroThumbBase64(context, e.thumbUri, e.mime, maxDim = 96, quality = 62)
                }
                if (microThumb != null) {
                    if (totalThumbChars + microThumb.length <= 36_000) {
                        mediaThumbsBuilt++
                        totalThumbChars += microThumb.length
                    } else {
                        microThumb = null
                    }
                }
            }
            announceItems += BatchAnnounceItem(
                index = e.index,
                transferId = e.transferId,
                filename = e.filename,
                mime = e.mime,
                kind = e.kind,
                sizeBytes = e.sizeBytes,
                thumbBase64 = microThumb,
            )
        }

        val initialState = OutgoingBatchState(
            batchId = batchId,
            targetDeviceId = target.deviceId,
            targetName = target.name,
            totalFiles = totalFiles,
            currentIndex = 0,
            completedFiles = 0,
            skippedFiles = 0,
            failedFiles = 0,
            currentTransferId = entries.first().transferId,
            currentFilename = entries.first().filename,
            sentBytes = 0L,
            totalBytes = totalBytes,
            pct = 0,
            throughputMbps = 0.0,
            startedAt = startedAt,
            updatedAt = startedAt,
        )
        repo.setOutgoingBatch(initialState)

        // Pre-flight POST /beam/batch-announce (best-effort; backward-compatible with older peers)
        if (!target.isAlwaysOn && target.httpPort > 0) {
            val announcePayload = json.encodeToString(
                BatchAnnouncePayload(
                    batchId = batchId,
                    fromId = config.deviceId,
                    fromName = config.deviceName,
                    totalFiles = totalFiles,
                    totalBytes = totalBytes,
                    items = announceItems,
                )
            )
            val token = authTokenFor(target.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
            runCatching {
                postJsonToPeer(
                    lanIp = target.lanIp,
                    tailscaleIp = target.tailscaleIp,
                    httpPort = target.httpPort,
                    path = ProtocolConstants.PATH_BATCH_ANNOUNCE,
                    bodyJson = announcePayload,
                    extraHeaders = mapOf(
                        ProtocolConstants.HEADER_SENDER_ID to config.deviceId,
                        ProtocolConstants.HEADER_TOKEN to token,
                    ),
                    preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank(),
                )
            }
        }

        var completedFiles = 0
        var skippedFiles = 0
        var failedFiles = 0
        var completedBytesBeforeItem = 0L
        var lastSampleBytes = 0L
        var lastSampleMs = startedAt
        var emaMbps = 0.0
        var lastVia = ProtocolConstants.VIA_DIRECT_LAN
        var lastFolder: String? = null
        var lastError: String? = null

        try {
            for (entry in entries) {
                if (cancelRequested.get() || !currentCoroutineContext().isActive) {
                    break
                }
                if (skippedOutgoingTransferIds.contains(entry.transferId)) {
                    skippedFiles++
                    completedBytesBeforeItem += entry.sizeBytes
                    continue
                }
                itemSkipRequested.set(false)
                activeItemTransferId = entry.transferId
                repo.registerOutgoingTransfer(entry.transferId)

                val batchHeaders = mapOf(
                    ProtocolConstants.HEADER_BATCH_ID to batchId,
                    ProtocolConstants.HEADER_BATCH_INDEX to entry.index.toString(),
                    ProtocolConstants.HEADER_BATCH_TOTAL to totalFiles.toString(),
                    ProtocolConstants.HEADER_BATCH_TOTAL_BYTES to totalBytes.toString(),
                )

                var lastReportMs = 0L
                val onItemProgress: (Long, Long) -> Unit = { itemSent, _ ->
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 60L && !itemSkipRequested.get() && !cancelRequested.get()) {
                        lastReportMs = now
                        val aggSent = (completedBytesBeforeItem + itemSent).coerceAtMost(maxOf(totalBytes, completedBytesBeforeItem + itemSent))
                        val dtMs = now - lastSampleMs
                        if (dtMs >= 120L && aggSent >= lastSampleBytes) {
                            val inst = ((aggSent - lastSampleBytes).toDouble() / (1024.0 * 1024.0)) / (dtMs.toDouble() / 1000.0)
                            emaMbps = if (emaMbps <= 0.05) inst else emaMbps * 0.65 + inst * 0.35
                            lastSampleBytes = aggSent
                            lastSampleMs = now
                        }
                        val aggPct = if (totalBytes > 0L) {
                            ((aggSent * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        } else {
                            ((entry.index * 100) / totalFiles).coerceIn(0, 99)
                        }
                        repo.setOutgoingBatch(
                            OutgoingBatchState(
                                batchId = batchId,
                                targetDeviceId = target.deviceId,
                                targetName = target.name,
                                totalFiles = totalFiles,
                                currentIndex = entry.index,
                                completedFiles = completedFiles,
                                skippedFiles = skippedFiles,
                                failedFiles = failedFiles,
                                currentTransferId = entry.transferId,
                                currentFilename = entry.filename,
                                sentBytes = aggSent,
                                totalBytes = maxOf(totalBytes, aggSent),
                                pct = aggPct,
                                throughputMbps = emaMbps,
                                via = lastVia,
                                savedFolder = lastFolder,
                                startedAt = startedAt,
                                updatedAt = now,
                            )
                        )
                    }
                }

                // Emit immediate index advance before streaming item
                val itemStartNow = System.currentTimeMillis()
                repo.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = batchId,
                        targetDeviceId = target.deviceId,
                        targetName = target.name,
                        totalFiles = totalFiles,
                        currentIndex = entry.index,
                        completedFiles = completedFiles,
                        skippedFiles = skippedFiles,
                        failedFiles = failedFiles,
                        currentTransferId = entry.transferId,
                        currentFilename = entry.filename,
                        sentBytes = completedBytesBeforeItem,
                        totalBytes = maxOf(totalBytes, completedBytesBeforeItem),
                        pct = if (totalBytes > 0L) ((completedBytesBeforeItem * 100L) / totalBytes).toInt().coerceIn(0, 99) else ((entry.index * 100) / totalFiles),
                        throughputMbps = emaMbps,
                        via = lastVia,
                        savedFolder = lastFolder,
                        startedAt = startedAt,
                        updatedAt = itemStartNow,
                    )
                )

                val (res, chosenVia) = uploadSingleEntryDirectOrVault(
                    transferId = entry.transferId,
                    filename = entry.filename,
                    mime = entry.mime,
                    sizeBytes = entry.sizeBytes,
                    target = target,
                    openStream = entry.openStream,
                    onProgress = onItemProgress,
                    extraHeaders = batchHeaders,
                )
                lastVia = chosenVia
                if (cancelRequested.get()) break

                val wasSkipped = itemSkipRequested.getAndSet(false) ||
                    skippedOutgoingTransferIds.contains(entry.transferId) ||
                    (res.exceptionOrNull()?.message?.contains("HTTP 409") == true)
                if (wasSkipped) {
                    skippedFiles++
                    completedBytesBeforeItem += entry.sizeBytes
                    continue
                }

                val resp = res.getOrNull()
                val ok = res.isSuccess && resp?.ok == true
                if (ok) {
                    completedFiles++
                    lastFolder = resp?.savedFolder ?: lastFolder
                    completedBytesBeforeItem += maxOf(entry.sizeBytes, resp?.sizeBytes ?: 0L)
                } else {
                    failedFiles++
                    lastError = resp?.error ?: res.exceptionOrNull()?.message ?: "Transfer failed"
                    completedBytesBeforeItem += entry.sizeBytes
                }

                repo.addHistory(
                    TransferHistoryItem(
                        id = entry.transferId,
                        direction = "out",
                        peerName = target.name,
                        filename = entry.filename,
                        kind = entry.kind,
                        sizeBytes = entry.sizeBytes,
                        via = chosenVia,
                        savedPath = resp?.savedPath?.ifBlank { null },
                        savedFolder = resp?.savedFolder,
                        ok = ok,
                        error = if (ok) null else lastError,
                    )
                )
            }

            val wasCancelled = cancelRequested.get()
            if (wasCancelled && !remoteBatchCancelled.get()) {
                sendBatchCancelNotice(batchId, target, scope = "all", reason = "user_cancelled")
            }
            val finalNow = System.currentTimeMillis()
            val allOk = !wasCancelled && completedFiles > 0 && failedFiles == 0
            val partialOk = !wasCancelled && completedFiles > 0
            val isBatchCancelled = wasCancelled || (completedFiles == 0 && skippedFiles == totalFiles)
            if (isBatchCancelled && completedFiles == 0) {
                if (repo.activeOutgoingBatch.value?.batchId == batchId) {
                    repo.setOutgoingBatch(null)
                }
            } else {
                repo.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = batchId,
                        targetDeviceId = target.deviceId,
                        targetName = target.name,
                        totalFiles = totalFiles,
                        currentIndex = (totalFiles - 1).coerceAtLeast(0),
                        completedFiles = completedFiles,
                        skippedFiles = skippedFiles,
                        failedFiles = failedFiles,
                        currentTransferId = entries.last().transferId,
                        currentFilename = entries.last().filename,
                        sentBytes = if (allOk) maxOf(totalBytes, completedBytesBeforeItem) else completedBytesBeforeItem,
                        totalBytes = maxOf(totalBytes, completedBytesBeforeItem),
                        pct = if (allOk) 100 else if (totalBytes > 0L) ((completedBytesBeforeItem * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0,
                        throughputMbps = emaMbps,
                        via = lastVia,
                        savedFolder = lastFolder,
                        cancelled = isBatchCancelled,
                        completed = true,
                        ok = partialOk,
                        error = when {
                            wasCancelled -> "Cancelled"
                            completedFiles == 0 && skippedFiles == totalFiles -> "Skipped"
                            !allOk -> lastError ?: "$failedFiles failed"
                            else -> null
                        },
                        startedAt = startedAt,
                        updatedAt = finalNow,
                    )
                )
            }
            return if (partialOk) {
                Result.success(completedFiles)
            } else {
                Result.failure(IllegalStateException(if (wasCancelled) "Cancelled" else (lastError ?: "Batch transfer failed")))
            }
        } finally {
            activeCall = null
            activeItemTransferId = null
            if (activeBatchId == batchId) {
                activeBatchId = null
                activeBatchTarget = null
            }
            cancelRequested.set(false)
            itemSkipRequested.set(false)
            remoteBatchCancelled.set(false)
            skippedOutgoingTransferIds.clear()
        }
    }

    private fun uploadSingleEntryDirectOrVault(
        transferId: String,
        filename: String,
        mime: String,
        sizeBytes: Long,
        target: DeviceRecord,
        openStream: () -> InputStream,
        onProgress: (Long, Long) -> Unit,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Result<UploadResponse>, String> {
        var result: Result<UploadResponse>? = null
        var chosenVia = ProtocolConstants.VIA_DIRECT_LAN

        val directEndpoints = buildDirectEndpoints(target, ProtocolConstants.PATH_PEER_UPLOAD)
        for ((routeVia, url) in directEndpoints) {
            if (cancelRequested.get() || itemSkipRequested.get()) break
            val client = if (routeVia == ProtocolConstants.VIA_DIRECT_TAILSCALE) fallbackClient else lanClient
            val attempt = streamUpload(
                client = client,
                url = url,
                transferId = transferId,
                filename = filename,
                mime = mime,
                targetId = target.deviceId,
                sizeBytes = sizeBytes,
                via = routeVia,
                openStream = openStream,
                onProgress = onProgress,
                extraHeaders = extraHeaders,
            )
            if (attempt.isSuccess) {
                result = attempt
                chosenVia = routeVia
                recordActiveRouteFromSend(target, routeVia)
                break
            } else {
                val errMsg = attempt.exceptionOrNull()?.message.orEmpty()
                Log.w(TAG, "$routeVia direct failed ($errMsg)")
                result = attempt
                if (errMsg.contains("HTTP 409")) break
            }
        }

        val rejectedByReceiver = result?.exceptionOrNull()?.message?.contains("HTTP 409") == true
        if (!cancelRequested.get() && !itemSkipRequested.get() && !rejectedByReceiver && (result == null || result.isFailure) && config.vaultUploadUrls().isNotEmpty()) {
            chosenVia = ProtocolConstants.VIA_HOMESERVER_VAULT
            result = uploadToVault(transferId, filename, mime, target.deviceId, sizeBytes, openStream, onProgress, extraHeaders)
        }

        val finalRes = result ?: Result.failure(
            IllegalStateException(if (cancelRequested.get() || itemSkipRequested.get()) "Cancelled" else "Device offline or unreachable"),
        )
        return finalRes to chosenVia
    }

    fun broadcastPassiveClipboard(text: String, hash: String): List<String> {
        val transferId = UUID.randomUUID().toString()
        repo.registerOutgoingTransfer(transferId)
        val msg = WsBeamClipboardMessage(
            transferId = transferId,
            fromId = config.deviceId,
            fromName = config.deviceName,
            toId = "all",
            text = text,
            passive = true,
            hash = hash,
        )
        val pairedTargets = repo.targetDevices().filter {
            it.paired && !it.isAlwaysOn && it.httpPort > 0 && (it.lanIp.isNotBlank() || it.tailscaleIp.isNotBlank())
        }
        if (wsClient.sendClipboard(msg)) {
            return pairedTargets.filter { it.online }.map { it.name }.ifEmpty {
                pairedTargets.map { it.name }.ifEmpty { listOf("Paired PC") }
            }
        }

        val payload = json.encodeToString(
            PeerClipboardRequest(
                transferId = transferId,
                fromId = config.deviceId,
                fromName = config.deviceName,
                text = text,
                passive = true,
                hash = hash,
            )
        )
        val syncedNames = mutableListOf<String>()
        for (peer in pairedTargets) {
            val token = authTokenFor(peer.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
            val endpoints = buildDirectEndpoints(peer, ProtocolConstants.PATH_PEER_CLIPBOARD)
            for ((routeVia, url) in endpoints) {
                val ok = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                        .header(ProtocolConstants.HEADER_TOKEN, token)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                        .build()
                    val client = if (routeVia == ProtocolConstants.VIA_DIRECT_TAILSCALE) tailscaleJsonClient else lanJsonClient
                    client.newCall(req).execute().use { it.isSuccessful }
                }.getOrDefault(false)
                if (ok) {
                    recordActiveRouteFromSend(peer, routeVia)
                    syncedNames += peer.name
                    break
                }
            }
        }
        return syncedNames
    }

    fun broadcastPassiveClipboardImage(bytes: ByteArray, mime: String, hash: String): List<String> {
        if (bytes.isEmpty() || bytes.size > ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES) return emptyList()
        val syncedNames = mutableListOf<String>()
        val mediaType = mime.toMediaTypeOrNull() ?: "image/png".toMediaTypeOrNull()
        val pairedTargets = repo.targetDevices().filter {
            it.paired && !it.isAlwaysOn && it.httpPort > 0 && (it.lanIp.isNotBlank() || it.tailscaleIp.isNotBlank())
        }
        for (peer in pairedTargets) {
            val token = authTokenFor(peer.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
            val endpoints = buildDirectEndpoints(peer, ProtocolConstants.PATH_PEER_CLIPBOARD_IMAGE)
            for ((routeVia, url) in endpoints) {
                val ok = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                        .header(ProtocolConstants.HEADER_TOKEN, token)
                        .header(ProtocolConstants.HEADER_MIME, mime)
                        .header(ProtocolConstants.HEADER_CLIP_HASH, hash)
                        .post(bytes.toRequestBody(mediaType))
                        .build()
                    val client = if (routeVia == ProtocolConstants.VIA_DIRECT_TAILSCALE) fallbackClient else lanClient
                    client.newCall(req).execute().use { it.isSuccessful }
                }.getOrDefault(false)
                if (ok) {
                    recordActiveRouteFromSend(peer, routeVia)
                    syncedNames += peer.name
                    break
                }
            }
        }
        return syncedNames
    }

    suspend fun postJsonToPeer(
        lanIp: String,
        tailscaleIp: String,
        httpPort: Int,
        path: String,
        bodyJson: String,
        extraHeaders: Map<String, String> = emptyMap(),
        preferTailscale: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val hosts = orderPeerHosts(
            lanIp = lanIp,
            tailscaleIp = tailscaleIp,
            preferTailscale = preferTailscale || lanIp.isBlank(),
        )
        var lastErr: Throwable = IllegalStateException("Peer unreachable")
        for (host in hosts) {
            val res = runCatching {
                val builder = Request.Builder()
                    .url("http://$host:$httpPort$path")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                for ((k, v) in extraHeaders) builder.header(k, v)
                val client = if (NetworkUtils.isTailscaleIp(host)) tailscaleJsonClient else lanJsonClient
                client.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                }
            }
            if (res.isSuccess) return@withContext Result.success(Unit)
            lastErr = res.exceptionOrNull() ?: lastErr
        }
        Result.failure(lastErr)
    }

    suspend fun sendClipboard(text: String, target: DeviceRecord): Result<Unit> = withContext(Dispatchers.IO) {
        val transferId = UUID.randomUUID().toString()
        val hash = NetworkUtils.sha256Hex(text)
        repo.registerOutgoingTransfer(transferId)
        repo.setOutgoing(
            OutgoingBeamState(
                transferId = transferId,
                targetDeviceId = target.deviceId,
                targetName = target.name,
                filename = "Clipboard",
                pct = 35,
            )
        )

        var via = ProtocolConstants.VIA_DIRECT_LAN
        var ok = false
        var err: String? = null

        val directCandidates = buildDirectEndpoints(target, ProtocolConstants.PATH_PEER_CLIPBOARD)
        if (directCandidates.isNotEmpty() || (!target.isAlwaysOn && target.online)) {
            val payload = json.encodeToString(
                PeerClipboardRequest(
                    transferId = transferId,
                    fromId = config.deviceId,
                    fromName = config.deviceName,
                    text = text,
                    passive = false,
                    hash = hash,
                )
            )
            val token = authTokenFor(target.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
            for ((routeVia, url) in directCandidates) {
                val res = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                        .header(ProtocolConstants.HEADER_TOKEN, token)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                        .build()
                    val client = if (routeVia == ProtocolConstants.VIA_DIRECT_TAILSCALE) tailscaleJsonClient else lanJsonClient
                    client.newCall(req).execute().use { it.isSuccessful }
                }
                if (res.getOrDefault(false)) {
                    via = routeVia
                    ok = true
                    recordActiveRouteFromSend(target, routeVia)
                    break
                } else {
                    err = res.exceptionOrNull()?.message
                }
            }

            if (!ok) {
                val wsMsg = WsBeamClipboardMessage(
                    transferId = transferId,
                    fromId = config.deviceId,
                    fromName = config.deviceName,
                    toId = target.deviceId,
                    text = text,
                    passive = false,
                    hash = hash,
                )
                ok = wsClient.sendClipboard(wsMsg)
            }
        }

        if (!ok && config.vaultUploadUrls().isNotEmpty()) {
            val name = "clipboard_${System.currentTimeMillis()}.txt"
            val bytes = text.toByteArray(Charsets.UTF_8)
            val vaultRes = uploadToVault(
                transferId = transferId,
                filename = name,
                mime = "text/plain",
                targetId = target.deviceId,
                sizeBytes = bytes.size.toLong(),
                openStream = { bytes.inputStream() },
                onProgress = { _, _ -> },
            )
            if (vaultRes.isSuccess) {
                via = ProtocolConstants.VIA_HOMESERVER_VAULT
                ok = true
            } else {
                err = vaultRes.exceptionOrNull()?.message
            }
        }

        repo.setOutgoing(
            OutgoingBeamState(
                transferId = transferId,
                targetDeviceId = target.deviceId,
                targetName = target.name,
                filename = "Clipboard",
                pct = if (ok) 100 else 0,
                via = via,
                completed = true,
                ok = ok,
                error = if (ok) null else (err ?: "Device offline or unpaired"),
            )
        )
        repo.addHistory(
            TransferHistoryItem(
                id = transferId,
                direction = "out",
                peerName = target.name,
                filename = "Clipboard",
                kind = "clipboard",
                sizeBytes = text.toByteArray().size.toLong(),
                via = via,
                textPreview = text.take(120),
                ok = ok,
                error = if (ok) null else err,
            )
        )
        if (ok) Result.success(Unit) else Result.failure(IllegalStateException(err ?: "Clipboard beam failed"))
    }

    private fun executeFileTransfer(
        filename: String,
        mime: String,
        kind: String,
        sizeBytes: Long,
        thumbBase64: String?,
        target: DeviceRecord,
        openStream: () -> InputStream,
    ): Result<UploadResponse> {
        val transferId = UUID.randomUUID().toString()
        val isLargeSingle = sizeBytes >= 2L * 1024L * 1024L
        val startedAt = System.currentTimeMillis()
        cancelRequested.set(false)
        remoteBatchCancelled.set(false)
        activeBatchId = transferId
        activeItemTransferId = transferId
        activeBatchTarget = target
        repo.registerOutgoingTransfer(transferId)
        if (isLargeSingle) {
            repo.setOutgoing(null)
            repo.setOutgoingBatch(
                OutgoingBatchState(
                    batchId = transferId,
                    targetDeviceId = target.deviceId,
                    targetName = target.name,
                    totalFiles = 1,
                    currentIndex = 0,
                    currentFilename = filename,
                    sentBytes = 0L,
                    totalBytes = sizeBytes,
                    pct = 1,
                    startedAt = startedAt,
                    updatedAt = startedAt,
                )
            )
        } else {
            repo.setOutgoing(
                OutgoingBeamState(
                    transferId = transferId,
                    targetDeviceId = target.deviceId,
                    targetName = target.name,
                    filename = filename,
                    pct = 1,
                )
            )
        }

        wsClient.sendPrepare(
            WsBeamPrepareMessage(
                transferId = transferId,
                fromId = config.deviceId,
                fromName = config.deviceName,
                toId = target.deviceId,
                kind = kind,
                filename = filename,
                mime = mime,
                sizeBytes = sizeBytes,
                thumbBase64 = thumbBase64,
            )
        )

        var lastProgressTs = 0L
        var lastSampleBytes = 0L
        var lastSampleMs = startedAt
        var emaMbps = 0.0
        val reportProgress: (Long, Long) -> Unit = { sent, total ->
            val now = System.currentTimeMillis()
            val pct = if (total > 0) ((sent * 100) / total).toInt().coerceIn(1, 99) else 50
            if (now - lastProgressTs >= 80L || pct >= 99) {
                lastProgressTs = now
                if (isLargeSingle) {
                    val dtMs = now - lastSampleMs
                    if (dtMs >= 120L && sent >= lastSampleBytes) {
                        val inst = ((sent - lastSampleBytes).toDouble() / (1024.0 * 1024.0)) / (dtMs.toDouble() / 1000.0)
                        emaMbps = if (emaMbps <= 0.05) inst else emaMbps * 0.65 + inst * 0.35
                        lastSampleBytes = sent
                        lastSampleMs = now
                    }
                    repo.setOutgoingBatch(
                        OutgoingBatchState(
                            batchId = transferId,
                            targetDeviceId = target.deviceId,
                            targetName = target.name,
                            totalFiles = 1,
                            currentIndex = 0,
                            currentFilename = filename,
                            sentBytes = sent,
                            totalBytes = if (total > 0L) total else sizeBytes,
                            pct = pct,
                            throughputMbps = emaMbps,
                            startedAt = startedAt,
                            updatedAt = now,
                        )
                    )
                } else {
                    repo.setOutgoing(
                        OutgoingBeamState(
                            transferId = transferId,
                            targetDeviceId = target.deviceId,
                            targetName = target.name,
                            filename = filename,
                            pct = pct,
                        )
                    )
                }
                wsClient.sendProgress(
                    WsBeamProgressMessage(
                        transferId = transferId,
                        fromId = config.deviceId,
                        toId = target.deviceId,
                        sentBytes = sent,
                        totalBytes = total,
                        pct = pct,
                    )
                )
            }
        }

        val (finalRes, chosenVia) = try {
            uploadSingleEntryDirectOrVault(
                transferId = transferId,
                filename = filename,
                mime = mime,
                sizeBytes = sizeBytes,
                target = target,
                openStream = openStream,
                onProgress = reportProgress,
            )
        } finally {
            activeCall = null
            if (activeItemTransferId == transferId) {
                activeItemTransferId = null
            }
            if (activeBatchId == transferId) {
                activeBatchId = null
                activeBatchTarget = null
            }
        }

        val wasCancelled = cancelRequested.getAndSet(false)
        val wasRemoteCancelled = remoteBatchCancelled.getAndSet(false)
        if (wasCancelled && !wasRemoteCancelled) {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    sendBatchCancelNotice(
                        batchId = "",
                        target = target,
                        scope = "item",
                        transferId = transferId,
                        reason = "sender_cancelled",
                    )
                }
            }
        }
        val uploadResp = finalRes.getOrNull()
        val ok = !wasCancelled && finalRes.isSuccess && uploadResp?.ok == true
        val savedPath = uploadResp?.savedPath.orEmpty()
        val savedFolder = uploadResp?.savedFolder
        val autoOpened = uploadResp?.autoOpened
        val errorMsg = when {
            ok -> null
            wasCancelled -> "Cancelled"
            else -> uploadResp?.error ?: finalRes.exceptionOrNull()?.message ?: "Transfer failed"
        }

        wsClient.sendComplete(
            WsBeamCompleteMessage(
                transferId = transferId,
                fromId = config.deviceId,
                toId = target.deviceId,
                filename = filename,
                savedPath = savedPath,
                savedFolder = savedFolder,
                autoOpened = autoOpened,
                via = chosenVia,
                ok = ok,
                error = errorMsg,
            )
        )

        if (isLargeSingle) {
            if (wasCancelled) {
                if (repo.activeOutgoingBatch.value?.batchId == transferId) {
                    repo.setOutgoingBatch(null)
                }
            } else {
                repo.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = transferId,
                        targetDeviceId = target.deviceId,
                        targetName = target.name,
                        totalFiles = 1,
                        currentIndex = 0,
                        completedFiles = if (ok) 1 else 0,
                        failedFiles = if (ok) 0 else 1,
                        currentFilename = filename,
                        sentBytes = if (ok) sizeBytes else lastSampleBytes,
                        totalBytes = sizeBytes,
                        pct = if (ok) 100 else 0,
                        throughputMbps = emaMbps,
                        via = chosenVia,
                        savedFolder = savedFolder,
                        cancelled = false,
                        completed = true,
                        ok = ok,
                        error = errorMsg,
                        startedAt = startedAt,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        } else {
            if (wasCancelled) {
                if (repo.activeOutgoing.value?.transferId == transferId) {
                    repo.setOutgoing(null)
                }
            } else {
                repo.setOutgoing(
                    OutgoingBeamState(
                        transferId = transferId,
                        targetDeviceId = target.deviceId,
                        targetName = target.name,
                        filename = filename,
                        pct = if (ok) 100 else 0,
                        via = chosenVia,
                        savedFolder = savedFolder,
                        completed = true,
                        ok = ok,
                        error = errorMsg,
                    )
                )
            }
        }

        repo.addHistory(
            TransferHistoryItem(
                id = transferId,
                direction = "out",
                peerName = target.name,
                filename = filename,
                kind = kind,
                sizeBytes = sizeBytes,
                via = chosenVia,
                savedPath = savedPath.ifBlank { null },
                savedFolder = savedFolder,
                autoOpened = autoOpened == true,
                ok = ok,
                error = errorMsg,
            )
        )

        return if (ok) {
            Result.success(uploadResp!!)
        } else {
            Result.failure(IllegalStateException(errorMsg ?: "Transfer failed"))
        }
    }

    private fun uploadToVault(
        transferId: String,
        filename: String,
        mime: String,
        targetId: String,
        sizeBytes: Long,
        openStream: () -> InputStream,
        onProgress: (Long, Long) -> Unit,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Result<UploadResponse> {
        var lastError: Throwable = IllegalStateException("No custom relay configured")
        val urls = config.vaultUploadUrls()
        urls.forEachIndexed { idx, url ->
            val client = if (idx == 0) lanClient else fallbackClient
            val res = streamUpload(
                client = client,
                url = url,
                transferId = transferId,
                filename = filename,
                mime = mime,
                targetId = targetId,
                sizeBytes = sizeBytes,
                via = ProtocolConstants.VIA_HOMESERVER_VAULT,
                openStream = openStream,
                onProgress = onProgress,
                extraHeaders = extraHeaders,
            )
            if (res.isSuccess) return res
            lastError = res.exceptionOrNull() ?: lastError
        }
        return Result.failure(lastError)
    }

    private fun streamUpload(
        client: OkHttpClient,
        url: String,
        transferId: String,
        filename: String,
        mime: String,
        targetId: String,
        sizeBytes: Long,
        via: String,
        openStream: () -> InputStream,
        onProgress: (Long, Long) -> Unit,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Result<UploadResponse> = runCatching {
        val body = StreamingInputBody(
            mediaType = mime.toMediaTypeOrNull(),
            contentLen = if (sizeBytes > 0) sizeBytes else -1L,
            openStream = openStream,
            onProgress = onProgress,
            isCancelled = { cancelRequested.get() || itemSkipRequested.get() },
        )
        val reqBuilder = Request.Builder()
            .url(url)
            .header(ProtocolConstants.HEADER_TOKEN, authTokenFor(targetId, via))
            .header(ProtocolConstants.HEADER_TRANSFER_ID, transferId)
            .header(ProtocolConstants.HEADER_FILENAME, NetworkUtils.encodeHeaderValue(filename))
            .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
            .header(ProtocolConstants.HEADER_TARGET_ID, targetId)
            .header(ProtocolConstants.HEADER_MIME, mime)
        for ((k, v) in extraHeaders) {
            reqBuilder.header(k, v)
        }
        val call = client.newCall(reqBuilder.post(body).build())
        activeCall = call
        try {
            call.execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code}: $respBody")
                }
                val parsed = runCatching { json.decodeFromString<UploadResponse>(respBody) }.getOrNull()
                parsed ?: UploadResponse(
                    ok = true,
                    transferId = transferId,
                    filename = filename,
                    savedPath = "",
                    sizeBytes = sizeBytes,
                    via = via,
                )
            }
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private class StreamingInputBody(
        private val mediaType: MediaType?,
        private val contentLen: Long,
        private val openStream: () -> InputStream,
        private val onProgress: (Long, Long) -> Unit,
        private val isCancelled: () -> Boolean = { false },
    ) : RequestBody() {
        override fun contentType(): MediaType? = mediaType
        override fun contentLength(): Long = contentLen

        override fun writeTo(sink: BufferedSink) {
            val buf = ByteArray(65_536)
            var sent = 0L
            openStream().use { input ->
                while (true) {
                    if (isCancelled()) throw java.io.IOException("Transfer cancelled")
                    val n = input.read(buf)
                    if (n <= 0) break
                    sink.write(buf, 0, n)
                    sent += n
                    onProgress(sent, contentLen)
                }
            }
            sink.flush()
        }
    }

    private fun recordActiveRouteFromSend(target: DeviceRecord, routeVia: String) {
        if (!target.paired) return
        val viaTs = routeVia == ProtocolConstants.VIA_DIRECT_TAILSCALE
        if (viaTs) {
            repo.evictStaleDiscoveredPeer(target.deviceId)
        }
        if (!target.online || target.route != routeVia) {
            repo.updatePolledReachability(
                deviceId = target.deviceId,
                online = true,
                rttMs = null,
                viaTailscale = viaTs,
            )
        }
    }

    companion object {
        private const val TAG = "BeamTransferEngine"
        const val LAN_CONNECT_TIMEOUT_MS = 850L
        const val TAILSCALE_CONNECT_TIMEOUT_MS = 5_000L

        fun isTimeoutFailure(err: Throwable?): Boolean {
            if (err == null) return false
            if (err is SocketTimeoutException || err is InterruptedIOException) return true
            val msg = err.message?.lowercase().orEmpty()
            return msg.contains("timeout") || msg.contains("timed out")
        }

        fun orderPeerHosts(
            lanIp: String,
            tailscaleIp: String,
            preferTailscale: Boolean,
        ): List<String> = buildList {
            val cleanLan = lanIp.trim().takeIf { it.isNotBlank() }
            val cleanTs = tailscaleIp.trim().takeIf { it.isNotBlank() }
            if (preferTailscale) {
                if (cleanTs != null) add(cleanTs)
                if (cleanLan != null && cleanLan != cleanTs) add(cleanLan)
            } else {
                if (cleanLan != null) add(cleanLan)
                if (cleanTs != null && cleanTs != cleanLan) add(cleanTs)
            }
        }

        /**
         * Builds direct HTTP endpoints for a peer. For any PAIRED peer with a valid port,
         * ALWAYS populates both LAN and Tailscale endpoints regardless of stale target.online!
         */
        fun buildDirectEndpoints(
            target: DeviceRecord,
            path: String,
        ): List<Pair<String, String>> {
            if (target.isAlwaysOn || target.httpPort <= 0) return emptyList()
            if (!target.paired && !target.online) return emptyList()
            val preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank()
            return buildList {
                if (preferTailscale && target.tailscaleIp.isNotBlank()) {
                    add(ProtocolConstants.VIA_DIRECT_TAILSCALE to "http://${target.tailscaleIp}:${target.httpPort}$path")
                }
                if (target.lanIp.isNotBlank()) {
                    add(ProtocolConstants.VIA_DIRECT_LAN to "http://${target.lanIp}:${target.httpPort}$path")
                }
                if (!preferTailscale && target.tailscaleIp.isNotBlank()) {
                    add(ProtocolConstants.VIA_DIRECT_TAILSCALE to "http://${target.tailscaleIp}:${target.httpPort}$path")
                }
            }
        }

        fun matchesRemoteCancel(
            activeBatchId: String?,
            activeTransferId: String?,
            payload: BatchCancelPayload,
        ): Boolean {
            if (activeBatchId.isNullOrBlank() && activeTransferId.isNullOrBlank()) return false
            val batchMatch = payload.batchId.isNotBlank() && payload.batchId == activeBatchId
            val tid = payload.transferId?.takeIf { it.isNotBlank() }
            val transferMatch = tid != null && (tid == activeTransferId || tid == activeBatchId)
            return batchMatch || transferMatch
        }
    }
}
