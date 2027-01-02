package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_CURVE
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS

/** 放给左耳机旁边的麦克风听的一段；[channels] 是同时出声的声道，[strong] 的那些左耳机里一定听得清 */
internal enum class CalibrationStep(val spatial: Boolean, val strong: Boolean, vararg val channels: Int) {
    PLAIN_LEFT(false, true, 0), PLAIN_RIGHT(false, false, 1), PLAIN_LEFT_AGAIN(false, true, 0),
    CENTRE(true, true, 2), NEAR_FRONT(true, true, 0), FAR_FRONT(true, false, 1), NEAR_SIDE(true, true, 4), FAR_SIDE(true, false, 5),

    /** 两个一起放，才知道它们到耳边是互相加强还是抵消 */
    FRONTS(true, true, 0, 1), SIDES(true, true, 4, 5), CENTRE_NEAR(true, true, 2, 0), CENTRE_FAR(true, true, 2, 1),
    NEAR_NEAR(true, true, 0, 4), FAR_FAR(true, false, 1, 5), NEAR_FAR(true, true, 0, 5), FAR_NEAR(true, true, 1, 4),
    CENTRE_AGAIN(true, true, 2);

    companion object {
        val plain = entries.filterNot { it.spatial }
        val spread = entries.filter { it.spatial }

        /** 校正好以后再放一遍的，平常的歌左右两路就是从这里出来的 */
        val check = listOf(NEAR_FRONT, FAR_FRONT, FRONTS)
    }
}

/** 校准没成的原因，都是用户能解决的 */
enum class CalibrationProblem { TOO_QUIET, TOO_NOISY, WRONG_SIDE, ONE_CHANNEL, STOPPED, MOVED, NOT_SPATIAL, NO_BETTER, NO_MICROPHONE, INTERRUPTED, NOT_SAVED }

/** 听到的一段：每个频段里的声音和杂音各有多少能量 */
internal class HeardStep(private val sound: DoubleArray, val noise: DoubleArray) {
    /** 比杂音高多少分贝 */
    val clear: Double = (FIRST_CLEAR until HEADPHONE_BANDS).map { clearAt(it) }.average()

    fun clearAt(band: Int): Double = decibels(sound[band]) - decibels(noise[band])

    /** 扣掉杂音的那一份 */
    fun power(band: Int): Double = maxOf(sound[band] - noise[band], sound[band] * LEAST_LEFT)

    companion object {
        /** 大约 1 kHz，再低耳机没塞进耳朵，听不清 */
        const val FIRST_CLEAR = 36
        private const val LEAST_LEFT = 0.05

        /** 同一段放过几次，每个频段里哪次杂音小就多信哪次 */
        fun merged(takes: List<HeardStep>): HeardStep {
            fun mean(band: Int, of: HeardStep.() -> Double): Double {
                val trust = takes.map { 1 / maxOf(it.noise[band], LEAST_NOISE) }
                return takes.indices.sumOf { trust[it] * takes[it].of() } / trust.sum()
            }
            return takes.singleOrNull() ?: HeardStep(
                DoubleArray(HEADPHONE_BANDS) { band -> mean(band) { sound[band] } }, DoubleArray(HEADPHONE_BANDS) { band -> mean(band) { noise[band] } }
            )
        }

        private const val LEAST_NOISE = 1e-30
    }
}

/**
 * 一段录音里依次有 [steps]。蓝牙放出来的快慢会变，所以每段各自找位置，只有一段和下一段的间隔大致已知
 *
 * 听不清的那几段不找，位置取前后两段的中间，不然会跟着杂音跑。没放出来的也一样，后面的都从最近听清的那一段往后数
 */
internal class StepFinder(private val steps: List<CalibrationStep>, private val sweep: FloatArray) {
    /** 最近听清的是第几段、在哪里；还没听清过时是负数 */
    private var anchor = -1
    private var anchorPlace = 0

    /** 第 [index] 段放完、连尾巴也录到以后，最晚要录到第几帧 */
    fun neededFor(index: Int, start: Int): Int {
        val last = (index until steps.size).firstOrNull { steps[it].strong } ?: index
        return start + (last + 1) * CalibrationSweep.SLOT + FIRST_WITHIN
    }

    /** 按次序一段一段来；[start] 是第一段大概从第几帧开始放 */
    fun hear(recorded: FloatArray, start: Int, index: Int): HeardStep {
        val searched = anchor < 0 || steps[index].strong
        val place = when {
            anchor < 0 -> locate(recorded, start + index * CalibrationSweep.SLOT + FIRST_WITHIN / 2, FIRST_WITHIN / 2)
            searched -> locate(recorded, expected(index), WANDER)
            else -> between(recorded, index)
        }
        val heard = measure(recorded, place)
        if (searched && heard.clear >= FOUND) {
            anchor = index
            anchorPlace = place
        }
        return heard
    }

    private fun expected(index: Int): Int = anchorPlace + (index - anchor) * CalibrationSweep.SLOT

    private fun between(recorded: FloatArray, index: Int): Int {
        val next = (index until steps.size).first { steps[it].strong }
        val after = locate(recorded, expected(next), WANDER)
        if (measure(recorded, after).clear < FOUND) return expected(index)
        return anchorPlace + (after - anchorPlace) * (index - anchor) / (next - anchor)
    }

    private fun locate(recorded: FloatArray, about: Int, wander: Int): Int {
        val from = about - wander
        return from + CalibrationSweep.response(recorded, from, sweep.size + 2 * wander, sweep).peak(0, 2 * wander)
    }

    /** 突然响一下，只落在扫频当时放到的那个频率上，所以前面后面都要看，取吵的那边 */
    private fun measure(recorded: FloatArray, place: Int): HeardStep {
        val response = CalibrationSweep.response(recorded, place - NOISE_APART - BEFORE, sweep.size + 2 * NOISE_APART + WIDTH, sweep)
        val earlier = CalibrationBands.energies(response, 0, WIDTH)
        val later = CalibrationBands.energies(response, 2 * NOISE_APART, WIDTH)
        return HeardStep(CalibrationBands.energies(response, NOISE_APART, WIDTH), DoubleArray(HEADPHONE_BANDS) { maxOf(earlier[it], later[it]) })
    }

    private companion object {
        /** 放音和录音都要一会儿才真正开始，第一段在这么久以内找 */
        const val FIRST_WITHIN = CalibrationSweep.RATE * 3 / 4
        const val WANDER = CalibrationSweep.RATE / 20
        const val FOUND = 10.0

        /** 快慢一变，峰会被拉宽几毫秒 */
        const val BEFORE = 288
        const val WIDTH = 288 + 768
        const val NOISE_APART = 3 * WIDTH
    }
}

/** 全部听完以后的结论 */
internal class HeadphoneReading(private val takes: CalibrationTakes) {
    private val heard = takes.best()

    private fun step(step: CalibrationStep) = heard.getValue(step)

    /** 只放了普通立体声时就看得出来的 */
    val plainProblem: CalibrationProblem?
        get() = blame(
            when {
                step(CalibrationStep.PLAIN_LEFT).clear < LEAST_CLEAR -> CalibrationProblem.TOO_QUIET
                rightIsLouderBy > TryOutRound.SAME -> CalibrationProblem.WRONG_SIDE
                rightIsLouderBy > -TryOutRound.SAME -> CalibrationProblem.ONE_CHANNEL
                else -> null
            }
        )

    private val rightIsLouderBy: Double get() = level(CalibrationStep.PLAIN_RIGHT) - level(CalibrationStep.PLAIN_LEFT)

    val problem: CalibrationProblem? get() = plainProblem ?: blame(spreadProblem())

    private fun spreadProblem(): CalibrationProblem? = when {
        stopped() -> CalibrationProblem.STOPPED
        moved() -> CalibrationProblem.MOVED
        // 右前方的音箱，左耳也该听得见；听不见就是没有经过空间音频
        level(CalibrationStep.FAR_FRONT) < level(CalibrationStep.NEAR_FRONT) - MOST_BETWEEN_EARS -> CalibrationProblem.NOT_SPATIAL
        tooNarrow() -> CalibrationProblem.TOO_QUIET
        takes.stillDisturbed() > MOST_DISTURBED -> CalibrationProblem.TOO_NOISY
        else -> null
    }

    /** 周围一直在吵的时候，听不清、对不上都是吵出来的 */
    private fun blame(problem: CalibrationProblem?): CalibrationProblem? =
        if (problem in NOISE_LIKE && takes.restless()) CalibrationProblem.TOO_NOISY else problem

    /** 听得清的没有盖住 1.4 到 10 kHz */
    private fun tooNarrow(): Boolean = firstClear > LATEST_BAND || lastClear < EARLIEST_LAST

    private fun stopped(): Boolean = heard.any { (step, found) -> step.strong && found.clear < LEAST_CLEAR_LATER }

    /** 头尾放的是同一段，差得多就是耳机挪了位置 */
    private fun moved(): Boolean = apart(step(CalibrationStep.PLAIN_LEFT), step(CalibrationStep.PLAIN_LEFT_AGAIN)) > MOST_MOVED ||
        takes.centres().let { centres -> centres.any { apart(it, centres.first()) > MOST_MOVED } }

    /** 除以普通立体声，耳机和麦克风自己的音色就抵消了 */
    private fun relative(step: CalibrationStep, band: Int): Double {
        val plain = (step(CalibrationStep.PLAIN_LEFT).power(band) + step(CalibrationStep.PLAIN_LEFT_AGAIN).power(band)) / 2
        return step(step).power(band) / plain
    }

    /** 每个频段八项，次序和核心库的 measuredEars 一致。零星几个听不清的，用两边听得清的补上 */
    fun ears(): List<Float> = (0 until HEADPHONE_BANDS).flatMap { band ->
        when {
            band < firstClear -> List(HEADPHONE_PARTS) { 0f }
            clear[band] -> row(band)
            else -> bridged(band)
        }
    }

    private fun bridged(band: Int): List<Float> {
        val below = (band downTo 0).first { clear[it] }
        val above = (band until HEADPHONE_BANDS).firstOrNull { clear[it] } ?: return row(below)
        val part = (band - below).toFloat() / (above - below)
        return row(below).zip(row(above)) { from, to -> from + (to - from) * part }
    }

    private fun row(band: Int): List<Float> {
        fun of(step: CalibrationStep) = relative(step, band)
        val centre = (of(CalibrationStep.CENTRE) + of(CalibrationStep.CENTRE_AGAIN)) / 2
        val near = of(CalibrationStep.NEAR_FRONT)
        val far = of(CalibrationStep.FAR_FRONT)
        val nearSide = of(CalibrationStep.NEAR_SIDE)
        val farSide = of(CalibrationStep.FAR_SIDE)
        val front = (near + far) / 2
        val side = (nearSide + farSide) / 2
        // 一起放比各放各的多出来的，就是互相加强的那份
        fun shared(both: CalibrationStep, a: Double, b: Double) = (of(both) - a - b) / 2
        fun within(value: Double, a: Double, b: Double) = sqrt(a * b).let { value.coerceIn(-it, it) }
        return listOf(
            centre, front, side,
            within(shared(CalibrationStep.FRONTS, near, far), front, front),
            within(shared(CalibrationStep.SIDES, nearSide, farSide), side, side),
            within((shared(CalibrationStep.CENTRE_NEAR, centre, near) + shared(CalibrationStep.CENTRE_FAR, centre, far)) / 2, centre, front),
            within((shared(CalibrationStep.NEAR_NEAR, near, nearSide) + shared(CalibrationStep.FAR_FAR, far, farSide)) / 2, front, side),
            within((shared(CalibrationStep.NEAR_FAR, near, farSide) + shared(CalibrationStep.FAR_NEAR, far, nearSide)) / 2, front, side)
        ).map(Double::toFloat)
    }

    private val clear: List<Boolean> by lazy {
        val needed = listOf(CalibrationStep.PLAIN_LEFT, CalibrationStep.CENTRE, CalibrationStep.NEAR_FRONT, CalibrationStep.NEAR_SIDE).map(::step)
        (0 until HEADPHONE_BANDS).map { band -> needed.all { it.clearAt(band) >= LEAST_CLEAR_BAND } }
    }

    /** 听得清的最高那个频段；一个都没有时是 -1 */
    private val lastClear: Int get() = clear.lastIndexOf(true)

    /** 从最高的往下数，断开不超过 [WIDEST_GAP] 个频段都算连着，数到哪里为止 */
    private val firstClear: Int by lazy {
        var first = lastClear
        for (band in lastClear downTo 0) {
            if (clear[band]) first = band
            if (first - band > WIDEST_GAP) break
        }
        first
    }

    /** 2 到 8 kHz 平均多响，单位分贝 */
    private fun level(step: CalibrationStep): Double = bandsBetween(2_000.0, 8_000.0).map { decibels(step(step).power(it)) }.average()

    /** 几个频段平均了再比，杂音才不会看成挪动 */
    private fun apart(a: HeardStep, b: HeardStep): Double =
        bandsBetween(1_000.0, 10_000.0).chunked(TOGETHER) { bands -> abs(bands.sumOf { decibels(a.power(it)) - decibels(b.power(it)) } / bands.size) }.average()

    private companion object {
        const val LEAST_CLEAR = 20.0
        const val LEAST_CLEAR_LATER = 10.0
        const val LEAST_CLEAR_BAND = 7.0
        const val WIDEST_GAP = 6
        const val TOGETHER = 5
        const val MOST_DISTURBED = 2
        val NOISE_LIKE = setOf(CalibrationProblem.TOO_QUIET, CalibrationProblem.STOPPED, CalibrationProblem.MOVED)
        const val MOST_MOVED = 1.5
        const val MOST_BETWEEN_EARS = 20.0
        val LATEST_BAND = (0 until HEADPHONE_BANDS).first { CalibrationBands.middle(it) > 1_400 }
        val EARLIEST_LAST = (0 until HEADPHONE_BANDS).first { CalibrationBands.middle(it) > 10_000 }

        fun bandsBetween(from: Double, to: Double) = (0 until HEADPHONE_BANDS).filter { CalibrationBands.middle(it) in from..to }
    }
}

/** 画在屏幕上的一条曲线：从 [LOWEST] 到 [HIGHEST]，每一点是那附近三分之一倍频程的平均，单位分贝 */
object CalibrationCurve {
    const val POINTS = HEADPHONE_CURVE
    const val LOWEST = 1_000.0
    const val HIGHEST = 14_000.0
    private val HALF_WIDTH = 2.0.pow(1 / 6.0)

    private val bands: List<List<Int>> = List(POINTS) { point ->
        val hz = LOWEST * (HIGHEST / LOWEST).pow(point / (POINTS - 1.0))
        (0 until HEADPHONE_BANDS).filter { CalibrationBands.middle(it) in hz / HALF_WIDTH..hz * HALF_WIDTH }
    }

    internal fun of(value: (band: Int) -> Double): List<Float> = bands.map { near -> near.map(value).average().toFloat() }

    /** 以中间的响度为准上下起伏 */
    internal fun around(value: (band: Int) -> Double): List<Float> = of(value).let { curve ->
        val usual = curve.average().toFloat()
        curve.map { it - usual }
    }
}
