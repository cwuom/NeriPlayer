package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.core.player.inference.InferenceThreadPoolGate
import moe.ouom.neriplayer.core.player.lyrics.align.assets.ScoreLayout
import org.pytorch.executorch.DType
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

private const val FORWARD_METHOD = "forward"

/** 模型的输入是 20 秒、每秒 100 帧的 80 维梅尔谱，输出每秒 50 帧；与原生层的常量一致 */
private const val MEL_BANDS = 80
private const val MEL_FRAMES = 2_000
private const val SCORE_FRAMES = 1_000

private fun directFloats(count: Int): FloatBuffer =
    ByteBuffer.allocateDirect(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

/** 听一个窗口的声音，给出每一刻各个音的得分 */
private class ExecuTorchPhonemeModel(
    private val module: Module,
    private val layout: ScoreLayout
) : AutoCloseable {
    private val input = directFloats(MEL_BANDS * MEL_FRAMES)
    private val tensor = Tensor.fromBlob(input, longArrayOf(1L, MEL_BANDS.toLong(), MEL_FRAMES.toLong()))
    private val output by lazy { directFloats(SCORE_FRAMES * layout.columns) }

    /** [listener] 是这个模型排在第几个 */
    fun listen(song: HeardSong, listener: Int, window: Int) {
        song.readWindow(window, input)
        val scores = module.forward(EValue.from(tensor)).firstOrNull()?.toTensor() ?: error("model returned no tensor")
        check(scores.dtype() == DType.FLOAT) { "model output is not float32" }
        check(scores.numel() == SCORE_FRAMES.toLong() * layout.columns) { "unexpected model output size" }
        song.storeScores(listener, window, scores.directData(), layout)
    }

    // 正常情况下输出张量直接指向运行库的内存，只有拿不到地址时才多拷一次
    private fun Tensor.directData(): FloatBuffer {
        val raw = getRawDataBuffer() as? FloatBuffer
        if (raw != null && raw.isDirect) return raw
        output.clear()
        copyDataInto(output)
        return output
    }

    override fun close() = module.destroy()

    companion object {
        fun load(file: File, layout: ScoreLayout, threads: Int): ExecuTorchPhonemeModel {
            val module = Module.load(file.absolutePath, Module.LOAD_MODE_MMAP, threads)
            var ready = false
            try {
                module.loadMethod(FORWARD_METHOD)
                return ExecuTorchPhonemeModel(module, layout).also { ready = true }
            } finally {
                if (!ready) module.destroy()
            }
        }
    }
}

/** 轮流听同一首歌的几个模型，一起载入、一起释放；调用前必须先载入运行库 */
internal class PhonemeModels private constructor(private val models: List<ExecuTorchPhonemeModel>) : AutoCloseable {
    fun listen(song: HeardSong, turn: ListeningTurn) =
        models[turn.listener].listen(song, turn.listener, turn.window)

    override fun close() {
        try {
            models.closeAll()
        } finally {
            InferenceThreadPoolGate.shared.releaseForBackground()
        }
    }

    companion object {
        /** 可能要等播放侧先载入；等到时已经取消的，由 [checkActive] 抛出异常，不再载入 */
        fun load(files: List<File>, layout: ScoreLayout, preferredThreads: Int, checkActive: () -> Unit): PhonemeModels? =
            InferenceThreadPoolGate.shared.loadForBackground(preferredThreads) { threads ->
                val loaded = ArrayList<ExecuTorchPhonemeModel>()
                var ready = false
                try {
                    files.forEach {
                        checkActive()
                        loaded += ExecuTorchPhonemeModel.load(it, layout, threads)
                    }
                    PhonemeModels(loaded).also { ready = true }
                } finally {
                    if (!ready) loaded.closeAll()
                }
            }

        private fun List<AutoCloseable>.closeAll() = forEach(AutoCloseable::close)
    }
}
