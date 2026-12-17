package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_OVERLAP_PERCENT_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDeviceAdvice
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning

/** 每个窗口处理的音频时长至少要是计算时间的这么多倍，才算跟得上 */
private const val COMFORTABLE_SPEED = 1.6
private const val SLOW_WINDOWS_BEFORE_STEP = 2
private const val MAX_RELIEF = 2
private const val WARM_BUDGET_PERCENT = 50

/**
 * 自动档的决策：机型推荐是起点，再按省电模式、温度和实测速度调整
 * 其余档位照用户选的参数执行，不替用户改
 */
internal class KaraokeAutoTuner {
    private var relief = 0
    private var slowWindows = 0

    /** 参数已经调到最省，仍然跟不上 */
    var exhausted = false
        private set

    /** 换模型或重新开启后，之前测到的速度不再适用 */
    fun reset() {
        relief = 0
        slowWindows = 0
        exhausted = false
    }

    /** 记录一个窗口的实测速度；返回 true 表示需要重新计算参数 */
    fun onWindow(audioSeconds: Double, computeSeconds: Double): Boolean {
        if (computeSeconds <= 0.0) return false
        if (audioSeconds / computeSeconds >= COMFORTABLE_SPEED) {
            slowWindows = 0
            return false
        }
        slowWindows++
        if (slowWindows < SLOW_WINDOWS_BEFORE_STEP || exhausted) return false
        slowWindows = 0
        if (relief < MAX_RELIEF) relief++ else exhausted = true
        return true
    }

    fun resolve(
        settings: KaraokeSettings,
        advice: KaraokeDeviceAdvice,
        condition: KaraokePowerCondition
    ): KaraokeTuning {
        if (settings.performanceMode != KaraokePerformanceMode.AUTO) {
            return advice.tuningFor(settings.performanceMode, settings.customTuning)
        }
        var tuning = if (condition.powerSave || condition.warm) advice.efficient else advice.balanced
        if (condition.warm) tuning = tuning.copy(cpuBudgetPercent = minOf(tuning.cpuBudgetPercent, WARM_BUDGET_PERCENT))
        return relieve(tuning, advice.maxThreads)
    }

    // 跟不上时先加线程，再降重叠比例；不再设占用上限，否则越限越慢
    private fun relieve(tuning: KaraokeTuning, maxThreads: Int): KaraokeTuning = when (relief) {
        0 -> tuning
        1 -> tuning.copy(threads = (tuning.threads + 1).coerceAtMost(maxThreads), cpuBudgetPercent = 100)
        else -> tuning.copy(threads = maxThreads, overlapPercent = KARAOKE_OVERLAP_PERCENT_MIN, cpuBudgetPercent = 100)
    }
}
