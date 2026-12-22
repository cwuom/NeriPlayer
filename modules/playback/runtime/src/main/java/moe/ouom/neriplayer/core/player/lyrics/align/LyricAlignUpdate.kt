package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.lyrics.align.AlignedLyrics

/** 一首歌的逐字对齐进行到哪一步 */
sealed interface LyricAlignUpdate {
    /** 没有开启、没有装好，或者歌词本来就带逐字时间 */
    data object Idle : LyricAlignProgress

    /** 还拿不到歌曲的声音：刚开始播放，或者最低音质也取不到，只能等缓存完整 */
    data object WaitingForAudio : LyricAlignProgress

    /** [progress] 从 0 到 1；下载和读取音频时一直是 0 */
    data class Listening(val progress: Float) : LyricAlignProgress

    data class Aligned(
        val lyrics: AlignedLyrics,
        /** 有逐字时间的行数，其余的行照旧整行显示 */
        val alignedLines: Int,
        val totalLines: Int,
        /** 歌词自带的逐字时间没有换，只是整份挪到和歌声同步 */
        val shiftOnly: Boolean = false
    ) : LyricAlignUpdate

    /** 大部分行都对不上，多半不是同一首歌或同一个版本；保持原来的歌词 */
    data object NoMatch : LyricAlignProgress

    /** 没有中文、英文或日文歌词 */
    data object UnsupportedLyrics : LyricAlignProgress

    data object Failed : LyricAlignProgress
}

/** 校准一首歌的歌词偏移进行到哪一步 */
sealed interface LyricOffsetUpdate {
    /** 用 [lyricOffsetMs] 时，现在显示的歌词正好和歌声同步；它是总的偏移，含来源的默认偏移 */
    data class Measured(val lyricOffsetMs: Long) : LyricOffsetUpdate

    /** 前后错开得不一样，一个偏移对不齐 */
    data object Uneven : LyricOffsetUpdate
}

/** 还没有结果，或者给不出结果；不管要的是逐字时间还是偏移，都会经过这些 */
sealed interface LyricAlignProgress : LyricAlignUpdate, LyricOffsetUpdate {
    /** 之后还会有新的状态 */
    val pending: Boolean
        get() = this == LyricAlignUpdate.WaitingForAudio || this is LyricAlignUpdate.Listening
}
