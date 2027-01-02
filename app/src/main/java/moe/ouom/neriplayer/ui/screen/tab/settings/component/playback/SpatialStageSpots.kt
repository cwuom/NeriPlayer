package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_DEPTH_MAX
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_STRENGTH_DB
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste

/** 前方和环绕的音箱离正前方多少度，和核心库用的角度一致 */
private const val FRONT = 30f
private const val AROUND = 110f

/** 按歌算的包围感画在这里 */
private const val USUAL_AROUND = 75f

/** 离标准位置不到这么多就吸过去 */
private const val SNAP_DEGREES = 5f
private const val SNAP_DB = 0.6f

/**
 * 摆位图上能拖的声音
 *
 * @param home 平常离人多远，1 是最外面那一圈
 * @param turns 能不能换方向。人声一直在正中，贝斯听不出方向
 */
internal enum class StagePart(val title: Int, val home: Float, val turns: Boolean) {
    BASS(CoreCommonR.string.spatial_bass, 0.38f, turns = false),
    OTHERS(CoreCommonR.string.spatial_stage_others, 0.74f, turns = true),
    DRUMS(CoreCommonR.string.spatial_drums, 0.74f, turns = true),
    VOICE(CoreCommonR.string.spatial_stage_voice, 0.79f, turns = false)
}

/** 一种声音在哪里：离正前方多少度，比平常响多少分贝 */
internal data class StageSpot(val angle: Float, val level: Float)

/** 每响一分贝往人那边靠多少，贝斯离得近，挪得少一些 */
private val StagePart.perDb: Float get() = if (this == StagePart.BASS) 0.016f else 0.034f

internal fun StagePart.distanceAt(level: Float): Float = home - level * perDb

internal fun SpatialTaste.spotOf(part: StagePart): StageSpot = when (part) {
    StagePart.VOICE -> StageSpot(0f, voice)
    StagePart.BASS -> StageSpot(0f, bass)
    StagePart.DRUMS -> StageSpot(FRONT + drumsBehind * (AROUND - FRONT), drums)
    StagePart.OTHERS -> StageSpot(angleOf(behind), others)
}

internal fun SpatialTaste.with(part: StagePart, spot: StageSpot): SpatialTaste = when (part) {
    StagePart.VOICE -> copy(voice = spot.level)
    StagePart.BASS -> copy(bass = spot.level)
    StagePart.DRUMS -> copy(drumsBehind = ((spot.angle - FRONT) / (AROUND - FRONT)).stepped(SHARE_STEP), drums = spot.level)
    StagePart.OTHERS -> copy(behind = behindAt(spot.angle).stepped(SHARE_STEP), others = spot.level)
}

private fun angleOf(behind: Float): Float =
    if (behind <= 1f) FRONT + behind * (USUAL_AROUND - FRONT) else USUAL_AROUND + (behind - 1f) * (AROUND - USUAL_AROUND)

private fun behindAt(angle: Float): Float =
    if (angle <= USUAL_AROUND) (angle - FRONT) / (USUAL_AROUND - FRONT) else (1f + (angle - USUAL_AROUND) / (AROUND - USUAL_AROUND)).coerceAtMost(SPATIAL_DEPTH_MAX)

private fun Float.stepped(step: Float): Float = (this / step).roundToInt() * step

/** 手指在 ([x], [y])：人在原点，往下是身后，1 是最外面那一圈 */
internal fun StagePart.spotAt(x: Float, y: Float): StageSpot {
    val distance = if (turns) hypot(x, y) else maxOf(0f, -y)
    val level = ((home - distance) / perDb).coerceIn(-SPATIAL_STRENGTH_DB, SPATIAL_STRENGTH_DB)
    val angle = if (turns) Math.toDegrees(atan2(abs(x), -y).toDouble()).toFloat().coerceIn(FRONT, AROUND) else 0f
    return StageSpot(angle, level)
}

/** 松手以后停在哪里：响度只停在半分贝上，靠近平常的位置就吸过去 */
internal fun StagePart.settled(spot: StageSpot): StageSpot {
    val usual = SpatialTaste().spotOf(this)
    return StageSpot(
        angle = if (abs(spot.angle - usual.angle) < SNAP_DEGREES) usual.angle else spot.angle,
        level = if (abs(spot.level) < SNAP_DB) 0f else spot.level.stepped(STRENGTH_STEP)
    )
}

/** 在人的哪一边；不换方向的没有 */
internal fun StagePart.sideOf(spot: StageSpot): Int? = when {
    !turns -> null
    spot.angle < 52f -> CoreCommonR.string.spatial_stage_front
    spot.angle <= 93f -> CoreCommonR.string.spatial_stage_sides
    else -> CoreCommonR.string.spatial_stage_behind
}
