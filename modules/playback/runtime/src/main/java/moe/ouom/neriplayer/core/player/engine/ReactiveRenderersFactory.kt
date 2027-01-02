package moe.ouom.neriplayer.core.player.engine

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.player/ReactiveRenderersFactory
 * Updated: 2025/8/16
 */


import moe.ouom.neriplayer.core.player.audio.processing.StereoBalanceAudioProcessor
import moe.ouom.neriplayer.core.player.audio.loudness.ReplayGainTagAudioSink
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessHandOver
import moe.ouom.neriplayer.core.player.audio.processing.VolumeNormalizationAudioProcessor
import android.content.Context
import android.media.AudioTrack
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.SystemAudioTrackBufferSizeProvider
import moe.ouom.neriplayer.core.player.audio.chain.AudioChain
import moe.ouom.neriplayer.core.player.audio.chain.AudioChainSink
import moe.ouom.neriplayer.core.player.audio.output.SystemAudioOffload
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsAudioSink
import moe.ouom.neriplayer.core.player.audio.output.LiveSoundAudioSink
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntime
import moe.ouom.neriplayer.core.player.karaoke.sink.KaraokeAudioSink
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialAudioSink
import moe.ouom.neriplayer.core.player.usb.PlayerManagerUsbExclusiveHostPort
import moe.ouom.neriplayer.core.player.usb.sink.UsbExclusiveAudioSink
import moe.ouom.neriplayer.core.player.audio.reactive.AudioReactive
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自定义 RenderersFactory:
 * - 注入 TeeAudioProcessor 将 PCM 能量送入 AudioReactive, 供可视化/背景特效使用
 * - 仅对 FLAC/ALAC 优先使用内置 FFmpeg, 避免部分设备的平台解码器将有效比特流过早标记为结束,
 *   或像 c2.qti.alac.sw.decoder 那样声明支持却在送入数据时解码失败
 * - 打开兼容播放模式后, 常见的有损格式也改用内置 FFmpeg, 不再经过手机自带的解码器
 */
@UnstableApi
open class ReactiveRenderersFactory(
    context: Context,
    private val onTrackPlayback: ((AudioTrack, Boolean) -> Unit)? = null
) : DefaultRenderersFactory(context) {
    private var forceFfmpegPcm16Output = true
    private lateinit var usbExclusiveAudioSink: UsbExclusiveAudioSink
    private var systemOffload: SystemAudioOffload? = null
    private var decoderStarved: () -> Boolean = { false }

    /** [starved] 返回 true 后，和用户打开兼容播放模式一样改用内置 FFmpeg */
    internal fun setDecoderStarvation(starved: () -> Boolean) = apply {
        decoderStarved = starved
    }

    internal fun setSystemAudioOffload(policy: SystemAudioOffload) = apply {
        systemOffload = policy
    }

    init {
        val ffmpegPreferredMimeTypes = FFMPEG_PREFERRED_AUDIO_MIME_TYPES.decodableByFfmpeg()
        if (ffmpegPreferredMimeTypes.isNotEmpty()) {
            setMediaCodecSelector(
                FfmpegPreferredMediaCodecSelector(
                    delegate = MediaCodecSelector.DEFAULT,
                    ffmpegPreferredMimeTypes = ffmpegPreferredMimeTypes,
                    compatibleMimeTypes = COMPATIBLE_PLAYBACK_MIME_TYPES.decodableByFfmpeg(),
                    compatiblePlayback = {
                        decoderStarved() || PlayerManager.playerPreferences.output.compatiblePlaybackEnabled
                    }
                )
            )
            NPLogger.i(
                "NERI-Player",
                "Decoder policy: prefer bundled FFmpeg over platform MediaCodec for $ffmpegPreferredMimeTypes"
            )
        } else {
            NPLogger.w(
                "NERI-Player",
                "Bundled FFmpeg cannot decode FLAC or ALAC; keep platform MediaCodec"
            )
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        val platformRendererIndex = out.indexOfFirst { it is MediaCodecAudioRenderer }
        if (platformRendererIndex >= 0) {
            out[platformRendererIndex] = PlatformAudioRenderer(
                context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink
            )
        }
        val ffmpegRendererIndex = out.indexOfFirst { it is FfmpegAudioRenderer }
        if (ffmpegRendererIndex >= 0) {
            val input = FfmpegInput()
            val ffmpeg = FfmpegAudioRenderer(
                eventHandler,
                eventListener,
                FfmpegPcm16AudioSink(
                    delegate = audioSink,
                    shouldForcePcm16 = {
                        (forceFfmpegPcm16Output || input.lossy) && !PlayerManager.usbExclusivePlaybackEnabled
                    }
                )
            )
            out[ffmpegRendererIndex] = FfmpegInputRenderer(ffmpeg, input)
        }
        val outputSink = usbExclusiveAudioSink
        for (index in out.indices) {
            if (out[index].trackType != C.TRACK_TYPE_AUDIO) continue
            out[index] = SteadyFeedAudioRenderer(
                out[index],
                steadyFeedRequired = { AudioReactive.enabled || outputSink.isPlayingHighRateSystemPcm() },
                bluetoothPcmOutput = {
                    outputSink.isPlayingSystemPcm() && AudioEffectsRuntimeState.current().route == AudioOutputRoute.BLUETOOTH
                },
                highRateSystemOutput = outputSink::isPlayingHighRateSystemPcm
            )
        }
    }

    private fun reportTrackPlayback(track: AudioTrack, playing: Boolean) {
        systemOffload?.onTrackPlayback(track, playing)
        onTrackPlayback?.invoke(track, playing)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        forceFfmpegPcm16Output = !enableFloatOutput
        val spatialOutput = AtomicBoolean()
        // 空间音频开着时由它自己调音量，开关时两边接着用同一份测量
        val loudness = LoudnessHandOver()
        val volumeNormalization = VolumeNormalizationAudioProcessor(alreadyLeveled = spatialOutput::get, handOver = loudness)
        val balance = StereoBalanceAudioProcessor()
        val tee = TeeAudioProcessor(AudioReactive.teeSink)
        val outputProvider = AudioTrackAudioOutputProvider.Builder(context.applicationContext)
            .setAudioTrackBufferSizeProvider(SystemAudioTrackBufferSizeProvider)
            .build()
        val fallbackSink = DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(TimedHighRatePcmOutputProvider(outputProvider, ::reportTrackPlayback))
            .setAudioProcessorChain(SpeedPitchAudioProcessorChain(volumeNormalization, balance, tee))
            .setEnableFloatOutput(enableFloatOutput)
            // 优先使用 Media3 的音频处理链, 避免部分设备在极低倍速下
            // 走平台 AudioTrack PlaybackParams 时出现明显电音/颗粒化失真
            .setEnableAudioOutputPlaybackParameters(false)
            .build()
        val systemSink = object : ForwardingAudioSink(fallbackSink) {
            // Media3 只从未包装的 AudioTrack provider 查询路由能力
            override fun getAudioCapabilities() = outputProvider.audioCapabilities

            override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) = super.configure(audioSinkConfig.withPlayableChannels())
        }
        // 紧贴系统输出：独占 USB 输出时声音不经过这里，前面的音效都按双声道算完了
        val spatialSink = if (SpatialAudio.supported()) {
            SpatialAudioSink(
                systemSink, SpatialAudio.sinkHost, leveling = VolumeNormalizationAudioProcessor(handOver = loudness), onSurround = spatialOutput::set
            )
        } else {
            systemSink
        }
        val usbSink = UsbExclusiveAudioSink(
            context.applicationContext,
            spatialSink,
            host = PlayerManagerUsbExclusiveHostPort,
            systemOffload = systemOffload
        )
        usbExclusiveAudioSink = usbSink
        val effectsSink = AudioEffectsAudioSink(
            LiveSoundAudioSink(usbSink), usbNativeOutputActive = usbSink::isNativeOutputActive, spatialOutputActive = spatialOutput::get
        )
        val chainSink = AudioChainSink(effectsSink, AudioChain.link, usbNativeOutputActive = usbSink::isNativeOutputActive)
        return ReplayGainTagAudioSink(KaraokeAudioSink(chainSink, KaraokeRuntime))
    }
}

@UnstableApi
internal class FfmpegPcm16AudioSink(
    delegate: AudioSink,
    private val shouldForcePcm16: () -> Boolean
) : ForwardingAudioSink(delegate) {
    override fun supportsFormat(format: Format): Boolean {
        return (!shouldForcePcm16() || !format.isFloatPcm()) && super.supportsFormat(format)
    }

    override fun getFormatSupport(format: Format): Int {
        return if (shouldForcePcm16() && format.isFloatPcm()) {
            SINK_FORMAT_UNSUPPORTED
        } else {
            super.getFormatSupport(format)
        }
    }

    private fun Format.isFloatPcm(): Boolean {
        return sampleMimeType == MimeTypes.AUDIO_RAW &&
            pcmEncoding == C.ENCODING_PCM_FLOAT
    }
}

/** FFmpeg 正在解的歌，只在播放线程上读写 */
internal class FfmpegInput {
    var lossy = false
        private set

    fun onFormats(formats: Array<out Format>) {
        lossy = formats.any { it.sampleMimeType in COMPATIBLE_PLAYBACK_MIME_TYPES }
    }
}

/**
 * 高解析输出打开时 FFmpeg 会给出浮点 PCM，Media3 对浮点不做变速变调
 *
 * 有损格式由手机解码时本来就是 16 位，换成 FFmpeg 后也要一样，不然倍速和一起听的对齐会失效
 */
@UnstableApi
internal class FfmpegInputRenderer(renderer: Renderer, private val input: FfmpegInput) : ForwardingRenderer(renderer) {
    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<out Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) {
        input.onFormats(formats)
        super.enable(
            configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId
        )
    }

    override fun replaceStream(
        formats: Array<out Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) {
        input.onFormats(formats)
        super.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }
}

internal val FFMPEG_PREFERRED_AUDIO_MIME_TYPES = listOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC)

internal val COMPATIBLE_PLAYBACK_MIME_TYPES =
    listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)

@UnstableApi
private fun List<String>.decodableByFfmpeg(): Set<String> = filterTo(linkedSetOf()) { mimeType ->
    runCatching {
        FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType)
    }.getOrElse { error ->
        NPLogger.w(
            "NERI-Player",
            "FFmpeg $mimeType decoder probe failed; keep platform decoder",
            error
        )
        false
    }
}

/** 选择器只看得到 MIME，分不清同一种 MIME 里内置 FFmpeg 解不了的格式，所以在知道完整格式的地方再选一次 */
@UnstableApi
private class PlatformAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    selector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    audioSink: AudioSink
) : MediaCodecAudioRenderer(
    context, codecAdapterFactory, selector, enableDecoderFallback, eventHandler, eventListener, audioSink
) {
    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        super.supportsFormat(mediaCodecSelector.forFormat(format), format)

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean
    ): List<MediaCodecInfo> = super.getDecoderInfos(mediaCodecSelector.forFormat(format), format, requiresSecureDecoder)
}

@UnstableApi
internal fun MediaCodecSelector.forFormat(format: Format): MediaCodecSelector =
    if (format.isXheAac()) MediaCodecSelector.DEFAULT else this

internal fun Format.canDecodeInApp(): Boolean = sampleMimeType in COMPATIBLE_PLAYBACK_MIME_TYPES && !isXheAac()

/** xHE-AAC 的 MIME 和普通 AAC 一样，但只有手机自带的解码器能解 */
private fun Format.isXheAac(): Boolean = codecs?.trim().equals(XHE_AAC_CODEC, ignoreCase = true)

private const val XHE_AAC_CODEC = "mp4a.40.42"

@UnstableApi
internal class FfmpegPreferredMediaCodecSelector(
    private val delegate: MediaCodecSelector,
    private val ffmpegPreferredMimeTypes: Set<String>,
    private val compatibleMimeTypes: Set<String> = emptySet(),
    private val compatiblePlayback: () -> Boolean = { false }
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ) = if (usesFfmpeg(mimeType)) {
        emptyList()
    } else {
        delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder
        )
    }

    private fun usesFfmpeg(mimeType: String): Boolean =
        ffmpegPreferredMimeTypes.any { it.equals(mimeType, ignoreCase = true) } ||
            compatiblePlayback() && compatibleMimeTypes.any { it.equals(mimeType, ignoreCase = true) }
}
