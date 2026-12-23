package moe.ouom.neriplayer.core.player.karaoke.sink

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeMixTarget
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokePcmFormat
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStream
import java.nio.ByteBuffer

/** 播放线程需要的外部能力，测试里可以替换 */
@UnstableApi
internal interface KaraokeSinkHost {
    fun snapshot(): KaraokeRuntimeSnapshot
    fun holdTimeoutMs(): Long
    fun elapsedRealtimeMs(): Long
    fun attach(stream: KaraokeStream)
    fun detach(stream: KaraokeStream)
    fun wake()

    /** 装不下这个模型要用的音频缓冲 */
    fun onMemoryShort(model: KaraokeModelSpec)

    /** 当前音频格式能否做人声分离，用来在界面上说明原因 */
    fun onFormatSupport(supported: Boolean)
}

private class PendingConfigure(val format: Format, val bufferSize: Int, val outputChannels: IntArray?)

/**
 * 卡拉 OK 处理级，排在音效和输出之前
 *
 * 关闭时原样转交数据，没有任何额外延迟。开启后先把解码出的 PCM 存进 [KaraokeStream]，
 * 再把混好的数据按原来的时间戳交给下游，下游看到的仍然是一条连续的流
 *
 * 数据不止在 handleBuffer 里往下游送：解码器暂时没有新数据时播放器不会调用它，
 * 这里缓冲的音频仍要继续播放，所以查询进度和状态时也会顺带送一次
 */
@UnstableApi
internal class KaraokeAudioSink(
    delegate: AudioSink,
    private val host: KaraokeSinkHost
) : ForwardingAudioSink(delegate) {
    private var format: KaraokePcmFormat? = null
    private var stream: KaraokeStream? = null
    private var workerAttached = false
    private var passthroughInput: ByteBuffer? = null
    private var pendingOutput: ByteBuffer? = null
    private var pendingTimeUs = 0L
    private var forwardedInFormat = false
    private var endRequested = false
    private var endForwarded = false
    private var pendingConfigure: PendingConfigure? = null
    private var deferredError: Exception? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val current = stream
        if (current != null && (current.hasBufferedInput || pendingOutput != null)) {
            // 格式中途变化：旧格式缓冲的音频要先放完，新配置等它放完再交给下游
            current.markEnded()
            pendingConfigure = PendingConfigure(inputFormat, specifiedBufferSize, outputChannels)
            return
        }
        pendingConfigure = null
        applyConfigure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        rethrowDeferred()
        if (passthroughInput === buffer) return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (endRequested && !finishEndedStream()) return false
        val current = stream ?: engage(host.snapshot())
            ?: return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        pump(current)
        if (pendingConfigure != null) {
            if (!readyToEnd(current)) return false
            finishPendingConfigure()
            return handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (!keepUsing(current, host.snapshot())) {
            // 已经关闭：不再接收新数据，等缓冲放完再直接转交
            if (current.hasBufferedInput || pendingOutput != null) return false
            releaseStream()
            return handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (current.offer(buffer, presentationTimeUs)) pump(current)
        return !buffer.hasRemaining()
    }

    override fun playToEndOfStream() {
        rethrowDeferred()
        val current = stream
        if (current == null) {
            super.playToEndOfStream()
            return
        }
        if (!endRequested) {
            endRequested = true
            current.markEnded()
        }
        pump(current)
        // 下游一次不一定能收尾，播放器每次通知都要转达，直到下游真正放完
        endForwarded = false
        forwardEndIfDrained(current)
    }

    override fun isEnded(): Boolean {
        pumpQuietly()
        return if (endRequested && !endForwarded) false else super.isEnded()
    }

    override fun hasPendingData(): Boolean {
        pumpQuietly()
        return stream?.hasBufferedInput == true || pendingOutput != null || super.hasPendingData()
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        pumpQuietly()
        return super.getCurrentPositionUs(sourceEnded)
    }

    override fun flush() {
        clearTransient()
        val current = stream
        val pending = pendingConfigure
        pendingConfigure = null
        if (pending != null) {
            releaseStream()
            try {
                applyConfigure(pending.format, pending.bufferSize, pending.outputChannels)
            } catch (error: AudioSink.ConfigurationException) {
                deferredError = error
            }
        } else if (current != null) {
            if (keepUsing(current, host.snapshot())) current.flush(holdForVocals = true) else releaseStream()
        }
        super.flush()
    }

    override fun reset() {
        clearTransient()
        pendingConfigure = null
        releaseStream()
        super.reset()
    }

    override fun release() {
        clearTransient()
        pendingConfigure = null
        releaseStream()
        super.release()
    }

    private fun applyConfigure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        releaseStream()
        passthroughInput = null
        forwardedInFormat = false
        format = KaraokePcmFormat.from(inputFormat)
        host.onFormatSupport(format != null)
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    private fun engage(state: KaraokeRuntimeSnapshot): KaraokeStream? {
        val pcm = format ?: return null
        if (!state.mixEnabled) return null
        val created = createStream(pcm, state) ?: return null
        // 这一段还没有任何声音播出时，等第一段分离结果再开始，避免开头漏出一小段人声
        if (!forwardedInFormat) created.flush(holdForVocals = true)
        stream = created
        return created
    }

    // 播放线程上内存不足会带走整个应用；缓冲申请不到就照原样播放，由界面说明原因
    private fun createStream(pcm: KaraokePcmFormat, state: KaraokeRuntimeSnapshot): KaraokeStream? {
        val model = state.model.takeIf { state.separates }
        return try {
            KaraokeStream(
                format = pcm,
                windowFrames = model?.layout?.at(pcm.modelSampleRate)?.windowFrames ?: 0,
                lookaheadFrames = if (state.separates) state.tuning.lookaheadSeconds * pcm.sampleRate else 0,
                onWorkChanged = host::wake
            )
        } catch (_: OutOfMemoryError) {
            model?.let(host::onMemoryShort)
            null
        }
    }

    // 调不大就继续用现有的缓冲，已经分离好的人声不受影响
    private fun fitLookahead(current: KaraokeStream, state: KaraokeRuntimeSnapshot) {
        try {
            current.setLookahead(state.tuning.lookaheadSeconds * current.format.sampleRate)
        } catch (_: OutOfMemoryError) {
            state.model?.let(host::onMemoryShort)
        }
    }

    // 提前处理的时长可以原地调整；换模型由推理线程处理，声音都不受影响
    private fun keepUsing(current: KaraokeStream, state: KaraokeRuntimeSnapshot): Boolean {
        if (state.separates) {
            fitLookahead(current, state)
            if (!workerAttached) {
                host.attach(current)
                workerAttached = true
            }
        } else {
            detachWorker(current)
        }
        return state.mixEnabled || current.needsUniformFade
    }

    // 下游未完全接收的原始缓冲必须原样重交，所以开关只能在缓冲边界生效
    private fun passThrough(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        passthroughInput = if (handled) null else buffer
        forwardedInFormat = true
        return handled
    }

    private fun pump(current: KaraokeStream) {
        while (current.hasBufferedInput) {
            // 解码器交出最后一块数据后，切换分轨只能由排空路径接入工作线程
            val state = host.snapshot()
            if (workerAttached != state.separates) keepUsing(current, state)
            val output = pendingOutput ?: nextOutput(current, state) ?: return
            if (!super.handleBuffer(output, pendingTimeUs, 1)) return
            pendingOutput = null
            current.commitOutput()
            forwardedInFormat = true
        }
    }

    private fun nextOutput(current: KaraokeStream, state: KaraokeRuntimeSnapshot): ByteBuffer? {
        val gains = state.mixGains
        val target = KaraokeMixTarget(!gains.isUnity, gains, host.holdTimeoutMs())
        val output = current.nextOutput(target, host.elapsedRealtimeMs()) ?: return null
        pendingOutput = output
        pendingTimeUs = current.outputTimeUs
        return output
    }

    // 这些调用点不允许抛出写入异常，先记下来，等下一次 handleBuffer 再抛给播放器
    private fun pumpQuietly() {
        val current = stream ?: return
        if (deferredError != null) return
        try {
            pump(current)
            forwardEndIfDrained(current)
        } catch (error: AudioSink.InitializationException) {
            deferredError = error
        } catch (error: AudioSink.WriteException) {
            deferredError = error
        }
    }

    // 流结束后又来了新数据（下一段音频没有经过 flush）：先把上一段放完再接新的
    private fun finishEndedStream(): Boolean {
        stream?.let { ending ->
            pump(ending)
            forwardEndIfDrained(ending)
            if (!endForwarded) return false
            if (pendingConfigure == null) releaseStream() else finishPendingConfigure()
        }
        endRequested = false
        endForwarded = false
        forwardedInFormat = false
        return true
    }

    // 播放器通知“流结束”时缓冲可能还没放完，放完后要由这里补上对下游的通知
    private fun forwardEndIfDrained(current: KaraokeStream) {
        if (endForwarded || !endRequested || !readyToEnd(current)) return
        endForwarded = true
        super.playToEndOfStream()
    }

    private fun readyToEnd(current: KaraokeStream): Boolean =
        pendingOutput == null && current.isDrained

    private fun finishPendingConfigure() {
        val pending = pendingConfigure ?: return
        pendingConfigure = null
        try {
            applyConfigure(pending.format, pending.bufferSize, pending.outputChannels)
        } catch (error: AudioSink.ConfigurationException) {
            // 这里不在 configure 的调用栈里，换成播放器能当作播放错误处理的异常
            throw IllegalStateException("audio output rejected the new format", error)
        }
    }

    private fun rethrowDeferred() {
        val error = deferredError ?: return
        deferredError = null
        when (error) {
            is AudioSink.InitializationException -> throw error
            is AudioSink.WriteException -> throw error
            else -> throw IllegalStateException("audio output rejected the new format", error)
        }
    }

    private fun clearTransient() {
        passthroughInput = null
        pendingOutput = null
        forwardedInFormat = false
        endRequested = false
        endForwarded = false
        deferredError = null
    }

    private fun detachWorker(current: KaraokeStream) {
        if (!workerAttached) return
        host.detach(current)
        current.setSeparating(false)
        workerAttached = false
    }

    private fun releaseStream() {
        stream?.let(::detachWorker)
        stream = null
        pendingOutput = null
    }
}
