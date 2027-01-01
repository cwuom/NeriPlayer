package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.inference.InferenceThreadPoolGate
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import org.pytorch.executorch.DType
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.sqrt

/** 归一化后的目标响度和不再继续放大的下限，与训练时一致 */
private const val TARGET_RMS = 0.1f
private const val RMS_FLOOR = 1e-3f
private const val FORWARD_METHOD = "forward"

/** 只按真实音频部分计算响度，结尾补的零不参与，避免最后一个窗口被过度放大 */
internal fun loudnessGain(stereo: FloatArray, validFrames: Int): Float {
    val count = validFrames * MODEL_CHANNELS
    if (count <= 0) return TARGET_RMS / RMS_FLOOR
    var sum = 0.0
    for (index in 0 until count) {
        val value = stereo[index]
        sum += value.toDouble() * value
    }
    return TARGET_RMS / max(sqrt(sum / count).toFloat(), RMS_FLOOR)
}

/**
 * 用 ExecuTorch 在 CPU 上运行分离模型
 * 调用前必须先由 [KaraokeNativeRuntime] 载入运行库
 */
internal class ExecuTorchVocalSeparator private constructor(
    private val module: Module,
    private val codec: SpectrumCodec,
    private val input: Tensor,
    override val threads: Int,
    private val onDestroyed: () -> Unit
) : VocalSeparator {
    private var fallback: FloatBuffer? = null

    override fun useLayout(layout: KaraokeStftLayout): Boolean = codec.useLayout(layout)

    override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
        val gain = codec.analyze(input, validFrames)
        val result = module.forward(EValue.from(this.input))
        val estimate = result.firstOrNull()?.toTensor() ?: error("model returned no tensor")
        check(estimate.dtype() == DType.FLOAT) { "model output is not float32" }
        check(estimate.numel() == codec.spectrum.capacity().toLong()) { "unexpected model output size" }
        val raw = estimate.getRawDataBuffer() as? FloatBuffer
        val direct = raw?.takeIf { it.isDirect } ?: copyToFallback(estimate)
        codec.synthesize(direct, gain, output)
    }

    override fun close() {
        try {
            codec.close()
        } finally {
            module.destroy()
            onDestroyed()
        }
    }

    // 正常情况下输出张量直接指向运行库的内存，只有拿不到地址时才多拷一次
    private fun copyToFallback(tensor: Tensor): FloatBuffer {
        val target = fallback ?: codec.newSpectrum().also { fallback = it }
        target.clear()
        tensor.copyDataInto(target)
        return target
    }

    companion object {
        fun load(model: KaraokeModelSpec, threads: Int): ExecuTorchVocalSeparator? =
            InferenceThreadPoolGate.shared.run { loadForPlayback(threads) { loadModule(model, threads, ::releaseForPlayback) } }

        /** 给没在播放的歌用：线程数要跟着已经载入的模型，不一定是 [preferredThreads] */
        fun loadForBackground(model: KaraokeModelSpec, preferredThreads: Int): ExecuTorchVocalSeparator? =
            InferenceThreadPoolGate.shared.run { loadForBackground(preferredThreads) { loadModule(model, it, ::releaseForBackground) } }

        private fun loadModule(model: KaraokeModelSpec, threads: Int, onDestroyed: () -> Unit): ExecuTorchVocalSeparator? {
            val layout = model.layout
            val module = Module.load(model.file.absolutePath, Module.LOAD_MODE_MMAP, threads)
            var ready = false
            try {
                module.loadMethod(FORWARD_METHOD)
                val codec = SpectrumCodec(layout)
                val shape = longArrayOf(1L, SPECTRUM_PLANES.toLong(), layout.bins.toLong(), layout.frames.toLong())
                val separator = ExecuTorchVocalSeparator(module, codec, Tensor.fromBlob(codec.spectrum, shape), threads, onDestroyed)
                ready = separator.useLayout(layout)
                return if (ready) separator else null
            } finally {
                if (!ready) releaseVocalResource { module.destroy() }
            }
        }
    }
}
