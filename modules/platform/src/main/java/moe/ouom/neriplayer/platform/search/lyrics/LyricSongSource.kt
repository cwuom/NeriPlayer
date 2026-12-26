package moe.ouom.neriplayer.platform.search.lyrics

import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseArtistsFromSongJson
import moe.ouom.neriplayer.platform.search.api.SearchApi
import org.json.JSONArray
import org.json.JSONObject

/** 平台按歌词搜到的一首歌。[lines] 是平台随结果给出的歌词，不给的平台是空的 */
data class LyricSongCandidate(
    val title: String,
    val artist: String,
    val neteaseId: Long? = null,
    val lines: List<String> = emptyList()
)

/** 用一句歌词去平台搜歌，请求失败时抛出异常 */
fun interface LyricSongSource {
    suspend fun search(words: String): List<LyricSongCandidate>
}

/**
 * 网易云有专门的歌词搜索，结果里带着歌词，可以核对这句话是不是真的在里面
 *
 * 登录过的客户端发什么请求都带着账号的 Cookie，[client] 要给一个没登录的，用到时才创建
 */
class NeteaseLyricSongSource(client: () -> NeteaseClient) : LyricSongSource {
    private val client by lazy(client)

    override suspend fun search(words: String): List<LyricSongCandidate> = parseNeteaseLyricSongs(
        client.searchSongsCancellable(words, limit = RESULT_LIMIT, type = LYRIC_SEARCH_TYPE, usePersistedCookies = false)
    )

    private companion object {
        const val LYRIC_SEARCH_TYPE = 1006
        const val RESULT_LIMIT = 30
    }
}

/** QQ 音乐的普通搜索也认歌词，但只给歌名和歌手 */
class QQMusicLyricSongSource(private val api: SearchApi) : LyricSongSource {
    override suspend fun search(words: String): List<LyricSongCandidate> =
        api.search(words, page = 1).map { LyricSongCandidate(title = it.songName, artist = it.singer) }
}

internal fun parseNeteaseLyricSongs(raw: String): List<LyricSongCandidate> {
    val songs = JSONObject(raw).optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
    return (0 until songs.length()).mapNotNull { songs.optJSONObject(it)?.toLyricSong() }
}

private fun JSONObject.toLyricSong(): LyricSongCandidate? {
    val title = optString("name", "")
    val id = optLong("id", 0L)
    if (title.isBlank() || id <= 0L) return null
    return LyricSongCandidate(
        title = title,
        artist = parseNeteaseArtistsFromSongJson(this).joinToString(" / ") { it.name },
        neteaseId = id,
        lines = optJSONArray("lyrics")?.toLyricLines().orEmpty()
    )
}

/** 平台用 <b> 标出对上的字 */
private fun JSONArray.toLyricLines(): List<String> =
    (0 until length()).map { optString(it, "").replace(highlightTag, "").trim() }.filter { it.isNotEmpty() }

private val highlightTag = Regex("</?b>")
