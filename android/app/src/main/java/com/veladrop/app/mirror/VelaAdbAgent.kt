package com.veladrop.app.mirror

import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import dalvik.system.PathClassLoader
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * On-demand ADB shell helper (launched exclusively by PC via `adb shell app_process`, never by app runtime).
 * Provides:
 *  - `--video`: hardware MediaCodec H.264/H.265 display mirror stream (VLM1 framed Annex-B packets)
 *  - `--control`: ultra-low-latency InputManager mouse/touch/scroll/keyboard injection + display power toggle
 * Zero background overhead (0 MB idle) and Play Protect safe (no AccessibilityService).
 */
object VelaAdbAgent {
    const val MAGIC_0: Byte = 0x56 // 'V'
    const val MAGIC_1: Byte = 0x4C // 'L'
    const val MAGIC_2: Byte = 0x4D // 'M'
    const val MAGIC_3: Byte = 0x31 // '1'
    const val PACKET_HEADER_SIZE: Int = 22
    const val CODEC_H264: Int = 0
    const val CODEC_H265: Int = 1
    const val FLAG_CONFIG: Int = 1
    const val FLAG_KEYFRAME: Int = 2

    private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
    private const val POWER_MODE_OFF = 0
    private const val POWER_MODE_NORMAL = 2

    data class VideoArgs(
        val maxSize: Int = 1280,
        val bitrate: Int = 8_000_000,
        val fps: Int = 60,
        val codec: String = "h264",
        val screenOff: Boolean = false,
    )

    data class DisplayMetricsInfo(
        val width: Int,
        val height: Int,
        val rotation: Int,
        val layerStack: Int = 0,
    )

    sealed class ControlCommand {
        data class Move(val x: Float, val y: Float, val buttons: Int) : ControlCommand()
        data class Down(val x: Float, val y: Float, val button: Int) : ControlCommand()
        data class Up(val x: Float, val y: Float, val button: Int) : ControlCommand()
        data class Scroll(val x: Float, val y: Float, val hScroll: Float, val vScroll: Float) : ControlCommand()
        data class Key(val keyCode: Int, val metaState: Int, val action: Int) : ControlCommand()
        data class Text(val text: String) : ControlCommand()
        data class ScreenPower(val on: Boolean) : ControlCommand()
        data object UhidOpen : ControlCommand()
        data class UhidMove(val buttons: Int, val dx: Int, val dy: Int, val wheel: Int) : ControlCommand()
        data object UhidClose : ControlCommand()
        data object Wake : ControlCommand()
        data object Size : ControlCommand()
        data object Ping : ControlCommand()
        data object Quit : ControlCommand()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println("VELA_AGENT_ERR:missing mode (--video or --control)")
            return
        }
        when (args[0]) {
            "--video" -> runVideoMode(parseVideoArgs(args))
            "--control" -> runControlMode()
            else -> System.err.println("VELA_AGENT_ERR:unknown mode ${args[0]}")
        }
    }

    internal fun parseVideoArgs(args: Array<String>): VideoArgs {
        var maxSize = 1280
        var bitrate = 8_000_000
        var fps = 60
        var codec = "h264"
        var screenOff = false
        var i = 1
        while (i < args.size) {
            when (args[i]) {
                "--max-size" -> if (i + 1 < args.size) {
                    maxSize = args[++i].toIntOrNull()?.coerceIn(360, 2560) ?: maxSize
                }
                "--bitrate" -> if (i + 1 < args.size) {
                    bitrate = args[++i].toIntOrNull()?.coerceIn(500_000, 24_000_000) ?: bitrate
                }
                "--fps" -> if (i + 1 < args.size) {
                    fps = args[++i].toIntOrNull()?.coerceIn(15, 120) ?: fps
                }
                "--codec" -> if (i + 1 < args.size) {
                    val c = args[++i].lowercase()
                    codec = if (c == "h265" || c == "hevc") "h265" else "h264"
                }
                "--screen-off" -> screenOff = true
            }
            i++
        }
        return VideoArgs(maxSize, bitrate, fps, codec, screenOff)
    }

    internal fun computeAlignedVideoSize(
        displayWidth: Int,
        displayHeight: Int,
        maxSize: Int,
    ): Pair<Int, Int> {
        val safeW = max(16, displayWidth)
        val safeH = max(16, displayHeight)
        val major = max(safeW, safeH)
        val scale = if (maxSize > 0 && major > maxSize) {
            maxSize.toDouble() / major.toDouble()
        } else {
            1.0
        }
        val rawW = (safeW * scale).roundToInt()
        val rawH = (safeH * scale).roundToInt()
        // Hardware MediaCodec requires multiples of 16 (at least 16x16)
        val alignedW = max(16, ((rawW + 8) / 16) * 16)
        val alignedH = max(16, ((rawH + 8) / 16) * 16)
        return alignedW to alignedH
    }

    internal fun encodePacketHeader(
        codecId: Int,
        flags: Int,
        width: Int,
        height: Int,
        ptsUs: Long,
        payloadLen: Int,
    ): ByteArray {
        val buf = ByteBuffer.allocate(PACKET_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(MAGIC_2)
        buf.put(MAGIC_3)
        buf.put(codecId.toByte())
        buf.put(flags.toByte())
        buf.putShort(width.coerceIn(0, 65535).toShort())
        buf.putShort(height.coerceIn(0, 65535).toShort())
        buf.putLong(ptsUs)
        buf.putInt(payloadLen)
        return buf.array()
    }

    internal fun parseControlLine(
        line: String,
        base64Decoder: (String) -> ByteArray = { Base64.decode(it, Base64.DEFAULT) },
    ): ControlCommand? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(' ')
        return when (parts[0].uppercase()) {
            "MOVE" -> {
                if (parts.size < 4) return null
                val x = parts[1].toFloatOrNull() ?: return null
                val y = parts[2].toFloatOrNull() ?: return null
                val buttons = parts[3].toIntOrNull() ?: 0
                ControlCommand.Move(x, y, buttons)
            }
            "DOWN" -> {
                if (parts.size < 4) return null
                val x = parts[1].toFloatOrNull() ?: return null
                val y = parts[2].toFloatOrNull() ?: return null
                val button = parts[3].toIntOrNull() ?: 1
                ControlCommand.Down(x, y, button)
            }
            "UP" -> {
                if (parts.size < 4) return null
                val x = parts[1].toFloatOrNull() ?: return null
                val y = parts[2].toFloatOrNull() ?: return null
                val button = parts[3].toIntOrNull() ?: 1
                ControlCommand.Up(x, y, button)
            }
            "SCROLL" -> {
                if (parts.size < 5) return null
                val x = parts[1].toFloatOrNull() ?: return null
                val y = parts[2].toFloatOrNull() ?: return null
                val h = parts[3].toFloatOrNull() ?: 0f
                val v = parts[4].toFloatOrNull() ?: 0f
                ControlCommand.Scroll(x, y, h, v)
            }
            "KEY" -> {
                if (parts.size < 4) return null
                val code = parts[1].toIntOrNull() ?: return null
                val meta = parts[2].toIntOrNull() ?: 0
                val action = parts[3].toIntOrNull() ?: 2
                ControlCommand.Key(code, meta, action)
            }
            "TEXT" -> {
                if (parts.size < 2) return null
                val b64 = trimmed.substringAfter(' ').trim()
                val decoded = try {
                    String(base64Decoder(b64), StandardCharsets.UTF_8)
                } catch (_: Throwable) {
                    return null
                }
                ControlCommand.Text(decoded)
            }
            "SCREEN" -> {
                if (parts.size < 2) return null
                val on = parts[1] != "0"
                ControlCommand.ScreenPower(on)
            }
            "UHID_OPEN" -> ControlCommand.UhidOpen
            "UHID_MOVE" -> {
                if (parts.size < 5) return null
                val b = parts[1].toIntOrNull() ?: 0
                val dx = parts[2].toIntOrNull() ?: 0
                val dy = parts[3].toIntOrNull() ?: 0
                val w = parts[4].toIntOrNull() ?: 0
                ControlCommand.UhidMove(b, dx, dy, w)
            }
            "UHID_CLOSE" -> ControlCommand.UhidClose
            "WAKE" -> ControlCommand.Wake
            "SIZE" -> ControlCommand.Size
            "PING" -> ControlCommand.Ping
            "QUIT" -> ControlCommand.Quit
            else -> null
        }
    }

    // ---------------------------------------------------------
    // Video Streaming Engine (--video)
    // ---------------------------------------------------------

    private fun runVideoMode(args: VideoArgs) {
        val displayInfo = queryPrimaryDisplayInfo()
        val (videoW, videoH) = computeAlignedVideoSize(displayInfo.width, displayInfo.height, args.maxSize)
        val isHevc = args.codec == "h265"
        val mime = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val codecId = if (isHevc) CODEC_H265 else CODEC_H264

        val codec = try {
            MediaCodec.createEncoderByType(mime)
        } catch (e: Throwable) {
            System.err.println("VELA_VIDEO_ERR:encoder_create:${e.message}")
            return
        }

        val format = MediaFormat.createVideoFormat(mime, videoW, videoH).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, args.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, args.fps)
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, args.fps.toFloat())
            }
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (_: Throwable) {
            // Retry without KEY_LOW_LATENCY if encoder rejects it
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 0)
                }
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e2: Throwable) {
                System.err.println("VELA_VIDEO_ERR:encoder_configure:${e2.message}")
                codec.release()
                return
            }
        }

        val inputSurface = codec.createInputSurface()
        val displayHandle = createMirroredDisplay(displayInfo, videoW, videoH, inputSurface)
        if (displayHandle == null) {
            System.err.println("VELA_VIDEO_ERR:virtual_display_unavailable")
            inputSurface.release()
            codec.release()
            return
        }

        val powerController = DisplayPowerController()
        var screenTurnedOff = false
        if (args.screenOff) {
            screenTurnedOff = powerController.setDisplayPower(false)
        }

        val running = AtomicBoolean(true)
        Runtime.getRuntime().addShutdownHook(Thread {
            running.set(false)
            if (screenTurnedOff) {
                powerController.setDisplayPower(true)
            }
        })

        val out: OutputStream = BufferedOutputStream(FileOutputStream(FileDescriptor.out), 65536)
        val bufferInfo = MediaCodec.BufferInfo()
        try {
            codec.start()
            while (running.get()) {
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 50_000L)
                if (outIdx >= 0) {
                    val buf = codec.getOutputBuffer(outIdx)
                    if (buf != null && bufferInfo.size > 0) {
                        buf.position(bufferInfo.offset)
                        buf.limit(bufferInfo.offset + bufferInfo.size)
                        val payload = ByteArray(bufferInfo.size)
                        buf.get(payload)

                        var flags = 0
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            flags = flags or FLAG_CONFIG
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                            flags = flags or FLAG_KEYFRAME
                        }
                        val header = encodePacketHeader(
                            codecId = codecId,
                            flags = flags,
                            width = videoW,
                            height = videoH,
                            ptsUs = bufferInfo.presentationTimeUs,
                            payloadLen = payload.size,
                        )
                        out.write(header)
                        out.write(payload)
                        out.flush()
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        } catch (_: Throwable) {
            // Broken pipe when PC stops mirroring
        } finally {
            if (screenTurnedOff) {
                powerController.setDisplayPower(true)
            }
            try {
                displayHandle.release()
            } catch (_: Throwable) {
            }
            try {
                codec.stop()
            } catch (_: Throwable) {
            }
            try {
                codec.release()
            } catch (_: Throwable) {
            }
            try {
                inputSurface.release()
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------------------------------------------------
    // Low-Latency Control Engine (--control)
    // ---------------------------------------------------------

    private fun runControlMode() {
        val injector = InputInjector()
        val power = DisplayPowerController()
        val uhidMouse = UhidMouseDevice()
        var downTimeMs = 0L
        var screenOffByUs = false

        val info = queryPrimaryDisplayInfo()
        println(
            "{\"ready\":true,\"width\":${info.width},\"height\":${info.height}," +
                "\"rotation\":${info.rotation},\"inputReady\":${injector.isAvailable}," +
                "\"powerReady\":${power.isAvailable},\"uhidAvailable\":${uhidMouse.isSupported}}"
        )
        System.out.flush()

        val reader = BufferedReader(InputStreamReader(System.`in`, StandardCharsets.UTF_8))
        try {
            while (true) {
                val line = reader.readLine() ?: break
                val cmd = parseControlLine(line) ?: continue
                when (cmd) {
                    is ControlCommand.Move -> {
                        val now = SystemClock.uptimeMillis()
                        if ((cmd.buttons and 1) != 0) {
                            val dt = if (downTimeMs > 0L) downTimeMs else now
                            injector.injectTouchMotion(dt, now, MotionEvent.ACTION_MOVE, cmd.x, cmd.y)
                        } else {
                            injector.injectMouseHover(now, cmd.x, cmd.y)
                        }
                    }
                    is ControlCommand.Down -> {
                        val now = SystemClock.uptimeMillis()
                        if (cmd.button == 2) {
                            // Right-click -> Android BACK
                            injector.injectKeyClick(KeyEvent.KEYCODE_BACK, 0)
                        } else if (cmd.button == 4) {
                            // Middle-click -> Android HOME
                            injector.injectKeyClick(KeyEvent.KEYCODE_HOME, 0)
                        } else {
                            downTimeMs = now
                            injector.injectTouchMotion(
                                downTime = now,
                                eventTime = now,
                                action = MotionEvent.ACTION_DOWN,
                                x = cmd.x,
                                y = cmd.y,
                            )
                        }
                    }
                    is ControlCommand.Up -> {
                        val now = SystemClock.uptimeMillis()
                        if (cmd.button == 1) {
                            val dt = if (downTimeMs > 0L) downTimeMs else now
                            injector.injectTouchMotion(
                                downTime = dt,
                                eventTime = now,
                                action = MotionEvent.ACTION_UP,
                                x = cmd.x,
                                y = cmd.y,
                            )
                            downTimeMs = 0L
                        }
                    }
                    is ControlCommand.Scroll -> {
                        val now = SystemClock.uptimeMillis()
                        injector.injectMouseScroll(now, cmd.x, cmd.y, cmd.hScroll, cmd.vScroll)
                    }
                    is ControlCommand.Key -> {
                        when (cmd.action) {
                            0 -> injector.injectKey(KeyEvent.ACTION_DOWN, cmd.keyCode, cmd.metaState)
                            1 -> injector.injectKey(KeyEvent.ACTION_UP, cmd.keyCode, cmd.metaState)
                            else -> injector.injectKeyClick(cmd.keyCode, cmd.metaState)
                        }
                    }
                    is ControlCommand.Text -> {
                        injector.injectText(cmd.text)
                    }
                    is ControlCommand.ScreenPower -> {
                        val ok = power.setDisplayPower(cmd.on)
                        if (ok) screenOffByUs = !cmd.on
                        println("{\"screenOn\":${cmd.on},\"ok\":$ok}")
                        System.out.flush()
                    }
                    ControlCommand.UhidOpen -> {
                        val ok = uhidMouse.open()
                        println("{\"uhidOpen\":$ok}")
                        System.out.flush()
                    }
                    is ControlCommand.UhidMove -> {
                        uhidMouse.sendReport(cmd.buttons, cmd.dx, cmd.dy, cmd.wheel)
                    }
                    ControlCommand.UhidClose -> {
                        uhidMouse.close()
                    }
                    ControlCommand.Wake -> {
                        injector.injectKeyClick(KeyEvent.KEYCODE_WAKEUP, 0)
                    }
                    ControlCommand.Size -> {
                        val cur = queryPrimaryDisplayInfo()
                        println("{\"width\":${cur.width},\"height\":${cur.height},\"rotation\":${cur.rotation}}")
                        System.out.flush()
                    }
                    ControlCommand.Ping -> {
                        println("{\"pong\":true}")
                        System.out.flush()
                    }
                    ControlCommand.Quit -> break
                }
            }
        } catch (_: Throwable) {
            // Stream closed
        } finally {
            uhidMouse.close()
            if (screenOffByUs) {
                power.setDisplayPower(true)
            }
        }
    }

    // ---------------------------------------------------------
    // Reflection Helpers (Android 11-16 Shell UID)
    // ---------------------------------------------------------

    private fun queryPrimaryDisplayInfo(): DisplayMetricsInfo {
        try {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val getInstance = dmgClass.getMethod("getInstance")
            val dmg = getInstance.invoke(null)
            val getDisplayInfo = dmgClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            val info = getDisplayInfo.invoke(dmg, 0)
            if (info != null) {
                val cls = info.javaClass
                val w = cls.getField("logicalWidth").getInt(info)
                val h = cls.getField("logicalHeight").getInt(info)
                val rot = cls.getField("rotation").getInt(info)
                val stack = try {
                    cls.getField("layerStack").getInt(info)
                } catch (_: Throwable) {
                    0
                }
                if (w > 0 && h > 0) {
                    return DisplayMetricsInfo(w, h, rot, stack)
                }
            }
        } catch (_: Throwable) {
        }
        return DisplayMetricsInfo(1080, 2400, 0, 0)
    }

    private interface MirrorDisplayHandle {
        fun release()
    }

    private fun createMirroredDisplay(
        info: DisplayMetricsInfo,
        videoW: Int,
        videoH: Int,
        surface: Surface,
    ): MirrorDisplayHandle? {
        // Strategy A: Android 12-16 DisplayManager.createVirtualDisplay(String, int, int, int, Surface)
        try {
            val dmClass = Class.forName("android.hardware.display.DisplayManager")
            val createMethod = dmClass.getMethod(
                "createVirtualDisplay",
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Surface::class.java,
            )
            val vd = createMethod.invoke(null, "vela-mirror", videoW, videoH, 0, surface)
            if (vd != null) {
                return object : MirrorDisplayHandle {
                    override fun release() {
                        try {
                            vd.javaClass.getMethod("release").invoke(vd)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        // Strategy B: Android 11-14 SurfaceControl.createDisplay
        try {
            val scClass = Class.forName("android.view.SurfaceControl")
            val createDisplay = scClass.getMethod(
                "createDisplay",
                String::class.java,
                Boolean::class.javaPrimitiveType,
            )
            val displayToken = createDisplay.invoke(null, "vela-mirror", false) as? IBinder
                ?: return null

            val openTx = scClass.getMethod("openTransaction")
            val closeTx = scClass.getMethod("closeTransaction")
            val setSurface = scClass.getMethod(
                "setDisplaySurface",
                IBinder::class.java,
                Surface::class.java,
            )
            val setProj = scClass.getMethod(
                "setDisplayProjection",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
                Rect::class.java,
                Rect::class.java,
            )
            val setStack = scClass.getMethod(
                "setDisplayLayerStack",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
            )

            openTx.invoke(null)
            try {
                setSurface.invoke(null, displayToken, surface)
                setProj.invoke(
                    null,
                    displayToken,
                    0,
                    Rect(0, 0, info.width, info.height),
                    Rect(0, 0, videoW, videoH),
                )
                setStack.invoke(null, displayToken, info.layerStack)
            } finally {
                closeTx.invoke(null)
            }

            return object : MirrorDisplayHandle {
                override fun release() {
                    try {
                        scClass.getMethod("destroyDisplay", IBinder::class.java)
                            .invoke(null, displayToken)
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private class InputInjector {
        private val managerObj: Any?
        private val injectMethod: Method?
        private val setDisplayIdMethod: Method? = try {
            InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            null
        }
        private val kcm: KeyCharacterMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)

        val isAvailable: Boolean
            get() = managerObj != null && injectMethod != null

        init {
            var mgr: Any? = null
            var method: Method? = null
            // Android 14+ uses InputManagerGlobal; Android 11-13 uses InputManager
            for (className in listOf(
                "android.hardware.input.InputManagerGlobal",
                "android.hardware.input.InputManager",
            )) {
                try {
                    val cls = Class.forName(className)
                    val inst = cls.getMethod("getInstance").invoke(null)
                    val inj = cls.getMethod(
                        "injectInputEvent",
                        InputEvent::class.java,
                        Int::class.javaPrimitiveType,
                    )
                    if (inst != null) {
                        mgr = inst
                        method = inj
                        break
                    }
                } catch (_: Throwable) {
                }
            }
            managerObj = mgr
            injectMethod = method
        }

        private fun inject(event: InputEvent): Boolean {
            val mgr = managerObj ?: return false
            val m = injectMethod ?: return false
            try {
                setDisplayIdMethod?.invoke(event, 0)
            } catch (_: Throwable) {
            }
            return try {
                (m.invoke(mgr, event, INJECT_INPUT_EVENT_MODE_ASYNC) as? Boolean) ?: true
            } catch (_: Throwable) {
                false
            }
        }

        fun injectTouchMotion(
            downTime: Long,
            eventTime: Long,
            action: Int,
            x: Float,
            y: Float,
        ) {
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                    size = 1f
                }
            )
            val event = MotionEvent.obtain(
                downTime,
                eventTime,
                action,
                1,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
            try {
                inject(event)
            } finally {
                event.recycle()
            }
        }

        fun injectMouseHover(eventTime: Long, x: Float, y: Float) {
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                }
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = 0f
                    size = 1f
                }
            )
            val event = MotionEvent.obtain(
                eventTime,
                eventTime,
                MotionEvent.ACTION_HOVER_MOVE,
                1,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0,
            )
            try {
                inject(event)
            } finally {
                event.recycle()
            }
        }

        fun injectMouseScroll(
            eventTime: Long,
            x: Float,
            y: Float,
            hScroll: Float,
            vScroll: Float,
        ) {
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                }
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
                    setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
                }
            )
            val event = MotionEvent.obtain(
                eventTime,
                eventTime,
                MotionEvent.ACTION_SCROLL,
                1,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0,
            )
            try {
                inject(event)
            } finally {
                event.recycle()
            }
        }

        fun injectKey(action: Int, keyCode: Int, metaState: Int) {
            val now = SystemClock.uptimeMillis()
            val event = KeyEvent(
                now,
                now,
                action,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD,
            )
            inject(event)
        }

        fun injectKeyClick(keyCode: Int, metaState: Int) {
            injectKey(KeyEvent.ACTION_DOWN, keyCode, metaState)
            injectKey(KeyEvent.ACTION_UP, keyCode, metaState)
        }

        fun injectText(text: String) {
            if (text.isEmpty()) return
            val events = kcm.getEvents(text.toCharArray())
            if (events != null) {
                for (ev in events) {
                    inject(ev)
                }
            }
        }
    }

    private class DisplayPowerController {
        private val scClass: Class<*>? = try {
            Class.forName("android.view.SurfaceControl")
        } catch (_: Throwable) {
            null
        }
        private val setPowerMethod: Method? = try {
            scClass?.getMethod(
                "setDisplayPowerMode",
                IBinder::class.java,
                Int::class.javaPrimitiveType,
            )
        } catch (_: Throwable) {
            null
        }

        val isAvailable: Boolean
            get() = setPowerMethod != null && resolvePrimaryDisplayToken() != null

        private fun resolvePrimaryDisplayToken(): IBinder? {
            // Android 14-16: com.android.server.display.DisplayControl lives in /system/framework/services.jar
            try {
                val dcClass = try {
                    Class.forName("com.android.server.display.DisplayControl")
                } catch (_: Throwable) {
                    val loader = PathClassLoader(
                        "/system/framework/services.jar",
                        ClassLoader.getSystemClassLoader(),
                    )
                    loader.loadClass("com.android.server.display.DisplayControl")
                }
                val ids = dcClass.getMethod("getPhysicalDisplayIds").invoke(null) as? LongArray
                if (ids != null && ids.isNotEmpty()) {
                    val tok = dcClass.getMethod(
                        "getPhysicalDisplayToken",
                        Long::class.javaPrimitiveType,
                    ).invoke(null, ids[0]) as? IBinder
                    if (tok != null) return tok
                }
            } catch (_: Throwable) {
            }
            // Android 11-13: SurfaceControl.getPhysicalDisplayIds/Token
            try {
                val sc = scClass ?: return null
                val ids = sc.getMethod("getPhysicalDisplayIds").invoke(null) as? LongArray
                if (ids != null && ids.isNotEmpty()) {
                    val tok = sc.getMethod(
                        "getPhysicalDisplayToken",
                        Long::class.javaPrimitiveType,
                    ).invoke(null, ids[0]) as? IBinder
                    if (tok != null) return tok
                }
            } catch (_: Throwable) {
            }
            // Legacy fallback: SurfaceControl.getInternalDisplayToken
            try {
                val sc = scClass ?: return null
                return sc.getMethod("getInternalDisplayToken").invoke(null) as? IBinder
            } catch (_: Throwable) {
            }
            return null
        }

        fun setDisplayPower(on: Boolean): Boolean {
            val method = setPowerMethod ?: return false
            val token = resolvePrimaryDisplayToken() ?: return false
            return try {
                method.invoke(null, token, if (on) POWER_MODE_NORMAL else POWER_MODE_OFF)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * On-demand Linux /dev/uhid virtual HID mouse (scrcpy pattern, shell UID).
     * Creates a native Android OS mouse pointer only while PC -> Phone Universal Control is active
     * and destroys it immediately on return to PC (0 MB idle).
     */
    private class UhidMouseDevice {
        private var fd: FileDescriptor? = null

        val isSupported: Boolean
            get() = try {
                java.io.File("/dev/uhid").canWrite()
            } catch (_: Throwable) {
                false
            }

        fun open(): Boolean {
            if (fd != null) return true
            return try {
                val opened = Os.open("/dev/uhid", OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
                val desc = HID_MOUSE_DESCRIPTOR
                // Full struct uhid_event size for UHID_CREATE2 (4 + 276 + 4096 = 4376 bytes)
                val buf = ByteBuffer.allocate(4376).order(ByteOrder.LITTLE_ENDIAN)
                buf.putInt(11) // UHID_CREATE2
                val nameBytes = "Vela Universal Mouse".toByteArray(StandardCharsets.UTF_8)
                buf.position(4)
                buf.put(nameBytes, 0, nameBytes.size.coerceAtMost(127))
                buf.position(260)
                buf.putShort(desc.size.toShort()) // rd_size
                buf.putShort(0x06.toShort()) // BUS_VIRTUAL
                buf.putInt(0x18D1) // vendor
                buf.putInt(0x564C) // product "VL"
                buf.putInt(0) // version
                buf.putInt(0) // country
                buf.put(desc)
                val arr = buf.array()
                Os.write(opened, arr, 0, arr.size)
                fd = opened
                // Wait briefly for kernel UHID_START + Android PointerChoreographer to attach
                // Linux uhid_char_read requires full struct uhid_event size (4376 bytes)
                val readBuf = ByteArray(4376)
                val deadline = SystemClock.uptimeMillis() + 300L
                while (SystemClock.uptimeMillis() < deadline) {
                    try {
                        val n = Os.read(opened, readBuf, 0, readBuf.size)
                        if (n >= 4) {
                            val evType = ByteBuffer.wrap(readBuf, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                            if (evType == 2) break // UHID_START
                        }
                    } catch (_: Throwable) {
                    }
                    try {
                        Thread.sleep(15)
                    } catch (_: Throwable) {
                        break
                    }
                }
                try {
                    Thread.sleep(50)
                } catch (_: Throwable) {
                }
                // Wake PointerChoreographer so the Android arrow cursor renders immediately
                sendReport(0, 2, 0, 0)
                sendReport(0, -1, 0, 0)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun sendReport(buttons: Int, dx: Int, dy: Int, wheel: Int) {
            val f = fd ?: return
            var remX = dx
            var remY = dy
            var remW = wheel
            // Split large deltas into <= 127-byte HID steps
            var steps = 0
            do {
                val sx = remX.coerceIn(-127, 127)
                val sy = remY.coerceIn(-127, 127)
                val sw = remW.coerceIn(-127, 127)
                remX -= sx
                remY -= sy
                remW -= sw

                val buf = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
                buf.putInt(12) // UHID_INPUT2
                buf.putShort(4) // 4-byte mouse report
                buf.put((buttons and 0x07).toByte())
                buf.put(sx.toByte())
                buf.put(sy.toByte())
                buf.put(sw.toByte())
                val arr = buf.array()
                try {
                    Os.write(f, arr, 0, arr.size)
                } catch (_: Throwable) {
                    return
                }
                steps++
            } while ((remX != 0 || remY != 0 || remW != 0) && steps < 16)
        }

        fun close() {
            val f = fd ?: return
            fd = null
            try {
                val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                buf.putInt(1) // UHID_DESTROY
                val arr = buf.array()
                Os.write(f, arr, 0, arr.size)
            } catch (_: Throwable) {
            }
            try {
                Os.close(f)
            } catch (_: Throwable) {
            }
        }

        companion object {
            private val HID_MOUSE_DESCRIPTOR = byteArrayOf(
                0x05, 0x01,
                0x09, 0x02,
                0xA1.toByte(), 0x01,
                0x09, 0x01,
                0xA1.toByte(), 0x00,
                0x05, 0x09,
                0x19, 0x01,
                0x29, 0x03,
                0x15, 0x00,
                0x25, 0x01,
                0x95.toByte(), 0x03,
                0x75, 0x01,
                0x81.toByte(), 0x02,
                0x95.toByte(), 0x01,
                0x75, 0x05,
                0x81.toByte(), 0x03,
                0x05, 0x01,
                0x09, 0x30,
                0x09, 0x31,
                0x09, 0x38,
                0x15, 0x81.toByte(),
                0x25, 0x7F,
                0x75, 0x08,
                0x95.toByte(), 0x03,
                0x81.toByte(), 0x06,
                0xC0.toByte(),
                0xC0.toByte(),
            )
        }
    }
}
