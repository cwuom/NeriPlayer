package moe.ouom.neriplayer.core.player.lyrics.align.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.core.player.inference.InferenceThreadPoolGate
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.SharedPcm
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudioDecoder
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNativeRuntime
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.ScoreLayout
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.planLyricAlignment
import java.io.File
import java.io.IOException

/** 已经听完的一首歌，可以和任意一份歌词对齐 */
internal interface AlignableSong : AutoCloseable {
    /** 歌词比声音还长之类无法对齐的情况返回 null */
    fun align(plan: LyricAlignPlan): LyricAlignment?
}

/** 对齐要用的全部重活，由调用方保证不会同时执行 */
internal interface LyricAlignEngine {
    /** 没有模型读得出来的歌词时返回 null */
    fun plan(entries: List<LyricEntry>, assets: LyricAlignAssets): LyricAlignPlan?

    /**
     * 把整首歌听一遍，随时可以取消；返回 null 表示系统这次没有空闲的解码器
     *
     * 装了 [LyricAlignAssets.second] 就再让它听一遍，放歌词时两边互相核对
     *
     * 同一次解码的声音还能顺便交给 [alongside]，省得别的分析再解码一遍；它收到的数组可以随便改写
     *
     * @throws IOException 这份音频读不了，或者模型文件有问题
     */
    suspend fun hear(
        audio: TrackAudio,
        assets: LyricAlignAssets,
        alongside: ((sampleRate: Int) -> PcmConsumer<*>)? = null,
        onProgress: suspend (Float) -> Unit
    ): AlignableSong?

    /** 一时用不到了，释放能重新载入的东西 */
    fun rest()
}

internal class OnDeviceLyricAlignEngine(context: Context, private val threads: Int) : LyricAlignEngine {
    private val decoder = TrackAudioDecoder(context)
    private var pronunciation: Pair<File, PronunciationTable>? = null

    override fun plan(entries: List<LyricEntry>, assets: LyricAlignAssets): LyricAlignPlan? =
        planLyricAlignment(entries, pronunciationOf(assets.pronunciation))

    private fun pronunciationOf(file: File): PronunciationTable {
        pronunciation?.let { (opened, table) ->
            if (opened == file) return table
            rest()
        }
        if (!LyricAlignNativeBridge.available) throw IOException("Native library is unavailable")
        return PronunciationTable.open(file).also { pronunciation = file to it }
    }

    override fun rest() {
        pronunciation?.second?.close()
        pronunciation = null
    }

    override suspend fun hear(
        audio: TrackAudio,
        assets: LyricAlignAssets,
        alongside: ((sampleRate: Int) -> PcmConsumer<*>)?,
        onProgress: suspend (Float) -> Unit
    ): AlignableSong? {
        if (!KaraokeNativeRuntime.ensureLoaded(assets.runtimeDirectory, assets.abi)) {
            throw IOException("Inference runtime is unavailable")
        }
        val models = listOfNotNull(assets.model, assets.second)
        var opened: HeardSong? = null
        var complete = false
        try {
            return listenWhileDecoding(
                decoding = Dispatchers.IO,
                decode = { started, mayContinue ->
                    val open = { rate: Int ->
                        val song = HeardSong(rate, models.size).also { opened = it }.also(started)
                        alongside?.let { SharedPcm(song, it(rate)) } ?: song
                    }
                    decoder.decode(audio, open, mayContinue)
                },
                listen = { song -> listen(song, models, assets.scores, onProgress) }
            ).also { complete = it != null }
        } finally {
            if (!complete) opened?.close()
        }
    }

    /** 人声分离要换线程数时，算完手上的窗口就把模型让出来，等它载入后再接着算 */
    private suspend fun listen(
        song: HeardSong,
        files: List<File>,
        layout: ScoreLayout,
        onProgress: suspend (Float) -> Unit
    ) {
        val job = currentCoroutineContext()
        var heard = 0
        while (true) {
            val first = song.nextTurn() ?: return
            val models = PhonemeModels.load(files, layout, threads) { job.ensureActive() }
                ?: throw IOException("Lyric alignment model could not be loaded")
            models.use {
                it.listenFrom(first, song) {
                    heard++
                    // 声音送完之前还不知道一共要听多少；有窗口重听时总数会变多一点
                    if (song.windows > 0) onProgress(minOf(heard.toFloat() / song.windows, 1f))
                }
            }
        }
    }

    /** 都听完了，或者人声分离正等着载入模型时返回 */
    private suspend fun PhonemeModels.listenFrom(
        first: ListeningTurn,
        song: HeardSong,
        onHeard: suspend () -> Unit
    ) {
        val gate = InferenceThreadPoolGate.shared
        var turn: ListeningTurn? = first
        while (turn != null) {
            currentCoroutineContext().ensureActive()
            listen(song, turn)
            onHeard()
            turn = if (gate.backgroundShouldYield) null else song.nextTurn { gate.backgroundShouldYield }
        }
    }
}
