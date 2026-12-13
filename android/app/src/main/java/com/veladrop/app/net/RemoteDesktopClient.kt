package com.veladrop.app.net

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

data class RemoteDesktopStreamConfig(
    val hostCandidates: List<String>,
    val streamPort: Int,
    val sessionToken: String,
    val certFingerprint: String,
    val initialWidth: Int = 1280,
    val initialHeight: Int = 720,
    val initialFps: Int = 30,
    val initialMonitorIndex: Int = 0,
    val monitorCount: Int = 1,
    val route: String = "lan",
    val initialQuality: String = "auto",
)

data class RemoteDesktopStats(
    val connected: Boolean,
    val width: Int,
    val height: Int,
    val fps: Int,
    val decodedFps: Int,
    val monitorIndex: Int,
    val monitorCount: Int,
    val hwEncode: Boolean,
    val privacyOn: Boolean,
    val route: String,
    val quality: String,
    val bitrateKbps: Int,
)

/**
 * Full-duplex pinned TLS 1.3 Vela Remote Desktop (VLR1) client + hardware MediaCodec H.264 decoder.
 * Zero idle allocation: created strictly inside RemoteDesktopActivity and torn down cleanly on stop.
 */
class RemoteDesktopClient(
    private val cfg: RemoteDesktopStreamConfig,
    private val onStats: (RemoteDesktopStats) -> Unit,
    private val onCursor: (normX: Float, normY: Float, visible: Boolean) -> Unit = { _, _, _ -> },
    private val onStopped: (error: String?) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val writeLock = Any()
    private val codecLock = Any()

    @Volatile private var sslSocket: SSLSocket? = null
    @Volatile private var dataIn: DataInputStream? = null
    @Volatile private var dataOut: DataOutputStream? = null

    @Volatile private var surface: Surface? = null
    @Volatile private var decoder: MediaCodec? = null
    @Volatile private var decoderWidth: Int = cfg.initialWidth.coerceIn(320, 1920)
    @Volatile private var decoderHeight: Int = cfg.initialHeight.coerceIn(240, 1080)
    @Volatile private var waitingForKeyframe: Boolean = true
    @Volatile private var hasRenderedFirstFrame: Boolean = false
    @Volatile private var cachedSpsPps: ByteArray? = null
    @Volatile private var cachedKeyframe: ByteArray? = null

    @Volatile private var activeRoute: String = cfg.route
    @Volatile private var activeQuality: String = cfg.initialQuality
    @Volatile private var activeMonitorIndex: Int = cfg.initialMonitorIndex
    @Volatile private var activeMonitorCount: Int = cfg.monitorCount.coerceAtLeast(1)
    @Volatile private var activeFps: Int = cfg.initialFps
    @Volatile private var activeBitrateKbps: Int = 0
    @Volatile private var activeHwEncode: Boolean = false
    @Volatile private var activePrivacyOn: Boolean = false
    private val decodedFps = AtomicInteger(0)

    private val inputExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VelaRemoteInput").apply { priority = Thread.MAX_PRIORITY - 1 }
    }
    private var readerThread: Thread? = null

    fun attachSurface(newSurface: Surface?) {
        val prev = surface
        surface = newSurface
        if (newSurface == null) {
            synchronized(codecLock) { releaseDecoderLocked() }
            return
        }
        if (prev !== newSurface) {
            synchronized(codecLock) {
                releaseDecoderLocked()
                waitingForKeyframe = true
                hasRenderedFirstFrame = false
            }
            // Immediately render cached IDR keyframe if we already received one before Surface attached.
            val cached = cachedKeyframe
            if (cached != null && running.get() && !stopping.get()) {
                runCatching {
                    decodeH264Packet(cached, FLAG_KEYFRAME, 0L)
                }
            }
            if (running.get() && !stopping.get()) {
                requestKeyframe()
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        stopping.set(false)
        readerThread = Thread({ runLoop() }, "VelaRemoteDec").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    fun stop(sendCtrlStop: Boolean = true) {
        if (!stopping.compareAndSet(false, true)) return
        if (sendCtrlStop) {
            runCatching {
                val pkt = encodeCtrlPacket(CTRL_STOP)
                synchronized(writeLock) {
                    dataOut?.write(pkt)
                    dataOut?.flush()
                }
            }
        }
        runCatching { sslSocket?.close() }
        sslSocket = null
        synchronized(codecLock) { releaseDecoderLocked() }
        runCatching { inputExecutor.shutdownNow() }
        running.set(false)
    }

    fun sendMoveAbs(normX: Int, normY: Int) {
        val x = normX.coerceIn(0, 65535)
        val y = normY.coerceIn(0, 65535)
        enqueueInputPacket(encodeMoveAbsPacket(x, y))
    }

    fun sendMoveRel(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        enqueueInputPacket(encodeMoveRelPacket(dx, dy))
    }

    fun sendButton(button: Int, action: Int) {
        enqueueInputPacket(encodeButtonPacket(button, action))
    }

    fun sendScroll(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        enqueueInputPacket(encodeScrollPacket(dx, dy))
    }

    fun sendKey(key: String, mods: Int = 0, action: Int = KEY_ACT_TAP) {
        if (key.isBlank()) return
        enqueueInputPacket(encodeKeyPacket(action, mods, key))
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        enqueueInputPacket(encodeTextPacket(text))
    }

    fun requestKeyframe() {
        enqueueInputPacket(encodeCtrlPacket(CTRL_KEYFRAME))
    }

    fun switchMonitor(index: Int) {
        val target = index.coerceIn(0, (activeMonitorCount - 1).coerceAtLeast(0))
        activeMonitorIndex = target
        emitStats(connected = true)
        enqueueInputPacket(encodeCtrlPacket(CTRL_SWITCH_MONITOR, target.toByte()))
    }

    fun setQuality(quality: String) {
        val norm = when (quality.lowercase()) {
            "high" -> "high"
            "saver" -> "saver"
            else -> "auto"
        }
        activeQuality = norm
        val code = when (norm) {
            "high" -> QUALITY_HIGH
            "saver" -> QUALITY_SAVER
            else -> QUALITY_AUTO
        }
        emitStats(connected = true)
        enqueueInputPacket(encodeCtrlPacket(CTRL_SET_QUALITY, code.toByte()))
    }

    fun setPrivacy(enable: Boolean) {
        activePrivacyOn = enable
        emitStats(connected = true)
        enqueueInputPacket(encodeCtrlPacket(CTRL_SET_PRIVACY, if (enable) 1 else 0))
    }

    private fun enqueueInputPacket(bytes: ByteArray) {
        if (stopping.get() || !running.get()) return
        runCatching {
            inputExecutor.execute {
                if (stopping.get()) return@execute
                synchronized(writeLock) {
                    runCatching {
                        dataOut?.write(bytes)
                        dataOut?.flush()
                    }
                }
            }
        }
    }

    private fun runLoop() {
        var stopError: String? = null
        try {
            openPinnedTlsStream()
            emitStats(connected = true)
            requestKeyframe()

            val inp = dataIn ?: throw IllegalStateException("Stream reader unavailable")
            val hdrBuf = ByteArray(VIDEO_HEADER_SIZE)
            var fpsFrames = 0
            var fpsWindowStart = System.nanoTime()

            while (!stopping.get()) {
                inp.readFully(hdrBuf)
                val kind = hdrBuf[0].toInt() and 0xFF
                val flags = hdrBuf[1].toInt() and 0xFF
                val payloadLen = ByteBuffer.wrap(hdrBuf, 4, 4).int
                val ptsUs = ByteBuffer.wrap(hdrBuf, 8, 8).long

                if (payloadLen < 0 || payloadLen > MAX_VIDEO_PACKET_BYTES) {
                    throw IllegalStateException("Invalid VLR1 packet length: $payloadLen")
                }

                when (kind) {
                    PKT_H264 -> {
                        val payload = ByteArray(payloadLen)
                        if (payloadLen > 0) inp.readFully(payload)
                        val rendered = decodeH264Packet(payload, flags, ptsUs)
                        if (rendered) {
                            fpsFrames++
                            val now = System.nanoTime()
                            val elapsedNs = now - fpsWindowStart
                            if (elapsedNs >= 1_000_000_000L) {
                                val fps = ((fpsFrames * 1_000_000_000L) / elapsedNs).toInt()
                                decodedFps.set(fps)
                                fpsFrames = 0
                                fpsWindowStart = now
                                emitStats(connected = true)
                            }
                        }
                    }
                    PKT_META -> {
                        val payload = ByteArray(payloadLen)
                        if (payloadLen > 0) inp.readFully(payload)
                        if (payload.size >= 12) {
                            val bb = ByteBuffer.wrap(payload)
                            val w = bb.short.toInt() and 0xFFFF
                            val h = bb.short.toInt() and 0xFFFF
                            val monIdx = bb.get().toInt() and 0xFF
                            val monCount = (bb.get().toInt() and 0xFF).coerceAtLeast(1)
                            val fps = bb.short.toInt() and 0xFFFF
                            val mFlags = bb.short.toInt() and 0xFFFF
                            val bitrate = bb.short.toInt() and 0xFFFF

                            val dimChanged = w >= 320 && h >= 240 && (w != decoderWidth || h != decoderHeight)
                            if (w >= 320 && h >= 240) {
                                decoderWidth = w
                                decoderHeight = h
                            }
                            activeMonitorIndex = monIdx
                            activeMonitorCount = monCount
                            activeFps = fps.coerceIn(15, 60)
                            activeHwEncode = (mFlags and META_FLAG_HW_ENCODE) != 0
                            activePrivacyOn = (mFlags and META_FLAG_PRIVACY_ON) != 0
                            activeBitrateKbps = bitrate

                            if (dimChanged) {
                                synchronized(codecLock) {
                                    releaseDecoderLocked()
                                    waitingForKeyframe = true
                                }
                                requestKeyframe()
                            }
                            emitStats(connected = true)
                        }
                    }
                    PKT_PING -> {
                        if (payloadLen > 0) inp.skipBytes(payloadLen)
                        synchronized(codecLock) {
                            decoder?.let { runCatching { drainOutputsLocked(it) } }
                        }
                    }
                    PKT_EOS -> {
                        if (payloadLen > 0) inp.skipBytes(payloadLen)
                        break
                    }
                    PKT_CURSOR -> {
                        val payload = ByteArray(payloadLen)
                        if (payloadLen > 0) inp.readFully(payload)
                        if (payload.size >= 5) {
                            val bb = ByteBuffer.wrap(payload)
                            val nx = (bb.short.toInt() and 0xFFFF) / 65535f
                            val ny = (bb.short.toInt() and 0xFFFF) / 65535f
                            val vis = bb.get().toInt() != 0
                            onCursor(nx, ny, vis)
                        }
                    }
                    else -> {
                        if (payloadLen > 0) inp.skipBytes(payloadLen)
                    }
                }
            }
        } catch (e: Throwable) {
            if (!stopping.get()) {
                Log.w(TAG, "Remote Desktop stream closed: ${e.message}")
                stopError = e.message ?: "Stream disconnected"
            }
        } finally {
            stop(sendCtrlStop = false)
            onStopped(stopError)
        }
    }

    private fun openPinnedTlsStream() {
        val (sslCtx, _) = VelaTlsManager.createPinnedSslContext(cfg.certFingerprint)
        val factory = sslCtx.socketFactory
        var connected: SSLSocket? = null
        var connectedHost: String? = null
        var lastErr: Throwable? = null

        for (host in cfg.hostCandidates) {
            if (stopping.get()) break
            try {
                val sock = factory.createSocket() as SSLSocket
                val supported = sock.supportedProtocols.toSet()
                val preferred = listOf("TLSv1.3", "TLSv1.2").filter { supported.contains(it) }
                if (preferred.isNotEmpty()) {
                    sock.enabledProtocols = preferred.toTypedArray()
                }
                sock.tcpNoDelay = true
                sock.receiveBufferSize = 512 * 1024
                sock.connect(InetSocketAddress(host, cfg.streamPort), 4500)
                sock.soTimeout = 10_000
                sock.startHandshake()
                val leaf = sock.session.peerCertificates?.firstOrNull() as? java.security.cert.X509Certificate
                VelaTlsManager.verifyPinnedCertificate(leaf, cfg.certFingerprint)
                connected = sock
                connectedHost = host
                break
            } catch (e: Throwable) {
                lastErr = e
            }
        }

        val sock = connected ?: throw IllegalStateException(
            "Unable to connect Remote Desktop TLS stream: ${lastErr?.message ?: "unreachable"}",
        )
        if (connectedHost != null && connectedHost.startsWith("100.")) {
            activeRoute = "tailscale"
        }
        sslSocket = sock
        val out = DataOutputStream(BufferedOutputStream(sock.outputStream, 16 * 1024))
        val inp = DataInputStream(BufferedInputStream(sock.inputStream, 256 * 1024))
        dataOut = out
        dataIn = inp

        val tokenBytes = cfg.sessionToken.toByteArray(Charsets.UTF_8)
        synchronized(writeLock) {
            out.write(WIRE_MAGIC)
            out.writeShort(tokenBytes.size)
            out.write(tokenBytes)
            out.flush()
        }

        val reply = ByteArray(4)
        inp.readFully(reply)
        if (!reply.contentEquals(REPLY_OK)) {
            throw IllegalStateException("PC rejected Remote Desktop stream handshake")
        }
        // Keep a generous read timeout so static screens with 2s PINGs never false-timeout.
        sock.soTimeout = 12_000
    }

    private fun decodeH264Packet(data: ByteArray, flags: Int, ptsUs: Long): Boolean {
        val isConfig = (flags and FLAG_CONFIG) != 0
        val isKeyframe = (flags and FLAG_KEYFRAME) != 0 || containsIdrNal(data)
        if (isConfig || containsSpsPps(data)) {
            cachedSpsPps = extractSpsPps(data) ?: cachedSpsPps
        }
        if (isKeyframe && !isConfig) {
            val csd = cachedSpsPps
            cachedKeyframe = if (csd != null && !containsSpsPps(data)) {
                ByteArray(csd.size + data.size).also {
                    System.arraycopy(csd, 0, it, 0, csd.size)
                    System.arraycopy(data, 0, it, csd.size, data.size)
                }
            } else {
                data
            }
        }

        synchronized(codecLock) {
            val outSurface = surface ?: return false
            if (!outSurface.isValid) return false

            var codec = decoder
            if (codec == null) {
                codec = createDecoderLocked(outSurface, decoderWidth, decoderHeight) ?: return false
                decoder = codec
                waitingForKeyframe = true
                // Feed cached SPS/PPS immediately if available and not in current packet
                cachedSpsPps?.let { csd ->
                    if (!containsSpsPps(data)) {
                        queueBufferLocked(codec, csd, MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 0L)
                    }
                }
            }

            if (waitingForKeyframe && !isKeyframe && !isConfig) {
                return false
            }
            if (isKeyframe) {
                waitingForKeyframe = false
            }

            return try {
                val codecFlags = when {
                    isConfig -> MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                    isKeyframe -> MediaCodec.BUFFER_FLAG_KEY_FRAME
                    else -> 0
                }
                queueBufferLocked(codec, data, codecFlags, ptsUs)
                drainOutputsLocked(codec)
            } catch (e: Throwable) {
                Log.w(TAG, "MediaCodec decode error, resetting: ${e.message}")
                releaseDecoderLocked()
                waitingForKeyframe = true
                requestKeyframe()
                false
            }
        }
    }

    private fun createDecoderLocked(outSurface: Surface, width: Int, height: Int): MediaCodec? {
        return try {
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            runCatching { format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt()) }
            runCatching { format.setInteger(MediaFormat.KEY_PRIORITY, 0) }
            codec.configure(format, outSurface, null, 0)
            codec.start()
            codec
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to configure MediaCodec H.264 decoder: ${e.message}")
            null
        }
    }

    private fun queueBufferLocked(codec: MediaCodec, data: ByteArray, flags: Int, ptsUs: Long) {
        val inIdx = codec.dequeueInputBuffer(25_000L)
        if (inIdx < 0) return
        val buf = codec.getInputBuffer(inIdx) ?: return
        buf.clear()
        if (data.size <= buf.remaining()) {
            buf.put(data)
            codec.queueInputBuffer(inIdx, 0, data.size, ptsUs, flags)
        } else {
            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
        }
    }

    private fun drainOutputsLocked(codec: MediaCodec): Boolean {
        val info = MediaCodec.BufferInfo()
        var rendered = false
        val maxAttempts = if (hasRenderedFirstFrame) 1 else 8
        var attempts = 0
        while (attempts < maxAttempts) {
            val waitUs = if (hasRenderedFirstFrame) 2_000L else 10_000L
            val outIdx = codec.dequeueOutputBuffer(info, waitUs)
            if (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true)
                rendered = true
                hasRenderedFirstFrame = true
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue
            } else if (rendered) {
                break
            } else {
                attempts++
            }
        }
        return rendered
    }

    private fun releaseDecoderLocked() {
        val c = decoder ?: return
        decoder = null
        hasRenderedFirstFrame = false
        runCatching { c.stop() }
        runCatching { c.release() }
    }

    private fun emitStats(connected: Boolean) {
        onStats(
            RemoteDesktopStats(
                connected = connected,
                width = decoderWidth,
                height = decoderHeight,
                fps = activeFps,
                decodedFps = decodedFps.get(),
                monitorIndex = activeMonitorIndex,
                monitorCount = activeMonitorCount,
                hwEncode = activeHwEncode,
                privacyOn = activePrivacyOn,
                route = activeRoute,
                quality = activeQuality,
                bitrateKbps = activeBitrateKbps,
            ),
        )
    }

    companion object {
        private const val TAG = "VelaRemoteDesktop"

        val WIRE_MAGIC = byteArrayOf('V'.code.toByte(), 'L'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte())
        val REPLY_OK = byteArrayOf('O'.code.toByte(), 'K'.code.toByte(), 0, 0)

        const val VIDEO_HEADER_SIZE = 16
        const val MAX_VIDEO_PACKET_BYTES = 4 * 1024 * 1024

        const val PKT_H264 = 1
        const val PKT_META = 2
        const val PKT_PING = 3
        const val PKT_EOS = 4
        const val PKT_CURSOR = 5

        const val FLAG_KEYFRAME = 0x01
        const val FLAG_CONFIG = 0x02

        const val META_FLAG_HW_ENCODE = 0x0001
        const val META_FLAG_PRIVACY_ON = 0x0002

        const val INP_MOVE_ABS = 1
        const val INP_MOVE_REL = 2
        const val INP_BTN = 3
        const val INP_SCROLL = 4
        const val INP_KEY = 5
        const val INP_TEXT = 6
        const val INP_CTRL = 7

        const val BTN_LEFT = 0
        const val BTN_RIGHT = 1
        const val BTN_MIDDLE = 2

        const val BTN_ACT_UP = 0
        const val BTN_ACT_DOWN = 1
        const val BTN_ACT_TAP = 2
        const val BTN_ACT_DOUBLE = 3

        const val KEY_ACT_TAP = 0
        const val KEY_ACT_DOWN = 1
        const val KEY_ACT_UP = 2

        const val MOD_CTRL = 0x01
        const val MOD_ALT = 0x02
        const val MOD_SHIFT = 0x04
        const val MOD_WIN = 0x08

        const val CTRL_KEYFRAME = 1
        const val CTRL_SWITCH_MONITOR = 2
        const val CTRL_SET_QUALITY = 3
        const val CTRL_SET_PRIVACY = 4
        const val CTRL_STOP = 5

        const val QUALITY_AUTO = 0
        const val QUALITY_HIGH = 1
        const val QUALITY_SAVER = 2

        fun encodeMoveAbsPacket(normX: Int, normY: Int): ByteArray =
            ByteBuffer.allocate(8)
                .put(INP_MOVE_ABS.toByte())
                .put(0)
                .putShort(4)
                .putShort(normX.coerceIn(0, 65535).toShort())
                .putShort(normY.coerceIn(0, 65535).toShort())
                .array()

        fun encodeMoveRelPacket(dx: Int, dy: Int): ByteArray =
            ByteBuffer.allocate(8)
                .put(INP_MOVE_REL.toByte())
                .put(0)
                .putShort(4)
                .putShort(dx.coerceIn(-1200, 1200).toShort())
                .putShort(dy.coerceIn(-1200, 1200).toShort())
                .array()

        fun encodeButtonPacket(button: Int, action: Int): ByteArray =
            ByteBuffer.allocate(6)
                .put(INP_BTN.toByte())
                .put(0)
                .putShort(2)
                .put(button.coerceIn(0, 2).toByte())
                .put(action.coerceIn(0, 3).toByte())
                .array()

        fun encodeScrollPacket(dx: Int, dy: Int): ByteArray =
            ByteBuffer.allocate(8)
                .put(INP_SCROLL.toByte())
                .put(0)
                .putShort(4)
                .putShort(dx.coerceIn(-1200, 1200).toShort())
                .putShort(dy.coerceIn(-1200, 1200).toShort())
                .array()

        fun encodeKeyPacket(action: Int, mods: Int, key: String): ByteArray {
            val kb = key.trim().lowercase().toByteArray(Charsets.UTF_8)
            val plen = (2 + kb.size).coerceAtMost(1024)
            return ByteBuffer.allocate(4 + plen)
                .put(INP_KEY.toByte())
                .put(0)
                .putShort(plen.toShort())
                .put(action.coerceIn(0, 2).toByte())
                .put((mods and 0x0F).toByte())
                .put(kb, 0, plen - 2)
                .array()
        }

        fun encodeTextPacket(text: String): ByteArray {
            val tb = text.take(512).toByteArray(Charsets.UTF_8)
            val plen = tb.size.coerceAtMost(1024)
            return ByteBuffer.allocate(4 + plen)
                .put(INP_TEXT.toByte())
                .put(0)
                .putShort(plen.toShort())
                .put(tb, 0, plen)
                .array()
        }

        fun encodeCtrlPacket(cmd: Int, arg: Byte? = null): ByteArray {
            val plen = if (arg != null) 2 else 1
            val bb = ByteBuffer.allocate(4 + plen)
                .put(INP_CTRL.toByte())
                .put(0)
                .putShort(plen.toShort())
                .put(cmd.toByte())
            if (arg != null) bb.put(arg)
            return bb.array()
        }

        internal fun containsIdrNal(data: ByteArray): Boolean {
            var i = 0
            while (i + 4 < data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    val hdrOff = when {
                        data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> i + 4
                        data[i + 2] == 1.toByte() -> i + 3
                        else -> -1
                    }
                    if (hdrOff in 0 until data.size) {
                        val nalType = data[hdrOff].toInt() and 0x1F
                        if (nalType == 5) return true
                        i = hdrOff + 1
                        continue
                    }
                }
                i++
            }
            return false
        }

        internal fun containsSpsPps(data: ByteArray): Boolean {
            var i = 0
            while (i + 4 < data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    val hdrOff = when {
                        data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> i + 4
                        data[i + 2] == 1.toByte() -> i + 3
                        else -> -1
                    }
                    if (hdrOff in 0 until data.size) {
                        val nalType = data[hdrOff].toInt() and 0x1F
                        if (nalType == 7 || nalType == 8) return true
                        i = hdrOff + 1
                        continue
                    }
                }
                i++
            }
            return false
        }

        internal fun extractSpsPps(data: ByteArray): ByteArray? {
            val starts = ArrayList<Pair<Int, Int>>()
            var i = 0
            while (i + 3 <= data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    if (i + 4 <= data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                        starts.add(i to (i + 4))
                        i += 4
                        continue
                    } else if (data[i + 2] == 1.toByte()) {
                        starts.add(i to (i + 3))
                        i += 3
                        continue
                    }
                }
                i++
            }
            val out = java.io.ByteArrayOutputStream()
            for (idx in starts.indices) {
                val bodyStart = starts[idx].second
                val bodyEnd = if (idx + 1 < starts.size) starts[idx + 1].first else data.size
                if (bodyStart < bodyEnd) {
                    val nalType = data[bodyStart].toInt() and 0x1F
                    if (nalType == 7 || nalType == 8) {
                        out.write(byteArrayOf(0, 0, 0, 1))
                        out.write(data, bodyStart, bodyEnd - bodyStart)
                    }
                }
            }
            val arr = out.toByteArray()
            return if (arr.isNotEmpty()) arr else null
        }
    }
}
