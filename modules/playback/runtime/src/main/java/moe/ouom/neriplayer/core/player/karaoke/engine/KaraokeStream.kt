package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** 一次最多交给下游这么多帧，响度变化因此能在几十毫秒内生效 */
internal const val KARAOKE_CHUNK_FRAMES = 1024

private const val RAMP_SECONDS = 0.12f
private const val RESERVE_SECONDS = 0.25f
private const val RESUME_SECONDS = 0.75f

/** 换模型时，旧模型的人声用这么长时间淡出 */
private const val TAKEOVER_FADE_SECONDS = 0.05f
private const val TIMESTAMP_TOLERANCE_US = 10_000L
private const val MICROS_PER_SECOND = 1_000_000L
private const val HOLD_NOT_STARTED = -1L

/** 高采样率、高位深的歌每秒数据量可达普通歌曲的 8 倍，缓冲超过这么多字节就缩短提前处理的时长 */
private const val MAX_INPUT_BYTES = 24 shl 20

/** 播放线程希望的输出；wet 为 false 时原样输出 */
internal data class KaraokeMixTarget(
    val wet: Boolean,
    val gains: MixGains,
    /** 开播或跳转后最多静候这么久等第一段分离结果，超时就先放没有分离的声音 */
    val holdTimeoutMs: Long
)

/** sourceFrames 是窗口里真实音频的帧数，以原曲的采样率计 */
internal class KaraokeWork(val generation: Int, val step: VocalStreamAssembler.Step.Run, val sourceFrames: Int)

internal data class KaraokeStreamProgress(
    val bufferedVocalFrames: Long,
    /** 正在用分离出的人声混音 */
    val wet: Boolean,
    val holding: Boolean,
    /** 需要人声但分离结果不够，暂时两路一起调音量 */
    val starved: Boolean
)

private class TimeAnchor(val frame: Long, val timeUs: Long)

/**
 * 一路音频流在卡拉 OK 处理中的全部状态
 *
 * 播放线程把解码出的 PCM 交进来，再按当前响度取出混好的数据交给下游；
 * 推理线程从这里取窗口、交回人声。两边只在拷贝数据时短暂持锁，推理本身不持锁
 *
 * 原始 PCM 先行缓冲：人声没准备好的位置两路一起调音量（见 [MixGains.withoutVocals]），
 * 准备好后响度平滑过渡，所以开关卡拉 OK 不会让声音中断
 *
 * 原始 PCM 和播放位置以原曲的采样率计；推理窗口和人声以模型的采样率计，两者相差 [KaraokePcmFormat.modelRatio] 倍
 */
@UnstableApi
internal class KaraokeStream(
    val format: KaraokePcmFormat,
    windowFrames: Int,
    private var lookaheadFrames: Int,
    private val onWorkChanged: () -> Unit = {}
) {
    private val lock = Any()
    private val frameBytes = format.frameBytes
    private val ratio = format.modelRatio

    /** 当前模型一个窗口的帧数，只由推理线程通过 [useModel] 修改 */
    var windowFrames: Int = windowFrames
        private set
    private var windowSourceFrames = windowFrames * ratio
    private var capacityFrames = capacityFor(lookaheadFrames)
    private val input = SlidingBytes((capacityFrames + KARAOKE_CHUNK_FRAMES) * frameBytes)
    private val vocals = VocalTrack(ratio, capacityFrames)
    private val codec = KaraokePcmCodec(format)
    private val decimator = if (ratio > 1) WindowDecimator(ResampleKernel(ratio), codec) else null
    private val chunk = ByteBuffer.allocateDirect(KARAOKE_CHUNK_FRAMES * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
    private val rampFrames = RAMP_SECONDS * format.sampleRate
    private val reserveFrames = (RESERVE_SECONDS * format.sampleRate).toInt()
    private val resumeFrames = (RESUME_SECONDS * format.sampleRate).toInt()
    private val anchors = ArrayDeque<TimeAnchor>()

    private var outFrame = 0L
    private var progressWakeFrame = Long.MAX_VALUE
    private var inFrame = 0L
    private var ended = false
    private var separating = false
    private var generation = 0
    private var assembler: VocalStreamAssembler? = null

    /** 正在使用的模型，只用来判断有没有换过 */
    private var model: Any? = null

    /** 刚换了模型，新模型要从播放位置重新分离；它的第一段算好之前继续用旧模型的人声 */
    private var takingOver = false
    private var successor: VocalStreamAssembler? = null
    private var partialInput: ByteBuffer? = null
    private var chunkFrames = 0
    private var gains = MixGains.Unity
    private var holding = false
    private var worthHolding = true
    private var holdStartedMs = HOLD_NOT_STARTED
    private var starved = false
    private var resumingFromAttenuation = false

    /** [takeWork] 需要的 scratch 大小 */
    val windowBytes: Int get() = windowSourceFrames * frameBytes

    /** 最近一次 [nextOutput] 返回的数据对应的播放时间 */
    var outputTimeUs = 0L
        private set

    val hasBufferedInput: Boolean
        get() = synchronized(lock) { inFrame > outFrame }

    val needsUniformFade: Boolean
        get() = synchronized(lock) { gains.isUniform && !gains.isUnity }

    /** 流已经结束，并且缓冲的数据都已交给下游 */
    val isDrained: Boolean
        get() = synchronized(lock) { ended && inFrame == outFrame }

    /**
     * 播放中调整最多提前处理多长时间的音频
     * 已经缓冲的音频和人声都留着继续用；调短时不再接收新数据，等多出的部分播完
     */
    fun setLookahead(lookaheadFrames: Int) {
        synchronized(lock) {
            this.lookaheadFrames = lookaheadFrames
            fitCapacity()
        }
    }

    /**
     * 推理线程告知接下来用哪个模型，以及它一个窗口的帧数
     * 中途换模型时，新模型从当前播放位置重新分离，第一段算好就接管，不必等旧模型提前处理的部分播完
     */
    fun useModel(next: Any, frames: Int) {
        synchronized(lock) {
            val replaced = model != null && model != next
            model = next
            if (!replaced && frames == windowFrames) return
            windowFrames = frames
            windowSourceFrames = frames * ratio
            // 已经取走的窗口作废；拼接器留着，新模型来不及接管时从它停下的位置继续
            generation++
            takingOver = replaced
            successor = null
            fitCapacity()
        }
    }

    /** 接收解码出的 PCM，能放多少放多少；返回是否有数据被接收 */
    fun offer(buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        var workReady = false
        val accepted = synchronized(lock) {
            val frames = minOf(buffer.remaining() / frameBytes, capacityFrames - bufferedFrames())
            if (frames > 0) {
                if (buffer !== partialInput) noteTimestamp(presentationTimeUs)
                input.append(buffer, frames * frameBytes)
                inFrame += frames
            }
            // 不足一帧的尾巴直接丢弃，否则同一块缓冲永远交不完
            if (buffer.remaining() < frameBytes) buffer.position(buffer.limit())
            partialInput = buffer.takeIf { it.hasRemaining() }
            val available = inFrame - pendingWindowStart() * ratio
            workReady = separating && available >= windowSourceFrames && available - frames < windowSourceFrames
            frames > 0
        }
        // 只在从不足一窗变为可处理时唤醒，避免每块输入都打断节流
        if (accepted && workReady) onWorkChanged()
        return accepted
    }

    /** 取下一段要交给下游的数据；没有可输出的数据或正在等第一段分离结果时返回 null */
    fun nextOutput(target: KaraokeMixTarget, nowMs: Long): ByteBuffer? = synchronized(lock) {
        check(chunkFrames == 0) { "previous output was not committed" }
        val available = bufferedFrames()
        if (available <= 0) return null
        val vocalAhead = vocalFramesAhead().coerceAtMost(available.toLong()).toInt()
        if (holding && !releaseHold(target, vocalAhead, nowMs)) return null
        val goal = goalGains(target, vocalAhead, available)
        if (vocalAhead <= 0 && !gains.isUniform) gains = commonGainAfterUnderrun(target)
        chunk.clear()
        val frames = fillChunk(goal, minOf(available, KARAOKE_CHUNK_FRAMES, framesUntilNextAnchor()), vocalAhead)
        chunk.flip()
        chunkFrames = frames
        outputTimeUs = timeAt(outFrame)
        chunk
    }

    /** 按响度混好接下来最多 limit 帧写进 chunk，返回实际写了多少帧 */
    private fun fillChunk(goal: MixGains, limit: Int, vocalAhead: Int): Int {
        if (gains.isUnity && goal.isUnity) {
            input.copyTo(0, chunk, limit * frameBytes)
            return limit
        }
        val uniform = gains.isUniform && goal.isUniform
        val frames = if (uniform) limit else minOf(limit, vocalAhead)
        val next = gains.approach(goal, frames / rampFrames)
        if (uniform) {
            codec.scale(input.view, input.offsetOf(0), frames, gains.vocal, next.vocal, chunk)
        } else {
            val samples = vocals.read(outFrame, frames)
            codec.mix(input.view, input.offsetOf(0), samples, vocals.readOffset, frames, gains, next, chunk)
        }
        gains = next
        return frames
    }

    /** 下游已经收下 [nextOutput] 返回的全部数据 */
    fun commitOutput() {
        synchronized(lock) {
            input.drop(chunkFrames * frameBytes)
            outFrame += chunkFrames
            chunkFrames = 0
            vocals.trimTo(outFrame)
            while (anchors.size >= 2 && anchors[1].frame <= outFrame) anchors.removeFirst()
            if (outFrame < progressWakeFrame) return
            progressWakeFrame = Long.MAX_VALUE
        }
        onWorkChanged()
    }

    fun markEnded() {
        synchronized(lock) { ended = true }
        onWorkChanged()
    }

    /** 跳转或换曲：清空全部数据。holdForVocals 为 true 时先静候第一段分离结果 */
    fun flush(holdForVocals: Boolean) {
        synchronized(lock) {
            input.clear()
            vocals.reset(origin = 0L)
            anchors.clear()
            outFrame = 0L
            progressWakeFrame = Long.MAX_VALUE
            inFrame = 0L
            ended = false
            generation++
            assembler = null
            takingOver = false
            successor = null
            partialInput = null
            chunkFrames = 0
            gains = MixGains.Unity
            holding = holdForVocals
            resumingFromAttenuation = false
            holdStartedMs = HOLD_NOT_STARTED
            starved = false
            fitBuffers()
        }
        onWorkChanged()
    }

    /** 关闭后不再安排新的推理，已有的人声继续用来把响度淡回原声 */
    /** [vocalsComing] 为 false 表示几分钟内都不会有人声（网络还在手机上编译），开播和跳转不用等 */
    fun setSeparating(enabled: Boolean, vocalsComing: Boolean = true) {
        synchronized(lock) {
            worthHolding = vocalsComing
            if (separating == enabled) return
            separating = enabled
            if (!enabled) {
                progressWakeFrame = Long.MAX_VALUE
                generation++
                assembler = null
            }
        }
        onWorkChanged()
    }

    fun progress(wakeAfterMs: Long = 0L): KaraokeStreamProgress = synchronized(lock) {
        val remaining = vocalFramesAhead()
        // 休眠前把下次进度通知和当前读数绑定，最后不足一个周期的人声也要通知排空
        if (wakeAfterMs > 0L && remaining > 0L) {
            val interval = format.sampleRate * wakeAfterMs / 1_000L
            progressWakeFrame = outFrame + minOf(remaining, interval)
        }
        KaraokeStreamProgress(
            bufferedVocalFrames = remaining,
            wet = !gains.isUniform,
            holding = holding,
            starved = starved
        )
    }

    // 只在需要分配工作区时预检，分配期间不占用播放线程也要用的锁
    fun prepareWork(hopFrames: Int): Boolean = synchronized(lock) { nextWindow(hopFrames) != null }

    /** 分配工作区后重新检查，避免中途跳转时拷贝旧窗口 */
    fun takeWork(scratch: ByteArray, hopFrames: Int): KaraokeWork? = synchronized(lock) {
        val step = nextWindow(hopFrames) ?: return null
        val first = step.start * ratio
        val frames = minOf(step.validFrames.toLong() * ratio, inFrame - first).toInt()
        input.copyTo(((first - outFrame) * frameBytes).toInt(), scratch, 0, frames * frameBytes)
        KaraokeWork(generation, step, frames)
    }

    private fun nextWindow(hopFrames: Int): VocalStreamAssembler.Step.Run? {
        if (!separating) return null
        val current = startTakeover(hopFrames) ?: assembler?.takeIf { it.fits(hopFrames) } ?: restartAssembler(hopFrames)
        // 流结束时末尾可能凑不满模型的一帧，也要算进去
        val available = if (ended) modelFrameAtOrAfter(inFrame) else inFrame / ratio
        return when (val step = current.next(available, ended)) {
            VocalStreamAssembler.Step.Wait, VocalStreamAssembler.Step.Done -> null
            VocalStreamAssembler.Step.FlushTail -> {
                current.flushTail(::appendVocals)
                null
            }
            is VocalStreamAssembler.Step.Run -> step
        }
    }

    fun isCurrent(work: KaraokeWork): Boolean = synchronized(lock) { work.generation == generation }

    /**
     * 交回一个窗口的人声；期间流被清空或重新开始时结果作废，返回 false
     * [chosen] 为 false 表示算的期间又换了模型：这时不接管，旧模型的人声留给后选的模型来接管
     * [budgetPercent] 是受温度或省电限制时的占用上限，每算完一段都要按它歇一会
     */
    fun publish(work: KaraokeWork, output: FloatArray, chosen: Boolean = true, budgetPercent: Int = 100): Boolean = synchronized(lock) {
        if (work.generation != generation) return false
        successor?.let { return chosen && finishTakeover(it, work.step, output, budgetPercent) }
        val current = assembler ?: return false
        current.stitch(output, work.step, ::appendVocals)
        vocals.trimTo(outFrame)
        true
    }

    /** 把 [takeWork] 拷出的 PCM 展开成模型输入，不足一个窗口的部分补零 */
    fun decodeWindow(scratch: ByteBuffer, work: KaraokeWork, target: FloatArray) {
        val valid = work.step.validFrames
        if (decimator == null) {
            codec.decodeStereo(scratch, 0, valid, target, 0)
        } else {
            decimator.decimate(scratch, work.sourceFrames, target, valid)
        }
        target.fill(0f, valid * MODEL_CHANNELS, windowFrames * MODEL_CHANNELS)
    }

    private fun capacityFor(lookaheadFrames: Int): Int {
        if (windowSourceFrames == 0 && lookaheadFrames == 0) return 4 * KARAOKE_CHUNK_FRAMES
        return maxOf(minOf(lookaheadFrames, MAX_INPUT_BYTES / frameBytes), windowSourceFrames + 2 * format.sampleRate)
    }

    private fun fitCapacity() {
        val wanted = capacityFor(lookaheadFrames)
        if (wanted == capacityFrames) return
        // 内存不够时会停在半路，上限要等缓冲都换好才能调高，否则会收进放不下的数据
        capacityFrames = minOf(capacityFrames, wanted)
        fitBuffers(wanted)
        capacityFrames = wanted
    }

    // 缓冲里的音频可能比新的上限还长，它们的人声也都要放得下
    private fun fitBuffers(capacity: Int = capacityFrames) {
        val frames = maxOf(capacity, bufferedFrames())
        input.resize((frames + KARAOKE_CHUNK_FRAMES) * frameBytes)
        vocals.resize(frames)
    }

    private fun bufferedFrames(): Int = (inFrame - outFrame).toInt()

    private fun vocalFramesAhead(): Long = vocals.readableFrom(outFrame, complete = assembler?.finished == true)

    private fun modelFrameAtOrAfter(frame: Long): Long = (frame + ratio - 1) / ratio

    private fun releaseHold(target: KaraokeMixTarget, vocalAhead: Int, nowMs: Long): Boolean {
        val missing = target.wet && !target.gains.isUniform && vocalAhead <= 0
        if (missing && worthHolding) {
            if (holdStartedMs == HOLD_NOT_STARTED) holdStartedMs = nowMs
            if (nowMs - holdStartedMs < target.holdTimeoutMs) return false
        }
        // 这之前没有放过声音，直接按目标响度开始，不必先放一小段原声
        if (target.wet) gains = if (missing) target.gains.withoutVocals() else target.gains
        holding = false
        return true
    }

    private fun commonGainAfterUnderrun(target: KaraokeMixTarget): MixGains {
        if (!target.wet || !target.gains.isUniform) return gains.withoutVocals()
        // 正在淡向统一音量时用完人声，不能把较轻的一路重新放大
        val common = minOf(gains.vocal, gains.accompaniment, target.gains.vocal)
        return MixGains(common, common)
    }

    private fun goalGains(target: KaraokeMixTarget, vocalAhead: Int, available: Int): MixGains {
        val wanted = if (target.wet) target.gains else MixGains.Unity
        if (wanted.isUniform) {
            resumingFromAttenuation = wanted.vocal < 1f
            starved = false
            return wanted
        }
        // 正在用人声混音时留一点余量用来淡出；重新用上人声则要攒够一段，避免来回切换
        val needed = if (!gains.isUniform) reserveFrames else resumeFrames
        starved = vocalAhead < minOf(needed, available)
        if (!starved) {
            resumingFromAttenuation = false
            return wanted
        }
        // 从双路静音或衰减恢复时保护较轻的一路，冷启动超时则沿用用户设置的较高音量
        if (!resumingFromAttenuation) return wanted.withoutVocals()
        val common = minOf(1f, wanted.vocal, wanted.accompaniment)
        return if (gains.isUniform && common == gains.vocal) gains else MixGains(common, common)
    }

    private fun VocalStreamAssembler.fits(hop: Int): Boolean =
        windowFrames == this@KaraokeStream.windowFrames && hopFrames == hop && frontier * ratio >= outFrame

    // 原声可能停在两个模型帧之间，通知和实际取窗必须从同一帧开始
    private fun nextWindowStart(): Long = maxOf(vocals.end, modelFrameAtOrAfter(outFrame))

    // 接管时新模型从播放位置算起，不等旧模型已经算好的人声
    private fun pendingWindowStart(): Long = if (takingOver) nextMixedFrame() else nextWindowStart()

    private fun restartAssembler(hopFrames: Int): VocalStreamAssembler {
        generation++
        val start = nextWindowStart()
        if (start > vocals.end) vocals.reset(start)
        val next = VocalStreamAssembler(windowFrames, hopFrames, origin = start)
        assembler?.takeIf { it.frontier == vocals.end }?.let(next::continueFrom)
        assembler = next
        return next
    }

    // 旧模型的人声已经用完时不需要接管，照常从播放位置开始
    private fun startTakeover(hopFrames: Int): VocalStreamAssembler? {
        if (!takingOver) return null
        val origin = nextMixedFrame()
        successor = if (vocals.end > origin) VocalStreamAssembler(windowFrames, hopFrames, origin) else null
        takingOver = successor != null
        return successor
    }

    /**
     * 新模型的第一段算好了：从播放位置起换成它的人声
     * 计算期间播放已经走了一段。剩下的不够撑到下一段算好时不接管，免得人声断开，改为接在旧人声后面
     * 下一段按第一段的用时估计；受限时算完还要先歇一会，按占用上限折算进去
     */
    private fun finishTakeover(
        next: VocalStreamAssembler,
        step: VocalStreamAssembler.Step.Run,
        output: FloatArray,
        budgetPercent: Int
    ): Boolean {
        takingOver = false
        successor = null
        val from = nextMixedFrame()
        val spent = from - step.start
        val fresh = (if (step.last) step.validFrames else next.hopFrames) - spent
        val needed = if (step.last) 1L else spent * 100 / budgetPercent + reserveFrames / ratio
        if (fresh < needed) return false
        if (vocals.end < from) vocals.reset(from)
        val fade = (TAKEOVER_FADE_SECONDS * format.modelSampleRate).toInt()
        next.stitch(output, step) { data, offset, frames ->
            vocals.replaceFrom(from, data, offset + spent.toInt(), frames - spent.toInt(), fade)
        }
        assembler = next
        return true
    }

    /** 下一次混音从这里开始，以模型的采样率计；已经混好但还没交出的部分不再改动 */
    private fun nextMixedFrame(): Long = modelFrameAtOrAfter(outFrame + chunkFrames)

    private fun appendVocals(data: FloatArray, offsetFrames: Int, frames: Int) {
        vocals.trimTo(outFrame)
        vocals.append(data, offsetFrames, frames)
    }

    private fun noteTimestamp(presentationTimeUs: Long) {
        if (anchors.isEmpty() || abs(presentationTimeUs - timeAt(inFrame)) > TIMESTAMP_TOLERANCE_US) {
            anchors.addLast(TimeAnchor(inFrame, presentationTimeUs))
        }
    }

    private fun timeAt(frame: Long): Long {
        val anchor = anchors.lastOrNull { it.frame <= frame } ?: return 0L
        return anchor.timeUs + (frame - anchor.frame) * MICROS_PER_SECOND / format.sampleRate
    }

    private fun framesUntilNextAnchor(): Int {
        if (anchors.size < 2) return Int.MAX_VALUE
        return (anchors[1].frame - outFrame).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }
}
