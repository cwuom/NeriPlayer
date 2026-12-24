package moe.ouom.neriplayer.mod.haptic

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 模组要的一次震动。段数和长短在 [HapticReader] 里已经限制过 */
sealed interface ModVibration {
    /** 震、停、震……各多少毫秒 */
    class Pattern(val millis: List<Long>) : ModVibration

    /** 一下接一下的触感 */
    class Touches(val touches: List<HapticTouch>) : ModVibration

    /** 从静止开始，依次变到每个点 */
    class Curve(val points: List<HapticPoint>) : ModVibration
}

/** 上一下结束以后停 [pauseMillis] 毫秒再来 */
data class HapticTouch(val feel: HapticFeel, val strength: Float = 1f, val pauseMillis: Long = 0L)

/** 用 [millis] 毫秒变到这么强、这么清脆，都是 0 到 1 */
data class HapticPoint(val strength: Float, val sharpness: Float, val millis: Long)

/** 这台手机能震出什么。[tuned] 是有厂家专门调过的触感，其余的由应用模仿 */
class ModHaptics(val on: Boolean, val strength: Boolean, val curve: Boolean, val tuned: Set<HapticFeel>)

/**
 * 单独一下的触感
 *
 * [steps] 是每 [HAPTIC_STEP_MILLIS] 毫秒有多强。手机没有专门的触感时照着它模仿，也用它算震了多久
 */
enum class HapticFeel(val id: String, val steps: List<Float>) {
    Tick("tick", listOf(0.35f)),
    Soft("soft", listOf(0.25f)),
    Click("click", listOf(0.65f)),
    Heavy("heavy", listOf(1f, 0.9f)),
    Thud("thud", steps(8) { (1f - it) * (1f - it) }),
    Spin("spin", steps(15) { (0.2f + 0.8f * it) * sin(it * 3 * PI.toFloat()).let { wave -> wave * wave } }),
    Rise("rise", steps(12) { it * it }),
    Swell("swell", steps(40) { (1f - cos(it * PI.toFloat())) / 2f }),
    Fall("fall", steps(10) { 1f - it });

    val millis: Long get() = steps.size * HAPTIC_STEP_MILLIS

    /** 短短的一下，不是一段起伏 */
    val isTap: Boolean get() = steps.size <= 2
    val peak: Float get() = steps.max()
}

const val HAPTIC_STEP_MILLIS = 10L

/** 把曲线变成每一步有多强，给只能调强弱的手机用 */
fun ModVibration.Curve.steps(): List<Float> = buildList {
    var from = 0f
    var left = 0L
    for (point in points) {
        // 零头留给下一个点，一段一段加起来才不会越走越偏
        left += point.millis
        val count = (left / HAPTIC_STEP_MILLIS).toInt()
        left -= count * HAPTIC_STEP_MILLIS
        for (step in 1..count) add(from + (point.strength - from) * step / count)
        from = point.strength
    }
}.ifEmpty { listOf(points.last().strength) }

private fun steps(count: Int, shape: (Float) -> Float): List<Float> = List(count) { shape((it + 0.5f) / count) }
