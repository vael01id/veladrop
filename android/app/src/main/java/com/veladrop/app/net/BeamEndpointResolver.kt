package com.veladrop.app.net

import android.util.Log
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.protocol.AuthCertResponse
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.PeerClipboardRequest
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLPeerUnverifiedException

internal data class ResolvedEndpoint(
    val via: String,
    val host: String,
    val url: String,
    val client: OkHttpClient,
    val isTls: Boolean,
    val pinnedFingerprint: String,
)

internal class BeamEndpointResolver(
    private val config: VelaConfig,
    private val repo: VelaRepository,
    private val json: Json,
    private val lanClient: OkHttpClient,
    private val fallbackClient: OkHttpClient,
    private val lanJsonClient: OkHttpClient,
    private val tailscaleJsonClient: OkHttpClient,
    private val probeClient: OkHttpClient,
) {
    private val pinnedClients = ConcurrentHashMap<String, OkHttpClient>()

    internal fun pinnedClientFor(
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

        val hosts = BeamTransferEngine.orderPeerHosts(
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

    internal fun buildAuthenticatedEndpoints(
        target: DeviceRecord,
        path: String,
        isJson: Boolean,
    ): List<ResolvedEndpoint> {
        if (target.isAlwaysOn || target.httpPort <= 0) return emptyList()
        if (!target.paired && !target.online) return emptyList()
        val (pinnedFp, httpsPort) = resolvePeerTlsPin(target)
        val useTls = VelaTlsManager.isValidFingerprint(pinnedFp) && httpsPort in 1..65535
        val preferTailscale = target.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || target.lanIp.isBlank()
        val hosts = BeamTransferEngine.orderPeerHosts(target.lanIp, target.tailscaleIp, preferTailscale)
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

    internal fun addAuthHeaders(builder: Request.Builder, token: String): Request.Builder {
        builder.header(ProtocolConstants.HEADER_SENDER_ID, config.deviceId)
        if (token.isNotBlank()) {
            builder.header(ProtocolConstants.HEADER_TOKEN, token)
            builder.header("Authorization", "Bearer $token")
        }
        return builder
    }

    internal fun wrapPinError(err: Throwable): Throwable =
        if (VelaTlsManager.isPinMismatchError(err)) {
            SSLPeerUnverifiedException("TLS_PIN_MISMATCH")
        } else err

    internal suspend fun probePeerHealth(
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
    internal suspend fun probePortsParallel(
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
                        if (BeamTransferEngine.isTimeoutFailure(res.exceptionOrNull())) sawTimeout.set(true)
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
    internal suspend fun verifyPeerPairing(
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

    internal fun authTokenFor(targetId: String, via: String): String {
        if (via == ProtocolConstants.VIA_HOMESERVER_VAULT) return config.token
        return repo.resolvePeerSecret(targetId) ?: config.token
    }

    companion object {
        private const val TAG = "BeamTransferEngine"
    }
}
