package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeHeat
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_OVERLAP_PERCENT_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDeviceAdvice
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning

/** 每个窗口处理的音频时长至少要是计算时间的这么多倍，才算跟得上 */
private const val COMFORTABLE_SPEED = 1.6
private const val SLOW_WINDOWS_BEFORE_STEP = 2
private const val FAST_WINDOWS_BEFORE_RECOVERY = 4
private const val RECOVERY_SPEED = 2.0
private const val BUFFER_RESERVE_SECONDS = 2.0
private const val MAX_RELIEF = 2
private const val WARM_BUDGET_PERCENT = 50
private const val SAVER_BUDGET_PERCENT = 70

/**
 * 自动档的决策：机型推荐是起点，再按省电模式、温度和实测速度调整
 * 其余档位照用户选的参数执行，只有系统已经明显降频时才一起降低负载
 */
internal class KaraokeAutoTuner {
    private var relief = 0
    private var slowWindows = 0
    private var fastWindows = 0
    private var canAccelerate = true

    var powerLimited = false
        private set

    /** 参数已经调到最省，仍然跟不上 */
    var exhausted = false
        private set

    /** 换模型或重新开启后，之前测到的速度不再适用 */
    fun reset() {
        relief = 0
        slowWindows = 0
        fastWindows = 0
        exhausted = false
    }

    /** 记录一个窗口的实测速度；返回 true 表示需要重新计算参数 */
    fun onWindow(audioSeconds: Double, computeSeconds: Double, bufferedSeconds: Float = 0f): Boolean {
        if (!canAccelerate || computeSeconds <= 0.0 || audioSeconds <= 0.0) return false
        val speed = audioSeconds / computeSeconds
        if (!speed.isFinite()) return false
        // 余量足以覆盖下一窗时，略低于目标速度也不必增加线程
        val buffered = bufferedSeconds >= computeSeconds + BUFFER_RESERVE_SECONDS
        if (speed >= COMFORTABLE_SPEED || (speed >= 1.0 && buffered)) {
            slowWindows = 0
            return recover(buffered && speed >= RECOVERY_SPEED)
        }
        fastWindows = 0
        slowWindows++
        if (slowWindows < SLOW_WINDOWS_BEFORE_STEP || exhausted) return false
        slowWindows = 0
        if (relief < MAX_RELIEF) relief++ else exhausted = true
        return true
    }

    private fun recover(comfortable: Boolean): Boolean {
        fastWindows = if (comfortable && relief > 0) fastWindows + 1 else 0
        if (fastWindows < FAST_WINDOWS_BEFORE_RECOVERY) return false
        fastWindows = 0
        relief--
        exhausted = false
        return true
    }

    fun resolve(
        settings: KaraokeSettings,
        advice: KaraokeDeviceAdvice,
        condition: KaraokePowerCondition,
        heat: KaraokeHeat = KaraokeHeat().next(condition)
    ): KaraokeTuning {
        val automatic = settings.performanceMode == KaraokePerformanceMode.AUTO
        val hot = heat.forced || (automatic && heat.easing)
        powerLimited = hot || (automatic && condition.powerSave)
        val allowAcceleration = automatic && !powerLimited && condition.cool
        if (allowAcceleration != canAccelerate) {
            // 受限时的慢窗口不代表设备在正常温度下跑不动这个模型
            reset()
            canAccelerate = allowAcceleration
        }
        val chosen = advice.tuningFor(settings.performanceMode, settings.customTuning)
        if (powerLimited) {
            val ceiling = if (hot) WARM_BUDGET_PERCENT else SAVER_BUDGET_PERCENT
            val custom = settings.performanceMode == KaraokePerformanceMode.CUSTOM
            val tuning = if (custom) advice.efficient.lighterOf(chosen) else advice.efficient
            return tuning.copy(cpuBudgetPercent = minOf(tuning.cpuBudgetPercent, ceiling))
        }
        return if (automatic) relieve(chosen, advice.maxThreads) else chosen
    }

    // 自定义的参数可能比省电档还省，限制负载时不能反而调高
    // 占用上限除外：受限时快断流也不放开，沿用太低的上限会一直跟不上
    private fun KaraokeTuning.lighterOf(other: KaraokeTuning) = copy(
        threads = minOf(threads, other.threads),
        overlapPercent = minOf(overlapPercent, other.overlapPercent),
        lookaheadSeconds = minOf(lookaheadSeconds, other.lookaheadSeconds)
    )

    // 仅在温度正常且没有省电限制时，允许提高并行度
    private fun relieve(tuning: KaraokeTuning, maxThreads: Int): KaraokeTuning = when (relief) {
        0 -> tuning
        1 -> tuning.copy(threads = (tuning.threads + 1).coerceAtMost(maxThreads), cpuBudgetPercent = 100)
        else -> tuning.copy(threads = maxThreads, overlapPercent = KARAOKE_OVERLAP_PERCENT_MIN, cpuBudgetPercent = 100)
    }
}
