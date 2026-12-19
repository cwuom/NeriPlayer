package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import kotlin.math.ln
import kotlin.math.max

/** 按一种语言读歌词，对齐出来的结果 */
internal class LyricReading(val alignment: LyricAlignment, private val confidence: FloatArray) {
    /** 每行的可信度取对数再平均，越大越像。个别听不清的行不能左右结果，所以有下限 */
    val likelihood: Double get() = confidence.map { ln(max(it.toDouble(), FAINTEST_LINE)) }.average()

    private companion object {
        const val FAINTEST_LINE = 1e-3
    }
}

/** 同一份歌词的两种读法里更像这首歌的；分不出时用前一种 */
internal fun likelierReading(mandarin: LyricReading?, cantonese: LyricReading?): LyricReading? = when {
    mandarin == null || cantonese == null -> mandarin ?: cantonese
    cantonese.likelihood > mandarin.likelihood -> cantonese
    else -> mandarin
}
