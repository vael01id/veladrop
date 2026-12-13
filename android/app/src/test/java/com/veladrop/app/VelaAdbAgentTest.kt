package com.veladrop.app

import com.veladrop.app.mirror.VelaAdbAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class VelaAdbAgentTest {
    @Test
    fun parseVideoArgsDefaultsAndOverrides() {
        val def = VelaAdbAgent.parseVideoArgs(arrayOf("--video"))
        assertEquals(1280, def.maxSize)
        assertEquals(8_000_000, def.bitrate)
        assertEquals(60, def.fps)
        assertEquals("h264", def.codec)
        assertFalse(def.screenOff)

        val custom = VelaAdbAgent.parseVideoArgs(
            arrayOf("--video", "--max-size", "1600", "--bitrate", "12000000", "--fps", "90", "--codec", "hevc", "--screen-off")
        )
        assertEquals(1600, custom.maxSize)
        assertEquals(12_000_000, custom.bitrate)
        assertEquals(90, custom.fps)
        assertEquals("h265", custom.codec)
        assertTrue(custom.screenOff)
    }

    @Test
    fun computeAlignedVideoSizeRespectsAspectAndMultipleOf16() {
        val (w, h) = VelaAdbAgent.computeAlignedVideoSize(1080, 2400, 1280)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
        assertEquals(1280, h)
        assertEquals(576, w)

        val (lw, lh) = VelaAdbAgent.computeAlignedVideoSize(2400, 1080, 1024)
        assertEquals(0, lw % 16)
        assertEquals(0, lh % 16)
        assertEquals(1024, lw)
    }

    @Test
    fun encodePacketHeaderMatchesWireFormat() {
        val hdr = VelaAdbAgent.encodePacketHeader(
            codecId = VelaAdbAgent.CODEC_H265,
            flags = VelaAdbAgent.FLAG_CONFIG or VelaAdbAgent.FLAG_KEYFRAME,
            width = 720,
            height = 1600,
            ptsUs = 123_456_789L,
            payloadLen = 4096,
        )
        assertEquals(VelaAdbAgent.PACKET_HEADER_SIZE, hdr.size)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
        assertEquals('V'.code.toByte(), bb.get())
        assertEquals('L'.code.toByte(), bb.get())
        assertEquals('M'.code.toByte(), bb.get())
        assertEquals('1'.code.toByte(), bb.get())
        assertEquals(1.toByte(), bb.get())
        assertEquals(3.toByte(), bb.get())
        assertEquals(720, bb.short.toInt() and 0xFFFF)
        assertEquals(1600, bb.short.toInt() and 0xFFFF)
        assertEquals(123_456_789L, bb.long)
        assertEquals(4096, bb.int)
    }

    @Test
    fun parseControlLineHandlesMotionScrollKeyTextAndScreen() {
        val move = VelaAdbAgent.parseControlLine("MOVE 120.5 340.25 1") as VelaAdbAgent.ControlCommand.Move
        assertEquals(120.5f, move.x, 0.01f)
        assertEquals(340.25f, move.y, 0.01f)
        assertEquals(1, move.buttons)

        val scroll = VelaAdbAgent.parseControlLine("SCROLL 500 800 0 -2.5") as VelaAdbAgent.ControlCommand.Scroll
        assertEquals(-2.5f, scroll.vScroll, 0.01f)

        val key = VelaAdbAgent.parseControlLine("KEY 66 0 2") as VelaAdbAgent.ControlCommand.Key
        assertEquals(66, key.keyCode)

        val encoded = Base64.getEncoder().encodeToString("hello vela".toByteArray(Charsets.UTF_8))
        val text = VelaAdbAgent.parseControlLine("TEXT $encoded") { Base64.getDecoder().decode(it) }
            as VelaAdbAgent.ControlCommand.Text
        assertEquals("hello vela", text.text)

        val screenOff = VelaAdbAgent.parseControlLine("SCREEN 0") as VelaAdbAgent.ControlCommand.ScreenPower
        assertFalse(screenOff.on)
        val screenOn = VelaAdbAgent.parseControlLine("SCREEN 1") as VelaAdbAgent.ControlCommand.ScreenPower
        assertTrue(screenOn.on)

        assertNull(VelaAdbAgent.parseControlLine("UNKNOWN 1 2"))
        assertNull(VelaAdbAgent.parseControlLine("   "))
    }
}
