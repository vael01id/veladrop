package com.veladrop.app.ui.haptics

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class VelaHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    }.getOrNull()

    fun hoverTick() {
        playComposition(
            fallbackEffect = VibrationEffect.EFFECT_TICK,
            primitives = listOf(VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.7f),
        )
    }

    fun portalPull() {
        playComposition(
            fallbackEffect = VibrationEffect.EFFECT_CLICK,
            primitives = listOf(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.85f),
        )
    }

    fun suctionThud() {
        playComposition(
            fallbackEffect = VibrationEffect.EFFECT_HEAVY_CLICK,
            primitives = listOf(
                VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.75f,
                VibrationEffect.Composition.PRIMITIVE_THUD to 1.0f,
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.55f,
            ),
            delays = listOf(0, 45, 110),
        )
    }

    fun incomingWave() {
        playComposition(
            fallbackEffect = VibrationEffect.EFFECT_DOUBLE_CLICK,
            primitives = listOf(
                VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to 0.85f,
                VibrationEffect.Composition.PRIMITIVE_THUD to 0.85f,
                VibrationEffect.Composition.PRIMITIVE_TICK to 0.55f,
            ),
            delays = listOf(0, 65, 150),
        )
    }

    fun completeChime() {
        playComposition(
            fallbackEffect = VibrationEffect.EFFECT_CLICK,
            primitives = listOf(
                VibrationEffect.Composition.PRIMITIVE_TICK to 0.7f,
                VibrationEffect.Composition.PRIMITIVE_THUD to 0.8f,
            ),
            delays = listOf(0, 52),
        )
    }

    private fun playComposition(
        fallbackEffect: Int,
        primitives: List<Pair<Int, Float>>,
        delays: List<Int> = List(primitives.size) { 0 },
    ) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        runCatching {
            val ids = primitives.map { it.first }.toIntArray()
            if (v.areAllPrimitivesSupported(*ids)) {
                val comp = VibrationEffect.startComposition()
                primitives.forEachIndexed { i, (prim, scale) ->
                    comp.addPrimitive(prim, scale, delays.getOrElse(i) { 0 })
                }
                v.vibrate(comp.compose())
            } else {
                v.vibrate(VibrationEffect.createPredefined(fallbackEffect))
            }
        }
    }
}
