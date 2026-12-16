package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import org.json.JSONObject

private const val QQ_PLAYLIST_URL =
    "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg" +
        "?type=1&json=1&utf8=1&onlysong=0&new_format=1&format=json&inCharset=utf8&outCharset=utf-8" +
        "&platform=yqq.json&needNewCode=0&disstid="
private const val QQ_COVER_PREFIX = "https://y.qq.com/music/photo_new/T002R800x800M000"

internal class QQImportSource(private val http: ImportHttp) {
    suspend fun playlist(id: Long): RemoteImportPlaylist? {
        // 不带 y.qq.com 的来源页会被拒绝
        return parseQQImportPlaylist(http.get(QQ_PLAYLIST_URL + id, mapOf("Referer" to "https://y.qq.com/")))
    }
}

internal fun parseQQImportPlaylist(raw: String): RemoteImportPlaylist? {
    val root = parseImportJson(raw) ?: return null
    if (root.optInt("code", -1) != 0) return null
    val playlist = root.optJSONArray("cdlist")?.optJSONObject(0) ?: return null
    val entries = playlist.optJSONArray("songlist").importObjects().mapNotNull { it.toQQImportEntry() }
    return RemoteImportPlaylist(
        name = playlist.importText("dissname"),
        entries = entries,
        declaredCount = maxOf(playlist.optInt("songnum"), entries.size)
    )
}

private fun JSONObject.toQQImportEntry(): PlaylistImportEntry? {
    val title = importText("name").ifEmpty { importText("title") }.ifEmpty { importText("songname") }
    if (title.isEmpty()) return null
    val album = optJSONObject("album")
    return PlaylistImportEntry(
        title = title,
        artist = optJSONArray("singer").importObjects().map { it.importText("name") }.filter { it.isNotEmpty() }
            .joinToString("/"),
        album = album?.importText("name") ?: importText("albumname"),
        durationMs = optLong("interval") * 1_000L,
        coverUrl = (album?.importText("mid") ?: importText("albummid"))
            .takeIf { it.isNotEmpty() }
            ?.let { QQ_COVER_PREFIX + it + ".jpg" },
        raw = title
    )
}
