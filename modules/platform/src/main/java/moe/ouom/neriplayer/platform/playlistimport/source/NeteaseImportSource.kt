package moe.ouom.neriplayer.platform.playlistimport.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.netease.playlist.parseNeteaseTrackIdsFromPlaylistDetail
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import org.json.JSONObject

internal class NeteaseImportSource(private val client: NeteaseClient) {
    suspend fun playlist(id: Long): RemoteImportPlaylist? {
        return parseNeteaseImportPlaylist(client.getPlaylistDetailCancellable(id))
    }

    suspend fun album(id: Long): RemoteImportPlaylist? = withContext(Dispatchers.IO) {
        parseNeteaseImportAlbum(client.getAlbumDetail(id))
    }
}

/**
 * 歌单详情里 trackIds 是全量的，tracks 只给前面一部分。
 * 这里只留 id，歌曲信息由匹配阶段按 id 批量取；tracks 里有的顺手记下歌名，取详情失败时还能回退到搜索。
 */
internal fun parseNeteaseImportPlaylist(raw: String): RemoteImportPlaylist? {
    val parsed = parseNeteaseTrackIdsFromPlaylistDetail(raw)
    if (!parsed.success) return null
    val playlist = parseImportJson(raw)?.optJSONObject("playlist") ?: return null
    val known = playlist.optJSONArray("tracks").importObjects().associateBy { it.optLong("id") }
    val entries = parsed.trackIds.map { id -> known[id].toNeteaseImportEntry(id) }
    return RemoteImportPlaylist(
        name = playlist.importText("name"),
        entries = entries,
        declaredCount = maxOf(parsed.trackCount, entries.size)
    )
}

private fun JSONObject?.toNeteaseImportEntry(id: Long): PlaylistImportEntry {
    if (this == null) return PlaylistImportEntry(title = "", neteaseSongId = id)
    val title = importText("name")
    return PlaylistImportEntry(
        title = title,
        artist = optJSONArray("ar").importObjects().map { it.importText("name") }.filter { it.isNotEmpty() }
            .joinToString("/"),
        album = optJSONObject("al")?.importText("name").orEmpty(),
        durationMs = optLong("dt"),
        neteaseSongId = id,
        raw = title
    )
}

/** 专辑接口直接带完整歌曲，不必再匹配 */
internal fun parseNeteaseImportAlbum(raw: String): RemoteImportPlaylist? {
    val root = parseImportJson(raw) ?: return null
    if (root.optInt("code", -1) != 200) return null
    val album = root.optJSONObject("album")
    val albumCover = album?.importText("picUrl")?.takeIf { it.isNotEmpty() }
    val entries = parseNeteaseSongDetails(raw).map { song ->
        PlaylistImportEntry(
            title = song.name,
            artist = song.artist,
            album = song.album,
            durationMs = song.durationMs,
            neteaseSongId = song.id,
            resolvedSong = if (song.coverUrl.isNullOrBlank()) song.copy(coverUrl = albumCover) else song,
            raw = song.name
        )
    }
    return RemoteImportPlaylist(name = album?.importText("name").orEmpty(), entries = entries)
}
