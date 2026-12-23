package moe.ouom.neriplayer.core.player.audio.chain

import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.audio.output.PcmTransformSink
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import java.nio.ByteBuffer

private const val MAX_CHANNELS = 8

/** 一个核心的三成都给了效果链，连续这么多秒就关掉 */
private const val OVERLOAD_PERCENT = 30f
private const val OVERLOAD_SECONDS = 5
private const val NANOS_PER_PERCENT = 1.0e7

/**
 * 模组的效果链，接在去人声之后、应用自己的音效之前
 *
 * 没有计划时这里什么都不建，声音原样通过。所有状态都只归播放线程；
 * 从别处来的只有 [AudioChainLink.plan] 和后台建好的链
 */
@UnstableApi
internal class AudioChainSink(
    delegate: AudioSink,
    private val link: AudioChainLink,
    private val usbNativeOutputActive: () -> Boolean,
    private val usbNativeAllowed: () -> Boolean = { AudioEffectsRuntimeState.current().usbNativeAllowed },
    private val native: AudioChainNative = AudioChainNativeBridge,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val createBuilder: () -> AudioChainBuilder = { AudioChainBuilder(native) },
    allocateDirect: (Int) -> ByteBuffer = ByteBuffer::allocateDirect
) : PcmTransformSink(delegate, allocateDirect) {
    private var format: PcmFormat? = null
    private var compressed = false
    private var engine = 0L
    private var builder: AudioChainBuilder? = null

    /** 前面还没有出过声，效果可以直接就位；否则要从原来的声音过渡过去 */
    private var fresh = true

    /** 引擎里现在装着的，空表示原来的声音 */
    private var installed: InstalledChain? = null

    /** 已经建好，等上一次过渡结束再装 */
    private var waiting: BuiltChain? = null

    /** 这样的计划在现在的格式下用不了，换了计划或格式才再试 */
    private var failed: AudioChainPlan? = null
    private var failure = AudioChainReason.UNAVAILABLE
    private var measuredFrames = 0L
    private var heavySeconds = 0
    private val stats = LongArray(AUDIO_CHAIN_STATS_LENGTH)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        clearPending()
        val previous = format
        val next = PcmFormat.from(inputFormat, MAX_CHANNELS)
        format = next
        compressed = inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW
        if (next != previous) adoptFormat(previous, next)
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun flush() {
        clearPending()
        fresh = true
        if (engine != 0L) native.reset(engine)
        super.flush()
    }

    override fun reset() {
        clearPending()
        fresh = true
        releaseEngine()
        super.reset()
    }

    override fun release() {
        clearPending()
        releaseEngine()
        super.release()
    }

    override fun processIntoPending(buffer: ByteBuffer): Boolean {
        val plan = link.plan
        val processed = if (plan == null && engine == 0L) {
            failed = null
            dropWaiting()
            releaseBuffers()
            false
        } else {
            val blocked = blockedReason()
            // 换到不能处理的输出时立刻停，不在那边播放上一个输出的尾音
            if (blocked != null) releaseEngine()
            val done = blocked == null && runEngine(plan, buffer)
            if (plan != null) link.report(blocked ?: failure.takeIf { hasFailed(plan) }, clock(), installed)
            done
        }
        fresh = false
        return processed
    }

    override fun renderPcm(input: ByteBuffer, output: ByteBuffer, size: Int): Int =
        native.process(engine, input, input.position(), output, 0, size)

    private fun blockedReason(): AudioChainReason? = when {
        format == null -> if (compressed) AudioChainReason.OFFLOAD else AudioChainReason.FORMAT
        usbNativeOutputActive() && !usbNativeAllowed() -> AudioChainReason.USB
        else -> null
    }

    private fun runEngine(plan: AudioChainPlan?, buffer: ByteBuffer): Boolean {
        val pcm = format ?: return false
        val wanted = plan?.takeUnless(::hasFailed)
        // 没有新的链要换上，还在后台的那一份就没人要了
        if (wanted == null || wanted === installed?.plan) dropWaiting()
        if (buffer.remaining() < pcm.frameBytes) return false
        if (engine == 0L && (wanted == null || !start(wanted, pcm))) return false
        if (wanted !== installed?.plan) follow(wanted, pcm)
        val status = render(buffer, pcm.frameBytes)
        if (status < 0) {
            giveUp(plan, AudioChainReason.UNAVAILABLE)
            releaseEngine()
            return false
        }
        if (status and AUDIO_CHAIN_STATUS_RETIRED != 0) background().free(native.takeRetired(engine))
        measure(pcm, buffer.remaining() / pcm.frameBytes)
        // 已经淡回原来的声音，整套东西都可以放下；手里这一块仍然是处理好的
        if (installed == null && status and AUDIO_CHAIN_STATUS_IDLE != 0) dropEngine()
        return true
    }

    private fun start(plan: AudioChainPlan, pcm: PcmFormat): Boolean {
        val built = if (fresh) background().build(plan, pcm) else background().poll(plan, pcm) ?: return false
        background().forget()
        if (built.program == 0L) {
            giveUp(plan, if (native.available) AudioChainReason.OVERLOAD else AudioChainReason.UNAVAILABLE)
            return false
        }
        engine = native.create()
        if (engine == 0L || !native.configure(engine, pcm.sampleRate, pcm.channelCount, pcm.encoding)) {
            background().free(built.program)
            giveUp(plan, AudioChainReason.UNAVAILABLE)
            dropEngine()
            return false
        }
        native.install(engine, built.program, !fresh)
        installed = built.chain
        return true
    }

    /** 让引擎跟上最新的计划：只换了数字就直接送过去，换了环节就等后台建好再过渡 */
    private fun follow(plan: AudioChainPlan?, pcm: PcmFormat) {
        val current = installed
        if (plan == null) {
            if (native.install(engine, 0L, true)) installed = null
        } else if (current != null && current.plan.sameShape(plan)) {
            dropWaiting()
            tune(InstalledChain(plan, plan.only(current.used.owners)))
        } else {
            // 收回权限的模组马上停，不等新的链建好
            if (current != null) current.used.silencedExcept(plan.owners)?.let { tune(InstalledChain(current.plan, it)) }
            replace(plan, pcm)
        }
    }

    private fun tune(next: InstalledChain) {
        if (native.setParams(engine, next.used.layout)) installed = next
    }

    private fun replace(plan: AudioChainPlan, pcm: PcmFormat) {
        if (waiting?.chain?.plan?.sameShape(plan) == false) dropWaiting()
        val built = waiting ?: background().poll(plan, pcm) ?: return
        waiting = built
        if (built.program == 0L) {
            giveUp(plan, AudioChainReason.OVERLOAD)
        } else if (!native.install(engine, built.program, true)) {
            return
        } else {
            installed = built.chain
        }
        waiting = null
        background().forget()
    }

    private fun measure(pcm: PcmFormat, frames: Int) {
        measuredFrames += frames
        if (measuredFrames < pcm.sampleRate) return
        measuredFrames = 0
        native.readStats(engine, stats)
        if (stats[0] <= 0L) return
        val percent = (stats[1].toDouble() * pcm.sampleRate / stats[0] / NANOS_PER_PERCENT).toFloat()
        link.measure(percent, stats[2] / 100f)
        heavySeconds = if (percent > OVERLOAD_PERCENT) heavySeconds + 1 else 0
        // 正在淡出时已经没有装着的计划，不能把刚记下的那一次抹掉
        if (heavySeconds >= OVERLOAD_SECONDS) installed?.let { giveUp(it.plan, AudioChainReason.OVERLOAD) }
    }

    // 采样率和声道没变时链和尾音都留着，无缝切歌听不出接缝；变了就在新格式下重来
    private fun adoptFormat(previous: PcmFormat?, next: PcmFormat?) {
        failed = null
        val sameStream = previous != null && next != null &&
            previous.sampleRate == next.sampleRate && previous.channelCount == next.channelCount
        if (!sameStream) fresh = true
        if (engine == 0L) return
        if (next == null || !sameStream || !native.configure(engine, next.sampleRate, next.channelCount, next.encoding)) dropEngine()
    }

    private fun hasFailed(plan: AudioChainPlan): Boolean = failed?.sameShape(plan) == true

    private fun giveUp(plan: AudioChainPlan?, reason: AudioChainReason) {
        failed = plan
        failure = reason
    }

    private fun background(): AudioChainBuilder = builder ?: createBuilder().also { builder = it }

    /** 还没装上的链都不要了，手里的和后台的都算 */
    private fun dropWaiting() {
        waiting?.let { background().free(it.program) }
        waiting = null
        builder?.forget()
    }

    private fun dropEngine() {
        dropWaiting()
        if (engine != 0L) background().release(engine)
        engine = 0L
        installed = null
        measuredFrames = 0
        heavySeconds = 0
    }

    private fun releaseEngine() {
        dropEngine()
        releaseBuffers()
    }
}
