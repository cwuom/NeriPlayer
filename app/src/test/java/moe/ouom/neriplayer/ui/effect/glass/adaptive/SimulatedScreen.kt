package moe.ouom.neriplayer.ui.effect.glass.adaptive

import kotlin.math.ceil
import kotlin.math.max

internal data class Frame(val vsyncNanos: Long, val gpuNanos: Long, val refreshRateHz: Float)

/**
 * 按真机的规律生成逐帧数据：GPU 一次只画一帧，后面的排队，排队时间也算在上报的用时里；
 * 排到两帧时界面停下来等，下一帧就落到更晚的刷新周期上
 */
internal class SimulatedScreen {
    private var nowMs = 5_000.0

    fun pause(seconds: Float) {
        nowMs += seconds * 1000
    }

    fun scroll(
        hz: Float, seconds: Float, gpuMs: Float, mainMs: Float = 3f, everyNthRefresh: Int = 1
    ): List<Frame> = scroll(hz, seconds, mainMs, everyNthRefresh) { gpuMs }

    fun scroll(
        hz: Float, seconds: Float, mainMs: Float = 3f, everyNthRefresh: Int = 1, gpuMs: (frame: Int) -> Float
    ): List<Frame> {
        val refreshMs = 1000.0 / hz
        val start = nowMs
        val frames = mutableListOf<Frame>()
        var vsync = start
        var gpuFreeAt = start
        var previousDone = start
        while (vsync < start + seconds * 1000) {
            val submitted = vsync + mainMs
            val done = max(submitted, gpuFreeAt) + gpuMs(frames.size)
            frames += Frame((vsync * 1e6).toLong(), ((done - submitted) * 1e6).toLong(), hz)
            val nextWanted = vsync + refreshMs * everyNthRefresh
            val nextPossible = max(submitted, previousDone)
            val refreshesAway = ceil((max(nextWanted, nextPossible) - vsync) / refreshMs - 1e-6)
            previousDone = done
            gpuFreeAt = done
            vsync += refreshesAway * refreshMs
        }
        nowMs = vsync
        return frames
    }
}
