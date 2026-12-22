package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 用户给自带逐字时间的歌词逐份做的选择，比总的开关优先
 *
 * 两份记录分开存。先记下新的选择再去掉旧的，两份都有时以重新校准为准，
 * 这样无论停在哪一步，重新打开时不是新的选择就是旧的选择，不会两边都没有
 */
internal class LyricChoices(private val recalibrated: MarkedLyrics, private val kept: MarkedLyrics) {
    /** 全部换成听出来的 */
    fun recalibrate(fingerprint: String) {
        recalibrated.add(fingerprint)
        kept.remove(fingerprint)
    }

    /** 用原来的；始终校准开着时也不再动它 */
    fun keepOriginal(fingerprint: String) {
        kept.add(fingerprint)
        recalibrated.remove(fingerprint)
    }

    fun calibrationOf(fingerprint: String, always: Flow<Boolean>): Flow<LyricCalibration> =
        combine(recalibrated.fingerprints, kept.fingerprints, always) { recalibrated, kept, always ->
            when {
                fingerprint in recalibrated -> LyricCalibration.ALL_WORDS
                always && fingerprint !in kept -> LyricCalibration.SHIFT_FIRST
                else -> LyricCalibration.NONE
            }
        }.distinctUntilChanged()
}
