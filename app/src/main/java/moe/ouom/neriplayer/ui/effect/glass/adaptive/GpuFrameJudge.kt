package moe.ouom.neriplayer.ui.effect.glass.adaptive

import kotlin.math.max
import kotlin.math.min

/** 59.94 和 60 是同一档刷新率 */
internal const val SAME_RATE_TOLERANCE_HZ = 1f

internal sealed interface GpuVerdict {
    /** GPU 长时间画不完，画面一直在掉帧 */
    data object TooSlow : GpuVerdict

    /** 满刷新率的动画也跟得上；[refreshRateHz] 是这次见过的最低刷新率，更高的还没有验证 */
    data class FastEnough(val refreshRateHz: Float) : GpuVerdict

    /** 很久没有等到能用来判断的画面，先不看了 */
    data object Unknown : GpuVerdict
}

/**
 * 从逐帧数据判断 GPU 跟不跟得上屏幕刷新
 *
 * 只看 GPU 自己的用时：主线程慢也会掉帧，但那时换更省的模糊没有用
 *
 * [provenHz] 是已经确认跟得上的刷新率，不高于它的画面不用再看
 */
internal class GpuFrameJudge(private val provenHz: Float = 0f) {
    private var lastVsyncNanos = 0L
    private var warmUpLeft = WARM_UP_FRAMES
    private var uselessFrames = 0

    private var windowFrames = 0
    private var windowLateFrames = 0
    private var lowestHz = Float.MAX_VALUE

    /** 慢窗往上加，顺畅的窗往下减，先碰到哪一头就是哪个结论 */
    private var balance = 0

    /** 看一帧，有结论时返回；每次挂监听都是新线程，所以要加锁 */
    @Synchronized
    fun onFrame(vsyncNanos: Long, gpuNanos: Long, refreshRateHz: Float): GpuVerdict? {
        val spacingNanos = vsyncNanos - lastVsyncNanos
        lastVsyncNanos = vsyncNanos
        val late = if (isWarmedUp(spacingNanos)) isGpuLate(spacingNanos, gpuNanos, refreshRateHz) else null
        return if (late == null) skipFrame() else countFrame(late, refreshRateHz)
    }

    /** 刚回前台、动画刚开始时 GPU 还没升频，头几帧慢不算数 */
    private fun isWarmedUp(spacingNanos: Long): Boolean {
        if (spacingNanos !in 1..ANIMATION_BREAK_NANOS) {
            warmUpLeft = WARM_UP_FRAMES
        } else if (warmUpLeft > 0) {
            warmUpLeft--
        }
        return warmUpLeft == 0
    }

    /** 这一帧的 GPU 有没有来不及；说明不了问题的帧返回空 */
    private fun isGpuLate(spacingNanos: Long, gpuNanos: Long, refreshRateHz: Float): Boolean? {
        // 有些机器拿不到 GPU 用时，报 0 或负数
        if (gpuNanos <= 0L || !(refreshRateHz > provenHz + SAME_RATE_TOLERANCE_HZ)) return null
        val refreshNanos = NANOS_PER_SECOND / refreshRateHz
        // 播放条这类动画自己只画 60 帧，GPU 会趁空闲降频慢慢画；几乎没歇着才算来不及
        if (gpuNanos > max(refreshNanos, spacingNanos * BUSY_GPU_SHARE)) return true
        val fullRate = spacingNanos < refreshNanos * FULL_RATE_SPACING
        return if (fullRate) false else null
    }

    private fun skipFrame(): GpuVerdict? {
        if (++uselessFrames < GIVE_UP_FRAMES) return null
        uselessFrames = 0
        return GpuVerdict.Unknown
    }

    private fun countFrame(late: Boolean, refreshRateHz: Float): GpuVerdict? {
        uselessFrames = 0
        lowestHz = min(lowestHz, refreshRateHz)
        windowFrames++
        if (late) windowLateFrames++
        return if (windowFrames < WINDOW_FRAMES) null else closeWindow()
    }

    private fun closeWindow(): GpuVerdict? {
        balance += if (windowLateFrames >= SLOW_WINDOW_LATE_FRAMES) SLOW_WINDOW_WEIGHT else -1
        windowFrames = 0
        windowLateFrames = 0
        return when {
            balance >= TOO_SLOW_BALANCE -> GpuVerdict.TooSlow
            balance <= -FAST_ENOUGH_WINDOWS -> GpuVerdict.FastEnough(lowestHz)
            else -> null
        }
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000f

        /** 两帧隔得比这久就是上一段动画已经结束 */
        const val ANIMATION_BREAK_NANOS = 100_000_000L

        /** GPU 升频和首次上传贴图大约要这么多帧 */
        const val WARM_UP_FRAMES = 10

        /** 120 Hz 下半秒，60 Hz 下一秒；偶发的一次卡顿最多毁掉一窗 */
        const val WINDOW_FRAMES = 60

        /** 三分之一的帧来不及时，每秒少掉的帧已经一眼能看出来 */
        const val SLOW_WINDOW_LATE_FRAMES = WINDOW_FRAMES / 3

        /** 慢窗算两份，所以超过三分之一的时间在掉帧就会往慢的一头走，不会一直没有结论 */
        const val SLOW_WINDOW_WEIGHT = 2

        /** 净五个慢窗：120 Hz 下连续卡 2.5 秒，60 Hz 下 5 秒 */
        const val TOO_SLOW_BALANCE = 10

        /** 净十二个顺畅的窗：120 Hz 下 6 秒，60 Hz 下 12 秒。结论会一直用到系统升级，所以要得多一些 */
        const val FAST_ENOUGH_WINDOWS = 12

        /** GPU 忙到帧间隔的九成就是在满负荷运转 */
        const val BUSY_GPU_SHARE = 0.9f

        /** 隔了不到一个半刷新周期，说明动画每个周期都要一帧 */
        const val FULL_RATE_SPACING = 1.5f

        /** 连续十秒左右的画面都没法判断 */
        const val GIVE_UP_FRAMES = 600
    }
}
