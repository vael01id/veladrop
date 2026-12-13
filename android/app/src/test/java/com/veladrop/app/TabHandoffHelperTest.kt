package com.veladrop.app

import com.veladrop.app.net.TabHandoffHelper
import com.veladrop.app.net.TabHandoffPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabHandoffHelperTest {

    @Test
    fun rejectsNonHttpSchemesAndStripsUserInfo() {
        assertNull(TabHandoffHelper.sanitizeUrl("chrome://settings"))
        assertNull(TabHandoffHelper.sanitizeUrl("javascript:alert(1)"))
        assertNull(TabHandoffHelper.sanitizeUrl("file:///etc/passwd"))

        val clean = TabHandoffHelper.sanitizeUrl("https://user:pass@Example.com/docs?q=1")
        assertNotNull(clean)
        assertEquals("https://example.com/docs?q=1", clean!!.first)
        assertEquals("example.com", clean.second)
    }

    @Test
    fun buildsRecordAndEnforcesTtl() {
        val now = 1_700_000_000_000L
        val rec = TabHandoffHelper.buildRemoteRecord(
            fromId = "pc-1",
            fromName = "Workstation",
            payload = TabHandoffPayload(
                url = "https://kotlinlang.org/docs/home.html",
                title = "  Kotlin\n   Docs  ",
                browser = "Chrome",
            ),
            nowMs = now,
        )
        assertNotNull(rec)
        assertEquals("Workstation", rec!!.fromName)
        assertEquals("Kotlin Docs", rec.title)
        assertEquals("kotlinlang.org", rec.host)
        assertTrue(TabHandoffHelper.isActive(rec, now + 1000L))
        assertFalse(TabHandoffHelper.isActive(rec, now + TabHandoffHelper.TAB_TTL_MS + 1L))
    }
}
