package moe.ouom.neriplayer.core.player.karaoke

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** 一个窗口最多这么多帧（约 24 秒）和这么多个频谱点，防止写错的清单让每块缓冲占用上百 MB 内存 */
private const val MAX_WINDOW_FRAMES = 1 shl 20
private const val MAX_SPECTRUM_CELLS = 1 shl 21

/** 模型约定的频谱布局，随发布清单下发；默认值对应当前训练出的模型 */
internal data class KaraokeStftLayout(
    val sampleRate: Int = 44_100,
    val fftSize: Int = 4096,
    val hop: Int = 1024,
    val bins: Int = 2048,
    val frames: Int = 256
) {
    /** 一个推理窗口的采样帧数 */
    val windowFrames: Int get() = (frames - 1) * hop

    /** 相邻两帧至少要重叠一半，否则逆变换在帧与帧的交界处还原不出波形 */
    val isUsable: Boolean
        get() = fftSize in 16..65_536 && fftSize and (fftSize - 1) == 0 && hop in 1..fftSize / 2 &&
            bins in 1..fftSize / 2 && frames in 2..4096 && windowFrames in fftSize / 2 + 1..MAX_WINDOW_FRAMES &&
            bins * frames <= MAX_SPECTRUM_CELLS
}

/** 已安装并可以载入的模型 */
internal data class KaraokeModelSpec(
    val id: String,
    val file: File,
    val layout: KaraokeStftLayout,
    val runtimeDirectory: File
)

/** 设置侧发布、播放线程和推理线程只读的快照 */
internal class KaraokeRuntimeSnapshot(
    val enabled: Boolean = false,
    val gains: MixGains = MixGains.Unity,
    val model: KaraokeModelSpec? = null,
    val tuning: KaraokeTuning = KaraokeTuning(),
    val blocker: KaraokeBlocker? = null
) {
    /** 需要真正做分离；两路都是原始响度时输出与原曲相同，不必计算 */
    val wanted: Boolean
        get() = enabled && model != null && blocker == null && !gains.isUnity
}

internal object KaraokeRuntimeState {
    private val snapshot = AtomicReference(KaraokeRuntimeSnapshot())
    private val mutableStats = MutableStateFlow(KaraokeRuntimeStats())

    val stats: StateFlow<KaraokeRuntimeStats> = mutableStats.asStateFlow()

    /** 开播或跳转后最多等第一段分离结果多久，由推理线程按实测速度更新 */
    @Volatile
    var holdTimeoutMs: Long = DEFAULT_HOLD_TIMEOUT_MS

    fun current(): KaraokeRuntimeSnapshot = snapshot.get()

    fun publish(next: KaraokeRuntimeSnapshot) {
        snapshot.set(next)
    }

    fun updateStats(transform: (KaraokeRuntimeStats) -> KaraokeRuntimeStats) {
        mutableStats.update(transform)
    }

    const val DEFAULT_HOLD_TIMEOUT_MS = 1_200L
}
