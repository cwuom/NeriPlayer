package moe.ouom.neriplayer.ui.screen.calibration

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationCurve
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationEffect
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile

/** 造出来的耳机，起伏的样子和真的差不多 */
internal fun sampleEars(): List<Float> = List(HEADPHONE_BANDS * HEADPHONE_PARTS) { at ->
    val x = (at / HEADPHONE_PARTS) / (HEADPHONE_BANDS - 1f)
    val decibels = 3.4f * bump(x, 0.72f, 0.05f) - 7f * bump(x, 0.85f, 0.03f) + 4f * bump(x, 0.96f, 0.03f) - 2f * bump(x, 0.5f, 0.04f)
    exp(decibels * ln(10f) / 10)
}

private fun bump(x: Float, at: Float, width: Float): Float = exp(-((x - at) / width) * ((x - at) / width))

internal fun sampleCurve(step: Int): List<Float> = List(CalibrationCurve.POINTS) { point ->
    val x = point / (CalibrationCurve.POINTS - 1f)
    if (step == 0) 0f else 7f * bump(x, 0.25f + 0.04f * step, 0.07f) - 9f * bump(x, 0.82f - 0.02f * step, 0.05f) + 1.6f * sin(x * (9 + step) + step)
}

internal fun sampleProfile(name: String = "OPPO Enco X3") = HeadphoneProfile("PLK110", name, 1_767_000_000_000, sampleEars())

internal fun sampleHeadphones(calibrated: Boolean = false, title: String? = "OPPO Enco X3", borrowed: HeadphoneProfile? = null) =
    HeadphoneStatus(title ?: "wired", if (calibrated) sampleProfile() else null, skipped = false, title, borrowed)

/** 校正好以后复测过的，还剩一点起伏 */
internal val sampleEffect = CalibrationEffect(sampleEars(), List(CalibrationCurve.POINTS) { 0.7f * sin(it * 0.5f) })

/** 放到第几段、听完几段，测试里随时改 */
internal class SampleMeasurement {
    val position = MutableStateFlow(0f)
    val progress = MutableStateFlow(CalibrationProgress())
    val near = MutableStateFlow(0f)

    fun at(step: Float) {
        position.value = step
        val finished = (step - 0.2f).toInt().coerceAtLeast(0)
        if (progress.value.curves.size != finished) progress.value = CalibrationProgress(List(finished, ::sampleCurve))
    }
}
