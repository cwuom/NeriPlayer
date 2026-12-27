package moe.ouom.neriplayer.core.player.lan.timing

/**
 * 决定输出相位什么时候记日志：换代后立即记，有数值时每 10 秒一次，缺数值时先每 2 秒重试
 *
 * 崩溃报告只带最近几百行日志，一直拿不到数值的设备不能靠重试把它们冲掉，所以重试几次后也降到每 10 秒
 */
internal class LanOutputPhaseLogGate {
    private var loggedGeneration: Long? = null
    private var nextLogMs = 0L
    private var misses = 0

    fun due(generation: Long, nowMs: Long, hasValue: Boolean): Boolean {
        if (loggedGeneration != generation) misses = 0
        else if (nowMs < nextLogMs) return false
        loggedGeneration = generation
        misses = if (hasValue) 0 else misses + 1
        nextLogMs = nowMs + if (misses in 1..QUICK_RETRIES) RETRY_INTERVAL_MS else INTERVAL_MS
        return true
    }

    private companion object {
        const val INTERVAL_MS = 10_000L
        const val RETRY_INTERVAL_MS = 2_000L
        const val QUICK_RETRIES = 5
    }
}
