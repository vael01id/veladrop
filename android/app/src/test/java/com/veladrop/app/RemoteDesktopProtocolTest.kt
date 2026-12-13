package com.veladrop.app

import com.veladrop.app.net.RemoteDesktopClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class RemoteDesktopProtocolTest {
    @Test
    fun encodeMoveAbsAndRelClampsAndFramesBigEndian() {
        val abs = RemoteDesktopClient.encodeMoveAbsPacket(70000, -5)
        assertEquals(8, abs.size)
        val bbAbs = ByteBuffer.wrap(abs)
        assertEquals(RemoteDesktopClient.INP_MOVE_ABS, bbAbs.get().toInt())
        assertEquals(0, bbAbs.get().toInt())
        assertEquals(4, bbAbs.short.toInt())
        assertEquals(65535, bbAbs.short.toInt() and 0xFFFF)
        assertEquals(0, bbAbs.short.toInt() and 0xFFFF)

        val rel = RemoteDesktopClient.encodeMoveRelPacket(5000, -5000)
        val bbRel = ByteBuffer.wrap(rel)
        assertEquals(RemoteDesktopClient.INP_MOVE_REL, bbRel.get().toInt())
        bbRel.get()
        assertEquals(4, bbRel.short.toInt())
        assertEquals(1200, bbRel.short.toInt())
        assertEquals(-1200, bbRel.short.toInt())
    }

    @Test
    fun encodeKeyAndCtrlPacketsMatchVlr1WireSpec() {
        val keyPkt = RemoteDesktopClient.encodeKeyPacket(
            action = RemoteDesktopClient.KEY_ACT_TAP,
            mods = RemoteDesktopClient.MOD_ALT,
            key = "Tab",
        )
        val bb = ByteBuffer.wrap(keyPkt)
        assertEquals(RemoteDesktopClient.INP_KEY, bb.get().toInt())
        assertEquals(0, bb.get().toInt())
        assertEquals(5, bb.short.toInt())
        assertEquals(RemoteDesktopClient.KEY_ACT_TAP, bb.get().toInt())
        assertEquals(RemoteDesktopClient.MOD_ALT, bb.get().toInt())
        val nameBytes = ByteArray(3)
        bb.get(nameBytes)
        assertEquals("tab", String(nameBytes, Charsets.UTF_8))

        val kfrm = RemoteDesktopClient.encodeCtrlPacket(RemoteDesktopClient.CTRL_KEYFRAME)
        assertArrayEquals(byteArrayOf(7, 0, 0, 1, 1), kfrm)

        val sw = RemoteDesktopClient.encodeCtrlPacket(RemoteDesktopClient.CTRL_SWITCH_MONITOR, 1)
        assertArrayEquals(byteArrayOf(7, 0, 0, 2, 2, 1), sw)
    }

    @Test
    fun annexBNalInspectionDetectsSpsPpsAndIdr() {
        val sample = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E,
            0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte(),
            0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(),
        )
        assertTrue(RemoteDesktopClient.containsSpsPps(sample))
        assertTrue(RemoteDesktopClient.containsIdrNal(sample))
        val csd = RemoteDesktopClient.extractSpsPps(sample)
        assertNotNull(csd)
        assertEquals(16, csd!!.size)

        val pFrame = byteArrayOf(0, 0, 0, 1, 0x41, 0x9A.toByte(), 0x11)
        assertFalse(RemoteDesktopClient.containsSpsPps(pFrame))
        assertFalse(RemoteDesktopClient.containsIdrNal(pFrame))
    }
}
