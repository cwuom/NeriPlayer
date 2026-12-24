package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.mod.haptic.HAPTIC_STEP_MILLIS
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.mod.haptic.HapticTouch
import moe.ouom.neriplayer.mod.haptic.ModVibration

/** 这一刻有多强、多清脆，都是 0 到 1 */
data class ModBuzzPoint(val atMs: Long, val strength: Double, val sharpness: Double)

/** 一段震动里的一下。[millis] 是 0 时是短促的一下；[shape] 不为空时，强弱和清脆程度跟着它走，时间从这一下开始算起 */
data class ModBuzzBeat(
    val atMs: Long, val millis: Long, val strength: Double, val sharpness: Double, val shape: List<ModBuzzPoint> = emptyList()
)

/** 手机马达认得的写法。iPhone 的马达轻重和快慢都能连续变，用不着像有的安卓手机那样模仿 */
internal fun ModVibration.beats(): List<ModBuzzBeat> = when (this) {
    is ModVibration.Pattern -> pattern(millis)
    is ModVibration.Touches -> touches(touches)
    is ModVibration.Curve -> curve(this)
}

private fun pattern(millis: List<Long>): List<ModBuzzBeat> = buildList {
    var at = 0L
    millis.forEachIndexed { index, length ->
        if (index % 2 == 0 && length > 0) add(ModBuzzBeat(at, length, 1.0, PLAIN_SHARPNESS))
        at += length
    }
}

private fun touches(touches: List<HapticTouch>): List<ModBuzzBeat> {
    var at = 0L
    return touches.map { touch ->
        at += touch.pauseMillis
        val sharpness = sharpness.getValue(touch.feel)
        val strength = touch.strength.toDouble()
        val beat = if (touch.feel.isTap) ModBuzzBeat(at, 0, touch.feel.peak * strength, sharpness)
        else ModBuzzBeat(at, touch.feel.millis, 1.0, sharpness, touch.feel.steps.mapIndexed { index, step ->
            ModBuzzPoint(index * HAPTIC_STEP_MILLIS + HAPTIC_STEP_MILLIS / 2, step * strength, sharpness)
        })
        at += touch.feel.millis
        beat
    }
}

private fun curve(curve: ModVibration.Curve): List<ModBuzzBeat> {
    val points = curve.points
    var at = 0L
    val shape = listOf(ModBuzzPoint(0, 0.0, points.first().sharpness.toDouble())) + points.map {
        at += it.millis
        ModBuzzPoint(at, it.strength.toDouble(), it.sharpness.toDouble())
    }
    return if (at <= 0L) emptyList() else listOf(ModBuzzBeat(0, at, 1.0, points.first().sharpness.toDouble(), shape))
}

private const val PLAIN_SHARPNESS = 0.5

/** 越清脆越像敲在硬东西上，越低越像闷响 */
private val sharpness = mapOf(
    HapticFeel.Tick to 0.9, HapticFeel.Soft to 0.15, HapticFeel.Click to 0.65, HapticFeel.Heavy to 0.4, HapticFeel.Thud to 0.05,
    HapticFeel.Spin to 0.5, HapticFeel.Rise to 0.6, HapticFeel.Swell to 0.3, HapticFeel.Fall to 0.55
)
