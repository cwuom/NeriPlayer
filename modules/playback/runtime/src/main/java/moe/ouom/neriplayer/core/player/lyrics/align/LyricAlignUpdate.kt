package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.lyrics.align.AlignedLyrics

/** 一首歌的逐字对齐进行到哪一步 */
sealed interface LyricAlignUpdate {
    /** 没有开启、没有装好，或者歌词本来就带逐字时间 */
    data object Idle : LyricAlignUpdate

    /** 还拿不到歌曲的声音：刚开始播放，或者最低音质也取不到，只能等缓存完整 */
    data object WaitingForAudio : LyricAlignUpdate

    /** [progress] 从 0 到 1；下载和读取音频时一直是 0 */
    data class Listening(val progress: Float) : LyricAlignUpdate

    data class Aligned(
        val lyrics: AlignedLyrics,
        /** 有逐字时间的行数，其余的行照旧整行显示 */
        val alignedLines: Int,
        val totalLines: Int
    ) : LyricAlignUpdate

    /** 大部分行都对不上，多半不是同一首歌或同一个版本；保持原来的歌词 */
    data object NoMatch : LyricAlignUpdate

    /** 没有中文、英文或日文歌词 */
    data object UnsupportedLyrics : LyricAlignUpdate

    data object Failed : LyricAlignUpdate
}
