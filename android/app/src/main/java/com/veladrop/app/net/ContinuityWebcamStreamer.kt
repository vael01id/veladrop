package com.veladrop.app.net

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

data class WebcamStreamConfig(
    val hostCandidates: List<String>,
    val streamPort: Int,
    val sessionToken: String,
    val certFingerprint: String,
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 60,
    val bitrateKbps: Int = 8000,
    val initialFacing: String = "back",
)

data class WebcamStreamStats(
    val streaming: Boolean,
    val width: Int,
    val height: Int,
    val fps: Int,
    val facing: String,
    val rotationDeg: Int,
)

/**
 * Hardware Camera2 + MediaCodec H.264 Live Virtual Webcam streamer over Vela's pinned TLS LAN socket.
 * Zero idle allocation: created strictly on-demand inside ContinuityWebcamActivity and torn down
 * completely on stop (camera closed, MediaCodec released, TLS socket closed -> 0 MB idle).
 */
class ContinuityWebcamStreamer(
    private val context: Context,
    private val cfg: WebcamStreamConfig,
    private val displayRotationProvider: () -> Int,
    private val onStats: (WebcamStreamStats) -> Unit,
    private val onStopped: (error: String?) -> Unit,
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val switching = AtomicBoolean(false)

    @Volatile private var currentFacing: String = if (cfg.initialFacing == "front") "front" else "back"
    @Volatile private var sensorOrientation: Int = 90
    @Volatile private var activeProfile: CameraProfile? = null
    private val manualRotation = AtomicInteger(0)

    @Volatile private var previewTexture: SurfaceTexture? = null
    @Volatile private var previewSurface: Surface? = null
    @Volatile private var sslSocket: SSLSocket? = null
    @Volatile private var dataOut: DataOutputStream? = null
    @Volatile private var dataIn: DataInputStream? = null
    private val writeLock = Any()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null

    @Volatile private var encoder: MediaCodec? = null
    @Volatile private var encoderSurface: Surface? = null
    @Volatile private var actualWidth: Int = cfg.width.coerceIn(640, 1920)
    @Volatile private var actualHeight: Int = cfg.height.coerceIn(360, 1080)
    @Volatile private var actualFps: Int = cfg.fps.coerceIn(15, 60)
    @Volatile private var cachedConfigNal: ByteArray? = null

    private var workerThread: Thread? = null
    private var cmdThread: Thread? = null

    /**
     * Attach or detach the Activity TextureView's SurfaceTexture safely.
     * Configures default buffer size to a valid Camera2 preview resolution so HAL never throws.
     */
    fun attachPreviewTexture(texture: SurfaceTexture?) {
        previewTexture = texture
        val camH = cameraHandler
        if (camH != null && running.get() && !stopping.get()) {
            camH.post {
                runCatching {
                    rebuildPreviewSurfaceLocked(texture)
                    if (cameraDevice != null && encoderSurface != null && !stopping.get()) {
                        createCaptureSessionLocked(allowPreview = true)
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Preview attach error (falling back to encoder-only): ${err.message}")
                    runCatching {
                        if (cameraDevice != null && encoderSurface != null && !stopping.get()) {
                            createCaptureSessionLocked(allowPreview = false)
                        }
                    }
                }
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        stopping.set(false)
        workerThread = Thread({ runPipeline() }, "VelaWebcamEnc").apply {
            priority = Thread.MAX_PRIORITY - 1
            uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e ->
                Log.e(TAG, "Uncaught encoder thread error", e)
                stop(e.message ?: "Webcam encoder error")
            }
            start()
        }
    }

    fun switchCamera() {
        if (!running.get() || stopping.get()) return
        if (!switching.compareAndSet(false, true)) return
        currentFacing = if (currentFacing == "front") "back" else "front"
        cameraHandler?.post {
            try {
                closeCameraOnly()
                if (running.get() && !stopping.get()) {
                    openCameraSync(currentFacing)
                    requestSyncFrame()
                    sendMetadataPacket()
                    notifyStats(actualFps)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Switch camera failed: ${e.message}")
            } finally {
                switching.set(false)
            }
        }
    }

    fun rotate90() {
        if (!running.get() || stopping.get()) return
        val next = (manualRotation.get() + 90) % 360
        manualRotation.set(next)
        requestSyncFrame()
        sendMetadataPacket()
        notifyStats(actualFps)
    }

    fun requestSyncFrame() {
        val enc = encoder ?: return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            enc.setParameters(params)
        }
    }

    fun stop(reasonError: String? = null) {
        if (!stopping.compareAndSet(false, true)) return
        running.set(false)
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            try {
                sendEosBestEffort()
            } catch (_: Throwable) {
            }
        }
        runCatching { sslSocket?.close() }
        sslSocket = null

        val camH = cameraHandler
        if (camH != null && Thread.currentThread() != cameraThread) {
            val latch = CountDownLatch(1)
            val posted = camH.post {
                closeCameraOnly()
                releasePreviewSurfaceLocked()
                latch.countDown()
            }
            if (posted) {
                runCatching { latch.await(1200, TimeUnit.MILLISECONDS) }
            }
        } else {
            closeCameraOnly()
            releasePreviewSurfaceLocked()
        }

        releaseEncoder()
        runCatching { cameraThread?.quitSafely() }
        cameraThread = null
        cameraHandler = null
        dataOut = null
        dataIn = null
        cachedConfigNal = null
        onStopped(reasonError)
    }

    private fun runPipeline() {
        var fatalError: String? = null
        try {
            val selected = selectCameraProfile(currentFacing)
            activeProfile = selected
            actualWidth = selected.encodeSize.width
            actualHeight = selected.encodeSize.height
            actualFps = selected.fpsRange.upper.coerceIn(15, 60)
            sensorOrientation = selected.sensorOrientation

            connectPinnedTlsSocket()
            setupEncoderWithFallback(actualWidth, actualHeight, actualFps, cfg.bitrateKbps)

            val ht = HandlerThread("VelaWebcamCam").apply {
                uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e ->
                    Log.e(TAG, "Uncaught camera thread error", e)
                    stop(e.message ?: "Camera2 error")
                }
                start()
            }
            cameraThread = ht
            cameraHandler = Handler(ht.looper)

            startReverseCommandReader()
            openCameraSync(currentFacing)
            notifyStats(actualFps)

            drainEncoderLoop()
        } catch (e: Throwable) {
            if (!stopping.get()) {
                fatalError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "Webcam pipeline error: $fatalError", e)
            }
        } finally {
            stop(fatalError)
        }
    }

    private fun connectPinnedTlsSocket() {
        val (sslCtx, _) = VelaTlsManager.createPinnedSslContext(cfg.certFingerprint)
        val factory = sslCtx.socketFactory
        var connected: SSLSocket? = null
        var lastErr: Throwable? = null

        for (host in cfg.hostCandidates.distinct().filter { it.isNotBlank() }) {
            try {
                val sock = factory.createSocket() as SSLSocket
                val supported = sock.supportedProtocols.toSet()
                val preferred = listOf("TLSv1.3", "TLSv1.2").filter { supported.contains(it) }
                if (preferred.isNotEmpty()) {
                    sock.enabledProtocols = preferred.toTypedArray()
                }
                sock.tcpNoDelay = true
                sock.sendBufferSize = 512 * 1024
                sock.connect(InetSocketAddress(host, cfg.streamPort), 4000)
                sock.soTimeout = 5000
                sock.startHandshake()
                val leaf = sock.session.peerCertificates?.firstOrNull() as? java.security.cert.X509Certificate
                VelaTlsManager.verifyPinnedCertificate(leaf, cfg.certFingerprint)
                connected = sock
                break
            } catch (e: Throwable) {
                lastErr = e
            }
        }

        val sock = connected ?: throw IllegalStateException(
            "Unable to connect webcam TLS stream: ${lastErr?.message ?: "unreachable"}",
        )
        sslSocket = sock
        val out = DataOutputStream(BufferedOutputStream(sock.outputStream, 64 * 1024))
        val inp = DataInputStream(sock.inputStream)
        dataOut = out
        dataIn = inp

        val tokenBytes = cfg.sessionToken.toByteArray(Charsets.UTF_8)
        val initFlags = if (currentFacing == "front") 1 else 0
        synchronized(writeLock) {
            out.write(WIRE_MAGIC)
            out.writeShort(tokenBytes.size)
            out.write(tokenBytes)
            out.writeShort(actualWidth)
            out.writeShort(actualHeight)
            out.writeShort(actualFps)
            out.writeShort(initFlags)
            out.flush()
        }

        val reply = ByteArray(4)
        inp.readFully(reply)
        if (!reply.contentEquals(WIRE_REPLY_OK)) {
            throw IllegalStateException("PC rejected webcam session handshake")
        }
        sock.soTimeout = 0
    }

    private fun startReverseCommandReader() {
        cmdThread = Thread({
            val inp = dataIn ?: return@Thread
            val cmdBuf = ByteArray(4)
            try {
                while (running.get() && !stopping.get()) {
                    inp.readFully(cmdBuf)
                    when (String(cmdBuf, Charsets.US_ASCII)) {
                        "STOP" -> {
                            stop(null)
                            return@Thread
                        }
                        "SWTC" -> switchCamera()
                        "ROTA" -> rotate90()
                        "KFRM" -> requestSyncFrame()
                    }
                }
            } catch (e: Throwable) {
                if (running.get() && !stopping.get()) {
                    Log.w(TAG, "Reverse command stream closed: ${e.message}")
                    stop("PC closed webcam stream (${e.javaClass.simpleName})")
                }
            }
        }, "VelaWebcamCmd").apply {
            isDaemon = true
            start()
        }
    }

    private fun setupEncoderWithFallback(width: Int, height: Int, fps: Int, bitrateKbps: Int) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val bitrate = (bitrateKbps.coerceIn(1500, 14_000)) * 1000

        fun buildFormat(w: Int, h: Int, f: Int, br: Int, lowLatencyHints: Boolean, baselineProfile: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, f)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                if (lowLatencyHints) {
                    runCatching { setInteger(MediaFormat.KEY_PRIORITY, 0) }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        runCatching { setInteger(MediaFormat.KEY_LATENCY, 1) }
                    }
                }
                if (baselineProfile) {
                    setInteger(
                        MediaFormat.KEY_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
                    )
                    setInteger(
                        MediaFormat.KEY_LEVEL,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel42,
                    )
                }
            }

        val attempts = listOf(
            Triple(width, height, fps) to (true to true),
            Triple(width, height, fps) to (false to false),
            Triple(1280, 720, 30) to (false to false),
        )
        var configured = false
        var lastErr: Throwable? = null
        for ((dims, opts) in attempts) {
            val (w, h, f) = dims
            val (hints, profile) = opts
            try {
                codec.reset()
                val br = if (w >= 1920) bitrate else 4_000_000
                codec.configure(buildFormat(w, h, f, br, hints, profile), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                actualWidth = w
                actualHeight = h
                actualFps = f
                configured = true
                break
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        if (!configured) {
            runCatching { codec.release() }
            throw IllegalStateException("Hardware H.264 encoder configure failed: ${lastErr?.message}")
        }

        val surface = codec.createInputSurface()
        codec.start()
        encoder = codec
        encoderSurface = surface
    }

    private fun releaseEncoder() {
        runCatching { encoder?.signalEndOfInputStream() }
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        encoder = null
        runCatching { encoderSurface?.release() }
        encoderSurface = null
    }

    private data class CameraProfile(
        val cameraId: String,
        val encodeSize: Size,
        val previewSize: Size,
        val fpsRange: Range<Int>,
        val sensorOrientation: Int,
        val supportsContinuousVideoAf: Boolean,
        val supportsVideoStab: Boolean,
    )

    private fun selectCameraProfile(facing: String): CameraProfile {
        val wantedLens = if (facing == "front") {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val ids = cameraManager.cameraIdList
        if (ids.isEmpty()) throw IllegalStateException("No camera hardware available")

        val chosenId = ids.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == wantedLens
        } ?: ids.first()

        val chars = cameraManager.getCameraCharacteristics(chosenId)
        val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val recSizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        val prevSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val common = recSizes.filter { r -> prevSizes.any { p -> p.width == r.width && p.height == r.height } }
        val encodeSize = chooseBestSize(common.ifEmpty { recSizes.ifEmpty { prevSizes } }, cfg.width, cfg.height)
        val previewSize = chooseBestSize(prevSizes.ifEmpty { listOf(encodeSize) }, 1280, 720)

        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList()
            .orEmpty()
        val chosenFps = chooseBestFpsRange(ranges, cfg.fps)

        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val supportsAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        val stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
        val supportsStab = stabModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)

        return CameraProfile(
            cameraId = chosenId,
            encodeSize = encodeSize,
            previewSize = previewSize,
            fpsRange = chosenFps,
            sensorOrientation = sensor,
            supportsContinuousVideoAf = supportsAf,
            supportsVideoStab = supportsStab,
        )
    }

    private fun rebuildPreviewSurfaceLocked(texture: SurfaceTexture?) {
        releasePreviewSurfaceLocked()
        if (texture == null) return
        val pSize = activeProfile?.previewSize ?: Size(1280, 720)
        runCatching {
            texture.setDefaultBufferSize(pSize.width, pSize.height)
            previewSurface = Surface(texture)
        }.onFailure { err ->
            Log.w(TAG, "Preview surface creation failed: ${err.message}")
            previewSurface = null
        }
    }

    private fun releasePreviewSurfaceLocked() {
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    @SuppressLint("MissingPermission")
    private fun openCameraSync(facing: String) {
        val profile = selectCameraProfile(facing)
        activeProfile = profile
        sensorOrientation = profile.sensorOrientation
        val handler = cameraHandler ?: throw IllegalStateException("Camera thread missing")
        val latch = CountDownLatch(1)
        var openErr: String? = null

        cameraManager.openCamera(
            profile.cameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    try {
                        if (stopping.get()) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        if (previewSurface == null && previewTexture != null) {
                            rebuildPreviewSurfaceLocked(previewTexture)
                        }
                        createCaptureSessionLocked(allowPreview = true)
                    } catch (e: Throwable) {
                        Log.w(TAG, "onOpened session setup failed: ${e.message}", e)
                        openErr = e.message ?: "Camera session failed"
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    runCatching { camera.close() }
                    if (cameraDevice == camera) cameraDevice = null
                    latch.countDown()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    openErr = "Camera2 error ($error)"
                    runCatching { camera.close() }
                    if (cameraDevice == camera) cameraDevice = null
                    latch.countDown()
                }
            },
            handler,
        )

        if (!latch.await(5000, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("Timed out opening camera")
        }
        if (openErr != null) {
            throw IllegalStateException(openErr)
        }
    }

    @Suppress("DEPRECATION")
    private fun createCaptureSessionLocked(allowPreview: Boolean, fallback30Fps: Boolean = false) {
        val cam = cameraDevice ?: return
        val encSurf = encoderSurface?.takeIf { it.isValid } ?: return
        val handler = cameraHandler ?: return
        val profile = activeProfile

        val targets = buildList {
            add(encSurf)
            if (allowPreview) {
                previewSurface?.takeIf { it.isValid }?.let { add(it) }
            }
        }
        runCatching { captureSession?.close() }
        captureSession = null

        val chosenFps = if (fallback30Fps) {
            Range(30, 30)
        } else {
            profile?.fpsRange ?: Range(actualFps.coerceAtMost(30), actualFps)
        }

        try {
            cam.createCaptureSession(
                targets,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (stopping.get() || cameraDevice != cam) {
                            runCatching { session.close() }
                            return
                        }
                        captureSession = session
                        runCatching {
                            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                targets.forEach { addTarget(it) }
                                if (profile?.supportsContinuousVideoAf == true) {
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                }
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, chosenFps)
                                if (profile?.supportsVideoStab == true) {
                                    set(
                                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON,
                                    )
                                }
                            }
                            session.setRepeatingRequest(req.build(), null, handler)
                        }.onFailure { err ->
                            Log.w(TAG, "setRepeatingRequest failed: ${err.message}")
                            if (!fallback30Fps) {
                                createCaptureSessionLocked(allowPreview = false, fallback30Fps = true)
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.w(TAG, "CameraCaptureSession configure failed (allowPreview=$allowPreview, fb30=$fallback30Fps)")
                        if (allowPreview) {
                            createCaptureSessionLocked(allowPreview = false, fallback30Fps = fallback30Fps)
                        } else if (!fallback30Fps) {
                            createCaptureSessionLocked(allowPreview = false, fallback30Fps = true)
                        }
                    }
                },
                handler,
            )
        } catch (e: Throwable) {
            Log.w(TAG, "createCaptureSession threw: ${e.message}")
            if (allowPreview) {
                createCaptureSessionLocked(allowPreview = false, fallback30Fps = fallback30Fps)
            } else if (!fallback30Fps) {
                createCaptureSessionLocked(allowPreview = false, fallback30Fps = true)
            } else {
                stop("Camera2 session unsupported: ${e.message}")
            }
        }
    }

    private fun closeCameraOnly() {
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
    }

    private fun drainEncoderLoop() {
        val info = MediaCodec.BufferInfo()
        var frameCount = 0
        var lastStatsMs = System.currentTimeMillis()
        var scratch = ByteArray(128 * 1024)

        while (running.get() && !stopping.get()) {
            val codec = encoder ?: break
            val idx = codec.dequeueOutputBuffer(info, 20_000L)
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER || idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue
            }
            if (idx < 0) continue

            try {
                val buf: ByteBuffer? = codec.getOutputBuffer(idx)
                if (buf != null && info.size > 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                    if (isConfig) {
                        val cfgBytes = ByteArray(info.size)
                        buf.get(cfgBytes)
                        cachedConfigNal = cfgBytes
                        writePacket(
                            packetType = PKT_H264,
                            flags = buildFrameFlags(isKey = false, isConfig = true),
                            ptsUs = info.presentationTimeUs,
                            data = cfgBytes,
                            len = cfgBytes.size,
                        )
                    } else {
                        val spsPps = if (isKey) cachedConfigNal else null
                        val totalLen = info.size + (spsPps?.size ?: 0)
                        if (scratch.size < totalLen) {
                            scratch = ByteArray(totalLen + 16 * 1024)
                        }
                        var off = 0
                        if (spsPps != null) {
                            System.arraycopy(spsPps, 0, scratch, 0, spsPps.size)
                            off = spsPps.size
                        }
                        buf.get(scratch, off, info.size)
                        writePacket(
                            packetType = PKT_H264,
                            flags = buildFrameFlags(isKey = isKey, isConfig = false),
                            ptsUs = info.presentationTimeUs,
                            data = scratch,
                            len = totalLen,
                        )
                        frameCount++
                    }
                }
            } finally {
                runCatching { codec.releaseOutputBuffer(idx, false) }
            }

            val now = System.currentTimeMillis()
            if (now - lastStatsMs >= 1000L) {
                val measuredFps = ((frameCount * 1000L) / (now - lastStatsMs).coerceAtLeast(1L)).toInt()
                frameCount = 0
                lastStatsMs = now
                notifyStats(measuredFps.coerceIn(0, 120))
            }
        }
    }

    private fun computeEffectiveRotation(): Int {
        val displayDeg = when (displayRotationProvider()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return computeUprightRotation(
            sensorOrientation = sensorOrientation,
            displayDegrees = displayDeg,
            isFront = currentFacing == "front",
            manualOffset = manualRotation.get(),
        )
    }

    private fun buildFrameFlags(isKey: Boolean, isConfig: Boolean): Int {
        val rotQuad = (computeEffectiveRotation() / 90) and 0x03
        var f = rotQuad shl 2
        if (isKey) f = f or 0x01
        if (isConfig) f = f or 0x02
        if (currentFacing == "front") f = f or 0x10
        return f
    }

    private fun writePacket(packetType: Int, flags: Int, ptsUs: Long, data: ByteArray, len: Int) {
        val out = dataOut ?: return
        synchronized(writeLock) {
            out.writeByte(packetType)
            out.writeByte(flags)
            out.writeShort(0)
            out.writeLong(ptsUs)
            out.writeInt(len)
            if (len > 0) {
                out.write(data, 0, len)
            }
            out.flush()
        }
    }

    private fun sendMetadataPacket() {
        val buf = ByteBuffer.allocate(8)
        buf.putShort(actualWidth.toShort())
        buf.putShort(actualHeight.toShort())
        buf.putShort(computeEffectiveRotation().toShort())
        buf.put(if (currentFacing == "front") 1.toByte() else 0.toByte())
        buf.put(0.toByte())
        runCatching {
            writePacket(PKT_META, buildFrameFlags(false, false), 0L, buf.array(), 8)
        }
    }

    private fun sendEosBestEffort() {
        val out = dataOut ?: return
        synchronized(writeLock) {
            out.writeByte(PKT_EOS)
            out.writeByte(0)
            out.writeShort(0)
            out.writeLong(0L)
            out.writeInt(0)
            out.flush()
        }
    }

    private fun notifyStats(measuredFps: Int) {
        onStats(
            WebcamStreamStats(
                streaming = running.get() && !stopping.get(),
                width = actualWidth,
                height = actualHeight,
                fps = measuredFps,
                facing = currentFacing,
                rotationDeg = computeEffectiveRotation(),
            ),
        )
    }

    companion object {
        private const val TAG = "VelaWebcam"
        private val WIRE_MAGIC = byteArrayOf('V'.code.toByte(), 'L'.code.toByte(), 'C'.code.toByte(), '1'.code.toByte())
        private val WIRE_REPLY_OK = byteArrayOf('O'.code.toByte(), 'K'.code.toByte(), 0, 0)

        const val PKT_H264 = 1
        const val PKT_META = 2
        const val PKT_PING = 3
        const val PKT_EOS = 4

        fun computeUprightRotation(
            sensorOrientation: Int,
            displayDegrees: Int,
            isFront: Boolean,
            manualOffset: Int,
        ): Int {
            val base = if (isFront) {
                (sensorOrientation + displayDegrees) % 360
            } else {
                (sensorOrientation - displayDegrees + 360) % 360
            }
            return ((base + manualOffset) % 360 + 360) % 360
        }

        fun chooseBestSize(sizes: List<Size>, targetW: Int, targetH: Int): Size {
            val capped = sizes.filter { it.width <= targetW && it.height <= targetH && it.width >= 640 && it.height >= 360 }
            val exact = capped.firstOrNull { it.width == targetW && it.height == targetH }
            if (exact != null) return exact
            val ratio16x9 = capped.filter { kotlin.math.abs(it.width.toDouble() / it.height - 16.0 / 9.0) < 0.08 }
            return ratio16x9.maxByOrNull { it.width * it.height }
                ?: capped.maxByOrNull { it.width * it.height }
                ?: Size(1280, 720)
        }

        fun chooseBestFpsRange(ranges: List<Range<Int>>, targetFps: Int): Range<Int> {
            val exact = ranges.firstOrNull { it.lower == targetFps && it.upper == targetFps }
            if (exact != null) return exact
            val variable = ranges.firstOrNull { it.upper == targetFps && it.lower >= 15 }
            if (variable != null) return variable
            val capped = ranges.filter { it.upper <= targetFps }
            return capped.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
                ?: Range(30, 30)
        }
    }
}
