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
 * 先送完声音，再逐个窗口交给模型；之后只留下结果，换一份歌词可以马上再对齐一次
 */
internal class HeardSong(sampleRate: Int) : PcmConsumer<HeardSong>, AlignableSong {
    private var handle = LyricAlignNativeBridge.createSong(sampleRate)

    /** 要计算的窗口数，声音送完之前是 0 */
    var windows = 0
        private set

    init {
        if (handle == 0L) throw IOException("Unsupported sample rate: $sampleRate")
    }

    override fun push(mid: FloatArray, side: FloatArray, count: Int) =
        check(LyricAlignNativeBridge.pushAudio(handle, mid, count)) { "audio was not accepted" }

    override fun finish(): HeardSong {
        windows = LyricAlignNativeBridge.finishAudio(handle)
        if (windows == 0) throw IOException("Decoder produced no audio")
        return this
    }

    fun readWindow(index: Int, target: FloatBuffer) =
        check(LyricAlignNativeBridge.readWindow(handle, index, target)) { "window $index is not available" }

    fun storeScores(index: Int, scores: FloatBuffer, layout: ScoreLayout) =
        check(LyricAlignNativeBridge.storeScores(handle, index, scores, layout.symbols, layout.voiced)) {
            "scores of window $index were not accepted"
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
