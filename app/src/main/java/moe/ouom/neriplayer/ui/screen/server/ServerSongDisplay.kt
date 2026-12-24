package moe.ouom.neriplayer.ui.screen.server

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef

/** 保留用户编辑的元数据，同时维持服务端资源身份 */
internal fun resolveServerDisplaySongs(
    songs: List<SongItem>,
    savedSongs: List<SongItem>,
    queuedSongs: List<SongItem>,
    currentSong: SongItem?
): List<SongItem> {
    if (songs.isEmpty()) return emptyList()
    val metadata = buildServerSongMetadataIndex(savedSongs, queuedSongs, currentSong)
    if (metadata.isEmpty()) return songs
    return applyServerSongMetadata(songs, metadata)
}

/** 批量为多服务端分区解析本地覆写元数据，仅构建一次索引 */
internal fun resolveServerDisplaySongSections(
    sections: Map<String, List<SongItem>>,
    savedSongs: List<SongItem>,
    queuedSongs: List<SongItem>,
    currentSong: SongItem?
): Map<String, List<SongItem>> {
    if (sections.values.all { it.isEmpty() }) return sections
    val metadata = buildServerSongMetadataIndex(savedSongs, queuedSongs, currentSong)
    if (metadata.isEmpty()) return sections
    return sections.mapValues { (_, songs) -> applyServerSongMetadata(songs, metadata) }
}

/** 自建服务器和模组的歌曲都由编号定位，用户改过的歌名和歌词按编号套回去 */
private fun catalogRef(song: SongItem): Any? = ServerSongRef.from(song) ?: ModSongRef.from(song)

private fun buildServerSongMetadataIndex(
    savedSongs: List<SongItem>,
    queuedSongs: List<SongItem>,
    currentSong: SongItem?
): Map<Any, SongItem> {
    val metadata = mutableMapOf<Any, SongItem>()
    for (saved in savedSongs) {
        catalogRef(saved)?.let { metadata.putIfAbsent(it, saved) }
    }
    for (queued in queuedSongs) {
        catalogRef(queued)?.let {
            if (it !in metadata || queued.hasUserMetadata()) metadata[it] = queued
        }
    }
    currentSong?.let { current -> catalogRef(current)?.let {
        if (it !in metadata || current.hasUserMetadata()) metadata[it] = current
    } }
    return metadata
}

private fun applyServerSongMetadata(
    songs: List<SongItem>,
    metadata: Map<Any, SongItem>
): List<SongItem> {
    if (songs.isEmpty() || metadata.isEmpty()) return songs
    return songs.map { source ->
        val saved = metadata[catalogRef(source)] ?: return@map source
        source.copy(
            customName = saved.customName,
            customArtist = saved.customArtist,
            customCoverUrl = saved.customCoverUrl,
            originalName = saved.originalName,
            originalArtist = saved.originalArtist,
            originalCoverUrl = saved.originalCoverUrl,
            matchedLyric = saved.matchedLyric,
            matchedTranslatedLyric = saved.matchedTranslatedLyric,
            matchedRomanizedLyric = saved.matchedRomanizedLyric,
            matchedLyricSource = saved.matchedLyricSource,
            matchedSongId = saved.matchedSongId,
            originalLyric = saved.originalLyric,
            originalTranslatedLyric = saved.originalTranslatedLyric,
            originalRomanizedLyric = saved.originalRomanizedLyric,
            userLyricOffsetMs = saved.userLyricOffsetMs,
            lyricSyncRevision = saved.lyricSyncRevision,
            lyricSyncEdited = saved.lyricSyncEdited
        )
    }
}

private fun SongItem.hasUserMetadata(): Boolean = customName != null || customArtist != null ||
    customCoverUrl != null || originalName != null || originalArtist != null || originalCoverUrl != null ||
    lyricSyncEdited == true || userLyricOffsetMs != 0L
