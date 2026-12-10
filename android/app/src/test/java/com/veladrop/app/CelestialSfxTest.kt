package com.veladrop.app

import android.media.AudioManager
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.util.CelestialSfx
import com.veladrop.app.util.CelestialSfxPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CelestialSfxTest {
    @Test
    fun clampSoundVolumeEnforcesBounds() {
        assertEquals(0, CelestialSfxPlayer.clampSoundVolume(-10))
        assertEquals(0, CelestialSfxPlayer.clampSoundVolume(0))
        assertEquals(40, CelestialSfxPlayer.clampSoundVolume(40))
        assertEquals(100, CelestialSfxPlayer.clampSoundVolume(100))
        assertEquals(100, CelestialSfxPlayer.clampSoundVolume(180))
    }

    @Test
    fun perceptualGainFollowsPowerCurveAndClamps() {
        assertEquals(0.0f, CelestialSfxPlayer.perceptualGain(0), 0.0001f)
        assertEquals(0.0f, CelestialSfxPlayer.perceptualGain(-25), 0.0001f)
        assertEquals(0.2308f, CelestialSfxPlayer.perceptualGain(40), 0.002f)
        assertEquals(1.0f, CelestialSfxPlayer.perceptualGain(100), 0.0001f)
        assertEquals(1.0f, CelestialSfxPlayer.perceptualGain(250), 0.0001f)

        var prev = -1f
        for (v in 0..100 step 10) {
            val g = CelestialSfxPlayer.perceptualGain(v)
            assertTrue("gain should be strictly increasing at v=$v", g > prev)
            prev = g
        }
    }

    @Test
    fun shouldPlayInSystemModeRespectsSilentVibrateDndAndSettings() {
        assertTrue(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                zenMode = 0,
            ),
        )
        for (zen in listOf(1, 2, 3)) {
            assertFalse(
                "DND zenMode=$zen must mute SFX",
                CelestialSfxPlayer.shouldPlayInSystemMode(
                    soundEnabled = true,
                    volume = 40,
                    ringerMode = AudioManager.RINGER_MODE_NORMAL,
                    zenMode = zen,
                ),
            )
        }
        assertFalse(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = false,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = true,
                volume = 0,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayInSystemMode(
                soundEnabled = true,
                volume = -5,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
    }

    @Test
    fun shouldPlayClipboardTickEnforcesOptInAndMasterToggle() {
        assertFalse(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = true,
                clipboardSoundEnabled = false,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = false,
                clipboardSoundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertTrue(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = true,
                clipboardSoundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = true,
                clipboardSoundEnabled = true,
                volume = 0,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = true,
                clipboardSoundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                zenMode = 0,
            ),
        )
        assertFalse(
            CelestialSfxPlayer.shouldPlayClipboardTick(
                soundEnabled = true,
                clipboardSoundEnabled = true,
                volume = 40,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                zenMode = 1,
            ),
        )
    }

    @Test
    fun velaConfigDefaultsAndClampingAreBackwardCompatible() {
        assertTrue(VelaConfig.DEFAULT_SOUND_ENABLED)
        assertEquals(40, VelaConfig.DEFAULT_SOUND_VOLUME)
        assertFalse(VelaConfig.DEFAULT_CLIPBOARD_SOUND_ENABLED)
        assertEquals(0, VelaConfig.clampSoundVolume(-10))
        assertEquals(40, VelaConfig.clampSoundVolume(40))
        assertEquals(100, VelaConfig.clampSoundVolume(180))
    }

    @Test
    fun celestialSfxCatalogCoversAllFiveCuesAndConstants() {
        val entries = CelestialSfx.entries
        assertEquals(5, entries.size)
        assertEquals(5, entries.map { it.resId }.toSet().size)
        assertEquals(280L, CelestialSfxPlayer.PORTAL_OPEN_DEBOUNCE_MS)
        assertEquals(15_000L, CelestialSfxPlayer.IDLE_RELEASE_MS)
    }
}
