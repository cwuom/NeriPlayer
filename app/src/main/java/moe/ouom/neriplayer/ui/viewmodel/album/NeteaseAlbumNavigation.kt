package moe.ouom.neriplayer.ui.viewmodel.album

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.neteasePodcastNameOrNull
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import org.json.JSONObject

/** 播客单集的专辑名其实是播客的名字，没有专辑可以打开。下载过的歌都没有专辑编号，歌手的同名专辑和单集分不开，入口留着 */
internal fun isNeteaseAlbumNavigationSource(song: SongItem): Boolean {
    if (!song.isLocalSong() && song.neteasePodcastNameOrNull() != null) return false
    return song.channelId.equals("netease", ignoreCase = true) ||
        song.album.startsWith(PlayerManager.NETEASE_SOURCE_TAG) ||
        song.mediaUri?.contains("music.163.com", ignoreCase = true) == true
}

internal fun neteaseAlbumDisplayName(song: SongItem): String {
    return song.album.removePrefix(PlayerManager.NETEASE_SOURCE_TAG).trim()
}

internal fun buildKnownNeteaseAlbumSummary(song: SongItem): AlbumSummary? {
    if (!isNeteaseAlbumNavigationSource(song)) return null
    if (song.albumId <= 0L) return null

    return AlbumSummary(
        id = song.albumId,
        name = neteaseAlbumDisplayName(song),
        picUrl = song.coverUrl.orEmpty(),
        size = 0
    )
}

internal fun resolveNeteaseSongDetailId(song: SongItem): Long? {
    if (!isNeteaseAlbumNavigationSource(song)) return null
    return positiveNeteaseSongId(song.audioId)
        ?: song.id.takeIf { it > 0L }
        ?: positiveNeteaseSongId(song.matchedSongId)
}

private fun positiveNeteaseSongId(value: String?): Long? {
    return value?.toLongOrNull()?.takeIf { it > 0L }
}

internal suspend fun resolveNeteaseAlbum(song: SongItem): AlbumSummary? {
    buildKnownNeteaseAlbumSummary(song)?.let { return it }
    val songId = resolveNeteaseSongDetailId(song) ?: return null

    return withContext(Dispatchers.IO) {
        val raw = AppContainer.neteaseClient.getSongDetail(listOf(songId))
        parseNeteaseAlbumSummaryFromSongDetail(
            raw = raw,
            fallbackName = song.album,
            fallbackCoverUrl = song.coverUrl
        )
    }
}

internal fun parseNeteaseAlbumSummaryFromSongDetail(
    raw: String,
    fallbackName: String,
    fallbackCoverUrl: String?
): AlbumSummary? {
    val album = firstSongDetailAlbum(raw) ?: return null
    val albumId = album.optLong("id", 0L)
    if (albumId <= 0L) return null

    val name = album.optString("name", "").trim().ifBlank {
        fallbackName.removePrefix(PlayerManager.NETEASE_SOURCE_TAG).trim()
    }
    val coverUrl = album.optString("picUrl", "").trim()
        .ifBlank { fallbackCoverUrl.orEmpty() }
        .replaceFirst("http://", "https://")

    return AlbumSummary(
        id = albumId,
        name = name,
        picUrl = coverUrl,
        size = album.optInt("size", 0).coerceAtLeast(0)
    )
}

private fun firstSongDetailAlbum(raw: String): JSONObject? {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return null
    val song = root.optJSONArray("songs")?.optJSONObject(0) ?: return null
    return song.optJSONObject("al") ?: song.optJSONObject("album")
}
