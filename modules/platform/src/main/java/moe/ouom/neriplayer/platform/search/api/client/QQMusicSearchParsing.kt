package moe.ouom.neriplayer.platform.search.api.client

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.QQMusicSongKeys
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** HTTP 层失败；只有 5xx 值得退避重试，429 说明已被限流，马上重试只会延长限制 */
class QQMusicHttpException(val statusCode: Int) : IOException("HTTP $statusCode") {
    val isRetryable: Boolean get() = statusCode in 500..599
}

/** 响应能读到但内容不可用：非 JSON（运营商劫持、认证页）或业务码非 0 */
class QQMusicResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

// 网页端身份：安卓 App 的 cv 会让搜索返回 code=0 的空列表
private const val QQ_MUSIC_WEB_CT = 11
private const val QQ_MUSIC_WEB_CV = "1003006"
private const val QQ_MUSIC_THROTTLED = 429
private const val QQ_MUSIC_COVER_URL = "https://y.qq.com/music/photo_new/T002R800x800M000%s.jpg"
private val QQ_MUSIC_JSONP = Regex("""^[\w.$]+\s*\(([\s\S]*)\)\s*;?$""")
private val QQ_MUSIC_TAG = Regex("<[^>]*>")
private val QQ_MUSIC_TRANSLATED_NAMES = Regex("""译名\s*[:：]\s*([^|]+)""")
private val QQ_MUSIC_TITLE_NOTE = Regex("""\(([^()]+)\)""")

internal fun buildQQMusicuPayload(key: String, module: String, method: String, param: JSONObject): String =
    JSONObject()
        .put("comm", JSONObject().put("ct", QQ_MUSIC_WEB_CT).put("cv", QQ_MUSIC_WEB_CV))
        .put(key, JSONObject().put("module", module).put("method", method).put("param", param))
        .toString()

/** 兼容 JSONP 包装，其他非 JSON 内容视为网络异常而不是“没有结果” */
@Throws(QQMusicResponseException::class)
internal fun parseQQMusicJson(text: String): JSONObject {
    val trimmed = text.trim().removePrefix("\uFEFF").trim()
    val payload = if (trimmed.startsWith("{")) {
        trimmed
    } else {
        QQ_MUSIC_JSONP.matchEntire(trimmed)?.groupValues?.get(1)?.trim()
            ?: throw QQMusicResponseException("QQ 音乐返回了非 JSON 内容，可能被网络拦截或需要登录认证的 Wi-Fi")
    }
    return try {
        JSONObject(payload)
    } catch (error: JSONException) {
        throw QQMusicResponseException("QQ 音乐返回的 JSON 无法解析", error)
    }
}

@Throws(QQMusicResponseException::class)
internal fun parseQQMusicuSearchSongs(root: JSONObject): List<SongSearchInfo> {
    root.requireQQMusicSuccess("musicu")
    val request = root.optJSONObject("req") ?: throw QQMusicResponseException("QQ 音乐搜索响应缺少 req")
    request.requireQQMusicSuccess("musicu.req")
    val body = request.optJSONObject("data")?.optJSONObject("body")
        ?: throw QQMusicResponseException("QQ 音乐搜索响应缺少 body")
    // 真没结果时接口也会给出空数组；连列表都没有说明响应不完整，不能当成“没有结果”
    val items = body.songArrayOrNull("item_song")
        ?: body.optJSONObject("song")?.songArrayOrNull("list")
        ?: throw QQMusicResponseException("QQ 音乐搜索响应缺少歌曲列表")
    return items.requireQQMusicSongs("musicu") { item ->
        val album = item.optJSONObject("album")
        qqMusicSong(
            mid = item.optCleanString("mid"),
            name = item.optCleanString("name") ?: item.optCleanString("title"),
            singers = item.optJSONArray("singer"),
            albumMid = album?.optCleanString("mid"),
            albumName = album?.optCleanString("name"),
            intervalSeconds = item.optLong("interval", 0L)
        )?.withKeys(item.optLong("id"), item.optJSONObject("file")?.optCleanString("media_mid"), album?.optCleanString("mid"))
            ?.copy(otherNames = item.qqMusicOtherNames())
    }
}

@Throws(QQMusicResponseException::class)
internal fun parseQQMusicLegacySearchSongs(root: JSONObject): List<SongSearchInfo> {
    root.requireQQMusicSuccess("client_search_cp")
    val items = root.optJSONObject("data")?.optJSONObject("song")?.songArrayOrNull("list")
        ?: throw QQMusicResponseException("QQ 音乐旧版搜索响应缺少歌曲列表")
    return items.requireQQMusicSongs("client_search_cp") { item ->
        qqMusicSong(
            mid = item.optCleanString("songmid"),
            name = item.optCleanString("songname"),
            singers = item.optJSONArray("singer"),
            albumMid = item.optCleanString("albummid"),
            albumName = item.optCleanString("albumname"),
            intervalSeconds = item.optLong("interval", 0L)
        )?.withKeys(item.optLong("songid"), item.optCleanString("strMediaMid"), item.optCleanString("albummid"))
    }
}

/**
 * 依次尝试各个搜索后端：拿到结果立即返回；全部为空则返回空列表；
 * 只有全部失败才抛出第一个错误，其余错误挂在 suppressed 上便于排查。
 * 遇到 429 立即停止，换后端继续请求只会让限流更久
 */
internal suspend fun searchQQMusicWithFallback(
    backends: List<suspend () -> List<SongSearchInfo>>,
    onBackendFailure: (index: Int, error: Exception) -> Unit = { _, _ -> }
): List<SongSearchInfo> {
    var failure: Exception? = null
    var answered = false
    var throttled = false
    backends.forEachIndexed { index, backend ->
        if (throttled) return@forEachIndexed
        try {
            val songs = backend()
            if (songs.isNotEmpty()) return songs
            answered = true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onBackendFailure(index, error)
            failure?.addSuppressed(error) ?: run { failure = error }
            throttled = error is QQMusicHttpException && error.statusCode == QQ_MUSIC_THROTTLED
        }
    }
    if (answered) return emptyList()
    throw failure ?: QQMusicResponseException("没有可用的 QQ 音乐搜索后端")
}

internal fun formatQQMusicDuration(seconds: Long): String {
    val safeSeconds = seconds.coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%d:%02d", safeSeconds / 60, safeSeconds % 60)
}

private fun qqMusicSong(
    mid: String?,
    name: String?,
    singers: JSONArray?,
    albumMid: String?,
    albumName: String?,
    intervalSeconds: Long
): SongSearchInfo? {
    if (mid == null || name == null) return null
    return SongSearchInfo(
        id = mid,
        songName = name,
        singer = singers?.mapObjectsNotNull { singer -> singer.optCleanString("name") }.orEmpty().joinToString("/"),
        duration = formatQQMusicDuration(intervalSeconds),
        source = MusicPlatform.QQ_MUSIC,
        albumName = albumName,
        coverUrl = albumMid?.let { String.format(Locale.ROOT, QQ_MUSIC_COVER_URL, it) }
    )
}

/** 译名写在说明里（`译名: A、B`），或者写在 title 歌名后面的括号里；括号里也可能只是版本 */
private fun JSONObject.qqMusicOtherNames(): List<String> {
    val listed = QQ_MUSIC_TRANSLATED_NAMES.find(optCleanString("desc").orEmpty())?.groupValues?.get(1).orEmpty().split('、')
    val noted = QQ_MUSIC_TITLE_NOTE.findAll(optCleanString("title").orEmpty()).map { it.groupValues[1] }
    return (listed + noted).map(String::trim).filter(String::isNotEmpty).distinct()
}

private fun SongSearchInfo.withKeys(songId: Long, mediaMid: String?, albumMid: String?): SongSearchInfo =
    if (songId > 0L) copy(qqMusicKeys = QQMusicSongKeys(songId, mediaMid, albumMid)) else this

// 缺少业务码说明响应不是搜索接口的（比如被替换成 {}），不能当作“没有结果”
private fun JSONObject.requireQQMusicSuccess(where: String) {
    if (isNull("code")) throw QQMusicResponseException("QQ 音乐接口 $where 的响应缺少 code")
    val code = requireQQMusicInt("code", where)
    val subcode = if (isNull("subcode")) 0 else requireQQMusicInt("subcode", where)
    if (code != 0 || subcode != 0) {
        val message = optCleanString("message") ?: optCleanString("msg")
        throw QQMusicResponseException(
            "QQ 音乐接口 $where 返回 code=$code subcode=$subcode" + message?.let { ": $it" }.orEmpty()
        )
    }
}

// optInt 会把 "denied" 这类非数字悄悄读成 0，等于当成成功；这里只认整数
private fun JSONObject.requireQQMusicInt(name: String, where: String): Int =
    opt(name) as? Int ?: throw QQMusicResponseException("QQ 音乐接口 $where 的 $name 不是整数")

/** 原始列表非空却一首都解析不出来，说明字段结构变了，不能当成“没有结果”；混合列表保留能用的 */
private inline fun JSONArray.requireQQMusicSongs(
    where: String,
    transform: (JSONObject) -> SongSearchInfo?
): List<SongSearchInfo> {
    val songs = mapObjectsNotNull(transform)
    if (songs.isEmpty() && length() > 0) {
        throw QQMusicResponseException("QQ 音乐接口 $where 返回了 ${length()} 项，但没有可用的歌曲")
    }
    return songs
}

/** 字段缺失返回 null，由调用方决定；存在却不是数组说明接口结构变了，按失败处理 */
private fun JSONObject.songArrayOrNull(name: String): JSONArray? {
    if (isNull(name)) return null
    return optJSONArray(name) ?: throw QQMusicResponseException("QQ 音乐搜索响应的 $name 不是数组")
}

// 搜索结果里会带 <em> 高亮和 HTML 实体
private fun JSONObject.optCleanString(name: String): String? {
    if (isNull(name)) return null
    return optString(name)
        .replace(QQ_MUSIC_TAG, "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
        .trim()
        .takeIf(String::isNotEmpty)
}
