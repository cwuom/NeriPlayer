package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricShift
import moe.ouom.neriplayer.lyrics.align.measureLyricShift

/** 听完一首歌以后，拿听出来的时间怎么改歌词 */
internal enum class LyricCalibration {
    /** 用原来的 */
    NONE,

    /** 自带的逐字时间整份挪一下就准的只挪，前后错开得不一样时才全部换掉 */
    SHIFT_FIRST,

    /** 每个字都换成听出来的时间 */
    ALL_WORDS
}

/** 自带逐字时间的一份歌词该怎么处理；用户给它做过的选择比始终校准的开关优先 */
internal fun lyricCalibration(recalibrated: Boolean, kept: Boolean, always: Boolean): LyricCalibration = when {
    recalibrated -> LyricCalibration.ALL_WORDS
    always && !kept -> LyricCalibration.SHIFT_FIRST
    else -> LyricCalibration.NONE
}

/** 至少一半的行听得清楚，没有人逐首看过时才敢把整份时间换掉 */
internal val LyricAlignment.mostlyTrusted: Boolean get() = trustedLines * 2 >= lines.size

/** 返回 null 时继续用原来的歌词；[lyricOffsetMs] 只在真的要改时才读取 */
internal fun LyricAlignment.calibrate(
    entries: List<LyricEntry>,
    calibration: LyricCalibration,
    lyricOffsetMs: () -> Long
): LyricAlignUpdate.Aligned? {
    if (calibration == LyricCalibration.NONE || !usable) return null
    val shift = if (calibration == LyricCalibration.SHIFT_FIRST) measureLyricShift(entries, this) else null
    if (calibration == LyricCalibration.SHIFT_FIRST && shift == null && !mostlyTrusted) return null
    val offset = lyricOffsetMs()
    return LyricAlignUpdate.Aligned(
        lyrics = if (shift == null) applyLyricAlignment(entries, this, offset) else applyLyricShift(entries, shift, offset),
        alignedLines = trustedLines,
        totalLines = lines.size,
        shiftOnly = shift != null
    )
}
