package com.veladrop.app

import com.veladrop.app.data.UpdatePhase
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.net.ReleaseAsset
import com.veladrop.app.net.ReleaseInfo
import com.veladrop.app.net.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {

    @Test
    fun parseSemverHandlesStandardPrefixedAndInvalidStrings() {
        assertEquals(Triple(2, 1, 8), UpdateManager.parseSemver("v2.1.8"))
        assertEquals(Triple(2, 1, 8), UpdateManager.parseSemver("V2.1.8"))
        assertEquals(Triple(2, 1, 8), UpdateManager.parseSemver("2.1.8"))
        assertEquals(Triple(10, 20, 30), UpdateManager.parseSemver("  v10.20.30  "))
        assertEquals(Triple(2, 2, 0), UpdateManager.parseSemver("v2.2.0-rc.1"))
        assertEquals(Triple(2, 2, 0), UpdateManager.parseSemver("2.2.0+19"))

        assertNull(UpdateManager.parseSemver(""))
        assertNull(UpdateManager.parseSemver("   "))
        assertNull(UpdateManager.parseSemver("v2.1"))
        assertNull(UpdateManager.parseSemver("2.1.8.1"))
        assertNull(UpdateManager.parseSemver("v-1.0.0"))
        assertNull(UpdateManager.parseSemver("not-a-version"))
    }

    @Test
    fun isNewerVersionComparesMajorMinorPatchAccurately() {
        assertTrue(UpdateManager.isNewerVersion("2.1.8", "v2.1.9"))
        assertTrue(UpdateManager.isNewerVersion("2.1.8", "v2.2.0"))
        assertTrue(UpdateManager.isNewerVersion("2.1.8", "v3.0.0"))
        assertTrue(UpdateManager.isNewerVersion("v2.1.9", "v2.1.10"))

        assertFalse(UpdateManager.isNewerVersion("2.1.8", "v2.1.8"))
        assertFalse(UpdateManager.isNewerVersion("2.1.8", "2.1.8"))
        assertFalse(UpdateManager.isNewerVersion("2.1.10", "v2.1.9"))
        assertFalse(UpdateManager.isNewerVersion("2.2.0", "v2.1.9"))
        assertFalse(UpdateManager.isNewerVersion("3.0.0", "v2.9.9"))
        assertFalse(UpdateManager.isNewerVersion("invalid", "v2.1.9"))
        assertFalse(UpdateManager.isNewerVersion("2.1.8", "invalid"))
    }

    @Test
    fun parseSha256SumsHandlesStandardStarDotSlashAndCaseInsensitiveHex() {
        val hashA = "A1B2C3D4E5F60718293A4B5C6D7E8F90123456789ABCDEF0123456789ABCDEF0"
        val hashB = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val hashC = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val hashD = "1111222233334444555566667777888899990000aaaabbbbccccddddeeeeffff"

        val content = buildString {
            appendLine("# Vela release checksums")
            appendLine("")
            appendLine("$hashA  Vela-v2.1.9-android.apk")
            appendLine("$hashB *Vela-v2.1.9-windows-x64.msi")
            appendLine("$hashC  ./Vela-v2.1.9-alt.apk")
            appendLine("$hashD *./Vela-v2.1.9-star-dot.apk\r")
            appendLine("deadbeef  invalid-short-hash.apk")
            appendLine("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz  non-hex.apk")
        }

        assertEquals(hashA.lowercase(), UpdateManager.parseSha256Sums(content, "Vela-v2.1.9-android.apk"))
        assertEquals(hashB, UpdateManager.parseSha256Sums(content, "Vela-v2.1.9-windows-x64.msi"))
        assertEquals(hashC, UpdateManager.parseSha256Sums(content, "Vela-v2.1.9-alt.apk"))
        assertEquals(hashD, UpdateManager.parseSha256Sums(content, "Vela-v2.1.9-star-dot.apk"))

        assertNull(UpdateManager.parseSha256Sums(content, "invalid-short-hash.apk"))
        assertNull(UpdateManager.parseSha256Sums(content, "non-hex.apk"))
        assertNull(UpdateManager.parseSha256Sums(content, "Vela-v9.9.9-android.apk"))
        assertNull(UpdateManager.parseSha256Sums(content, ""))
    }

    @Test
    fun selectAndroidApkAssetAndFindChecksumsAssetPreferExpectedArtifacts() {
        val windowsMsi = ReleaseAsset("Vela-v2.1.9-x64.msi", 25_000_000L, "https://example.com/vela.msi")
        val genericApk = ReleaseAsset("app-release.apk", 12_000_000L, "https://example.com/app-release.apk")
        val velaApk = ReleaseAsset("Vela-v2.1.9-android.apk", 11_500_000L, "https://example.com/Vela-v2.1.9-android.apk")
        val checksums = ReleaseAsset("SHA256SUMS.txt", 512L, "https://example.com/SHA256SUMS.txt")

        assertEquals(
            velaApk,
            UpdateManager.selectAndroidApkAsset(listOf(windowsMsi, genericApk, velaApk, checksums)),
        )
        assertEquals(
            genericApk,
            UpdateManager.selectAndroidApkAsset(listOf(windowsMsi, genericApk, checksums)),
        )
        assertNull(UpdateManager.selectAndroidApkAsset(listOf(windowsMsi, checksums)))
        assertNull(
            UpdateManager.selectAndroidApkAsset(
                listOf(ReleaseAsset("Vela-v2.1.9-android.apk", 10L, "")),
            ),
        )

        assertEquals(checksums, UpdateManager.findChecksumsAsset(listOf(windowsMsi, velaApk, checksums)))
        assertEquals(
            ReleaseAsset("sha256sums.txt", 256L, "https://example.com/sha256sums.txt"),
            UpdateManager.findChecksumsAsset(
                listOf(ReleaseAsset("sha256sums.txt", 256L, "https://example.com/sha256sums.txt")),
            ),
        )
        assertNull(UpdateManager.findChecksumsAsset(listOf(windowsMsi, velaApk)))
    }

    @Test
    fun shouldAutoCheckRespectsToggleAnd24HourInterval() {
        val now = 1_750_000_000_000L
        val day = UpdateManager.AUTO_CHECK_INTERVAL_MS
        assertEquals(86_400_000L, day)

        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = false, lastCheckedAtMs = 0L, nowMs = now))
        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = false, lastCheckedAtMs = now - day * 2, nowMs = now))

        assertTrue(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = 0L, nowMs = now))
        assertTrue(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = now - day, nowMs = now))
        assertTrue(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = now - day - 1L, nowMs = now))

        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = now - day + 1L, nowMs = now))
        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = now, nowMs = now))
        assertFalse(UpdateManager.shouldAutoCheck(autoEnabled = true, lastCheckedAtMs = now + 5_000L, nowMs = now))
    }

    @Test
    fun updateUiStateBannerVisibilityRespectsDismissalAndActivePhases() {
        val rel219 = ReleaseInfo(
            tagName = "v2.1.9",
            version = "2.1.9",
            name = "Vela v2.1.9",
            htmlUrl = "https://example.com/releases/v2.1.9",
            publishedAt = "2026-04-01T00:00:00Z",
            apkAsset = ReleaseAsset("Vela-v2.1.9-android.apk", 12_000_000L, "https://example.com/app.apk"),
            checksumsAsset = ReleaseAsset("SHA256SUMS.txt", 256L, "https://example.com/SHA256SUMS.txt"),
        )
        val rel220 = rel219.copy(tagName = "v2.2.0", version = "2.2.0")

        assertFalse(UpdateUiState(phase = UpdatePhase.IDLE).isBannerVisible)
        assertFalse(UpdateUiState(phase = UpdatePhase.UP_TO_DATE).isBannerVisible)
        assertTrue(UpdateUiState(phase = UpdatePhase.AVAILABLE, availableRelease = rel219).isBannerVisible)
        assertFalse(
            UpdateUiState(
                phase = UpdatePhase.AVAILABLE,
                availableRelease = rel219,
                dismissedVersion = "2.1.9",
            ).isBannerVisible,
        )
        assertTrue(
            UpdateUiState(
                phase = UpdatePhase.AVAILABLE,
                availableRelease = rel220,
                dismissedVersion = "2.1.9",
            ).isBannerVisible,
        )
        assertTrue(
            UpdateUiState(
                phase = UpdatePhase.DOWNLOADING,
                availableRelease = rel219,
                dismissedVersion = "2.1.9",
            ).isBannerVisible,
        )
        assertTrue(
            UpdateUiState(
                phase = UpdatePhase.READY_TO_INSTALL,
                availableRelease = rel219,
            ).isBannerVisible,
        )
    }
}
