package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import org.pytorch.executorch.DType
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.sqrt

/** 归一化后的目标响度和不再继续放大的下限，与训练时一致 */
private const val TARGET_RMS = 0.1f
private const val RMS_FLOOR = 1e-3f
private const val SPECTRUM_PLANES = 4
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
 * 用 ExecuTorch 运行分离模型：响度归一化 → STFT → 模型 → iSTFT → 还原响度
 * 输入输出频谱都直接使用堆外内存，推理过程不产生大块垃圾
 * 调用前必须先由 [KaraokeNativeRuntime] 载入运行库
 */
internal class ExecuTorchVocalSeparator private constructor(
    private val module: Module,
    private var codec: Long,
    private val spectrum: FloatBuffer,
    private val input: Tensor,
    private val layout: KaraokeStftLayout
) : VocalSeparator {
    override val windowFrames: Int = layout.windowFrames
    private var fallback: FloatBuffer? = null

    override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
        val gain = loudnessGain(input, validFrames)
        check(VocalWindowNativeBridge.analyze(codec, input, gain, spectrum)) { "analysis failed" }
        val result = module.forward(EValue.from(this.input))
        val estimate = result.firstOrNull()?.toTensor() ?: error("model returned no tensor")
        check(estimate.dtype() == DType.FLOAT) { "model output is not float32" }
        check(estimate.numel() == spectrum.capacity().toLong()) { "unexpected model output size" }
        val raw = estimate.getRawDataBuffer() as? FloatBuffer
        val direct = raw?.takeIf { it.isDirect } ?: copyToFallback(estimate)
        check(VocalWindowNativeBridge.synthesize(codec, direct, 1f / gain, output)) { "synthesis failed" }
    }

    override fun close() {
        VocalWindowNativeBridge.release(codec)
        codec = 0L
        module.destroy()
    }

    // 正常情况下输出张量直接指向运行库的内存，只有拿不到地址时才多拷一次
    private fun copyToFallback(tensor: Tensor): FloatBuffer {
        val target = fallback ?: directFloats(layout).also { fallback = it }
        target.clear()
        tensor.copyDataInto(target)
        return target
    }

    companion object {
        fun load(model: KaraokeModelSpec, threads: Int): ExecuTorchVocalSeparator? {
            val layout = model.layout
            val codec = VocalWindowNativeBridge.create(layout)
            if (codec == 0L) return null
            val module = try {
                Module.load(model.file.absolutePath, Module.LOAD_MODE_MMAP, threads).also { it.loadMethod(FORWARD_METHOD) }
            } catch (error: RuntimeException) {
                VocalWindowNativeBridge.release(codec)
                throw error
            }
            val spectrum = directFloats(layout)
            val shape = longArrayOf(1L, SPECTRUM_PLANES.toLong(), layout.bins.toLong(), layout.frames.toLong())
            return ExecuTorchVocalSeparator(
                module = module,
                codec = codec,
                spectrum = spectrum,
                input = Tensor.fromBlob(spectrum, shape),
                layout = layout
            )
        }

        private fun directFloats(layout: KaraokeStftLayout): FloatBuffer {
            val floats = SPECTRUM_PLANES * layout.bins * layout.frames
            return ByteBuffer.allocateDirect(floats * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
    }
}
