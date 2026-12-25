@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio.output

import android.media.AudioTrack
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
import moe.ouom.neriplayer.core.player.audio.effects.fromDeviceType
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

// 直通不经过卸载模式选择，在关闭卸载或需要 PCM 时也会绕过解码器
internal fun Format.blocksPassthrough(): Boolean =
    sampleMimeType == MimeTypes.AUDIO_AAC || sampleMimeType == MimeTypes.AUDIO_MPEG

/** 只对经 Media3 确认的系统卸载开放 AAC 和 MP3，故障按输出类别和编码在进程内隔离 */
internal class SystemAudioOffload(
    private val requiresPcm: () -> Boolean,
    private val route: () -> AudioOutputRoute = { AudioEffectsRuntimeState.current().route },
    private val sdk: Int = Build.VERSION.SDK_INT,
    manufacturer: String? = Build.MANUFACTURER
) {
    // vivo 和 iQOO 已有多款机型反馈放不出 AAC 或 MP3（#433 的 V2505A 没有声音，#449 的 V1838A 一直卡在加载）。
    // 只是没有声音、进度照走时看门狗发现不了，按型号逐个排除总会漏掉下一款，所以整个品牌都由应用解码
    private val brokenVendor = manufacturer?.trim().equals("vivo", ignoreCase = true)

    private data class Output(val route: AudioOutputRoute, val mime: String?)

    private val failed = ConcurrentHashMap.newKeySet<Output>()
    private val pending = Collections.synchronizedMap(WeakHashMap<Exception, Output>())
    private val activeTrack = AtomicReference<AudioTrack?>()

    fun onTrackPlayback(track: AudioTrack, playing: Boolean) {
        if (playing) activeTrack.set(track) else activeTrack.compareAndSet(track, null)
    }

    internal fun playingTrack(): AudioTrack? = activeTrack.get()

    internal fun currentRoute(): AudioOutputRoute = route()

    fun supportFor(format: Format, sink: AudioSink): AudioOffloadSupport {
        if (sdk < 29 || brokenVendor || requiresPcm() || !format.blocksPassthrough()) return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        if (format.sampleRate <= 0 || format.channelCount !in 1..2 || format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
        val output = Output(route(), format.sampleMimeType)
        if (output in failed) return AudioOffloadSupport.DEFAULT_UNSUPPORTED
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

    internal fun exclusionsChanged(previous: AudioOutputRoute): Boolean {
        val current = route()
        if (current == previous) return false
        fun changed(mime: String) = (Output(previous, mime) in failed) != (Output(current, mime) in failed)
        return changed(MimeTypes.AUDIO_AAC) || changed(MimeTypes.AUDIO_MPEG)
    }

    // 只在失败时查询音轨，避免正常写入频繁跨进程读取系统路由
    private fun trackRoute(track: AudioTrack?): AudioOutputRoute? {
        if (track == null) return null
        return try {
            if (Build.VERSION.SDK_INT >= 36) {
                track.routedDevices.firstNotNullOfOrNull { AudioOutputRoute.fromDeviceType(it.type) }
            } else {
                track.routedDevice?.let { AudioOutputRoute.fromDeviceType(it.type) }
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    internal fun recordFailure(error: Exception, track: AudioTrack?, before: AudioOutputRoute) {
        val format = when (error) {
            is AudioSink.ConfigurationException -> error.format
            is AudioSink.InitializationException -> error.format
            is AudioSink.WriteException -> error.format
            else -> return
        }
        if (!format.blocksPassthrough()) return
        val route = if (error is AudioSink.WriteException) trackRoute(track) ?: before else before
        val output = Output(route, format.sampleMimeType)
        if (error is AudioSink.InitializationException && error.isRecoverable ||
            error is AudioSink.WriteException && error.isRecoverable
        ) {
            failed.add(output)
        } else {
            // 主线程收到错误时输出可能已切换，按原异常找回写入时的设备
            pending[error] = output
        }
    }

    // 播放线程可能先于看门狗登记故障，已禁用的组合仍然满足局部回退条件
    internal fun disable(format: Format): Boolean {
        if (!format.blocksPassthrough()) return false
        failed.add(Output(trackRoute(playingTrack()) ?: route(), format.sampleMimeType))
        return true
    }

    /** 输出错误上报后保留当前媒体重试一次，沿用播放器已有的位置和暂停意图 */
    fun retryAsPcm(error: PlaybackException, player: Player): Boolean {
        val cause = error.cause as? Exception ?: return false
        val output = pending.remove(cause) ?: return false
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

internal inline fun <T> SystemAudioOffload?.watchSystemWrite(write: () -> T): T {
    if (this == null) return write()
    val track = playingTrack()
    val before = currentRoute()
    return try {
        write()
    } catch (error: Exception) {
        recordFailure(error, track, before)
        throw error
    }
}
