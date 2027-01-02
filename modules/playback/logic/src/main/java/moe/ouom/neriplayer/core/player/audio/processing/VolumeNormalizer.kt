package moe.ouom.neriplayer.core.player.audio.processing

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 与采样格式无关的响度归一化核心: 增益追踪, 限幅包络等纯数学逻辑集中在此
 * 采样点的读取/写入由子类按 PCM_16BIT 或 PCM_FLOAT 实现
 */
internal abstract class VolumeNormalizer {
    private var currentGain = 1f
    private var limiterGain = 1f
    // 含先验 (缓存或 ReplayGain) 的累计, 用来求目标增益
    private var accumulatedSumSquares = 0.0
    private var analyzedSampleCount = 0L
    private var analyzedPeak = 0f
    // 只含本次实际播放的累计, 回写缓存时不能把先验再算一遍
    private var freshSumSquares = 0.0
    private var freshSampleCount = 0L
    private var freshPeak = 0f
    private var freshSeconds = 0.0
    private var maxGain = DEFAULT_MAX_GAIN
    private var sourceGain = 1f
    private var limiterEnvelope = FloatArray(0)

    /** 单个采样点的字节数 (16-bit=2, float=4) */
    protected abstract val bytesPerSample: Int

    /** 统计当前缓冲区的 rms/peak/采样点数, 不得移动 buffer 的 position */
    protected abstract fun analyze(buffer: ByteBuffer, stats: Pcm16LevelStats)

    /** 按绝对字节偏移读取归一化到 [-1, 1] 的采样值, 不得移动 buffer 的 position */
    protected abstract fun readNormalizedAt(buffer: ByteBuffer, byteIndex: Int): Float

    /** 顺序读取一个采样, 乘增益后写出, 读写各前进一个采样 */
    protected abstract fun writeScaledSample(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        gain: Float
    )

    val freshDurationSeconds: Float
        get() = freshSeconds.toFloat()

    /**
     * 开始一首新曲目; 有先验测量时直接从收敛后的增益起播, 不再从 1.0 慢慢爬升
     * 先验按采样点数折算进积分, 之后的实际播放仍会继续修正
     */
    fun reset(
        prior: LoudnessMeasurement? = null,
        sampleRate: Int = 0,
        channelCount: Int = 0
    ) {
        accumulatedSumSquares = 0.0
        analyzedSampleCount = 0L
        analyzedPeak = 0f
        freshSumSquares = 0.0
        freshSampleCount = 0L
        freshPeak = 0f
        freshSeconds = 0.0
        // 先验在进入状态时已校验过可用性
        if (prior != null && sampleRate > 0 && channelCount > 0) {
            val priorSeconds = prior.durationSeconds.coerceAtMost(MAX_PRIOR_WEIGHT_SECONDS)
            val priorSamples = (priorSeconds.toDouble() * sampleRate * channelCount)
                .toLong()
                .coerceAtLeast(1L)
            accumulatedSumSquares = prior.rms.toDouble() * prior.rms * priorSamples
            analyzedSampleCount = priorSamples
            analyzedPeak = prior.peak
        }
        currentGain = resolveTargetGain()
        limiterGain = currentGain
    }

    /** 最大提升与分源偏移可在播放中调整, 只影响后续目标增益, 不清空已积累的测量 */
    fun updateTuning(sourceGain: Float, maxGain: Float) {
        // 两个值都由整数 dB 换算而来, 只需保证上限不低于原始电平, 否则会误降所有音源
        this.sourceGain = sourceGain
        this.maxGain = maxGain.coerceAtLeast(1f)
    }

    /** 本次播放实际测得的响度, 不含先验 */
    fun freshMeasurement(): LoudnessMeasurement? {
        if (freshSampleCount <= 0L || freshSumSquares <= 0.0) return null
        return LoudnessMeasurement(
            rms = sqrt(freshSumSquares / freshSampleCount).toFloat(),
            peak = freshPeak,
            durationSeconds = freshSeconds.toFloat()
        ).takeIf { it.isUsable }
    }

    /** 现在知道的全部，含先验；接手的拿去用，音量就不会从头找起 */
    fun knownLoudness(sampleRate: Int, channelCount: Int): LoudnessMeasurement? {
        if (analyzedSampleCount <= 0L || sampleRate <= 0 || channelCount <= 0) return null
        return LoudnessMeasurement(
            rms = sqrt(accumulatedSumSquares / analyzedSampleCount).toFloat(),
            peak = analyzedPeak,
            durationSeconds = analyzedSampleCount.toFloat() / (sampleRate * channelCount)
        ).takeIf { it.isUsable }
    }

    fun process(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        sampleRate: Int,
        channelCount: Int,
        stats: Pcm16LevelStats = Pcm16LevelStats()
    ) {
        analyze(inputBuffer, stats)
        if (stats.sampleCount == 0 || sampleRate <= 0 || channelCount <= 0) {
            outputBuffer.put(inputBuffer)
            return
        }

        val frameCount = stats.sampleCount / channelCount
        if (frameCount == 0) {
            outputBuffer.put(inputBuffer)
            return
        }
        val blockDurationSeconds = frameCount.toFloat() / sampleRate
        val targetGain = observeAndResolveTargetGain(stats, blockDurationSeconds)
        val timeConstantSeconds = if (targetGain < currentGain) {
            GAIN_REDUCTION_TIME_SECONDS
        } else {
            GAIN_INCREASE_TIME_SECONDS
        }
        val smoothing = smoothingFactor(blockDurationSeconds, timeConstantSeconds)
        val nextGain = currentGain + (targetGain - currentGain) * smoothing
        val gainStepPerFrame = (nextGain - currentGain) / frameCount
        ensureLimiterEnvelopeCapacity(frameCount)
        buildLimiterEnvelope(
            inputBuffer = inputBuffer,
            sampleRate = sampleRate,
            channelCount = channelCount,
            frameCount = frameCount,
            baseGainStep = gainStepPerFrame
        )
        writeNormalizedFrames(inputBuffer, outputBuffer, channelCount, frameCount)
        currentGain = nextGain
        limiterGain = limiterEnvelope[frameCount - 1]
    }

    private fun writeNormalizedFrames(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        channelCount: Int,
        frameCount: Int
    ) {
        repeat(frameCount) { frameIndex ->
            val gain = limiterEnvelope[frameIndex]
            repeat(channelCount) {
                writeScaledSample(inputBuffer, outputBuffer, gain)
            }
        }
        val tailGain = limiterEnvelope[frameCount - 1]
        while (inputBuffer.hasRemaining()) {
            if (inputBuffer.remaining() >= bytesPerSample) {
                writeScaledSample(inputBuffer, outputBuffer, tailGain)
            } else {
                outputBuffer.put(inputBuffer.get())
            }
        }
    }

    internal fun observeAndResolveTargetGain(
        stats: Pcm16LevelStats,
        blockDurationSeconds: Float = 0f
    ): Float {
        if (stats.rms < SILENCE_GATE_RMS) return currentGain
        val blockSumSquares = stats.rms.toDouble() * stats.rms * stats.sampleCount
        accumulatedSumSquares += blockSumSquares
        analyzedSampleCount += stats.sampleCount
        analyzedPeak = maxOf(analyzedPeak, stats.peak)
        freshSumSquares += blockSumSquares
        freshSampleCount += stats.sampleCount
        freshPeak = maxOf(freshPeak, stats.peak)
        freshSeconds += blockDurationSeconds
        return resolveTargetGain()
    }

    private fun resolveTargetGain(): Float {
        if (analyzedSampleCount <= 0L || accumulatedSumSquares <= 0.0) {
            // 还没有任何测量时只套用分源偏移, 偏轻的音源第一帧就能补上基准差
            return sourceGain.coerceIn(MIN_GAIN, maxGain)
        }
        val integratedRms = sqrt(accumulatedSumSquares / analyzedSampleCount).toFloat()
        val rmsGain = TARGET_RMS / integratedRms * sourceGain
        val peakGain = resolvePeakSafeGain(analyzedPeak)
        return min(rmsGain, peakGain).coerceIn(MIN_GAIN, maxGain)
    }

    private fun resolvePeakSafeGain(peak: Float): Float {
        if (peak <= 0f) return maxGain
        return (PEAK_CEILING / peak).coerceAtMost(maxGain)
    }

    private fun ensureLimiterEnvelopeCapacity(frameCount: Int) {
        if (limiterEnvelope.size >= frameCount) return
        limiterEnvelope = FloatArray(Integer.highestOneBit(frameCount - 1).coerceAtLeast(1) shl 1)
    }

    private fun buildLimiterEnvelope(
        inputBuffer: ByteBuffer,
        sampleRate: Int,
        channelCount: Int,
        frameCount: Int,
        baseGainStep: Float
    ) {
        val frameSizeBytes = channelCount * bytesPerSample
        val inputStart = inputBuffer.position()
        repeat(frameCount) { frameIndex ->
            val frameStart = inputStart + frameIndex * frameSizeBytes
            var framePeak = 0f
            repeat(channelCount) { channelIndex ->
                val sample = readNormalizedAt(
                    inputBuffer,
                    frameStart + channelIndex * bytesPerSample
                )
                framePeak = maxOf(framePeak, abs(sample))
            }
            val baseGain = currentGain + baseGainStep * (frameIndex + 1)
            limiterEnvelope[frameIndex] = min(baseGain, resolvePeakSafeGain(framePeak))
        }

        val attackStep = limiterGainStep(sampleRate, LIMITER_ATTACK_TIME_SECONDS)
        for (frameIndex in frameCount - 2 downTo 0) {
            limiterEnvelope[frameIndex] = min(
                limiterEnvelope[frameIndex],
                limiterEnvelope[frameIndex + 1] + attackStep
            )
        }

        val releaseStep = limiterGainStep(sampleRate, LIMITER_RELEASE_TIME_SECONDS)
        var previousGain = limiterGain
        repeat(frameCount) { frameIndex ->
            val releasedGain = min(limiterEnvelope[frameIndex], previousGain + releaseStep)
            limiterEnvelope[frameIndex] = releasedGain
            previousGain = releasedGain
        }
    }

    private fun limiterGainStep(sampleRate: Int, durationSeconds: Float): Float {
        val durationFrames = sampleRate * durationSeconds
        if (durationFrames <= 1f) return maxGain - MIN_GAIN
        return (maxGain - MIN_GAIN) / durationFrames
    }

    companion object {
        const val TARGET_RMS = 0.12589254f
        const val SILENCE_GATE_RMS = 0.00177828f
        const val MIN_GAIN = 0.25118864f
        const val DEFAULT_MAX_GAIN = 1.9952623f
        const val PEAK_CEILING = 0.7943282f
        const val GAIN_REDUCTION_TIME_SECONDS = 0.25f
        const val GAIN_INCREASE_TIME_SECONDS = 4f
        const val LIMITER_ATTACK_TIME_SECONDS = 0.005f
        const val LIMITER_RELEASE_TIME_SECONDS = 0.1f
        // 完整听过一遍的缓存足够稳定, 但仍给本次播放留出修正空间
        const val MAX_PRIOR_WEIGHT_SECONDS = 120f
    }
}
