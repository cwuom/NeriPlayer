package moe.ouom.neriplayer.ui.playback.visual.mod

/**
 * 盯着模组效果运行时的真实帧间隔
 *
 * 着色器在 GPU 上跑，没法直接量它自己花了多久，但它一旦画不完，整个界面的帧回调就会跟着变疏。
 * 先降低效果的分辨率，再降到一半帧率，连续超过 [patience] 段时间仍然明显掉帧就停掉它。
 * 切歌、开关面板造成的短暂卡顿只占一小段，不会触发
 */
internal class ModFrameGuard(private val patience: Int) {
    enum class Verdict { Running, Smooth, SlowDown, Stop }

    private var previousNanos = 0L
    private var spentNanos = 0L
    private var slowNanos = 0L
    private var slowWindows = 0

    fun onFrame(frameNanos: Long): Verdict {
        val gap = if (previousNanos == 0L) 0L else frameNanos - previousNanos
        previousNanos = frameNanos
        spentNanos += gap
        if (gap > SLOW_FRAME_NANOS) slowNanos += gap
        if (spentNanos < WINDOW_NANOS) return Verdict.Running
        val slow = slowNanos * 2 > spentNanos
        spentNanos = 0L
        slowNanos = 0L
        slowWindows = if (slow) slowWindows + 1 else 0
        return when {
            !slow -> Verdict.Smooth
            slowWindows > patience -> Verdict.Stop
            else -> Verdict.SlowDown
        }
    }

    private companion object {
        const val WINDOW_NANOS = 1_500_000_000L

        /** 60 Hz 下两帧是 33 ms，留一点误差 */
        const val SLOW_FRAME_NANOS = 28_000_000L
    }
}
