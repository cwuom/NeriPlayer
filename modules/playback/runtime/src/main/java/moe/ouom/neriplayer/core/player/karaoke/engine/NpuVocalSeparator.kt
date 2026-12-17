package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeNpuSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuGuard

/** 网络部分在 NPU 上计算，前后处理与 CPU 版完全相同 */
internal class NpuVocalSeparator private constructor(
    private var handle: Long,
    private val codec: SpectrumCodec,
    private val guard: KaraokeNpuGuard
) : VocalSeparator {
    private val estimate = codec.newSpectrum()
    private var proven = false

    override fun useLayout(layout: KaraokeStftLayout): Boolean = codec.useLayout(layout)

    override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
        val gain = codec.analyze(input, validFrames)
        check(NpuVocalNativeBridge.run(handle, codec.spectrum, estimate)) { "npu inference failed" }
        codec.synthesize(estimate, gain, output)
        if (!proven) {
            proven = true
            guard.passed()
        }
    }

    override fun close() {
        val previous = handle
        handle = 0L
        // 正常关闭不算失败，即使还没来得及算完第一段
        if (!proven) guard.passed()
        try {
            codec.close()
        } finally {
            NpuVocalNativeBridge.close(previous)
        }
    }

    companion object {
        fun load(npu: KaraokeNpuSpec, layout: KaraokeStftLayout, guard: KaraokeNpuGuard): NpuVocalSeparator? {
            guard.begin()
            val handle = NpuVocalNativeBridge.open(npu.directory, npu.file, layout.bins, layout.frames)
            if (handle == 0L) {
                // 好好地返回了错误，应用没有受影响，不用留着这笔记录
                guard.passed()
                return null
            }
            val separator = NpuVocalSeparator(handle, SpectrumCodec(layout), guard)
            if (separator.useLayout(layout)) return separator
            separator.close()
            return null
        }
    }
}
