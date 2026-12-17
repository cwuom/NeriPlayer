package moe.ouom.neriplayer.core.player.karaoke.engine

/**
 * 把逐窗口的分离结果拼成连续的人声流
 *
 * 窗口每次前进 hopFrames，相邻窗口重叠的 fadeFrames 做线性交叉淡化，与训练侧整曲推理的拼法一致
 * 流的结尾不足一个窗口时补零推理，只取有效部分
 * 中途换了窗口或重叠长度时，用 [continueFrom] 接上前一个拼接器留下的尾部，接缝处同样淡化
 * 所有位置都是从流起点算起的绝对帧数；本类不做同步，由持有者加锁
 */
internal class VocalStreamAssembler(
    val windowFrames: Int,
    val hopFrames: Int,
    origin: Long
) {
    val fadeFrames: Int = windowFrames - hopFrames

    /** 人声已经定稿到这里（不含） */
    var frontier: Long = origin
        private set

    var finished: Boolean = false
        private set

    private var tail = FloatArray(fadeFrames * MODEL_CHANNELS)
    private var tailFrames = 0

    init {
        require(hopFrames in (windowFrames + 1) / 2..windowFrames) { "hop must be between half a window and a window" }
    }

    sealed interface Step {
        /** 输入还不够一个窗口 */
        data object Wait : Step

        /** 整个流都已经处理完 */
        data object Done : Step

        /** 流恰好结束在上一个窗口的末尾，保留的尾部可以直接输出 */
        data object FlushTail : Step

        /** 推理 [start, start + windowFrames)，其中只有前 validFrames 帧是真实音频 */
        data class Run(val start: Long, val validFrames: Int, val last: Boolean) : Step
    }

    fun next(availableEnd: Long, ended: Boolean): Step {
        if (finished) return Step.Done
        val remaining = availableEnd - frontier
        if (remaining >= windowFrames) return Step.Run(frontier, windowFrames, last = false)
        if (!ended) return Step.Wait
        if (remaining <= 0L) {
            finished = true
            return Step.Done
        }
        if (tailFrames > 0 && remaining == tailFrames.toLong()) return Step.FlushTail
        return Step.Run(frontier, remaining.toInt(), last = true)
    }

    /**
     * 接收 [Step.Run] 对应窗口的分离结果（会被原地修改），通过 emit 交出新定稿的帧
     * emit 的参数依次是数据、起始帧偏移、帧数，数据是立体声交错存放
     */
    fun stitch(output: FloatArray, step: Step.Run, emit: (FloatArray, Int, Int) -> Unit) {
        check(!finished && step.start == frontier) { "window does not continue the stream" }
        crossfadeHead(output, minOf(tailFrames, hopFrames, step.validFrames))
        if (step.last) {
            emit(output, 0, step.validFrames)
            frontier += step.validFrames
            tailFrames = 0
            finished = true
            return
        }
        emit(output, 0, hopFrames)
        val tailSamples = fadeFrames * MODEL_CHANNELS
        if (tail.size != tailSamples) tail = FloatArray(tailSamples)
        System.arraycopy(output, hopFrames * MODEL_CHANNELS, tail, 0, tailSamples)
        tailFrames = fadeFrames
        frontier += hopFrames
    }

    fun flushTail(emit: (FloatArray, Int, Int) -> Unit) {
        check(!finished && tailFrames > 0) { "no tail to flush" }
        emit(tail, 0, tailFrames)
        frontier += tailFrames
        tailFrames = 0
        finished = true
    }

    /** 从 previous 停下的位置接着拼，它留下的尾部与这里的第一个窗口淡化；只能在处理任何窗口之前调用 */
    fun continueFrom(previous: VocalStreamAssembler) {
        check(tailFrames == 0 && previous.frontier == frontier) { "assemblers do not meet" }
        tail = previous.tail
        tailFrames = previous.tailFrames
    }

    private fun crossfadeHead(output: FloatArray, frames: Int) {
        val divisor = (frames + 1).toFloat()
        for (frame in 0 until frames) {
            val rising = (frame + 1) / divisor
            val falling = 1f - rising
            val index = frame * MODEL_CHANNELS
            output[index] = output[index] * rising + tail[index] * falling
            output[index + 1] = output[index + 1] * rising + tail[index + 1] * falling
        }
    }
}
