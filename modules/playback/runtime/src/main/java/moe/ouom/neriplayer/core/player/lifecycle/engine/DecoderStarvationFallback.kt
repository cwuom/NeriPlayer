@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle.engine

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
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
    private val requestMoment: ((PlaybackMoment?) -> Unit) -> Unit,
    private val usbExclusive: () -> Boolean = { false },
    private val detector: DecoderStarvationDetector = DecoderStarvationDetector()
) : AnalyticsListener {
    private var format: Format? = null
    private var platformDecoder: String? = null
    private var speed = 1f
    private var buffering = false
    private var confirming = false
    private var switchRequested = false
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
        switchRequested = false
        confirming = false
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

    /** 主线程忙过一阵后，排着队的事件带的是旧位置，等它们都处理完、位置也更新过，再算一次 */
    private fun checkProgress(eventTime: AnalyticsListener.EventTime) {
        if (confirming || !detector.isStarved(eventTime.realtimeMs, eventTime.steadyPositionMs(), speed)) return
        confirming = true
        requestMoment { moment ->
            confirming = false
            if (moment != null && detector.isStarved(moment.realtimeMs, moment.positionMs, speed)) switchToBundledDecoder()
        }
    }

    private fun switchToBundledDecoder() {
        val decoder = platformDecoder ?: return
        if (switchRequested || usbExclusive() || format?.canDecodeInApp() != true) return
        NPLogger.w(
            "NERI-PlaybackDecoder",
            "platform decoder cannot keep up, switching to bundled FFmpeg: decoder=$decoder, mime=${format?.sampleMimeType}"
        )
        // 刚关掉 USB 独占的歌还在用系统解码器，所以换过以后也要能再选一次；没有别的可选时每个解码器只试一次
        switchRequested = true
        engine.activateDecoderStarvationFallback()
        applyDecoderChoice()
    }
}

internal class PlaybackMoment(val realtimeMs: Long, val positionMs: Long)

/**
 * 缓冲满时播放线程一次能睡半秒，睡着时位置不更新，所以先叫醒它更新一次，再回到主线程交出结果；
 * 暂停或缓冲时结果是 null
 *
 * 时间在更新之前取，位置在更新之后读。中间不管耽搁多久，进度只会算快，不会把正常播放当成跟不上
 * 真的跟不上又正好差一点时可能这次没认出来，下次断音会再看；换错了却要到重启应用才能换回来
 */
internal fun ExoPlayer.requestPlaybackMoment(onResult: (PlaybackMoment?) -> Unit) {
    val playback = Handler(playbackLooper)
    createMessage { _, _ ->
        // 前面可能已经排着一次更新，Media3 会把两次合成一次提前做，所以时间在这里就要取好
        val realtimeMs = SystemClock.elapsedRealtime()
        // 处理完这条消息才会安排更新，再排两次才能排到更新后面
        playback.post { playback.post { Handler(applicationLooper).post { onResult(playbackMoment(realtimeMs)) } } }
    }.send()
}

private fun Player.playbackMoment(realtimeMs: Long): PlaybackMoment? =
    if (isPlaying) PlaybackMoment(realtimeMs, currentTimeline.steadyPositionMs(currentPeriodIndex, currentPosition)) else null

private fun AnalyticsListener.EventTime.steadyPositionMs(): Long {
    val index = currentMediaPeriodId?.let { currentTimeline.getIndexOfPeriod(it.periodUid) } ?: C.INDEX_UNSET
    return currentTimeline.steadyPositionMs(index, currentPlaybackPositionMs)
}

/** 直播电台的时间窗会一直往前移，同一处声音在窗口里的位置越来越小，换算成不受窗口影响的位置才能比较 */
private fun Timeline.steadyPositionMs(periodIndex: Int, positionMs: Long): Long =
    if (periodIndex !in 0 until periodCount) positionMs
    else positionMs - getPeriod(periodIndex, Timeline.Period()).positionInWindowMs

private const val FFMPEG_DECODER_PREFIX = "ffmpeg"
