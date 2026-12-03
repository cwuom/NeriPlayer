package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform

/** 一次写入歌曲文件的歌词与封面；字段为 null 表示该项保持不变 */
data class LocalSongAssetEmbedding(
    val lyrics: String? = null,
    val translatedLyrics: String? = null,
    val romanizedLyrics: String? = null,
    val userEditedLyrics: Boolean = true,
    val coverReference: String? = null,
    /**
     * 新歌词换了来源时为 true：旧的匹配曲目可能正是要纠正的错误结果，不能留给音译与本地播放回退使用。
     * 新来源能用 [MusicPlatform] 表示时记下 [matchedLyricSource] 与 [matchedSongId]，否则清空；
     * 为 false 时（只是嵌入现有歌词）保持原值
     */
    val replacesLyricProvenance: Boolean = false,
    val matchedLyricSource: MusicPlatform? = null,
    val matchedSongId: String? = null
) {
    val writesLyrics: Boolean get() = lyrics != null
    val writesCover: Boolean get() = coverReference != null
}

internal fun SongItem.withLyricProvenance(embedding: LocalSongAssetEmbedding): SongItem {
    if (!embedding.replacesLyricProvenance) return this
    val songId = embedding.matchedSongId?.takeIf(String::isNotBlank)
    val source = embedding.matchedLyricSource?.takeIf { songId != null }
    return copy(matchedLyricSource = source, matchedSongId = songId?.takeIf { source != null })
}
