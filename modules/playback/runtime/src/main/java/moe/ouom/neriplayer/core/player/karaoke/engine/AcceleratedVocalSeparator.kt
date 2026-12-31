package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import java.nio.FloatBuffer

/** 网络部分在 NPU 或 GPU 上计算，前后处理与 CPU 版完全相同 */
internal class AcceleratedVocalSeparator private constructor(
    private val bridge: VocalNetworkBridge,
    private var handle: Long,
    private val buffers: Buffers,
    private val guard: KaraokeAcceleratorGuard
) : VocalSeparator {
    private class Buffers(val codec: SpectrumCodec) {
        val estimate: FloatBuffer = codec.newSpectrum()
    }

    private val codec = buffers.codec
    private var proven = false

    override fun useLayout(layout: KaraokeStftLayout): Boolean = codec.useLayout(layout)

    override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
        val gain = codec.analyze(input, validFrames)
        check(bridge.run(handle, codec.spectrum, buffers.estimate)) { "accelerated inference failed" }
        codec.synthesize(buffers.estimate, gain, output)
        if (!proven) {
            proven = true
            guard.passed()
        }
    }

    override fun close() {
        val previous = handle
        handle = 0L
        try {
            codec.close()
        } finally {
            bridge.close(previous)
            // 正常关闭不算失败，即使还没来得及算完第一段；要等原生的清理也做完，它同样可能让应用退出
            if (!proven) guard.passed()
        }
    }

    companion object {
        /** 内存先备齐再打开加速处理器，这样申请失败时没有要收回的句柄；返回 null 时改用 CPU */
        fun load(
            spec: KaraokeAcceleratorSpec,
            layout: KaraokeStftLayout,
            guard: KaraokeAcceleratorGuard,
            prepare: () -> Boolean = { true },
            codecFor: (KaraokeStftLayout) -> SpectrumCodec = ::SpectrumCodec
        ): AcceleratedVocalSeparator? {
            val buffers = allocate(layout, codecFor) ?: return null
            // prepare 载入运行库，和打开一起记在这次尝试里
            val bridge = VocalNetworkBridge.of(spec.runtime.accelerator)
            val handle = guard.open { if (prepare()) bridge.open(spec.networks ?: spec.directory, spec.file, layout.bins, layout.frames) else 0L }
            if (handle == 0L) return null
            val separator = AcceleratedVocalSeparator(bridge, handle, buffers, guard)
            if (separator.useLayout(layout)) return separator
            separator.close()
            return null
        }

        // 载入前的空闲内存检查不会预留内存，真正申请时仍可能不够
        private fun allocate(layout: KaraokeStftLayout, codecFor: (KaraokeStftLayout) -> SpectrumCodec): Buffers? = try {
            Buffers(codecFor(layout))
        } catch (error: OutOfMemoryError) {
            NPLogger.w("NERI-Karaoke", "no memory for the accelerator buffers", error)
            null
        }
    }
}
