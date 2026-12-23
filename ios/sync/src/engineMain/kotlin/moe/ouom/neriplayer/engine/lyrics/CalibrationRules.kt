package moe.ouom.neriplayer.engine.lyrics

import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricCalibration
import moe.ouom.neriplayer.core.player.lyrics.align.calibrate
import moe.ouom.neriplayer.core.player.lyrics.align.lyricCalibration
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.LyricAlignment

/** 听完以后怎么改歌词，和安卓的 [LyricCalibration] 一一对应 */
enum class WordCalibration { NONE, SHIFT_FIRST, ALL_WORDS }

/** 安卓只给自己模块用的规则，从这里转给 iOS */
object CalibrationRules {
    fun choose(isRetimed: Boolean, isKept: Boolean, always: Boolean): WordCalibration =
        WordCalibration.valueOf(lyricCalibration(isRetimed, isKept, always).name)

    /** 返回空时继续用原来的歌词；[offsetMs] 只在真的要改时才读取 */
    fun apply(alignment: LyricAlignment, entries: List<LyricEntry>, calibration: WordCalibration, offsetMs: () -> Long): LyricAlignUpdate.Aligned? =
        alignment.calibrate(entries, LyricCalibration.valueOf(calibration.name), offsetMs)
}
