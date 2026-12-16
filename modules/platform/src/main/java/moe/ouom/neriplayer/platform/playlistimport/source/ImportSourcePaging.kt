package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.text.MAX_PLAYLIST_IMPORT_ENTRIES
import org.json.JSONArray
import org.json.JSONObject

internal class ImportSongPage(val entries: List<PlaylistImportEntry>, val total: Int)

/**
 * 逐页取完一张歌单。第一页失败直接抛出，后面的页失败就带着已取到的部分返回，
 * 由调用方按「平台声明的总数」提示用户缺了多少首。
 */
internal suspend fun collectImportPages(load: suspend (pageIndex: Int) -> ImportSongPage?): ImportSongPage {
    val entries = ArrayList<PlaylistImportEntry>()
    var total = 0
    var pageIndex = 0
    while (entries.size < MAX_PLAYLIST_IMPORT_ENTRIES) {
        val page = try {
            load(pageIndex)
        } catch (error: IOException) {
            if (pageIndex == 0) throw error
            null
        } ?: break
        total = maxOf(total, page.total)
        entries += page.entries
        if (page.entries.isEmpty() || entries.size >= total) break
        pageIndex++
    }
    return ImportSongPage(entries, maxOf(total, entries.size))
}

internal fun ImportSongPage.toRemotePlaylist(name: String): RemoteImportPlaylist {
    return RemoteImportPlaylist(name = name.trim(), entries = entries, declaredCount = total)
}

internal fun parseImportJson(raw: String): JSONObject? {
    return runCatching { JSONObject(raw.trim().removePrefix("\uFEFF")) }.getOrNull()
}

internal fun JSONArray?.importObjects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}

internal fun JSONObject.importText(key: String): String {
    val value = opt(key)
    if (value == null || value == JSONObject.NULL) return ""
    return decodeImportHtmlEntities(value.toString()).trim()
}

private val numericEntityRegex = Regex("""&#(x?)([0-9A-Fa-f]{1,6});""")
private val namedEntities = mapOf(
    "&nbsp;" to " ",
    "&amp;" to "&",
    "&apos;" to "'",
    "&quot;" to "\"",
    "&lt;" to "<",
    "&gt;" to ">"
)

/** 酷我、QQ 的歌名里会带网页转义符 */
internal fun decodeImportHtmlEntities(text: String): String {
    if ('&' !in text) return text
    val numeric = numericEntityRegex.replace(text) { match ->
        val radix = if (match.groupValues[1].isEmpty()) 10 else 16
        match.groupValues[2].toIntOrNull(radix)
            ?.takeIf { Character.isValidCodePoint(it) }
            ?.let { String(Character.toChars(it)) }
            ?: match.value
    }
    return namedEntities.entries.fold(numeric) { current, (entity, plain) -> current.replace(entity, plain) }
}

/** 酷狗把歌手和歌名拼成「歌手 - 歌名」，歌手之间用顿号 */
internal fun splitKugouFileName(fileName: String): Pair<String, String> {
    val index = fileName.indexOf(" - ")
    if (index <= 0) return "" to fileName.trim()
    return fileName.substring(0, index).trim() to fileName.substring(index + 3).trim()
}
