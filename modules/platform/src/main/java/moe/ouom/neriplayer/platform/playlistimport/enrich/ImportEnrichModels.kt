package moe.ouom.neriplayer.platform.playlistimport.enrich

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.sync.nextLyricSyncRevision

/** 这首歌在曲库平台上的规范信息，用来替换 B 站视频的标题、UP 主和截图 */
data class ImportTrackMetadata(
    val title: String,
    val artist: String,
    val coverUrl: String?,
    val qqSongMid: String? = null
)

data class ImportTrackLyrics(
    val lyric: String,
    val translatedLyric: String?,
    val source: EditableLyricMatchSource,
    val sourceSongId: String
)

/**
 * 把补齐结果写进歌曲。
 *
 * 网易云歌曲自带歌词和规范信息，只在缺封面时补一张。
 * B 站歌曲用自定义字段覆盖显示，原始视频标题留在 original 字段里，用户随时能还原。
 */
fun applyImportEnrichment(
    song: SongItem,
    metadata: ImportTrackMetadata?,
    lyrics: ImportTrackLyrics?,
    now: Long = System.currentTimeMillis()
): SongItem {
    if (song.isNeteaseSource()) {
        val cover = metadata?.coverUrl?.takeIf { song.coverUrl.isNullOrBlank() && it.isNotBlank() }
        return if (cover == null) song else song.copy(coverUrl = cover)
    }
    val withMetadata = if (metadata == null) song else song.copy(
        customName = metadata.title.takeIf { it.isNotBlank() && it != song.name },
        customArtist = metadata.artist.takeIf { it.isNotBlank() && it != song.artist },
        customCoverUrl = metadata.coverUrl?.takeIf { it.isNotBlank() && it != song.coverUrl },
        originalName = song.originalName ?: song.name,
        originalArtist = song.originalArtist ?: song.artist,
        originalCoverUrl = song.originalCoverUrl ?: song.coverUrl
    )
    if (lyrics == null) return withMetadata
    val fromQQ = lyrics.source == EditableLyricMatchSource.QQ_MUSIC
    return withMetadata.copy(
        matchedLyric = lyrics.lyric,
        matchedTranslatedLyric = lyrics.translatedLyric,
        matchedLyricSource = if (fromQQ) MusicPlatform.QQ_MUSIC else null,
        matchedSongId = lyrics.sourceSongId.takeIf { fromQQ && it.isNotBlank() },
        lyricSyncEdited = true,
        lyricSyncRevision = nextLyricSyncRevision(song.lyricSyncRevision, now)
    )
}
