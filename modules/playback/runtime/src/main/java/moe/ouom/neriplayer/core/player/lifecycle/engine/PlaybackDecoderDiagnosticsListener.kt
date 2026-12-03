@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.Format
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.updateNeteaseInputFormat

/** 解码器与音频输出的诊断日志；网易云的实际输入格式也在这里回填 */
internal class PlaybackDecoderDiagnosticsListener(
    private val manager: PlayerManager
) : AnalyticsListener {
    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        NPLogger.i(
            "NERI-PlaybackDecoder",
            "audio input format: sampleMimeType=${format.sampleMimeType}, " +
                "containerMimeType=${format.containerMimeType}, codecs=${format.codecs}, " +
                "sampleRate=${format.sampleRate}, channels=${format.channelCount}, " +
                "pcmEncoding=${format.pcmEncoding}"
        )
        manager.updateNeteaseInputFormat(eventTime, format)
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long
    ) {
        NPLogger.i(
            "NERI-PlaybackDecoder",
            "audio decoder initialized: name=$decoderName, " +
                "durationMs=$initializationDurationMs"
        )
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long
    ) {
        NPLogger.w(
            "NERI-PlaybackDecoder",
            "audio underrun: bufferSize=$bufferSize, bufferMs=$bufferSizeMs, " +
                "elapsedSinceFeedMs=$elapsedSinceLastFeedMs, " +
                "bufferedMs=${eventTime.totalBufferedDurationMs}"
        )
    }

    override fun onAudioSinkError(
        eventTime: AnalyticsListener.EventTime,
        audioSinkError: Exception
    ) {
        NPLogger.e(
            "NERI-PlaybackDecoder",
            "audio sink error: type=${audioSinkError::class.java.simpleName}, " +
                "message=${audioSinkError.playbackDiagnosticSummary()}"
        )
    }

    override fun onAudioCodecError(
        eventTime: AnalyticsListener.EventTime,
        audioCodecError: Exception
    ) {
        NPLogger.e(
            "NERI-PlaybackDecoder",
            "audio codec error: type=${audioCodecError::class.java.simpleName}, " +
                "message=${audioCodecError.playbackDiagnosticSummary()}"
        )
    }

    override fun onAudioDecoderReleased(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String
    ) {
        NPLogger.i(
            "NERI-PlaybackDecoder",
            "audio decoder released: name=$decoderName"
        )
    }
}

private fun Throwable.playbackDiagnosticSummary(): String {
    return message
        ?.replace(Regex("https?://\\S+"), "<redacted-url>")
        ?.replace('\n', ' ')
        ?.take(240)
        .orEmpty()
}
