package moe.ouom.neriplayer.engine.lan

import kotlin.math.roundToLong
import moe.ouom.neriplayer.core.player.lan.clampLanMediaPosition
import moe.ouom.neriplayer.core.player.lan.isLanDefinitePreview
import moe.ouom.neriplayer.core.player.lan.planLanMedia3Start

/** 本机时钟走到 [atMs] 时，从 [positionMs] 开始出声 */
data class StartPlan(val atMs: Long, val positionMs: Long)

/** 几点开始、从哪开始，算法和安卓一致 */
object StartTiming {
    /** 时刻已经过了就顺延一点，位置跟着往后挪；整首都错过了为空 */
    fun plan(nowMs: Long, deadlineMs: Double, offsetMs: Double, nudgeMs: Int, positionSeconds: Double, durationMs: Long?): StartPlan? =
        planLanMedia3Start(nowMs, deadlineMs, offsetMs, nudgeMs, positionSeconds, durationMs)?.let { StartPlan(it.deadlineMs, it.positionMs) }

    /** 大家约好的时刻，自己往后挪就会和别人错开；已经过了为空 */
    fun agreed(nowMs: Long, deadlineMs: Double, offsetMs: Double, nudgeMs: Int, positionSeconds: Double, durationMs: Long?): StartPlan? =
        plan(nowMs, deadlineMs, offsetMs, nudgeMs, positionSeconds, durationMs)?.takeIf { it.atMs == (deadlineMs - offsetMs - nudgeMs).roundToLong() }

    /** 不落在最后一点点上，那里已经放不出声音 */
    fun clamp(positionMs: Long, durationMs: Long?): Long = clampLanMediaPosition(positionMs, durationMs)

    /** 平台只给了试听片段 */
    fun isPreview(channel: String, catalogMs: Long, streamMs: Long?): Boolean = isLanDefinitePreview(channel, catalogMs, streamMs)
}
