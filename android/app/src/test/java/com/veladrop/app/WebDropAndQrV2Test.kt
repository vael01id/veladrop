package com.veladrop.app

import com.veladrop.app.net.OfflineQrEncoder
import com.veladrop.app.net.QrEccLevel
import com.veladrop.app.net.QrMatrix
import com.veladrop.app.net.WebDropClipboardValidation
import com.veladrop.app.net.WebDropManager
import com.veladrop.app.net.ZipStreamSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class WebDropAndQrV2Test {

    @Test
    fun offlineQrEncoderSupportsEcLevelQAndHIncludingMultiGroupVersions() {
        val url = "http://192.168.1.42:3103/drop?pin=482913"
        val qrQ = OfflineQrEncoder.encode(url, QrEccLevel.Q)
        val qrH = OfflineQrEncoder.encode(url, QrEccLevel.H)

        assertValidQrStructure(qrQ)
        assertValidQrStructure(qrH)
        assertTrue("Level H version should be >= Level Q version", qrH.version >= qrQ.version)

        // Long payload exercising v7+ multi-group RS blocks and 18-bit Version Information
        val longPayload = "http://100.64.12.34:3103/drop?pin=123456&note=" + "a".repeat(60)
        val qrLongQ = OfflineQrEncoder.encode(longPayload, QrEccLevel.Q)
        val qrLongH = OfflineQrEncoder.encode(longPayload, QrEccLevel.H)
        assertTrue("Expected version >= 7 for long Level H payload", qrLongH.version >= 7)
        assertValidQrStructure(qrLongQ)
        assertValidQrStructure(qrLongH)

        // ISO/IEC 18004 Table D.1 exact BCH(18, 6) Version Info values
        assertEquals(0x07C94, OfflineQrEncoder.computeVersionInfoBits(7))
        assertEquals(0x085BC, OfflineQrEncoder.computeVersionInfoBits(8))
        assertEquals(0x09A99, OfflineQrEncoder.computeVersionInfoBits(9))
        assertEquals(0x0A4D3, OfflineQrEncoder.computeVersionInfoBits(10))
    }

    @Test
    fun formatWifiQrPayloadEscapesSpecialCharactersAndHandlesSecurityModes() {
        assertEquals(
            "WIFI:T:WPA;S:VelaHome;P:secret123;;",
            OfflineQrEncoder.formatWifiQrPayload("VelaHome", "secret123"),
        )
        assertEquals(
            "WIFI:T:WPA;S:My\\;Net\\,1\\:2\\\"\\\\;P:p\\;a\\,s\\:s\\\"\\\\;;",
            OfflineQrEncoder.formatWifiQrPayload("My;Net,1:2\"\\", "p;a,s:s\"\\"),
        )
        assertEquals(
            "WIFI:T:nopass;S:GuestWiFi;;",
            OfflineQrEncoder.formatWifiQrPayload("GuestWiFi", password = null, security = "nopass"),
        )
        assertEquals(
            "WIFI:T:nopass;S:OpenNet;H:true;;",
            OfflineQrEncoder.formatWifiQrPayload("OpenNet", password = null, security = "WPA", hidden = true),
        )
        assertEquals(
            "WIFI:T:WPA;S:HiddenLab;P:pass1234;H:true;;",
            OfflineQrEncoder.formatWifiQrPayload("HiddenLab", "pass1234", "WPA", hidden = true),
        )
        assertEquals(
            "WIFI:T:WEP;S:LegacyAP;P:12345;;",
            OfflineQrEncoder.formatWifiQrPayload("LegacyAP", "12345", "WEP"),
        )
    }

    @Test
    fun streamingZipWritesValidArchiveAndDeduplicatesSanitizedFilenames() {
        val payload1 = "First photo bytes".repeat(64).toByteArray(Charsets.UTF_8)
        val payload2 = "Second colliding photo bytes".repeat(32).toByteArray(Charsets.UTF_8)
        val payload3 = ByteArray(90_000) { (it % 251).toByte() }
        val readme1 = "Hello Vela".toByteArray(Charsets.UTF_8)
        val readme2 = "Second README".toByteArray(Charsets.UTF_8)

        val sources = listOf(
            ZipStreamSource("../../nested/photo.jpg") { ByteArrayInputStream(payload1) },
            ZipStreamSource("sub\\PHOTO.JPG") { ByteArrayInputStream(payload2) },
            ZipStreamSource("photo.jpg") { ByteArrayInputStream(payload3) },
            ZipStreamSource("README") { ByteArrayInputStream(readme1) },
            ZipStreamSource("README") { ByteArrayInputStream(readme2) },
            ZipStreamSource("missing.bin") { null },
        )

        val out = ByteArrayOutputStream()
        val written = WebDropManager.streamZipEntries(sources, out)
        assertEquals(5, written)

        val extracted = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                extracted[entry.name] = zis.readBytes()
                zis.closeEntry()
            }
        }

        assertEquals(
            listOf("photo.jpg", "PHOTO (2).JPG", "photo (3).jpg", "README", "README (2)"),
            extracted.keys.toList(),
        )
        assertArrayEquals(payload1, extracted["photo.jpg"])
        assertArrayEquals(payload2, extracted["PHOTO (2).JPG"])
        assertArrayEquals(payload3, extracted["photo (3).jpg"])
        assertArrayEquals(readme1, extracted["README"])
        assertArrayEquals(readme2, extracted["README (2)"])
    }

    @Test
    fun webDropClipboardValidationAndPerIpRateLimitWorkStrictly() {
        assertEquals(WebDropClipboardValidation.Empty, WebDropManager.validateClipboardText(null))
        assertEquals(WebDropClipboardValidation.Empty, WebDropManager.validateClipboardText(""))
        assertEquals(WebDropClipboardValidation.Empty, WebDropManager.validateClipboardText("   \n\t "))

        val exactMax = "x".repeat(WebDropManager.MAX_CLIPBOARD_BYTES)
        val okCheck = WebDropManager.validateClipboardText(exactMax)
        assertTrue(okCheck is WebDropClipboardValidation.Valid)
        assertEquals(WebDropManager.MAX_CLIPBOARD_BYTES, (okCheck as WebDropClipboardValidation.Valid).byteLength)

        val overMax = "x".repeat(WebDropManager.MAX_CLIPBOARD_BYTES + 1)
        assertEquals(WebDropClipboardValidation.TooLarge, WebDropManager.validateClipboardText(overMax))

        // Multi-byte UTF-8 boundary check (3 bytes per char * 22000 = 66000 > 65536)
        val utf8Over = "\u2605".repeat(22_000)
        assertEquals(WebDropClipboardValidation.TooLarge, WebDropManager.validateClipboardText(utf8Over))

        val mgr = WebDropManager()
        val t0 = 1_750_000_000_000L
        assertFalse(mgr.allowClipboardRequest("192.168.1.50", t0))

        mgr.start(t0)
        repeat(WebDropManager.MAX_CLIPBOARD_REQUESTS_PER_WINDOW) { i ->
            assertTrue("Expected request $i allowed", mgr.allowClipboardRequest("192.168.1.50", t0 + i * 100L))
        }
        assertFalse(
            "Exceeding window cap must rate-limit",
            mgr.allowClipboardRequest("192.168.1.50", t0 + 2_000L),
        )
        assertTrue(
            "Different IP must not be blocked by another IP's rate limit",
            mgr.allowClipboardRequest("192.168.1.51", t0 + 2_000L),
        )
        assertTrue(
            "Window expiry must re-allow requests",
            mgr.allowClipboardRequest("192.168.1.50", t0 + WebDropManager.CLIPBOARD_RATE_WINDOW_MS + 5_000L),
        )
    }

    @Test
    fun embeddedDropHtmlContainsClipboardZipCancelAndZeroExternalDependencies() {
        val mgr = WebDropManager()
        mgr.start(1_750_000_000_000L)
        val html = mgr.renderDropHtml("Pixel 9", 1_750_000_001_000L)

        assertTrue(html.contains("/drop/clipboard"))
        assertTrue(html.contains("/drop/download-all"))
        assertTrue(html.contains("Send to Clipboard"))
        assertTrue(html.contains("Download All (.zip)"))
        assertTrue(html.contains("AbortController"))
        assertTrue(html.contains(".abort()"))
        assertTrue(html.contains("X-Vela-Drop-Session"))
        assertFalse("Must stay 100% offline with zero external URLs", html.contains("https://"))
        assertFalse("Must contain zero em-dashes", html.contains("\u2014"))
    }

    private fun assertValidQrStructure(qr: QrMatrix) {
        assertEquals(17 + 4 * qr.version, qr.size)
        assertEquals(qr.size * qr.size, qr.modules.size)
        // Finder centers (top-left, top-right, bottom-left) must be dark
        assertTrue(qr.isDark(3, 3))
        assertTrue(qr.isDark(qr.size - 4, 3))
        assertTrue(qr.isDark(3, qr.size - 4))
        // Dark module at (col = 8, row = 4*version + 9)
        assertTrue(qr.isDark(8, 4 * qr.version + 9))
        // Timing lines alternate dark/light
        for (i in 8 until qr.size - 8) {
            assertEquals(i % 2 == 0, qr.isDark(i, 6))
            assertEquals(i % 2 == 0, qr.isDark(6, i))
        }
        // Version info symmetry for v7+
        if (qr.version >= 7) {
            val expected = OfflineQrEncoder.computeVersionInfoBits(qr.version)
            for (i in 0 until 18) {
                val bit = ((expected ushr i) and 1) != 0
                val a = i / 3
                val b = qr.size - 11 + (i % 3)
                assertEquals(bit, qr[b, a])
                assertEquals(bit, qr[a, b])
            }
        }
    }
}
