package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CompletableDeferred
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.ScoreLayout
import moe.ouom.neriplayer.core.player.lyrics.align.engine.AlignableSong
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignEngine
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.planLyricAlignment
import java.io.File

/** 不碰真正的模型：听歌只是计数，每个字按固定间隔排开 */
internal class FakeEngine : LyricAlignEngine {
    val songs = ArrayList<FakeSong>()
    val heardAudio = ArrayList<TrackAudio>()
    val seconds = ArrayList<String?>()
    var listened = 0
    var busy = 0
    var rests = 0
    var gate = CompletableDeferred(Unit)
    var error: Throwable? = null
    var trusted = true
    var trustedLines = Int.MAX_VALUE
    var alignable = true

    /** 顺便听同一份声音的有几次 */
    var shared = 0

    override fun plan(entries: List<LyricEntry>, assets: LyricAlignAssets): LyricAlignPlan? =
        planLyricAlignment(entries) { _, ends, _ -> List(ends.size) { intArrayOf(1) } }
            .takeUnless { entries.all { entry -> entry.text == "♪" } }

    override suspend fun hear(
        audio: TrackAudio,
        assets: LyricAlignAssets,
        alongside: ((sampleRate: Int) -> PcmConsumer<*>)?,
        onProgress: suspend (Float) -> Unit
    ): AlignableSong? {
        if (busy > 0) return null.also { busy-- }
        listened++
        heardAudio += audio
        seconds += assets.second?.name
        error?.let { throw it }
        onProgress(0.5f)
        gate.await()
        onProgress(1f)
        alongside?.invoke(SAMPLE_RATE)?.let {
            shared++
            it.push(FloatArray(SAMPLE_RATE), FloatArray(SAMPLE_RATE), SAMPLE_RATE)
            it.finish()
        }
        return FakeSong(this).also(songs::add)
    }

    override fun rest() {
        rests++
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}

internal class FakeSong(private val engine: FakeEngine) : AlignableSong {
    var closed = false

    override fun align(plan: LyricAlignPlan): LyricAlignment? {
        check(!closed)
        if (!engine.alignable) return null
        val units = plan.unitEnds.size
        val times = IntArray(units * 2) { if (it < units) 1_000 + it * 500 else 1_400 + (it - units) * 500 }
        return plan.toAlignment(times, BooleanArray(plan.lineEnds.size) { engine.trusted && it < engine.trustedLines }, 0)
    }

    override fun close() {
        closed = true
    }
}

internal fun assetsOf(model: String, second: String? = null) = LyricAlignAssets(
    model = File("/$model.pte"),
    pronunciation = File("/pron.bin"),
    scores = ScoreLayout(127, voiced = true),
    runtimeDirectory = File("/rt"),
    abi = "arm64-v8a",
    second = second?.let { File("/$it.pte") }
)
