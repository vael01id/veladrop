package com.veladrop.app

import com.veladrop.app.service.OtpExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpExtractorTest {
    @Test
    fun extractsMultilingualOtpCodes() {
        assertEquals("482910", OtpExtractor.extract("WhatsApp", "Your verification code is 482-910"))
        assertEquals("739104", OtpExtractor.extract("BCA", "Kode OTP login Anda adalah 739104. Jangan bagikan."))
        assertEquals("8492", OtpExtractor.extract("Security", "One-time PIN: 8492"))
        assertEquals("519283", OtpExtractor.extract("Gojek", "Kode rahasia 519 283 berlaku 2 menit"))
    }

    @Test
    fun rejectsNonOtpNumbers() {
        assertNull(OtpExtractor.extract("Calendar", "Meeting tomorrow at 14:30 in Room 402"))
        assertNull(OtpExtractor.extract("Promo", "Diskon Rp 50000 berlaku sampai 2026-12-31"))
        assertNull(OtpExtractor.extract("Login Alert", "New sign in on 2026-12-13 at 09:45"))
    }
}
