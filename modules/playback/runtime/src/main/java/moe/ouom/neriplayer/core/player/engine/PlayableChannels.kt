@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink

/**
 * 去掉手机放不了的声道位置，改由 Media3 按声道数选
 *
 * Media3 从 1.11 起照搬文件里写的声道位置。单声道录音常标成“前中置”，系统却要求左前和右前必须都在，
 * 打开输出时直接报错，整首歌没有声音。去掉以后和 1.10 一样，只看声道数。手机能放的多声道位置原样保留
 */
internal fun AudioSink.AudioSinkConfig.withPlayableChannels(): AudioSink.AudioSinkConfig =
    if (format.isRefusedLayout() && format.fitsLayoutByCount()) withFormat(format.buildUpon().setChannelMask(Format.NO_VALUE).build()) else this

/** Media3 不能在现成的配置里换格式，只能另建一份，其余几项照抄 */
internal fun AudioSink.AudioSinkConfig.withFormat(format: Format): AudioSink.AudioSinkConfig =
    AudioSink.AudioSinkConfig.Builder(format)
        .setPreferredBufferSizeOverride(preferredBufferSizeOverride)
        .setOutputChannelMapping(outputChannelMapping)
        .setTimeline(timeline)
        .setMediaPeriodId(mediaPeriodId)
        .build()

/** 采样率和位深用哪个都行，这里只看声道位置能不能用 */
private fun Format.isRefusedLayout(): Boolean =
    sampleMimeType == MimeTypes.AUDIO_RAW && channelMask != Format.NO_VALUE &&
        AudioTrack.getMinBufferSize(48_000, channelMask, AudioFormat.ENCODING_PCM_16BIT) == AudioTrack.ERROR_BAD_VALUE

/** 安卓 11 及更早没有高处的声道，去掉位置以后 Media3 会拿 8 声道去放 10 声道的数据，每帧都错位，放出来全是噪音。这种文件不动它，仍旧放不了 */
private fun Format.fitsLayoutByCount(): Boolean =
    Integer.bitCount(Util.getAudioTrackChannelConfig(channelCount)) == channelCount
