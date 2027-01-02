package moe.ouom.neriplayer.core.player.karaoke

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorRuntime
import moe.ouom.neriplayer.core.player.karaoke.assets.hasCompiledNetwork
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** 一个窗口最多这么多帧（约 24 秒）和这么多个频谱点，防止写错的清单让每块缓冲占用上百 MB 内存 */
private const val MAX_WINDOW_FRAMES = 1 shl 20
private const val MAX_SPECTRUM_CELLS = 1 shl 21

private const val CD_RATE = 44_100
private const val DVD_RATE = 48_000

/** 原生 FFT 支持 2^k 点和不小于 280 的 35 * 2^k 点；35 / 32 与 48 / 44.1 只差 0.5% */
private const val DVD_FFT_FACTOR = 35
private const val CD_FFT_FACTOR = 32
private const val MIN_DVD_FFT = 280

private fun isFftSize(size: Int): Boolean {
    val odd = size shr size.countTrailingZeroBits()
    return odd == 1 || (odd == DVD_FFT_FACTOR && size >= MIN_DVD_FFT)
}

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
        get() = fftSize in 16..65_536 && isFftSize(fftSize) && hop in 1..fftSize / 2 &&
            bins in 1..fftSize / 2 && frames in 2..4096 && windowFrames in fftSize / 2 + 1..MAX_WINDOW_FRAMES &&
            bins * frames <= MAX_SPECTRUM_CELLS

    /**
     * 同一个模型处理 rate 采样率的音频时用的布局
     *
     * 模型只认识每个频点对应多少赫兹、相邻两帧隔多少毫秒。48 kHz 的音频把 FFT 长度和帧移按比例放大，
     * 这两个含义就保持不变，既不用重采样，也不会像直接送入那样让整个频谱偏移 9%、分离变差
     * 放大后不受支持的布局仍按原样直接送入：分离差一些，但模型还能用
     */
    fun at(rate: Int): KaraokeStftLayout {
        if (sampleRate != CD_RATE || rate != DVD_RATE || fftSize % CD_FFT_FACTOR != 0) return this
        val scaled = copy(
            sampleRate = rate,
            fftSize = fftSize / CD_FFT_FACTOR * DVD_FFT_FACTOR,
            hop = (hop.toDouble() * DVD_RATE / CD_RATE).roundToInt()
        )
        return if (scaled.isUsable) scaled else this
    }
}

/** 同一个模型用加速处理器算时：权重、已安装的运行库和它所在的目录 */
internal data class KaraokeAcceleratorSpec(
    val file: File,
    val directory: File,
    val runtime: KaraokeAcceleratorRuntime,
    val memoryMb: Int = 0,
    /** 要在手机上编译时，编译好的网络放在哪里 */
    val networks: File? = null
) {
    /** 还没在这台手机上编译过；要读盘，载入以后不用再问 */
    val needsSetup: Boolean get() = networks != null && !hasCompiledNetwork(networks)

    /** 编译要多占的内存 */
    val setupMemoryMb: Int get() = runtime.setup?.takeIf { needsSetup }?.memoryMb(file.length()) ?: 0
}

/** 已安装并可以载入的模型 */
internal data class KaraokeModelSpec(
    val id: String,
    val file: File,
    val layout: KaraokeStftLayout,
    val runtimeDirectory: File,
    /** 在 CPU 上运行时额外占用的内存，0 表示未知 */
    val memoryMb: Int = 0,
    /** 不为空时用加速处理器计算 */
    val accelerated: KaraokeAcceleratorSpec? = null
) {
    val workingMemoryMb: Int get() = accelerated?.memoryMb ?: memoryMb

    /** 载入时最多要占多少；在手机上现场编译网络时比平时多得多 */
    val loadingMemoryMb: Int get() = maxOf(workingMemoryMb, accelerated?.setupMemoryMb ?: 0)

    /** 换处理器不换权重，已经算好的人声可以接着用，不必从头再算 */
    val weights: KaraokeModelSpec get() = if (accelerated == null) this else copy(accelerated = null)
}

/** 设置侧发布、播放线程和推理线程只读的快照 */
internal class KaraokeRuntimeSnapshot(
    val enabled: Boolean = false,
    val gains: MixGains = MixGains.Unity,
    val model: KaraokeModelSpec? = null,
    val tuning: KaraokeTuning = KaraokeTuning(),
    val blocker: KaraokeBlocker? = null,
    /** 保存算好的人声，重播时直接使用 */
    val reuseResults: Boolean = false,
    /** 受温度或省电限制时，缓冲不足也不能取消节流 */
    val powerLimited: Boolean = false
) {
    val separates: Boolean
        get() = enabled && model != null && blocker == null && !gains.isUniform

    /** 推理线程数；用加速处理器时 CPU 只做前后处理，一个线程就够 */
    val threads: Int get() = if (model?.accelerated != null) 1 else tuning.threads

    // 两路等响时不依赖模型，推理受限时也要保留用户选择的整体音量
    val mixGains: MixGains
        get() = when {
            !enabled -> MixGains.Unity
            gains.isUniform || separates -> gains
            model == null -> MixGains.Unity
            else -> gains.withoutVocals()
        }

    val mixEnabled: Boolean get() = !mixGains.isUnity

    /** 要不要解码后的声音；两路调成一样响时没有模型也要，音量是在那里改的 */
    val needsPcm: Boolean get() = enabled && (model != null || mixEnabled)
}

/** 最慢的情况：载入模型，再用单线程算完极致档 7.7 秒的窗口 */
internal const val HOLD_MAX_MS = 2_600L

internal object KaraokeRuntimeState {
    private val snapshot = AtomicReference(KaraokeRuntimeSnapshot())
    private val mutableStats = MutableStateFlow(KaraokeRuntimeStats())

    val stats: StateFlow<KaraokeRuntimeStats> = mutableStats.asStateFlow()

    /** 开播或跳转后最多等第一段分离结果多久，由推理线程按实测速度更新；还没有测过时按上限等，准备好就立刻开始 */
    @Volatile
    var holdTimeoutMs: Long = HOLD_MAX_MS

    fun current(): KaraokeRuntimeSnapshot = snapshot.get()

    fun publish(next: KaraokeRuntimeSnapshot) {
        snapshot.set(next)
    }

    fun updateStats(transform: (KaraokeRuntimeStats) -> KaraokeRuntimeStats) {
        mutableStats.update(transform)
    }
}
