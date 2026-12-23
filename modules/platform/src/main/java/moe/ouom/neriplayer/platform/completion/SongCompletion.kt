package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform

/** 要写进一首歌的内容，为 null 的部分保持原样 */
data class SongCompletion(
    val title: String? = null,
    val artist: String? = null,
    val coverUrl: String? = null,
    val lyrics: SongCompletionLyrics? = null
)

data class SongCompletionLyrics(
    val text: String,
    val translation: String?,
    val source: EditableLyricMatchSource,
    val sourceSongId: String,
    val romanization: String? = null
)

/**
 * 用自定义字段覆盖显示，视频原来的标题、UP 主和截图留在 original 字段里，用户随时能还原
 *
 * 歌词换了一份，以前给旧歌词调的偏移就不再适用。没有翻译时写成空的，播放时才不会再从默认来源拿一份配不上的
 */
fun SongItem.completedBy(completion: SongCompletion, lyricRevision: Long): SongItem {
    val renamed = copy(
        customName = completion.title.replacing(name, customName),
        customArtist = completion.artist.replacing(artist, customArtist),
        customCoverUrl = completion.coverUrl.replacing(coverUrl, customCoverUrl),
        originalName = originalName ?: name,
        originalArtist = originalArtist ?: artist,
        originalCoverUrl = originalCoverUrl ?: coverUrl
    )
    val lyrics = completion.lyrics ?: return renamed
    val fromQQ = lyrics.source == EditableLyricMatchSource.QQ_MUSIC
    return renamed.copy(
        matchedLyric = lyrics.text,
        matchedTranslatedLyric = lyrics.translation.orEmpty(),
        // 网易云的歌能按编号取到自己的罗马音，留给它；别的歌没有可靠的来源
        matchedRomanizedLyric = lyrics.romanization ?: if (isNeteaseSource()) matchedRomanizedLyric else "",
        matchedLyricSource = if (fromQQ) MusicPlatform.QQ_MUSIC else null,
        matchedSongId = lyrics.sourceSongId.takeIf { fromQQ && it.isNotBlank() },
        userLyricOffsetMs = 0L,
        lyricSyncEdited = true,
        lyricSyncRevision = lyricRevision
    )
}

private fun String?.replacing(base: String?, current: String?): String? =
    if (isNullOrBlank()) current else trim().takeIf { it != base }
