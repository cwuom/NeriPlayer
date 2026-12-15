@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.math.min

// 蓝牙切换时曾在 1 秒缓冲、500 ms 补数间隔下欠载，将最长等待缩至原来的四分之一
private const val BLUETOOTH_PCM_MAX_WAIT_US = 125_000L

/**
 * 动态调度会让播放线程按音频缓冲余量休眠，PCM 会成批送达
 * 可视化和高采样率系统输出需要更频繁地补数，调度间隔最多 10 ms
 */
internal class SteadyFeedAudioRenderer(
    renderer: Renderer,
    private val steadyFeedRequired: () -> Boolean,
    private val bluetoothPcmOutput: () -> Boolean,
    highRateSystemOutput: () -> Boolean,
) : ForwardingRenderer(renderer) {
    private var requestedWaitUs = Renderer.DEFAULT_DURATION_TO_PROGRESS_US
    private val timing = PlaybackCallTiming(
        operation = "renderer.render",
        enabled = { NPLogger.isFileLoggingEnabled && highRateSystemOutput() },
        details = { " requestedWaitUs=$requestedWaitUs" }
    )

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        timing.measure { super.render(positionUs, elapsedRealtimeUs) }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        timing.reset()
        super.resetPosition(positionUs, sampleStreamIsResetToKeyFrame)
    }

    override fun stop() {
        timing.reset()
        super.stop()
    }

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        steadyFeedDurationToProgressUs(
            rendererDurationUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs),
            steadyFeedRequired = steadyFeedRequired(),
            bluetoothPcmOutput = bluetoothPcmOutput(),
        ).also { requestedWaitUs = it }
}

internal fun steadyFeedDurationToProgressUs(
    rendererDurationUs: Long,
    steadyFeedRequired: Boolean,
    bluetoothPcmOutput: Boolean = false
): Long = when {
    steadyFeedRequired -> min(rendererDurationUs, Renderer.DEFAULT_DURATION_TO_PROGRESS_US)
    bluetoothPcmOutput -> min(rendererDurationUs, BLUETOOTH_PCM_MAX_WAIT_US)
    else -> rendererDurationUs
}
