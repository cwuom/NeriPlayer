@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio.output

import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import java.util.concurrent.ConcurrentHashMap

// 直通不经过卸载模式选择，在关闭卸载或需要 PCM 时也会绕过解码器
internal fun Format.blocksPassthrough(): Boolean =
    sampleMimeType == MimeTypes.AUDIO_AAC || sampleMimeType == MimeTypes.AUDIO_MPEG

/** 只对经 Media3 确认的系统卸载开放 AAC 和 MP3，故障按输出类别和编码在进程内隔离 */
internal class SystemAudioOffload(
    private val requiresPcm: () -> Boolean,
    private val route: () -> AudioOutputRoute = { AudioEffectsRuntimeState.current().route },
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val model: String? = Build.MODEL
) {
    private data class Output(val route: AudioOutputRoute, val mime: String?)

    private val failed = ConcurrentHashMap.newKeySet<Output>()

    fun supportFor(format: Format, sink: AudioSink): AudioOffloadSupport {
        if (sdk < 29 || requiresPcm() || !format.blocksPassthrough()) return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        if (format.sampleRate <= 0 || format.channelCount !in 1..2 || format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
        val output = Output(route(), format.sampleMimeType)
        if (output in failed || knownFailure(output)) return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        return try {
            val support = sink.getFormatOffloadSupport(format)
            val needsTrimming = format.encoderDelay != 0 || format.encoderPadding != 0
            if (needsTrimming && !support.isGaplessSupported) AudioOffloadSupport.DEFAULT_UNSUPPORTED else support
        } catch (error: RuntimeException) {
            failed.add(output)
            NPLogger.w("NERI-Offload", "capability query failed for $output", error)
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
    }

    // 只保留 #433 和 #449 中有实际故障报告的型号、编码和扬声器组合
    private fun knownFailure(output: Output): Boolean {
        if (output.route != AudioOutputRoute.SPEAKER) return false
        return when (model?.trim()?.uppercase()) {
            "V2505A", "IQOO 15" -> output.mime == MimeTypes.AUDIO_AAC
            "V1838A", "VIVO V1838A" -> output.mime == MimeTypes.AUDIO_MPEG
            else -> false
        }
    }

    private fun failedOutput(format: Format): Output? =
        if (format.blocksPassthrough()) Output(route(), format.sampleMimeType) else null

    // 播放线程可能先于看门狗登记故障，已禁用的组合仍然满足局部回退条件
    internal fun disable(format: Format): Boolean {
        val output = failedOutput(format) ?: return false
        failed.add(output)
        return true
    }

    /** 输出错误上报后保留当前媒体重试一次，沿用播放器已有的位置和暂停意图 */
    fun retryAsPcm(error: PlaybackException, player: Player): Boolean {
        val format = when (val cause = error.cause) {
            is AudioSink.ConfigurationException -> cause.format
            is AudioSink.InitializationException -> cause.format
            is AudioSink.WriteException -> cause.format
            else -> return false
        }
        val output = failedOutput(format) ?: return false
        // 只有首次登记故障的一方可以主动重试，避免和 Media3 的重新选轨重复
        if (!failed.add(output) || player.currentMediaItem == null) return false
        return try {
            player.prepare()
            true
        } catch (failure: RuntimeException) {
            NPLogger.w("NERI-Offload", "PCM retry failed", failure)
            false
        }
    }
}

internal inline fun <T> SystemAudioOffload?.watchSystemWrite(write: () -> T): T = try {
    write()
} catch (error: AudioSink.InitializationException) {
    if (error.isRecoverable) this?.disable(error.format)
    throw error
} catch (error: AudioSink.WriteException) {
    if (error.isRecoverable) this?.disable(error.format)
    throw error
}
