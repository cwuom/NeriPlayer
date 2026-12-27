package moe.ouom.neriplayer.platform.netease.mapping

import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一首歌在网易云专辑里的位置
 *
 * [albumArtist] 是专辑自己的艺术家，不是这首歌的歌手：合作曲的歌手会多出几位，合辑里每首歌的歌手都不同
 */
data class NeteaseAlbumPlacement(
    val album: String,
    val albumArtist: String?,
    val trackNumber: Int?,
    val discNumber: Int?
) {
    /** 歌曲改过专辑名之后，原来那张专辑里的曲目号对它就没有意义了 */
    fun isFor(albumTitle: String?): Boolean =
        album.isNotEmpty() && albumTitle?.trim().equals(album, ignoreCase = true)
}

/**
 * 解析 `api/song/detail`，按歌曲编号给出它们在专辑里的位置
 *
 * 查不到的歌不在结果里；业务码失败、或者没有歌曲列表时抛出，调用方据此区分“没有”和“没问到”
 */
fun parseNeteaseAlbumPlacements(raw: String): Map<Long, NeteaseAlbumPlacement> {
    val root = JSONObject(raw)
    neteaseApiFailureOrNull(root)?.let { throw it }
    return root.getJSONArray("songs").mapObjectsNotNull { song ->
        val songId = song.optLong("id").takeIf { it > 0L } ?: return@mapObjectsNotNull null
        val album = song.optJSONObject("album") ?: song.optJSONObject("al") ?: return@mapObjectsNotNull null
        songId to NeteaseAlbumPlacement(
            album = album.text("name"),
            albumArtist = albumArtistOf(album),
            trackNumber = song.optInt("no").takeIf { it > 0 },
            discNumber = discNumberOf(song)
        )
    }.toMap()
}

/** `artist` 里的名字常常是空的，`artists` 才有；署了几位的专辑每首歌写法一致，不会把它拆开 */
private fun albumArtistOf(album: JSONObject): String? =
    album.optJSONArray("artists").orEmpty()
        .mapObjectsNotNull { artist -> artist.text("name").takeIf(String::isNotEmpty) }
        .joinToString(" / ")
        .ifEmpty { album.optJSONObject("artist")?.text("name").orEmpty() }
        .takeIf(String::isNotEmpty)

/** 碟号有 `1`、`01` 和 `1/2` 几种写法，也有 `Chapter 3` 这样认不出来的 */
private fun discNumberOf(song: JSONObject): Int? =
    song.text("disc").ifEmpty { song.text("cd") }.takeWhile(Char::isDigit).toIntOrNull()?.takeIf { it > 0 }

private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name).trim()

private fun JSONArray?.orEmpty(): JSONArray = this ?: JSONArray()
