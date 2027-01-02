package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS

/** 每一段听到的，补录过的不止一次。杂音比别的段大得多，就是那一下被吵到了 */
internal class CalibrationTakes {
    private val heard = LinkedHashMap<CalibrationStep, MutableList<HeardStep>>()

    fun clear() = heard.clear()

    fun add(step: CalibrationStep, found: HeardStep) {
        heard.getOrPut(step) { mutableListOf() } += found
    }

    fun first(step: CalibrationStep): HeardStep = heard.getValue(step).first()

    /** 参照够响，头一段没放出来时看后一段。低音那头耳机漏得多，单独看 */
    val loudEnough: Boolean
        get() = listOf(CalibrationStep.PLAIN_LEFT, CalibrationStep.PLAIN_LEFT_AGAIN).map(::first)
            .any { plain -> plain.clear >= WELL_CLEAR && LOW_END.map(plain::clearAt).average() >= WELL_CLEAR_LOW }

    /** 同一种放法里，每个频段平常有多少杂音 */
    private fun usual(spatial: Boolean): List<Double> {
        val noises = heard.filterKeys { it.spatial == spatial }.values.map { it.first().noise }
        return (0 until HEADPHONE_BANDS).map { band -> decibels(noises.map { it[band] }.sorted()[noises.size / 2]) }
    }

    private fun disturbedBands(found: HeardStep, usual: List<Double>): Int = (HeardStep.FIRST_CLEAR until HEADPHONE_BANDS).count { band ->
        decibels(found.noise[band]) > usual[band] + DISTURBED && found.clearAt(band) < DROWNED
    }

    /** 每一段几次合成一次；没放出来的那几次不算 */
    fun best(): Map<CalibrationStep, HeardStep> {
        val silent = listOf(false, true).associateWith(::silentBelow)
        return heard.mapValues { (step, found) ->
            HeardStep.merged(found.filterNot { step.strong && it.clear < silent.getValue(step.spatial) }.ifEmpty { found })
        }
    }

    /** 左耳机里该听得清的，比同一种放法里最清楚的差这么多，就是耳机那会儿没出声 */
    private fun silentBelow(spatial: Boolean): Double =
        heard.filterKeys { it.spatial == spatial && it.strong }.values.flatten().maxOfOrNull { it.clear - SILENT }?.coerceAtMost(MOST_SILENT) ?: 0.0

    private fun disturbed(steps: List<CalibrationStep>): List<CalibrationStep> {
        val best = best()
        val spatial = steps.first().spatial
        val usual = usual(spatial)
        val silent = silentBelow(spatial)
        return steps.filter { step -> best.getValue(step).let { disturbedBands(it, usual) > FEW_BANDS || step.strong && it.clear < silent } }
    }

    /** 要补录的几段。头尾各放一段听得最清的，中间那些轻的才找得到位置，也看得出耳机有没有挪动 */
    fun toRepeat(steps: List<CalibrationStep>): List<CalibrationStep> {
        val again = disturbed(steps)
        if (again.isEmpty()) return again
        val ends = if (steps.first().spatial) listOf(CalibrationStep.CENTRE, CalibrationStep.CENTRE_AGAIN) else listOf(CalibrationStep.PLAIN_LEFT, CalibrationStep.PLAIN_LEFT_AGAIN)
        return listOf(ends.first()) + (again - ends.toSet()) + ends.last()
    }

    /** 放出来了、也没被吵到的几次正中，补录前后都算 */
    fun centres(): List<HeardStep> {
        val usual = usual(spatial = true)
        val silent = silentBelow(spatial = true)
        return listOf(CalibrationStep.CENTRE, CalibrationStep.CENTRE_AGAIN).flatMap(heard::getValue).filter { it.clear >= silent && disturbedBands(it, usual) <= FEW_BANDS }
    }

    /** 杂音一直忽大忽小，是旁边有人说话或放着电视，补录也没有用 */
    fun restless(): Boolean = best().entries.groupBy { it.key.spatial }.flatMap { (spatial, steps) ->
        val usual = usual(spatial)
        steps.flatMap { (_, found) -> (HeardStep.FIRST_CLEAR until HEADPHONE_BANDS).map { abs(decibels(found.noise[it]) - usual[it]) } }
    }.average() > RESTLESS

    fun stillDisturbed(): Int = listOf(CalibrationStep.plain, CalibrationStep.spread).filter { heard.keys.containsAll(it) }.sumOf { disturbed(it).size }

    fun describe(): String = heard.entries.joinToString { (step, found) -> "$step ${found.joinToString("/") { it.clear.roundToInt().toString() }}" }

    private companion object {
        const val WELL_CLEAR = 38.0
        const val WELL_CLEAR_LOW = 30.0
        val LOW_END = (0 until HEADPHONE_BANDS).filter { CalibrationBands.middle(it) in 1_200.0..1_800.0 }

        /** 比平常大这么多分贝，声音又没有高出杂音这么多，才会量错 */
        const val DISTURBED = 6.0
        const val DROWNED = 30.0
        const val FEW_BANDS = 3
        const val SILENT = 15.0
        const val MOST_SILENT = 20.0

        /** 安静的房间里，耳机自己的余音也有 2.6 */
        const val RESTLESS = 4.0
    }
}
