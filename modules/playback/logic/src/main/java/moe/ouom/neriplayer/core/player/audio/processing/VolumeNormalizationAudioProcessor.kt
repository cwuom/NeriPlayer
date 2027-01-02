package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

@UnstableApi
class VolumeNormalizationAudioProcessor(
    // 放在 stateProvider 之前, 让既有的尾随 lambda 写法仍然绑定到 stateProvider
    private val measurementReporter: (String?, LoudnessMeasurement?) -> Unit =
        PlaybackVolumeNormalizationState::reportMeasurement,
    /** 前面已经调过音量的，这里不再调 */
    private val alreadyLeveled: () -> Boolean = { false },
    /** 和轮流调音量的另一个处理器共用一个，切换时接着用量到的响度 */
    private val handOver: LoudnessHandOver = LoudnessHandOver(),
    private val stateProvider: () -> PlaybackVolumeNormalizationSnapshot =
        PlaybackVolumeNormalizationState::current
) : BaseAudioProcessor() {
    // 开启高解析度输出时音源会以 PCM_FLOAT 进链, 这里按编码切换归一化器
    // 避免只支持 16-bit 时对 float 直接返回 NOT_SET 让响度归一化被整段旁路
    private var normalizer: VolumeNormalizer = Pcm16VolumeNormalizer()
    private val reusableStats = Pcm16LevelStats()
    private var sampleRate = 0
    private var channelCount = 0
    private var appliedGeneration = Long.MIN_VALUE
    private var appliedSeedRevision = Long.MIN_VALUE
    private var appliedTrackKey: String? = null
    private var nextReportAtSeconds = PERIODIC_REPORT_SECONDS

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (alreadyLeveled()) {
            leave()
            return AudioFormat.NOT_SET
        }
        if (
            inputAudioFormat.channelCount <= 0 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            return AudioFormat.NOT_SET
        }
        val selected = selectNormalizer(inputAudioFormat.encoding) ?: return AudioFormat.NOT_SET
        if (selected !== normalizer) {
            // 换了采样格式就换了一个全新的归一化器, 先交出旧测量再按种子重新起播
            reportFreshMeasurement()
            appliedGeneration = Long.MIN_VALUE
        }
        normalizer = selected
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    private fun selectNormalizer(encoding: Int): VolumeNormalizer? {
        return when (encoding) {
            C.ENCODING_PCM_16BIT ->
                normalizer as? Pcm16VolumeNormalizer ?: Pcm16VolumeNormalizer()
            C.ENCODING_PCM_FLOAT ->
                normalizer as? FloatVolumeNormalizer ?: FloatVolumeNormalizer()
            // 其它编码 (如 24/32-bit 整数 PCM) 不在处理链支持范围内, 安全旁路
            else -> null
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputSize = inputBuffer.remaining()
        if (inputSize == 0) return

        val outputBuffer = replaceOutputBuffer(inputSize)
        val state = stateProvider()
        normalizer.updateTuning(state.sourceGain, state.maxGain)
        if (state.generation != appliedGeneration) {
            reportFreshMeasurement()
            appliedGeneration = state.generation
            appliedTrackKey = state.trackKey
            applySeed(state)
        } else if (state.seedRevision != appliedSeedRevision) {
            // 种子晚到时只在刚起播的几秒内采用, 之后实际测量已经比标签更可信
            if (normalizer.freshDurationSeconds < RESEED_WINDOW_SECONDS) {
                applySeed(state)
            } else {
                appliedSeedRevision = state.seedRevision
            }
        }
        if (!state.enabled) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        normalizer.process(
            inputBuffer = inputBuffer,
            outputBuffer = outputBuffer,
            sampleRate = sampleRate,
            channelCount = channelCount,
            stats = reusableStats
        )
        outputBuffer.flip()
        if (normalizer.freshDurationSeconds >= nextReportAtSeconds) {
            // 定期回写, 进程被杀或一直单曲循环时也不会丢掉整首的测量
            reportFreshMeasurement()
            nextReportAtSeconds = normalizer.freshDurationSeconds + PERIODIC_REPORT_SECONDS
        }
    }

    private fun applySeed(state: PlaybackVolumeNormalizationSnapshot) {
        normalizer.reset(handOver.of(state.generation) ?: state.seed, sampleRate, channelCount)
        appliedSeedRevision = state.seedRevision
        nextReportAtSeconds = PERIODIC_REPORT_SECONDS
    }

    private fun reportFreshMeasurement() {
        measurementReporter(appliedTrackKey, normalizer.freshMeasurement())
    }

    /** 后面轮到别的处理器了；再轮回来时，用它量到的接着调 */
    private fun leave() {
        if (appliedGeneration == Long.MIN_VALUE) return
        handOver.leave(appliedGeneration, normalizer.knownLoudness(sampleRate, channelCount))
        appliedGeneration = Long.MIN_VALUE
    }

    override fun onReset() {
        reportFreshMeasurement()
        leave()
        sampleRate = 0
        channelCount = 0
        normalizer.reset()
        appliedSeedRevision = Long.MIN_VALUE
        appliedTrackKey = null
        nextReportAtSeconds = PERIODIC_REPORT_SECONDS
    }

    private companion object {
        const val RESEED_WINDOW_SECONDS = 3f
        const val PERIODIC_REPORT_SECONDS = 30f
    }
}
