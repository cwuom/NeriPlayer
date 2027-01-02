package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS

/** 正在听哪一种；[ORIGINAL] 是没经过空间音频的，拿来对照 */
enum class TuningSound { ORIGINAL, FIRST, SECOND }

enum class TuningAnswer { FIRST, SECOND, SAME }

/** 一组两种音色，[number] 是第几组，[all] 是最多有几组 */
data class TuningPair(val first: EarTuning, val second: EarTuning, val number: Int, val all: Int)

/**
 * 凭耳朵微调：先问人声齿音那一段，再问更高的，每段先比差得远的，再比差得近的；最后和没调过的比一次
 *
 * 随手乱点也会得出一个结果，所以最后那一组没选中调过的，就当作没调
 */
class TuningQuestions(private val flip: () -> Boolean = Random::nextBoolean) {
    private enum class Part { PRESENCE, TREBLE, CHECK, OVER }

    private var part = Part.PRESENCE
    private var step = FAR
    private var number = 1

    /** 到目前为止选出来的 */
    var found = EarTuning()
        private set

    /** 现在这一组，问完了为空 */
    var now: TuningPair? = null
        private set

    init {
        ask()
    }

    fun answer(answer: TuningAnswer) {
        val pair = now ?: return
        val chosen = when (answer) {
            TuningAnswer.FIRST -> pair.first
            TuningAnswer.SECOND -> pair.second
            TuningAnswer.SAME -> null
        }
        if (part == Part.CHECK) found = chosen ?: EarTuning() else found = chosen ?: found
        number++
        if (chosen != null && step == FAR && part < Part.CHECK) {
            step = NEAR
        } else {
            step = FAR
            part = Part.entries[part.ordinal + 1]
        }
        ask()
    }

    private fun ask() {
        // 什么都没调，就没有可比的
        if (part == Part.CHECK && found == EarTuning()) part = Part.OVER
        now = null
        if (part == Part.OVER) return
        val (one, other) = if (part == Part.CHECK) EarTuning() to found else moved(-step) to moved(step)
        val (first, second) = if (flip()) other to one else one to other
        now = TuningPair(first, second, number, number - 1 + left())
    }

    private fun moved(by: Float): EarTuning = if (part == Part.PRESENCE) found.copy(presence = found.presence + by) else found.copy(treble = found.treble + by)

    /** 算上这一组，最多还有几组 */
    private fun left(): Int = (Part.CHECK.ordinal - part.ordinal) * 2 + 1 - if (step == NEAR) 1 else 0

    private companion object {
        /** 先差四分贝，谁都听得出来；再差两分贝 */
        const val FAR = 2f
        const val NEAR = 1f
    }
}

/** 播放时按到耳边有多响来压：当成更响，就会多压一点。没微调过的还是原来那一份 */
internal fun List<Float>.tunedBy(tuning: EarTuning): List<Float> {
    if (tuning == EarTuning()) return this
    return mapIndexed { index, power -> (power * 10.0.pow(-tuning.at(CalibrationBands.middle(index / HEADPHONE_PARTS)) / 10)).toFloat() }
}

/** 1.5 kHz 以下不动，那里没量到，也不会觉得刺耳 */
private fun EarTuning.at(hertz: Double): Double {
    val high = between(hertz, 4_800.0, 6_500.0)
    return presence * between(hertz, 1_500.0, 2_200.0) * (1 - high) + treble * high
}

private fun between(hertz: Double, from: Double, to: Double): Double = (ln(hertz / from) / ln(to / from)).coerceIn(0.0, 1.0)
