package com.veladrop.app.ui.haptics

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class VelaHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    fun hoverTick() {
        playHaptic(
            predefinedEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_TICK else -1,
            legacyDurationMs = 12L,
            legacyAmplitude = 72,
            primitives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                listOf(VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.7f)
            } else emptyList(),
        )
    }

    fun portalPull() {
        playHaptic(
            predefinedEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_CLICK else -1,
            legacyDurationMs = 18L,
            legacyAmplitude = 115,
            primitives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                listOf(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.85f)
            } else emptyList(),
        )
    }

    fun suctionThud() {
        playHaptic(
            predefinedEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_HEAVY_CLICK else -1,
            legacyDurationMs = 34L,
            legacyAmplitude = 190,
            primitives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                listOf(
                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.75f,
                    VibrationEffect.Composition.PRIMITIVE_THUD to 1.0f,
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.55f,
                )
            } else emptyList(),
            delays = listOf(0, 45, 110),
        )
    }

    fun incomingWave() {
        playHaptic(
            predefinedEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_DOUBLE_CLICK else -1,
            legacyDurationMs = 28L,
            legacyAmplitude = 165,
            primitives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                listOf(
                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.85f,
                    VibrationEffect.Composition.PRIMITIVE_THUD to 0.85f,
                    VibrationEffect.Composition.PRIMITIVE_TICK to 0.55f,
                )
            } else emptyList(),
            delays = listOf(0, 65, 150),
        )
    }

    fun completeChime() {
        playHaptic(
            predefinedEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_CLICK else -1,
            legacyDurationMs = 22L,
            legacyAmplitude = 140,
            primitives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                listOf(
                    VibrationEffect.Composition.PRIMITIVE_TICK to 0.7f,
                    VibrationEffect.Composition.PRIMITIVE_THUD to 0.8f,
                )
            } else emptyList(),
            delays = listOf(0, 52),
        )
    }

    @SuppressLint("WrongConstant")
    private fun playHaptic(
        predefinedEffect: Int,
        legacyDurationMs: Long,
        legacyAmplitude: Int,
        primitives: List<Pair<Int, Float>>,
        delays: List<Int> = List(primitives.size) { 0 },
    ) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && primitives.isNotEmpty()) {
                val ids = primitives.map { it.first }.toIntArray()
                if (v.areAllPrimitivesSupported(*ids)) {
                    val comp = VibrationEffect.startComposition()
                    primitives.forEachIndexed { i, (prim, scale) ->
                        comp.addPrimitive(prim, scale, delays.getOrElse(i) { 0 })
                    }
                    v.vibrate(comp.compose())
                    return
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && predefinedEffect >= 0) {
                v.vibrate(VibrationEffect.createPredefined(predefinedEffect))
            } else {
                val amp = if (v.hasAmplitudeControl()) legacyAmplitude.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
                v.vibrate(VibrationEffect.createOneShot(legacyDurationMs, amp))
            }
        }
    }
}
