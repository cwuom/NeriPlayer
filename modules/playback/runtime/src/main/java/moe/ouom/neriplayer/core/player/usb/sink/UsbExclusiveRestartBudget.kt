package moe.ouom.neriplayer.core.player.usb.sink

/** 软重启的次数和间隔上限：短时间内反复重启传输只会把短暂断流放大成持续爆音 */
internal class UsbExclusiveRestartBudget(
    private val maxAttempts: Int,
    private val minIntervalMs: Long,
) {
    var attempts = 0
        private set
    private var lastAttemptAtMs = 0L

    /** 预算允许时记一次尝试 */
    fun tryAcquire(nowMs: Long): Boolean {
        if (attempts >= maxAttempts || nowMs - lastAttemptAtMs < minIntervalMs) return false
        attempts += 1
        lastAttemptAtMs = nowMs
        return true
    }

    /** 传输恢复推进后不再计较之前的失败，但仍保留最短间隔 */
    fun forgiveAttempts() {
        attempts = 0
    }

    fun reset() {
        attempts = 0
        lastAttemptAtMs = 0L
    }
}
