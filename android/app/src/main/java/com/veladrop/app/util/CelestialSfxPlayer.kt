package com.veladrop.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.RawRes
import com.veladrop.app.R
import com.veladrop.app.data.VelaConfig
import java.util.EnumMap
import kotlin.math.pow

enum class CelestialSfx(@RawRes val resId: Int) {
    PORTAL_OPEN(R.raw.sfx_portal_open),
    PORTAL_SWALLOW(R.raw.sfx_portal_swallow),
    INCOMING_ARRIVE(R.raw.sfx_incoming_arrive),
    CANCEL_DISMISS(R.raw.sfx_cancel_dismiss),
    CLIPBOARD_TICK(R.raw.sfx_clipboard_tick),
}

/**
 * Lazy zero-idle Celestial tactile SFX player backed by Android SoundPool.
 * Allocates SoundPool only on the first eligible play and releases it after 15s of silence.
 */
class CelestialSfxPlayer(
    context: Context,
    private val config: VelaConfig = VelaConfig(context),
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var soundPool: SoundPool? = null
    private val sampleIds = EnumMap<CelestialSfx, Int>(CelestialSfx::class.java)
    private val loadedSampleIds = HashSet<Int>()
    private val pendingPlays = HashMap<Int, Float>()
    private val lastPlayedAtMs = EnumMap<CelestialSfx, Long>(CelestialSfx::class.java)
    private var lastPreviewAtMs = 0L

    private val idleReleaseRunnable = Runnable { release() }

    fun play(sfx: CelestialSfx, volumeOverride: Int? = null) {
        val enabled = config.soundEnabled
        val volume = clampSoundVolume(volumeOverride ?: config.soundVolume)
        val ringerMode = currentRingerMode()
        val zenMode = currentZenMode()

        val eligible = if (sfx == CelestialSfx.CLIPBOARD_TICK) {
            shouldPlayClipboardTick(
                soundEnabled = enabled,
                clipboardSoundEnabled = config.clipboardSoundEnabled,
                volume = volume,
                ringerMode = ringerMode,
                zenMode = zenMode,
            )
        } else {
            shouldPlayInSystemMode(
                soundEnabled = enabled,
                volume = volume,
                ringerMode = ringerMode,
                zenMode = zenMode,
            )
        }
        if (!eligible) return

        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (sfx == CelestialSfx.PORTAL_OPEN) {
                val lastOpen = lastPlayedAtMs[CelestialSfx.PORTAL_OPEN] ?: 0L
                if (lastOpen > 0L && now - lastOpen < PORTAL_OPEN_DEBOUNCE_MS) return
            }
            lastPlayedAtMs[sfx] = now
            dispatchPlayLocked(sfx, perceptualGain(volume))
        }
    }

    fun playIfNotRecent(sfx: CelestialSfx, minGapMs: Long) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val prev = lastPlayedAtMs[sfx] ?: 0L
            if (prev > 0L && now - prev < minGapMs) return
        }
        play(sfx)
    }

    fun playVolumePreview(volume: Int, isFinal: Boolean) {
        val clamped = clampSoundVolume(volume)
        if (!shouldPlayInSystemMode(
                soundEnabled = config.soundEnabled,
                volume = clamped,
                ringerMode = currentRingerMode(),
                zenMode = currentZenMode(),
            )
        ) return

        val now = SystemClock.elapsedRealtime()
        val minGap = if (isFinal) PREVIEW_RELEASE_DEBOUNCE_MS else PREVIEW_DRAG_DEBOUNCE_MS
        synchronized(lock) {
            if (lastPreviewAtMs > 0L && now - lastPreviewAtMs < minGap) return
            lastPreviewAtMs = now
            lastPlayedAtMs[CelestialSfx.INCOMING_ARRIVE] = now
            dispatchPlayLocked(CelestialSfx.INCOMING_ARRIVE, perceptualGain(clamped))
        }
    }

    fun release() {
        val poolToRelease: SoundPool?
        synchronized(lock) {
            mainHandler.removeCallbacks(idleReleaseRunnable)
            poolToRelease = soundPool
            soundPool = null
            sampleIds.clear()
            loadedSampleIds.clear()
            pendingPlays.clear()
        }
        runCatching { poolToRelease?.release() }
    }

    private fun dispatchPlayLocked(sfx: CelestialSfx, gain: Float) {
        val pool = soundPool ?: createSoundPoolLocked().also { soundPool = it }
        val existingId = sampleIds[sfx]
        if (existingId != null && existingId != 0) {
            if (loadedSampleIds.contains(existingId)) {
                runCatching { pool.play(existingId, gain, gain, 1, 0, 1.0f) }
            } else {
                pendingPlays[existingId] = gain
            }
        } else {
            val loadedId = runCatching { pool.load(appContext, sfx.resId, 1) }.getOrDefault(0)
            if (loadedId != 0) {
                sampleIds[sfx] = loadedId
                pendingPlays[loadedId] = gain
            }
        }
        scheduleIdleReleaseLocked()
    }

    private fun createSoundPoolLocked(): SoundPool {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        return SoundPool.Builder()
            .setMaxStreams(MAX_STREAMS)
            .setAudioAttributes(attrs)
            .build()
            .apply {
                setOnLoadCompleteListener { sp, sampleId, status ->
                    onSampleLoadComplete(sp, sampleId, status)
                }
            }
    }

    private fun onSampleLoadComplete(sp: SoundPool, sampleId: Int, status: Int) {
        synchronized(lock) {
            if (sp !== soundPool) return
            if (status == 0) {
                loadedSampleIds.add(sampleId)
                val pendingGain = pendingPlays.remove(sampleId)
                if (pendingGain != null) {
                    runCatching { sp.play(sampleId, pendingGain, pendingGain, 1, 0, 1.0f) }
                    scheduleIdleReleaseLocked()
                }
            } else {
                pendingPlays.remove(sampleId)
                val it = sampleIds.entries.iterator()
                while (it.hasNext()) {
                    if (it.next().value == sampleId) it.remove()
                }
            }
        }
    }

    private fun scheduleIdleReleaseLocked() {
        mainHandler.removeCallbacks(idleReleaseRunnable)
        mainHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_MS)
    }

    private fun currentRingerMode(): Int = runCatching {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
    }.getOrDefault(AudioManager.RINGER_MODE_NORMAL)

    private fun currentZenMode(): Int = runCatching {
        Settings.Global.getInt(appContext.contentResolver, "zen_mode", 0)
    }.getOrDefault(0)

    companion object {
        private const val MAX_STREAMS = 2
        const val PORTAL_OPEN_DEBOUNCE_MS = 280L
        const val PREVIEW_DRAG_DEBOUNCE_MS = 220L
        const val PREVIEW_RELEASE_DEBOUNCE_MS = 65L
        const val IDLE_RELEASE_MS = 15_000L

        fun clampSoundVolume(volume: Int): Int = volume.coerceIn(0, 100)

        fun perceptualGain(volume: Int): Float = (clampSoundVolume(volume) / 100f).pow(1.6f)

        fun shouldPlayInSystemMode(
            soundEnabled: Boolean,
            volume: Int,
            ringerMode: Int,
            zenMode: Int,
        ): Boolean = soundEnabled &&
            clampSoundVolume(volume) > 0 &&
            ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            zenMode == 0

        fun shouldPlayClipboardTick(
            soundEnabled: Boolean,
            clipboardSoundEnabled: Boolean,
            volume: Int,
            ringerMode: Int,
            zenMode: Int,
        ): Boolean = clipboardSoundEnabled &&
            shouldPlayInSystemMode(
                soundEnabled = soundEnabled,
                volume = volume,
                ringerMode = ringerMode,
                zenMode = zenMode,
            )
    }
}
