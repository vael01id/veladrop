package com.veladrop.app.net

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.OutgoingBeamState
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.protocol.AuthCertResponse
import com.veladrop.app.protocol.BatchAnnounceItem
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.BatchCancelPayload
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.GuestRequestPayload
import com.veladrop.app.protocol.GuestRequestResponse
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PeerClipboardRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.UploadChunkResponse
import com.veladrop.app.protocol.UploadResponse
import com.veladrop.app.protocol.UploadStatusResponse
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
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLPeerUnverifiedException

class BeamTransferEngine(
    private val context: Context,
    private val config: VelaConfig,
    private val repo: VelaRepository,
    private val wsClient: VelaWsClient,
) {
    private val json = ProtocolConstants.json
    private val sharedPool = ConnectionPool(5, 30, TimeUnit.SECONDS)
    private val pinnedClients = ConcurrentHashMap<String, OkHttpClient>()

    private data class ResolvedEndpoint(
        val via: String,
        val host: String,
        val url: String,
        val client: OkHttpClient,
        val isTls: Boolean,
        val pinnedFingerprint: String,
    )

    private fun pinnedClientFor(
        fingerprint: String,
        isTailscale: Boolean,
        isJson: Boolean,
    ): OkHttpClient {
        val norm = VelaTlsManager.normalizeFingerprint(fingerprint)
        val key = "$norm|$isTailscale|$isJson"
        return pinnedClients.computeIfAbsent(key) {
            val base = when {
                isJson && isTailscale -> tailscaleJsonClient
                isJson -> lanJsonClient
                isTailscale -> fallbackClient
                else -> lanClient
            }
            val (sslCtx, tm) = VelaTlsManager.createPinnedSslContext(norm)
            base.newBuilder()
                .sslSocketFactory(sslCtx.socketFactory, tm)
                .hostnameVerifier(VelaTlsManager.createPinnedHostnameVerifier(norm))
                .build()
        }
    }

    /**
     * Resolves a paired peer's pinned TLS fingerprint & httpsPort.
     * - If already pinned, returns immutable pin immediately (NEVER downgrades).
     * - If legacy unpinned (empty certFingerprint), upgrades smoothly via authenticated GET /auth/cert
     *   followed by a pinned HTTPS handshake verification, then locks & persists the pin.
     */
    private fun resolvePeerTlsPin(target: DeviceRecord): Pair<String, Int> {
        val paired = repo.getPairedPeer(target.deviceId)
        val existingFp = VelaTlsManager.normalizeFingerprint(paired?.certFingerprint)
        if (VelaTlsManager.isValidFingerprint(existingFp)) {
            val port = paired?.httpsPort?.takeIf { it in 1..65535 }
                ?: target.httpsPort.takeIf { it in 1..65535 }
                ?: (target.httpPort + ProtocolConstants.HTTPS_PORT_OFFSET)
            return existingFp to port
        }
        if (paired == null || target.httpPort <= 0) return "" to 0

        val hosts = orderPeerHosts(
            lanIp = target.lanIp.ifBlank { paired.lanIp },
            tailscaleIp = target.tailscaleIp.ifBlank { paired.tailscaleIp },
            preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank(),
        )
        for (host in hosts) {
            val isTs = NetworkUtils.isTailscaleIp(host)
            val httpClient = if (isTs) tailscaleJsonClient else lanJsonClient
            val upgraded = runCatching {
                val req = Request.Builder()
                    .url("http://$host:${target.httpPort}${ProtocolConstants.PATH_AUTH_CERT}")
                    .header("Authorization", "Bearer ${paired.sharedSecret}")
                    .header(ProtocolConstants.HEADER_TOKEN, paired.sharedSecret)
                    .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val parsed = json.decodeFromString<AuthCertResponse>(body)
                    if (!parsed.ok || parsed.deviceId != paired.deviceId) return@use null
                    val fp = VelaTlsManager.normalizeFingerprint(parsed.certFingerprint)
                    if (!VelaTlsManager.isValidFingerprint(fp)) return@use null
                    val httpsPort = parsed.httpsPort.takeIf { it in 1..65535 }
                        ?: (target.httpPort + ProtocolConstants.HTTPS_PORT_OFFSET)
                    fp to httpsPort
                }
            }.getOrNull() ?: continue

            val (candidateFp, candidateHttpsPort) = upgraded
            // Verify over actual HTTPS connection with strict pin before locking!
            val verifiedOverHttps = runCatching {
                val tlsClient = pinnedClientFor(candidateFp, isTs, isJson = true)
                val req = Request.Builder()
                    .url("https://$host:$candidateHttpsPort${ProtocolConstants.PATH_AUTH_CERT}")
                    .header("Authorization", "Bearer ${paired.sharedSecret}")
                    .header(ProtocolConstants.HEADER_TOKEN, paired.sharedSecret)
                    .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                    .get()
                    .build()
                tlsClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val parsed = json.decodeFromString<AuthCertResponse>(resp.body?.string().orEmpty())
                    parsed.ok && parsed.deviceId == paired.deviceId &&
                        VelaTlsManager.normalizeFingerprint(parsed.certFingerprint) == candidateFp
                }
            }.getOrDefault(false)

            if (verifiedOverHttps) {
                repo.lockPeerTlsPin(paired.deviceId, candidateHttpsPort, candidateFp)
                Log.i(TAG, "Locked TLS pin for ${paired.name} (https=:$candidateHttpsPort fp=${candidateFp.take(12)}…)")
                return candidateFp to candidateHttpsPort
            }
        }
        return "" to 0
    }

    private fun buildAuthenticatedEndpoints(
        target: DeviceRecord,
        path: String,
        isJson: Boolean,
    ): List<ResolvedEndpoint> {
        if (target.isAlwaysOn || target.httpPort <= 0) return emptyList()
        if (!target.paired && !target.online) return emptyList()
        val (pinnedFp, httpsPort) = resolvePeerTlsPin(target)
        val useTls = VelaTlsManager.isValidFingerprint(pinnedFp) && httpsPort in 1..65535
        val preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank()
        val hosts = orderPeerHosts(target.lanIp, target.tailscaleIp, preferTailscale)
        return hosts.map { host ->
            val isTs = NetworkUtils.isTailscaleIp(host)
            val via = if (isTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN
            if (useTls) {
                ResolvedEndpoint(
                    via = via,
                    host = host,
                    url = "https://$host:$httpsPort$path",
                    client = pinnedClientFor(pinnedFp, isTs, isJson),
                    isTls = true,
                    pinnedFingerprint = pinnedFp,
                )
            } else {
                val client = when {
                    isJson && isTs -> tailscaleJsonClient
                    isJson -> lanJsonClient
                    isTs -> fallbackClient
                    else -> lanClient
                }
                ResolvedEndpoint(
                    via = via,
                    host = host,
                    url = "http://$host:${target.httpPort}$path",
                    client = client,
                    isTls = false,
                    pinnedFingerprint = "",
                )
            }
        }
    }

    private fun addAuthHeaders(builder: Request.Builder, token: String): Request.Builder {
        builder.header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
        if (token.isNotBlank()) {
            builder.header(ProtocolConstants.HEADER_TOKEN, token)
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    private fun wrapPinError(err: Throwable): Throwable =
        if (VelaTlsManager.isPinMismatchError(err)) {
            SSLPeerUnverifiedException("TLS_PIN_MISMATCH")
        } else err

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

    private val fallbackClient = lanClient.newBuilder()
        .connectTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val lanJsonClient = lanClient.newBuilder()
        .retryOnConnectionFailure(false)
        .connectTimeout(LAN_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(1800, TimeUnit.MILLISECONDS)
        .build()

    private val tailscaleJsonClient = lanClient.newBuilder()
        .retryOnConnectionFailure(false)
        .connectTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TAILSCALE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(5500, TimeUnit.MILLISECONDS)
        .build()

    private val probeClient = lanClient.newBuilder()
        .retryOnConnectionFailure(false)
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(2800, TimeUnit.MILLISECONDS)
        .build()

    fun trimIdleMemory() {
        runCatching { sharedPool.evictAll() }
    }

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
                .header("Authorization", "Bearer $sharedSecret")
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                when {
                    resp.code == 401 -> false
                    resp.code == 400 || resp.code == 426 || resp.isSuccessful -> true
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
        val relPath: String? = null,
        val mime: String,
        val kind: String,
        val sizeBytes: Long,
        val thumbUri: Uri?,
        val openStream: () -> InputStream,
        val readChunk: ((offset: Long, maxLen: Int) -> ByteArray)? = null,
    )

    private fun fileChunkReader(file: File): (Long, Int) -> ByteArray = { offset, maxLen ->
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val remaining = (raf.length() - offset).coerceAtLeast(0L)
            val toRead = minOf(maxLen.toLong(), remaining).toInt()
            val buf = ByteArray(toRead)
            var total = 0
            while (total < toRead) {
                val n = raf.read(buf, total, toRead - total)
                if (n <= 0) break
                total += n
            }
            if (total == toRead) buf else buf.copyOf(total)
        }
    }

    private fun uriChunkReader(uri: Uri): (Long, Int) -> ByteArray = { offset, maxLen ->
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { fd ->
                FileInputStream(fd.fileDescriptor).use { fis ->
                    fis.channel.position(offset)
                    val buf = ByteArray(maxLen)
                    var total = 0
                    while (total < maxLen) {
                        val n = fis.read(buf, total, maxLen - total)
                        if (n <= 0) break
                        total += n
                    }
                    if (total == maxLen) buf else buf.copyOf(total)
                }
            }
        } else {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open content URI")
            stream.use { input ->
                var skipped = 0L
                val skipBuf = ByteArray(65_536)
                while (skipped < offset) {
                    val toSkip = minOf(skipBuf.size.toLong(), offset - skipped).toInt()
                    val n = input.read(skipBuf, 0, toSkip)
                    if (n <= 0) break
                    skipped += n
                }
                val buf = ByteArray(maxLen)
                var total = 0
                while (total < maxLen) {
                    val n = input.read(buf, total, maxLen - total)
                    if (n <= 0) break
                    total += n
                }
                if (total == maxLen) buf else buf.copyOf(total)
            }
        }
    }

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
        // Snapshot ALL active transfer state BEFORE cancelling activeCall so IO-thread
        // finally cleanup can never zero out activeBatchTarget / activeItemTransferId first.
        val curBatch = activeBatchId
        val curItem = activeItemTransferId
        val target = activeBatchTarget
        val spec = planCancelNotice(
            requestedBatchId = batchId,
            activeBatchId = curBatch,
            activeItemTransferId = curItem,
        )
        val matchesActive = (curBatch != null || curItem != null) &&
            (batchId == null || curBatch == batchId || curItem == batchId)
        if (matchesActive) {
            cancelRequested.set(true)
            itemSkipRequested.set(true)
            runCatching { activeCall?.cancel() }
        }

        val resolvedBatchId = batchId ?: curBatch ?: curItem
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
        if (target != null && spec != null) {
            withContext(Dispatchers.IO) {
                sendBatchCancelNotice(
                    batchId = spec.batchId,
                    target = target,
                    scope = spec.scope,
                    transferId = spec.transferId,
                    reason = spec.reason,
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
            val targetRecord = dev ?: DeviceRecord(
                deviceId = peerId,
                name = paired?.name ?: peerId,
                kind = paired?.kind ?: "pc",
                online = true,
                paired = true,
                lanIp = lanIp,
                tailscaleIp = tsIp,
                httpPort = port,
                httpsPort = paired?.httpsPort ?: 0,
                certFingerprint = paired?.certFingerprint.orEmpty(),
            )
            runCatching {
                postJsonToAuthenticatedPeer(
                    target = targetRecord,
                    path = if (batchId.isBlank()) ProtocolConstants.PATH_BEAM_CANCEL else ProtocolConstants.PATH_BATCH_CANCEL,
                    bodyJson = payload,
                    token = token,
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
            postJsonToAuthenticatedPeer(
                target = target,
                path = if (batchId.isBlank()) ProtocolConstants.PATH_BEAM_CANCEL else ProtocolConstants.PATH_BATCH_CANCEL,
                bodyJson = payload,
                token = token,
            )
        }
    }

    suspend fun sendFile(file: File, target: DeviceRecord, relPath: String? = null): Result<UploadResponse> = withContext(Dispatchers.IO) {
        val mime = NetworkUtils.guessMimeFromName(file.name)
        val kind = if (mime.startsWith("image/")) "image" else "file"
        val thumb = if (kind == "image") NetworkUtils.createImageThumbBase64(context.contentResolver, Uri.fromFile(file)) else null
        executeFileTransfer(
            filename = file.name,
            relPath = relPath,
            mime = mime,
            kind = kind,
            sizeBytes = file.length(),
            thumbBase64 = thumb,
            target = target,
            openStream = { FileInputStream(file) },
            readChunk = fileChunkReader(file),
        )
    }

    suspend fun sendGuestUri(uri: Uri, target: DeviceRecord): Result<UploadResponse> = withContext(Dispatchers.IO) {
        val (name, mime, size) = NetworkUtils.resolveUriMetadata(context.contentResolver, uri)
        val transferId = UUID.randomUUID().toString()
        val host = target.lanIp.takeIf { it.isNotBlank() } ?: target.tailscaleIp
        if (host.isBlank() || target.httpPort <= 0) {
            return@withContext Result.failure(IllegalStateException("Guest device unreachable"))
        }
        val reqPayload = json.encodeToString(
            GuestRequestPayload(
                transferId = transferId,
                fromDeviceId = config.deviceId,
                fromName = config.deviceName,
                fromPlatform = "android",
                fileName = name,
                fileSize = size.coerceAtLeast(0L),
                mimeType = mime,
            ),
        )
        val guestClient = lanJsonClient.newBuilder()
            .connectTimeout(4_000L, TimeUnit.MILLISECONDS)
            .readTimeout(50_000L, TimeUnit.MILLISECONDS)
            .callTimeout(55_000L, TimeUnit.MILLISECONDS)
            .build()

        val approval = runCatching {
            val req = Request.Builder()
                .url("http://$host:${target.httpPort}${ProtocolConstants.PATH_GUEST_REQUEST}")
                .post(reqPayload.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                .build()
            guestClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<GuestRequestResponse>(body) }.getOrNull()
                if (!resp.isSuccessful || parsed == null || !parsed.ok || !parsed.accepted || parsed.guestToken.isBlank()) {
                    throw IllegalStateException(parsed?.error ?: "HTTP ${resp.code}")
                }
                parsed
            }
        }.getOrElse { err ->
            return@withContext Result.failure(err)
        }

        val isTs = NetworkUtils.isTailscaleIp(host)
        val via = if (isTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN
        val fp = VelaTlsManager.normalizeFingerprint(approval.certFingerprint)
        val useTls = VelaTlsManager.isValidFingerprint(fp)
        val httpsPort = approval.httpsPort.takeIf { it in 1..65535 } ?: (target.httpPort + ProtocolConstants.HTTPS_PORT_OFFSET)
        val uploadUrl = if (useTls) {
            "https://$host:$httpsPort${ProtocolConstants.PATH_PEER_UPLOAD}"
        } else {
            "http://$host:${target.httpPort}${ProtocolConstants.PATH_PEER_UPLOAD}"
        }
        val uploadClient = if (useTls) {
            pinnedClientFor(fp, isTs, isJson = false)
        } else if (isTs) {
            fallbackClient
        } else {
            lanClient
        }

        repo.setOutgoing(
            OutgoingBeamState(
                transferId = transferId,
                targetDeviceId = target.deviceId,
                targetName = target.name,
                filename = name,
                pct = 5,
                via = via,
            ),
        )

        val encodedName = NetworkUtils.encodeHeaderValue(name)
        val res = runCatching {
            val body = StreamingInputBody(
                mediaType = mime.toMediaTypeOrNull(),
                contentLen = if (size > 0L) size else -1L,
                openStream = {
                    context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Cannot open content URI")
                },
                onProgress = { sent, total ->
                    val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(1, 99) else 50
                    repo.setOutgoing(
                        OutgoingBeamState(
                            transferId = transferId,
                            targetDeviceId = target.deviceId,
                            targetName = target.name,
                            filename = name,
                            pct = pct,
                            via = via,
                        ),
                    )
                },
            )
            val req = Request.Builder()
                .url(uploadUrl)
                .header("Authorization", "Bearer ${approval.guestToken}")
                .header(ProtocolConstants.HEADER_TOKEN, approval.guestToken)
                .header(ProtocolConstants.HEADER_TRANSFER_ID, transferId)
                .header(ProtocolConstants.HEADER_FILENAME, encodedName)
                .header(ProtocolConstants.HEADER_FILE_NAME, encodedName)
                .header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
                .header(ProtocolConstants.HEADER_TARGET_ID, target.deviceId)
                .header(ProtocolConstants.HEADER_MIME, mime)
                .header(ProtocolConstants.HEADER_MIME_TYPE, mime)
                .post(body)
                .build()
            uploadClient.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: $respBody")
                runCatching { json.decodeFromString<UploadResponse>(respBody) }.getOrNull()
                    ?: UploadResponse(ok = true, transferId = transferId, filename = name, sizeBytes = size, via = via)
            }
        }
        val finalErr = res.exceptionOrNull()?.let { wrapPinError(it) }
        val ok = res.isSuccess && res.getOrNull()?.ok == true
        repo.setOutgoing(
            OutgoingBeamState(
                transferId = transferId,
                targetDeviceId = target.deviceId,
                targetName = target.name,
                filename = name,
                pct = if (ok) 100 else 0,
                via = via,
                completed = true,
                ok = ok,
                error = if (ok) null else (finalErr?.message ?: "Guest send failed"),
            ),
        )
        if (ok) Result.success(res.getOrThrow()) else Result.failure(finalErr ?: IllegalStateException("Guest send failed"))
    }

    suspend fun sendUri(uri: Uri, target: DeviceRecord, relPath: String? = null): Result<UploadResponse> = withContext(Dispatchers.IO) {
        val (name, mime, size) = NetworkUtils.resolveUriMetadata(context.contentResolver, uri)
        val kind = if (mime.startsWith("image/")) "image" else "file"
        val thumb = if (kind == "image") NetworkUtils.createImageThumbBase64(context.contentResolver, uri) else null
        executeFileTransfer(
            filename = name,
            relPath = relPath,
            mime = mime,
            kind = kind,
            sizeBytes = size,
            thumbBase64 = thumb,
            target = target,
            openStream = {
                context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot open content URI")
            },
            readChunk = uriChunkReader(uri),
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
                readChunk = fileChunkReader(f),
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
                readChunk = uriChunkReader(uri),
            )
        }
        executeBatchEntries(entries, target)
    }

    suspend fun sendBatchFolderItems(items: List<FolderWalkItem>, target: DeviceRecord): Result<Int> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext Result.failure(IllegalStateException("Folder is empty"))
        if (items.size == 1) {
            val single = items.first()
            return@withContext sendUri(single.uri, target, relPath = single.relPath).map { 1 }
        }
        val entries = items.mapIndexed { idx, item ->
            val kind = if (item.mime.startsWith("image/")) "image" else "file"
            BatchSourceEntry(
                index = idx,
                transferId = UUID.randomUUID().toString(),
                filename = item.filename,
                relPath = item.relPath,
                mime = item.mime,
                kind = kind,
                sizeBytes = item.sizeBytes.coerceAtLeast(0L),
                thumbUri = if (item.mime.startsWith("image/") || item.mime.startsWith("video/")) item.uri else null,
                openStream = {
                    context.contentResolver.openInputStream(item.uri)
                        ?: throw IllegalStateException("Cannot open folder file URI")
                },
                readChunk = uriChunkReader(item.uri),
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
        resetCancelFlags(cancelRequested, itemSkipRequested, remoteBatchCancelled)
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
                relPath = e.relPath,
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
                postJsonToAuthenticatedPeer(
                    target = target,
                    path = ProtocolConstants.PATH_BATCH_ANNOUNCE,
                    bodyJson = announcePayload,
                    token = token,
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

                val batchHeaders = buildMap {
                    put(ProtocolConstants.HEADER_BATCH_ID, batchId)
                    put(ProtocolConstants.HEADER_BATCH_INDEX, entry.index.toString())
                    put(ProtocolConstants.HEADER_BATCH_TOTAL, totalFiles.toString())
                    put(ProtocolConstants.HEADER_BATCH_TOTAL_BYTES, totalBytes.toString())
                    entry.relPath?.takeIf { it.isNotBlank() }?.let {
                        put(ProtocolConstants.HEADER_REL_PATH, NetworkUtils.encodeRelativePathHeader(it))
                    }
                }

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
                    readChunk = entry.readChunk,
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
            resetCancelFlags(cancelRequested, itemSkipRequested, remoteBatchCancelled)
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
        readChunk: ((offset: Long, maxLen: Int) -> ByteArray)? = null,
        onProgress: (Long, Long) -> Unit,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Result<UploadResponse>, String> {
        var result: Result<UploadResponse>? = null
        var chosenVia = ProtocolConstants.VIA_DIRECT_LAN

        if (sizeBytes > ProtocolConstants.CHUNK_THRESHOLD_BYTES && readChunk != null) {
            val chunkedRes = uploadChunkedDirect(
                transferId = transferId,
                filename = filename,
                mime = mime,
                sizeBytes = sizeBytes,
                target = target,
                readChunk = readChunk,
                onProgress = onProgress,
                extraHeaders = extraHeaders,
            )
            if (chunkedRes != null) {
                return chunkedRes
            }
        }

        val directEndpoints = buildAuthenticatedEndpoints(target, ProtocolConstants.PATH_PEER_UPLOAD, isJson = false)
        for (ep in directEndpoints) {
            if (cancelRequested.get() || itemSkipRequested.get()) break
            val attempt = streamUpload(
                client = ep.client,
                url = ep.url,
                transferId = transferId,
                filename = filename,
                mime = mime,
                targetId = target.deviceId,
                sizeBytes = sizeBytes,
                via = ep.via,
                openStream = openStream,
                onProgress = onProgress,
                extraHeaders = extraHeaders,
            )
            if (attempt.isSuccess) {
                result = attempt
                chosenVia = ep.via
                recordActiveRouteFromSend(target, ep.via)
                break
            } else {
                val err = attempt.exceptionOrNull()
                if (VelaTlsManager.isPinMismatchError(err)) {
                    Log.e(TAG, "TLS_PIN_MISMATCH for ${target.name} on ${ep.via} — aborting transfer")
                    return Result.failure<UploadResponse>(SSLPeerUnverifiedException("TLS_PIN_MISMATCH")) to ep.via
                }
                val errMsg = err?.message.orEmpty()
                Log.w(TAG, "${ep.via} direct failed ($errMsg)")
                result = attempt
                if (errMsg.contains("HTTP 409")) break
            }
        }

        val pinMismatch = VelaTlsManager.isPinMismatchError(result?.exceptionOrNull())
        val rejectedByReceiver = result?.exceptionOrNull()?.message?.contains("HTTP 409") == true
        if (!pinMismatch && !cancelRequested.get() && !itemSkipRequested.get() && !rejectedByReceiver && (result == null || result.isFailure) && config.vaultUploadUrls().isNotEmpty()) {
            chosenVia = ProtocolConstants.VIA_HOMESERVER_VAULT
            result = uploadToVault(transferId, filename, mime, target.deviceId, sizeBytes, openStream, onProgress, extraHeaders)
        }

        val finalRes = result ?: Result.failure(
            IllegalStateException(if (cancelRequested.get() || itemSkipRequested.get()) "Cancelled" else "Device offline or unreachable"),
        )
        return finalRes to chosenVia
    }

    /**
     * Resumable 4 MB chunked transfer for files > 25 MB over strictly pinned HTTPS.
     * Queries /beam/upload-status, streams 4 MB chunks with SHA-256 verification, handles 409/422,
     * and automatically fails over between LAN <-> Tailscale on socket errors resuming from exact offset.
     */
    private fun uploadChunkedDirect(
        transferId: String,
        filename: String,
        mime: String,
        sizeBytes: Long,
        target: DeviceRecord,
        readChunk: (offset: Long, maxLen: Int) -> ByteArray,
        onProgress: (Long, Long) -> Unit,
        extraHeaders: Map<String, String>,
    ): Pair<Result<UploadResponse>, String>? {
        val statusEndpoints = buildAuthenticatedEndpoints(
            target = target,
            path = "${ProtocolConstants.PATH_UPLOAD_STATUS}?transferId=${NetworkUtils.encodeHeaderValue(transferId)}",
            isJson = true,
        )
        val chunkEndpoints = buildAuthenticatedEndpoints(
            target = target,
            path = ProtocolConstants.PATH_UPLOAD_CHUNK,
            isJson = false,
        )
        if (chunkEndpoints.isEmpty() || statusEndpoints.size != chunkEndpoints.size) return null

        val token = authTokenFor(target.deviceId, ProtocolConstants.VIA_DIRECT_LAN)
        val encodedName = NetworkUtils.encodeHeaderValue(filename)
        val backoffsMs = longArrayOf(350L, 800L, 1500L, 2500L, 3500L, 5000L)

        var routeIdx = 0
        var offset = 0L
        var needStatusSync = true
        var consecutiveNetErrors = 0
        var hashRetries = 0
        var lastVia = chunkEndpoints[0].via

        while (!cancelRequested.get() && !itemSkipRequested.get()) {
            val statusEp = statusEndpoints[routeIdx]
            val chunkEp = chunkEndpoints[routeIdx]
            lastVia = chunkEp.via

            if (needStatusSync) {
                val statusResult = runCatching {
                    val req = addAuthHeaders(Request.Builder().url(statusEp.url).get(), token)
                        .header(ProtocolConstants.HEADER_TRANSFER_ID, transferId)
                        .build()
                    val call = statusEp.client.newCall(req)
                    activeCall = call
                    try {
                        call.execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            if (resp.code == 404) {
                                // Peer doesn't implement chunked upload; fall back cleanly only on legacy 404 at offset 0
                                return@use null to 404
                            }
                            if (!resp.isSuccessful) {
                                throw IllegalStateException("HTTP ${resp.code}: $body")
                            }
                            val parsed = runCatching { json.decodeFromString<UploadStatusResponse>(body) }.getOrNull()
                            val headerBytes = resp.header(ProtocolConstants.HEADER_RECEIVED_BYTES)?.toLongOrNull()
                            val synced = parsed ?: UploadStatusResponse(
                                ok = true,
                                transferId = transferId,
                                receivedBytes = headerBytes ?: 0L,
                                totalSize = sizeBytes,
                                completed = false,
                            )
                            synced to resp.code
                        }
                    } finally {
                        if (activeCall === call) activeCall = null
                    }
                }
                val err = statusResult.exceptionOrNull()
                if (err != null) {
                    if (VelaTlsManager.isPinMismatchError(err)) {
                        return Result.failure<UploadResponse>(SSLPeerUnverifiedException("TLS_PIN_MISMATCH")) to lastVia
                    }
                    consecutiveNetErrors++
                    if (consecutiveNetErrors > backoffsMs.size || cancelRequested.get() || itemSkipRequested.get()) {
                        return Result.failure<UploadResponse>(wrapPinError(err)) to lastVia
                    }
                    Log.w(TAG, "Chunk status probe failed on ${statusEp.via} (${err.message}); rotating route & retrying")
                    runCatching { Thread.sleep(backoffsMs[(consecutiveNetErrors - 1).coerceAtMost(backoffsMs.lastIndex)]) }
                    routeIdx = (routeIdx + 1) % chunkEndpoints.size
                    continue
                }
                val (status, code) = statusResult.getOrNull()!!
                if (code == 404 && offset == 0L) {
                    return null
                }
                if (status != null) {
                    if (status.completed) {
                        onProgress(sizeBytes, sizeBytes)
                        recordActiveRouteFromSend(target, chunkEp.via)
                        return Result.success(
                            UploadResponse(
                                ok = true,
                                transferId = transferId,
                                filename = filename,
                                savedPath = "",
                                sizeBytes = sizeBytes,
                                via = chunkEp.via,
                            ),
                        ) to chunkEp.via
                    }
                    offset = status.receivedBytes.coerceIn(0L, sizeBytes)
                    onProgress(offset, sizeBytes)
                }
                needStatusSync = false
            }

            if (offset >= sizeBytes) {
                needStatusSync = true
                continue
            }

            val chunkLen = minOf(ProtocolConstants.CHUNK_SIZE_BYTES.toLong(), sizeBytes - offset).toInt()
            val chunkBytes = try {
                readChunk(offset, chunkLen)
            } catch (readErr: Exception) {
                return Result.failure<UploadResponse>(readErr) to lastVia
            }
            if (chunkBytes.isEmpty()) {
                return Result.failure<UploadResponse>(IllegalStateException("Unexpected EOF at offset $offset")) to lastVia
            }
            val chunkSha = NetworkUtils.sha256HexBytes(chunkBytes)

            val chunkAttempt = runCatching {
                val body = object : RequestBody() {
                    override fun contentType(): MediaType? = "application/octet-stream".toMediaTypeOrNull()
                    override fun contentLength(): Long = chunkBytes.size.toLong()
                    override fun writeTo(sink: BufferedSink) {
                        var pos = 0
                        val step = 65_536
                        while (pos < chunkBytes.size) {
                            if (cancelRequested.get() || itemSkipRequested.get()) {
                                throw java.io.IOException("Transfer cancelled")
                            }
                            val n = minOf(step, chunkBytes.size - pos)
                            sink.write(chunkBytes, pos, n)
                            pos += n
                            onProgress(offset + pos, sizeBytes)
                        }
                        sink.flush()
                    }
                }
                val reqBuilder = addAuthHeaders(Request.Builder().url(chunkEp.url), token)
                    .header(ProtocolConstants.HEADER_TRANSFER_ID, transferId)
                    .header(ProtocolConstants.HEADER_FILE_NAME, encodedName)
                    .header(ProtocolConstants.HEADER_FILENAME, encodedName)
                    .header(ProtocolConstants.HEADER_TARGET_ID, target.deviceId)
                    .header(ProtocolConstants.HEADER_MIME_TYPE, mime)
                    .header(ProtocolConstants.HEADER_MIME, mime)
                    .header(ProtocolConstants.HEADER_TOTAL_SIZE, sizeBytes.toString())
                    .header(ProtocolConstants.HEADER_CHUNK_OFFSET, offset.toString())
                    .header(ProtocolConstants.HEADER_CHUNK_LENGTH, chunkBytes.size.toString())
                    .header(ProtocolConstants.HEADER_CHUNK_SHA256, chunkSha)
                for ((k, v) in extraHeaders) reqBuilder.header(k, v)

                val call = chunkEp.client.newCall(reqBuilder.post(body).build())
                activeCall = call
                try {
                    call.execute().use { resp ->
                        val respBody = resp.body?.string().orEmpty()
                        val parsed = runCatching { json.decodeFromString<UploadChunkResponse>(respBody) }.getOrNull()
                        resp.code to parsed
                    }
                } finally {
                    if (activeCall === call) activeCall = null
                }
            }

            val netErr = chunkAttempt.exceptionOrNull()
            if (netErr != null) {
                if (VelaTlsManager.isPinMismatchError(netErr)) {
                    return Result.failure<UploadResponse>(SSLPeerUnverifiedException("TLS_PIN_MISMATCH")) to lastVia
                }
                if (cancelRequested.get() || itemSkipRequested.get()) {
                    return Result.failure<UploadResponse>(IllegalStateException("Cancelled")) to lastVia
                }
                consecutiveNetErrors++
                if (consecutiveNetErrors > backoffsMs.size) {
                    return Result.failure<UploadResponse>(wrapPinError(netErr)) to lastVia
                }
                Log.w(TAG, "Chunk post failed at offset=$offset on ${chunkEp.via} (${netErr.message}); failing over & syncing status")
                runCatching { Thread.sleep(backoffsMs[(consecutiveNetErrors - 1).coerceAtMost(backoffsMs.lastIndex)]) }
                routeIdx = (routeIdx + 1) % chunkEndpoints.size
                needStatusSync = true
                continue
            }

            val (httpCode, parsedResp) = chunkAttempt.getOrNull()!!
            when (val decision = decideChunkResponse(httpCode, parsedResp, offset, chunkBytes.size, sizeBytes)) {
                is ChunkStepDecision.Complete -> {
                    consecutiveNetErrors = 0
                    hashRetries = 0
                    onProgress(sizeBytes, sizeBytes)
                    recordActiveRouteFromSend(target, chunkEp.via)
                    val r = decision.response
                    return Result.success(
                        UploadResponse(
                            ok = true,
                            transferId = transferId,
                            filename = r.filename.ifBlank { filename },
                            savedPath = r.savedPath,
                            savedFolder = r.savedFolder,
                            autoOpened = r.autoOpened,
                            sizeBytes = r.sizeBytes.takeIf { it > 0L } ?: sizeBytes,
                            via = chunkEp.via,
                        ),
                    ) to chunkEp.via
                }
                is ChunkStepDecision.Continue -> {
                    consecutiveNetErrors = 0
                    hashRetries = 0
                    offset = decision.nextOffset
                    onProgress(offset, sizeBytes)
                    recordActiveRouteFromSend(target, chunkEp.via)
                }
                is ChunkStepDecision.RetrySameChunk -> {
                    offset = decision.syncedOffset
                    onProgress(offset, sizeBytes)
                    if (httpCode == 422) {
                        hashRetries++
                        if (hashRetries > 4) {
                            return Result.failure<UploadResponse>(IllegalStateException("Repeated chunk SHA-256 mismatch")) to lastVia
                        }
                    }
                }
                is ChunkStepDecision.FailHard -> {
                    return Result.failure<UploadResponse>(IllegalStateException(decision.error)) to lastVia
                }
                is ChunkStepDecision.FailTransient -> {
                    consecutiveNetErrors++
                    if (consecutiveNetErrors > backoffsMs.size) {
                        return Result.failure<UploadResponse>(IllegalStateException(decision.error)) to lastVia
                    }
                    runCatching { Thread.sleep(backoffsMs[(consecutiveNetErrors - 1).coerceAtMost(backoffsMs.lastIndex)]) }
                    routeIdx = (routeIdx + 1) % chunkEndpoints.size
                    needStatusSync = true
                }
            }
        }
        return Result.failure<UploadResponse>(IllegalStateException("Cancelled")) to lastVia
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
            val endpoints = buildAuthenticatedEndpoints(peer, ProtocolConstants.PATH_PEER_CLIPBOARD, isJson = true)
            for (ep in endpoints) {
                val res = runCatching {
                    val req = addAuthHeaders(Request.Builder().url(ep.url), token)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                        .build()
                    ep.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                        true
                    }
                }
                if (VelaTlsManager.isPinMismatchError(res.exceptionOrNull())) {
                    Log.e(TAG, "TLS_PIN_MISMATCH during passive clipboard sync to ${peer.name}")
                    break
                }
                if (res.getOrDefault(false)) {
                    recordActiveRouteFromSend(peer, ep.via)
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
            val endpoints = buildAuthenticatedEndpoints(peer, ProtocolConstants.PATH_PEER_CLIPBOARD_IMAGE, isJson = false)
            for (ep in endpoints) {
                val res = runCatching {
                    val req = addAuthHeaders(Request.Builder().url(ep.url), token)
                        .header(ProtocolConstants.HEADER_MIME, mime)
                        .header(ProtocolConstants.HEADER_MIME_TYPE, mime)
                        .header(ProtocolConstants.HEADER_CLIP_HASH, hash)
                        .post(bytes.toRequestBody(mediaType))
                        .build()
                    ep.client.newCall(req).execute().use { it.isSuccessful }
                }
                if (VelaTlsManager.isPinMismatchError(res.exceptionOrNull())) {
                    Log.e(TAG, "TLS_PIN_MISMATCH during passive clipboard image sync to ${peer.name}")
                    break
                }
                if (res.getOrDefault(false)) {
                    recordActiveRouteFromSend(peer, ep.via)
                    syncedNames += peer.name
                    break
                }
            }
        }
        return syncedNames
    }

    suspend fun postJsonToAuthenticatedPeer(
        target: DeviceRecord,
        path: String,
        bodyJson: String,
        token: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val endpoints = buildAuthenticatedEndpoints(target, path, isJson = true)
        var lastErr: Throwable = IllegalStateException("Peer unreachable")
        for (ep in endpoints) {
            val res = runCatching {
                val req = addAuthHeaders(Request.Builder().url(ep.url), token)
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                    .build()
                ep.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                }
            }
            if (res.isSuccess) return@withContext Result.success(Unit)
            val err = res.exceptionOrNull() ?: lastErr
            if (VelaTlsManager.isPinMismatchError(err)) {
                return@withContext Result.failure(SSLPeerUnverifiedException("TLS_PIN_MISMATCH"))
            }
            lastErr = err
        }
        Result.failure(lastErr)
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

        val directCandidates = buildAuthenticatedEndpoints(target, ProtocolConstants.PATH_PEER_CLIPBOARD, isJson = true)
        var pinMismatch = false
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
            for (ep in directCandidates) {
                val res = runCatching {
                    val req = addAuthHeaders(Request.Builder().url(ep.url), token)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                        .build()
                    ep.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                        true
                    }
                }
                if (VelaTlsManager.isPinMismatchError(res.exceptionOrNull())) {
                    pinMismatch = true
                    err = "TLS_PIN_MISMATCH"
                    break
                }
                if (res.getOrDefault(false)) {
                    via = ep.via
                    ok = true
                    recordActiveRouteFromSend(target, ep.via)
                    break
                } else {
                    err = res.exceptionOrNull()?.message
                }
            }

            if (!ok && !pinMismatch) {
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

        if (!ok && !pinMismatch && config.vaultUploadUrls().isNotEmpty()) {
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
        relPath: String? = null,
        mime: String,
        kind: String,
        sizeBytes: Long,
        thumbBase64: String?,
        target: DeviceRecord,
        openStream: () -> InputStream,
        readChunk: ((offset: Long, maxLen: Int) -> ByteArray)? = null,
    ): Result<UploadResponse> {
        val transferId = UUID.randomUUID().toString()
        val isLargeSingle = sizeBytes >= 2L * 1024L * 1024L
        val startedAt = System.currentTimeMillis()
        resetCancelFlags(cancelRequested, itemSkipRequested, remoteBatchCancelled)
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

        val singleExtraHeaders = buildMap {
            relPath?.takeIf { it.isNotBlank() }?.let {
                put(ProtocolConstants.HEADER_REL_PATH, NetworkUtils.encodeRelativePathHeader(it))
            }
        }
        var wasCancelled = false
        var wasRemoteCancelled = false
        val (finalRes, chosenVia) = try {
            uploadSingleEntryDirectOrVault(
                transferId = transferId,
                filename = filename,
                mime = mime,
                sizeBytes = sizeBytes,
                target = target,
                openStream = openStream,
                readChunk = readChunk,
                onProgress = reportProgress,
                extraHeaders = singleExtraHeaders,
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
            wasCancelled = cancelRequested.get() || itemSkipRequested.get()
            wasRemoteCancelled = remoteBatchCancelled.get()
            resetCancelFlags(cancelRequested, itemSkipRequested, remoteBatchCancelled)
        }

        if (wasCancelled && !wasRemoteCancelled) {
            val singleSpec = planCancelNotice(
                requestedBatchId = transferId,
                activeBatchId = transferId,
                activeItemTransferId = transferId,
            )
            if (singleSpec != null) {
                runCatching {
                    kotlinx.coroutines.runBlocking {
                        sendBatchCancelNotice(
                            batchId = singleSpec.batchId,
                            target = target,
                            scope = singleSpec.scope,
                            transferId = singleSpec.transferId,
                            reason = singleSpec.reason,
                        )
                    }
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
        val token = authTokenFor(targetId, via)
        val encodedName = NetworkUtils.encodeHeaderValue(filename)
        val reqBuilder = addAuthHeaders(Request.Builder().url(url), token)
            .header(ProtocolConstants.HEADER_TRANSFER_ID, transferId)
            .header(ProtocolConstants.HEADER_FILENAME, encodedName)
            .header(ProtocolConstants.HEADER_FILE_NAME, encodedName)
            .header(ProtocolConstants.HEADER_TARGET_ID, targetId)
            .header(ProtocolConstants.HEADER_MIME, mime)
            .header(ProtocolConstants.HEADER_MIME_TYPE, mime)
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

        /**
         * Maps raw network/HTTP/TLS errors into concise, human-readable status suffixes
         * for compact Celestial Liquid Island outgoing failure pills (e.g. "401", "TLS mismatch",
         * "timeout", "unreachable").
         */
        fun formatConciseFailureReason(rawError: String?): String {
            val raw = rawError?.trim().orEmpty()
            if (raw.isEmpty()) return ""
            val lower = raw.lowercase()
            return when {
                lower.contains("tls_pin_mismatch") || lower.contains("pin_mismatch") || lower.contains("pin mismatch") -> "TLS mismatch"
                lower.contains("tls_required") || lower.contains("http 426") -> "TLS required"
                lower.contains("http 401") || lower.contains("unauthorized") || lower.contains("not paired") -> "401"
                lower.contains("http 403") -> "403"
                lower.contains("http 413") -> "too large"
                lower.contains("http 422") || lower.contains("hash_mismatch") -> "checksum error"
                lower.contains("timeout") || lower.contains("timed out") -> "timeout"
                lower.contains("refused") || lower.contains("unreachable") || lower.contains("offline") ||
                    lower.contains("failed to connect") || lower.contains("no route") ||
                    lower.contains("unknownhost") || lower.contains("econnrefused") || lower.contains("ehostunreach") -> "unreachable"
                lower.contains("reset") || lower.contains("broken pipe") || lower.contains("unexpected eof") ||
                    lower.contains("connection closed") -> "disconnected"
                lower.contains("ssl") || lower.contains("handshake") || lower.contains("certificate") -> "TLS error"
                else -> {
                    val httpCode = Regex("http\\s+(\\d{3})", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.getOrNull(1)
                    if (httpCode != null) {
                        httpCode
                    } else {
                        raw.substringBefore('{').substringBefore('\n').trim().trimEnd(':').take(24)
                    }
                }
            }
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

        data class CancelNoticeSpec(
            val batchId: String,
            val scope: String,
            val transferId: String?,
            val reason: String,
        )

        /**
         * Pure planner for outgoing cancel notices snapshotted BEFORE cancelling activeCall.
         * - Single-file send: batchId = "", scope = "all", transferId = tid, reason = "user_cancelled"
         * - Multi-file batch: batchId = bid, scope = "all", transferId = null, reason = "user_cancelled"
         */
        fun planCancelNotice(
            requestedBatchId: String?,
            activeBatchId: String?,
            activeItemTransferId: String?,
        ): CancelNoticeSpec? {
            val req = requestedBatchId?.trim()?.takeIf { it.isNotEmpty() }
            val curBatch = activeBatchId?.trim()?.takeIf { it.isNotEmpty() }
            val curItem = activeItemTransferId?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedBatchId = req ?: curBatch ?: curItem ?: return null
            val isSingle = curItem != null &&
                resolvedBatchId == curItem &&
                (curBatch == null || curBatch == curItem)
            return CancelNoticeSpec(
                batchId = if (isSingle) "" else resolvedBatchId,
                scope = "all",
                transferId = if (isSingle) resolvedBatchId else null,
                reason = "user_cancelled",
            )
        }

        fun resetCancelFlags(
            cancelRequested: AtomicBoolean,
            itemSkipRequested: AtomicBoolean,
            remoteBatchCancelled: AtomicBoolean? = null,
        ) {
            cancelRequested.set(false)
            itemSkipRequested.set(false)
            remoteBatchCancelled?.set(false)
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

        data class FolderWalkItem(
            val uri: Uri,
            val filename: String,
            val relPath: String,
            val mime: String,
            val sizeBytes: Long,
        )

        sealed interface ChunkStepDecision {
            data class Continue(val nextOffset: Long) : ChunkStepDecision
            data class Complete(val response: UploadChunkResponse) : ChunkStepDecision
            data class RetrySameChunk(val syncedOffset: Long) : ChunkStepDecision
            data class FailHard(val error: String) : ChunkStepDecision
            data class FailTransient(val error: String) : ChunkStepDecision
        }

        fun decideChunkResponse(
            httpCode: Int,
            resp: UploadChunkResponse?,
            requestedOffset: Long,
            sentLength: Int,
            totalSize: Long,
        ): ChunkStepDecision = when {
            httpCode in 200..299 -> {
                val r = resp ?: UploadChunkResponse(
                    ok = true,
                    receivedBytes = (requestedOffset + sentLength).coerceAtMost(totalSize),
                    totalSize = totalSize,
                    completed = (requestedOffset + sentLength) >= totalSize,
                )
                if (r.completed || r.receivedBytes >= totalSize) {
                    ChunkStepDecision.Complete(r)
                } else {
                    val next = if (r.receivedBytes > requestedOffset) r.receivedBytes else (requestedOffset + sentLength)
                    ChunkStepDecision.Continue(next.coerceIn(0L, totalSize))
                }
            }
            httpCode == 409 && resp?.error == "offset_mismatch" ->
                ChunkStepDecision.RetrySameChunk(resp.receivedBytes.coerceIn(0L, totalSize))
            httpCode == 409 ->
                ChunkStepDecision.FailHard("HTTP 409: ${resp?.error ?: "cancelled"}")
            httpCode == 422 ->
                ChunkStepDecision.RetrySameChunk((resp?.receivedBytes ?: requestedOffset).coerceIn(0L, totalSize))
            httpCode == 400 || httpCode == 401 || httpCode == 403 || httpCode == 413 ->
                ChunkStepDecision.FailHard("HTTP $httpCode: ${resp?.error ?: "rejected"}")
            else ->
                ChunkStepDecision.FailTransient("HTTP $httpCode: ${resp?.error ?: "server error"}")
        }

        /**
         * Recursively walks an Android SAF OpenDocumentTree URI using native DocumentsContract
         * (zero external DocumentFile dependency, 100% Scoped Storage safe).
         */
        fun walkSafFolderTree(
            resolver: ContentResolver,
            treeUri: Uri,
            maxDepth: Int = 20,
            maxFiles: Int = 500,
        ): Pair<String, List<FolderWalkItem>> {
            val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                ?: return "Folder" to emptyList()
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            var rootName = "Folder"
            runCatching {
                resolver.query(
                    rootDocUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getString(0)
                        if (!n.isNullOrBlank()) rootName = NetworkUtils.sanitizeFilename(n)
                    }
                }
            }

            val items = mutableListOf<FolderWalkItem>()
            fun walkDir(parentDocId: String, relPrefix: String, depth: Int) {
                if (depth > maxDepth || items.size >= maxFiles) return
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                )
                val dirs = mutableListOf<Pair<String, String>>()
                val files = mutableListOf<FolderWalkItem>()
                runCatching {
                    resolver.query(childrenUri, projection, null, null, null)?.use { c ->
                        val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        while (c.moveToNext()) {
                            val docId = if (idCol >= 0) c.getString(idCol).orEmpty() else continue
                            if (docId.isBlank()) continue
                            val rawName = if (nameCol >= 0) c.getString(nameCol).orEmpty() else ""
                            val safeName = NetworkUtils.sanitizeFilename(rawName.ifBlank { "file" })
                            val rawMime = if (mimeCol >= 0) c.getString(mimeCol).orEmpty() else ""
                            val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol).coerceAtLeast(0L) else 0L
                            if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                dirs += docId to "$relPrefix/$safeName"
                            } else {
                                val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                val resolvedMime = rawMime.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                                    ?: NetworkUtils.guessMimeFromName(safeName)
                                files += FolderWalkItem(
                                    uri = fileUri,
                                    filename = safeName,
                                    relPath = "$relPrefix/$safeName",
                                    mime = resolvedMime,
                                    sizeBytes = size,
                                )
                            }
                        }
                    }
                }
                for (f in files.sortedBy { it.filename.lowercase() }) {
                    if (items.size >= maxFiles) return
                    items += f
                }
                for ((subId, subRel) in dirs.sortedBy { it.second.lowercase() }) {
                    if (items.size >= maxFiles) return
                    walkDir(subId, subRel, depth + 1)
                }
            }

            walkDir(treeDocId, rootName, depth = 0)
            return rootName to items
        }
    }
}
