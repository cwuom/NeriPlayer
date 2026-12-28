package moe.ouom.neriplayer.core.player.audio.chain

import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/** 要的是 [plan]，实际放进来的是 [used]：几个模组加起来太占内存时，后打开的会留在外面 */
internal class InstalledChain(val plan: AudioChainPlan, val used: AudioChainPlan) {
    val left: Set<String> = if (used === plan) emptySet() else plan.owners - used.owners
}

/** 按某份计划和格式建好的一条链；[program] 为 0 表示建不出来 */
internal class BuiltChain(val chain: InstalledChain, val sampleRate: Int, val channelCount: Int, val program: Long)

/**
 * 分配内存和清零都在后台做，播放线程只来取建好的
 *
 * 除了标明的以外，所有方法都在播放线程上调用
 */
@UnstableApi
internal class AudioChainBuilder(
    private val native: AudioChainNative,
    private val executor: Executor = Dispatchers.Default.limitedParallelism(1).asExecutor()
) {
    private class Request(val plan: AudioChainPlan, val format: PcmFormat)

    private val finished = AtomicReference<BuiltChain?>()

    /** 现在还要的那一份，只有播放线程会改。后台看到换了就知道自己那份作废了 */
    @Volatile
    private var request: Request? = null

    /** 取这份计划在这个格式下的链，还没建好时返回空并开始建 */
    fun poll(plan: AudioChainPlan, format: PcmFormat): BuiltChain? {
        val built = finished.getAndSet(null)
        if (built != null) {
            if (built.matches(plan, format)) return built
            free(built.program)
        }
        val waiting = request
        if (waiting != null && waiting.format == format && waiting.plan.sameShape(plan)) return null
        val wanted = Request(plan, format)
        request = wanted
        executor.execute { deliver(wanted) }
        return null
    }

    private fun deliver(wanted: Request) {
        if (request !== wanted) return
        // 后台串行构建时直接释放被替换的候选，排队释放会让它们一直留到整条链建完
        val result = build(wanted.plan, wanted.format, native::free)
        finished.getAndSet(result)?.let { native.freeIfAny(it.program) }
        // 建的这段时间里可能已经不要了，那边不会再来取
        if (request !== wanted) finished.getAndSet(null)?.let { native.freeIfAny(it.program) }
    }

    /** 还没开始出声时可以当场建，免得开头几块没有效果 */
    fun build(plan: AudioChainPlan, format: PcmFormat): BuiltChain = build(plan, format, ::free)

    private fun build(plan: AudioChainPlan, format: PcmFormat, discard: (Long) -> Unit): BuiltChain {
        val program = program(plan, format)
        return if (program == 0L && native.available && plan.owners.size > 1) {
            buildPart(plan, format, discard)
        } else {
            built(plan, plan, format, program)
        }
    }

    /** 一起放不下时按先后一个个加进来，放不下的留在外面，不连累别的模组 */
    private fun buildPart(plan: AudioChainPlan, format: PcmFormat, discard: (Long) -> Unit): BuiltChain {
        val kept = LinkedHashSet<String>()
        var used = plan
        var program = 0L
        for (owner in plan.owners) {
            val next = plan.only(kept + owner)
            val built = program(next, format)
            if (built == 0L) continue
            if (program != 0L) discard(program)
            kept += owner
            used = next
            program = built
        }
        return built(plan, used, format, program)
    }

    private fun program(plan: AudioChainPlan, format: PcmFormat) = native.build(plan.layout, format.sampleRate, format.channelCount)

    private fun built(plan: AudioChainPlan, used: AudioChainPlan, format: PcmFormat, program: Long) =
        BuiltChain(InstalledChain(plan, used), format.sampleRate, format.channelCount, program)

    /** 取到的链已经用上了，或者不再需要：建好没取的和正在建的都扔掉，下一次重新建 */
    fun forget() {
        if (request == null) return
        request = null
        finished.getAndSet(null)?.let { free(it.program) }
    }

    fun free(program: Long) {
        if (program != 0L) executor.execute { native.free(program) }
    }

    fun release(engine: Long) = executor.execute { native.release(engine) }

    private fun BuiltChain.matches(plan: AudioChainPlan, format: PcmFormat) =
        sampleRate == format.sampleRate && channelCount == format.channelCount && chain.plan.sameShape(plan)

    private fun AudioChainNative.freeIfAny(program: Long) {
        if (program != 0L) free(program)
    }
}
