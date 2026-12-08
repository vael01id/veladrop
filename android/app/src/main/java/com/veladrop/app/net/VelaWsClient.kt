package com.veladrop.app.net

import android.util.Log
import com.veladrop.app.data.ConnectionStatus
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.WsBeamClipboardMessage
import com.veladrop.app.protocol.WsBeamCompleteMessage
import com.veladrop.app.protocol.WsBeamPrepareMessage
import com.veladrop.app.protocol.WsBeamProgressMessage
import com.veladrop.app.protocol.WsDevicesMessage
import com.veladrop.app.protocol.WsEnvelopeType
import com.veladrop.app.protocol.WsHelloMessage
import com.veladrop.app.protocol.WsPingMessage
import com.veladrop.app.protocol.WsPongMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VelaWsClient(
    private val config: VelaConfig,
    private val repo: VelaRepository,
    private val scope: CoroutineScope,
    private val onClipboardReceived: (WsBeamClipboardMessage) -> Unit,
) {
    private val json = ProtocolConstants.json
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var socket: WebSocket? = null
    private val started = AtomicBoolean(false)
    private val routeIndex = AtomicInteger(0)
    private val backoffMs = AtomicLong(1000L)
    private val lastRttMs = AtomicLong(-1L)
    private var activeRouteLabel: String = "LAN"
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        connect()
    }

    fun reconnectNow() {
        socket?.cancel()
        socket = null
        backoffMs.set(1000L)
        if (started.get()) connect()
    }

    fun stop() {
        started.set(false)
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        socket?.close(1000, "Service stopped")
        socket = null
        repo.setConnection(ConnectionStatus.Disconnected("Stopped"))
    }

    private fun connect() {
        if (!started.get()) return
        val urls = config.wsUrls()
        if (urls.isEmpty()) {
            repo.setConnection(ConnectionStatus.Connected("LAN Direct", null))
            return
        }
        val idx = routeIndex.getAndIncrement() % urls.size
        val (label, url) = urls[idx]
        activeRouteLabel = label
        repo.setConnection(ConnectionStatus.Connecting)
        Log.i(TAG, "Connecting WS [$label] -> ${url.substringBefore("?token=")}")

        val req = Request.Builder()
            .url(url)
            .header(ProtocolConstants.HEADER_TOKEN, config.token)
            .build()

        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs.set(1000L)
                val rtt = lastRttMs.get().takeIf { it >= 0 }
                repo.setConnection(ConnectionStatus.Connected(activeRouteLabel, rtt))
                sendHello(webSocket)
                startHeartbeat(webSocket)
                Log.i(TAG, "WS connected [$activeRouteLabel]")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "WS failure [$activeRouteLabel]: ${t.message}")
                heartbeatJob?.cancel()
                socket = null
                repo.setConnection(ConnectionStatus.Disconnected(t.message ?: "Connection lost"))
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                socket = null
                repo.setConnection(ConnectionStatus.Disconnected(reason.ifBlank { "Closed ($code)" }))
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!started.get()) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val wait = backoffMs.getAndUpdate { (it * 2).coerceAtMost(12_000L) }
            delay(wait)
            if (started.get()) connect()
        }
    }

    private fun sendHello(ws: WebSocket) {
        val hello = WsHelloMessage(
            deviceId = config.deviceId,
            name = config.deviceName,
            kind = config.deviceKind,
            lanIp = NetworkUtils.detectLanIp(),
            tailscaleIp = NetworkUtils.detectTailscaleIp(),
            httpPort = config.httpPort,
            accentColor = config.accentColor,
        )
        ws.send(json.encodeToString(hello))
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                val ping = WsPingMessage(
                    ts = System.currentTimeMillis(),
                    rttMs = lastRttMs.get().takeIf { it >= 0 },
                )
                ws.send(json.encodeToString(ping))
                delay(10_000L)
            }
        }
    }

    private fun handleMessage(raw: String) {
        val env = runCatching { json.decodeFromString<WsEnvelopeType>(raw) }.getOrNull() ?: return
        when (env.type) {
            "devices" -> {
                val msg = runCatching { json.decodeFromString<WsDevicesMessage>(raw) }.getOrNull() ?: return
                repo.updateDevices(msg.devices)
            }
            "pong" -> {
                val msg = runCatching { json.decodeFromString<WsPongMessage>(raw) }.getOrNull() ?: return
                val rtt = (System.currentTimeMillis() - msg.ts).coerceAtLeast(1L)
                lastRttMs.set(rtt)
                repo.setConnection(ConnectionStatus.Connected(activeRouteLabel, rtt))
            }
            "beam_prepare" -> {
                val msg = runCatching { json.decodeFromString<WsBeamPrepareMessage>(raw) }.getOrNull() ?: return
                if (msg.toId == config.deviceId &&
                    msg.fromId != config.deviceId &&
                    !repo.isOutgoingTransfer(msg.transferId)
                ) {
                    repo.showIncomingPrepare(
                        IncomingBeamState(
                            transferId = msg.transferId,
                            fromId = msg.fromId,
                            fromName = msg.fromName,
                            kind = msg.kind,
                            filename = msg.filename,
                            mime = msg.mime,
                            sizeBytes = msg.sizeBytes,
                            thumbBase64 = msg.thumbBase64,
                            textContent = msg.textPreview,
                        )
                    )
                }
            }
            "beam_progress" -> {
                val msg = runCatching { json.decodeFromString<WsBeamProgressMessage>(raw) }.getOrNull() ?: return
                if (msg.toId == config.deviceId &&
                    msg.fromId != config.deviceId &&
                    !repo.isOutgoingTransfer(msg.transferId)
                ) {
                    repo.updateIncomingProgress(msg.transferId, msg.sentBytes, msg.totalBytes, msg.pct)
                }
            }
            "beam_complete" -> {
                val msg = runCatching { json.decodeFromString<WsBeamCompleteMessage>(raw) }.getOrNull() ?: return
                if (msg.toId == config.deviceId &&
                    msg.fromId != config.deviceId &&
                    !repo.isOutgoingTransfer(msg.transferId)
                ) {
                    val cur = repo.activeIncoming.value
                    val isKnownIncoming = cur?.transferId == msg.transferId
                    if (!isKnownIncoming && msg.via != ProtocolConstants.VIA_HOMESERVER_VAULT) return
                    val resolvedPath = if (cur?.transferId == msg.transferId && !cur.savedPath.isNullOrBlank()) {
                        cur.savedPath
                    } else {
                        msg.savedPath
                    }
                    val resolvedFolder = if (cur?.transferId == msg.transferId && !cur.savedFolder.isNullOrBlank()) {
                        cur.savedFolder
                    } else {
                        msg.savedFolder
                    }
                    repo.completeIncoming(
                        transferId = msg.transferId,
                        filename = msg.filename,
                        savedPath = resolvedPath,
                        savedFolder = resolvedFolder,
                        autoOpened = msg.autoOpened == true || (cur?.transferId == msg.transferId && cur.autoOpened),
                        via = msg.via,
                        ok = msg.ok,
                        error = msg.error,
                        fromId = msg.fromId,
                        fromName = repo.findDevice(msg.fromId)?.name ?: msg.fromId,
                    )
                }
            }
            "beam_clipboard" -> {
                val msg = runCatching { json.decodeFromString<WsBeamClipboardMessage>(raw) }.getOrNull() ?: return
                val isForMe = msg.toId == config.deviceId || msg.toId == "all" || msg.toId.isNullOrBlank()
                if (isForMe && msg.fromId != config.deviceId) {
                    onClipboardReceived(msg)
                }
            }
        }
    }

    fun sendPrepare(msg: WsBeamPrepareMessage): Boolean =
        socket?.send(json.encodeToString(msg)) == true

    fun sendProgress(msg: WsBeamProgressMessage): Boolean =
        socket?.send(json.encodeToString(msg)) == true

    fun sendComplete(msg: WsBeamCompleteMessage): Boolean =
        socket?.send(json.encodeToString(msg)) == true

    fun sendClipboard(msg: WsBeamClipboardMessage): Boolean =
        socket?.send(json.encodeToString(msg)) == true

    companion object {
        private const val TAG = "VelaWsClient"
    }
}
