package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal const val SPECTRUM_PLANES = 4

/**
 * 模型两侧的公共处理：响度归一化 → STFT，以及 iSTFT → 还原响度
 * 频谱直接使用堆外内存，推理过程不产生大块垃圾
 */
internal class SpectrumCodec(private val trained: KaraokeStftLayout) {
    private var handle = 0L
    private var layout: KaraokeStftLayout? = null

    /** 帧越长，同样响度的频谱幅度越大，折算回训练时的帧长 */
    private var scale = 1f

    /** 交给模型的频谱，依次是左右声道实部、左右声道虚部 */
    val spectrum: FloatBuffer = newSpectrum()

    fun newSpectrum(): FloatBuffer {
        val floats = SPECTRUM_PLANES * trained.bins * trained.frames
        return ByteBuffer.allocateDirect(floats * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    fun useLayout(next: KaraokeStftLayout): Boolean {
        if (next == layout) return true
        if (next.bins != trained.bins || next.frames != trained.frames) return false
        val created = VocalWindowNativeBridge.create(next)
        if (created == 0L) return false
        val previous = handle
        handle = created
        layout = next
        scale = trained.fftSize.toFloat() / next.fftSize
        releaseVocalResource { VocalWindowNativeBridge.release(previous) }
        return true
    }

    /** 把一个窗口变成 [spectrum]，返回用过的增益，还原时要用 */
    fun analyze(input: FloatArray, validFrames: Int): Float {
        val gain = loudnessGain(input, validFrames) * scale
        check(VocalWindowNativeBridge.analyze(handle, input, gain, spectrum)) { "analysis failed" }
        return gain
    }

    fun synthesize(estimate: FloatBuffer, gain: Float, output: FloatArray) {
        check(VocalWindowNativeBridge.synthesize(handle, estimate, 1f / gain, output)) { "synthesis failed" }
    }

    fun close() {
        val previous = handle
        handle = 0L
        layout = null
        VocalWindowNativeBridge.release(previous)
    }
}
