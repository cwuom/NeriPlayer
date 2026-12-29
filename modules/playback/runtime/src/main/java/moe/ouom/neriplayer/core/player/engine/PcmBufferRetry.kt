@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider

/** 系统可能分不出这么大的缓冲，超过时值得用小一点的再试 */
private const val LARGE_BUFFER_BYTES = 1_000_000

/**
 * 系统分不出这么大的 PCM 缓冲时减半再试，都不行就报第一次的错
 *
 * Media3 从 1.11 起最少留一秒，高采样率的一秒已经超过 1 MB，分不到就放不出声。
 * 这里照以前的规则减，[open] 收到的就是这一次真正要的大小
 */
internal fun openHalvingPcmBuffer(
    config: AudioOutputProvider.OutputConfig,
    open: (AudioOutputProvider.OutputConfig) -> AudioOutput
): AudioOutput = try {
    open(config)
} catch (failure: AudioOutputProvider.InitializationException) {
    val smaller = config.withHalfOfLargePcmBuffer() ?: throw failure
    runCatching { openHalvingPcmBuffer(smaller, open) }.getOrElse { retryFailure ->
        failure.addSuppressed(retryFailure)
        throw failure
    }
}

private fun AudioOutputProvider.OutputConfig.withHalfOfLargePcmBuffer(): AudioOutputProvider.OutputConfig? {
    if (!Util.isEncodingLinearPcm(encoding) || bufferSize <= LARGE_BUFFER_BYTES) return null
    val frameSize = Util.getPcmFrameSize(encoding, Integer.bitCount(channelMask))
    return buildUpon().setBufferSize(Util.ceilDivide(bufferSize / 2, frameSize) * frameSize).build()
}
