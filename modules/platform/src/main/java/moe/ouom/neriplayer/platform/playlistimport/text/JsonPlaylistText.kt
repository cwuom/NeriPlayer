package moe.ouom.neriplayer.platform.playlistimport.text

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.link.isTrustedImportCoverUrl
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private const val MAX_JSON_DEPTH = 8
private const val MILLISECOND_DURATION_FLOOR = 10_000L

private val titleKeys = listOf(
    "name", "title", "songName", "songname", "song_name", "song", "trackName", "track_name", "track",
    "歌名", "歌曲", "歌曲名", "标题"
)
private val artistKeys = listOf(
    "singer", "singers", "artist", "artists", "ar", "artistName", "artist_name", "singerName",
    "author", "creator", "歌手", "艺术家", "艺人"
)
private val albumKeys = listOf("album", "al", "albumName", "album_name", "albumname", "专辑", "专辑名")
private val songMetadataKeys = (artistKeys + albumKeys).toSet()
private val millisecondDurationKeys = listOf("durationMs", "duration_ms", "dt")
private val flexibleDurationKeys = listOf("duration", "interval", "time", "length", "时长")
private val coverKeys = listOf("picUrl", "coverUrl", "cover", "img", "pic")
private val playlistNameKeys = listOf("name", "title", "dissname", "specialname", "playlistName")

private class JsonSongArray(val entries: List<PlaylistImportEntry>, val name: String?)

/** 识别落雪导出的歌单 JSON，以及任意「对象数组里带歌名字段」的 JSON */
internal fun parseJsonPlaylistText(text: String): ParsedPlaylistText? {
    val first = text.first()
    if (first != '{' && first != '[') return null
    val root = runCatching { JSONTokener(text).nextValue() }.getOrNull() ?: return null
    val best = findLargestSongArray(root, parentName = null, depth = 0) ?: return null
    return ParsedPlaylistText(
        format = if (isLxMusicExport(root)) PlaylistImportFormat.LX_MUSIC else PlaylistImportFormat.JSON,
        name = best.name,
        entries = best.entries
    )
}

private fun isLxMusicExport(root: Any): Boolean {
    val type = (root as? JSONObject)?.optString("type").orEmpty()
    return type.startsWith("playList") || type.startsWith("allData") || type.startsWith("defautlList")
}

/**
 * [metadataField] 为 true 表示这个节点是某首歌的歌手、专辑字段：里面也是「带 name 的对象数组」，
 * 这一层不能当成歌曲列表；但「歌手 → 歌曲」这种按歌手分组的 JSON，歌曲列表就挂在它下面，所以还要往里找。
 */
private fun findLargestSongArray(
    node: Any?,
    parentName: String?,
    depth: Int,
    metadataField: Boolean = false
): JsonSongArray? {
    if (depth > MAX_JSON_DEPTH) return null
    return when (node) {
        is JSONObject -> {
            val name = playlistNameKeys.firstNotNullOfOrNull { node.stringOrNull(it) } ?: parentName
            val looksLikeSong = titleKeys.any { node.stringOrNull(it) != null }
            node.keys().asSequence()
                .mapNotNull { key ->
                    findLargestSongArray(node.opt(key), name, depth + 1, looksLikeSong && key in songMetadataKeys)
                }
                .maxByOrNull { it.entries.size }
        }
        is JSONArray -> {
            val objects = (0 until node.length()).mapNotNull { node.optJSONObject(it) }
            val own = objects.takeUnless { metadataField }
                ?.mapNotNull { it.toImportEntry() }
                ?.takeIf { it.isNotEmpty() }
                ?.let { JsonSongArray(it, parentName) }
            val nested = objects.mapNotNull { findLargestSongArray(it, parentName, depth + 1) }
            (listOfNotNull(own) + nested).maxByOrNull { it.entries.size }
        }
        else -> null
    }
}

private fun JSONObject.toImportEntry(): PlaylistImportEntry? {
    val title = titleKeys.firstNotNullOfOrNull { stringOrNull(it) } ?: return null
    val meta = optJSONObject("meta")
    return PlaylistImportEntry(
        title = title,
        artist = artistKeys.firstNotNullOfOrNull { namesOrNull(opt(it)) }.orEmpty(),
        album = albumKeys.firstNotNullOfOrNull { namesOrNull(opt(it)) }
            ?: meta?.stringOrNull("albumName").orEmpty(),
        durationMs = jsonDurationMs(),
        neteaseSongId = neteaseSongId(meta),
        coverUrl = coverKeys.firstNotNullOfOrNull { key -> meta?.coverUrlOrNull(key) ?: coverUrlOrNull(key) }
            ?: optJSONObject("al")?.coverUrlOrNull("picUrl"),
        raw = title
    )
}

/** 落雪的网易云条目和网易云接口原样返回的歌曲都带着可直接使用的歌曲 id */
private fun JSONObject.neteaseSongId(meta: JSONObject?): Long? {
    val candidate = when {
        optString("source") == "wy" ->
            meta?.opt("songId") ?: opt("songmid") ?: optString("id").removePrefix("wy_")
        has("ar") || has("al") -> opt("id")
        else -> null
    }
    return candidate?.toString()?.toLongOrNull()?.takeIf { it > 0L }
}

private fun JSONObject.jsonDurationMs(): Long {
    millisecondDurationKeys.firstNotNullOfOrNull { numberOrNull(opt(it)) }?.let { return it }
    val value = flexibleDurationKeys.firstNotNullOfOrNull { key -> opt(key)?.takeIf { it != JSONObject.NULL } }
        ?: return 0L
    return parseFlexibleDurationMs(value.toString())
}

/** 「03:20」、秒数或毫秒数；一万以上的数字按毫秒算 */
internal fun parseFlexibleDurationMs(text: String): Long {
    val value = text.trim()
    if (value.contains(':')) {
        val parts = value.split(':').map { it.trim().toLongOrNull() ?: return 0L }
        if (parts.size !in 2..3 || parts.any { it < 0L }) return 0L
        return parts.fold(0L) { seconds, part -> seconds * 60L + part } * 1_000L
    }
    val number = value.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return 0L
    return if (number >= MILLISECOND_DURATION_FLOOR) number.toLong() else (number * 1_000.0).toLong()
}

private fun numberOrNull(value: Any?): Long? {
    return (value as? Number)?.toLong()?.takeIf { it > 0L }
        ?: (value as? String)?.trim()?.toLongOrNull()?.takeIf { it > 0L }
}

private fun JSONObject.stringOrNull(key: String): String? {
    return (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

/** 封面地址是别人写在文本里的，只收各音乐平台自己图床上的，免得一粘贴就去请求任意站点 */
private fun JSONObject.coverUrlOrNull(key: String): String? {
    return stringOrNull(key)?.takeIf(::isTrustedImportCoverUrl)
}

/** 歌手、专辑字段可能是字符串、带 name 的对象，或这两者的数组 */
private fun namesOrNull(value: Any?): String? {
    val names = when (value) {
        is String -> listOf(value)
        is JSONObject -> listOfNotNull(value.stringOrNull("name") ?: value.stringOrNull("title"))
        is JSONArray -> (0 until value.length()).mapNotNull { namesOrNull(value.opt(it)) }
        else -> emptyList()
    }
    return names.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/").takeIf { it.isNotEmpty() }
}
