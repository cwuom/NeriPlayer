package moe.ouom.neriplayer.platform.search.names

import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseArtistsFromSongJson
import moe.ouom.neriplayer.platform.playlistimport.match.isImportVersionNote
import moe.ouom.neriplayer.platform.search.api.SearchApi
import org.json.JSONObject

/** 平台按歌名搜到的一首歌。[otherNames] 是平台写明的译名和别名；视频没有这些，译名只会写在 [title] 这一整句里 */
data class OtherNameCandidate(
    val title: String,
    val artist: String,
    val otherNames: List<String> = emptyList(),
    val neteaseId: Long? = null,
    val isVideo: Boolean = false
)

/** 用一个歌名去平台搜歌，请求失败时抛出异常 */
fun interface OtherNameSource {
    suspend fun search(words: String): List<OtherNameCandidate>
}

/** 登录过的客户端发什么请求都带着账号的 Cookie，[client] 要给一个没登录的，用到时才创建 */
class NeteaseOtherNameSource(client: () -> NeteaseClient) : OtherNameSource {
    private val client by lazy(client)

    override suspend fun search(words: String): List<OtherNameCandidate> =
        parseNeteaseOtherNames(client.searchSongsCancellable(words, usePersistedCookies = false))
}

/** 歌名后面的括号里可能是译名，也可能只是版本 */
class QQMusicOtherNameSource(private val api: SearchApi) : OtherNameSource {
    override suspend fun search(words: String): List<OtherNameCandidate> =
        api.search(words, page = 1).map { OtherNameCandidate(it.songName, it.singer, it.otherNames.filterNot(::isImportVersionNote)) }
}

/** 视频标题常把译名和原名写在一起。[client] 同样要给没登录的 */
class BiliOtherNameSource(client: () -> BiliClient) : OtherNameSource {
    private val client by lazy(client)

    override suspend fun search(words: String): List<OtherNameCandidate> =
        client.searchMusicVideos(words).items.map { OtherNameCandidate(it.titlePlain, it.author, isVideo = true) }
}

internal fun parseNeteaseOtherNames(raw: String): List<OtherNameCandidate> =
    JSONObject(raw).optJSONObject("result")?.optJSONArray("songs")?.mapObjectsNotNull { it.toCandidate() }.orEmpty()

private fun JSONObject.toCandidate(): OtherNameCandidate? {
    val title = optString("name", "")
    val id = optLong("id", 0L)
    if (title.isBlank() || id <= 0L) return null
    return OtherNameCandidate(
        title = title,
        artist = parseNeteaseArtistsFromSongJson(this).joinToString(" / ") { it.name },
        otherNames = TRANSLATION_FIELDS.flatMap(::textsOf) + ALIAS_FIELDS.flatMap(::textsOf).filterNot(::isImportVersionNote),
        neteaseId = id
    )
}

private fun JSONObject.textsOf(field: String): List<String> {
    val values = optJSONArray(field) ?: return emptyList()
    return (0 until values.length()).mapNotNull { (values.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
}

/** 译名在新旧接口里的字段 */
private val TRANSLATION_FIELDS = listOf("tns", "transNames")

/** 别名在新旧接口里的字段，里面也会写版本 */
private val ALIAS_FIELDS = listOf("alia", "alias")
