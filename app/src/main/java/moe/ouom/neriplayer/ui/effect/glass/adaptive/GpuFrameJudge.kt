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

    /** 很久没有等到能用来判断的画面，先不看了，等画面又动起来再看 */
    data object Unknown : GpuVerdict

    /** 这台机器不报 GPU 用时，等多久也看不出来 */
    data object NotReported : GpuVerdict
}

/**
 * 从逐帧数据判断 GPU 跟不跟得上屏幕刷新
 *
 * 只看 GPU 自己的用时：主线程慢也会掉帧，但那时换更省的模糊没有用
 *
 * 播放条这类动画自己只画 60 帧，屏幕是 120 Hz 时 GPU 会趁空闲降频慢慢画，偶尔还有一帧拖得更久。
 * 这种画面说明不了 GPU 有多快，只挑里面慢的那几帧来数，放着歌几个小时总能凑够。
 * 所以先把连着的十帧放在一起看，大半都说明得了问题才算数，算数就连快的慢的一起算。
 * 慢帧后面隔得开、又算不上来不及的那几帧，既不能证明慢，也不能拿来证明快
 *
 * [provenHz] 是已经确认跟得上的刷新率，不高于它的画面不用再看
 */
internal class GpuFrameJudge(private val provenHz: Float = 0f) {
    private var lastVsyncNanos = 0L
    private var warmUpLeft = WARM_UP_FRAMES
    private var uselessFrames = 0
    private var gpuTimeSeen = false

    /** 正在凑的十帧；[groupTellingFrames] 是来不及的，加上按满刷新率画也来得及的 */
    private var groupFrames = 0
    private var groupLateFrames = 0
    private var groupTellingFrames = 0
    private var groupLowestHz = Float.MAX_VALUE

    private var windowFrames = 0
    private var windowLateFrames = 0
    private var windowTellingFrames = 0
    private var lowestHz = Float.MAX_VALUE

    /** 慢窗往上加，顺畅的窗往下减，先碰到哪一头就是哪个结论 */
    private var balance = 0

    /** 看一帧，有结论时返回；每次挂监听都是新线程，所以要加锁 */
    @Synchronized
    fun onFrame(vsyncNanos: Long, gpuNanos: Long, refreshRateHz: Float): GpuVerdict? {
        val spacingNanos = vsyncNanos - lastVsyncNanos
        lastVsyncNanos = vsyncNanos
        // 有些机器拿不到 GPU 用时，报 0 或负数
        if (gpuNanos > 0L) gpuTimeSeen = true
        val usable = isWarmedUp(spacingNanos) && gpuNanos > 0L && refreshRateHz > provenHz + SAME_RATE_TOLERANCE_HZ
        if (!usable) return skipFrames(1)
        addToGroup(spacingNanos, gpuNanos, refreshRateHz)
        return if (groupFrames < GROUP_FRAMES) null else closeGroup()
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

    private fun addToGroup(spacingNanos: Long, gpuNanos: Long, refreshRateHz: Float) {
        val refreshNanos = NANOS_PER_SECOND / refreshRateHz
        val fullRate = spacingNanos < refreshNanos * FULL_RATE_SPACING
        // 用时里算上了排队。比这一帧能用的时间还长，说明下一帧开始画时它还没画完，越积越多
        val limitNanos = if (fullRate) max(refreshNanos, spacingNanos.toFloat()) else spacingNanos * QUEUED_GPU_SHARE
        val late = gpuNanos > limitNanos
        groupFrames++
        if (late) groupLateFrames++
        if (late || fullRate) groupTellingFrames++
        groupLowestHz = min(groupLowestHz, refreshRateHz)
    }

    private fun closeGroup(): GpuVerdict? {
        val telling = groupTellingFrames >= TELLING_GROUP_FRAMES
        if (telling) {
            uselessFrames = 0
            windowFrames += groupFrames
            windowLateFrames += groupLateFrames
            windowTellingFrames += groupTellingFrames
            lowestHz = min(lowestHz, groupLowestHz)
        }
        groupFrames = 0
        groupLateFrames = 0
        groupTellingFrames = 0
        groupLowestHz = Float.MAX_VALUE
        return when {
            !telling -> skipFrames(GROUP_FRAMES)
            windowFrames < WINDOW_FRAMES -> null
            else -> closeWindow()
        }
    }

    private fun skipFrames(count: Int): GpuVerdict? {
        uselessFrames += count
        if (uselessFrames < GIVE_UP_FRAMES) return null
        uselessFrames = 0
        // 隔这么久才零星出现几帧慢的，和之后的凑成一窗没有意义
        startWindow()
        return if (gpuTimeSeen) GpuVerdict.Unknown else GpuVerdict.NotReported
    }

    private fun closeWindow(): GpuVerdict? {
        balance += windowWeight()
        startWindow()
        return when {
            balance >= TOO_SLOW_BALANCE -> GpuVerdict.TooSlow
            balance <= -FAST_ENOUGH_WINDOWS -> GpuVerdict.FastEnough(lowestHz)
            else -> null
        }
    }

    /** 顺畅要有足够多按满刷新率画也来得及的帧，凑不够就不表态 */
    private fun windowWeight(): Int = when {
        windowLateFrames * SLOW_WINDOW_LATE_PART >= windowTellingFrames -> SLOW_WINDOW_WEIGHT
        windowTellingFrames - windowLateFrames >= SMOOTH_WINDOW_FRAMES -> -1
        else -> 0
    }

    private fun startWindow() {
        windowFrames = 0
        windowLateFrames = 0
        windowTellingFrames = 0
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000f

        /** 两帧隔得比这久就是上一段动画已经结束 */
        const val ANIMATION_BREAK_NANOS = 100_000_000L

        /** GPU 升频和首次上传贴图大约要这么多帧 */
        const val WARM_UP_FRAMES = 10

        /** 真跟不上时排队越来越长，十帧里至少五帧来不及；空闲多的动画偶尔才有一帧 */
        const val GROUP_FRAMES = 10
        const val TELLING_GROUP_FRAMES = 5

        /** 120 Hz 下半秒，60 Hz 下一秒；偶发的一次卡顿最多毁掉一窗 */
        const val WINDOW_FRAMES = 60

        /** 三分之一的帧来不及时，每秒少掉的帧已经一眼能看出来 */
        const val SLOW_WINDOW_LATE_PART = 3
        const val SMOOTH_WINDOW_FRAMES = WINDOW_FRAMES * 2 / 3

        /** 慢窗算两份，所以超过三分之一的时间在掉帧就会往慢的一头走，不会一直没有结论 */
        const val SLOW_WINDOW_WEIGHT = 2

        /** 净五个慢窗：120 Hz 下连续卡 2.5 秒，60 Hz 下 5 秒 */
        const val TOO_SLOW_BALANCE = 10

        /** 净十二个顺畅的窗：120 Hz 下 6 秒，60 Hz 下 12 秒。结论会一直用到系统升级，所以要得多一些 */
        const val FAST_ENOUGH_WINDOWS = 12

        /** 隔得开的帧，GPU 降频后贴着间隔画完很平常；真的在排队时会超出一截 */
        const val QUEUED_GPU_SHARE = 1.1f

        /** 隔了不到一个半刷新周期，说明动画每个周期都要一帧 */
        const val FULL_RATE_SPACING = 1.5f

        /** 连续十秒左右的画面都没法判断 */
        const val GIVE_UP_FRAMES = 600
    }
}
