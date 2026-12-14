package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.lyrics.matching.DEFAULT_EDITABLE_LYRIC_MATCH_SOURCES
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource

data class SongMetadataApplyOptions(
    val lyricSources: Set<EditableLyricMatchSource> = DEFAULT_EDITABLE_LYRIC_MATCH_SOURCES.toSet(),
    val originalLyrics: Boolean = true,
    val translatedLyrics: Boolean = true,
    val romanizedLyrics: Boolean = true,
    val preferWordTimed: Boolean = true,
    val writeLocalMetadata: Boolean = false,
    // 关闭时只换歌词：歌名、歌手、封面和用户自定义覆盖都保持原样，也不获取或写入封面
    val applySongInfo: Boolean = true
) {
    internal val fetchesLyrics: Boolean
        get() = lyricSources.isNotEmpty() && (originalLyrics || translatedLyrics || romanizedLyrics)
}

enum class SongMetadataApplyStage {
    FETCHING_DETAILS,
    FETCHING_LYRICS,
    PREPARING_COVER,
    PREPARING_METADATA,
    APPLYING
}
