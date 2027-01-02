package moe.ouom.neriplayer.core.player.spatial.sink

import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.engine.withFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.math.abs

private const val TAG = "SpatialAudio"
private const val STEREO = 2

/** 等摆法数据最多这么久；它很小，读不出来多半是磁盘正忙，这首就放原曲 */
private const val LOAD_WAIT_MS = 400L

/** 时间戳跳得比这还多，说明中间缺了一段，要重新对位置 */
private const val MAX_GAP_US = 200_000L

/** 谁把摆好的声音变成两只耳朵听到的，[channels] 是交给系统的声道数 */
internal enum class SpatialRoute(val channels: Int) {
    /** 交出六声道，由系统按耳机渲染 */
    SYSTEM(6),

    /** 耳机没有空间音频，应用自己渲染好 */
    APP(2)
}

/** 决定要不要用空间音频的那一侧 */
@UnstableApi
internal interface SpatialSinkHost {
    /** 现在该走哪条路，放原曲时为空；播放线程经常问，不能慢 */
    val route: SpatialRoute?

    /** 系统现在能不能把这种采样率和编码的 5.1 放进耳机 */
    fun canPlay(format: PcmFormat): Boolean

    /** 在后台读这首歌的摆法并备好渲染，没有算过的左右原样铺开；现在不能渲染时得到空 */
    fun prepare(item: MediaItem, format: PcmFormat, route: SpatialRoute): CompletableFuture<SurroundRenderer?>

    /** 系统答应了，六声道却没能打开；播放器接着会从原处重试，那时要放得出原曲 */
    fun onRefused()

    /** 开始放一首新的；[fits] 是它能不能铺开，单声道一类的一直原样放 */
    fun onSong(fits: Boolean)
}

/**
 * 把立体声变成 5.1 交给系统按耳机渲染，或者由应用自己渲染成双声道；不用空间音频时一个字节都不改
 *
 * 排在所有音效之后。渲染要先攒约 0.1 秒，时间戳按收下的帧数算，进度和歌词不受影响。
 * 中途关掉、换到音箱时先把攒着的放完，再从下一块起放原曲
 */
@UnstableApi
internal class SpatialAudioSink(
    delegate: AudioSink,
    private val host: SpatialSinkHost,
    /** 音量均衡要按原来的双声道量，变成六声道以后再量就不准了 */
    private val leveling: AudioProcessor,
    /** 告诉后面的处理环节现在放的是不是六声道 */
    private val onSurround: (Boolean) -> Unit = {},
    private val clock: () -> Long = SystemClock::elapsedRealtime
) : ForwardingAudioSink(delegate) {
    private var config: AudioSink.AudioSinkConfig? = null

    /** 能处理的立体声；其余格式为空，一直原样转交 */
    private var stereo: PcmFormat? = null
    private var pendingConfigure: AudioSink.AudioSinkConfig? = null

    /** 这首歌已经放过一些了。编码器在开头垫的空白只该裁一次，中途换声道数时不能再裁掉音乐 */
    private var begun = false

    private var renderer: SurroundRenderer? = null
    private var loading: CompletableFuture<SurroundRenderer?>? = null
    private var loadingFor: SpatialRoute? = null
    private var loadDeadline = 0L

    /** 上次是按 [SpatialSinkHost.route] 等于什么决定的 */
    private var decidedFor: SpatialRoute? = null
    private var attributes: AudioAttributes? = null

    /** 上次没有全部收下的那块，要接着收，不能换做法 */
    private var continuing: ByteBuffer? = null
    private var leveled: ByteBuffer? = null
    private var staging: ByteBuffer? = null

    private var pendingOutput: ByteBuffer? = null
    private var pendingFrames = 0
    private var fresh = true

    /** 这首歌的时间戳比歌里的位置多出多少 */
    private var offsetUs = 0L
    private var startUs = 0L
    private var taken = 0L
    private var given = 0L
    private var ending = false
    private var discontinuity = false
    private var endForwarded = false

    /** 正在等下游放完，放完才能换声道数 */
    private var emptying = false

    /** 应用自己渲染时，要告诉系统别再处理一遍 */
    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        attributes = audioAttributes
        super.setAudioAttributes(if (renderer != null && decidedFor == SpatialRoute.APP) audioAttributes.rendered() else audioAttributes)
    }

    private fun restoreAttributes() {
        attributes?.let { super.setAudioAttributes(it) }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs.takeUnless { it == C.TIME_UNSET } ?: 0L
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        // 前一段还攒着一点，等下一块来时先放完再换；写出时的错误只有那时才能交给播放器
        if (renderer != null && !fresh) pendingConfigure = audioSinkConfig else applyConfigure(audioSinkConfig)
    }

    /** 播放器说下一块的时间不连着上一块；攒着的那些还是连着的，放完再告诉下游 */
    override fun handleDiscontinuity() {
        if (renderer != null && !fresh) discontinuity = true else super.handleDiscontinuity()
    }

    private fun applyConfigure(next: AudioSink.AudioSinkConfig) {
        dropLoading()
        releaseRenderer()
        pendingConfigure = null
        config = next
        begun = false
        stereo = next.format.takeIf { next.outputChannelMapping == null }?.let { PcmFormat.from(it, STEREO) }?.takeIf { it.channelCount == STEREO }
        decidedFor = null
        host.onSong(fits = stereo != null)
        super.configure(next)
        host.route?.let(::startLoading)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (continuing !== buffer && !settle(presentationTimeUs)) return false
        val current = renderer
        val handled = if (current == null) super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount) else feed(current, buffer, presentationTimeUs)
        continuing = if (handled) null else buffer
        begun = begun || handled
        return handled
    }

    /** 在两块之间决定下一块怎么放；还要等一等时返回假 */
    private fun settle(presentationTimeUs: Long): Boolean {
        if (emptying && !emptied()) return false
        val route = host.route
        renderer?.let { if (!settleSurround(it, presentationTimeUs, route)) return false }
        pendingConfigure?.let(::applyPending)
        if (route == decidedFor) return true
        if (renderer != null) leaveSurround()
        if (stereo == null || route == null) {
            decidedFor = route
            return true
        }
        return enterSurround(route)
    }

    /** 接不上前一块，或者后面不再铺开时，先把攒着的放完 */
    private fun settleSurround(current: SurroundRenderer, presentationTimeUs: Long, route: SpatialRoute?): Boolean {
        if (!fresh && abs(presentationTimeUs - (startUs + durationUs(taken))) > MAX_GAP_US) discontinuity = true
        val stays = route == decidedFor
        if (stays && pendingConfigure == null && !discontinuity && !ending) return true
        if (!drained(current)) return false
        if (!stays && pendingConfigure == null && !emptied()) return false
        if (discontinuity) super.handleDiscontinuity()
        rewind()
        return true
    }

    /**
     * 一首歌中途换声道数以前，让下游把收下的全放完
     *
     * 下游扣着结尾的一小段，等着当歌尾的空白裁掉；没放完就换，扣着的音乐就丢了
     */
    private fun emptied(): Boolean {
        // 已经叫它停下的话，这时换了下一首也要等它停完
        emptying = emptying || begun
        if (!emptying) return true
        super.playToEndOfStream()
        if (!super.isEnded()) return false
        super.flush()
        emptying = false
        return true
    }

    private fun enterSurround(route: SpatialRoute): Boolean {
        if (loadingFor != route) dropLoading()
        val found = loading ?: startLoading(route)
        if (found != null && !found.isDone && clock() < loadDeadline) return false
        val format = stereo
        val base = config
        val usable = format != null && base != null && found.hasRenderer() && (route == SpatialRoute.APP || host.canPlay(format))
        if (usable && !emptied()) return false
        decidedFor = route
        val ready = takeLoaded() ?: return true
        if (!usable || !configureSurround(base, route)) {
            ready.release()
            return true
        }
        renderer = ready
        rewind()
        return true
    }

    private fun configureSurround(base: AudioSink.AudioSinkConfig, route: SpatialRoute): Boolean {
        onSurround(true)
        if (route == SpatialRoute.APP) attributes?.let { super.setAudioAttributes(it.rendered()) }
        return try {
            super.configure(base.withFormat(base.format.resumed().setChannelCount(route.channels).setChannelMask(Format.NO_VALUE).build()))
            leveling.configure(AudioProcessor.AudioFormat(base.format.sampleRate, STEREO, base.format.pcmEncoding))
            leveling.flush(AudioProcessor.StreamMetadata.DEFAULT)
            true
        } catch (error: AudioSink.ConfigurationException) {
            NPLogger.w(TAG, "surround output refused", error)
            restoreStereo(base)
            false
        }
    }

    private fun Format.resumed(): Format.Builder = buildUpon().apply { if (begun) setEncoderDelay(0) }

    private fun leaveSurround() {
        releaseRenderer()
        config?.let(::restoreStereo)
    }

    /** 刚才还能用的格式又被拒绝时，换成播放器能当作播放错误处理的异常 */
    private fun restoreStereo(base: AudioSink.AudioSinkConfig) {
        onSurround(false)
        restoreAttributes()
        try {
            super.configure(base.withFormat(base.format.resumed().build()))
        } catch (error: AudioSink.ConfigurationException) {
            throw IllegalStateException("audio output rejected the original format", error)
        }
    }

    private fun applyPending(next: AudioSink.AudioSinkConfig) = try {
        applyConfigure(next)
    } catch (error: AudioSink.ConfigurationException) {
        throw IllegalStateException("audio output rejected the new format", error)
    }

    private fun startLoading(route: SpatialRoute): CompletableFuture<SurroundRenderer?>? {
        val format = stereo ?: return null
        val item = config?.mediaItem() ?: return null
        loadDeadline = clock() + LOAD_WAIT_MS
        loadingFor = route
        return host.prepare(item, format, route).also { loading = it }
    }

    private fun takeLoaded(): SurroundRenderer? {
        val found = loading?.takeIf { it.isDone } ?: return null.also { dropLoading() }
        loading = null
        return found.resultOrNull()
    }

    /** 不等了；之后才读好的也要释放 */
    private fun dropLoading() {
        loading?.whenComplete { late, _ -> late?.release() }
        loading = null
    }

    private fun feed(current: SurroundRenderer, buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        if (fresh) {
            startUs = presentationTimeUs
            current.start((presentationTimeUs - offsetUs) / C.MICROS_PER_SECOND.toDouble())
            fresh = false
        }
        if (continuing !== buffer) leveled = level(buffer)
        val input = leveled ?: return true
        val frameBytes = stereo?.frameBytes ?: return true
        while (true) {
            val accepted = if (input.remaining() < frameBytes) 0 else current.push(input)
            taken += accepted
            val flowing = pump(current)
            if (input.remaining() < frameBytes) {
                leveled = null
                buffer.position(buffer.limit())
                return true
            }
            if (accepted == 0 && !flowing) return false
        }
    }

    /** 返回直接缓冲，里面是量过响度、调好音量的一整块 */
    private fun level(buffer: ByteBuffer): ByteBuffer {
        if (leveling.isActive) {
            leveling.queueInput(buffer)
            return leveling.output
        }
        if (buffer.isDirect) return buffer
        val copy = staging?.takeIf { it.capacity() >= buffer.remaining() }
            ?: ByteBuffer.allocateDirect(buffer.remaining()).order(ByteOrder.nativeOrder()).also { staging = it }
        copy.clear()
        copy.put(buffer.duplicate())
        copy.flip()
        return copy
    }

    /** 把算好的都交给下游；下游暂时收不下时返回假 */
    private fun pump(current: SurroundRenderer): Boolean {
        while (true) {
            val output = pendingOutput ?: nextOutput(current) ?: return true
            val written = try {
                super.handleBuffer(output, startUs + durationUs(given), 1)
            } catch (error: AudioSink.InitializationException) {
                host.onRefused()
                throw error.retriable()
            }
            if (!written) return false
            given += pendingFrames
            pendingOutput = null
        }
    }

    private fun nextOutput(current: SurroundRenderer): ByteBuffer? {
        val output = current.pull() ?: return null
        val frameBytes = (stereo?.frameBytes ?: return null) / STEREO * current.channels
        pendingFrames = output.remaining() / frameBytes
        pendingOutput = output
        return output
    }

    private fun drained(current: SurroundRenderer): Boolean {
        // 跳转以后还没收下新的，里面剩的是跳转以前的
        if (fresh) return true
        if (!ending) {
            ending = true
            current.finish()
        }
        return pump(current)
    }

    override fun playToEndOfStream() {
        val current = renderer
        if (current == null) {
            super.playToEndOfStream()
            return
        }
        val done = try {
            drained(current)
        } catch (error: AudioSink.InitializationException) {
            // 播放器在这里只认写入异常，别的受检异常会让播放线程退出
            throw AudioSink.WriteException(error.audioTrackState, error.format, true).apply { initCause(error) }
        }
        if (!done) return
        endForwarded = true
        super.playToEndOfStream()
    }

    /** 手里还有没交给下游的就不算完；下游这时可能还没打开，自己会说已经完了 */
    override fun isEnded(): Boolean = (renderer == null || fresh || endForwarded) && super.isEnded()

    override fun hasPendingData(): Boolean = pendingOutput != null || super.hasPendingData()

    override fun flush() {
        rewind()
        emptying = false
        pendingConfigure?.let(::applyPending)
        super.flush()
    }

    override fun reset() {
        clear()
        super.reset()
    }

    override fun release() {
        clear()
        super.release()
    }

    private fun clear() {
        dropLoading()
        releaseRenderer()
        pendingConfigure = null
        config = null
        stereo = null
        decidedFor = null
        emptying = false
        staging = null
    }

    /** 下一块从新的位置开始 */
    private fun rewind() {
        continuing = null
        leveled = null
        pendingOutput = null
        fresh = true
        taken = 0L
        given = 0L
        ending = false
        endForwarded = false
        discontinuity = false
        if (leveling.isActive) leveling.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    private fun releaseRenderer() {
        renderer?.release() ?: return
        renderer = null
        leveling.reset()
        rewind()
        onSurround(false)
        restoreAttributes()
    }

    private fun durationUs(frames: Long): Long = frames * C.MICROS_PER_SECOND / (stereo?.sampleRate ?: 1)
}

/** 播放器遇到能恢复的错误时，会从原处把这首歌重新放一次，不算这首歌放不了 */
@UnstableApi
private fun AudioSink.InitializationException.retriable() =
    AudioSink.InitializationException("surround output could not be opened", audioTrackState, format, true, this)

@UnstableApi
private fun AudioAttributes.rendered(): AudioAttributes =
    buildUpon().setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER).setIsContentSpatialized(true).build()

private fun CompletableFuture<SurroundRenderer?>?.hasRenderer(): Boolean =
    this != null && isDone && !isCompletedExceptionally && getNow(null) != null

private fun CompletableFuture<SurroundRenderer?>.resultOrNull(): SurroundRenderer? = try {
    get()
} catch (error: ExecutionException) {
    NPLogger.w(TAG, "placement could not be prepared", error.cause ?: error)
    null
} catch (_: CancellationException) {
    null
}

@UnstableApi
internal fun AudioSink.AudioSinkConfig.mediaItem(): MediaItem? {
    val period = mediaPeriodId?.periodUid ?: return null
    val index = timeline.getIndexOfPeriod(period)
    if (index == C.INDEX_UNSET) return null
    val window = timeline.getPeriod(index, Timeline.Period()).windowIndex
    return timeline.getWindow(window, Timeline.Window()).mediaItem
}
