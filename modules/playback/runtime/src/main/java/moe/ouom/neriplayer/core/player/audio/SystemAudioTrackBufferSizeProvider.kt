@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio

import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider

internal const val HIGH_RATE_PCM_SAMPLE_RATE_HZ = 176_400
private const val STANDARD_PCM_BUFFER_SECONDS = 1L
private const val HIGH_RATE_PCM_BUFFER_SECONDS = 2L
private const val PCM_BUFFER_HEADROOM_FACTOR = 2L
private const val DEVICE_MINIMUM_FACTOR = 4L
private const val MAX_DEVICE_BUFFER_MS = 750L
private const val PCM_BUFFER_BUDGET_BYTES = 4 * 1024 * 1024

internal object SystemAudioTrackBufferSizeProvider :
    DefaultAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder()) {
    override fun getPcmBufferSizeInBytes(
        minBufferSizeInBytes: Int,
        samplingRate: Int,
        frameSize: Int
    ): Int {
        val minSeconds = if (samplingRate >= HIGH_RATE_PCM_SAMPLE_RATE_HZ) {
            HIGH_RATE_PCM_BUFFER_SECONDS
        } else {
            STANDARD_PCM_BUFFER_SECONDS
        }
        // Media3 默认固定给半秒，不看设备要求的最小值。要求高的设备（多半是蓝牙）更容易断流，仍按它的倍数留
        val deviceFrames = minOf(
            minBufferSizeInBytes * DEVICE_MINIMUM_FACTOR / frameSize,
            samplingRate * MAX_DEVICE_BUFFER_MS / 1_000
        )
        // 动态调度会用掉一部分已写入的音频，再留出一次延迟供数的余量
        val targetFrames = maxOf(samplingRate * minSeconds, deviceFrames * PCM_BUFFER_HEADROOM_FACTOR)
        val budgetFrames = PCM_BUFFER_BUDGET_BYTES.toLong() / frameSize
        return (minOf(targetFrames, budgetFrames) * frameSize).toInt()
    }
}
