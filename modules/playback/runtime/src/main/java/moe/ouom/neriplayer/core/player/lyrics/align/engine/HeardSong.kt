package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.lyrics.align.assets.ScoreLayout
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import java.io.IOException
import java.nio.FloatBuffer

/**
 * 一首歌从声音到"每一刻在唱什么音"的全过程，内容都在原生层
 *
 * 一条线程送声音，另一条线程按 [nextTurn] 给的顺序交给 [listeners] 个模型听，不必等声音送完；
 * 之后只留下结果，换一份歌词可以马上再对齐一次
 */
internal class HeardSong(sampleRate: Int, private val listeners: Int) : PcmConsumer<HeardSong>, AlignableSong {
    private var handle = LyricAlignNativeBridge.createSong(sampleRate)

    private val turns = ListeningTurns(listeners) { LyricAlignNativeBridge.nextWindow(handle, it) }

    /** 所有模型加起来要计算的窗口数，声音送完之前是 0；重听的不算在内 */
    @Volatile
    var windows = 0
        private set

    init {
        if (handle == 0L) throw IOException("Unsupported sample rate: $sampleRate")
        if (!LyricAlignNativeBridge.listenEarly(handle, listeners)) {
            close()
            throw IOException("Listening could not start")
        }
    }

    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        check(LyricAlignNativeBridge.pushAudio(handle, mid, count)) { "audio was not accepted" }
        turns.onAudio()
    }

    override fun finish(): HeardSong {
        windows = LyricAlignNativeBridge.finishAudio(handle, listeners) * listeners
        if (windows == 0) throw IOException("Decoder produced no audio")
        turns.onAudio()
        return this
    }

    /** 声音还没到时会等；返回 null 表示每个模型都听完了，或者等的时候 [interrupted] 变成了 true */
    suspend fun nextTurn(interrupted: () -> Boolean = { false }): ListeningTurn? = turns.next(interrupted)

    fun readWindow(index: Int, target: FloatBuffer) =
        check(LyricAlignNativeBridge.readWindow(handle, index, target)) { "window $index is not available" }

    fun storeScores(listener: Int, index: Int, scores: FloatBuffer, layout: ScoreLayout) =
        check(LyricAlignNativeBridge.storeScores(handle, listener, index, scores, layout.symbols, layout.voiced)) {
            "scores of window $index were not accepted from model $listener"
        }

    override fun align(plan: LyricAlignPlan): LyricAlignment? =
        likelierReading(read(plan), plan.cantonese?.let(::read))?.alignment

    private fun read(plan: LyricAlignPlan): LyricReading? {
        val times = IntArray(plan.unitEnds.size * 2)
        val confidence = FloatArray(plan.lineEnds.size)
        val trusted = BooleanArray(plan.lineEnds.size)
        val offset = LyricAlignNativeBridge.align(
            handle, plan.symbols, plan.unitEnds, plan.lineEnds, plan.asides, plan.lineStartMs, times, confidence, trusted
        )
        if (offset == LyricAlignNativeBridge.FAILED) return null
        val alignment = plan.toAlignment(times, trusted, offset.takeIf { it != LyricAlignNativeBridge.NO_OFFSET })
        return LyricReading(alignment, confidence)
    }

    override fun close() {
        LyricAlignNativeBridge.releaseSong(handle)
        handle = 0L
    }
}
