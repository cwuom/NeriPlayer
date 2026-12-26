@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.engine.canDecodeInApp
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.policy.audio.DecoderStarvationDetector
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput

/**
 * 系统解码器每一帧都要在应用和系统服务之间来回传，内置 FFmpeg 在应用里直接解，
 * 模拟器上放 AAC 时整个应用的 CPU 占用只有原来的六分之一左右
 *
 * 有的手机切到后台后，系统解码器这条路跟不上，声音一卡一卡；
 * 发现这种情况就换成内置 FFmpeg，直到应用重启，免得来回切换又断一下
 */
internal class DecoderStarvationFallback(
    private val engine: PlayerEngineHandles,
    private val sampleThreadLoad: () -> Unit,
    private val applyDecoderChoice: () -> Unit,
    private val usbExclusive: () -> Boolean = { false },
    private val detector: DecoderStarvationDetector = DecoderStarvationDetector()
) : AnalyticsListener {
    private var format: Format? = null
    private var platformDecoder: String? = null
    private var speed = 1f
    private var buffering = false
    private var output: AudioEffectsOutput? = null

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        this.format = format
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long
    ) {
        platformDecoder = decoderName.takeUnless { it.startsWith(FFMPEG_DECODER_PREFIX, ignoreCase = true) }
        detector.reset()
    }

    override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (platformDecoder == decoderName) platformDecoder = null
    }

    /** 新歌要等地址解析和缓冲，真正开始出声时才有新音轨，从这里算起才准 */
    override fun onAudioTrackInitialized(
        eventTime: AnalyticsListener.EventTime,
        audioTrackConfig: AudioSink.AudioTrackConfig
    ) = detector.settle(eventTime.realtimeMs)

    override fun onPlaybackParametersChanged(
        eventTime: AnalyticsListener.EventTime,
        playbackParameters: PlaybackParameters
    ) {
        speed = playbackParameters.speed
        detector.reset()
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) =
        detector.reset()

    override fun onPlaybackSuppressionReasonChanged(
        eventTime: AnalyticsListener.EventTime,
        playbackSuppressionReason: Int
    ) = detector.reset()

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) = detector.settle(eventTime.realtimeMs)

    /** 换了耳机、音箱或蓝牙，声音会断一小段；设备没变时也会收到通知，不能跟着重新计数 */
    fun onRouteChanged(output: AudioEffectsOutput, nowMs: Long) {
        if (output == this.output) return
        this.output = output
        detector.settle(nowMs)
    }

    /** 声音完全放空时播放器会进缓冲状态，有的断音只有这一个信号；缓冲里报告的欠载是同一次断音 */
    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long
    ) {
        if (buffering) return
        onGap(eventTime)
        checkProgress(eventTime)
    }

    /**
     * 缓冲时的位置是播放线程当时留下的，主线程忙起来会晚很久才处理到，拿它和现在的时间比会显得落后，
     * 所以缓冲只记一次断音，等声音恢复再看进度
     */
    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        buffering = state == Player.STATE_BUFFERING
        when (state) {
            Player.STATE_BUFFERING -> onGap(eventTime)
            Player.STATE_READY -> checkProgress(eventTime)
            else -> detector.reset()
        }
    }

    private fun onGap(eventTime: AnalyticsListener.EventTime) {
        val related = detector.onGap(eventTime.realtimeMs, eventTime.steadyPositionMs(), eventTime.totalBufferedDurationMs)
        if (related) sampleThreadLoad()
    }

    private fun checkProgress(eventTime: AnalyticsListener.EventTime) {
        if (detector.isStarved(eventTime.realtimeMs, eventTime.steadyPositionMs(), speed)) switchToBundledDecoder()
    }

    private fun switchToBundledDecoder() {
        val decoder = platformDecoder ?: return
        if (usbExclusive() || format?.canDecodeInApp() != true || !engine.activateDecoderStarvationFallback()) return
        NPLogger.w(
            "NERI-PlaybackDecoder",
            "platform decoder cannot keep up, switching to bundled FFmpeg: decoder=$decoder, " +
                "mime=${format?.sampleMimeType}, keepsOffload=${engine.offloadKeptAfterStarvation}"
        )
        detector.reset()
        applyDecoderChoice()
    }
}

/** 直播电台的时间窗会一直往前移，同一处声音在窗口里的位置越来越小，换算成不受窗口影响的位置才能比较 */
private fun AnalyticsListener.EventTime.steadyPositionMs(): Long {
    val index = currentMediaPeriodId?.let { currentTimeline.getIndexOfPeriod(it.periodUid) } ?: C.INDEX_UNSET
    if (index == C.INDEX_UNSET) return currentPlaybackPositionMs
    return currentPlaybackPositionMs - currentTimeline.getPeriod(index, Timeline.Period()).positionInWindowMs
}

private const val FFMPEG_DECODER_PREFIX = "ffmpeg"
