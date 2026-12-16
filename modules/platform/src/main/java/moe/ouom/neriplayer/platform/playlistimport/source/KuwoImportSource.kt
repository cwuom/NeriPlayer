package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import org.json.JSONObject

private const val KUWO_PAGE_SIZE = 500
private const val KUWO_PLAYLIST_URL =
    "http://nplserver.kuwo.cn/pl.svc?op=getlistinfo&encode=utf8&keyset=pl2012&identity=kuwo" +
        "&pcmp4=1&vipver=MUSIC_9.0.5.0_W1&newver=1&rn=$KUWO_PAGE_SIZE"

internal class KuwoImportSource(private val http: ImportHttp) {
    suspend fun playlist(id: Long): RemoteImportPlaylist? {
        var name = ""
        val songs = collectImportPages { pageIndex ->
            val root = parseImportJson(http.get("$KUWO_PLAYLIST_URL&pid=$id&pn=$pageIndex")) ?: return@collectImportPages null
            if (pageIndex == 0) name = root.importText("title")
            parseKuwoImportPage(root)
        }
        return songs.takeIf { it.entries.isNotEmpty() }?.toRemotePlaylist(name)
    }
}

internal fun parseKuwoImportPage(root: JSONObject): ImportSongPage {
    val entries = root.optJSONArray("musiclist").importObjects().mapNotNull { song ->
        val title = song.importText("name")
        if (title.isEmpty()) return@mapNotNull null
        PlaylistImportEntry(
            title = title,
            artist = song.importText("artist").replace('&', '/'),
            album = song.importText("album"),
            durationMs = (song.importText("duration").toLongOrNull() ?: 0L) * 1_000L,
            coverUrl = song.importText("albumpic").takeIf { it.startsWith("http") }?.let(::enlargeKuwoCover),
            raw = title
        )
    }
    return ImportSongPage(entries, root.optInt("total", entries.size))
}

/** 接口只给 120 像素的缩略图，同一路径换个尺寸就是大图 */
private fun enlargeKuwoCover(url: String): String = url.replace("/albumcover/120/", "/albumcover/500/")
