package moe.ouom.neriplayer.data.model.playback.chain

import moe.ouom.neriplayer.data.model.playback.effects.BiquadCoefficients
import moe.ouom.neriplayer.data.model.playback.effects.ParametricEqBandType
import moe.ouom.neriplayer.data.model.playback.effects.designBiquad
import kotlin.math.log10
import kotlin.math.pow

private const val RESPONSE_SAMPLE_RATE = 48_000.0
private const val SILENT_DB = -120.0

/** 听音乐时最有感觉的十个频率 */
val AudioChainResponseFrequenciesHz: List<Int> = listOf(32, 63, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)

/** 增益和滤波合起来的频率响应；回声、混响、压缩这些随时间变化的不计入 */
fun List<AudioNode>.responseDb(frequencyHz: Int): Float =
    filter { it.enabled }.sumOf { it.magnitudeDb(frequencyHz.toDouble()) }.toFloat()

/** 这一环会不会改变音色，用来决定要不要给出频率响应 */
val AudioNode.shapesTone: Boolean
    get() = kind == AudioNodeKind.GAIN || kind.filterType != null

private val AudioNodeKind.filterType: ParametricEqBandType?
    get() = when (this) {
        AudioNodeKind.PEAK -> ParametricEqBandType.PEAK
        AudioNodeKind.LOW_SHELF -> ParametricEqBandType.LOW_SHELF
        AudioNodeKind.HIGH_SHELF -> ParametricEqBandType.HIGH_SHELF
        AudioNodeKind.LOW_PASS -> ParametricEqBandType.LOW_PASS
        AudioNodeKind.HIGH_PASS -> ParametricEqBandType.HIGH_PASS
        AudioNodeKind.BAND_PASS -> ParametricEqBandType.BAND_PASS
        AudioNodeKind.NOTCH -> ParametricEqBandType.NOTCH
        else -> null
    }

private fun AudioNode.magnitudeDb(frequency: Double): Double {
    if (kind == AudioNodeKind.GAIN) {
        val muted = values[0] <= kind.params[0].min
        val wet = if (muted) 0.0 else 10.0.pow(values[0] / 20.0)
        val total = 1.0 - mix + mix * wet
        return if (total <= 0.0) SILENT_DB else 20.0 * log10(total)
    }
    val type = kind.filterType ?: return 0.0
    val filter = designBiquad(type, RESPONSE_SAMPLE_RATE, values[0].toDouble(), values.getOrElse(2) { 0f }.toDouble(), values[1].toDouble())
    return filter.blended(mix.toDouble()).magnitudeDb(frequency, RESPONSE_SAMPLE_RATE)
}

/** 与原来的声音按比例混合后，仍然是同一组极点的滤波器 */
private fun BiquadCoefficients.blended(mix: Double) = copy(
    b0 = 1.0 - mix + mix * b0,
    b1 = (1.0 - mix) * a1 + mix * b1,
    b2 = (1.0 - mix) * a2 + mix * b2
)
